package raccoonman.reterraforged.world.worldgen.hydrology.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import static raccoonman.reterraforged.world.worldgen.hydrology.runtime.LandmassSchedulerTest.await;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.CleanupMode;
import org.junit.jupiter.api.io.TempDir;

import raccoonman.reterraforged.test.TestDeadlines;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlayRegistry;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.LandmassEntry;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.LandmassStore;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.StoreLandmasses;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.ExploredLandscape;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.SolvedLandmasses.Land;

/** Closes a headless owner session and reopens its real on-disk store. */
@Timeout(value = 60 * TestDeadlines.WATCHDOG_MULTIPLIER, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
@ExtendWith(TestDeadlines.class)
class RuntimeCloseStoreTest {
	@Test
	void ownerClosePreservesReadyAndCancelsUncommittedLandmasses(@TempDir(cleanup = CleanupMode.NEVER) Path directory) throws Exception {
		closeAndReopen(directory, false);
	}

	@Test
	void idleClosePreservesReadyAndRecallsItAfterReopen(@TempDir(cleanup = CleanupMode.NEVER) Path directory) throws Exception {
		closeAndReopen(directory, true);
	}

	private static void closeAndReopen(Path directory, boolean idle) throws Exception {
		TestContexts.bootstrapMinecraft();
		StoreLandmasses.createEmptyStore(directory);
		LandmassStore store = open(directory);
		var world = new SolvedLandmasses();
		Land kept = world.add(0), running = world.add(1), queued = world.add(2);
		var source = new HeldSource(world, running.id);
		ArtifactFingerprint keptHash;
		try (var owner = session(world, source, store)) {
			var overlay = owner.overlay();
			assertTrue(overlay.owns(kept.landX, kept.landZ));
			assertEquals(ExplorationStatus.State.READY, status(overlay, kept).state());
			assertEquals(1, kept.computes.get());
			keptHash = readyEntry(store, kept).hash();

			var preset = TestContexts.preset();
			preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
			var registry = new FluvialOverlayRegistry(ignored -> {});
			var registration = registry.register(overlay, store.identity().seed(), FluvialOverlayRegistry.OVERWORLD, preset, null);
			try {
				var mirror = registration.mirror("d312:mirror");
				assertNotNull(mirror);
				assertTrue(mirror.isLiveMirrorOf(overlay));
				assertTrue(mirror.owns(kept.landX, kept.landZ));

				LandmassPriority priority = idle ? LandmassPriority.IDLE : LandmassPriority.ARRIVAL;
				if (idle) {
					long now = System.nanoTime();
					for (int tick = 1; tick <= 40; tick++) {
						overlay.completedIdleTick(tick, now - (40 - tick) * 20_000_000L, 8_000_000L, 50_000_000L, 1);
					}
					assertTrue(overlay.idleDecision().eligible());
					overlay.request(running.landX, running.landZ, running.landX, running.landZ, priority);
				} else {
					FluvialOverlay.request(mirror, running.landX, running.landZ, running.landX, running.landZ, FluvialOverlay.Priority.ARRIVAL);
				}
				assertTrue(TestDeadlines.await(source.inFlight, 20, TimeUnit.SECONDS), "the solve must reach the cancellation gate");
				overlay.request(queued.landX, queued.landZ, queued.landX, queued.landZ, priority);
				await(() -> overlay.status().queued() == 1, "the second solve is queued behind the running solve");
				assertEquals(ExplorationStatus.State.COMPUTING, status(overlay, running).state());
				assertEquals(ExplorationStatus.State.QUEUED, status(overlay, queued).state());
				assertEquals(1, running.computes.get());
				assertEquals(0, queued.computes.get());

				var closed = new FutureTask<Void>(() -> {
					// As in the level's unbind, revoke the mirror before closing the owner's session.
					registry.unregister(registration);
					owner.close();
					return null;
				});
				Thread.ofVirtual().name("runtime-close-store").start(closed);
				try {
					closed.get(1, TimeUnit.SECONDS);
				} catch (TimeoutException waited) {
					fail("owner close exceeded one second with one running and one queued solve; " + TestDeadlines.load(), waited);
				}
				assertEquals(0, source.stopped.getCount(), "the running solve observed cancellation before close returned");
				assertEquals(0, queued.computes.get(), "the queued solve entered the source during close");
				assertThrows(LandmassUnavailableException.class, () -> mirror.owns(kept.landX, kept.landZ));
			} finally {
				source.release.countDown();
				registry.unregister(registration);
			}
		}

		LandmassStore reopened = open(directory);
		assertEquals(keptHash, readyEntry(reopened, kept).hash());
		assertEquals(List.of(kept.id), reopened.explored().stream().map(LandmassStore.Listed::domainId).toList());
		assertEquals(LandmassStore.State.ABSENT, reopened.lookup(running.id).state());
		assertEquals(LandmassStore.State.ABSENT, reopened.lookup(queued.id).state());
		assertTrue(reopened.orphans().isEmpty());

		var nextWorld = new SolvedLandmasses();
		Land nextKept = nextWorld.add(0), nextRunning = nextWorld.add(1), nextQueued = nextWorld.add(2);
		try (var next = session(nextWorld, nextWorld, reopened)) {
			var overlay = next.overlay();
			assertTrue(overlay.owns(nextKept.landX, nextKept.landZ));
			assertTrue(status(overlay, nextKept).recalled());
			assertEquals(0, nextWorld.computes());

			assertTrue(overlay.owns(nextRunning.landX, nextRunning.landZ));
			assertEquals(1, nextRunning.computes.get());
			assertFalse(status(overlay, nextRunning).recalled());
			readyEntry(reopened, nextRunning);
			assertEquals(0, nextQueued.computes.get());
			assertEquals(LandmassStore.State.ABSENT, reopened.lookup(nextQueued.id).state());

			assertTrue(overlay.owns(nextQueued.landX, nextQueued.landZ));
			assertEquals(1, nextQueued.computes.get());
			assertFalse(status(overlay, nextQueued).recalled());
			readyEntry(reopened, nextQueued);
			assertEquals(keptHash, readyEntry(reopened, nextKept).hash());
		}
	}

	private static LandmassStore open(Path directory) throws Exception {
		return LandmassStore.open(directory, StoreLandmasses.identity(), ignored -> {});
	}

	private static ExploredLandscape session(SolvedLandmasses world, LandmassSource source, LandmassStore store) throws IOException {
		return new ExploredLandscape(store, source, world.bitmap(), StoreLandmasses.UNITS, FluvialQuality.BALANCED, 4,
			ignored -> {}, ignored -> {});
	}

	private static LandmassEntry readyEntry(LandmassStore store, Land land) throws IOException {
		var found = store.lookup(land.id);
		assertEquals(LandmassStore.State.COMMITTED, found.state(), land.id);
		var entry = found.entry();
		assertNotNull(entry);
		assertTrue(entry.ready(), land.id);
		return entry;
	}

	private static ExplorationStatus.Entry status(LazyFluvialOverlay overlay, Land land) {
		return overlay.status().landmasses().stream().filter(entry -> land.id.equals(entry.id())).findFirst().orElseThrow();
	}

	private static final class HeldSource implements LandmassSource {
		private final SolvedLandmasses world;
		private final String heldId;
		private final CountDownLatch cancelled = new CountDownLatch(1);
		final CountDownLatch inFlight = new CountDownLatch(1), stopped = new CountDownLatch(1), release = new CountDownLatch(1);

		HeldSource(SolvedLandmasses world, String heldId) {
			this.world = world;
			this.heldId = heldId;
		}

		@Override
		public List<Plan> locate(int gridX, int gridZ) {
			return this.world.locate(gridX, gridZ);
		}

		@Override
		public Outcome compute(Plan plan, Work work) {
			Outcome result = this.world.compute(plan, work);
			if (this.heldId.equals(plan.id())) {
				this.inFlight.countDown();
				try {
					while (!this.release.await(2, TimeUnit.MILLISECONDS)) {
						// Hold the result until both the source and scheduler have been told to stop.
						if (this.cancelled.getCount() == 0 && work.cancelled()) {
							this.stopped.countDown();
							throw new CancellationException("the held solve was cancelled");
						}
					}
				} catch (InterruptedException interrupted) {
					Thread.currentThread().interrupt();
					throw new LandmassUnavailableException("the held solve was interrupted", interrupted);
				}
			}
			return result;
		}

		@Override
		public void cancelPending() {
			this.cancelled.countDown();
		}
	}
}
