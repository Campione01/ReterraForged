package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.ReadyPreviewBase.CoarseGrid;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.ReadyPreviewBase.CoarsePoint;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.ReadyPreviewBase.TileUpdate;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.ReadyPreviewBase.Viewport;

final class ReadyPreviewProgressiveTest {
	@BeforeAll
	static void bootstrap() {
		TestContexts.bootstrapMinecraft();
	}

	@Test
	void coarseAndColdExactLookupGenerateNoNativeTiles() {
		var terrain = terrain(4);
		var overlay = new CountingOverlay();
		try (var preview = new ReadyPreviewBase(terrain, overlay, () -> true)) {
			var point = new CoarsePoint();
			int side = NativeAdaptivePlacementBase.serverLayout(terrain).blocks().size();
			for (int x = -side; x <= side; x++) {
				preview.sampleCoarse(x, 0, point);
				assertTrue(Double.isFinite(point.height()));
				assertTrue(Double.isNaN(preview.exactHeightIfReady(x, 0)));
			}
			assertEquals(0, overlay.marks.get());
			assertEquals(0, preview.nativeTileGenerations());
		} finally {
			terrain.close();
		}
	}

	@Test
	void cancelledGridStopsBeforePublishingItsInFlightPoint() throws Exception {
		var terrain = terrain(0);
		var sampled = new CountDownLatch(1);
		var resume = new CountDownLatch(1);
		var checks = new AtomicInteger();
		var out = new CoarseGrid(new int[4], new int[4], new boolean[4]);
		try (var executor = Executors.newSingleThreadExecutor();
				var preview = new ReadyPreviewBase(terrain, new CountingOverlay(), () -> {
					if (checks.incrementAndGet() == 2) {
						sampled.countDown();
						try {
							assertTrue(resume.await(10, TimeUnit.SECONDS));
						} catch (InterruptedException interrupted) {
							Thread.currentThread().interrupt();
							throw new AssertionError(interrupted);
						}
					}
					return true;
				})) {
			var job = preview.sampleCoarseGrid(new Viewport(0, 0, 1, 4, 1), 1, out, executor);
			var completion = job.completion().toCompletableFuture();
			try {
				assertTrue(sampled.await(10, TimeUnit.SECONDS));
				job.cancel();
				assertFalse(completion.isDone());
			} finally {
				resume.countDown();
			}
			assertTrue(assertThrows(CompletionException.class, completion::join).getCause() instanceof CancellationException);
			assertEquals(2, checks.get());
			assertEquals(0, out.waterTopY()[0]);
			assertEquals(0, preview.nativeTileGenerations());
		} finally {
			terrain.close();
		}
	}

	@Test
	void sparseViewportNotifiesCenterFirstWithBitIdenticalFilteredHeights() throws Exception {
		var terrain = terrain(4);
		var referenceTerrain = terrain(4);
		var overlay = new CountingOverlay();
		try (var preview = new ReadyPreviewBase(terrain, overlay, () -> true);
				var reference = new ReadyPreviewBase(referenceTerrain, new CountingOverlay(), () -> true)) {
			var blocks = NativeAdaptivePlacementBase.serverLayout(terrain).blocks();
			int side = blocks.size();
			var view = new Viewport(-3 * side, -side, 2 * side, 3, 1);
			var updates = new ArrayList<TileUpdate>();
			preview.requestTiles(view, update -> {
				assertTrue(Double.isFinite(preview.exactHeightIfReady(update.minX(), update.minZ())));
				updates.add(update);
			}).get(60, TimeUnit.SECONDS);
			assertEquals(3, updates.size());
			assertEquals(0, updates.getFirst().minX());
			assertEquals(3 * blocks.arraySize(), overlay.marks.get());
			for (TileUpdate tile : updates) {
				assertEquals(1, tile.columnTo() - tile.columnFrom());
				assertEquals(view.blockX(tile.columnFrom()), tile.minX());
				for (int z = tile.minZ(); z < tile.minZ() + side; z++) {
					for (int x = tile.minX(); x < tile.minX() + side; x++) {
						assertEquals(reference.at(x, z), preview.exactHeightIfReady(x, z));
					}
				}
			}
			assertEquals(3 * blocks.arraySize(), overlay.marks.get(), "Cached reads must not generate anything");
		} finally {
			referenceTerrain.close();
			terrain.close();
		}
	}

	@Test
	void viewportChangeCancelsBothRunningAndQueuedObsoleteWork() throws Exception {
		var terrain = terrain(0);
		var started = new CountDownLatch(1);
		var resume = new CountDownLatch(1);
		var overlay = new CountingOverlay() {
			@Override
			public void mark(Cell cell, float x, float z) {
				super.mark(cell, x, z);
				if (started.getCount() == 0) return;
				started.countDown();
				try {
					assertTrue(resume.await(30, TimeUnit.SECONDS));
				} catch (InterruptedException interrupted) {
					Thread.currentThread().interrupt();
					throw new AssertionError(interrupted);
				}
			}
		};
		try (var preview = new ReadyPreviewBase(terrain, overlay, () -> true)) {
			int side = NativeAdaptivePlacementBase.serverLayout(terrain).blocks().size();
			var stale = new AtomicInteger();
			var updates = new ArrayList<TileUpdate>();
			var first = preview.requestTiles(new Viewport(0, 0, side, 3, 1), update -> stale.incrementAndGet());
			try {
				assertTrue(started.await(30, TimeUnit.SECONDS));
				assertTrue(Double.isNaN(preview.exactHeightIfReady(side, 0)));
				var queued = preview.requestTiles(new Viewport(-side, 0, 1, 1, 1), update -> stale.incrementAndGet());
				var latest = preview.requestTiles(new Viewport(-3 * side, 0, 1, 1, 1), updates::add);
				assertTrue(first.isCancelled());
				assertTrue(queued.isCancelled());
				resume.countDown();
				latest.get(60, TimeUnit.SECONDS);
				assertEquals(0, stale.get());
				assertEquals(1, updates.size());
				assertEquals(-3 * side, updates.getFirst().minX());
				assertTrue(Double.isNaN(preview.exactHeightIfReady(side, 0)));
				assertTrue(Double.isNaN(preview.exactHeightIfReady(-side, 0)));
			} finally {
				resume.countDown();
			}
		} finally {
			terrain.close();
		}
	}

	@Test
	void exactTileCacheEvictsAfterSixteenMiB() throws Exception {
		var terrain = terrain(0);
		try (var preview = new ReadyPreviewBase(terrain, new CountingOverlay(), () -> true)) {
			int side = NativeAdaptivePlacementBase.serverLayout(terrain).blocks().size();
			int capacity = (int) Math.min(256, (16L << 20) / ((long) side * side * Float.BYTES));
			var view = new Viewport(0, 0, side, capacity + 1, 1);
			var updates = new ArrayList<TileUpdate>();
			preview.requestTiles(view, 0, 0, updates::add).get(180, TimeUnit.SECONDS);
			assertEquals(capacity + 1, updates.size());
			assertTrue(Double.isNaN(preview.exactHeightIfReady(0, 0)));
			assertFalse(Double.isNaN(preview.exactHeightIfReady(capacity * side, 0)));
			int resident = 0;
			for (int x = 0; x <= capacity; x++) {
				if (Double.isFinite(preview.exactHeightIfReady(x * side, 0))) resident++;
			}
			assertEquals(capacity, resident);
		} finally {
			terrain.close();
		}
	}

	private static GeneratorContext terrain(int droplets) {
		var preset = TestContexts.preset();
		preset.filters().erosion.dropletsPerChunk = droplets;
		preset.filters().smoothing.iterations = 0;
		return GeneratorContext.makeUncached(preset, TestContexts.noise(preset), 42, 3, 0, 2, null);
	}

	private static class CountingOverlay implements FluvialOverlay {
		final AtomicInteger marks = new AtomicInteger();

		@Override public boolean owns(float x, float z) { return true; }
		@Override public void mark(Cell cell, float x, float z) { this.marks.incrementAndGet(); }
		@Override public boolean compose(Cell cell, float x, float z) { return false; }
	}
}
