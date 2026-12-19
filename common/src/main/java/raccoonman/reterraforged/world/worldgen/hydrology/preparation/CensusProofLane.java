package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.util.Arrays;

import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.CensusTerrainBatch;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.InlandTerrainBounds;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Reason;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Refusal;

import static raccoonman.reterraforged.world.worldgen.hydrology.preparation.NativeAdaptiveTerrain.RAW_FOREIGN;
import static raccoonman.reterraforged.world.worldgen.hydrology.preparation.NativeAdaptiveTerrain.RAW_LAND;
import static raccoonman.reterraforged.world.worldgen.hydrology.preparation.NativeAdaptiveTerrain.RAW_SEA;

/** One worker's scratch, valid through a whole 32-square traversal, including its contour. */
final class CensusProofLane {
	private static final int SIDE = 16, AREA = SIDE * SIDE;
	// Cell and reference <= 320 B. Last 16 KiB covers coordinates, heights, raw state,
	// frontier, counters and array headers. The binding and affine family are per lane.
	static final long BYTES = 320L * AREA + (80L + 16L) * 1024 + InlandTerrainBounds.Query.RETAINED_BYTES;
	static final byte UNKNOWN = -1;
	private static final byte QUEUED = -2;
	private static final int[] AXIS = {0, 4, 8, 12, 15};

	private final InlandTerrainBounds.Query query;
	private final CensusTerrainBatch batch;
	private final Cell[] cells = new Cell[AREA];
	private final float[] xs = new float[AREA], zs = new float[AREA];
	private final int[] queue = new int[AREA];
	private final int waterY, units;
	private final float water, shallow;
	private final boolean trace;
	private final PreparationLattice grid;
	private final float[] elevations;
	private int left, top, head, tail;
	private long sea, land, exact, traced, edges;
	final float[] heights = new float[AREA];
	final byte[] raw = new byte[AREA];

	CensusProofLane(Heightmap map, CensusMode mode, PreparationLattice grid, float[] elevations) {
		this.query = InlandTerrainBounds.newQuery(map);
		this.batch = new CensusTerrainBatch(map, AREA);
		for (int i = 0; i < AREA; i++) this.cells[i] = map.coastalProfile() == null ? new Cell() : new Cell.GeometrySample();
		this.units = map.levels().worldHeight;
		this.waterY = map.levels().waterY;
		this.water = map.levels().water;
		this.shallow = map.controlPoints().shallowOcean;
		this.trace = mode == CensusMode.CONTOUR;
		this.grid = grid;
		this.elevations = elevations;
	}

	// Elevations rank the cost of a proof attempt only. A sign is never copied from this grid.
	private int band(int x, int z, int side) {
		if (this.grid == null) return 3;
		int step = this.grid.spacing();
		int first = Math.ceilDiv(x - this.grid.originX(), step);
		int last = (x - this.grid.originX() + side - 1) / step;
		int end = (z - this.grid.originZ() + side - 1) / step;
		float lo = Float.POSITIVE_INFINITY, hi = Float.NEGATIVE_INFINITY;
		for (int j = Math.ceilDiv(z - this.grid.originZ(), step); j <= end; j++) {
			for (int i = first; i <= last; i++) {
				float h = this.elevations[j * this.grid.width() + i] - this.waterY;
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
		if (full && this.band(x, z, 32) >= 2) return this.prove(x, z, 32);
		this.query.skipParent();
		return UNKNOWN;
	}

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
			int band = this.band(x, z, SIDE);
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

	private void flush(boolean march) {
		int end = this.tail, n = end - this.head;
		if (n == 0) return;
		for (int i = 0; i < n; i++) {
			int p = this.queue[this.head + i];
			this.xs[i] = this.left + (p & 15);
			this.zs[i] = this.top + (p >> 4);
			this.cells[i].reset();
		}
		this.batch.lattice(this.cells, this.xs, this.zs, n);
		this.exact += n;
		if (march) this.traced += n;
		for (int i = 0; i < n; i++) {
			int p = this.queue[this.head++];
			Cell sample = this.cells[i];
			if (!Float.isFinite((float) (sample.height * (double) this.units))) {
				throw new Refusal(Reason.MISSING_SURFACE, "nonfinite native terrain at " + (this.left + (p & 15)) + ", " + (this.top + (p >> 4)));
			}
			this.heights[p] = sample.height;
			this.raw[p] = sample.height <= this.water ? RAW_SEA : sample.continentEdge > this.shallow ? RAW_LAND : RAW_FOREIGN;
			if (march) this.reveal(p);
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
		metrics.heightReads += this.exact;
		metrics.contourReads += this.traced;
		metrics.contourEdges += this.edges;
		this.sea = this.land = this.exact = this.traced = this.edges = 0;
	}
}
