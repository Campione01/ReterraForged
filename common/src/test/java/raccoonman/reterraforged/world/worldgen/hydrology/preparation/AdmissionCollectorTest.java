package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.Test;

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
		var done = new AtomicBoolean();
		var collector = new AdmissionCollector(System::nanoTime, () -> {
			try {
				Thread.sleep(100);
			} catch (InterruptedException interrupted) {
				Thread.currentThread().interrupt();
			}
			done.set(true);
		});
		var start = new CountDownLatch(1);
		List<Thread> threads = new ArrayList<>();
		List<Long> seen = java.util.Collections.synchronizedList(new ArrayList<>());
		for (int i = 0; i < 8; i++) {
			var thread = new Thread(() -> {
				try {
					start.await();
				} catch (InterruptedException interrupted) {
					return;
				}
				seen.add(collector.reread(() -> done.get() ? AMPLE : SHORT, AMPLE));
			});
			thread.start();
			threads.add(thread);
		}
		start.countDown();
		for (Thread thread : threads) thread.join(10_000);
		assertEquals(1, collector.collections());
		assertEquals(8, seen.size());
		assertTrue(seen.stream().allMatch(value -> value == AMPLE), "a refusal arriving during the collection reads after it: " + seen);
	}
}
