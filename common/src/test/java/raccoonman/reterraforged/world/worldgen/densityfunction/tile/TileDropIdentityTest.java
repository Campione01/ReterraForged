package raccoonman.reterraforged.world.worldgen.densityfunction.tile;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static raccoonman.reterraforged.world.worldgen.densityfunction.tile.TileCacheFixtures.CHUNK_X;
import static raccoonman.reterraforged.world.worldgen.densityfunction.tile.TileCacheFixtures.CHUNK_Z;

import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;

import net.minecraft.world.level.ChunkPos;
import org.junit.jupiter.api.Test;
import raccoonman.reterraforged.concurrent.cache.Cache;
import raccoonman.reterraforged.concurrent.cache.CacheEntry;
import raccoonman.reterraforged.concurrent.cache.CacheManager;
import raccoonman.reterraforged.concurrent.cache.ExpiringEntry;
import raccoonman.reterraforged.concurrent.cache.map.StampedBoundLongMap;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;

class TileDropIdentityTest {
	@Test
	void entriesWithoutKeysStillDropByIdentity() throws Exception {
		record Plain(long getTimestamp) implements ExpiringEntry {}
		try (var cache = new Cache<Plain>(2, 1, 1, TimeUnit.DAYS, StampedBoundLongMap::new)) {
			var entry = cache.computeIfAbsent(0L, key -> new Plain(1));
			var equal = cache.computeIfAbsent(1L, key -> new Plain(1));
			int before = cache.changes();
			cache.removeEntry(entry);
			assertNull(cache.get(0L));
			assertSame(equal, cache.get(1L));
			assertEquals(before + 1, cache.changes());
		}
	}

	@Test
	void lastDropOnlyRemovesTheEntryItRead() throws Exception {
		TestContexts.bootstrapMinecraft();
		var context = TestContexts.cached(14);
		TileCache tiles = context.cache;
		try {
			Cache<?> original = TileCacheFixtures.cacheOf(tiles);
			original.close();
			CacheManager.remove(original);
			var map = new StampedBoundLongMap<CacheEntry<?>>(256) {
				@Override
				public int removeIf(Predicate<CacheEntry<?>> predicate) {
					throw new AssertionError("dropping a tile must not scan the map");
				}
			};
			var cache = new Cache<CacheEntry<?>>(256, 1, 1, TimeUnit.DAYS, capacity -> map) {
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

			ChunkPos last = dropAllButTheLastReader(tiles);
			assertSame(first, tiles.provideAtChunkIfPresent(CHUNK_X, CHUNK_Z));
			int before = cache.changes();
			cache.replaceOnRead = true;
			tiles.dropAtChunk(last.x, last.z);
			assertEquals(before + 2, cache.changes(), "only the eviction and replacement count");
			assertNotNull(cache.replacement);
			assertSame(cache.replacement, tiles.provideAtChunkIfPresent(CHUNK_X, CHUNK_Z),
					"the old tile's last drop must leave its replacement cached");

			Tile.Chunk next = cache.replacement.getChunkReader(CHUNK_X, CHUNK_Z);
			int nextHeight = Float.floatToRawIntBits(next.getCell(5, 9).height);
			dropAllButTheLastReader(tiles);
			assertSame(cache.replacement, tiles.provideAtChunkIfPresent(CHUNK_X, CHUNK_Z));
			tiles.dropAtChunk(last.x, last.z);
			assertEquals(before + 3, cache.changes(), "the replacement's last reader removes it once");
			assertNull(tiles.provideAtChunkIfPresent(CHUNK_X, CHUNK_Z));
			assertSame(next, cache.replacement.getChunkReader(CHUNK_X, CHUNK_Z));
			assertEquals(nextHeight, Float.floatToRawIntBits(next.getCell(5, 9).height));
			assertSame(held, first.getChunkReader(CHUNK_X, CHUNK_Z));
			TestTiles.assertSameValues(cell, held.getCell(5, 9), "the held tile");
		} finally {
			context.close();
		}
	}

	private static ChunkPos dropAllButTheLastReader(TileCache tiles) {
		var readers = TestTiles.readers(tiles.chunkToTile(CHUNK_X), tiles.chunkToTile(CHUNK_Z));
		for (ChunkPos chunk : readers.subList(0, readers.size() - 1)) tiles.dropAtChunk(chunk.x, chunk.z);
		return readers.getLast();
	}
}
