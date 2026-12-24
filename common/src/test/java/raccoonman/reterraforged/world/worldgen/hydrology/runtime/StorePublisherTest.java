package raccoonman.reterraforged.world.worldgen.hydrology.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.lang.reflect.Field;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.LockSupport;
import java.util.function.BooleanSupplier;

import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;

import raccoonman.reterraforged.test.TestDeadlines;

/**
 * Publisher writes and callbacks run on their own thread. Latches and the publisher's settled signal order the tests. A fake
 * clock controls retries, and the real monotonic clock bounds a close even when a claimed write stays blocked.
 */
@Timeout(value = 60 * TestDeadlines.WATCHDOG_MULTIPLIER, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
@ExtendWith(TestDeadlines.class)
class StorePublisherTest {
	private static final String NAME = "store-publisher-test";
	private static final long WAIT = TimeUnit.SECONDS.toNanos(30L * TestDeadlines.WATCHDOG_MULTIPLIER);

	/** A publication that records who wrote it and how often, can be held inside its write, and can fail. */
	private static final class Recorded implements StorePublisher.Publication {
		final String label;
		final List<String> order;
		final CountDownLatch inside = new CountDownLatch(1), release;
		final List<String> writers = new CopyOnWriteArrayList<>(), told = new CopyOnWriteArrayList<>();
		final AtomicInteger writes = new AtomicInteger(), overs = new AtomicInteger();
		final AtomicReference<Throwable> over = new AtomicReference<>();
		volatile boolean fails, worthTrying = true, daemon, belowNormalPriority;

		Recorded(String label, List<String> order, boolean held) {
			this.label = label;
			this.order = order;
			this.release = new CountDownLatch(held ? 1 : 0);
		}

		@Override
		public void write() throws IOException {
			Thread self = Thread.currentThread();
			this.writers.add(self.getName());
			this.daemon = self.isDaemon();
			this.belowNormalPriority = self.getPriority() < Thread.NORM_PRIORITY;
			this.writes.incrementAndGet();
			this.inside.countDown();
			try {
				this.release.await();
			} catch (InterruptedException interrupted) {
				Thread.currentThread().interrupt();
			}
			if (this.fails) throw new IOException("the store refused " + this.label);
			this.order.add(this.label);
		}

		@Override
		public boolean worthTrying(Throwable last) {
			return this.worthTrying;
		}

		@Override
		public void over(@Nullable Throwable failure) {
			this.overs.incrementAndGet();
			this.over.set(failure);
			this.told.add(Thread.currentThread().getName());
		}
	}

	private static StorePublisher publisher(AtomicInteger settled, AtomicLong clock) {
		return new StorePublisher(NAME, settled::incrementAndGet, clock::get);
	}

	@Test
	void handingOverNeverWaitsForAWriteAndTheWritesRunOneAfterAnotherOnThePublishersThread() throws Exception {
		var settled = new AtomicInteger();
		var publisher = publisher(settled, new AtomicLong());
		List<String> order = new CopyOnWriteArrayList<>();
		var first = new Recorded("first", order, true);
		var second = new Recorded("second", order, false);
		var handedOver = new CountDownLatch(2);
		// Another thread hands both over: were a write done on the caller's thread, it would stay inside the first one.
		Thread caller = new Thread(() -> {
			publisher.submit(first);
			handedOver.countDown();
			publisher.submit(second);
			handedOver.countDown();
		}, "a-request");
		try {
			caller.start();
			assertTrue(TestDeadlines.await(handedOver, 30, TimeUnit.SECONDS), "handing a publication over waited for a write");
			assertTrue(TestDeadlines.await(first.inside, 30, TimeUnit.SECONDS), "the first publication is being written");
			assertEquals(0, second.writes.get(), "the second was written beside the first");
			assertEquals(2, publisher.pending(), "the one in hand and the one queued");
			assertEquals(0, settled.get());
			first.release.countDown();
			assertTrue(publisher.awaitSettled(WAIT));
			assertEquals(List.of("first", "second"), order, "written in the order they were handed over");
			assertEquals(List.of(NAME), first.writers);
			assertEquals(List.of(NAME), second.writers);
			assertTrue(first.daemon && first.belowNormalPriority, "the publisher is a daemon at below-normal priority");
			assertNull(first.over.get());
			assertEquals(1, first.overs.get());
			assertEquals(new StorePublisher.Counts(2, 0, 0, 0), publisher.counts());
			assertEquals(1, settled.get(), "nothing was pending once, after both");
		} finally {
			first.release.countDown();
			assertTrue(publisher.close());
		}
	}

	@Test
	void invalidOrOverflowingChargesLeaveAdmissionUnchanged() throws Exception {
		var publisher = publisher(new AtomicInteger(), new AtomicLong());
		List<String> order = new CopyOnWriteArrayList<>();
		var inHand = new Recorded("in hand", order, true);
		var invalid = new Recorded("invalid", order, false);
		try {
			assertThrows(IllegalArgumentException.class, () -> publisher.submit(invalid, -1L));
			assertEquals(0L, publisher.retainedBytes());
			assertTrue(publisher.submit(inHand, Long.MAX_VALUE));
			assertTrue(TestDeadlines.await(inHand.inside, 30, TimeUnit.SECONDS));
			assertThrows(ArithmeticException.class, () -> publisher.submit(invalid, 1L));
			assertEquals(Long.MAX_VALUE, publisher.retainedBytes());
			assertEquals(1, publisher.pending());
			inHand.release.countDown();
			assertTrue(publisher.awaitSettled(WAIT));
			assertEquals(0L, publisher.retainedBytes());
			assertEquals(List.of("in hand"), order);
		} finally {
			inHand.release.countDown();
			publisher.close();
		}
	}

	@Test
	void admissionCountsQueuedAndClaimedWritesAndKeepsRoomForSetAsideRetries() throws Exception {
		var clock = new AtomicLong();
		var publisher = publisher(new AtomicInteger(), clock);
		List<String> order = new CopyOnWriteArrayList<>();
		var retry = new Recorded("retry", order, false);
		var inHand = new Recorded("in hand", order, true);
		var overflow = new Recorded("overflow", order, false);
		try {
			retry.fails = true;
			assertTrue(publisher.submit(retry, 23L));
			assertTrue(publisher.awaitSettled(WAIT));
			assertEquals(1, publisher.setAside());
			assertEquals(23L, publisher.retainedBytes(), "a set-aside publication remains retained even when nothing is pending");

			assertTrue(publisher.submit(inHand, 41L));
			assertTrue(TestDeadlines.await(inHand.inside, 30, TimeUnit.SECONDS));
			for (int queued = 0; queued < StorePublisher.MAX_RETAINED - 2; queued++) {
				assertTrue(publisher.submit(new Recorded("queued " + queued, order, false), 7L));
			}
			assertEquals(StorePublisher.MAX_RETAINED - 1, publisher.pending());
			long full = 23L + 41L + 7L * (StorePublisher.MAX_RETAINED - 2);
			assertFalse(publisher.submit(overflow, 101L), "the set-aside entry still occupies a slot");
			assertEquals(full, publisher.retainedBytes());

			retry.fails = false;
			clock.addAndGet(StorePublisher.RETRY_DELAY_NANOS);
			assertTrue(publisher.retryDue(), "a retained retry can be requeued when the publisher is full");
			assertEquals(StorePublisher.MAX_RETAINED, publisher.pending());
			assertEquals(0, publisher.setAside());
			assertFalse(publisher.submit(overflow, 101L), "the claimed attempt still occupies a slot");
			assertEquals(full, publisher.retainedBytes(), "moving the retry to the queue keeps its original charge");

			inHand.release.countDown();
			assertTrue(publisher.awaitSettled(WAIT));
			assertEquals(0L, publisher.retainedBytes());
			assertEquals(StorePublisher.MAX_RETAINED, order.size());
			assertEquals("in hand", order.get(0));
			assertEquals("retry", order.get(order.size() - 1), "the retry follows entries already queued");
			assertEquals(0, overflow.writes.get());
			assertTrue(publisher.submit(overflow), "completion makes room for a new publication");
			assertTrue(publisher.awaitSettled(WAIT));
			assertEquals(new StorePublisher.Counts(StorePublisher.MAX_RETAINED + 1, 1, 0, 0), publisher.counts());
		} finally {
			inHand.release.countDown();
			publisher.close();
		}
	}

	@Test
	void aWriteThatFailsFailsNobodyAndIsTriedAgainOnlyAfterItsWaitThreeTimesInAll() throws Exception {
		var settled = new AtomicInteger();
		var clock = new AtomicLong();
		var publisher = publisher(settled, clock);
		var failing = new Recorded("failing", new CopyOnWriteArrayList<>(), false);
		failing.fails = true;
		try {
			assertTrue(publisher.submit(failing, 37L), "the caller is never told of a failure");
			assertTrue(publisher.awaitSettled(WAIT));
			assertEquals(1, failing.writes.get(), "a failed write is not tried again by itself");
			assertEquals(1, publisher.setAside());
			assertEquals(0, failing.overs.get(), "it is not given up after one try");
			assertEquals(1, settled.get(), "a failed write does not hold the owner's settled signal");
			assertFalse(publisher.retryDue(), "handed back before its wait was over");
			clock.addAndGet(StorePublisher.RETRY_DELAY_NANOS - 1);
			assertFalse(publisher.retryDue(), "handed back before its wait was over");
			clock.incrementAndGet();
			assertTrue(publisher.retryDue());
			assertTrue(publisher.awaitSettled(WAIT));
			assertEquals(2, failing.writes.get());
			assertEquals(1, publisher.setAside());
			assertEquals(37L, publisher.retainedBytes());
			assertFalse(publisher.retryDue(), "the wait begins again with each failed try");
			clock.addAndGet(StorePublisher.RETRY_DELAY_NANOS);
			assertTrue(publisher.retryDue());
			assertTrue(publisher.awaitSettled(WAIT));
			assertEquals(3, failing.writes.get());
			assertEquals(0, publisher.setAside(), "given up after its third try");
			assertEquals(0L, publisher.retainedBytes());
			assertEquals(1, failing.overs.get());
			assertTrue(failing.over.get() instanceof IOException, String.valueOf(failing.over.get()));
			assertEquals(List.of(NAME), failing.told, "the owner is told on the publisher's thread");
			clock.addAndGet(StorePublisher.RETRY_DELAY_NANOS);
			assertFalse(publisher.retryDue(), "nothing is left to try");
			assertFalse(publisher.retryLast());
			assertEquals(3, failing.writes.get());
			assertEquals(new StorePublisher.Counts(0, 3, 1, 0), publisher.counts());
		} finally {
			assertTrue(publisher.close());
		}
	}

	@Test
	void aRetryThatSucceedsIsWrittenAndARetryNotWorthTryingWritesNothing() throws Exception {
		var clock = new AtomicLong();
		var publisher = publisher(new AtomicInteger(), clock);
		List<String> order = new CopyOnWriteArrayList<>();
		var refused = new Recorded("refused", order, false);
		refused.fails = true;
		try {
			publisher.submit(refused, 43L);
			assertTrue(publisher.awaitSettled(WAIT));
			refused.worthTrying = false;
			clock.addAndGet(StorePublisher.RETRY_DELAY_NANOS);
			assertTrue(publisher.retryDue());
			assertTrue(publisher.awaitSettled(WAIT));
			assertEquals(1, refused.writes.get(), "a retry its owner judged hopeless was written all the same");
			assertEquals(new StorePublisher.Counts(0, 2, 0, 0), publisher.counts());
			assertEquals(1, publisher.setAside());
			assertEquals(43L, publisher.retainedBytes(), "a skipped retry keeps the payload for the next attempt");
			refused.worthTrying = true;
			refused.fails = false;
			clock.addAndGet(StorePublisher.RETRY_DELAY_NANOS);
			assertTrue(publisher.retryDue());
			assertTrue(publisher.awaitSettled(WAIT));
			assertEquals(List.of("refused"), order, "written on its third try");
			assertEquals(0, publisher.setAside());
			assertEquals(0L, publisher.retainedBytes());
			assertEquals(1, refused.overs.get());
			assertNull(refused.over.get());
			assertEquals(new StorePublisher.Counts(1, 2, 0, 0), publisher.counts());
		} finally {
			assertTrue(publisher.close());
		}
	}

	@Test
	void aLastTryThatFailsIsGivenUpWhateverTriesAreLeft() throws Exception {
		var publisher = publisher(new AtomicInteger(), new AtomicLong());
		var failing = new Recorded("failing", new CopyOnWriteArrayList<>(), false);
		failing.fails = true;
		try {
			publisher.submit(failing, 19L);
			assertTrue(publisher.awaitSettled(WAIT));
			assertEquals(1, publisher.setAside());
			assertTrue(publisher.retryLast(), "the last try does not wait for the retry delay");
			assertTrue(publisher.awaitSettled(WAIT));
			assertEquals(2, failing.writes.get());
			assertEquals(0, publisher.setAside(), "a failed last try is given up with a try left");
			assertEquals(0L, publisher.retainedBytes());
			assertEquals(1, failing.overs.get());
			assertTrue(failing.over.get() instanceof IOException);
			assertEquals(List.of(NAME), failing.told);
			assertFalse(publisher.retryLast());
			assertEquals(new StorePublisher.Counts(0, 2, 1, 0), publisher.counts());
		} finally {
			assertTrue(publisher.close());
		}
	}

	@Test
	void closeWritesWhatIsQueuedAndTheWriteInHand() throws Exception {
		var clock = new AtomicLong();
		var publisher = publisher(new AtomicInteger(), clock);
		List<String> order = new CopyOnWriteArrayList<>();
		var inHand = new Recorded("in hand", order, true);
		var queued = new Recorded("queued", order, false);
		publisher.submit(inHand);
		assertTrue(TestDeadlines.await(inHand.inside, 30, TimeUnit.SECONDS));
		publisher.submit(queued);
		var ended = new AtomicBoolean();
		Thread closer = new Thread(() -> ended.set(publisher.close()), "closer");
		closer.start();
		awaitCloserWaiting(closer);
		assertFalse(publisher.submit(new Recorded("late", order, false)), "a publication was taken after close began");
		inHand.release.countDown();
		TestDeadlines.join(closer, 30, TimeUnit.SECONDS);
		assertFalse(closer.isAlive());
		assertTrue(ended.get(), "the publisher's thread ended");
		assertEquals(List.of("in hand", "queued"), order, "close wrote what was queued");
		assertEquals(new StorePublisher.Counts(2, 0, 0, 0), publisher.counts());
	}

	@Test
	void closeDropsWhatItCannotBeginWithinItsBound() throws Exception {
		var publisher = publisher(new AtomicInteger(), new AtomicLong());
		List<String> order = new CopyOnWriteArrayList<>();
		var inHand = new Recorded("in hand", order, true);
		var late = new Recorded("late", order, false);
		var later = new Recorded("later", order, false);
		var ended = new AtomicBoolean(true);
		Thread closer = new Thread(() -> ended.set(publisher.close()), "closer");
		try {
			assertTrue(publisher.submit(inHand, 31L));
			assertTrue(TestDeadlines.await(inHand.inside, 30, TimeUnit.SECONDS));
			assertTrue(publisher.submit(late, 11L));
			assertTrue(publisher.submit(later, 17L));
			closer.start();
			closer.join(TimeUnit.SECONDS.toMillis(1));
			assertFalse(closer.isAlive(), () -> "the claimed write kept close waiting past its real-time bound; " + TestDeadlines.load());
			assertFalse(ended.get(), "the write is still blocked");
			assertEquals(1, publisher.pending(), "queued entries were released before the claimed write finished");
			assertEquals(31L, publisher.retainedBytes(), "the claimed write outlives close");
			assertEquals(new StorePublisher.Counts(0, 0, 0, 2), publisher.counts());
		} finally {
			inHand.release.countDown();
			TestDeadlines.join(closer, 30, TimeUnit.SECONDS);
			publisher.close();
		}
		assertTrue(publisher.awaitSettled(WAIT));
		assertEquals(0L, publisher.retainedBytes());
		assertEquals(List.of("in hand"), order, "the write in hand is finished, nothing after it");
		assertEquals(0, late.writes.get() + later.writes.get());
		assertEquals(0, late.overs.get() + later.overs.get(), "a dropped publication is not one that was written or given up");
		assertEquals(new StorePublisher.Counts(1, 0, 0, 2), publisher.counts());
	}

	@Test
	void discardDropsUnclaimedWorkAndClosePreservesTheCallersInterrupt() throws Exception {
		var publisher = publisher(new AtomicInteger(), new AtomicLong());
		List<String> order = new CopyOnWriteArrayList<>();
		var aside = new Recorded("aside", order, false);
		var inHand = new Recorded("in hand", order, true);
		var queued = new Recorded("queued", order, false);
		var ended = new AtomicBoolean(true);
		var interrupted = new AtomicBoolean();
		Thread closer = new Thread(() -> {
			Thread.currentThread().interrupt();
			ended.set(publisher.close());
			interrupted.set(Thread.currentThread().isInterrupted());
		}, "interrupted-closer");
		try {
			aside.fails = true;
			assertTrue(publisher.submit(aside, 13L));
			assertTrue(publisher.awaitSettled(WAIT));
			assertEquals(1, publisher.setAside());
			assertTrue(publisher.submit(inHand, 29L));
			assertTrue(TestDeadlines.await(inHand.inside, 30, TimeUnit.SECONDS));
			assertTrue(publisher.submit(queued, 5L));
			assertEquals(47L, publisher.retainedBytes());

			publisher.discardUnstarted();
			assertEquals(1, publisher.pending());
			assertEquals(0, publisher.setAside());
			assertFalse(publisher.retryLast());
			assertFalse(publisher.submit(new Recorded("after discard", order, false), 101L));
			assertEquals(29L, publisher.retainedBytes(), "only the claimed write survived discard");
			assertEquals(new StorePublisher.Counts(0, 1, 0, 2), publisher.counts());
			closer.start();
			closer.join(TimeUnit.SECONDS.toMillis(1));
			assertFalse(closer.isAlive(), () -> "discard and close share one short deadline; " + TestDeadlines.load());
			assertFalse(ended.get(), "close allowed the claimed write to remain in progress");
			assertTrue(interrupted.get(), "close restored the caller's interrupt status");
			assertEquals(0, inHand.overs.get(), "close did not interrupt the claimed write");
		} finally {
			inHand.release.countDown();
			TestDeadlines.join(closer, 30, TimeUnit.SECONDS);
			publisher.close();
		}
		assertTrue(publisher.awaitSettled(WAIT));
		assertEquals(0L, publisher.retainedBytes());
		assertEquals(List.of("in hand"), order);
		assertEquals(1, aside.writes.get());
		assertEquals(0, queued.writes.get());
		assertEquals(0, aside.overs.get() + queued.overs.get());
		assertEquals(new StorePublisher.Counts(1, 1, 0, 2), publisher.counts());
	}

	/** Waits for close to stop accepting work and begin waiting on the held publication. */
	private static void awaitCloserWaiting(Thread closer) throws InterruptedException {
		awaitState(() -> {
			var state = closer.getState();
			return state == Thread.State.TERMINATED || (state == Thread.State.WAITING || state == Thread.State.TIMED_WAITING)
				&& Arrays.stream(closer.getStackTrace()).anyMatch(frame -> frame.getClassName().endsWith("StorePublisher") && frame.getMethodName().equals("close"));
		}, "close did not reach the held publication");
	}

	/** Review 3, item 3 (P03): close gives what was set aside its last try before it ends; it is written, not dropped. */
	@Test
	void closeGivesWhatWasSetAsideItsLastTry() throws Exception {
		List<String> order = new CopyOnWriteArrayList<>();
		var publisher = new StorePublisher(NAME, () -> {}, () -> 0L);
		var a = new Recorded("a", order, false);
		a.fails = true;
		publisher.submit(a);
		assertTrue(publisher.awaitSettled(WAIT));
		assertEquals(1, publisher.setAside(), "the failed write waits for its next try");
		a.fails = false;
		assertTrue(publisher.close());
		assertEquals(2, a.writes.get(), "close gave the failed write no last try");
		assertEquals(List.of("a"), order);
		assertNull(a.over.get());
		assertEquals(new StorePublisher.Counts(1, 1, 0, 0), publisher.counts());
		assertEquals(0, publisher.pending());
	}

	/**
	 * Review 3, item 2: an Error thrown outside the write (here by the clock, read to set the failed write aside, as an
	 * OutOfMemoryError would be by the queue) costs the entry, not the count: it is given up, its owner is told, nothing stays
	 * pending, the owner's settled signal runs, and the thread writes what comes next.
	 */
	@Test
	void anErrorOutsideTheWriteGivesTheEntryUpAndLeavesNothingPending() throws Exception {
		List<String> order = new CopyOnWriteArrayList<>();
		var clockFails = new AtomicBoolean();
		var settled = new AtomicInteger();
		var publisher = new StorePublisher(NAME, settled::incrementAndGet, () -> {
			if (clockFails.get()) throw new OutOfMemoryError("test: no heap to set the entry aside");
			return 0L;
		});
		var a = new Recorded("a", order, false);
		a.fails = true;
		clockFails.set(true);
		publisher.submit(a, 53L);
		assertTrue(publisher.awaitSettled(WAIT), "the entry stayed pending");
		clockFails.set(false);
		assertEquals(0, publisher.pending());
		assertEquals(0L, publisher.retainedBytes());
		assertEquals(1, settled.get(), "the owner was not told that nothing is pending");
		assertTrue(a.over.get() instanceof OutOfMemoryError, "the owner was not told why its entry was given up: " + a.over.get());
		assertEquals(0, publisher.setAside());
		assertEquals(new StorePublisher.Counts(0, 1, 1, 0), publisher.counts());
		var b = new Recorded("b", order, false);
		publisher.submit(b);
		assertTrue(publisher.awaitSettled(WAIT));
		assertEquals(List.of("b"), order, "the thread did not go on writing");
		assertEquals(List.of(NAME), b.writers);
		assertTrue(publisher.close());
		assertEquals(0, publisher.pending());
	}
	@Test
	void closeHandsAnAsideEntryBackBeforeTheWorkerCanLeave() throws Exception {
		List<String> order = new CopyOnWriteArrayList<>();
		var publisher = publisher(new AtomicInteger(), new AtomicLong());
		var handingBack = new CountDownLatch(1);
		var mayHandBack = new CountDownLatch(1);
		field("aside").set(publisher, new ConcurrentLinkedQueue<>() {
			@Override
			public Object poll() {
				handingBack.countDown();
				awaitRelease(mayHandBack);
				return super.poll();
			}
		});
		var aside = new Recorded("aside", order, false);
		aside.fails = true;
		assertTrue(publisher.submit(aside));
		assertTrue(publisher.awaitSettled(WAIT));
		assertEquals(1, publisher.setAside());
		aside.fails = false;

		var inHand = new Recorded("in hand", order, true);
		assertTrue(publisher.submit(inHand));
		var worker = (Thread) field("thread").get(publisher);
		var ended = new AtomicBoolean();
		var closer = new Thread(() -> ended.set(publisher.close()), "closer");
		try {
			assertTrue(TestDeadlines.await(inHand.inside, 30, TimeUnit.SECONDS));
			closer.start();
			assertTrue(TestDeadlines.await(handingBack, 30, TimeUnit.SECONDS), "close did not take the entry set aside");
			// Let the queue go empty while close has yet to hand the last try back.
			inHand.release.countDown();
			awaitState(() -> !worker.isAlive() || LockSupport.getBlocker(worker) == publisher
				|| worker.getState() == Thread.State.BLOCKED, "the publisher did not reach the empty queue");
		} finally {
			inHand.release.countDown();
			mayHandBack.countDown();
			TestDeadlines.join(closer, 30, TimeUnit.SECONDS);
			publisher.close();
		}
		assertTrue(ended.get(), "close did not finish draining the publisher");
		assertEquals(2, aside.writes.get(), "the publisher left before close handed back the last try");
		assertEquals(List.of("in hand", "aside"), order);
		assertEquals(1, aside.overs.get());
		assertEquals(0, publisher.pending());
		assertEquals(0, publisher.setAside());
		assertEquals(new StorePublisher.Counts(2, 1, 0, 0), publisher.counts());
	}

	@Test
	void aSubmitRacingCloseIsRefusedOrSettled() throws Exception {
		var publisher = publisher(new AtomicInteger(), new AtomicLong());
		var atOffer = new CountDownLatch(1);
		var mayOffer = new CountDownLatch(1);
		field("queue").set(publisher, new ConcurrentLinkedQueue<>() {
			@Override
			public boolean offer(Object entry) {
				atOffer.countDown();
				awaitRelease(mayOffer);
				return super.offer(entry);
			}
		});
		var entry = new Recorded("racing", new CopyOnWriteArrayList<>(), false);
		var accepted = new AtomicReference<Boolean>();
		var ended = new AtomicBoolean();
		var submitter = new Thread(() -> accepted.set(publisher.submit(entry, 59L)), "submitter");
		var closer = new Thread(() -> ended.set(publisher.close()), "closer");
		try {
			submitter.start();
			assertTrue(TestDeadlines.await(atOffer, 30, TimeUnit.SECONDS), "submit did not reach its queue handoff");
			closer.start();
			awaitState(() -> !closer.isAlive() || closer.getState() == Thread.State.BLOCKED,
				"close neither finished nor waited for the handoff");
		} finally {
			mayOffer.countDown();
			TestDeadlines.join(submitter, 30, TimeUnit.SECONDS);
			TestDeadlines.join(closer, 30, TimeUnit.SECONDS);
		}
		assertFalse(submitter.isAlive());
		assertTrue(ended.get(), "close did not finish");
		assertNotNull(accepted.get(), "submit did not return");
		assertEquals(0, publisher.pending(), "submit left an entry pending after close returned");
		assertEquals(0L, publisher.retainedBytes(), "the racing handoff was settled exactly once");
		var counts = publisher.counts();
		assertEquals(accepted.get() ? 1 : 0, counts.written() + counts.dropped(), "an accepted entry was not settled exactly once");
		assertFalse(publisher.submit(new Recorded("after close", new CopyOnWriteArrayList<>(), false)));
		assertEquals(0, publisher.pending(), "a refused submit retained an entry");
	}

	private static Field field(String name) throws ReflectiveOperationException {
		Field field = StorePublisher.class.getDeclaredField(name);
		field.setAccessible(true);
		return field;
	}

	private static void awaitRelease(CountDownLatch release) {
		try {
			assertTrue(TestDeadlines.await(release, 30, TimeUnit.SECONDS), "test did not release the handoff");
		} catch (InterruptedException interrupted) {
			Thread.currentThread().interrupt();
			throw new AssertionError(interrupted);
		}
	}

	private static void awaitState(BooleanSupplier ready, String message) throws InterruptedException {
		TestDeadlines.await(ready, 30, TimeUnit.SECONDS, message);
	}
}
