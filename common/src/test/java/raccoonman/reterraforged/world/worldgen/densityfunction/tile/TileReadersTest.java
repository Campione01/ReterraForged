package raccoonman.reterraforged.world.worldgen.densityfunction.tile;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static raccoonman.reterraforged.world.worldgen.densityfunction.tile.TileCacheFixtures.CHUNK_X;
import static raccoonman.reterraforged.world.worldgen.densityfunction.tile.TileCacheFixtures.CHUNK_Z;

import java.util.Arrays;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import net.minecraft.world.level.ChunkPos;
import raccoonman.reterraforged.test.TestDeadlines;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.TileCacheFixtures.Scripted;

/** A tile is made once: it stays until every chunk that may read it has its features, and leaves then. */
class TileReadersTest {
	private static final int SIDE = 1 << TestContexts.TILE_SIZE, TILE_X = CHUNK_X / SIDE, TILE_Z = CHUNK_Z / SIDE;
	private static GeneratorContext source;
	private static Tile tile;

	@BeforeAll
	static void prepare() {
		TestContexts.bootstrapMinecraft();
		source = TestContexts.cached(42);
		tile = source.cache.provide(TILE_X, TILE_Z);
	}

	@AfterAll
	static void release() {
		source.close();
	}

	@Test
	void aTileStaysForTheChunksBesideItAndLeavesWithItsLastReader() {
		var generator = new Scripted(source, (x, z) -> CompletableFuture.completedFuture(tile));
		var tiles = new TileCache(TestContexts.TILE_SIZE, true, generator);
		try {
			tiles.provide(TILE_X, TILE_Z);
			for (int i = 0; i < SIDE * SIDE; i++) tiles.dropAtChunk(CHUNK_X + i % SIDE, CHUNK_Z + i / SIDE);
			// The aquifer of the chunk 4 east of the tile reads the tile's last column of chunks.
			assertSame(tile, tiles.provideAtChunk(CHUNK_X + SIDE + 3 - TileCache.READS_WEST_CHUNKS, CHUNK_Z));
			assertEquals(1, generator.calls.get(), "the tile was made again for a chunk beside it");

			var readers = TestTiles.readers(TILE_X, TILE_Z);
			ChunkPos last = readers.getFirst();
			for (ChunkPos reader : readers.subList(1, readers.size())) tiles.dropAtChunk(reader.x, reader.z);
			for (int i = 0; i < SIDE * SIDE; i++) tiles.dropAtChunk(CHUNK_X, CHUNK_Z);
			assertSame(tile, tiles.provideIfPresent(TILE_X, TILE_Z), "a chunk whose features run again is one reader");
			tiles.dropAtChunk(last.x, last.z);
			assertNull(tiles.provideIfPresent(TILE_X, TILE_Z), "nobody reads the tile any more");
			assertEquals(1, generator.calls.get());
		} finally {
			tiles.close();
		}
	}

	@Test
	void aChunkThatIsDoneDoesNotWaitForATileStillBeingMade() throws Exception {
		var made = new CompletableFuture<Tile>();
		var tiles = new TileCache(TestContexts.TILE_SIZE, true, new Scripted(source, (x, z) -> made));
		try {
			tiles.queue(TILE_X, TILE_Z);
			var readers = TestTiles.readers(TILE_X, TILE_Z);
			var reports = CompletableFuture.runAsync(() -> {
				for (ChunkPos reader : readers.subList(1, readers.size())) tiles.dropAtChunk(reader.x, reader.z);
			}, task -> Thread.ofPlatform().daemon().start(task));
			TestDeadlines.get(reports, 60, TimeUnit.SECONDS);
			assertFalse(made.isDone());

			made.complete(tile);
			assertSame(tile, tiles.provideIfPresent(TILE_X, TILE_Z));
			tiles.dropAtChunk(readers.getFirst().x, readers.getFirst().z);
			assertNull(tiles.provideIfPresent(TILE_X, TILE_Z), "the reports made before the tile was finished count");
		} finally {
			made.complete(tile);
			tiles.close();
		}
	}

	@Test
	void theReachIsThatOfMinecraftsAquifer() throws Exception {
		var field = Class.forName("net.minecraft.world.level.levelgen.Aquifer$NoiseBasedAquifer").getDeclaredField("SURFACE_SAMPLING_OFFSETS_IN_CHUNKS");
		field.setAccessible(true);
		int[][] offsets = (int[][]) field.get(null);
		int centre = 1; // An aquifer centre lies in the chunk itself or in one beside it.
		assertEquals(TileCache.READS_WEST_CHUNKS, centre - Arrays.stream(offsets).mapToInt(offset -> offset[0]).min().orElseThrow());
		assertEquals(TileCache.READS_EAST_CHUNKS, centre + Arrays.stream(offsets).mapToInt(offset -> offset[0]).max().orElseThrow());
		assertEquals(TileCache.READS_NORTH_SOUTH_CHUNKS, centre + Arrays.stream(offsets).mapToInt(offset -> Math.abs(offset[1])).max().orElseThrow());
	}
}
