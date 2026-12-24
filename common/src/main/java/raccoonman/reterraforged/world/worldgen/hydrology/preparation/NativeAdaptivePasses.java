package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.util.Arrays;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Bounds;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Kind;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Reason;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Refusal;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Sample;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Site;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Lattice;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SolveControl;

/** An exact local minimax flood rooted at a sampled representative. Only the interface profile survives. */
final class NativeAdaptivePasses {
	// Direction bits follow Lattice.DX/DZ: E, SE, S, SW, W, NW, N, NE.
	static final int EAST = 0x83, WEST = 0x38, SOUTH = 0x0e, NORTH = 0xe0;

	/** Directions whose step enters [low, high], given a position in its one-block halo. */
	static int directions(int coordinate, int low, int high, int negative, int positive) {
		if (coordinate < low) return positive;
		if (coordinate > high) return negative;
		int mask = coordinate == low ? 0xff ^ negative : 0xff;
		return coordinate == high ? mask & ~positive : mask;
	}
	// A bounded worker with staged inputs has no coordinator callbacks.
	static final Runnable NO_CHECKPOINT = () -> {};
	@FunctionalInterface
	interface Surface { Sample at(int x, int z); }

	@FunctionalInterface
	interface Height { float at(int x, int z); }

	/** A pending value has exactly the same LRU weight as its completed proof. */
	interface Value {
		long estimatedBytes();
		Proof result();
	}

	// Grade 1 proves the raw interval. Higher grades also bound every inward D8 rise from below.
	static final float RAW_LIMIT = 4096f;
	static double rayRise(int grade) { return Math.scalb(1.0, grade - 7); }

	record Proof(int x, int z, Sample sample, float[] perimeter, boolean raisedBoundary, boolean rawBoundary, int grade) implements Value {
		static Proof singleton(Site site) {
			return new Proof(site.x(), site.z(), site.base(), null, false, true, 0);
		}

		float at(Bounds bounds, int worldX, int worldZ) {
			if (this.perimeter == null) return this.sample.elevation();
			return this.perimeter[edge(bounds, worldX - bounds.x0(), worldZ - bounds.z0())];
		}

		@Override public long estimatedBytes() { return 224L + (this.perimeter == null ? 0L : 4L * this.perimeter.length); }
		@Override public Proof result() { return this; }
	}

	private final NativeAdaptiveCoverage coverage;
	private final Runnable checkpoint;
	private float[] heights, passes;
	private int[] queue;
	private int size;

	NativeAdaptivePasses(int side, NativeAdaptiveCoverage coverage, SolveControl control) {
		this(side, coverage, control::check);
	}

	NativeAdaptivePasses(int side, NativeAdaptiveCoverage coverage, Runnable checkpoint) {
		this.coverage = coverage;
		this.checkpoint = checkpoint;
		int capacity = Math.multiplyExact(side, side);
		this.heights = new float[capacity];
		this.passes = new float[capacity];
		this.queue = new int[capacity];
	}

	/** One worker owns the input to its current proof and reuses its private flood scratch. */
	NativeAdaptivePasses(Runnable checkpoint) {
		this.coverage = null;
		this.checkpoint = checkpoint;
	}

	Proof projected(Bounds support, Site site, int owned, float[] heights) {
		int width = support.x1() - support.x0();
		int root = (site.z() - support.z0()) * width + site.x() - support.x0();
		if (!Float.isFinite(heights[root])) throw new Refusal(Reason.UNCERTIFIED_LEAF, "native representative left its owned support");
		this.heights = heights;
		return this.finish(support, owned, root, site.base().runoff(), false);
	}

	/** The complete staged root and its halo are owned. Its children use the same native columns. */
	Proof proveOwned(Bounds support, int first, int stride, float[] staged, float[] rain) {
		int width = support.x1() - support.x0(), columns = Math.toIntExact(support.area());
		boolean wholeRoot = width == stride;
		if (wholeRoot) this.heights = staged;
		else if (this.heights == staged) this.heights = new float[columns]; // The first child is a middle-tier tile.
		float low = Float.POSITIVE_INFINITY;
		int root = 0, row = 0;
		double runoff = 0.0;
		boolean bounded = true;
		for (int z = support.z0(); z < support.z1(); z++, first += stride, row += width) {
			this.checkpoint.run();
			if (!wholeRoot) System.arraycopy(staged, first, this.heights, row, width);
			for (int col = 0; col < width; col++) {
				float height = this.heights[row + col], weight = rain[first + col];
				// The root visits and validates every column before it can ask for a child.
				if (wholeRoot) {
					if (!Float.isFinite(height)) throw new Refusal(Reason.MISSING_SURFACE,
						"uncertified native working elevation at " + (support.x0() + col) + ", " + z);
					if (!(weight >= 0) || !Float.isFinite(weight)) throw new Refusal(Reason.INVALID_ACCOUNTING,
						"invalid native working runoff at " + (support.x0() + col) + ", " + z);
				}
				bounded &= Math.abs(height) <= RAW_LIMIT;
				runoff += weight;
				if (height < low) {
					low = height;
					root = row + col;
				}
			}
		}
		return this.finish(support, columns, root, runoff / columns, bounded);
	}

	/** A null representative picks the exact minimum in signed row-major order. */
	Proof prove(Bounds support, long owned, Surface surface, Site representative) {
		int width = support.x1() - support.x0(), depth = support.z1() - support.z0();
		int columns = Math.toIntExact(support.area());
		int root = -1, count = 0;
		float low = Float.POSITIVE_INFINITY;
		double runoff = 0.0;
		boolean bounded = true;
		for (int z = support.z0(); z < support.z1(); z++) {
			this.checkpoint.run();
			int row = (z - support.z0()) * width;
			int run = this.coverage.runAt(support.x0(), z);
			for (int x = support.x0(); x < support.x1(); run++) {
				int end = Math.min(support.x1(), this.coverage.end(run));
				if (this.coverage.kind(run) != Kind.OWNED) {
					Arrays.fill(this.heights, row + (x - support.x0()), row + (end - support.x0()), Float.NaN);
					x = end;
					continue;
				}
				for (; x < end; x++) {
					int at = row + x - support.x0();
					Sample sample = surface.at(x, z);
					if (sample == null || !Float.isFinite(sample.elevation())) {
						throw new Refusal(Reason.MISSING_SURFACE, "uncertified native working elevation at " + x + ", " + z);
					}
					if (!(sample.runoff() >= 0) || !Double.isFinite(sample.runoff())) {
						throw new Refusal(Reason.INVALID_ACCOUNTING, "invalid native working runoff at " + x + ", " + z);
					}
					float height = sample.elevation();
					this.heights[at] = height;
					bounded &= Math.abs(height) <= RAW_LIMIT;
					runoff += sample.runoff();
					count++;
					if (height < low) {
						low = height;
						root = at;
					}
				}
			}
		}
		if (count != owned || count == 0) {
			throw new Refusal(Reason.UNCERTIFIED_COVERAGE, "native local flood disagrees with owned area at " + support);
		}
		if (!(runoff >= 0) || !Double.isFinite(runoff)) {
			throw new Refusal(Reason.INVALID_ACCOUNTING, "nonfinite native support runoff at " + support);
		}
		if (representative != null) {
			root = (representative.z() - support.z0()) * width + representative.x() - support.x0();
			if (Float.isNaN(this.heights[root])) {
				throw new Refusal(Reason.UNCERTIFIED_LEAF, "native representative left its owned support");
			}
		}
		return this.finish(support, count, root, runoff / owned, bounded && count == columns);
	}

	private Proof finish(Bounds support, int count, int root, double meanRunoff, boolean bounded) {
		int width = support.x1() - support.x0(), depth = support.z1() - support.z0(), columns = width * depth;
		if (columns == 1) return new Proof(support.x0(), support.z0(), new Sample(this.heights[root], meanRunoff), null, false, true, 0);

		float[] profile = this.heights;
		double rise = count == columns ? this.monotoneRays(root, width, depth, bounded) : -1.0;
		if (count > 1 && rise < 0.0) {
			if (this.queue == null || this.queue.length < columns) {
				this.passes = new float[columns];
				this.queue = new int[columns];
			}
			if (this.monotone(root, width, columns) != count) {
				if (this.minimax(root, width, columns) != count) return null;
				profile = this.passes;
			}
		}
		float[] perimeter = new float[perimeterSize(support)];
		boolean raised = false, raw = true;
		int boundary = 0;
		for (int z = 0; z < depth; z++) {
			int step = z == 0 || z == depth - 1 ? 1 : Math.max(1, width - 1);
			for (int x = 0; x < width; x += step) {
				int at = z * width + x;
				perimeter[boundary++] = profile[at];
				if (profile != this.heights) {
					raised |= profile[at] > this.heights[at];
					raw &= Float.floatToRawIntBits(profile[at]) == Float.floatToRawIntBits(this.heights[at]);
				}
			}
		}
		int grade = bounded ? 1 : 0;
		if (bounded && rise > 0) {
			// A downward rounding protects the comparison even for widely separated binary32 exponents.
			int level = Math.getExponent(Math.nextDown(rise)) + 7;
			if (level >= 2) grade = level;
		}
		return new Proof(support.x0() + root % width, support.z0() + root / width,
			new Sample(this.heights[root], meanRunoff), perimeter, raised, raw, grade);
	}

	static int perimeterSize(Bounds support) {
		int width = support.x1() - support.x0(), depth = support.z1() - support.z0();
		return width == 1 ? depth : depth == 1 ? width : 2 * (width + depth) - 4;
	}

	static int rawBoundaryReads(Bounds support, Site root) {
		boolean onEdge = root.x() == support.x0() || root.x() == support.x1() - 1 || root.z() == support.z0() || root.z() == support.z1() - 1;
		return perimeterSize(support) - (onEdge ? 1 : 0);
	}

	/** The caller has retained an exact, bitwise raw-boundary proof for this support and root. */
	Proof restoreRawBoundary(Bounds support, Site root, Height surface) {
		float[] perimeter = new float[perimeterSize(support)];
		int width = support.x1() - support.x0(), depth = support.z1() - support.z0();
		int at = 0;
		for (int z = 0; z < depth; z++) {
			this.checkpoint.run();
			int step = z == 0 || z == depth - 1 ? 1 : Math.max(1, width - 1);
			for (int x = 0; x < width; x += step) {
				int worldX = support.x0() + x, worldZ = support.z0() + z;
				float height = worldX == root.x() && worldZ == root.z() ? root.base().elevation() : surface.at(worldX, worldZ);
				if (!Float.isFinite(height)) {
					throw new Refusal(Reason.MISSING_SURFACE, "uncertified native working elevation at " + worldX + ", " + worldZ);
				}
				perimeter[at++] = height;
			}
		}
		return new Proof(root.x(), root.z(), root.base(), perimeter, false, true, 0);
	}

	/** One inward D8 step per point suffices to certify the old monotone flood on an unbroken slope. */
	private double monotoneRays(int root, int width, int depth, boolean measure) {
		int rootX = root % width, rootZ = root / width;
		double rise = Double.POSITIVE_INFINITY;
		for (int z = 0; z < depth; z++) {
			if ((z & 15) == 0) this.checkpoint.run();
			int row = z * width, inward = (z + Integer.compare(rootZ, z)) * width;
			for (int x = 0; x < rootX; x++) {
				float h = this.heights[row + x], parent = this.heights[inward + x + 1];
				if (h < parent) return -1.0;
				if (measure) rise = Math.min(rise, (double) h - parent);
			}
			float h = this.heights[row + rootX], parent = this.heights[inward + rootX];
			if (h < parent) return -1.0;
			if (measure && z != rootZ) rise = Math.min(rise, (double) h - parent);
			for (int x = rootX + 1; x < width; x++) {
				float child = this.heights[row + x], next = this.heights[inward + x - 1];
				if (child < next) return -1.0;
				if (measure) rise = Math.min(rise, (double) child - next);
			}
		}
		return rise;
	}

	private int monotone(int root, int width, int columns) {
		Arrays.fill(this.passes, 0, columns, Float.NaN);
		this.size = 1;
		this.queue[0] = root;
		this.passes[root] = this.heights[root];
		for (int head = 0; head < this.size; head++) {
			if ((head & 0xfff) == 0) this.checkpoint.run();
			int from = this.queue[head];
			float floor = this.heights[from];
			int directions = directions(from % width, 0, width - 1, WEST, EAST);
			if (from < width) directions &= ~NORTH;
			if (from >= columns - width) directions &= ~SOUTH;
			for (; directions != 0; directions &= directions - 1) {
				int dir = Integer.numberOfTrailingZeros(directions);
				int near = from + Lattice.DZ[dir] * width + Lattice.DX[dir];
				if (!Float.isNaN(this.passes[near]) || !(this.heights[near] >= floor)) continue;
				this.passes[near] = this.heights[near];
				this.queue[this.size++] = near;
			}
		}
		return this.size;
	}

	private int minimax(int root, int width, int columns) {
		Arrays.fill(this.passes, 0, columns, Float.NaN);
		this.size = 0;
		this.passes[root] = this.heights[root];
		this.push(root);
		int visited = 0, equal = this.queue.length;
		while (equal < this.queue.length || this.size != 0) {
			if ((visited++ & 0xfff) == 0) this.checkpoint.run();
			int from = equal < this.queue.length ? this.queue[equal++] : this.pop();
			float fromPass = this.passes[from];
			int directions = directions(from % width, 0, width - 1, WEST, EAST);
			if (from < width) directions &= ~NORTH;
			if (from >= columns - width) directions &= ~SOUTH;
			for (; directions != 0; directions &= directions - 1) {
				int dir = Integer.numberOfTrailingZeros(directions);
				int near = from + Lattice.DZ[dir] * width + Lattice.DX[dir];
				if (!Float.isNaN(this.passes[near]) || Float.isNaN(this.heights[near])) continue;
				// Every incoming edge pays the destination height, so first discovery from the minimum settled pass is exact.
				float pass = Math.max(this.heights[near], fromPass);
				this.passes[near] = pass;
				// Cells with the same exact pass can settle in any order. Each cell is enqueued once,
				// so this stack and the heap growing from opposite ends always fit the original buffer.
				if (Float.compare(pass, fromPass) == 0) this.queue[--equal] = near;
				else this.push(near);
			}
		}
		return visited;
	}

	private void push(int node) {
		int at = this.size++;
		while (at > 0) {
			int parent = (at - 1) >>> 1;
			if (!this.before(node, this.queue[parent])) break;
			this.queue[at] = this.queue[parent];
			at = parent;
		}
		this.queue[at] = node;
	}

	private int pop() {
		int result = this.queue[0], last = this.queue[--this.size];
		int at = 0;
		while (2 * at + 1 < this.size) {
			int child = 2 * at + 1;
			if (child + 1 < this.size && this.before(this.queue[child + 1], this.queue[child])) child++;
			if (!this.before(this.queue[child], last)) break;
			this.queue[at] = this.queue[child];
			at = child;
		}
		this.queue[at] = last;
		return result;
	}

	private boolean before(int first, int second) {
		int byPass = Float.compare(this.passes[first], this.passes[second]);
		return byPass < 0 || byPass == 0 && first < second;
	}

	private static int edge(Bounds bounds, int x, int z) {
		int width = bounds.x1() - bounds.x0(), depth = bounds.z1() - bounds.z0();
		if (z == 0) return x;
		if (width == 1) return z;
		if (z == depth - 1) return width + 2 * (depth - 2) + x;
		return width + 2 * (z - 1) + (x == 0 ? 0 : 1);
	}
}
