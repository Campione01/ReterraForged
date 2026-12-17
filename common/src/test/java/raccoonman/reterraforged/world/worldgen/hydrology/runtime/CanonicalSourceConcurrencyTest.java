package raccoonman.reterraforged.world.worldgen.hydrology.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;

import raccoonman.reterraforged.test.TestDeadlines;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.GeodesicLandRegions.FloodStage;

/**
 * The canonical source answers concurrent lookups each with state of its own, with a store attached and the sampling pool
 * running: a first touch flooding one island does not hold back a lookup on another, and concurrent lookups answer exactly as
 * one thread does, each region flooded once.
 */
@ExtendWith(TestDeadlines.class)
@Timeout(value = 180 * TestDeadlines.WATCHDOG_MULTIPLIER, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class CanonicalSourceConcurrencyTest {
	private static final String SLOW = "slow-first-touch";

	@BeforeAll
	static void bootstrap() {
		TestContexts.bootstrapMinecraft();
	}

	/** Island A around the origin, island B 40,000 blocks east. */
	static boolean land(int x, int z) {
		return Math.abs(x) <= 1200 && Math.abs(z) <= 1200 || Math.abs(x - 40_000) <= 160 && Math.abs(z) <= 160;
	}

	@Test
	void aFirstTouchFloodingOneIslandDoesNotHoldBackALookupOnAnother(@TempDir Path directory) throws Exception {
		try (var world = StoredFloodWorld.open(directory, CanonicalSourceConcurrencyTest::land)) {
			var floodingA = new CountDownLatch(1);
			var otherDone = new CountDownLatch(1);
			var heldBack = new AtomicBoolean();
			// A's flood holds its first tile until B's lookup has finished: under one lock for every lookup that never happens.
			world.topology().probeFloods(stage -> {
				if (stage == FloodStage.CLAIMED_FIRST && Thread.currentThread().getName().equals(SLOW)) {
					floodingA.countDown();
					try { if (!TestDeadlines.await(otherDone, 30, TimeUnit.SECONDS)) heldBack.set(true); }
					catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
				}
			});
			ExecutorService slow = Executors.newSingleThreadExecutor(task -> new Thread(task, SLOW));
			try {
				var a = slow.submit(() -> world.discover(0, 0));
				assertTrue(TestDeadlines.await(floodingA, 60, TimeUnit.SECONDS));
				var b = world.discover(40_000 / 16, 0);
				otherDone.countDown();
				var cellA = TestDeadlines.get(a, 60, TimeUnit.SECONDS);
				assertEquals(1, b.plans().size());
				assertEquals(1, cellA.plans().size());
				assertFalse(heldBack.get(), "the lookup on island B waited for island A's flood");
			} finally {
				otherDone.countDown();
				slow.shutdownNow();
			}
		}
	}

	/**
	 * A lookup the store answers costs nothing of the heap account: it reads no free heap (and so none of the topology's sizes,
	 * which are read under the topology's locks). The cell is far enough inside its island for the stored index to prove it.
	 */
	@Test
	void aLookupTheStoreAnswersReadsNoFreeHeap(@TempDir Path directory) throws Exception {
		var reads = new java.util.concurrent.atomic.AtomicInteger();
		java.util.function.LongSupplier heap = () -> {
			reads.incrementAndGet();
			return StoredFloodWorld.AMPLE;
		};
		try (var world = StoredFloodWorld.open(directory, (x, z) -> Math.abs(x) <= 1600 && Math.abs(z) <= 1600, heap, new java.util.concurrent.atomic.AtomicInteger())) {
			String flooded = StoredFloodWorld.describe(world.discover(5, 7));
			assertTrue(reads.get() > 0, "the first touch read the free heap for its flood");
			assertEquals(1, world.source.geodesicBuilds());
			// The publisher writes the region on its own thread; from then on the store answers.
			world.awaitPublications();
			reads.set(0);
			assertEquals(flooded, StoredFloodWorld.describe(world.discover(5, 7)));
			assertEquals(0, reads.get(), "a lookup the store answered read the free heap");
			// A cell at the coast is not proved by the stored index alone: the lookup samples it, and reads the heap first.
			world.discover(1600 / 16, 0);
			assertTrue(reads.get() > 0, "a lookup that samples terrain reads the free heap before it does");
			assertEquals(1, world.source.geodesicBuilds());
		}
	}

	@Test
	void concurrentLookupsAnswerAsOneThreadDoesAndFloodEachRegionOnce(@TempDir Path directory) throws Exception {
		List<int[]> cells = new ArrayList<>();
		for (int i = -60; i <= 60; i += 7) for (int j = -60; j <= 60; j += 11) cells.add(new int[] {i, j});
		cells.add(new int[] {40_000 / 16, 3});
		List<String> serial = new ArrayList<>();
		long builds;
		try (var world = StoredFloodWorld.open(directory.resolve("serial"), CanonicalSourceConcurrencyTest::land)) {
			for (int[] cell : cells) serial.add(StoredFloodWorld.describe(world.discover(cell[0], cell[1])));
			builds = world.source.geodesicBuilds();
		}
		int threads = 8;
		try (var world = StoredFloodWorld.open(directory.resolve("concurrent"), CanonicalSourceConcurrencyTest::land)) {
			ExecutorService pool = Executors.newFixedThreadPool(threads);
			try {
				// The first eight requests leave together: eight first touches of island A at once.
				var together = new CyclicBarrier(threads);
				List<Future<String>> answers = new ArrayList<>();
				for (int i = 0; i < cells.size(); i++) {
					int[] cell = cells.get(i);
					boolean first = i < threads;
					answers.add(pool.submit(() -> {
						if (first) TestDeadlines.await(together, 30, TimeUnit.SECONDS);
						return StoredFloodWorld.describe(world.discover(cell[0], cell[1]));
					}));
				}
				for (int i = 0; i < cells.size(); i++) assertEquals(serial.get(i), TestDeadlines.get(answers.get(i), 120, TimeUnit.SECONDS), "cell " + cells.get(i)[0] + ", " + cells.get(i)[1]);
			} finally {
				pool.shutdownNow();
			}
			assertEquals(0, world.source.activeLookups());
			assertEquals(builds, world.source.geodesicBuilds(), "each region was flooded once, as by one thread");
			assertEquals(0, world.topology().duplicateFloods());
		}
	}
}
