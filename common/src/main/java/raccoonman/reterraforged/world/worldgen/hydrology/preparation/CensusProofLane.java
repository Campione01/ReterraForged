package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.util.Arrays;

import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.TerrainBatch;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.InlandTerrainBounds;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Reason;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Refusal;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologyInput;

import static raccoonman.reterraforged.world.worldgen.hydrology.preparation.NativeAdaptiveTerrain.RAW_FOREIGN;
import static raccoonman.reterraforged.world.worldgen.hydrology.preparation.NativeAdaptiveTerrain.RAW_LAND;
import static raccoonman.reterraforged.world.worldgen.hydrology.preparation.NativeAdaptiveTerrain.RAW_SEA;

/** One worker's scratch, valid through a whole 32-square traversal, including its contour. */
final class CensusProofLane implements RawHeightPages.Evaluator {
	private static final int SIDE = 16;
	static final int AREA = SIDE * SIDE;
	// Cell and reference <= 320 B. The 16 KiB cover coordinates, heights, raw state,
	// frontier, counters and array headers. The binding and affine family are per lane.
	static final long BYTES = 320L * AREA + TerrainBatch.MAX_BYTES + 16L * 1024 + InlandTerrainBounds.Query.RETAINED_BYTES;
	static final byte UNKNOWN = -1;
	private static final byte QUEUED = -2;
	private static final int[] AXIS = {0, 4, 8, 12, 15};

	private final InlandTerrainBounds.Query query;
	private final TerrainBatch batch;
	private final RawHeightPages.Access pages;
	private final LatticeSampler.Sampled sampled;
	private int publishing;
	private int tileX0, tileZ0, tileX1, tileZ1;
	private HeightPageLease held;
	private final Cell[] cells = new Cell[AREA];
	private final float[] xs = new float[AREA], zs = new float[AREA];
	private final int[] queue = new int[AREA];
	private final int waterY, units;
	private final float water, shallow;
	private final boolean trace;
	private final PreparationLattice grid;
	private final float[] elevations;
	private int left, top, head, tail;
	private long sea, land, exact, reused, traced, edges;
	final float[] heights = new float[AREA];
	final byte[] raw = new byte[AREA];

	CensusProofLane(Heightmap map, CensusMode mode, PreparationLattice grid, float[] elevations,
			RawHeightPages.Access pages, LatticeSampler.Sampled sampled) {
		this.sampled = sampled;
		this.query = InlandTerrainBounds.newQuery(map);
		this.batch = map.terrainBatch(AREA);
		this.pages = pages;
		for (int i = 0; i < AREA; i++) this.cells[i] = map.coastalProfile() == null ? new Cell() : new Cell.GeometrySample();
		this.units = map.levels().worldHeight;
		this.waterY = map.levels().waterY;
		this.water = map.levels().water;
		this.shallow = map.controlPoints().shallowOcean;
		this.trace = mode == CensusMode.CONTOUR;
		this.grid = grid;
		this.elevations = elevations;
	}

	// Elevation is a scheduling hint only. A clipped tile can have no lattice point at all.
	int priority(int x, int z, int width, int depth) {
		if (this.grid == null) return 3;
		int step = this.grid.spacing();
		long dx = (long) x - this.grid.originX(), dz = (long) z - this.grid.originZ();
		long right = Math.min(this.grid.width(), Math.ceilDiv(dx + width, step));
		long end = Math.min(this.grid.height(), Math.ceilDiv(dz + depth, step));
		float lo = Float.POSITIVE_INFINITY, hi = Float.NEGATIVE_INFINITY;
		for (long j = Math.max(0, Math.ceilDiv(dz, step)); j < end; j++) {
			for (long i = Math.max(0, Math.ceilDiv(dx, step)); i < right; i++) {
				float h = this.elevations[(int) (j * this.grid.width() + i)] - this.waterY;
				lo = Math.min(lo, h);
				hi = Math.max(hi, h);
			}
		}
		if (lo <= 0 && hi > 0) return 0;
		float gap = Math.min(Math.abs(lo), Math.abs(hi));
		return gap < 1 ? 1 : gap < 3 ? 2 : 3;
	}

	private byte prove(int x, int z, int side) {
		return switch (this.query.waterline(x, z, side)) {
			case WATER -> RAW_SEA;
			case LAND -> RAW_LAND;
			default -> UNKNOWN;
		};
	}

	byte parent(int x, int z, boolean full) {
		if (this.query == null) return UNKNOWN;
		if (full && this.priority(x, z, 32, 32) >= 2) return this.prove(x, z, 32);
		this.query.skipParent();
		return UNKNOWN;
	}

	/** The tile whose squares follow. Its pages are pinned once, by the first exact column, until {@link #releasePages}:
	 * all workers meet at the pool's lock. */
	void begin(int x0, int z0, int x1, int z1) {
		this.tileX0 = x0;
		this.tileZ0 = z0;
		this.tileX1 = x1;
		this.tileZ1 = z1;
	}

	void releasePages() {
		var pinned = this.held;
		this.held = null;
		if (pinned != null) pinned.close();
	}

	/** One square of the tile. */
	void resolve(int x, int z, int width, int depth, byte parent) {
		this.left = x;
		this.top = z;
		this.head = this.tail = 0;
		Arrays.fill(this.heights, Float.NaN);
		Arrays.fill(this.raw, UNKNOWN);
		if (parent != UNKNOWN) {
			this.fill(0, SIDE, parent);
			return;
		}
		if (this.query != null && width == SIDE && depth == SIDE) {
			int band = this.priority(x, z, SIDE, SIDE);
			if (band > 0) {
				byte kind = this.prove(x, z, SIDE);
				if (kind != UNKNOWN) {
					this.fill(0, SIDE, kind);
					return;
				}
			} else {
				this.query.skip16();
			}
			this.query.skip8();
			if (band == 3) {
				int hits = 0;
				for (int row = 0; row < SIDE; row += 8) {
					for (int col = 0; col < SIDE; col += 8) {
						byte kind = this.prove(x + col, z + row, 8);
						if (kind == UNKNOWN) continue;
						this.fill(row * SIDE + col, 8, kind);
						hits++;
					}
				}
				if (hits == 4) return;
			}
			if (this.trace) {
				this.contour();
				return;
			}
		}
		for (int row = 0; row < depth; row++) {
			for (int col = 0; col < width; col++) this.request(row * SIDE + col);
		}
		this.flush(false);
	}

	private void fill(int start, int side, byte kind) {
		int count = 0;
		for (int row = 0; row < side; row++) {
			int at = start + row * SIDE;
			for (int i = at; i < at + side; i++) {
				if (this.raw[i] != UNKNOWN) continue;
				this.raw[i] = kind;
				count++;
			}
		}
		if (kind == RAW_SEA) this.sea += count;
		else this.land += count;
	}

	private void request(int p) {
		if (this.raw[p] != UNKNOWN) return;
		this.raw[p] = QUEUED;
		this.queue[this.tail++] = p;
	}

	// An owned F8 LAND candidate passed both the native height and shallow-edge
	// predicates. It grants no anchor or attachment. Excluded sites and foreign
	// land still need their own continentEdge. A grid elevation is never inverted.
	private byte sampledKind(int x, int z) {
		int dx = x - this.grid.originX(), dz = z - this.grid.originZ(), step = this.grid.spacing();
		if (dx % step != 0 || dz % step != 0) return UNKNOWN;
		int at = dz / step * this.grid.width() + dx / step;
		if (this.sampled.owned()[at] == 0) return UNKNOWN;
		return switch (this.sampled.nodeKind()[at]) {
			case HydrologyInput.OCEAN -> RAW_SEA;
			case HydrologyInput.LAND -> this.sampled.riverContinents().length == 0 ? UNKNOWN : RAW_LAND;
			default -> UNKNOWN;
		};
	}

	private boolean reuse(HeightPageLease held, int p, int x, int z) {
		byte kind = this.sampledKind(x, z);
		if (kind == UNKNOWN) return false;
		var view = held.view(x, z);
		var key = view.key();
		if (!view.valid(key, x, z)) return false;
		float value = Float.intBitsToFloat((int) view.bitsAt(key, x, z));
		this.requireFinite(value, x, z);
		int step = this.grid.spacing();
		int at = (z - this.grid.originZ()) / step * this.grid.width() + (x - this.grid.originX()) / step;
		if (Float.floatToRawIntBits(value * this.units) != Float.floatToRawIntBits(this.elevations[at])) {
			throw new IllegalStateException("Sampled height mismatch at " + x + ", " + z);
		}
		// A rounded block-space comparison can be tied at the waterline.
		if ((value <= this.water) != (kind == RAW_SEA)) return false;
		this.heights[p] = value;
		this.reused++;
		return true;
	}

	private void flush(boolean march) {
		int end = this.tail, n = end - this.head;
		if (n == 0) return;
		this.exact += n;
		if (march) this.traced += n;
		if (this.pages != null && this.held == null) this.held = this.pin();
		var held = this.held;
		int pending = 0;
		for (int i = this.head; i < end; i++) {
			int p = this.queue[i], x = this.left + (p & 15), z = this.top + (p >> 4);
			if (held != null && this.sampled != null && this.reuse(held, p, x, z)) continue;
			this.xs[pending] = x;
			this.zs[pending] = z;
			this.cells[pending++].reset();
		}
		if (pending != 0) this.batch.lattice(this.cells, this.xs, this.zs, pending);
		int i = 0;
		while (this.head < end) {
			int p = this.queue[this.head++];
			int x = this.left + (p & 15), z = this.top + (p >> 4);
			if (Float.isNaN(this.heights[p])) {
				Cell sample = this.cells[i];
				this.requireFinite(sample.height, x, z);
				this.raw[p] = sample.height <= this.water ? RAW_SEA : sample.continentEdge > this.shallow ? RAW_LAND : RAW_FOREIGN;
				if (this.pages != null) {
					this.publishing = i;
					float raw = held == null ? this.pages.raw(x, z, true, this) : held.raw(x, z, true, this);
					if (Float.floatToRawIntBits(raw) != Float.floatToRawIntBits(sample.height)) {
						throw new IllegalStateException("Raw height mismatch at " + x + ", " + z);
					}
				}
				this.heights[p] = sample.height;
				i++;
			} else {
				this.raw[p] = this.heights[p] <= this.water ? RAW_SEA : RAW_LAND;
			}
			if (march) this.reveal(p);
		}
	}

	/** Null while the pool is busy or too small. The next square asks again. */
	private HeightPageLease pin() {
		long nw = RawHeightKey.address(this.tileX0, this.tileZ0), se = RawHeightKey.address(this.tileX1 - 1, this.tileZ1 - 1);
		if (nw == se) return this.pages.pin(nw);
		return this.pages.pin(nw, RawHeightKey.address(this.tileX1 - 1, this.tileZ0),
			RawHeightKey.address(this.tileX0, this.tileZ1 - 1), se);
	}

	@Override public float evaluate(int x, int z) { return this.cells[this.publishing].height; }

	private void requireFinite(float value, int x, int z) {
		if (!Float.isFinite((float) (value * (double) this.units))) {
			throw new Refusal(Reason.MISSING_SURFACE, "nonfinite native terrain at " + x + ", " + z);
		}
	}

	// Coordinator only, after the terrain barrier. A certified sign cannot serve a height request.
	// The known height is this column's own exact one, or NaN to evaluate it here.
	// A known one stays out of a pool that cannot hold the lattice: each page is a file write under its lock.
	float point(int x, int z, float known, NativeCensusMetrics metrics) {
		if (!Float.isNaN(known) && !LatticeSampler.keepsHeights(this.grid, this.pages)) {
			metrics.heightReads++;
			metrics.fixedPinHeightReads++;
			return known;
		}
		RawHeightPages.Evaluator exact = (bx, bz) -> {
			float value = known;
			if (Float.isNaN(value)) {
				this.xs[0] = bx;
				this.zs[0] = bz;
				this.cells[0].reset();
				this.batch.lattice(this.cells, this.xs, this.zs, 1);
				value = this.cells[0].height;
				this.requireFinite(value, bx, bz);
			}
			metrics.heightReads++;
			metrics.fixedPinHeightReads++;
			return value;
		};
		return this.pages == null ? exact.evaluate(x, z) : this.pages.raw(x, z, true, exact);
	}

	/** Place at of the next {@link #readPins}; slot is where its height goes. */
	void queuePin(int at, int slot, int x, int z) {
		this.queue[at] = slot;
		this.xs[at] = x;
		this.zs[at] = z;
		this.cells[at].reset();
	}

	/** A height that cannot be read or is not finite is left out: the coordinator meets it again in row order. */
	void readPins(int count, float[] heights) {
		try {
			this.batch.lattice(this.cells, this.xs, this.zs, count);
		} catch (RuntimeException unread) {
			return;
		}
		for (int i = 0; i < count; i++) {
			float value = this.cells[i].height;
			if (Float.isFinite((float) (value * (double) this.units))) heights[this.queue[i]] = value;
		}
	}

	private void contour() {
		for (int z : AXIS) for (int x : AXIS) this.request(z * SIDE + x);
		this.flush(true);
		for (int a : AXIS) {
			for (int k = 1; k < AXIS.length; k++) {
				this.seed(a * SIDE + AXIS[k - 1], a * SIDE + AXIS[k], 1);
				this.seed(AXIS[k - 1] * SIDE + a, AXIS[k] * SIDE + a, SIDE);
			}
		}
		while (this.head < this.tail) this.flush(true);
		// Absence of a crossing says nothing about an enclosed island or channel.
		for (int z = 0; z < SIDE; z += 4) {
			for (int x = 0; x < SIDE; x += 4) {
				int p = z * SIDE + x, signs = 0, missing = 0;
				for (int i = 0; i < 16; i++) {
					byte kind = this.raw[p + (i >> 2) * SIDE + (i & 3)];
					if (kind == UNKNOWN) missing++;
					else signs |= kind == RAW_SEA ? 1 : 2;
				}
				if (missing == 0) continue;
				byte kind = signs == 3 ? UNKNOWN : this.prove(this.left + x, this.top + z, 4);
				if (kind != UNKNOWN) this.fill(p, 4, kind);
				else for (int i = 0; i < 16; i++) this.request(p + (i >> 2) * SIDE + (i & 3));
			}
		}
		this.flush(false);
	}

	private void seed(int a, int b, int step) {
		if ((this.raw[a] == RAW_SEA) == (this.raw[b] == RAW_SEA)) return;
		for (int p = a + step; p < b; p += step) this.request(p);
	}

	private void reveal(int p) {
		int x = p & 15, z = p >> 4;
		if (x > 0) this.march(p, p - 1, SIDE, z);
		if (x < 15) this.march(p, p + 1, SIDE, z);
		if (z > 0) this.march(p, p - SIDE, 1, x);
		if (z < 15) this.march(p, p + SIDE, 1, x);
	}

	// Visit both incident faces of an unlike unit edge, including all checkerboard branches.
	private void march(int a, int b, int step, int axis) {
		if (this.raw[b] < 0 || (this.raw[a] == RAW_SEA) == (this.raw[b] == RAW_SEA)) return;
		this.edges++;
		if (axis > 0) { this.request(a - step); this.request(b - step); }
		if (axis < 15) { this.request(a + step); this.request(b + step); }
	}

	void collect(NativeCensusMetrics metrics) {
		metrics.affineSeaColumns += this.sea;
		metrics.affineLandColumns += this.land;
		metrics.exactColumns += this.exact;
		metrics.heightReads += this.exact - this.reused;
		metrics.contourReads += this.traced;
		metrics.contourEdges += this.edges;
		this.sea = this.land = this.exact = this.reused = this.traced = this.edges = 0;
	}
}
