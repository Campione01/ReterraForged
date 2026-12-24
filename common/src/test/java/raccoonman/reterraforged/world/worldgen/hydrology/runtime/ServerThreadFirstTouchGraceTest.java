package raccoonman.reterraforged.world.worldgen.hydrology.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;

import raccoonman.reterraforged.test.TestDeadlines;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.server.LandmassWaitGrace;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.LandmassStore;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.StoreLandmasses;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.ExploredLandscape;

/**
 * Review 2, minor 3: a first touch that runs on the server thread itself (a /locate or a structure search far from explored
 * land) floods its region inside the source's answer, 10 to 30 seconds on the review's machine for the largest region allowed.
 * That time is a wait for land like the others: on a dedicated server the watchdog leaves it out of the tick, within the same
 * 5-minute bound, and a line says how long it took and for what. A chunk worker's first touch is not the server thread's.
 */
@Timeout(value = 60 * TestDeadlines.WATCHDOG_MULTIPLIER, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
@ExtendWith(TestDeadlines.class)
class ServerThreadFirstTouchGraceTest {
	private static final long MAX_TICK = TimeUnit.SECONDS.toNanos(60);

	@TempDir
	Path temp;

	/** A source whose answer runs the test's hook in its middle, where a region flood would run, and may then fail. */
	private static final class FloodingSource implements LandmassSource {
		volatile Runnable whileFlooding = () -> {};
		volatile RuntimeException failure;

		@Override public boolean supportsCellDiscovery() { return true; }
		@Override public int discoveryCellSize() { return 16; }
		@Override public List<Plan> locate(int gx, int gz) { return List.of(); }

		@Override
		public CellDiscovery discoverCell(int cellX, int cellZ, int reach) {
			this.whileFlooding.run();
			if (this.failure != null) throw this.failure;
			return new CellDiscovery(List.of(), null, ExactOwnership.constant(16, CellDiscovery.UNOWNED));
		}

		@Override public Outcome compute(Plan plan, Work work) { throw new AssertionError("nothing is computed here"); }
	}

	private ExploredLandscape landscape(FloodingSource source, String name, List<String> info) throws Exception {
		Path world = this.temp.resolve(name);
		StoreLandmasses.createEmptyStore(world);
		var store = LandmassStore.open(world, StoreLandmasses.identity(), ignored -> {});
		return new ExploredLandscape(store, source, new CoarseLandBitmap((x, z) -> false), StoreLandmasses.UNITS, FluvialQuality.BALANCED, 8, info::add, ignored -> {});
	}

	private static void discover(LazyFluvialOverlay overlay, int cellX, int cellZ) throws Exception {
		Method discover = LazyFluvialOverlay.class.getDeclaredMethod("discover", int.class, int.class);
		discover.setAccessible(true);
		try {
			discover.invoke(overlay, cellX, cellZ);
		} catch (InvocationTargetException failure) {
			if (failure.getCause() instanceof RuntimeException thrown) throw thrown;
			throw failure;
		}
	}

	/** What the watchdog leaves out of the tick, looked at an hour into it: all of a wait that is still running, up to the bound. */
	private static long graceAnHourOn(ExploredLandscape landscape, long tick) {
		return landscape.watchdogGrace(tick, System.nanoTime() + TimeUnit.HOURS.toNanos(1), MAX_TICK);
	}

	@Test
	void theServerThreadsOwnFirstTouchIsLeftOutOfItsTickAndLogged() throws Exception {
		var source = new FloodingSource();
		List<String> info = new CopyOnWriteArrayList<>();
		try (var landscape = this.landscape(source, "dedicated", info)) {
			// This thread is the server thread of a dedicated server; its tick is due in an hour.
			long tick = System.nanoTime() + TimeUnit.HOURS.toNanos(1);
			landscape.attach(null, () -> tick);
			var midTouch = new AtomicLong(-1);
			source.whileFlooding = () -> midTouch.set(graceAnHourOn(landscape, tick));
			discover(landscape.overlay(), 0, 0);
			assertEquals(LandmassWaitGrace.MAX_NANOS, midTouch.get(), "the watchdog counted the server thread's first touch");
			long after = graceAnHourOn(landscape, tick);
			assertTrue(after > 0, "the first touch is left out of its tick");
			assertTrue(after < TimeUnit.SECONDS.toNanos(30), "the first touch was over, but the watchdog still saw it running: " + after);
			assertEquals(1, info.stream().filter(line -> line.contains("the server thread located") && line.contains(" s, for ")).count(), info.toString());
		}
	}

	@Test
	void aFirstTouchThatFailsOnTheServerThreadEndsItsGraceAndSaysSo() throws Exception {
		var source = new FloodingSource();
		source.failure = new LandmassUnavailableException("the region could not be flooded");
		List<String> info = new CopyOnWriteArrayList<>();
		try (var landscape = this.landscape(source, "failed", info)) {
			long tick = System.nanoTime() + TimeUnit.HOURS.toNanos(1);
			landscape.attach(null, () -> tick);
			var midTouch = new AtomicLong(-1);
			source.whileFlooding = () -> midTouch.set(graceAnHourOn(landscape, tick));
			assertThrows(LandmassUnavailableException.class, () -> discover(landscape.overlay(), 0, 0));
			assertEquals(LandmassWaitGrace.MAX_NANOS, midTouch.get());
			assertTrue(graceAnHourOn(landscape, tick) < TimeUnit.SECONDS.toNanos(30), "a failed first touch left the watchdog's grace running");
			assertEquals(1, info.stream().filter(line -> line.contains("the server thread spent") && line.contains("the region could not be flooded")).count(), info.toString());
		}
	}

	/** A chunk worker's first touch that ends while the server thread's still runs does not end the server thread's wait. */
	@Test
	void aChunkWorkersFirstTouchEndingDoesNotEndTheServerThreadsWait() throws Exception {
		var source = new FloodingSource();
		List<String> info = new CopyOnWriteArrayList<>();
		try (var landscape = this.landscape(source, "both", info)) {
			long tick = System.nanoTime() + TimeUnit.HOURS.toNanos(1);
			landscape.attach(null, () -> tick);
			Thread server = Thread.currentThread();
			var midTouch = new AtomicLong(-1);
			var failure = new AtomicReference<Throwable>();
			source.whileFlooding = () -> {
				if (Thread.currentThread() != server) return;
				Thread chunk = new Thread(() -> {
					try { discover(landscape.overlay(), 1, 1); } catch (Throwable thrown) { failure.set(thrown); }
				}, "a-chunk-worker");
				chunk.start();
				try { TestDeadlines.join(chunk, 30, TimeUnit.SECONDS); } catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
				midTouch.set(graceAnHourOn(landscape, tick));
			};
			discover(landscape.overlay(), 0, 0);
			assertEquals(null, failure.get());
			assertEquals(LandmassWaitGrace.MAX_NANOS, midTouch.get(), "a chunk worker's first touch ended the server thread's wait");
		}
	}

	@Test
	void aChunkWorkersFirstTouchIsNoWaitOfTheServerThread() throws Exception {
		var source = new FloodingSource();
		List<String> info = new CopyOnWriteArrayList<>();
		try (var landscape = this.landscape(source, "chunk", info)) {
			long tick = System.nanoTime() + TimeUnit.HOURS.toNanos(1);
			landscape.attach(null, () -> tick);
			var midTouch = new AtomicLong(-1);
			source.whileFlooding = () -> midTouch.set(graceAnHourOn(landscape, tick));
			var failure = new AtomicReference<Throwable>();
			Thread chunk = new Thread(() -> {
				try { discover(landscape.overlay(), 0, 0); } catch (Throwable thrown) { failure.set(thrown); }
			}, "a-chunk-worker");
			chunk.start();
			TestDeadlines.join(chunk, 30, TimeUnit.SECONDS);
			assertFalse(chunk.isAlive());
			assertEquals(null, failure.get());
			assertEquals(0L, midTouch.get(), "a chunk worker's first touch was left out of the server's tick");
			assertEquals(0L, graceAnHourOn(landscape, tick));
			assertEquals(0, info.stream().filter(line -> line.contains("the server thread")).count(), info.toString());
		}
	}
}
