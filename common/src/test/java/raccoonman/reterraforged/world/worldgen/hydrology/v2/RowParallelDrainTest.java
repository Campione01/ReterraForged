package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(value = 30, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class RowParallelDrainTest {
    @Test
    void lateClaimsStayExhaustedAtIntegerLimit() {
        var next = new AtomicInteger(Integer.MAX_VALUE - 1);
        assertEquals(Integer.MAX_VALUE - 1, RowParallel.claimNext(next, Integer.MAX_VALUE));
        assertEquals(-1, RowParallel.claimNext(next, Integer.MAX_VALUE));
        assertEquals(-1, RowParallel.claimNext(next, Integer.MAX_VALUE));
        assertEquals(Integer.MAX_VALUE, next.get());
    }

    @Test
    void legacyFailureJoinsTheSiblingBeforeDiscardAndKeepsTheFirstCause() {
        var entered = new CountDownLatch(1);
        var sibling = new AtomicReference<Thread>();
        var first = new AssertionError("failed layer");
        int[] layer = new int[1];
        try (var rows = new RowParallel(2)) {
            var thrown = assertThrows(AssertionError.class, () -> rows.forTasks(12, index -> {
                if (index == 0) {
                    await(entered);
                    throw first;
                }
                assertEquals(1, index);
                sibling.set(Thread.currentThread());
                entered.countDown();
                awaitInterrupt();
                layer[0] = 1;
                throw new IllegalStateException("sibling cleanup");
            }));
            // Check inside the resource scope. A later close() would be too late for a caller's discard().
            assertSame(first, thrown);
            assertEquals(1, layer[0]);
            assertFalse(sibling.get().isAlive());
        }
    }

    @Test
    void legacyRowInterruptionJoinsBothBandsAndRestoresTheCoordinatorInterrupt() {
        Thread coordinator = Thread.currentThread();
        var entered = new CountDownLatch(2);
        var stopped = new AtomicInteger();
        try (var rows = new RowParallel(2)) {
            var thrown = assertThrows(IllegalStateException.class, () -> rows.forRows(19, (from, to) -> {
                entered.countDown();
                if (from == 0) {
                    await(entered);
                    coordinator.interrupt();
                }
                awaitInterrupt();
                stopped.incrementAndGet();
            }));
            assertInstanceOf(InterruptedException.class, thrown.getCause());
            assertTrue(coordinator.isInterrupted());
            SolveControl.NONE.check();
            assertTrue(coordinator.isInterrupted());
            assertEquals(2, stopped.get());
        } finally {
            Thread.interrupted();
        }
    }

    @Test
    void rejectedLegacySubmissionDrainsTheAlreadyRunningWorker() {
        var entered = new CountDownLatch(1);
        var created = new AtomicInteger();
        var stopped = new CountDownLatch(1);
        var rejected = new RejectedExecutionException("second worker");
        try (var rows = new RowParallel(2, task -> {
            if (created.incrementAndGet() == 1) return Thread.ofPlatform().daemon().unstarted(task);
            await(entered);
            throw rejected;
        })) {
            var thrown = assertThrows(RejectedExecutionException.class, () -> rows.forTasks(2, index -> {
                entered.countDown();
                awaitInterrupt();
                stopped.countDown();
            }));
            assertSame(rejected, thrown);
            assertEquals(0L, stopped.getCount());
        }
    }

    private static void await(CountDownLatch latch) {
        try {
            assertTrue(latch.await(5, TimeUnit.SECONDS));
        } catch (InterruptedException interrupted) {
            throw new AssertionError(interrupted);
        }
    }

    private static void awaitInterrupt() {
        try {
            new CountDownLatch(1).await(5, TimeUnit.SECONDS);
            throw new AssertionError("worker did not receive cancellation");
        } catch (InterruptedException expected) {
            // Finish the in-flight write or cleanup before returning to the caller.
        }
    }
}
