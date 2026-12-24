package raccoonman.reterraforged.server.hydrology;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.io.IOException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.LockSupport;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;

import raccoonman.reterraforged.test.TestDeadlines;
import raccoonman.reterraforged.server.hydrology.ArrivalReadiness.Snapshot;
import raccoonman.reterraforged.server.hydrology.ArrivalReadiness.State;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay.ReadLease;

@ExtendWith(TestDeadlines.class)
@Timeout(value = TestDeadlines.WATCHDOG_MULTIPLIER * 20, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class ArrivalReadinessTest {
	private static final long TTL = TimeUnit.MINUTES.toNanos(1);
	private static final Target TARGET = new Target("overworld", 42, -96, 1);
	private static final Target REPLACEMENT = new Target("overworld", 42, -96, 2);

	@Test
	void aConnectedActorCanWaitLongerThanAContinentSolveWithoutBlockingTheTick() throws Exception {
		AtomicLong clock = new AtomicLong();
		HeldPreparation preparation = new HeldPreparation();
		try (var readiness = new ArrivalReadiness<Integer, Target>(clock::get)) {
			try {
				assertTrue(readiness.admit(1, TARGET, 0, preparation::prepare));
				await(preparation.entered);
				for (int minute = 1; minute <= 25; minute++) {
					clock.set(TimeUnit.MINUTES.toNanos(minute));
					readiness.tick();
					assertEquals(new Snapshot<>(TARGET, State.WARMING), readiness.snapshot(1),
						"live cold travel survives the old fifteen-minute deadline");
					assertFalse(readiness.tryTransfer(1, TARGET, () -> fail("The server tick cannot move before readiness")));
				}
				preparation.finish.countDown();
				awaitState(readiness, 1, TARGET, State.READY);
				assertTrue(readiness.tryTransfer(1, TARGET, () -> assertEquals(0, preparation.lease.closes.get())));
				assertEquals(1, preparation.lease.closes.get());
			} finally {
				preparation.finish.countDown();
			}
		}
	}

	@Test
	void disconnectRevokesAnUnlimitedArrivalEvenIfItsLeaseFinishesLate() throws Exception {
		HeldPreparation preparation = new HeldPreparation();
		try (var readiness = new ArrivalReadiness<Integer, Target>()) {
			try {
				assertTrue(readiness.admit(1, TARGET, 0, preparation::prepare));
				await(preparation.entered);
				assertTrue(readiness.cancel(1));
				await(preparation.interrupted);
				preparation.finish.countDown();
				await(preparation.lease.closed);
				assertEquals(new Snapshot<>(TARGET, State.CANCELLED), readiness.snapshot(1));
				assertFalse(readiness.tryTransfer(1, TARGET, () -> fail("No transfer after the player disconnects")));
			} finally {
				preparation.finish.countDown();
			}
		}
	}

	@Test
	void readyLeaseIsRequiredAndConsumedOnce() throws Exception {
		HeldPreparation prep = new HeldPreparation();
		try (var readiness = new ArrivalReadiness<Integer, Target>()) {
			try {
				assertTrue(readiness.admit(1, TARGET, TTL, prep::prepare));
				await(prep.entered);
				assertEquals(new Snapshot<>(TARGET, State.WARMING), readiness.snapshot(1));
				assertFalse(readiness.tryTransfer(1, TARGET, () -> fail("A warming request cannot transfer")));
				prep.finish.countDown();
				awaitState(readiness, 1, TARGET, State.READY);

				Thread tickThread = Thread.currentThread();
				assertTrue(readiness.tryTransfer(1, TARGET, () -> {
					assertSame(tickThread, Thread.currentThread());
					assertEquals(0, prep.lease.closes.get(), "The transfer still owns the lease");
					assertFalse(readiness.tryTransfer(1, TARGET, () -> fail("A claimed lease cannot be used again")));
				}));
				assertEquals(1, prep.lease.closes.get());
				assertNull(readiness.snapshot(1));
			} finally {
				prep.finish.countDown();
			}
		}
	}

	@Test
	void twoCoordinatorsAndThirtyTwoActorRequestsAreBounded() throws Exception {
		HeldPreparation first = new HeldPreparation();
		HeldPreparation second = new HeldPreparation();
		try (var readiness = new ArrivalReadiness<Integer, Target>()) {
			try {
				assertTrue(readiness.admit(0, TARGET, TTL, first::prepare));
				assertTrue(readiness.admit(1, TARGET, TTL, second::prepare));
				await(first.entered);
				await(second.entered);
				AtomicInteger queuedPreparations = new AtomicInteger();
				for (int actor = 2; actor < 32; actor++) {
					assertTrue(readiness.admit(actor, TARGET, TTL, () -> {
						queuedPreparations.incrementAndGet();
						return ReadLease.NONE;
					}));
					assertEquals(new Snapshot<>(TARGET, State.QUEUED), readiness.snapshot(actor));
				}
				assertFalse(readiness.admit(32, TARGET, TTL, () -> ReadLease.NONE));
				assertTrue(readiness.admit(2, new Target("overworld", 42, -96, 1), TTL, () -> fail("An equal key must coalesce")));
				assertEquals(0, queuedPreparations.get());
				assertTrue(readiness.cancel(31));
				assertTrue(readiness.admit(32, TARGET, TTL, () -> ReadLease.NONE));
				assertEquals(new Snapshot<>(TARGET, State.CANCELLED), readiness.snapshot(31));
				first.finish.countDown();
				awaitState(readiness, 2, TARGET, State.READY);
				assertTrue(queuedPreparations.get() > 0);
			} finally {
				first.finish.countDown();
				second.finish.countDown();
			}
		}
	}

	@Test
	void wrongKeyCannotTransferAndCallbackFailureStillConsumes() {
		FakeLease lease = new FakeLease();
		try (var readiness = new ArrivalReadiness<Integer, Target>()) {
			assertTrue(readiness.admit(1, TARGET, TTL, () -> lease));
			awaitState(readiness, 1, TARGET, State.READY);
			assertFalse(readiness.tryTransfer(1, REPLACEMENT, () -> fail("A stale generation must not transfer")));
			assertEquals(new Snapshot<>(TARGET, State.READY), readiness.snapshot(1));
			assertEquals(0, lease.closes.get());
			IllegalStateException failure = new IllegalStateException("transfer failed");
			assertSame(failure, assertThrows(IllegalStateException.class,
				() -> readiness.tryTransfer(1, TARGET, () -> { throw failure; })));
			assertEquals(1, lease.closes.get());
			assertFalse(readiness.tryTransfer(1, TARGET, () -> fail("A failed transfer still consumes its lease")));
		}
	}

	@Test
	void replacementDiscardsLateLeaseWithoutChangingTheNewSnapshot() throws Exception {
		HeldPreparation previous = new HeldPreparation();
		FakeLease replacement = new FakeLease();
		try (var readiness = new ArrivalReadiness<Integer, Target>()) {
			try {
				assertTrue(readiness.admit(1, TARGET, TTL, previous::prepare));
				await(previous.entered);
				assertTrue(readiness.admit(1, REPLACEMENT, TTL, () -> replacement));
				await(previous.interrupted);
				awaitState(readiness, 1, REPLACEMENT, State.READY);
				previous.finish.countDown();
				await(previous.lease.closed);
				assertEquals(1, previous.lease.closes.get());
				assertEquals(0, replacement.closes.get());
				assertEquals(new Snapshot<>(REPLACEMENT, State.READY), readiness.snapshot(1));
				assertTrue(readiness.cancel(1));
				assertEquals(1, replacement.closes.get());
			} finally {
				previous.finish.countDown();
			}
		}
	}

	@Test
	void cancellationAndCloseReleaseAlreadyReadyAndLateLeases() throws Exception {
		HeldPreparation cancelled = new HeldPreparation();
		HeldPreparation closed = new HeldPreparation();
		FakeLease ready = new FakeLease();
		try (var readiness = new ArrivalReadiness<Integer, Target>()) {
			try {
				assertTrue(readiness.admit(1, TARGET, TTL, () -> ready));
				awaitState(readiness, 1, TARGET, State.READY);
				assertTrue(readiness.admit(2, TARGET, TTL, cancelled::prepare));
				assertTrue(readiness.admit(3, TARGET, TTL, closed::prepare));
				await(cancelled.entered);
				await(closed.entered);
				assertTrue(readiness.cancel(2));
				readiness.close();
				assertFalse(readiness.admit(4, TARGET, TTL, () -> fail("A closed service must reject new work")));
				assertEquals(1, ready.closes.get());
				for (int actor = 1; actor <= 3; actor++) {
					assertEquals(new Snapshot<>(TARGET, State.CANCELLED), readiness.snapshot(actor));
					assertFalse(readiness.tryTransfer(actor, TARGET, () -> fail("A cancelled arrival cannot transfer")));
				}
				await(cancelled.interrupted);
				await(closed.interrupted);
				cancelled.finish.countDown();
				closed.finish.countDown();
				await(cancelled.lease.closed);
				await(closed.lease.closed);
				assertEquals(1, cancelled.lease.closes.get());
				assertEquals(1, closed.lease.closes.get());
			} finally {
				cancelled.finish.countDown();
				closed.finish.countDown();
			}
		}
	}

	@Test
	void expiryReleasesWithoutTransferAndRejectsAnExpiredCompletion() throws Exception {
		AtomicLong clock = new AtomicLong(50);
		FakeLease ready = new FakeLease();
		HeldPreparation late = new HeldPreparation();
		try (var readiness = new ArrivalReadiness<Integer, Target>(clock::get)) {
			try {
				assertTrue(readiness.admit(1, TARGET, 10, () -> ready));
				awaitState(readiness, 1, TARGET, State.READY);
				assertTrue(readiness.admit(1, TARGET, TTL, () -> fail("Coalescing must preserve the original lifetime")));
				clock.set(60);
				readiness.tick();
				assertEquals(1, ready.closes.get());
				assertEquals(new Snapshot<>(TARGET, State.CANCELLED), readiness.snapshot(1));

				assertTrue(readiness.admit(2, TARGET, 10, late::prepare));
				await(late.entered);
				clock.set(70);
				late.finish.countDown();
				await(late.lease.closed);
				assertEquals(new Snapshot<>(TARGET, State.CANCELLED), readiness.snapshot(2));
			} finally {
				late.finish.countDown();
			}
		}
	}

	@Test
	void missingOrFailedPreparationIsRetryableWithoutATransfer() {
		try (var readiness = new ArrivalReadiness<Integer, Target>()) {
			assertTrue(readiness.admit(1, TARGET, TTL, () -> null));
			awaitState(readiness, 1, TARGET, State.FAILED);
			assertFalse(readiness.tryTransfer(1, TARGET, () -> fail("A preparation without a lease cannot transfer")));
			assertTrue(readiness.admit(1, TARGET, TTL, () -> { throw new IOException("unavailable"); }));
			awaitState(readiness, 1, TARGET, State.FAILED);
			assertTrue(readiness.admit(1, TARGET, TTL, () -> ReadLease.NONE));
			awaitState(readiness, 1, TARGET, State.READY);
		}
	}

	private static void await(CountDownLatch latch) throws InterruptedException {
		assertTrue(TestDeadlines.await(latch, 5, TimeUnit.SECONDS), "The preparation or lease did not reach its expected checkpoint");
	}

	private static void awaitState(ArrivalReadiness<Integer, Target> readiness, int actor, Target target, State state) {
		Snapshot<Target> expected = new Snapshot<>(target, state);
		long deadline = System.nanoTime() + TestDeadlines.nanos(5, TimeUnit.SECONDS);
		while (System.nanoTime() - deadline < 0) {
			if (expected.equals(readiness.snapshot(actor))) {
				return;
			}
			LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(1));
		}
		assertEquals(expected, readiness.snapshot(actor));
	}

	private record Target(String dimension, int x, int z, int generation) {
	}

	private static final class FakeLease implements ReadLease {
		final AtomicInteger closes = new AtomicInteger();
		final CountDownLatch closed = new CountDownLatch(1);

		@Override
		public void close() {
			this.closes.incrementAndGet();
			this.closed.countDown();
		}
	}

	private static final class HeldPreparation {
		final FakeLease lease = new FakeLease();
		final CountDownLatch entered = new CountDownLatch(1);
		final CountDownLatch interrupted = new CountDownLatch(1);
		final CountDownLatch finish = new CountDownLatch(1);

		ReadLease prepare() {
			this.entered.countDown();
			for (;;) {
				try {
					this.finish.await();
					return this.lease;
				} catch (InterruptedException expected) {
					this.interrupted.countDown();
				}
			}
		}
	}
}
