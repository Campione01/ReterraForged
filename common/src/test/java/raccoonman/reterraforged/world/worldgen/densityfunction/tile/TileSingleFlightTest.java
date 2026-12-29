package raccoonman.reterraforged.world.worldgen.densityfunction.tile;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.StampedLock;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import raccoonman.reterraforged.concurrent.ThreadPools;
import raccoonman.reterraforged.concurrent.cache.Cache;
import raccoonman.reterraforged.concurrent.cache.CacheEntry;
import raccoonman.reterraforged.concurrent.cache.CacheManager;
import raccoonman.reterraforged.concurrent.cache.ExpiringEntry;
import raccoonman.reterraforged.concurrent.cache.map.LongMap;
import raccoonman.reterraforged.concurrent.cache.map.StampedBoundLongMap;
import raccoonman.reterraforged.test.TestDeadlines;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.WorldFilters;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.TileCacheFixtures.HeldInsertMap;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.TileCacheFixtures.Scripted;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.generation.TileGenerator;

/** One tile per key, whatever the callers do: together, after a failure, while it is submitted, expired or evicted. */
class TileSingleFlightTest {
	private static final int CHUNK_X = TileCacheFixtures.CHUNK_X;
	private static final int CHUNK_Z = TileCacheFixtures.CHUNK_Z;
	private static GeneratorContext source;
	private static Tile tile;
	private static ExecutorService threads;

	@BeforeAll
	static void prepare() {
		TestContexts.bootstrapMinecraft();
		source = TestContexts.cached(42);
		tile = source.cache.provideAtChunk(CHUNK_X, CHUNK_Z);
		threads = Executors.newCachedThreadPool((task) -> {
			Thread thread = new Thread(task, "single-flight-test");
			thread.setDaemon(true);
			return thread;
		});
	}

	@AfterAll
	static void release() {
		threads.shutdownNow();
		source.close();
	}

	@Test
	void onlyTheCachedCallHandsItsRequestToTheOverlayEvenAfterACustomGeneratorThrows() throws Exception {
		record Request(Object cache, long queuedBy) implements PendingTile {}
		var seen = new ArrayList<PendingTile>();
		var overlay = new FluvialOverlay() {
			@Override public boolean intersects(float x0, float z0, float x1, float z1, PendingTile request) {
				seen.add(request);
				return false;
			}
			@Override public boolean owns(float x, float z) { return false; }
			@Override public void mark(Cell cell, float x, float z) {}
			@Override public boolean compose(Cell cell, float x, float z) { return false; }
		};
		var filters = new WorldFilters(source);
		var fault = new IllegalStateException("before the overlay");
		var generator = new TileGenerator(source.generator.getHeightmap(), filters, 1, 1, 1, overlay) {
			boolean first = true;
			@Override public CompletableFuture<Tile> generate(int x, int z) {
				if (this.first) {
					this.first = false;
					throw fault;
				}
				return super.generate(x, z);
			}
		};
		try {
			generator.setExecutor(threads);
			var request = new Request(source.cache, 2);
			assertSame(fault, assertThrows(IllegalStateException.class, () -> {
				try (var start = generator.startFor(1, -1, new Request(source.cache, 1))) {
					generator.generate(1, -1);
				}
			}));
			try (Tile direct = TestDeadlines.get(generator.generate(1, -1), 20, TimeUnit.SECONDS);
					var start = generator.startFor(1, -1, request);
					Tile cached = TestDeadlines.get(generator.generate(1, -1), 20, TimeUnit.SECONDS)) {
				assertEquals(2, seen.size());
				assertNull(seen.getFirst());
				assertSame(request, seen.getLast());
			}
		} finally {
			filters.close();
		}
	}

	@Test
	void twoMissesForTheLastSlotDoNotEvictTheFirstTile() throws Exception {
		var map = new StampedBoundLongMap<Object>(2);
		Object first = new Object();
		map.put(1L, first);
		var missed = new CountDownLatch(2);
		// Both have released their read stamp before either can take the write stamp.
		TileCacheFixtures.field(StampedBoundLongMap.class, "lock").set(map, new StampedLock() {
			@Override
			public long writeLock() {
				missed.countDown();
				try {
					assertTrue(missed.await(5, TimeUnit.SECONDS));
				} catch (InterruptedException interrupted) {
					Thread.currentThread().interrupt();
					throw new AssertionError(interrupted);
				}
				return super.writeLock();
			}
		});
		int before = map.changes();
		var a = threads.submit(() -> map.computeIfAbsent(2L, key -> new Object()));
		var b = threads.submit(() -> map.computeIfAbsent(2L, key -> new Object()));
		Object winner = a.get(10, TimeUnit.SECONDS);
		assertSame(winner, b.get(10, TimeUnit.SECONDS));
		assertSame(winner, map.get(2L));
		assertSame(first, map.get(1L));
		assertEquals(before + 1, map.changes());
	}

	@Test
	void aContendedSearchReadDefersUntilTheSameEntryIsAvailable() throws Exception {
		var map = new StampedBoundLongMap<String>(4);
		var locked = new CountDownLatch(1);
		var release = new CountDownLatch(1);
		var unavailable = new IllegalStateException("tile cache busy");
		var write = threads.submit(() -> map.computeIfAbsent(7L, key -> {
			locked.countDown();
			try {
				release.await();
			} catch (InterruptedException interrupted) {
				Thread.currentThread().interrupt();
				throw new IllegalStateException(interrupted);
			}
			return "ready";
		}));
		try {
			assertTrue(locked.await(5, TimeUnit.SECONDS));
			var read = threads.submit(() -> assertThrows(IllegalStateException.class,
				() -> map.getIfAvailable(7L, () -> unavailable)));
			assertSame(unavailable, read.get(5, TimeUnit.SECONDS));
		} finally {
			release.countDown();
		}
		assertEquals("ready", write.get(5, TimeUnit.SECONDS));
		assertEquals("ready", map.getIfAvailable(7L, () -> unavailable));
		assertNull(map.getIfAvailable(8L, () -> unavailable));
	}

	@Test
	void manyThreadsAskingForOneTileGenerateItOnce() throws Exception {
		CompletableFuture<Tile> gate = new CompletableFuture<>();
		Scripted generator = new Scripted(source, (x, z) -> gate);
		TileCache tiles = new TileCache(TestContexts.TILE_SIZE, true, generator);
		Cache<?> original = TileCacheFixtures.cacheOf(tiles);
		original.close();
		CacheManager.remove(original);

		// Every caller has missed the tile and stands at the insert before the first of them is let through.
		int callers = 16;
		CountDownLatch arrived = new CountDownLatch(callers);
		CountDownLatch proceed = new CountDownLatch(1);
		LongMap<CacheEntry<?>> held = new HeldInsertMap<>(new StampedBoundLongMap<>(256), () -> {
			arrived.countDown();
			try {
				assertTrue(TestDeadlines.await(proceed, 60, TimeUnit.SECONDS), "test did not release the held inserts");
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
			}
		});
		TileCacheFixtures.replaceCache(tiles, new Cache<>(256, 60L, 20L, TimeUnit.SECONDS, (capacity) -> held));
		try {
			List<Future<Tile>> lookups = new ArrayList<>();
			for (int n = 0; n < callers; n++) {
				lookups.add(threads.submit(() -> tiles.provide(9, 9)));
			}
			assertTrue(TestDeadlines.await(arrived, 60, TimeUnit.SECONDS), "every caller reached the insert");
			proceed.countDown();
			gate.complete(tile);
			for (Future<Tile> lookup : lookups) {
				assertSame(tile, TestDeadlines.get(lookup, 60, TimeUnit.SECONDS));
			}
			assertEquals(1, generator.calls.get(), "sixteen callers, one generation");
			assertEquals(1, held.size());
		} finally {
			proceed.countDown();
			gate.complete(tile);
			tiles.close();
		}
	}

	@Test
	void aFailureReachesEveryWaiterAndIsNotRepeatedForEveryRequest() throws Exception {
		CompletableFuture<Tile> gate = new CompletableFuture<>();
		Scripted generator = new Scripted(source, (x, z) -> gate);
		TileCache tiles = new TileCache(TestContexts.TILE_SIZE, true, generator);
		tiles.failureRetryMillis = TimeUnit.MINUTES.toMillis(10);
		int callers = 8;
		CountDownLatch waiting = new CountDownLatch(callers);
		Cache<?> original = TileCacheFixtures.cacheOf(tiles);
		original.close();
		CacheManager.remove(original);
		Cache<CacheEntry<?>> tracked = new Cache<>(256, 60L, 20L, TimeUnit.SECONDS, StampedBoundLongMap::new) {
			@Override
			public CacheEntry<?> get(long key) {
				CacheEntry<?> entry = super.get(key);
				if (entry != null && !entry.isDone()) waiting.countDown();
				return entry;
			}
		};
		TileCacheFixtures.replaceCache(tiles, tracked);
		try {
			tiles.queue(1, 1);
			List<Future<Tile>> waiters = new ArrayList<>();
			for (int n = 0; n < callers; n++) {
				waiters.add(threads.submit(() -> tiles.provide(1, 1)));
			}
			assertTrue(TestDeadlines.await(waiting, 60, TimeUnit.SECONDS), "every caller found the pending tile");
			gate.completeExceptionally(new IllegalStateException("generation fails"));
			for (Future<Tile> waiter : waiters) {
				ExecutionException failure = assertThrows(ExecutionException.class, () -> TestDeadlines.get(waiter, 60, TimeUnit.SECONDS));
				assertInstanceOf(IllegalStateException.class, failure.getCause());
				assertEquals("generation fails", failure.getCause().getMessage());
			}
			TestTiles.finishReaders(tiles, 1, 1);
			for (int i = 0; i < 100; i++) {
				assertThrows(IllegalStateException.class, () -> tiles.provide(1, 1));
			}
			assertEquals(1, generator.calls.get(), "a tile that failed is not generated again for every request");
			assertNull(tiles.provideIfPresent(1, 1), "a failed tile is not a present tile");
			assertDoesNotThrow(() -> tiles.drop(1, 1));
		} finally {
			gate.complete(tile);
			tiles.close();
		}
	}

	@Test
	void aTileStillBeingGeneratedDoesNotExpire() throws Exception {
		CompletableFuture<Tile> gate = new CompletableFuture<>();
		Scripted generator = new Scripted(source, (x, z) -> gate);
		TileCache tiles = new TileCache(TestContexts.TILE_SIZE, true, generator);
		try {
			Future<Tile> lookup = threads.submit(() -> tiles.provide(5, 6));
			TileCacheFixtures.await(() -> generator.calls.get() == 1, "the tile was not requested");
			// From here on every entry that can expire is an hour overdue.
			Cache<?> cache = TileCacheFixtures.cacheOf(tiles);
			TileCacheFixtures.field(Cache.class, "lifetimeMS").setLong(cache, -TimeUnit.HOURS.toMillis(1));
			cache.poll();
			assertNotNull(TileCacheFixtures.entryAt(tiles, 5, 6), "a tile in flight is not expired under its waiters");

			long ready = System.currentTimeMillis();
			gate.complete(tile);
			assertSame(tile, TestDeadlines.get(lookup, 60, TimeUnit.SECONDS));
			ExpiringEntry entry = TileCacheFixtures.entryAt(tiles, 5, 6);
			assertNotNull(entry);
			assertTrue(entry.getTimestamp() >= ready, "a finished tile counts from the moment it was ready");
			cache.poll();
			assertNull(TileCacheFixtures.entryAt(tiles, 5, 6), "a finished tile expires as before");
		} finally {
			gate.complete(tile);
			tiles.close();
		}
	}

	@Test
	void aTileEvictedWhileInFlightStillReachesItsWaiter() throws Exception {
		CompletableFuture<Tile> gate = new CompletableFuture<>();
		Scripted generator = new Scripted(source, (x, z) -> x == 1000 ? gate : CompletableFuture.completedFuture(tile));
		TileCache tiles = new TileCache(TestContexts.TILE_SIZE, true, generator);
		try {
			Future<Tile> lookup = threads.submit(() -> tiles.provide(1000, 1000));
			TileCacheFixtures.await(() -> generator.calls.get() == 1, "the tile was not requested");
			for (int x = 0; x < 256; x++) {
				assertSame(tile, tiles.provide(x, 0));
			}
			assertNull(TileCacheFixtures.entryAt(tiles, 1000, 1000), "the oldest entry made room");
			gate.complete(tile);
			assertSame(tile, TestDeadlines.get(lookup, 60, TimeUnit.SECONDS), "its waiter still gets the tile");
			assertNull(TileCacheFixtures.entryAt(tiles, 1000, 1000), "an evicted tile does not come back");
			assertEquals(256, TileCacheFixtures.entries(tiles));
		} finally {
			gate.complete(tile);
			tiles.close();
		}
	}

	@Test
	void anotherTileIsServedWhileOneIsBeingSubmitted() throws Exception {
		CountDownLatch entered = new CountDownLatch(1);
		CountDownLatch leave = new CountDownLatch(1);
		Scripted generator = new Scripted(source, (x, z) -> {
			if (x == 1) {
				entered.countDown();
				try {
					assertTrue(TestDeadlines.await(leave, 120, TimeUnit.SECONDS), "test did not release the slow submission");
				} catch (InterruptedException e) {
					Thread.currentThread().interrupt();
				}
			}
			return CompletableFuture.completedFuture(tile);
		});
		TileCache tiles = new TileCache(TestContexts.TILE_SIZE, true, generator);
		try {
			Future<Tile> slow = threads.submit(() -> tiles.provide(1, 1));
			assertTrue(TestDeadlines.await(entered, 60, TimeUnit.SECONDS), "the slow tile is being submitted");
			Future<Tile> other = threads.submit(() -> tiles.provide(2, 2));
			assertSame(tile, TestDeadlines.get(other, 30, TimeUnit.SECONDS), "a lookup of another tile does not wait for the submission");
			leave.countDown();
			assertSame(tile, TestDeadlines.get(slow, 60, TimeUnit.SECONDS));
		} finally {
			leave.countDown();
			tiles.close();
		}
	}

	@Test
	void aRejectedSubmissionFailsItsCallerAndIsTriedAgain() throws Exception {
		GeneratorContext context = TestContexts.cached(42);
		context.cache.failureRetryMillis = 1L;
		try {
			context.generator.setExecutor((task) -> {
				throw new RejectedExecutionException("the pool is stopped");
			});
			assertThrows(RejectedExecutionException.class, () -> context.cache.provideAtChunk(CHUNK_X, CHUNK_Z));

			context.generator.setExecutor(ThreadPools.WORLD_GEN);
			Thread.sleep(20);
			Future<Tile> retry = threads.submit(() -> context.cache.provideAtChunk(CHUNK_X, CHUNK_Z));
			assertNotNull(TestDeadlines.get(retry, 60, TimeUnit.SECONDS), "the tile is generated once the pool takes work again");
		} finally {
			context.close();
		}
	}
}
