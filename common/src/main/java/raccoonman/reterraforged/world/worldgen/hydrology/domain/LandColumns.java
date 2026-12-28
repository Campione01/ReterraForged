package raccoonman.reterraforged.world.worldgen.hydrology.domain;

import java.util.Arrays;

import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;

/** One thread's reader of LAND for many columns at once. It answers for each column as the terrain's own sample does. */
@FunctionalInterface
interface LandColumns {
	/** The most columns of one question. */
	int MOST = 128;

	/** Tells for the first {@code count} columns, in block coordinates, whether they are LAND. */
	void read(int[] blockX, int[] blockZ, int count, boolean[] land, LandHeights.Page page);

	static LandColumns of(TerrainSurfaceSampler terrain) {
		if (terrain instanceof TerrainSurfaceSampler.HeightmapSampler sampler) return batched(sampler.heightmap());
		var sample = new TerrainSurfaceSampler.Sample();
		return (blockX, blockZ, count, land, page) -> {
			for (int i = 0; i < count; i++) {
				terrain.sample(blockX[i], blockZ[i], sample);
				land[i] = sample.land();
			}
		};
	}

	/** Keeps a terrain batch and {@link #MOST} cells, within what {@code TerrainBatch.MAX_BYTES} counts for them. */
	private static LandColumns batched(Heightmap map) {
		var batch = map.terrainBatch(MOST);
		var cells = new Cell[MOST];
		Arrays.setAll(cells, i -> map.coastalProfile() == null ? new Cell() : new Cell.GeometrySample());
		float[] xs = new float[MOST], zs = new float[MOST];
		float shallowOcean = map.controlPoints().shallowOcean, water = map.levels().water;
		var sample = new TerrainSurfaceSampler.Sample();
		return (blockX, blockZ, count, land, page) -> {
			for (int i = 0; i < count; i++) {
				cells[i].reset();
				xs[i] = blockX[i];
				zs[i] = blockZ[i];
			}
			batch.surface(cells, xs, zs, count);
			map.finishSeabed(cells, count);
			for (int i = 0; i < count; i++) {
				land[i] = sample.set(cells[i].continentEdge, cells[i].height, shallowOcean, water, 0, 0).land();
				if (page != null && land[i]) {
					page.put(blockX[i], blockZ[i], cells[i].height, cells[i].continentX, cells[i].continentZ);
				}
			}
			batch.reset();
		};
	}
}
