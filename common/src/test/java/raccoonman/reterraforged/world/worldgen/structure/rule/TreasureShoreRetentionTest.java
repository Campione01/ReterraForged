package raccoonman.reterraforged.world.worldgen.structure.rule;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

import net.minecraft.world.level.ChunkPos;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainType;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.TestTiles;

class TreasureShoreRetentionTest {
	@Test
	void biomeCheckKeepsTheCenterTileEvenIfTheKeyHasBeenReused() throws Exception {
		TestContexts.bootstrapMinecraft();
		var context = TestContexts.cached(14);
		try {
			var rules = new CacheMatrixStructureProbe();
			ChunkPos p = new ChunkPos(973, -1472);
			int x = p.getMiddleBlockX(), z = p.getMiddleBlockZ();
			// Give two test-owned generations of the same key opposite shore verdicts.
			var generations = new AtomicInteger();
			TestTiles.edit(context, tile -> {
				boolean first = generations.getAndIncrement() == 0;
				Cell center = tile.lookup(x, z);
				center.terrain = first ? TerrainType.ISLAND_BEACH : TerrainType.COAST;
				center.height = first ? context.levels.water(8) : Math.nextUp(context.levels.water(8));
			});
			var first = rules.treasureBiomes(context, p, biome -> false);
			var tile = context.cache.provideAtChunkIfPresent(p.x, p.z);
			assertNotNull(tile, "the tile must be acquired before the center height query");
			assertTrue(first.test(null));
			TestTiles.finishReaders(context.cache, context.cache.chunkToTile(p.x), context.cache.chunkToTile(p.z));
			assertNull(context.cache.provideAtChunkIfPresent(p.x, p.z));
			var replacement = context.cache.provideAtChunk(p.x, p.z);
			assertNotSame(tile, replacement);
			assertEquals(2, generations.get());
			assertTrue(first.test(null), "the original start must keep its own shore");
			assertFalse(rules.treasureBiomes(context, p, biome -> false).test(null));
			assertTrue(rules.treasureBiomes(context, p, biome -> true).test(null), "a vanilla acceptance is sufficient");
		} finally {
			context.close();
		}
	}
}
