package raccoonman.reterraforged.world.worldgen.hydrology.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.CleanupMode;
import org.junit.jupiter.api.io.TempDir;

import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.LandmassStore;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.StoreLandmasses;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.SolvedLandmasses.Land;

class BoundedOverlayResidencyTest {
	@Test
	void cancellingATileConsumerStillReleasesThePagesAfterTheBatchesSettle() {
		TestContexts.bootstrapMinecraft();
		var retained = new AtomicInteger();
		var overlay = new FluvialOverlay() {
			@Override
			public ReadLease retain(float minX, float minZ, float maxX, float maxZ) {
				retained.incrementAndGet();
				return retained::decrementAndGet;
			}

			@Override public boolean owns(float x, float z) { return false; }
			@Override public void mark(Cell cell, float x, float z) { }
			@Override public boolean compose(Cell cell, float x, float z) { return false; }
		};
		var preset = TestContexts.preset();
		var context = GeneratorContext.makeUncached(preset, TestContexts.noise(preset), 0, 1, 0, 1, overlay);
		var batches = new ArrayDeque<Runnable>();
		try {
			context.generator.setExecutor(batches::add);
			var abandoned = context.generator.generate(0, 0);
			assertEquals(1, retained.get());
			assertTrue(abandoned.cancel(false));
			assertEquals(1, retained.get(), "the running tile inputs must stay pinned");
			for (Runnable batch; (batch = batches.poll()) != null;) batch.run();
			assertEquals(0, retained.get(), "the last batch must release the lease even when the consumer cancelled");
			assertTrue(abandoned.isCancelled());
		} finally {
			context.close();
		}
	}

	@Test
	void retiresColdLandWithoutLosingPinnedTileInputsOrRedoingSolves(@TempDir(cleanup = CleanupMode.NEVER) Path directory) throws Exception {
		TestContexts.bootstrapMinecraft();
		StoreLandmasses.createEmptyStore(directory);
		var store = LandmassStore.open(directory, StoreLandmasses.identity(), ignored -> { });
		var world = new SolvedLandmasses();
		Land first = world.add(0), second = world.add(1), third = world.add(2);
		try (var overlay = overlay(store, world)) {
			try (var lease = overlay.retain(first.landX, first.landZ, first.landX, first.landZ)) {
				assertTrue(overlay.intersects(first.landX, first.landZ, first.landX, first.landZ));
				var firstHandle = overlay.screenKnownLandmass(first.id);
				assertTrue(overlay.owns(second.landX, second.landZ));
				assertTrue(overlay.owns(third.landX, third.landZ));
				assertEquals(1, overlay.landmasses().size(), "the strong resident history exceeds its cap");
				for (int i = 1; i <= 4; i++) assertFalse(overlay.owns(i * 1_000_000, 0));
				assertTrue(FluvialOverlay.ready(overlay, first.landX, first.landZ, first.landX, first.landZ));
				assertSame(firstHandle, overlay.screenKnownLandmass(first.id), "a held page keeps the canonical flight identity");
				assertTrue(overlay.owns(first.landX, first.landZ));
			}
			assertFalse(overlay.owns(5_000_000, 0));
			assertFalse(FluvialOverlay.ready(overlay, first.landX, first.landZ, first.landX, first.landZ),
				"an expired page cannot be passively reported as resident");
			assertTrue(overlay.owns(first.landX, first.landZ));
			assertEquals(3, world.computes(), "page re-discovery did not repeat a compute");
		}
		try (var reopened = overlay(LandmassStore.open(directory, StoreLandmasses.identity(), ignored -> { }), world)) {
			assertTrue(reopened.owns(first.landX, first.landZ));
			assertTrue(reopened.owns(second.landX, second.landZ));
			assertTrue(reopened.owns(third.landX, third.landZ));
			assertEquals(3, world.computes(), "cold READY entries must be recalled from the store");
		}
	}

	private static LazyFluvialOverlay overlay(LandmassStore store, SolvedLandmasses world) {
		CoarseLandBitmap bitmap = world.bitmap();
		var source = new LandmassSource() {
			@Override
			public boolean supportsCellDiscovery() {
				return true;
			}

			@Override
			public CellDiscovery discoverCell(int x, int z, int reach) {
				return new CellDiscovery(bitmap.land(x, z) ? world.locate(x, z) : List.of(), null);
			}

			@Override
			public List<Plan> locate(int x, int z) {
				return world.locate(x, z);
			}

			@Override
			public Outcome compute(Plan plan, Work work) {
				return world.compute(plan, work);
			}
		};
		return new LazyFluvialOverlay(bitmap, source, LocalSeaRules.PROVISIONAL, StoreLandmasses.UNITS,
			Exploration.stored(store, FluvialQuality.BALANCED, 4), 1, 1);
	}
}
