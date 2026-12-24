package raccoonman.reterraforged.world.worldgen.surface.fluvial;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Locale;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.densityfunction.CellSampler;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.RealIslandFixture;

/**
 * Terrain at tile edges by cache state (item D, measured, nothing fixed). The noise stage of a chunk samples the height at the cell
 * corners of the next chunk (x0 + 16 and z0 + 16) through the cell sampler's 2D cache, which reads a cell outside the chunk from its
 * tile only while that tile is cached and otherwise from the uncached path, which runs the overlay but not the tile filters. Here,
 * for every chunk of the real island's box whose next chunk in x lies in the next tile, HEIGHT at (x0 + 16, z0 + 4k) with that tile
 * missing and present, by the kind of cell: absolute (the overlay sets the height: water and its banks), relative (owned, height
 * from the base plus the overlay's correction) and unowned. Absolute cells must not differ; the others are counted and printed.
 */
class RealIslandTileEdgeHeightTest {
	static final int TILE_CHUNKS = 1 << TestContexts.TILE_SIZE;

	@Test
	void heightsAtTheNextTilesCornersByCacheState() {
		RealIslandFixture f = RealIslandFixture.get();
		GeneratorContext missing = f.context(), present = f.context();
		try {
			int[] count = new int[3], differ = new int[3];
			double[] largest = new double[3], sum = new double[3];
			CellSampler.Cache2d a = new CellSampler.Cache2d(), b = new CellSampler.Cache2d();
			int minChunkX = f.box[0] >> 4, maxChunkX = f.box[2] >> 4, minChunkZ = f.box[1] >> 4, maxChunkZ = f.box[3] >> 4;
			// One row of tiles at a time: the row's tiles are dropped before the next row is loaded.
			java.util.Set<Long> provided = new java.util.LinkedHashSet<>();
			for (int cz = minChunkZ; cz <= maxChunkZ; cz++) {
				if (Math.floorMod(cz, TILE_CHUNKS) == 0) {
					RealIslandCacheMatrixTest.dropAll(present.cache, provided);
					provided.clear();
				}
				for (int cx = minChunkX; cx <= maxChunkX; cx++) {
					if (Math.floorMod(cx, TILE_CHUNKS) != TILE_CHUNKS - 1) {
						continue;
					}
					present.cache.provideAtChunk(cx + 1, cz);
					provided.add(net.minecraft.world.level.ChunkPos.asLong((cx + 1) >> TestContexts.TILE_SIZE, cz >> TestContexts.TILE_SIZE));
					int x = (cx + 1) << 4;
					for (int k = 0; k < 4; k++) {
						int z = (cz << 4) + 4 * k;
						Cell without = a.getAndUpdate(missing.lookup, x, z, false);
						float h0 = without.height;
						boolean absolute = without.erosionMask;
						boolean owned = f.overlay.owns(x, z);
						Cell with = b.getAndUpdate(present.lookup, x, z, false);
						int kind = absolute ? 0 : owned ? 1 : 2;
						double blocks = Math.abs(h0 - with.height) * f.levels.worldHeight;
						count[kind]++;
						if (blocks > 0.0) {
							differ[kind]++;
							sum[kind] += blocks;
							largest[kind] = Math.max(largest[kind], blocks);
						}
					}
				}
			}
			String[] names = { "absolute", "relative", "unowned" };
			StringBuilder text = new StringBuilder("[tile edge] HEIGHT at the next tile's corners, missing against present:");
			for (int kind = 0; kind < 3; kind++) {
				text.append(String.format(Locale.ROOT, " %s %d of %d differ (mean %.2f, largest %.2f blocks);", names[kind], differ[kind], count[kind],
					differ[kind] == 0 ? 0.0 : sum[kind] / differ[kind], largest[kind]));
			}
			System.out.println(text);
			assertTrue(count[0] > 0 && count[1] + count[2] > 0, "no corner of each kind");
			assertTrue(differ[1] + differ[2] > 0, "the two paths gave the same heights everywhere: the tile was not missing");
			assertEquals(0, differ[0], "absolute cells differ by cache state");
		} finally {
			missing.close();
			present.close();
		}
	}
}
