package raccoonman.reterraforged.world.worldgen.hydrology.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;

import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.test.TestDeadlines;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.FluvialRepository;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.LandmassStore;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.CanonicalWorldFixture;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.PlayHeap;

/** A server stops while a chunk step waits for a landmass: the real scheduler, source, preparation and store of one small island. */
@ExtendWith(TestDeadlines.class)
@Timeout(value = 120 * TestDeadlines.WATCHDOG_MULTIPLIER, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class LeavingWhileComputingTest {
	private static final long SEED = 42L, MAX_HEAP = 1L << 30;

	/** Whoever comes here waits until the test lets everybody go. */
	private static final class Gate {
		final CountDownLatch reached = new CountDownLatch(1), open = new CountDownLatch(1);

		void pass() {
			this.reached.countDown();
			boolean interrupted = false;
			while (this.open.getCount() > 0L) {
				try {
					this.open.await();
				} catch (InterruptedException requested) {
					interrupted = true;
				}
			}
			if (interrupted) Thread.currentThread().interrupt();
		}

		static Gate opened() {
			var gate = new Gate();
			gate.open.countDown();
			return gate;
		}
	}

	/** One session of the world: it is created in an empty folder and opened again in any other. */
	private static final class World implements AutoCloseable {
		final PlayHeap heap = new PlayHeap(MAX_HEAP);
		final AtomicInteger solves = new AtomicInteger();
		final LandmassStore store;
		final LazyFluvialOverlay overlay;

		/** @param locating reached by the terrain samples of a lookup, {@code solving} by those of a solve, {@code storing} by a solved landmass */
		World(Path directory, Gate locating, Gate solving, Gate storing) throws Exception {
			Preset preset = TestContexts.preset();
			preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
			var identity = FluvialRepository.Identity.of(preset, SEED);
			try (var files = Files.list(directory)) {
				if (files.findAny().isEmpty()) LandmassStore.create(directory, identity, FluvialQuality.DRAFT.nodeBudget()).finish();
			}
			this.store = LandmassStore.open(directory, identity, ignored -> {});
			var preparation = CanonicalWorldFixture.preparation(preset, SEED, this.heap.freeBytes::get, land(solving), this.solves, this.heap.collector);
			var source = new CanonicalLandmassSource(preset, SEED, CanonicalWorldFixture.context(preset, SEED, land(locating), new AtomicInteger()),
				preparation, this.heap.freeBytes::get, this.heap.collector, this.heap.account);
			var exploration = Exploration.stored(this.store, FluvialQuality.DRAFT, 4);
			this.overlay = new LazyFluvialOverlay(source.bitmap(), source, LocalSeaRules.PROVISIONAL, identity.unitsPerNormalized(),
				exploration.withKeeper(gated(exploration.keeper(), storing)));
		}

		private static CanonicalWorldFixture.Land land(Gate sampled) {
			return (x, z) -> {
				sampled.pass();
				return Math.abs(x) <= 160 && Math.abs(z) <= 160;
			};
		}

		private static LandmassKeeper gated(LandmassKeeper keeper, Gate storing) {
			return new LandmassKeeper() {
				@Override public Kept recall(LandmassSource.Plan plan) throws IOException { return keeper.recall(plan); }

				@Override public Recall recallForComputation(LandmassSource.Plan plan) throws IOException { return keeper.recallForComputation(plan); }

				@Override public Kept keep(LandmassSource.Plan plan, int nodeBudget, LandmassSource.Computed computed, int workers) throws IOException, Conflict {
					storing.pass();
					return keeper.keep(plan, nodeBudget, computed, workers);
				}

				@Override public Kept refuse(LandmassSource.Plan plan, int nodeBudget, LandmassSource.Refused refusal) throws IOException, Conflict {
					return keeper.refuse(plan, nodeBudget, refusal);
				}

				@Override public boolean canRecallEvicted() { return keeper.canRecallEvicted(); }

				@Override public void close() { keeper.close(); }
			};
		}

		long chunk() { return this.overlay.ownerStart(0, 0); }

		/** The passes of the last loop until no other step can follow. */
		void stopServer() {
			this.overlay.serverStopping();
			for (int pass = 0; pass < ServerStop.LAST_STEPS_PASS; pass++) this.overlay.serverStopPass();
		}

		LandmassStore.State stored(String id) throws IOException { return this.store.lookup(id).state(); }

		@Override public void close() { this.overlay.close(); }
	}

	@BeforeAll
	static void bootstrapMinecraft() { TestContexts.bootstrapMinecraft(); }

	@Test
	void aRunningSolveIsEndedAtOnceAndBeginsAnewNextTime(@TempDir Path directory) throws Exception {
		var solving = new Gate();
		String id;
		try (var chunks = Executors.newSingleThreadExecutor(); var world = new World(directory, Gate.opened(), solving, Gate.opened())) {
			var chunk = chunks.submit(world::chunk);
			assertTrue(TestDeadlines.await(solving.reached, 30, TimeUnit.SECONDS), "the landmass is being solved");
			var landmass = world.overlay.landmasses().getFirst();
			id = landmass.id();
			world.stopServer();
			solving.open.countDown();
			assertEquals(LazyFluvialOverlay.NO_OWNER, TestDeadlines.get(chunk, 30, TimeUnit.SECONDS).longValue(), "a failed step would keep the server from saving");
			assertTrue(world.overlay.leftLandmassesOut());
			assertNull(landmass.kept(), "a player who quits decides nothing");
			assertEquals(LazyFluvialOverlay.NO_OWNER, world.chunk(), "no other step waits for it again");
			assertEquals(0L, world.heap.account.reserved(), "the memory of the solve");
			assertEquals(LandmassStore.State.ABSENT, world.stored(id));
			try (var files = Files.list(world.store.directory())) {
				assertEquals(List.of(), files.map(file -> file.getFileName().toString()).filter(name -> name.contains(".raster") || name.contains(".vectors")).toList());
			}
		}
		try (var world = new World(directory, Gate.opened(), Gate.opened(), Gate.opened())) {
			long start = world.chunk();
			var landmass = world.overlay.landmasses().getFirst();
			assertEquals(id, landmass.id());
			assertEquals(landmass.start(), start);
			assertEquals(1, world.solves.get());
			assertFalse(world.overlay.leftLandmassesOut());
			assertEquals(LandmassStore.State.COMMITTED, world.stored(id));
		}
	}

	@Test
	void aLandmassThatIsBeingStoredIsFinished(@TempDir Path directory) throws Exception {
		var storing = new Gate();
		try (var chunks = Executors.newSingleThreadExecutor(); var world = new World(directory, Gate.opened(), Gate.opened(), storing)) {
			var chunk = chunks.submit(world::chunk);
			assertTrue(TestDeadlines.await(storing.reached, 30, TimeUnit.SECONDS), "the solved landmass is being stored");
			world.stopServer();
			world.heap.passSeconds(10L);
			world.overlay.serverStopPass();
			assertFalse(chunk.isDone());
			storing.open.countDown();
			var landmass = world.overlay.landmasses().getFirst();
			assertEquals(landmass.start(), TestDeadlines.get(chunk, 30, TimeUnit.SECONDS).longValue());
			assertFalse(world.overlay.leftLandmassesOut());
			assertEquals(LandmassStore.State.COMMITTED, world.stored(landmass.id()));
		}
	}

	@Test
	void aLookupForLandIsEndedToo(@TempDir Path directory) throws Exception {
		var locating = new Gate();
		try (var chunks = Executors.newSingleThreadExecutor(); var world = new World(directory, locating, Gate.opened(), Gate.opened())) {
			var chunk = chunks.submit(world::chunk);
			assertTrue(TestDeadlines.await(locating.reached, 30, TimeUnit.SECONDS), "the land is being looked for");
			world.stopServer();
			locating.open.countDown();
			assertEquals(LazyFluvialOverlay.NO_OWNER, TestDeadlines.get(chunk, 30, TimeUnit.SECONDS).longValue());
			assertTrue(world.overlay.leftLandmassesOut());
			assertEquals(List.of(), world.overlay.landmasses());
		}
	}
}
