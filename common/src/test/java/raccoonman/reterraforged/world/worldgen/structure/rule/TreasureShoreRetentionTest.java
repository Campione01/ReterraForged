package raccoonman.reterraforged.world.worldgen.structure.rule;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import net.minecraft.world.level.ChunkPos;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainType;

class TreasureShoreRetentionTest {
	@Test
	void biomeCheckKeepsTheCenterTileEvenIfTheKeyHasBeenReused() throws Exception {
		TestContexts.bootstrapMinecraft();
		var context = TestContexts.cached(14);
		try {
			var rules = new CacheMatrixStructureProbe();
			ChunkPos p = new ChunkPos(973, -1472);
			int x = p.getMiddleBlockX(), z = p.getMiddleBlockZ();
			var first = rules.treasureBiomes(context, p, biome -> false);
			var tile = context.cache.provideAtChunkIfPresent(p.x, p.z);
			assertNotNull(tile, "the tile must be acquired before the center height query");
			// Give two test-owned generations of the same key opposite shore verdicts.
			Cell center = tile.lookup(x, z);
			center.terrain = TerrainType.ISLAND_BEACH;
			center.height = context.levels.water(8);
			assertTrue(first.test(null));
			for (int i = 0; i < 64; i++) context.cache.dropAtChunk(p.x, p.z);
			assertNull(context.cache.provideAtChunkIfPresent(p.x, p.z));
			var replacement = context.cache.provideAtChunk(p.x, p.z);
			assertNotSame(tile, replacement);
			Cell next = replacement.lookup(x, z);
			next.terrain = TerrainType.COAST;
			next.height = Math.nextUp(context.levels.water(8));
			assertTrue(first.test(null), "the original start must keep its own shore");
			assertFalse(rules.treasureBiomes(context, p, biome -> false).test(null));
			assertTrue(rules.treasureBiomes(context, p, biome -> true).test(null), "a vanilla acceptance is sufficient");
		} finally {
			context.close();
		}
	}
}
