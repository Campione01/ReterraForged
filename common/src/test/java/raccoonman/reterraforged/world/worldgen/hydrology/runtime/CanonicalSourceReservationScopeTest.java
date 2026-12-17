package raccoonman.reterraforged.world.worldgen.hydrology.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;

import raccoonman.reterraforged.test.TestDeadlines;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.GeodesicLandRegions.FloodStage;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.HeapReservations;

/**
 * A lookup reserves its own temporary workspace only: a region another lookup publishes while this one floods is retained by the
 * cache, not reserved again by every lookup in flight; and once its flood is done the lookup holds nothing, although it has not
 * returned yet.
 */
@ExtendWith(TestDeadlines.class)
@Timeout(value = 180 * TestDeadlines.WATCHDOG_MULTIPLIER, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class CanonicalSourceReservationScopeTest {
	private static final String FLOOD_A = "flood-A";
	/** The sampling workers' tiles are counted as retained a moment before or after the workspace is read: that much may differ. */
	private static final long TILE_NOISE = 256L << 10;

	@BeforeAll
	static void bootstrap() {
		TestContexts.bootstrapMinecraft();
	}

	/** Island A (about 90,000 grid nodes), and a larger island B 40,000 blocks east (about 360,000). */
	static boolean land(int x, int z) {
		return Math.abs(x) <= 2400 && Math.abs(z) <= 2400 || Math.abs(x - 40_000) <= 4800 && Math.abs(z) <= 4800;
	}

	/** A's reservation at the end of its search; B floods and publishes while A holds its first tile when asked to. */
	private static long[] reservedAtTheEndOfTheSearch(Path directory, boolean publishB) throws Exception {
		var holdingFirst = new CountDownLatch(1);
		var resume = new CountDownLatch(1);
		var searched = new CountDownLatch(1);
		var finish = new CountDownLatch(1);
		ExecutorService pool = Executors.newSingleThreadExecutor(task -> new Thread(task, FLOOD_A));
		try (var world = StoredFloodWorld.open(directory, CanonicalSourceReservationScopeTest::land)) {
			world.topology().probeFloods(stage -> {
				if (!Thread.currentThread().getName().equals(FLOOD_A)) return;
				try {
					if (stage == FloodStage.CLAIMED_FIRST) {
						holdingFirst.countDown();
						TestDeadlines.await(resume, 60, TimeUnit.SECONDS);
					} else if (stage == FloodStage.SEARCHED) {
						searched.countDown();
						TestDeadlines.await(finish, 60, TimeUnit.SECONDS);
					}
				} catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
			});
			var a = pool.submit(() -> world.source.discoverCell(0, 0, LocalSeaRules.PROVISIONAL.trigger()));
			assertTrue(TestDeadlines.await(holdingFirst, 60, TimeUnit.SECONDS));
			long retainedByB = 0;
			if (publishB) {
				long before = world.topology().retainedBytes();
				assertEquals(1, world.discover(40_000 / 16, 0).plans().size());
				assertEquals(1, world.source.geodesicBuilds(), "B's region was published while A floods");
				retainedByB = world.topology().retainedBytes() - before;
			}
			resume.countDown();
			assertTrue(TestDeadlines.await(searched, 60, TimeUnit.SECONDS));
			long reserved = world.reservations.reserved();
			finish.countDown();
			assertEquals(1, TestDeadlines.get(a, 60, TimeUnit.SECONDS).plans().size());
			assertEquals(0, world.reservations.live(), "a finished lookup closed its reservation");
			return new long[] {reserved, retainedByB};
		} finally {
			resume.countDown();
			finish.countDown();
			pool.shutdownNow();
		}
	}

	@Test
	void aRegionPublishedMeanwhileIsNotReservedAgainByTheLookupStillFlooding(@TempDir Path directory) throws Exception {
		long alone = reservedAtTheEndOfTheSearch(directory.resolve("alone"), false)[0];
		long[] beside = reservedAtTheEndOfTheSearch(directory.resolve("beside"), true);
		assertTrue(alone > HeapReservations.FLOOR_BYTES, "A holds a reservation at the end of its search: " + alone);
		assertTrue(beside[1] > 8 * TILE_NOISE, "B's published region is retained by the cache: " + beside[1]);
		assertTrue(Math.abs(beside[0] - alone) <= TILE_NOISE, "A's reservation grew by B's published region: alone " + alone + ", beside B " + beside[0] + ", B retains " + beside[1]);
	}
}
