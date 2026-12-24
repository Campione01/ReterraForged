package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.test.TestDeadlines;

/**
 * Review A M3 and delta item 3: the process-wide admission collection runs at most once per interval, plus one early
 * collection after the floor for a request the reading after the last collection would have covered, and one after each large
 * release (no sooner than the floor); concurrent refusals share a collection.
 */
class AdmissionCollectorTest {
	private static final long SHORT = 1L << 20, AMPLE = 1L << 30, MIB = 1L << 20;

	@Test
	void theIntervalIsThirtySecondsAndTheFloorFive() {
		assertEquals(TimeUnit.SECONDS.toNanos(30), AdmissionCollector.INTERVAL_NANOS);
		assertEquals(TimeUnit.SECONDS.toNanos(5), AdmissionCollector.FLOOR_NANOS);
	}

	@Test
	void nearMissReadsOnlyAfterCompletionAndDoesNotRepeatAnIgnoredRequest() {
		var clock = new AtomicLong();
		var heap = new AtomicLong(SHORT);
		var calls = new AtomicLong();
		var polls = new AtomicLong();
		var collector = new AdmissionCollector(clock::get, calls::incrementAndGet, () -> () -> {
			if (calls.get() == 2L) {
				clock.addAndGet(AdmissionCollector.FLOOR_NANOS);
				return false;
			}
			assertEquals(1, calls.get());
			if (polls.incrementAndGet() == 1L) return false;
			heap.set(AMPLE);
			return true;
		});
		var recovered = collector.collectNearMiss(heap::get, AMPLE, () -> false);
		assertEquals(new AdmissionCollector.Reading(AMPLE, true, true), recovered);
		assertEquals(1, calls.get());
		heap.set(SHORT);
		var ignored = collector.collectNearMiss(heap::get, AMPLE, () -> false);
		assertEquals(new AdmissionCollector.Reading(SHORT, true, false), ignored);
		assertEquals(2, calls.get());
		assertThrows(CancellationException.class, () -> collector.collectNearMiss(heap::get, AMPLE, () -> true));
		assertEquals(2, calls.get());
	}

	@Test
	void wideEpochUsesItsOneCoveredCollectionAtTheFloor() {
		var clock = new AtomicLong();
		var heap = new AtomicLong(2_076_000_000L);
		long required = 837_183_917L;
		var collector = new AdmissionCollector(GraphAdmissionFixture.boundedClock(clock, 32), () -> heap.set(2_076_000_000L));
		collector.reread(heap::get, required);
		heap.set(769_462_617L);
		clock.set(AdmissionCollector.FLOOR_NANOS - 4);
		assertThrows(CancellationException.class, () -> collector.awaitCoveredFloor(required, () -> true));
		var checks = new AtomicLong();
		collector.awaitCoveredFloor(required, () -> {
			checks.incrementAndGet();
			clock.incrementAndGet();
			return false;
		});
		assertTrue(checks.get() >= 4, "the final cancellation check alone cannot reach the floor");
		assertEquals(2_076_000_000L, collector.reread(heap::get, required));
		assertEquals(2, collector.collections());
		heap.set(769_462_617L);
		collector.awaitCoveredFloor(required, () -> { throw new AssertionError("early collection already taken"); });
		assertEquals(769_462_617L, collector.reread(heap::get, required));
	}

	@Test
	void largeReleaseWaitsForTheFloorEvenAfterCoveredCollectionWasSpent() {
		var clock = new AtomicLong();
		var collector = new AdmissionCollector(GraphAdmissionFixture.boundedClock(clock, 32), () -> {});
		collector.reread(() -> AMPLE, AMPLE);
		clock.set(TimeUnit.SECONDS.toNanos(5));
		collector.reread(() -> SHORT, AMPLE);
		assertEquals(2, collector.collections());
		clock.set(TimeUnit.SECONDS.toNanos(6));
		collector.noteRelease(AdmissionCollector.LARGE_RELEASE_BYTES);
		clock.set(TimeUnit.SECONDS.toNanos(7));
		collector.awaitCoveredFloor(AMPLE, () -> {
			clock.updateAndGet(now -> Math.min(TimeUnit.SECONDS.toNanos(10), now + TimeUnit.SECONDS.toNanos(1)));
			return false;
		});
		assertEquals(TimeUnit.SECONDS.toNanos(10), clock.get());
		collector.reread(() -> AMPLE, AMPLE);
		assertEquals(3, collector.collections());
	}

	@Test
	void aRefusalInsideTheIntervalOnlyReadsAgain() {
		var clock = new AtomicLong(5L);
		var runs = new AtomicLong();
		var collector = new AdmissionCollector(clock::get, runs::incrementAndGet);
		var reads = new AtomicLong();
		assertEquals(SHORT, collector.reread(() -> { reads.incrementAndGet(); return SHORT; }, AMPLE));
		assertEquals(1, runs.get(), "the first refusal collects");
		for (int i = 0; i < 5; i++) {
			clock.addAndGet(AdmissionCollector.FLOOR_NANOS);
			collector.reread(() -> { reads.incrementAndGet(); return SHORT; }, AMPLE);
		}
		clock.set(5L + AdmissionCollector.INTERVAL_NANOS - 1);
		collector.reread(() -> { reads.incrementAndGet(); return SHORT; }, AMPLE);
		assertEquals(1, runs.get(), "a lasting shortage costs one collection per interval");
		assertEquals(7, reads.get(), "every refusal reads free heap again");
		clock.addAndGet(1);
		collector.reread(() -> SHORT, AMPLE);
		assertEquals(2, runs.get(), "the next interval allows one more");
		assertEquals(2, collector.collections());
	}

	@Test
	void anEarlyCollectionAfterTheFloorWhenTheLastCollectionsReadingWouldHaveCoveredTheRequest() {
		var clock = new AtomicLong(5L);
		var heap = new AtomicLong(SHORT);
		var collector = new AdmissionCollector(clock::get, () -> heap.set(AMPLE));
		assertEquals(AMPLE, collector.reread(heap::get, AMPLE));
		assertEquals(1, collector.collections());
		// Garbage fills the heap again; the next request needs no more than the last collection left free.
		heap.set(SHORT);
		clock.addAndGet(AdmissionCollector.FLOOR_NANOS - 1);
		assertEquals(SHORT, collector.reread(heap::get, AMPLE / 2));
		assertEquals(1, collector.collections(), "no collection inside the floor");
		clock.addAndGet(1);
		assertEquals(AMPLE, collector.reread(heap::get, AMPLE / 2));
		assertEquals(2, collector.collections(), "one early collection inside the interval");
		heap.set(SHORT);
		clock.addAndGet(AdmissionCollector.FLOOR_NANOS);
		assertEquals(SHORT, collector.reread(heap::get, AMPLE / 2));
		assertEquals(2, collector.collections(), "only one early collection per interval");
		clock.set(5L + AdmissionCollector.INTERVAL_NANOS);
		assertEquals(AMPLE, collector.reread(heap::get, AMPLE));
		assertEquals(3, collector.collections(), "the next interval collects on schedule");
		heap.set(SHORT);
		clock.addAndGet(AdmissionCollector.FLOOR_NANOS);
		assertEquals(AMPLE, collector.reread(heap::get, AMPLE / 2));
		assertEquals(4, collector.collections(), "each interval allows its own early collection");
	}

	/** Review A delta: a finished computation released 3,000 MiB; a 1,000 MiB request 10 s later collects although live data looked short. */
	@Test
	void aLargeReleaseLetsTheNextRefusalCollectOnceAfterTheFloor() {
		var clock = new AtomicLong(5L);
		var heap = new AtomicLong(500 * MIB);
		var afterCollection = new AtomicLong(500 * MIB);
		var collector = new AdmissionCollector(clock::get, () -> heap.set(afterCollection.get()));
		assertEquals(500 * MIB, collector.reread(heap::get, 1000 * MIB));
		assertEquals(1, collector.collections());
		afterCollection.set(3500 * MIB);
		collector.noteRelease(3000 * MIB);
		clock.addAndGet(TimeUnit.SECONDS.toNanos(10));
		assertEquals(3500 * MIB, collector.reread(heap::get, 1000 * MIB), "the release made the last reading stale");
		assertEquals(2, collector.collections());
		heap.set(500 * MIB);
		clock.addAndGet(AdmissionCollector.FLOOR_NANOS);
		assertEquals(500 * MIB, collector.reread(heap::get, 4000 * MIB));
		assertEquals(2, collector.collections(), "one collection per release");
	}

	@Test
	void withoutAReleaseTheSameRefusalOnlyReadsAgain() {
		var clock = new AtomicLong(5L);
		var heap = new AtomicLong(500 * MIB);
		var afterCollection = new AtomicLong(500 * MIB);
		var collector = new AdmissionCollector(clock::get, () -> heap.set(afterCollection.get()));
		collector.reread(heap::get, 1000 * MIB);
		afterCollection.set(3500 * MIB);
		collector.noteRelease(AdmissionCollector.LARGE_RELEASE_BYTES - 1);
		clock.addAndGet(TimeUnit.SECONDS.toNanos(10));
		assertEquals(500 * MIB, collector.reread(heap::get, 1000 * MIB), "a small release is not a reason to collect");
		assertEquals(1, collector.collections());
	}

	@Test
	void aReleaseInsideTheFloorWaitsForTheFloor() {
		var clock = new AtomicLong(5L);
		var heap = new AtomicLong(500 * MIB);
		var afterCollection = new AtomicLong(500 * MIB);
		var collector = new AdmissionCollector(clock::get, () -> heap.set(afterCollection.get()));
		collector.reread(heap::get, 1000 * MIB);
		afterCollection.set(3500 * MIB);
		collector.noteRelease(3000 * MIB);
		clock.addAndGet(AdmissionCollector.FLOOR_NANOS - 1);
		assertEquals(500 * MIB, collector.reread(heap::get, 1000 * MIB));
		assertEquals(1, collector.collections(), "the floor still applies");
		clock.addAndGet(1);
		assertEquals(3500 * MIB, collector.reread(heap::get, 1000 * MIB));
		assertEquals(2, collector.collections());
	}

	@Test
	void aRequestTheLastCollectionsReadingWouldNotHaveCoveredWaitsForTheInterval() {
		var clock = new AtomicLong(5L);
		var heap = new AtomicLong(SHORT);
		var collector = new AdmissionCollector(clock::get, () -> {});
		assertEquals(SHORT, collector.reread(heap::get, AMPLE));
		clock.addAndGet(2 * AdmissionCollector.FLOOR_NANOS);
		assertEquals(SHORT, collector.reread(heap::get, SHORT + 1));
		assertEquals(1, collector.collections(), "live data, not garbage, is short: collecting again would not help");
		assertEquals(SHORT, collector.reread(heap::get, SHORT));
		assertEquals(2, collector.collections(), "a request equal to the last reading is covered");
	}

	@Test
	void concurrentRefusalsShareOneCollectionAndReadAfterIt() throws Exception {
		int callers = 8;
		var collecting = new CountDownLatch(1);
		var competing = new CountDownLatch(callers - 1);
		var done = new AtomicBoolean();
		var collector = new AdmissionCollector(() -> 0L, () -> {
			collecting.countDown();
			try {
				assertTrue(TestDeadlines.await(competing, 10, TimeUnit.SECONDS), "refusals arrived during the first collection");
			} catch (InterruptedException interrupted) {
				Thread.currentThread().interrupt();
				throw new AssertionError(interrupted);
			}
			done.set(true);
		});
		var pool = Executors.newFixedThreadPool(callers);
		try {
			List<Future<Long>> results = new ArrayList<>();
			results.add(pool.submit(() -> collector.reread(() -> done.get() ? AMPLE : SHORT, AMPLE)));
			assertTrue(TestDeadlines.await(collecting, 10, TimeUnit.SECONDS), "the first refusal started the collection");
			for (int i = 1; i < callers; i++) {
				results.add(pool.submit(() -> {
					competing.countDown();
					return collector.reread(() -> done.get() ? AMPLE : SHORT, AMPLE);
				}));
			}
			List<Long> seen = new ArrayList<>();
			for (var result : results) seen.add(TestDeadlines.get(result, 10, TimeUnit.SECONDS));
			assertEquals(1, collector.collections());
			assertEquals(callers, seen.size());
			assertTrue(seen.stream().allMatch(value -> value == AMPLE), "a refusal arriving during the collection reads after it: " + seen);
		} finally {
			pool.shutdownNow();
		}
	}
}
