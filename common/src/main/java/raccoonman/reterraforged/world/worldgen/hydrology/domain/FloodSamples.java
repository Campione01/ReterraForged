package raccoonman.reterraforged.world.worldgen.hydrology.domain;

import static raccoonman.reterraforged.world.worldgen.hydrology.domain.GeodesicLandRegion.FINE_SPACING;
import static raccoonman.reterraforged.world.worldgen.hydrology.domain.LandGrid.SHIFT;
import static raccoonman.reterraforged.world.worldgen.hydrology.domain.LandGrid.SIDE;

import java.util.Arrays;

import org.jetbrains.annotations.Nullable;

import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.InlandTerrainBounds;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.TerrainBatch;

/** One flooding thread's unanswered LAND questions. The memo remains available for callers that need full heights. */
final class FloodSamples {
	private static final int LANES = 256;
	private static final int BOX = 8;
	// Within SCOPE_MEMO_BYTES: TerrainBatch.MAX_BYTES + 320 bytes per cell + 8 KiB for lanes and answers.

	private final Heightmap map;
	private final @Nullable Runnable checkpoint;
	private final TerrainBatch batch;
	private final Cell[] cells = new Cell[LANES];
	private final float[] xs = new float[LANES], zs = new float[LANES];
	private final boolean[] dry = new boolean[LANES];
	private final LandGrid.Tile[] tiles = new LandGrid.Tile[LANES];
	private final int[] bits = new int[LANES];
	private int count;
	long samples;

	private static @Nullable Heightmap nativeMap(TerrainSurfaceSampler sampler) {
		if (sampler instanceof TerrainSurfaceSampler.HeightmapSampler raw
			&& InlandTerrainBounds.oceanFor(raw.heightmap()) instanceof InlandTerrainBounds) {
			return raw.heightmap();
		}
		return null;
	}

	static boolean checked(TerrainSurfaceSampler local) {
		return local instanceof TerrainSampleMemo memo
			&& memo.delegate() instanceof CanonicalLandmassResolver.CheckedTerrain caller
			&& nativeMap(caller.terrain()) != null;
	}

	static @Nullable FloodSamples of(TerrainSurfaceSampler local, @Nullable TerrainSurfaceSampler terrain) {
		if (!(local instanceof TerrainSampleMemo memo)) return null;
		if (terrain == null && memo.delegate() instanceof CanonicalLandmassResolver.CheckedTerrain caller
			&& caller.terrain() instanceof TerrainSurfaceSampler.HeightmapSampler raw) {
			return new FloodSamples(raw.heightmap(), caller.beforeSample());
		}
		Heightmap map = memo.delegate() == terrain ? nativeMap(terrain) : null;
		return map == null ? null : new FloodSamples(map, null);
	}

	private FloodSamples(Heightmap map, @Nullable Runnable checkpoint) {
		this.map = map;
		this.checkpoint = checkpoint;
		this.batch = map.terrainBatch(LANES);
		Arrays.setAll(this.cells, i -> map.coastalProfile() == null ? new Cell() : new Cell.GeometrySample());
	}

	// Cover exactly the extreme sample coordinates, including the high one. Neither proof
	// says anything about heights. Shore and outlet observations still take their own samples.
	private void survey(LandTileFlood.Cell cell, int x, int z, int square) {
		int left = (cell.tx * SIDE + (x & -BOX)) * FINE_SPACING;
		int top = (cell.tz * SIDE + (z & -BOX)) * FINE_SPACING;
		int span = (BOX - 1) * FINE_SPACING + 1;
		if (InlandTerrainBounds.provesDryLand(this.map, left, top, left + span, top + span)) cell.dry |= square;
		else if (this.map.oceanCoverage().submerged(left, top, left + span, top + span)) cell.submerged |= square;
		cell.surveyed |= square;
	}

	int read(LandTileFlood.Cell cell, int[] missing, LandTileFlood.Owner owner) {
		int taken = 0;
		for (int z = 0; z < SIDE; z++) {
			for (int row = missing[z]; row != 0; row &= row - 1) {
				int x = Integer.numberOfTrailingZeros(row);
				int bit = z << SHIFT | x;
				if (cell.tile.known(bit)) continue;
				owner.stopIfAsked();
				if (this.checkpoint != null) this.checkpoint.run();
				taken++;
				int square = 1 << (z / BOX * (SIDE / BOX) + x / BOX);
				if ((cell.surveyed & square) == 0) survey(cell, x, z, square);
				if (((cell.dry | cell.submerged) & square) != 0) {
					cell.tile.set(bit, (cell.dry & square) != 0);
					continue;
				}
				int i = this.count++;
				this.tiles[i] = cell.tile;
				this.bits[i] = bit;
				this.xs[i] = (cell.tx * SIDE + x) * FINE_SPACING;
				this.zs[i] = (cell.tz * SIDE + z) * FINE_SPACING;
				if (this.count == LANES) flush();
			}
		}
		return taken;
	}

	void flush() {
		if (this.count == 0) return;
		for (int i = 0; i < this.count; i++) this.cells[i].reset();
		this.batch.ownership(this.cells, this.xs, this.zs, this.count, this.dry);
		for (int i = 0; i < this.count; i++) this.tiles[i].set(this.bits[i], this.dry[i]);
		this.samples += this.count;
		this.count = 0;
	}
}
