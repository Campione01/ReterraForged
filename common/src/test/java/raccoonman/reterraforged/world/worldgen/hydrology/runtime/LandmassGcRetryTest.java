package raccoonman.reterraforged.world.worldgen.hydrology.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;

import raccoonman.reterraforged.test.TestDeadlines;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.K9HeapAdmissionFixture;

/** Scheduler integration with typed production preflight refusals and synthetic completion notifications, not JMX. */
@Timeout(value = 45 * TestDeadlines.WATCHDOG_MULTIPLIER, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
@ExtendWith(TestDeadlines.class)
class LandmassGcRetryTest {
    private static final long GC_WAIT_MILLIS = 20_000L;
    private static final String YOUNG = "test-young", OLD = "test-old";
    private LandmassScheduler scheduler;

    @AfterEach
    void close() {
        if (scheduler != null) {
            scheduler.close();
            assertTrue(scheduler.awaitQuiet(10_000L * TestDeadlines.WATCHDOG_MULTIPLIER), "a test body remained active after close");
        }
    }

    /** Review A's livelock probe: a legacy BLOCKING refusal parked for a GC beside a resumable ARRIVAL body. */
    @Test
    void aParkedRefusalNeitherPreemptsNorStallsAResumableArrival() throws Exception {
        FakeGc gc = new FakeGc();
        create(gc, 3_000L);
        Failure arrivalFailure = new Failure(), blockingFailure = new Failure();
        CountDownLatch entered = new CountDownLatch(1);
        AtomicInteger suspends = new AtomicInteger(), checkpoints = new AtomicInteger();
        java.util.concurrent.atomic.AtomicBoolean finish = new java.util.concurrent.atomic.AtomicBoolean();
        LandmassScheduler.Job arrival = scheduler.submitResumable(LandmassPriority.ARRIVAL, run -> {
            entered.countDown();
            while (!finish.get()) {
                if (run.checkpoint(false) == 0) {
                    suspends.incrementAndGet();
                    run.checkpoint(true);
                }
                checkpoints.incrementAndGet();
                Thread.sleep(1L);
            }
        }, arrivalFailure::accept);
        await(entered, "the arrival body runs");
        long submitted = System.nanoTime();
        LandmassScheduler.Job blocking = scheduler.submit(LandmassPriority.BLOCKING, run -> {
            throw K9HeapAdmissionFixture.refusal();
        }, blockingFailure::accept);
        awaitState(blocking, LandmassScheduler.State.WAITING_FOR_GC);
        await(() -> arrival.state() == LandmassScheduler.State.RUNNING, "the arrival body resumes while the refusal waits");
        int beforeParkedDispatches = suspends.get();
        assertEquals(1, beforeParkedDispatches, "only the running BLOCKING attempt pre-empted the arrival body");
        // Every dispatch while the refusal is parked must leave the arrival body alone, and the lock must stay available.
        for (int i = 0; i < 5; i++) {
            var answer = java.util.concurrent.CompletableFuture.supplyAsync(() -> {
                scheduler.idle(true);
                scheduler.idle(false);
                return scheduler.queued();
            });
            assertEquals(1, TestDeadlines.get(answer, 5L, TimeUnit.SECONDS), "the parked refusal is counted and the lock answers");
            int afterDispatch = checkpoints.get();
            await(() -> checkpoints.get() > afterDispatch || suspends.get() > beforeParkedDispatches,
                "the arrival observes the worker allowance after dispatch");
        }
        assertEquals(beforeParkedDispatches, suspends.get(), "a parked refusal never pre-empts");
        assertSame(LandmassScheduler.State.RUNNING, arrival.state());
        blockingFailure.await();
        assertTrue(System.nanoTime() - submitted >= TimeUnit.MILLISECONDS.toNanos(2_900L), "delivered at the GC deadline");
        assertTrue(memoryRefusal(blockingFailure.first.get()));
        assertEquals(1, blocking.runs());
        finish.set(true);
        awaitState(arrival, LandmassScheduler.State.DONE);
        assertEquals(0, arrivalFailure.count.get());
    }

    @Test
    void aResumableJobRefusedForMemoryIsNeverEnteredAgain() throws Exception {
        FakeGc gc = new FakeGc();
        create(gc, GC_WAIT_MILLIS);
        Failure failure = new Failure();
        AtomicInteger entries = new AtomicInteger();
        LandmassScheduler.Job job = scheduler.submitResumable(LandmassPriority.BLOCKING, run -> {
            entries.incrementAndGet();
            K9HeapAdmissionFixture.check(K9HeapAdmissionFixture.requiredBytes() - 1);
        }, failure::accept);
        failure.await();
        awaitState(job, LandmassScheduler.State.DONE);
        assertTrue(memoryRefusal(failure.first.get()), "the original memory refusal is delivered: " + failure.first.get());
        assertEquals(0, gc.registrations.get(), "a resumable refusal never waits for a collection");
        gc.completed(YOUNG, 1001L);
        LandmassScheduler.Job later = scheduler.submit(LandmassPriority.PREGENERATION, run -> {}, ignored -> {});
        awaitState(later, LandmassScheduler.State.DONE);
        assertEquals(1, entries.get());
        assertEquals(1, job.runs());
        assertEquals(1, failure.count.get());
        assertEquals(0, scheduler.queued());
    }

    private static boolean memoryRefusal(Throwable failure) {
        var refusal = raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationRefusedException.find(failure);
        return refusal != null && refusal.kind() == raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationRefusedException.Kind.NOT_ENOUGH_MEMORY;
    }

    @Test
    void nextCompletionRetriesTheRealPreflightWithFreshAvailabilityAndReleasesTheSlot() throws Exception {
        FakeGc gc = new FakeGc();
        create(gc, GC_WAIT_MILLIS);
        Failure failure = new Failure();
        AtomicInteger attempts = new AtomicInteger();
        AtomicLong available = new AtomicLong(K9HeapAdmissionFixture.requiredBytes() - 1);
        CountDownLatch retryEntered = new CountDownLatch(1);
        CountDownLatch finishRetry = new CountDownLatch(1);
        LandmassScheduler.Job job = scheduler.submit(LandmassPriority.BLOCKING, run -> {
            int attempt = attempts.incrementAndGet();
            assertEquals(attempt == 1 ? 0 : 1, gc.registrations.get(), "the GC listener is attached by the first refusal, not before");
            K9HeapAdmissionFixture.check(available.get());
            retryEntered.countDown();
            awaitGate(run, finishRetry);
        }, failure::accept);
        awaitState(job, LandmassScheduler.State.WAITING_FOR_GC);
        assertEquals(1, attempts.get());
        assertEquals(0, failure.count.get());
        assertEquals(0, scheduler.running(), "parking must release the only computation slot");
        assertEquals(1, scheduler.queued(), "parked work remains visible without occupying a running slot");

        LandmassScheduler.Job other = scheduler.submit(LandmassPriority.PREGENERATION, run -> {}, failure::accept);
        assertSame(LandmassScheduler.State.QUEUED, other.state(), "background work must not take the slot a parked blocking job freed");
        assertEquals(0, other.runs());
        assertEquals(0, scheduler.running());
        assertEquals(1, attempts.get());

        available.set(K9HeapAdmissionFixture.requiredBytes());
        gc.completed(YOUNG, 1001L);
        await(retryEntered, "retry passed a fresh exact-boundary preflight");
        assertSame(LandmassScheduler.State.QUEUED, other.state(), "the retry runs before the held background work");
        gc.completed(YOUNG, 1001L);
        gc.completed(YOUNG, 1002L);
        gc.completed(YOUNG, 1000L);
        finishRetry.countDown();
        awaitState(job, LandmassScheduler.State.DONE);
        awaitState(other, LandmassScheduler.State.DONE);
        assertEquals(1, other.runs());
        gc.completed(YOUNG, 1003L);
        assertEquals(2, attempts.get());
        assertEquals(2, job.runs());
        assertEquals(0, failure.count.get());
        assertEquals(1, gc.registrations.get());
        await(() -> gc.detachments.get() == 1, "the listener detached once nothing waits");
    }

    @Test
    void backgroundWorkQueuedBehindAParkedBlockingRefusalStartsOnlyAfterTheRetryIsAdmitted() throws Exception {
        FakeGc gc = new FakeGc();
        create(gc, GC_WAIT_MILLIS);
        Failure failure = new Failure();
        List<String> order = new CopyOnWriteArrayList<>();
        long required = K9HeapAdmissionFixture.requiredBytes();
        AtomicLong available = new AtomicLong(required - 1);
        LandmassScheduler.Job blocking = scheduler.submit(LandmassPriority.BLOCKING, run -> {
            try {
                K9HeapAdmissionFixture.check(available.get());
            } catch (IOException refused) {
                order.add("B refused");
                throw refused;
            }
            order.add("B admitted");
        }, failure::accept);
        awaitState(blocking, LandmassScheduler.State.WAITING_FOR_GC);
        // Started first, the background job would allocate what the collection frees and the retry would be refused for good.
        LandmassScheduler.Job background = scheduler.submit(LandmassPriority.FAR_VIEW, run -> {
            order.add("C started");
            available.addAndGet(-required / 2);
        }, failure::accept);
        assertSame(LandmassScheduler.State.QUEUED, background.state());
        assertEquals(0, background.runs());

        available.set(required);
        gc.completed(YOUNG, 1001L);
        awaitState(blocking, LandmassScheduler.State.DONE);
        awaitState(background, LandmassScheduler.State.DONE);
        assertEquals(List.of("B refused", "B admitted", "C started"), order);
        assertEquals(2, blocking.runs());
        assertEquals(1, background.runs());
        assertEquals(0, failure.count.get());
    }

    @Test
    void aParkedWaitingRefusalStopsRunningBackgroundWorkAndKeepsItQueued() throws Exception {
        FakeGc gc = new FakeGc();
        scheduler = new LandmassScheduler("test-landmass-gc", 2, 12, 4, 8, gc::watch, GC_WAIT_MILLIS);
        Failure failure = new Failure();
        AtomicReference<LandmassScheduler.Job> arrival = new AtomicReference<>();
        AtomicInteger arrivalRunsAtRestart = new AtomicInteger(-1);
        CountDownLatch backgroundEntered = new CountDownLatch(1), never = new CountDownLatch(1);
        LandmassScheduler.Job background = scheduler.submit(LandmassPriority.START_AHEAD, run -> {
            if (backgroundEntered.getCount() > 0) {
                backgroundEntered.countDown();
                awaitGate(run, never);
            }
            arrivalRunsAtRestart.set(arrival.get().runs());
        }, failure::accept);
        await(backgroundEntered, "the background job runs in one of the two slots");
        AtomicInteger attempts = new AtomicInteger();
        arrival.set(scheduler.submit(LandmassPriority.ARRIVAL, run -> {
            if (attempts.incrementAndGet() == 1) throw K9HeapAdmissionFixture.refusal();
        }, failure::accept));
        awaitState(arrival.get(), LandmassScheduler.State.WAITING_FOR_GC);
        awaitState(background, LandmassScheduler.State.QUEUED);
        assertEquals(1, background.runs(), "the parked arrival stops the running background job, which is not restarted");
        assertEquals(0, scheduler.running());

        gc.completed(YOUNG, 1001L);
        awaitState(arrival.get(), LandmassScheduler.State.DONE);
        awaitState(background, LandmassScheduler.State.DONE);
        assertEquals(2, attempts.get());
        assertEquals(2, background.runs());
        assertEquals(2, arrivalRunsAtRestart.get(), "the background job restarts only after the retry was dispatched");
        assertEquals(0, failure.count.get());
    }

    @Test
    void theGcListenerIsAttachedOnlyWhileARefusalWaits() throws Exception {
        FakeGc gc = new FakeGc();
        create(gc, 1_500L);
        Failure failure = new Failure();
        LandmassScheduler.Job plain = scheduler.submit(LandmassPriority.BLOCKING, run -> {}, failure::accept);
        awaitState(plain, LandmassScheduler.State.DONE);
        assertEquals(0, gc.registrations.get(), "no JVM-wide listener before a memory refusal");

        AtomicInteger attempts = new AtomicInteger();
        LandmassScheduler.Job woken = scheduler.submit(LandmassPriority.BLOCKING, run -> {
            if (attempts.incrementAndGet() == 1) throw K9HeapAdmissionFixture.refusal();
        }, failure::accept);
        awaitState(woken, LandmassScheduler.State.WAITING_FOR_GC);
        assertEquals(1, gc.registrations.get());
        assertTrue(gc.attached());
        gc.completed(YOUNG, 1001L);
        awaitState(woken, LandmassScheduler.State.DONE);
        assertEquals(2, attempts.get());
        await(() -> gc.detachments.get() == 1, "the listener detached once the woken retry no longer waits");
        assertFalse(gc.attached());

        IOException refusal = K9HeapAdmissionFixture.refusal();
        LandmassScheduler.Job expired = scheduler.submit(LandmassPriority.BLOCKING, run -> {
            throw refusal;
        }, failure::accept);
        awaitState(expired, LandmassScheduler.State.WAITING_FOR_GC);
        assertEquals(2, gc.registrations.get());
        assertTrue(gc.attached());
        failure.await();
        assertSame(refusal, failure.first.get());
        assertEquals(1, failure.count.get());
        assertEquals(2, gc.detachments.get(), "the listener detached when the deadline ended the wait");
        assertFalse(gc.attached());
    }

    @Test
    void olderEqualAndUntrackedCollectorIdsCannotRetryTheRefusal() throws Exception {
        FakeGc gc = new FakeGc(Map.of(YOUNG, 42L, OLD, 7L));
        create(gc, 1000L);
        IOException refusal = K9HeapAdmissionFixture.refusal();
        Failure failure = new Failure();
        AtomicInteger attempts = new AtomicInteger();
        LandmassScheduler.Job job = scheduler.submit(LandmassPriority.BLOCKING, run -> {
            attempts.incrementAndGet();
            throw refusal;
        }, failure::accept);
        awaitState(job, LandmassScheduler.State.WAITING_FOR_GC);
        gc.completed(YOUNG, 8L);
        gc.completed(YOUNG, 42L);
        gc.completed(OLD, 7L);
        gc.completed(OLD, 6L);
        gc.completed("untracked", 99_999L);
        failure.await();
        assertSame(refusal, failure.first.get());
        assertEquals(1, failure.count.get());
        assertEquals(1, attempts.get(), "only a newer ID from the same captured collector can qualify");
        assertSame(LandmassScheduler.State.DONE, job.state());
        gc.completed(OLD, 8L);
        assertEquals(1, attempts.get(), "a notification after expiry must not revive the job");
    }

    @Test
    void theSameIdFromDifferentCollectorsCanWakeDifferentRefusals() throws Exception {
        FakeGc gc = new FakeGc(Map.of(YOUNG, 0L, OLD, 0L));
        create(gc, GC_WAIT_MILLIS);
        Failure failure = new Failure();
        for (String collector : new String[] {YOUNG, OLD}) {
            AtomicInteger attempts = new AtomicInteger();
            LandmassScheduler.Job job = scheduler.submit(LandmassPriority.BLOCKING, run -> {
                if (attempts.incrementAndGet() == 1) throw K9HeapAdmissionFixture.refusal();
            }, failure::accept);
            awaitState(job, LandmassScheduler.State.WAITING_FOR_GC);
            gc.completed(collector, 1L);
            awaitState(job, LandmassScheduler.State.DONE);
            assertEquals(2, attempts.get(), "ID 1 must be compared against this collector's captured ID, including zero");
            assertEquals(2, job.runs());
        }
        assertEquals(0, failure.count.get());
        assertEquals(2, gc.registrations.get(), "each refusal attaches the listener the previous wake detached");
        await(() -> gc.detachments.get() == 2, "both listeners detached");
    }

    @Test
    void aCollectionObservedBeforeTheRefusalDoesNotSatisfyItsWait() throws Exception {
        FakeGc gc = new FakeGc();
        create(gc, GC_WAIT_MILLIS);
        IOException refusal = K9HeapAdmissionFixture.refusal();
        Failure failure = new Failure();
        AtomicInteger attempts = new AtomicInteger();
        LandmassScheduler.Job job = scheduler.submit(LandmassPriority.START_AHEAD, run -> {
            if (attempts.incrementAndGet() == 1) {
                gc.completed(YOUNG, 1100L);
                throw refusal;
            }
        }, failure::accept);
        awaitState(job, LandmassScheduler.State.WAITING_FOR_GC);
        assertEquals(1, attempts.get());
        gc.completed(YOUNG, 1101L);
        awaitState(job, LandmassScheduler.State.DONE);
        assertEquals(2, attempts.get());
        assertEquals(0, failure.count.get());
    }

    @Test
    void aCompletionBetweenRefusalSnapshotAndParkingIsNotLost() throws Exception {
        FakeGc gc = new FakeGc();
        create(gc, GC_WAIT_MILLIS);
        AtomicInteger snapshots = new AtomicInteger();
        AtomicReference<Map<String, Long>> captured = new AtomicReference<>();
        gc.snapshotHook = snapshot -> {
            if (snapshots.incrementAndGet() == 1) {
                captured.set(snapshot);
                gc.completed(YOUNG, 1001L);
            }
        };
        Failure failure = new Failure();
        AtomicInteger attempts = new AtomicInteger();
        IOException refusal = K9HeapAdmissionFixture.refusal();
        LandmassScheduler.Job job = scheduler.submit(LandmassPriority.BLOCKING, run -> {
            if (attempts.incrementAndGet() == 1) throw refusal;
        }, failure::accept);
        awaitState(job, LandmassScheduler.State.DONE);
        assertEquals(Map.of(YOUNG, 1000L, OLD, 7L), captured.get(), "the refusal snapshot must remain frozen");
        assertEquals(1, snapshots.get());
        assertEquals(2, attempts.get());
        assertEquals(0, failure.count.get());
    }

    @Test
    void aWrappedTypedCauseRetriesButLookalikeMessagesAndOtherFailuresDoNot() throws Exception {
        FakeGc gc = new FakeGc();
        create(gc, GC_WAIT_MILLIS);
        Failure wrappedFailure = new Failure();
        AtomicInteger wrappedAttempts = new AtomicInteger();
        IOException wrapped = new IOException("Fluvial lattice wrapper", K9HeapAdmissionFixture.refusal());
        LandmassScheduler.Job retry = scheduler.submit(LandmassPriority.BLOCKING, run -> {
            if (wrappedAttempts.incrementAndGet() == 1) throw wrapped;
        }, wrappedFailure::accept);
        awaitState(retry, LandmassScheduler.State.WAITING_FOR_GC);
        gc.completed(YOUNG, 1001L);
        awaitState(retry, LandmassScheduler.State.DONE);
        assertEquals(2, wrappedAttempts.get());
        assertEquals(0, wrappedFailure.count.get());

        Throwable[] ordinary = {
            new IOException("NOT_ENOUGH_MEMORY: Not enough heap for DETAILED (needs 6404 MiB)"),
            new IllegalStateException("Fluvial lattice: Not enough heap"),
            new CancellationException("not requested by this scheduler"),
            new OutOfMemoryError("synthetic error, not a typed preflight refusal")
        };
        for (Throwable thrown : ordinary) {
            Failure failure = new Failure();
            AtomicInteger attempts = new AtomicInteger();
            LandmassScheduler.Job job = scheduler.submit(LandmassPriority.START_AHEAD, run -> {
                attempts.incrementAndGet();
                if (thrown instanceof Error error) throw error;
                throw (Exception) thrown;
            }, failure::accept);
            failure.await();
            assertSame(thrown, failure.first.get());
            assertSame(LandmassScheduler.State.DONE, job.state());
            gc.next(YOUNG);
            assertEquals(1, attempts.get());
            assertEquals(1, failure.count.get());
        }
    }

    @Test
    void suppressedCleanupFailuresOnWrapperOrRefusalAreNotRetried() throws Exception {
        FakeGc gc = new FakeGc();
        create(gc, GC_WAIT_MILLIS);
        IOException direct = K9HeapAdmissionFixture.refusal();
        direct.addSuppressed(new IOException("cleanup failed"));
        IOException wrapper = new IOException("wrapper", K9HeapAdmissionFixture.refusal());
        wrapper.addSuppressed(new IOException("wrapper cleanup failed"));
        IOException cause = K9HeapAdmissionFixture.refusal();
        cause.addSuppressed(new IOException("refusal cleanup failed"));
        IOException nested = new IOException("wrapper", cause);
        for (IOException thrown : new IOException[] {direct, wrapper, nested}) {
            Failure failure = new Failure();
            AtomicInteger attempts = new AtomicInteger();
            LandmassScheduler.Job job = scheduler.submit(LandmassPriority.BLOCKING, run -> {
                attempts.incrementAndGet();
                throw thrown;
            }, failure::accept);
            failure.await();
            assertSame(thrown, failure.first.get());
            assertSame(LandmassScheduler.State.DONE, job.state());
            gc.next(YOUNG);
            assertEquals(1, attempts.get());
            assertEquals(1, failure.count.get());
        }
    }

    @Test
    void expiryWithoutANotificationReportsTheOriginalFailureWithoutRecomputing() throws Exception {
        FakeGc gc = new FakeGc();
        create(gc, 200L);
        IOException original = new IOException("original wrapper", K9HeapAdmissionFixture.refusal());
        Failure failure = new Failure();
        AtomicInteger attempts = new AtomicInteger();
        LandmassScheduler.Job job = scheduler.submit(LandmassPriority.BLOCKING, run -> {
            attempts.incrementAndGet();
            throw original;
        }, failure::accept);
        failure.await();
        assertSame(original, failure.first.get());
        assertEquals(1, failure.count.get());
        assertEquals(1, attempts.get());
        assertEquals(1, job.runs());
        assertSame(LandmassScheduler.State.DONE, job.state());
        gc.completed(YOUNG, 1001L);
        scheduler.close();
        assertEquals(1, failure.count.get());
        assertEquals(1, attempts.get());
    }

    @Test
    void persistentMemoryRefusalConsumesOnlyOneAutomaticRetry() throws Exception {
        FakeGc gc = new FakeGc();
        create(gc, GC_WAIT_MILLIS);
        IOException refusal = K9HeapAdmissionFixture.refusal();
        Failure failure = new Failure();
        AtomicInteger attempts = new AtomicInteger();
        LandmassScheduler.Job job = scheduler.submit(LandmassPriority.BLOCKING, run -> {
            attempts.incrementAndGet();
            throw refusal;
        }, failure::accept);
        awaitState(job, LandmassScheduler.State.WAITING_FOR_GC);
        gc.completed(YOUNG, 1001L);
        failure.await();
        assertSame(refusal, failure.first.get());
        assertEquals(2, attempts.get());
        assertEquals(2, job.runs());
        assertSame(LandmassScheduler.State.DONE, job.state());
        gc.completed(YOUNG, 1001L);
        gc.completed(YOUNG, 1002L);
        scheduler.close();
        assertEquals(2, attempts.get());
        assertEquals(1, failure.count.get());
    }

    @Test
    void closingUnblocksParkedWorkDetachesOnceAndIgnoresLateCallbacks() throws Exception {
        FakeGc gc = new FakeGc();
        create(gc, GC_WAIT_MILLIS);
        Failure failure = new Failure();
        AtomicInteger attempts = new AtomicInteger();
        LandmassScheduler.Job job = scheduler.submit(LandmassPriority.BLOCKING, run -> {
            attempts.incrementAndGet();
            throw K9HeapAdmissionFixture.refusal();
        }, failure::accept);
        awaitState(job, LandmassScheduler.State.WAITING_FOR_GC);
        Consumer<NaturalGcNotifications.Completion> alreadyCapturedCallback = gc.callback();
        scheduler.close();
        failure.await();
        assertInstanceOf(LandmassUnavailableException.class, failure.first.get());
        assertSame(LandmassScheduler.State.DONE, job.state());
        assertEquals(1, gc.detachments.get());
        assertTrue(scheduler.awaitQuiet(1000L * TestDeadlines.WATCHDOG_MULTIPLIER));
        alreadyCapturedCallback.accept(new NaturalGcNotifications.Completion(YOUNG, 1001L));
        alreadyCapturedCallback.accept(new NaturalGcNotifications.Completion(OLD, 8L));
        scheduler.close();
        assertEquals(1, attempts.get());
        assertEquals(1, failure.count.get());
        assertEquals(1, gc.detachments.get());
        assertEquals(1, gc.registrations.get());
    }

    @Test
    void aRequeuedRetryKeepsItsPriorityAndOriginalFifoPosition() throws Exception {
        FakeGc gc = new FakeGc();
        create(gc, GC_WAIT_MILLIS);
        Failure failure = new Failure();
        List<String> order = new CopyOnWriteArrayList<>();
        AtomicInteger attempts = new AtomicInteger();
        LandmassScheduler.Job retry = scheduler.submit(LandmassPriority.START_AHEAD, run -> {
            if (attempts.incrementAndGet() == 1) throw K9HeapAdmissionFixture.refusal();
            order.add("retry");
            assertEquals(4, run.workers());
        }, failure::accept);
        awaitState(retry, LandmassScheduler.State.WAITING_FOR_GC);
        CountDownLatch blockerEntered = new CountDownLatch(1), releaseBlocker = new CountDownLatch(1);
        scheduler.submit(LandmassPriority.BLOCKING, run -> {
            order.add("blocker");
            blockerEntered.countDown();
            awaitGate(run, releaseBlocker);
        }, failure::accept);
        await(blockerEntered, "the parked job released its slot to a blocker");
        LandmassScheduler.Job later = scheduler.submit(LandmassPriority.START_AHEAD, run -> order.add("later equal"), failure::accept);
        gc.completed(YOUNG, 1001L);
        awaitState(retry, LandmassScheduler.State.QUEUED);
        assertSame(LandmassPriority.START_AHEAD, retry.priority());
        assertEquals(1, retry.runs());
        assertEquals(1, scheduler.running());
        releaseBlocker.countDown();
        awaitState(later, LandmassScheduler.State.DONE);
        awaitState(retry, LandmassScheduler.State.DONE);
        assertEquals(List.of("blocker", "retry", "later equal"), order);
        assertEquals(0, failure.count.get());
    }

    @Test
    void promotionWhileParkedWaitsForGcThenHonorsWaitingPriorityDuringPause() throws Exception {
        FakeGc gc = new FakeGc();
        create(gc, GC_WAIT_MILLIS);
        Failure failure = new Failure();
        AtomicInteger attempts = new AtomicInteger(), retryWorkers = new AtomicInteger();
        LandmassScheduler.Job retry = scheduler.submit(LandmassPriority.PREGENERATION, run -> {
            if (attempts.incrementAndGet() == 1) throw K9HeapAdmissionFixture.refusal();
            retryWorkers.set(run.workers());
        }, failure::accept);
        awaitState(retry, LandmassScheduler.State.WAITING_FOR_GC);
        scheduler.limits(true, 4, 8);
        LandmassScheduler.Job background = scheduler.submit(LandmassPriority.FAR_VIEW, run -> {}, failure::accept);
        scheduler.promote(retry, LandmassPriority.BLOCKING);
        scheduler.promote(retry, LandmassPriority.PREGENERATION);
        assertSame(LandmassPriority.BLOCKING, retry.priority());
        assertSame(LandmassScheduler.State.WAITING_FOR_GC, retry.state());
        assertEquals(1, attempts.get(), "promotion must not substitute for a collection");
        gc.completed(YOUNG, 1001L);
        awaitState(retry, LandmassScheduler.State.DONE);
        assertEquals(12, retryWorkers.get());
        assertEquals(0, background.runs());
        scheduler.limits(false, 4, 8);
        awaitState(background, LandmassScheduler.State.DONE);
        assertEquals(2, attempts.get());
        assertEquals(0, failure.count.get());
    }

    @Test
    void unsupportedNotificationsFailPromptlyInsteadOfParkingUntilTheDeadline() throws Exception {
        FakeGc gc = new FakeGc(false);
        create(gc, 60_000L);
        IOException refusal = K9HeapAdmissionFixture.refusal();
        Failure failure = new Failure();
        AtomicInteger attempts = new AtomicInteger();
        LandmassScheduler.Job job = scheduler.submit(LandmassPriority.BLOCKING, run -> {
            attempts.incrementAndGet();
            throw refusal;
        }, failure::accept);
        failure.await();
        assertSame(refusal, failure.first.get());
        assertSame(LandmassScheduler.State.DONE, job.state());
        assertEquals(1, attempts.get());
        assertEquals(1, failure.count.get());
        assertEquals(1, gc.registrations.get());
        scheduler.close();
        assertEquals(0, gc.detachments.get());
    }

    @Test
    void anEmptyCompletionSnapshotFailsWithoutATrackingOrClockFallback() throws Exception {
        FakeGc gc = new FakeGc(Map.of());
        create(gc, 60_000L);
        IOException refusal = K9HeapAdmissionFixture.refusal();
        Failure failure = new Failure();
        AtomicInteger attempts = new AtomicInteger();
        LandmassScheduler.Job job = scheduler.submit(LandmassPriority.BLOCKING, run -> {
            attempts.incrementAndGet();
            throw refusal;
        }, failure::accept);
        failure.await();
        assertSame(refusal, failure.first.get());
        assertSame(LandmassScheduler.State.DONE, job.state());
        gc.completed(YOUNG, 1L);
        scheduler.close();
        assertEquals(1, attempts.get());
        assertEquals(1, failure.count.get());
        assertEquals(1, gc.detachments.get());
    }

    private void create(FakeGc gc, long waitMillis) {
        scheduler = new LandmassScheduler("test-landmass-gc", 1, 12, 4, 8, gc::watch, waitMillis);
    }

    private static void awaitState(LandmassScheduler.Job job, LandmassScheduler.State expected) throws InterruptedException {
        await(() -> job.state() == expected || job.state() == LandmassScheduler.State.DONE,
            "job state " + expected + " (current " + job.state() + ")");
        assertSame(expected, job.state());
    }

    private static void await(BooleanSupplier condition, String description) throws InterruptedException {
        TestDeadlines.await(condition, 10, TimeUnit.SECONDS, description);
    }

    private static void await(CountDownLatch latch, String description) throws InterruptedException {
        assertTrue(TestDeadlines.await(latch, 10L, TimeUnit.SECONDS), description);
    }

    private static void awaitGate(LandmassScheduler.Run run, CountDownLatch gate) throws InterruptedException {
        TestDeadlines.await(() -> {
            if (gate.getCount() == 0) return true;
            if (run.cancelled()) throw new CancellationException("test gate cancelled");
            return false;
        }, 10, TimeUnit.SECONDS, "the test body gate was released");
    }

    private static final class Failure {
        final AtomicInteger count = new AtomicInteger();
        final AtomicReference<Throwable> first = new AtomicReference<>();
        private final CountDownLatch delivered = new CountDownLatch(1);

        void accept(Throwable failure) {
            first.compareAndSet(null, failure);
            count.incrementAndGet();
            delivered.countDown();
        }

        void await() throws InterruptedException {
            LandmassGcRetryTest.await(delivered, "failure callback was delivered before a long GC-wait deadline");
        }
    }

    private static final class FakeGc {
        final AtomicInteger registrations = new AtomicInteger(), detachments = new AtomicInteger();
        private final AtomicReference<Consumer<NaturalGcNotifications.Completion>> listener = new AtomicReference<>();
        private final AtomicReference<Map<String, Long>> completedIds;
        private final boolean supported;
        volatile Consumer<Map<String, Long>> snapshotHook = ignored -> {};

        FakeGc() { this(true); }
        FakeGc(boolean supported) { this(supported, Map.of(YOUNG, 1000L, OLD, 7L)); }
        FakeGc(Map<String, Long> initial) { this(true, initial); }
        private FakeGc(boolean supported, Map<String, Long> initial) {
            this.supported = supported;
            this.completedIds = new AtomicReference<>(Map.copyOf(initial));
        }

        NaturalGcNotifications.Subscription watch(Consumer<NaturalGcNotifications.Completion> consumer) {
            registrations.incrementAndGet();
            if (!supported) return null;
            listener.set(consumer);
            return new NaturalGcNotifications.Subscription() {
                @Override public Map<String, Long> completedCollections() {
                    Map<String, Long> snapshot = Map.copyOf(completedIds.get());
                    snapshotHook.accept(snapshot);
                    return snapshot;
                }

                @Override public void close() {
                    detachments.incrementAndGet();
                    listener.compareAndSet(consumer, null);
                }
            };
        }

        boolean attached() {
            return listener.get() != null;
        }

        Consumer<NaturalGcNotifications.Completion> callback() {
            Consumer<NaturalGcNotifications.Completion> consumer = listener.get();
            assertNotNull(consumer, "a refusal must have attached the listener");
            return consumer;
        }

        // Like a JMX emitter, a collection reaches only a listener attached when it completes.
        void completed(String collector, long id) {
            completedIds.updateAndGet(before -> {
                Map<String, Long> next = new HashMap<>(before);
                next.merge(collector, id, Math::max);
                return Map.copyOf(next);
            });
            Consumer<NaturalGcNotifications.Completion> consumer = listener.get();
            if (consumer != null) consumer.accept(new NaturalGcNotifications.Completion(collector, id));
        }

        void next(String collector) {
            completed(collector, completedIds.get().get(collector) + 1L);
        }
    }
}
