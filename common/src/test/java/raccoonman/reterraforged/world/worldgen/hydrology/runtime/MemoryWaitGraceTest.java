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
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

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
 * Review m3: a lookup refused for the heap that other region floods hold waits for them to end before it is tried again. That
 * wait is a wait for land like the wait for a landmass: the overlay tells its listener, holding no lock, and on the server
 * thread of a dedicated server the watchdog leaves it out of the tick (and one line says what the thread waited for).
 */
@Timeout(value = 60 * TestDeadlines.WATCHDOG_MULTIPLIER, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
@ExtendWith(TestDeadlines.class)
class MemoryWaitGraceTest {
	@TempDir
	Path temp;

	/** A source whose first discovery is refused for other floods' heap; its admitAgain is the wait for them. */
	private static final class WaitingSource implements LandmassSource {
		final AtomicInteger discoveries = new AtomicInteger(), waits = new AtomicInteger(), retries = new AtomicInteger();
		final AtomicBoolean lockHeldWhileWaiting = new AtomicBoolean();
		volatile Object locateLock;
		volatile Runnable whileWaiting = () -> {};
		volatile boolean floodsEnd = true, othersInTheWay = true;
		int refusals = 1;

		@Override public boolean supportsCellDiscovery() { return true; }
		@Override public int discoveryCellSize() { return 16; }
		@Override public List<Plan> locate(int gx, int gz) { return List.of(); }

		@Override
		public CellDiscovery discoverCell(int cellX, int cellZ, int reach) {
			if (this.discoveries.getAndIncrement() < this.refusals) {
				throw LandmassUnavailableException.memory("Geodesic discovery needs 1048576 heap bytes; 1 reserved by other floods", 1 << 20, new IllegalStateException("another flood"));
			}
			return new CellDiscovery(List.of(), null, ExactOwnership.constant(16, CellDiscovery.UNOWNED));
		}

		@Override public boolean waitsForOtherFloods(LandmassUnavailableException refused) { return this.othersInTheWay && refused.memoryRefusal(); }

		@Override
		public boolean admitAgain(LandmassUnavailableException refused) {
			this.waits.incrementAndGet();
			if (this.locateLock != null && Thread.holdsLock(this.locateLock)) this.lockHeldWhileWaiting.set(true);
			this.whileWaiting.run();
			return this.floodsEnd;
		}

		@Override
		public <T> T retry(LandmassUnavailableException refused, java.util.function.Supplier<T> call) {
			this.retries.incrementAndGet();
			return call.get();
		}

		@Override public Outcome compute(Plan plan, Work work) { throw new AssertionError("nothing is computed here"); }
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

	private ExploredLandscape landscape(WaitingSource source, String name, List<String> info) throws Exception {
		Path world = this.temp.resolve(name);
		StoreLandmasses.createEmptyStore(world);
		var store = LandmassStore.open(world, StoreLandmasses.identity(), ignored -> {});
		var landscape = new ExploredLandscape(store, source, new CoarseLandBitmap((x, z) -> false), StoreLandmasses.UNITS, FluvialQuality.BALANCED, 8, info::add, ignored -> {});
		var lock = LazyFluvialOverlay.class.getDeclaredField("locateLock");
		lock.setAccessible(true);
		source.locateLock = lock.get(landscape.overlay());
		return landscape;
	}

	@Test
	void theServerThreadsWaitForOtherFloodsMemoryIsLeftOutOfItsTickAndLogged() throws Exception {
		var source = new WaitingSource();
		List<String> info = new CopyOnWriteArrayList<>();
		try (var landscape = this.landscape(source, "dedicated", info)) {
			// This thread is the server thread of a dedicated server; its tick is due in an hour.
			long tick = System.nanoTime() + TimeUnit.HOURS.toNanos(1), max = TimeUnit.SECONDS.toNanos(60);
			landscape.attach(null, () -> tick);
			var midWait = new AtomicLong(-1);
			// The watchdog looks an hour into the wait: all of it, up to the grace's bound, is left out.
			source.whileWaiting = () -> midWait.set(landscape.watchdogGrace(tick, System.nanoTime() + TimeUnit.HOURS.toNanos(1), max));
			discover(landscape.overlay(), 0, 0);
			assertEquals(2, source.discoveries.get(), "refused, waited, tried once more");
			assertEquals(1, source.waits.get());
			assertEquals(1, source.retries.get(), "the retry did not run as the source's retry (review 3, item 1)");
			assertFalse(source.lockHeldWhileWaiting.get(), "the wait ran under the overlay's locate lock");
			assertEquals(LandmassWaitGrace.MAX_NANOS, midWait.get(), "the watchdog counted the wait for other floods' memory");
			long after = landscape.watchdogGrace(tick, System.nanoTime() + TimeUnit.HOURS.toNanos(1), max);
			assertTrue(after > 0, "the finished wait stays left out of its tick");
			assertTrue(after < TimeUnit.SECONDS.toNanos(30), "the wait was over, but the watchdog still saw it running: " + after);
			assertEquals(1, info.stream().filter(line -> line.contains("the server thread waited") && line.contains("memory other landmass floods held")).count(), info.toString());
			// Review 3, item 4: the refused first try is not reported as the end of the request.
			assertEquals(0, info.stream().filter(line -> line.contains("could not be had")).count(), info.toString());
			assertEquals(1, info.stream().filter(line -> line.contains("refused it for memory") && line.contains("tried once more")).count(), info.toString());
		}
	}

	@Test
	void theLastDiscoveryMemoryRefusalDoesNotPromiseAnotherTry() throws Exception {
		var source = new WaitingSource();
		source.refusals = 2;
		List<String> info = new CopyOnWriteArrayList<>();
		try (var landscape = this.landscape(source, "second refusal", info)) {
			landscape.attach(null, () -> System.nanoTime() + TimeUnit.HOURS.toNanos(1));
			var refused = assertThrows(LandmassUnavailableException.class, () -> discover(landscape.overlay(), 0, 0));
			assertTrue(refused.memoryRefusal());
			assertEquals(2, source.discoveries.get());
			assertEquals(1, source.waits.get());
			assertEquals(1, source.retries.get());

			var refusals = info.stream().filter(line -> line.contains("the source refused it for memory")).toList();
			assertEquals(2, refusals.size(), info.toString());
			assertTrue(refusals.getFirst().contains("tried once more"), refusals.getFirst());
			assertFalse(refusals.getLast().contains("tried once more"), "the final refusal promised another retry: " + refusals.getLast());
			assertTrue(refusals.getLast().contains("this request fails"), refusals.getLast());
		}
	}

	@Test
	void aWaitThatEndsWithoutRoomFailsTheRequestAndSaysSo() throws Exception {
		var source = new WaitingSource();
		source.floodsEnd = false;
		List<String> info = new CopyOnWriteArrayList<>();
		try (var landscape = this.landscape(source, "refused", info)) {
			long tick = System.nanoTime() + TimeUnit.HOURS.toNanos(1);
			landscape.attach(null, () -> tick);
			var refused = assertThrows(LandmassUnavailableException.class, () -> discover(landscape.overlay(), 0, 0));
			assertTrue(refused.memoryRefusal());
			assertEquals(1, source.discoveries.get(), "nothing is tried again");
			assertEquals(1, info.stream().filter(line -> line.contains("memory other landmass floods held") && line.contains("this request fails")).count(), info.toString());
			// No locate follows to end it: the wait itself must have ended the grace.
			long max = TimeUnit.SECONDS.toNanos(60), after = landscape.watchdogGrace(tick, System.nanoTime() + TimeUnit.HOURS.toNanos(1), max);
			assertTrue(after < TimeUnit.SECONDS.toNanos(30), "the wait was over, but the watchdog still saw it running: " + after);
		}
	}

	/** A refusal that no other flood is in the way of is read again after the shared collection: that is no wait for anybody. */
	@Test
	void aMemoryRefusalNoOtherFloodIsInTheWayOfIsNoWait() throws Exception {
		var source = new WaitingSource();
		source.othersInTheWay = false;
		List<String> info = new CopyOnWriteArrayList<>();
		try (var landscape = this.landscape(source, "collection", info)) {
			long tick = System.nanoTime() + TimeUnit.HOURS.toNanos(1), max = TimeUnit.SECONDS.toNanos(60);
			landscape.attach(null, () -> tick);
			var during = new AtomicLong(-1);
			// No wait runs while the refusal is read again: what the watchdog leaves out does not grow in the hour looked ahead.
			// (The source's first answer before it, the locate, is a wait of its own: review 2, minor 3.)
			source.whileWaiting = () -> {
				long now = System.nanoTime();
				during.set(landscape.watchdogGrace(tick, now + TimeUnit.HOURS.toNanos(1), max) - landscape.watchdogGrace(tick, now, max));
			};
			discover(landscape.overlay(), 0, 0);
			assertEquals(2, source.discoveries.get(), "refused, read again, tried once more");
			assertEquals(1, source.waits.get());
			assertEquals(0L, during.get(), "the watchdog was told of a wait for other floods that nobody waited");
			assertEquals(0, info.stream().filter(line -> line.contains("memory other landmass floods held")).count(), info.toString());
		}
	}

	@Test
	void aChunkThreadsWaitIsNoWaitOfTheServerThread() throws Exception {
		var source = new WaitingSource();
		List<String> info = new CopyOnWriteArrayList<>();
		try (var landscape = this.landscape(source, "chunk", info)) {
			long tick = System.nanoTime() + TimeUnit.HOURS.toNanos(1), max = TimeUnit.SECONDS.toNanos(60);
			landscape.attach(null, () -> tick);
			var failure = new java.util.concurrent.atomic.AtomicReference<Throwable>();
			Thread chunk = new Thread(() -> {
				try { discover(landscape.overlay(), 0, 0); } catch (Throwable thrown) { failure.set(thrown); }
			}, "a-chunk-worker");
			chunk.start();
			TestDeadlines.join(chunk, 30, TimeUnit.SECONDS);
			assertFalse(chunk.isAlive());
			assertEquals(null, failure.get());
			assertEquals(1, source.waits.get());
			assertEquals(0L, landscape.watchdogGrace(tick, System.nanoTime() + TimeUnit.HOURS.toNanos(1), max), "a chunk worker's wait was left out of the server's tick");
			assertEquals(0, info.stream().filter(line -> line.contains("memory other landmass floods held")).count());
		}
	}
}
