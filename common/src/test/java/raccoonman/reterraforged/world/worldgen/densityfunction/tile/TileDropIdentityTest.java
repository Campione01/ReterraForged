package raccoonman.reterraforged.world.worldgen.densityfunction.tile;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static raccoonman.reterraforged.world.worldgen.densityfunction.tile.TileCacheFixtures.CHUNK_X;
import static raccoonman.reterraforged.world.worldgen.densityfunction.tile.TileCacheFixtures.CHUNK_Z;

import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import raccoonman.reterraforged.concurrent.cache.Cache;
import raccoonman.reterraforged.concurrent.cache.CacheEntry;
import raccoonman.reterraforged.concurrent.cache.CacheManager;
import raccoonman.reterraforged.concurrent.cache.map.StampedBoundLongMap;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;

class TileDropIdentityTest {
	@Test
	void lastDropOnlyRemovesTheEntryItRead() throws Exception {
		TestContexts.bootstrapMinecraft();
		var context = TestContexts.cached(14);
		TileCache tiles = context.cache;
		try {
			Cache<?> original = TileCacheFixtures.cacheOf(tiles);
			original.close();
			CacheManager.remove(original);
			var cache = new Cache<CacheEntry<?>>(256, 1, 1, TimeUnit.DAYS, StampedBoundLongMap::new) {
				boolean replaceOnRead;
				Tile replacement;

				@Override
				public CacheEntry<?> get(long key) {
					CacheEntry<?> observed = super.get(key);
					if (this.replaceOnRead) {
						// Interleave eviction and regeneration after lookup, before drop can use its result.
						this.replaceOnRead = false;
						this.remove(key);
						this.replacement = tiles.provideAtChunk(CHUNK_X, CHUNK_Z);
					}
					return observed;
				}
			};
			TileCacheFixtures.replaceCache(tiles, cache);
			Tile first = tiles.provideAtChunk(CHUNK_X, CHUNK_Z);
			Tile.Chunk held = first.getChunkReader(CHUNK_X, CHUNK_Z);
			Cell cell = held.getCell(5, 9);
			int height = Float.floatToRawIntBits(cell.height);

			dropFirst63(tiles);
			assertSame(first, tiles.provideAtChunkIfPresent(CHUNK_X, CHUNK_Z));
			cache.replaceOnRead = true;
			tiles.dropAtChunk(CHUNK_X + 7, CHUNK_Z + 7);
			assertNotNull(cache.replacement);
			assertSame(cache.replacement, tiles.provideAtChunkIfPresent(CHUNK_X, CHUNK_Z),
					"the old tile's last drop must leave its replacement cached");
			assertNotSame(first.getBacking(), cache.replacement.getBacking());

			Tile.Chunk next = cache.replacement.getChunkReader(CHUNK_X, CHUNK_Z);
			int nextHeight = Float.floatToRawIntBits(next.getCell(5, 9).height);
			dropFirst63(tiles);
			assertSame(cache.replacement, tiles.provideAtChunkIfPresent(CHUNK_X, CHUNK_Z));
			tiles.dropAtChunk(CHUNK_X + 7, CHUNK_Z + 7);
			assertNull(tiles.provideAtChunkIfPresent(CHUNK_X, CHUNK_Z));
			assertSame(next, cache.replacement.getChunkReader(CHUNK_X, CHUNK_Z));
			assertEquals(nextHeight, Float.floatToRawIntBits(next.getCell(5, 9).height));
			assertSame(held, first.getChunkReader(CHUNK_X, CHUNK_Z));
			assertSame(cell, held.getCell(5, 9));
			assertEquals(height, Float.floatToRawIntBits(held.getCell(5, 9).height));
		} finally {
			context.close();
		}
	}

	private static void dropFirst63(TileCache tiles) {
		for (int i = 0; i < 63; i++) {
			tiles.dropAtChunk(CHUNK_X + i % 8, CHUNK_Z + i / 8);
		}
	}
}
