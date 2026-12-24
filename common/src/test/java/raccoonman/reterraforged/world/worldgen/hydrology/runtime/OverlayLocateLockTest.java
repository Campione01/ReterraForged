package raccoonman.reterraforged.world.worldgen.hydrology.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;

import raccoonman.reterraforged.test.TestDeadlines;

/**
 * The overlay's locate lock: a cell's discovery (a region flood included) runs outside it, so a slow discovery never holds back an
 * unrelated cell; merging the discovered plans and publishing the cell happen under it, first writer wins.
 */
@Timeout(value = 60 * TestDeadlines.WATCHDOG_MULTIPLIER, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
@ExtendWith(TestDeadlines.class)
class OverlayLocateLockTest {
	private static final class SlowSource implements LandmassSource {
		final CountDownLatch slowEntered = new CountDownLatch(1);
		final CountDownLatch otherDone = new CountDownLatch(1);
		final AtomicBoolean lockHeldDuringDiscovery = new AtomicBoolean();
		final AtomicInteger discoveries = new AtomicInteger();
		volatile Object locateLock;

		@Override public boolean supportsCellDiscovery() { return true; }
		@Override public int discoveryCellSize() { return 16; }
		@Override public List<Plan> locate(int gx, int gz) { return List.of(); }

		@Override
		public CellDiscovery discoverCell(int cellX, int cellZ, int reach) {
			this.discoveries.incrementAndGet();
			if (Thread.holdsLock(this.locateLock)) this.lockHeldDuringDiscovery.set(true);
			if (cellX == 0 && cellZ == 0) {
				// The slow cell: a first touch flooding its region, still running while the other cell is discovered.
				this.slowEntered.countDown();
				try { assertTrue(TestDeadlines.await(this.otherDone, 20, TimeUnit.SECONDS), "the unrelated cell waited behind the slow one"); }
				catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
			}
			return new CellDiscovery(List.of(), null, ExactOwnership.constant(16, CellDiscovery.UNOWNED));
		}

		@Override public Outcome compute(Plan plan, Work work) { throw new AssertionError("nothing is computed here"); }
	}

	@Test
	void aSlowDiscoveryDoesNotHoldBackAnUnrelatedCellAndTheMergeRunsUnderTheLock() throws Exception {
		var source = new SlowSource();
		try (var overlay = new LazyFluvialOverlay(new CoarseLandBitmap((x, z) -> false), source, LocalSeaRules.PROVISIONAL, 256, 1)) {
			Field lock = LazyFluvialOverlay.class.getDeclaredField("locateLock");
			lock.setAccessible(true);
			source.locateLock = lock.get(overlay);
			var mergedUnderLock = new AtomicBoolean(true);
			overlay.onWait(new LazyFluvialOverlay.WaitListener() {
				@Override public void waited(LazyFluvialOverlay.Landmass landmass, long nanos, boolean point, Throwable failure) { }
				@Override public void located(int blockX, int blockZ, long nanos, int landmasses) {
					if (!Thread.holdsLock(source.locateLock)) mergedUnderLock.set(false);
				}
			});
			Method discover = LazyFluvialOverlay.class.getDeclaredMethod("discover", int.class, int.class);
			discover.setAccessible(true);
			ExecutorService pool = Executors.newSingleThreadExecutor();
			try {
				var slow = pool.submit(() -> discover.invoke(overlay, 0, 0));
				assertTrue(TestDeadlines.await(source.slowEntered, 20, TimeUnit.SECONDS), "the slow discovery never started");
				discover.invoke(overlay, 1000, 0);
				source.otherDone.countDown();
				TestDeadlines.get(slow, 30, TimeUnit.SECONDS);
			} finally {
				source.otherDone.countDown();
				pool.shutdownNow();
			}
			assertFalse(source.lockHeldDuringDiscovery.get(), "the source discovered a cell under the overlay's locate lock");
			assertTrue(mergedUnderLock.get(), "the discovered cell was merged and published outside the locate lock");
			assertEquals(2, source.discoveries.get());
		}
	}
}
