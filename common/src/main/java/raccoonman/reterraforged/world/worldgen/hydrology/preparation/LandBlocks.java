package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.util.Arrays;

import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.TerrainBatch;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.CanonicalLandmassResolver;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.GeodesicLandRegions;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainDescriptor;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.TerrainSurfaceSampler;

/**
 * One worker's LAND bits for searches that walk the ground column by column. It answers as TerrainSurfaceSampler.heightmap does,
 * but only whether a column is LAND. A dense block costs the batch less than the columns a search takes from it one by one.
 */
final class LandBlocks implements TerrainSurfaceSampler {
	private static final int SHIFT = 3, SIDE = 1 << SHIFT, AREA = SIDE * SIDE;
	// A search reaches 64 blocks to each side of its start.
	private static final int WINDOW_SHIFT = 4, WINDOW_MASK = (1 << WINDOW_SHIFT) - 1;
	private final TerrainBatch terrain;
	private final GeodesicLandRegions.LandBits grid;
	private final Cell[] cells = new Cell[AREA];
	private final boolean[] dry = new boolean[AREA];
	private final float[] xs = new float[AREA], zs = new float[AREA];
	private final long[] keys = new long[1 << 2 * WINDOW_SHIFT], land = new long[1 << 2 * WINDOW_SHIFT];
	private final boolean[] known = new boolean[1 << 2 * WINDOW_SHIFT];

	LandBlocks(Heightmap map, TerrainBatch terrain) {
		this(map, terrain, null);
	}

	LandBlocks(Heightmap map, TerrainBatch terrain, GeodesicLandRegions.LandBits grid) {
		this.terrain = terrain;
		this.grid = grid;
		Arrays.setAll(this.cells, i -> map.coastalProfile() == null ? new Cell() : new Cell.GeometrySample());
	}

	@Override public void sample(int x, int z, Sample output) {
		int column = x >> SHIFT, row = z >> SHIFT;
		int slot = (row & WINDOW_MASK) << WINDOW_SHIFT | column & WINDOW_MASK;
		long key = HydrologyDomainDescriptor.pack(column, row);
		if (!this.known[slot] || this.keys[slot] != key) {
			this.known[slot] = false;
			this.land[slot] = this.read(column << SHIFT, row << SHIFT);
			this.keys[slot] = key;
			this.known[slot] = true;
		}
		float land = this.land[slot] >>> ((z & SIDE - 1) << SHIFT | x & SIDE - 1) & 1;
		output.set(land, land, 0.5F, 0.5F, 0, 0);
	}

	private long read(int left, int top) {
		// Only the first column of an aligned 8-square can be on the 16-grid.
		int step = CanonicalLandmassResolver.CONNECTION_SPACING;
		int first = grid != null && left % step == 0 && top % step == 0 ? grid.peek(left / step, top / step) : -1;
		int skip = first < 0 ? 0 : 1;
		for (int i = skip; i < AREA; i++) {
			this.cells[i - skip].reset();
			this.xs[i - skip] = left + (i & SIDE - 1);
			this.zs[i - skip] = top + (i >> SHIFT);
		}
		this.terrain.ownership(this.cells, this.xs, this.zs, AREA - skip, this.dry);
		long bits = first == 1 ? 1L : 0L;
		for (int i = skip; i < AREA; i++) if (this.dry[i - skip]) bits |= 1L << i;
		return bits;
	}
}
