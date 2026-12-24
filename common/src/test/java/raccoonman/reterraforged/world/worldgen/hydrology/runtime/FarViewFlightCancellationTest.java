package raccoonman.reterraforged.world.worldgen.hydrology.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static raccoonman.reterraforged.world.worldgen.hydrology.runtime.LandmassSchedulerTest.await;

import java.util.Arrays;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;

import raccoonman.reterraforged.concurrent.cache.CacheEntry;
import raccoonman.reterraforged.concurrent.pool.ArrayPool;
import raccoonman.reterraforged.test.TestDeadlines;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialQueryOrigin;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.Size;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.Tile;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.TileCache;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.generation.TileGenerator;

@ExtendWith(TestDeadlines.class)
@Timeout(value = 60 * TestDeadlines.WATCHDOG_MULTIPLIER, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class FarViewFlightCancellationTest {
	@Test
	void interruptedFarViewLeavesTheSharedFlightForRealWorldGeneration() throws Exception {
		var world = new SyntheticLandmasses();
		var landmass = world.add(LazyFluvialOverlayTest.a());
		world.gate = new CountDownLatch(1);
		world.begun = new CountDownLatch(1);
		var realInterrupted = new AtomicBoolean();
		var predictionInterrupted = new AtomicBoolean();
		try (var overlay = world.overlay(LazyFluvialOverlayTest.RULES, 1)) {
			try {
				var real = new FutureTask<Double>(() -> {
					try {
						return composedHeight(overlay);
					} finally {
						realInterrupted.set(Thread.currentThread().isInterrupted());
					}
				});
				Thread realThread = Thread.ofPlatform().daemon().name("real-world-waiter").start(real);
				assertTrue(TestDeadlines.await(world.begun, 20, TimeUnit.SECONDS), "the real query started the solve");

				var prediction = new FutureTask<Double>(() -> {
					try (var scope = FluvialQueryOrigin.farView()) {
						return composedHeight(overlay);
					} finally {
						predictionInterrupted.set(Thread.currentThread().isInterrupted());
					}
				});
				Thread predictionThread = Thread.ofPlatform().daemon().name("far-view-waiter").start(prediction);
				await(() -> overlay.stats().maxWaiting() == 2 && realThread.getState() == Thread.State.WAITING
					&& predictionThread.getState() == Thread.State.WAITING, "both queries are waiting on the held flight");

				realThread.interrupt();
				predictionThread.interrupt();
				assertInterrupted(prediction, predictionInterrupted);
				assertFalse(real.isDone(), "the real query still needs the held result");
				await(() -> realThread.getState() == Thread.State.WAITING && !realThread.isInterrupted(),
					"the real query has cleared the interrupt and resumed waiting");
				assertEquals(1, world.gate.getCount());
				assertEquals(1, landmass.computes.get());
				assertEquals(0, landmass.stopped.get());

				world.gate.countDown();
				assertEquals(102.0, TestDeadlines.get(real, 20, TimeUnit.SECONDS), 0.0);
				assertTrue(realInterrupted.get(), "the real reader restores its interrupt after getting the result");
				try (var scope = FluvialQueryOrigin.farView()) {
					assertEquals(102.0, composedHeight(overlay), 0.0);
				}
				assertEquals(1, landmass.computes.get(), "the prediction retry reuses the finished solve");
			} finally {
				world.gate.countDown();
			}
		}
	}

	@Test
	void interruptedPredictionCacheReaderLeavesThePendingTileReusable() throws Exception {
		var world = new SyntheticLandmasses();
		var generated = new CompletableFuture<Tile>();
		var generations = new AtomicInteger();
		var predictionInterrupted = new AtomicBoolean();
		try (var overlay = world.overlay(LazyFluvialOverlayTest.RULES, 1)) {
			// Only generation is scripted. The real prediction cache creates and owns the pending entry.
			var generator = new TileGenerator(null, null, 0, 0, 1, overlay, true) {
				@Override
				public CompletableFuture<Tile> generate(int tileX, int tileZ) {
					generations.incrementAndGet();
					return generated;
				}
			};
			var cache = new TileCache(0, true, generator);
			try {
				cache.queue(0, 0);
				assertEquals(1, generations.get());
				var reader = new FutureTask<Tile>(() -> {
					try {
						return cache.provide(0, 0);
					} finally {
						predictionInterrupted.set(Thread.currentThread().isInterrupted());
					}
				});
				Thread waiter = Thread.ofPlatform().daemon().name("far-view-tile-reader").start(reader);
				await(() -> waiter.getState() == Thread.State.WAITING
					&& Arrays.stream(waiter.getStackTrace()).anyMatch(frame -> frame.getClassName().equals(CacheEntry.class.getName())),
					"the prediction reader is parked at the pending cache entry");

				waiter.interrupt();
				assertInterrupted(reader, predictionInterrupted);
				assertFalse(generated.isDone(), "the reader leaves the shared tile computation pending");

				var tile = tile();
				tile.lookup(5, 9).height = 0.25F;
				generated.complete(tile);
				var served = cache.provide(0, 0);
				assertEquals(0.25F, served.lookup(5, 9).height, "the reader gets the tile that was made");
				assertSame(served, cache.provide(0, 0));
				assertEquals(1, generations.get(), "the next reader uses the same cache entry");
			} finally {
				generated.cancel(false);
				cache.close();
			}
		}
	}

	private static void assertInterrupted(FutureTask<?> query, AtomicBoolean interrupted) {
		var stopped = assertThrows(ExecutionException.class, () -> TestDeadlines.get(query, 2, TimeUnit.SECONDS),
			"the interrupted prediction must exit before the shared work is released");
		assertInstanceOf(CancellationException.class, stopped.getCause());
		assertTrue(interrupted.get(), "the prediction preserves the interrupted flag");
	}

	private static double composedHeight(LazyFluvialOverlay overlay) {
		Cell cell = LazyFluvialOverlayTest.cell(100.0);
		assertTrue(overlay.compose(cell, 100, 100));
		return cell.height * (double) SyntheticLandmasses.UNITS;
	}

	private static Tile tile() {
		Size blocks = Size.blocks(0, 0), chunks = Size.chunks(0, 0);
		var cells = ArrayPool.of(1, Cell::new, Cell[]::new);
		var chunksPool = ArrayPool.of(1, Tile.Chunk[]::new);
		return new Tile(0, 0, 0, 0, blocks, chunks, cells.get(blocks.arraySize()), chunksPool.get(chunks.arraySize()));
	}
}
