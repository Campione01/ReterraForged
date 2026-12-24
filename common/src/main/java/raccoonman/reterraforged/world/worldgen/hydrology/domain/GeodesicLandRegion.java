package raccoonman.reterraforged.world.worldgen.hydrology.domain;

import java.util.Arrays;
import java.util.Objects;
import java.util.function.IntToLongFunction;
import java.util.function.IntUnaryOperator;
import java.util.function.LongConsumer;

/** Immutable closed 16-grid LAND component and its geodesic nearest-source labels. */
public final class GeodesicLandRegion {
	public static final int FINE_SPACING = FineLandComponents.FINE_SPACING;
	public static final int COARSE_SPACING = FineLandComponents.COARSE_SPACING;
	static final int RATIO = COARSE_SPACING / FINE_SPACING;
	static final int MIN_GRID = Integer.MIN_VALUE / FINE_SPACING, MAX_GRID = Integer.MAX_VALUE / FINE_SPACING;
	static final int[][] STEPS = {{-1, 0}, {0, -1}, {0, 1}, {1, 0}};
	private static final long ROW = 1L << Integer.SIZE; // packed step between (x, z) and (x+1, z)
	private static final CanonicalLandmassResolver.Limits LIMITS = CanonicalLandmassResolver.Limits.PRODUCTION;

	private final long[] sources;
	/** The nodes in storage order, as runs of one x with consecutive z: the first node of each, and its index with the node count behind the last. */
	private final long[] runStarts;
	private final int[] runNodes;
	/** The run of every {@link Runs#STRIDE}th node. */
	private final int[] runAt;
	private final Numbers labels, distances;
	private final HydrologyBounds bounds;
	private final int anchorX, anchorZ;

	private GeodesicLandRegion(Runs nodes, long[] sources, int[] labels, int[] distances, HydrologyBounds bounds, long anchor) {
		this.runStarts = Arrays.copyOf(nodes.starts, nodes.runs);
		this.runNodes = Arrays.copyOf(nodes.firsts, nodes.runs + 1);
		this.runNodes[nodes.runs] = nodes.count;
		this.runAt = nodes.at;
		this.sources = sources;
		this.labels = Numbers.of(labels);
		this.distances = Numbers.of(distances);
		this.bounds = bounds;
		this.anchorX = x(anchor) * FINE_SPACING;
		this.anchorZ = z(anchor) * FINE_SPACING;
	}

	/** Takes the tables over: one that cannot be packed stays the given array. The nodes are ascending. */
	static GeodesicLandRegion completed(long[] nodes, long[] sources, int[] labels, int[] distances, HydrologyBounds bounds, long anchor) {
		var runs = new Runs(nodes.length);
		for (long node : nodes) runs.add(node);
		return new GeodesicLandRegion(runs, sources, labels, distances, bounds, anchor);
	}

	public int nodeCount() { return this.runNodes[this.runStarts.length]; }
	/** Natural signed-long storage order of packed 16-GRID coordinates. */
	public long node(int index) {
		int run = this.runAt[Objects.checkIndex(index, nodeCount()) / Runs.STRIDE];
		while (this.runNodes[run + 1] <= index) run++;
		return this.runStarts[run] + (index - this.runNodes[run]);
	}
	public int coarseSourceCount() { return this.sources.length; }
	/** Packed 256-GRID coordinates in signed (x,z) source preference order. */
	public long coarseSource(int ordinal) { return this.sources[ordinal]; }
	public int sourceOrdinalAtNode(int index) { return this.labels.get(index); }
	public int distanceStepsAtNode(int index) { return this.distances.get(index); }
	/** Returns -1 for a node not in this mask. Arguments are 16-grid coordinates, not blocks. */
	public int indexOfFine(int gridX, int gridZ) {
		long node = pack(gridX, gridZ);
		int run = Arrays.binarySearch(this.runStarts, node);
		if (run < 0) run = -run - 2; // the last run that starts before the node
		return run < 0 ? -1 : indexIn(run, node);
	}

	/** The index of a node that no earlier run holds, or -1 when this run does not hold it either. */
	private int indexIn(int run, long node) {
		long ahead = node - this.runStarts[run];
		int first = this.runNodes[run];
		return ahead >= 0 && ahead < this.runNodes[run + 1] - first ? first + (int) ahead : -1;
	}

	private long lastNode(int run) { return this.runStarts[run] + (this.runNodes[run + 1] - this.runNodes[run] - 1); }
	public HydrologyBounds bounds() { return this.bounds; }
	public int anchorBlockX() { return this.anchorX; }
	public int anchorBlockZ() { return this.anchorZ; }
	/** The size with plain tables. The packed ones take a quarter of it, but what a cache accepts and refuses follows this figure. */
	public long retainedBytes() { return bytesFor(nodeCount(), this.sources.length); }
	static long bytesFor(int nodes, int sources) { return 192L + 16L * nodes + 8L * sources; }

	/** Defensively copies restored arrays. Indexed restore below avoids the extra copy for a codec. */
	public static GeodesicLandRegion restore(long[] nodes, long[] sources, int[] labels, int[] distances) {
		Objects.requireNonNull(nodes);
		Objects.requireNonNull(sources);
		if (labels.length != nodes.length || distances.length != nodes.length) throw malformed("inconsistent table lengths");
		return restore(nodes.length, sources.length, i -> nodes[i], i -> sources[i], i -> labels[i], i -> distances[i], ignored -> {});
	}

	/** Reads each indexed table once into private storage, after enforcing fixed counts and reporting peak bytes to the caller. */
	public static GeodesicLandRegion restore(int nodeCount, int sourceCount, IntToLongFunction nodeAt, IntToLongFunction sourceAt,
		IntUnaryOperator labelAt, IntUnaryOperator distanceAt, LongConsumer requireBytes) {
		if (nodeCount < 1 || nodeCount > LIMITS.maxFineRegionNodes() || sourceCount < 0 || sourceCount > nodeCount) {
			throw malformed("invalid node/source count");
		}
		requireBytes.accept(bytesFor(nodeCount, sourceCount) + 64L + 5L * nodeCount);
		var nodes = new Runs(nodeCount);
		long[] sources = new long[sourceCount];
		int[] labels = new int[nodeCount], distances = new int[nodeCount];
		long anchor = 0, previous = 0;
		int minX = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE, maxX = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
		int zeroes = 0;
		for (int i = 0; i < sourceCount; i++) {
			long source = sourceAt.applyAsLong(i);
			int min = MIN_GRID / RATIO, max = MAX_GRID / RATIO;
			if (x(source) < min || x(source) > max || z(source) < min || z(source) > max
				|| i > 0 && NearestCoarseLand.compareSigned(sources[i - 1], source) >= 0) throw malformed("invalid source order or coordinate");
			sources[i] = source;
		}
		for (int i = 0; i < nodeCount; i++) {
			long node = nodeAt.applyAsLong(i);
			if (x(node) < MIN_GRID || x(node) > MAX_GRID || z(node) < MIN_GRID || z(node) > MAX_GRID
				|| i > 0 && previous >= node) throw malformed("invalid node order, duplicate or coordinate");
			nodes.add(node);
			previous = node;
			int label = labels[i] = labelAt.applyAsInt(i), distance = distances[i] = distanceAt.applyAsInt(i);
			boolean coarse = onCoarseGrid(node);
			if (sourceCount == 0) {
				if (label != -1 || distance != -1 || coarse) throw malformed("source-free component has a source or label");
			} else {
				if (label < 0 || label >= sourceCount || distance < 0 || distance >= nodeCount || (distance == 0) != coarse) {
					throw malformed("invalid source ordinal or distance");
				}
				if (coarse) {
					if (sources[label] != coarseOf(node)) throw malformed("zero-distance node is not its source");
					zeroes++;
				}
			}
			if (i == 0 || NearestCoarseLand.compareSigned(node, anchor) < 0) anchor = node;
			minX = Math.min(minX, x(node)); minZ = Math.min(minZ, z(node));
			maxX = Math.max(maxX, x(node)); maxZ = Math.max(maxZ, z(node));
		}
		if (zeroes != sourceCount || (long) (maxX - minX) * FINE_SPACING > LIMITS.maxExtentBlocks()
			|| (long) (maxZ - minZ) * FINE_SPACING > LIMITS.maxExtentBlocks()) throw malformed("source missing or extent exceeded");
		var region = new GeodesicLandRegion(nodes, sources, labels, distances, new HydrologyBounds(minX * FINE_SPACING, minZ * FINE_SPACING,
			maxX * FINE_SPACING, maxZ * FINE_SPACING), anchor);
		region.verifyClosedMask();
		return region;
	}

	/** Verifies the finite certificate without another multi-source BFS or another set of label/distance tables. */
	private void verifyClosedMask() {
		// The search visits the cells in the order that decides which defect is named.
		if (!closedInStorageOrder()) searchClosedMask();
	}

	/**
	 * Accepts exactly the masks that searchClosedMask accepts, in one pass. The wanted x-1 and x+1 neighbours rise with the
	 * storage order, so one cursor each finds them; a row stores z = -1 last and z = 0 first, so that step needs a lookup.
	 */
	private boolean closedInStorageOrder() {
		int runs = this.runStarts.length;
		int[] parent = new int[runs];
		for (int run = 0; run < runs; run++) parent[run] = run;
		int components = runs, firstRunOfRow = 0, westRun = 0, eastRun = 0;
		for (int run = 0; run < runs; run++) {
			long start = this.runStarts[run];
			int first = this.runNodes[run], end = this.runNodes[run + 1], joinedWest = -1;
			if (run > 0 && x(this.runStarts[run - 1]) != x(start)) firstRunOfRow = run;
			for (int i = first; i < end; i++) {
				long node = start + (i - first);
				int z = z(node);
				while (lastNode(westRun) < node - ROW) westRun++;
				while (eastRun < runs && lastNode(eastRun) < node + ROW) eastRun++;
				int fromWest = indexIn(westRun, node - ROW);
				int fromEast = eastRun < runs ? indexIn(eastRun, node + ROW) : -1;
				int below = z == 0 ? indexOfFine(x(node), -1) : i > first ? i - 1 : -1;
				int above = z == -1 ? indexOfFine(x(node), 0) : i + 1 < end ? i + 1 : -1;
				int evidence = evidence(i, fromWest) | evidence(i, below) | evidence(i, above) | evidence(i, fromEast);
				if (evidence < 0 || evidence == 0 && this.distances.get(i) > 0) return false;
				if (fromWest >= 0 && joinedWest != westRun) {
					joinedWest = westRun;
					if (join(parent, run, westRun)) components--;
				}
				if (z == -1 && above >= 0 && join(parent, run, firstRunOfRow)) components--;
			}
		}
		return components == 1;
	}

	/** -1 refutes the label/distance of the cell, 1 is its geodesic predecessor, 0 says nothing; a neighbour of -1 is absent. */
	private int evidence(int cell, int neighbour) {
		if (neighbour < 0) return 0;
		int distance = this.distances.get(cell), candidate = this.distances.get(neighbour) + 1;
		if (candidate != distance) return candidate < distance ? -1 : 0;
		int label = this.labels.get(cell), other = this.labels.get(neighbour);
		return other < label ? -1 : other == label ? 1 : 0;
	}

	private static boolean join(int[] parent, int a, int b) {
		a = root(parent, a);
		b = root(parent, b);
		if (a == b) return false;
		parent[Math.max(a, b)] = Math.min(a, b);
		return true;
	}

	private static int root(int[] parent, int run) {
		while (parent[run] != run) run = parent[run] = parent[parent[run]];
		return run;
	}

	private void searchClosedMask() {
		int[] queue = new int[nodeCount()];
		boolean[] seen = new boolean[nodeCount()];
		int tail = 1;
		seen[0] = true;
		for (int head = 0; head < tail; head++) {
			int i = queue[head];
			long node = node(i);
			int label = this.labels.get(i), dist = this.distances.get(i);
			boolean predecessor = dist <= 0;
			for (int[] step : STEPS) {
				int j = indexOfFine(x(node) + step[0], z(node) + step[1]);
				if (j < 0) continue;
				if (!seen[j]) { seen[j] = true; queue[tail++] = j; }
				if (dist < 0) continue;
				int candidate = this.distances.get(j) + 1;
				if (candidate < dist || candidate == dist && this.labels.get(j) < label) throw malformed("nonwinning label/distance");
				if (candidate == dist && this.labels.get(j) == label) predecessor = true;
			}
			if (!predecessor) throw malformed("label has no geodesic predecessor");
		}
		if (tail != nodeCount()) throw malformed("disconnected region mask");
	}

	static boolean onCoarseGrid(long node) { return x(node) % RATIO == 0 && z(node) % RATIO == 0; }
	static long coarseOf(long node) { return pack(x(node) / RATIO, z(node) / RATIO); }
	static long fineOf(long coarse) { return pack(x(coarse) * RATIO, z(coarse) * RATIO); }
	static long pack(int x, int z) { return HydrologyDomainDescriptor.pack(x, z); }
	static int x(long p) { return HydrologyDomainDescriptor.unpackX(p); }
	static int z(long p) { return HydrologyDomainDescriptor.unpackZ(p); }
	private static IllegalArgumentException malformed(String reason) { return new IllegalArgumentException("Invalid geodesic region: " + reason); }

	/** Collects ascending nodes. The key after (x-1, -1) is (x, 0), which is no neighbour of it, so z = 0 always starts a run. */
	private static final class Runs {
		static final int STRIDE = 64;
		private final int[] at;
		private long[] starts = new long[16];
		private int[] firsts = new int[16];
		private int runs, count;
		private long next;

		Runs(int nodes) { this.at = new int[Math.ceilDiv(nodes, STRIDE)]; }

		void add(long node) {
			if (this.count == 0 || node != this.next || z(node) == 0) {
				if (this.runs == this.starts.length) {
					this.starts = Arrays.copyOf(this.starts, 2 * this.runs);
					this.firsts = Arrays.copyOf(this.firsts, 2 * this.runs);
				}
				this.starts[this.runs] = node;
				this.firsts[this.runs++] = this.count;
			}
			if (this.count % STRIDE == 0) this.at[this.count / STRIDE] = this.runs - 1;
			this.count++;
			this.next = node + 1;
		}
	}

	/** One number from -1 up for every node, two bytes each unless one of them needs more. */
	private static final class Numbers {
		private static final int PAGE_BITS = 16, PAGE = 1 << PAGE_BITS;
		private static final char NONE = Character.MAX_VALUE;
		private final char[][] narrow;
		private final int[] wide;

		private Numbers(char[][] narrow, int[] wide) {
			this.narrow = narrow;
			this.wide = wide;
		}

		static Numbers of(int[] numbers) {
			for (int number : numbers) if (number < -1 || number >= NONE) return new Numbers(null, numbers);
			var pages = new char[Math.ceilDiv(numbers.length, PAGE)][];
			for (int page = 0; page < pages.length; page++) {
				int from = page * PAGE;
				var copy = new char[Math.min(PAGE, numbers.length - from)];
				for (int i = 0; i < copy.length; i++) copy[i] = (char) numbers[from + i];
				pages[page] = copy;
			}
			return new Numbers(pages, null);
		}

		int get(int index) {
			if (this.narrow == null) return this.wide[index];
			char number = this.narrow[index >>> PAGE_BITS][index & PAGE - 1];
			return number == NONE ? -1 : number;
		}
	}
}
