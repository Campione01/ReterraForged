package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicIntegerArray;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import raccoonman.reterraforged.world.worldgen.hydrology.preparation.SolveBatches;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.fast.FastPreparation;

@Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class LiveRowParallelTest {
    @Test
    void fixedBandsAndSingleTasksCheckControlWithoutChangingLegacyConstructors() {
        List<String> legacy = new ArrayList<>();
        try (RowParallel parallel = new RowParallel(1)) {
            parallel.forRows(19, (from, to) -> legacy.add(from + ":" + to));
        }
        assertEquals(List.of("0:19"), legacy);

        TestControl control = new TestControl(1);
        List<String> bands = new ArrayList<>();
        AtomicInteger bodies = new AtomicInteger();
        try (RowParallel parallel = new RowParallel(1, null, control)) {
            parallel.forRows(19, (from, to) -> {
                assertSame(control.coordinator, Thread.currentThread());
                bands.add(from + ":" + to);
            });
            parallel.forTasks(1, index -> {
                assertEquals(0, index);
                bodies.incrementAndGet();
            });
            parallel.forRows(0, (from, to) -> bodies.incrementAndGet());
            parallel.forTasks(0, index -> bodies.incrementAndGet());
        }
        assertEquals(List.of("0:8", "8:16", "16:19"), bands);
        assertEquals(1, bodies.get());
        assertTrue(control.probes.get() >= 4);
        assertFalse(control.cancelled());
        try (RowParallel nextStage = new RowParallel(1, null, control)) {
            nextStage.forTasks(1, index -> bodies.incrementAndGet());
        }
        assertEquals(2, bodies.get(), "closing the first stage cancelled its shared control");
    }

    @Test
    void ordinaryControlCallbacksRemainOnTheCoordinator() {
        Thread coordinator = Thread.currentThread();
        AtomicInteger checks = new AtomicInteger();
        SolveControl ordinary = new SolveControl() {
            @Override
            public boolean cancelled() {
                assertSame(coordinator, Thread.currentThread());
                checks.incrementAndGet();
                return false;
            }

            @Override
            public void progress(String stage, double fraction) {
                assertSame(coordinator, Thread.currentThread());
            }
        };
        AtomicInteger bodies = new AtomicInteger();
        try (RowParallel parallel = new RowParallel(4, null, ordinary)) {
            parallel.forTasks(32, index -> bodies.incrementAndGet());
        }
        assertEquals(32, bodies.get());
        // Workers claim tasks themselves (follow-up 8): the coordinator checks before it hands out work and while it waits.
        assertTrue(checks.get() >= 1);
    }

    @Test
    void aSingleBatchFollowsOneSixteenTwoOneWorkersWithoutRepeatingTasks() throws Exception {
        TestControl control = new TestControl(1);
        CountDownLatch first = new CountDownLatch(1), releaseFirst = new CountDownLatch(1);
        CountDownLatch sixteen = new CountDownLatch(16), releaseSixteen = new CountDownLatch(1);
        CountDownLatch two = new CountDownLatch(2), releaseTwo = new CountDownLatch(1);
        AtomicIntegerArray visits = new AtomicIntegerArray(64);
        AtomicInteger lastMaximum = new AtomicInteger();
        try (AsyncRun run = new AsyncRun(control, () -> {
            try (RowParallel parallel = new RowParallel(1, null, control)) {
                parallel.forTasks(visits.length(), index -> {
                    int active = control.active.incrementAndGet();
                    try {
                        assertEquals(1, visits.incrementAndGet(index));
                        if (index == 0) {
                            first.countDown();
                            await(releaseFirst);
                        } else if (index <= 16) {
                            sixteen.countDown();
                            await(releaseSixteen);
                        } else if (index <= 18) {
                            two.countDown();
                            await(releaseTwo);
                        } else {
                            lastMaximum.accumulateAndGet(active, Math::max);
                        }
                    } finally {
                        control.active.decrementAndGet();
                    }
                });
            }
        })) {
            await(first);
            control.workers = 16;
            releaseFirst.countDown();
            await(sixteen);
            assertEquals(16, control.active.get());
            control.workers = 2;
            releaseSixteen.countDown();
            await(two);
            assertEquals(2, control.active.get());
            for (int i = 19; i < visits.length(); i++) assertEquals(0, visits.get(i));
            control.workers = 1;
            releaseTwo.countDown();
            run.success();
        } finally {
            releaseFirst.countDown();
            releaseSixteen.countDown();
            releaseTwo.countDown();
        }
        assertOnce(visits);
        assertEquals(1, lastMaximum.get());
        assertTrue(control.workerProbes.get() >= 18);
    }

    @Test
    void aLimitChangeBeforeActualWorkerAdmissionDefersPendingIds() throws Exception {
        TestControl control = new TestControl(4);
        CountDownLatch workersCreated = new CountDownLatch(4), releaseWorkers = new CountDownLatch(1);
        CountDownLatch two = new CountDownLatch(2), releaseBodies = new CountDownLatch(1);
        AtomicIntegerArray visits = new AtomicIntegerArray(32);
        AtomicInteger maximum = new AtomicInteger();
        ThreadFactory factory = task -> daemon(() -> {
            workersCreated.countDown();
            await(releaseWorkers);
            task.run();
        });
        try (AsyncRun run = new AsyncRun(control, () -> {
            try (RowParallel parallel = new RowParallel(4, factory, control)) {
                parallel.forTasks(visits.length(), index -> {
                    int active = control.active.incrementAndGet();
                    maximum.accumulateAndGet(active, Math::max);
                    try {
                        assertEquals(1, visits.incrementAndGet(index));
                        two.countDown();
                        await(releaseBodies);
                    } finally {
                        control.active.decrementAndGet();
                    }
                });
            }
        })) {
            await(workersCreated);
            control.workers = 2;
            releaseWorkers.countDown();
            await(two);
            assertEquals(2, control.active.get());
            assertEquals(2, total(visits));
            releaseBodies.countDown();
            run.success();
        } finally {
            releaseWorkers.countDown();
            releaseBodies.countDown();
        }
        assertOnce(visits);
        assertEquals(2, maximum.get());
    }

    @Test
    void aPauseBeforeWorkerAdmissionRetainsEveryDeferredTask() throws Exception {
        TestControl control = new TestControl(4);
        CountDownLatch workersCreated = new CountDownLatch(4), releaseWorkers = new CountDownLatch(1);
        AtomicIntegerArray visits = new AtomicIntegerArray(24);
        ThreadFactory factory = task -> daemon(() -> {
            workersCreated.countDown();
            await(releaseWorkers);
            task.run();
        });
        try (AsyncRun run = new AsyncRun(control, () -> {
            try (RowParallel parallel = new RowParallel(4, factory, control)) {
                parallel.forTasks(visits.length(), index -> assertEquals(1, visits.incrementAndGet(index)));
            }
        })) {
            await(workersCreated);
            control.pause(true);
            releaseWorkers.countDown();
            await(control.parked);
            assertEquals(0, total(visits), "a submitted task ran without checking the pause again");
            assertEquals(4, control.workerProbes.get());
            control.workers = 1;
            control.pause(false);
            run.success();
        } finally {
            releaseWorkers.countDown();
        }
        assertOnce(visits);
    }

    @Test
    void pausingDrainsAdmittedBodiesThenResumesTheSameBatch() throws Exception {
        TestControl control = new TestControl(4);
        CountDownLatch started = new CountDownLatch(4), release = new CountDownLatch(1);
        AtomicIntegerArray visits = new AtomicIntegerArray(48);
        AtomicInteger batches = new AtomicInteger();
        try (AsyncRun run = new AsyncRun(control, () -> {
            batches.incrementAndGet();
            try (RowParallel parallel = new RowParallel(4, null, control)) {
                parallel.forTasks(visits.length(), index -> {
                    control.active.incrementAndGet();
                    try {
                        assertEquals(1, visits.incrementAndGet(index));
                        started.countDown();
                        await(release);
                    } finally {
                        control.active.decrementAndGet();
                    }
                });
            }
        })) {
            await(started);
            control.pause(true);
            assertEquals(1L, control.parked.getCount(), "the coordinator parked before its bodies drained");
            release.countDown();
            await(control.parked);
            assertEquals(0, control.active.get());
            assertEquals(4, total(visits));
            assertFalse(control.cancelled());
            control.workers = 1;
            control.pause(false);
            run.success();
        } finally {
            release.countDown();
        }
        assertOnce(visits);
        assertEquals(1, batches.get());
    }

    @Test
    void cancellationWakesAnInitiallyPausedSingleWorker() throws Exception {
        TestControl control = new TestControl(1);
        control.pause(true);
        AtomicInteger bodies = new AtomicInteger();
        try (AsyncRun run = new AsyncRun(control, () -> {
            try (RowParallel parallel = new RowParallel(1, null, control)) {
                parallel.forTasks(8, index -> bodies.incrementAndGet());
            }
        })) {
            await(control.parked);
            control.cancel();
            assertInstanceOf(CancellationException.class, run.failure());
        }
        assertEquals(0, bodies.get());
    }

    @Test
    void ownedWorkersGetCallerPriorityWithoutChangingTheBorrowedCoordinator() {
        TestControl control = new TestControl(1);
        Thread caller = Thread.currentThread();
        int originalPriority = caller.getPriority();
        AtomicInteger workers = new AtomicInteger();
        try (RowParallel parallel = new RowParallel(1, null, control)) {
            parallel.forTasks(1, index -> {
                assertSame(caller, Thread.currentThread());
                assertEquals(originalPriority, caller.getPriority());
            });
            control.workers = 4;
            parallel.forTasks(16, index -> {
                assertFalse(Thread.currentThread() == caller);
                assertTrue(Thread.currentThread().isDaemon());
                assertEquals(control.threadPriority(), Thread.currentThread().getPriority());
                workers.incrementAndGet();
            });
        }
        assertEquals(16, workers.get());
        assertEquals(originalPriority, caller.getPriority());
    }

    @Test
    void aFatalWorkerFailureDrainsItsSiblingsBeforeReturning() throws Exception {
        TestControl control = new TestControl(2);
        List<Thread> threads = new CopyOnWriteArrayList<>();
        CountDownLatch sibling = new CountDownLatch(1), never = new CountDownLatch(1), left = new CountDownLatch(1);
        AssertionError expected = new AssertionError("the original task failure");
        try (AsyncRun run = new AsyncRun(control, () -> {
            try (RowParallel parallel = new RowParallel(2, recordingFactory(threads), control)) {
                parallel.forTasks(2, index -> {
                    if (index == 0) {
                        await(sibling);
                        throw expected;
                    }
                    sibling.countDown();
                    try {
                        await(never);
                    } finally {
                        left.countDown();
                    }
                });
            }
        })) {
            assertSame(expected, run.failure());
            assertEquals(0L, left.getCount());
            assertTrue(threads.stream().noneMatch(Thread::isAlive));
        }
        assertFalse(control.cancelled());
    }

    @Test
    void anInterruptedCoordinatorDrainsWorkersAndKeepsItsInterrupt() throws Exception {
        TestControl control = new TestControl(2);
        List<Thread> threads = new CopyOnWriteArrayList<>();
        CountDownLatch entered = new CountDownLatch(2), never = new CountDownLatch(1);
        try (AsyncRun run = new AsyncRun(control, () -> {
            try (RowParallel parallel = new RowParallel(2, recordingFactory(threads), control)) {
                parallel.forTasks(2, index -> {
                    entered.countDown();
                    await(never);
                });
            }
        })) {
            await(entered);
            run.thread.interrupt();
            assertInstanceOf(CancellationException.class, run.failure());
            assertTrue(run.interrupted.get());
            assertTrue(threads.stream().noneMatch(Thread::isAlive));
        }
        assertFalse(control.cancelled());
    }

    /**
     * Full check 17: the coordinator enters its loop while the last worker still runs the last task, and that worker ends before the
     * coordinator reads the worker count. With one worker allowed and none running, it must find no task left rather than run task -1.
     */
    @Test
    void theCoordinatorRunsNothingWhenTheLastWorkerTookTheLastTask() throws Exception {
        Thread caller = Thread.currentThread();
        CountDownLatch started = new CountDownLatch(1), release = new CountDownLatch(1), finished = new CountDownLatch(1);
        AtomicInteger coordinatorCalls = new AtomicInteger();
        List<Integer> seen = new CopyOnWriteArrayList<>();
        LiveSolveControl control = new LiveSolveControl() {
            @Override
            public int checkpoint(boolean await) {
                if (Thread.currentThread() != caller) return 2;
                int call = coordinatorCalls.incrementAndGet();
                if (call == 1) return 2;
                if (call == 2) return 1;
                if (call == 3) {
                    // At the top of the loop, entered while the worker still runs: let the worker finish and leave first.
                    await(started);
                    release.countDown();
                    await(finished);
                    try {
                        Thread.sleep(200);
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                    }
                }
                return 1;
            }

            @Override
            public int threadPriority() {
                return Thread.NORM_PRIORITY;
            }

            @Override
            public boolean cancelled() {
                return false;
            }

            @Override
            public void progress(String stage, double fraction) {
            }
        };
        try (RowParallel parallel = new RowParallel(1, null, control)) {
            parallel.forTasks(1, index -> {
                seen.add(index);
                if (Thread.currentThread() != caller) {
                    started.countDown();
                    await(release);
                    finished.countDown();
                }
            });
        }
        assertEquals(List.of(0), seen);
        assertTrue(coordinatorCalls.get() >= 3, "the coordinator reached the top of its loop with the worker still running");
    }

    @Test
    void quickTributariesLeaveWaitingCheckpointsToTheCoordinator() {
        var control = new TestControl(4);
        var land = QuickSolveMemoryTest.hollows(224, false, 4, control);
        // Give the small catchments tributaries long enough to need a fitted approach.
        land.network.areaChannel = 8_000;
        var input = new HydrologyInput(land.originX, land.originZ, land.spacing, land.width, land.height, land.seaLevel,
            land.baseElevation, land.nodeKind, land.owned, land.erodibility, land.rain, land.erosion, land.network, land.read,
            control, SolveBatches.of(control), HydrologyInput.BoundaryMode.OWNED_DIVIDE);
        var rivers = FastPreparation.solveDetailed(input).network().streams;
        assertTrue(control.workerProbes.get() > 0);
        assertTrue(rivers.stream().anyMatch(s -> s.receivingStream >= 0 && s.joinStation >= 0));
    }

    @Test
    void randomizedPausesAndWorkerChangesPreserveTheFullSolve() throws Exception {
        HydrologySolver.Detailed reference = HydrologySolver.solveDetailed(input(1, SolveControl.NONE), false);
        assertFalse(reference.result.empty);
        assertEquals(reference.result.contentHash, HydrologySolver.solve(input(16, SolveControl.NONE)).contentHash);
        for (int seed = 0; seed < 6; seed++) {
            try (RandomControl control = new RandomControl(seed)) {
                HydrologySolver.Detailed changed = HydrologySolver.solveDetailed(input(1, control), false);
                assertEquals(reference.result.contentHash, changed.result.contentHash, "random schedule " + seed);
                assertArrayEquals(reference.state.z, changed.state.z);
                assertArrayEquals(reference.state.flags, changed.state.flags);
                assertArrayEquals(reference.solve.routing.receiver, changed.solve.routing.receiver);
                assertArrayEquals(reference.solve.routing.stack, changed.solve.routing.stack);
                assertTrue(control.pauses.get() > 0);
                assertTrue(control.exclusion.get() > 0, "the exclusion RowParallel did not receive the control");
                assertTrue(control.erosion.get() > 0, "the erosion RowParallel did not receive the control");
            }
        }
    }

    @Test
    void invalidLiveAllowancesFailBeforeWork() {
        AtomicInteger bodies = new AtomicInteger();
        LiveSolveControl invalid = new TestControl(-1);
        try (RowParallel parallel = new RowParallel(1, null, invalid)) {
            assertThrows(IllegalStateException.class, () -> parallel.forTasks(1, index -> bodies.incrementAndGet()));
        }
        assertEquals(0, bodies.get());
    }

    private static HydrologyInput input(int workers, SolveControl control) {
        int width = 69, height = 67, n = width * height;
        float[] elevation = new float[n], rock = new float[n], rain = new float[n];
        byte[] kinds = new byte[n], owned = new byte[n];
        Arrays.fill(rock, 1f);
        Arrays.fill(rain, 1f);
        Arrays.fill(owned, (byte) 1);
        for (int z = 0; z < height; z++) {
            for (int x = 0; x < width; x++) {
                int i = z * width + x;
                double inland = 24.0 - Math.hypot(x - 34.0, z - 33.0);
                kinds[i] = inland > 0.0 ? HydrologyInput.LAND : HydrologyInput.OCEAN;
                elevation[i] = inland > 0.0 ? (float) (64.0 + inland * 2.0 + Math.sin(x * 0.7) * 0.2) : 55f;
            }
        }
        kinds[0] = HydrologyInput.OUTSIDE;
        owned[0] = 0;
        ErosionParameters parameters = ErosionParameters.builder().set("threads", Integer.toString(workers))
            .set("steps", "6").set("channelHeadArea", "4096").set("areaFloodplain", "8192").build();
        ChannelNetwork.Parameters network = new ChannelNetwork.Parameters();
        network.set("areaChannel", "4096");
        return new HydrologyInput(-272.0, -264.0, 8.0, width, height, 63.0, elevation, kinds, owned, rock, rain,
            parameters, network, new ReadParameters(), control);
    }

    private static void assertOnce(AtomicIntegerArray visits) {
        for (int i = 0; i < visits.length(); i++) assertEquals(1, visits.get(i), "task " + i);
    }

    private static int total(AtomicIntegerArray visits) {
        int total = 0;
        for (int i = 0; i < visits.length(); i++) total += visits.get(i);
        return total;
    }

    /** Review A's drain probe: a failed batch must never return while one of its workers is still alive. */
    @Test
    void aFailedBatchNeverReturnsWithAWorkerAlive() {
        for (int round = 0; round < 200; round++) {
            List<Thread> threads = new java.util.concurrent.CopyOnWriteArrayList<>();
            CountDownLatch sibling = new CountDownLatch(1);
            // Two new threads per round: below normal priority a full machine lets each of them wait for seconds.
            TestControl control = new TestControl(2) {
                @Override
                public int threadPriority() {
                    return Thread.NORM_PRIORITY;
                }
            };
            IllegalStateException failure = org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException.class, () -> {
                try (RowParallel parallel = new RowParallel(2, recordingFactory(threads), control)) {
                    parallel.forTasks(2, index -> {
                        if (index == 0) {
                            await(sibling);
                            throw new IllegalStateException("planned");
                        }
                        sibling.countDown();
                        try {
                            new CountDownLatch(1).await(5L, TimeUnit.SECONDS);
                        } catch (InterruptedException interrupted) {
                            Thread.currentThread().interrupt();
                        }
                    });
                }
            });
            assertEquals("planned", failure.getMessage());
            assertTrue(threads.stream().noneMatch(Thread::isAlive), "round " + round + " returned with a live worker");
        }
    }

    private static ThreadFactory recordingFactory(List<Thread> threads) {
        return task -> {
            Thread thread = daemon(task);
            threads.add(thread);
            return thread;
        };
    }

    private static Thread daemon(Runnable body) {
        Thread thread = new Thread(body, "live-row-parallel-test");
        thread.setDaemon(true);
        return thread;
    }

    private static void await(CountDownLatch latch) {
        try {
            assertTrue(latch.await(10L, TimeUnit.SECONDS), "timed out waiting for a test boundary");
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new CancellationException("test boundary interrupted");
        }
    }

    private static class TestControl implements LiveSolveControl {
        final Object lock = new Object();
        final AtomicInteger active = new AtomicInteger(), probes = new AtomicInteger(), workerProbes = new AtomicInteger();
        final CountDownLatch parked = new CountDownLatch(1);
        volatile Thread coordinator = Thread.currentThread();
        volatile int workers;
        private volatile boolean cancelled;
        private boolean paused;

        TestControl(int workers) {
            this.workers = workers;
        }

        @Override
        public int checkpoint(boolean await) {
            synchronized (lock) {
                if (await) {
                    assertSame(coordinator, Thread.currentThread(), "a worker tried to park its coordinator");
                    assertEquals(0, active.get(), "the coordinator released its slot with active bodies");
                } else {
                    probes.incrementAndGet();
                    if (Thread.currentThread() != coordinator) workerProbes.incrementAndGet();
                }
                checkCancelled();
                while (await && paused) {
                    parked.countDown();
                    try {
                        lock.wait();
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        throw new CancellationException("paused solve interrupted");
                    }
                    checkCancelled();
                }
                return paused ? 0 : workers;
            }
        }

        void pause(boolean paused) {
            synchronized (lock) {
                this.paused = paused;
                lock.notifyAll();
            }
        }

        void cancel() {
            synchronized (lock) {
                cancelled = true;
                lock.notifyAll();
            }
        }

        private void checkCancelled() {
            if (cancelled || Thread.currentThread().isInterrupted()) throw new CancellationException("solve cancelled");
        }

        @Override
        public boolean cancelled() {
            return cancelled;
        }

        @Override
        public void progress(String stage, double fraction) {
            assertSame(coordinator, Thread.currentThread());
        }

        @Override
        public int threadPriority() {
            return Thread.MIN_PRIORITY + 1;
        }
    }

    private static final class AsyncRun implements AutoCloseable {
        final TestControl control;
        final AtomicReference<Throwable> failure = new AtomicReference<>();
        final AtomicBoolean interrupted = new AtomicBoolean();
        final Thread thread;

        AsyncRun(TestControl control, Runnable body) {
            this.control = control;
            thread = daemon(() -> {
                control.coordinator = Thread.currentThread();
                try {
                    body.run();
                } catch (Throwable thrown) {
                    failure.set(thrown);
                } finally {
                    interrupted.set(Thread.currentThread().isInterrupted());
                }
            });
            thread.start();
        }

        Throwable failure() throws InterruptedException {
            thread.join(10000L);
            assertFalse(thread.isAlive(), "the computation did not drain");
            return failure.get();
        }

        void success() throws InterruptedException {
            Throwable thrown = failure();
            if (thrown != null) throw new AssertionError("the computation failed", thrown);
        }

        @Override
        public void close() throws InterruptedException {
            if (thread.isAlive()) {
                control.cancel();
                thread.interrupt();
                thread.join(10000L);
                assertFalse(thread.isAlive(), "a test computation survived cleanup");
            }
        }
    }

    private static final class RandomControl implements LiveSolveControl, AutoCloseable {
        private final Object lock = new Object();
        private final Random random;
        private final Thread coordinator = Thread.currentThread();
        private final Semaphore waiting = new Semaphore(0);
        private final Thread resumer;
        private boolean paused, done;
        private int workers = 1;
        private String stage = "";
        final AtomicInteger pauses = new AtomicInteger(), exclusion = new AtomicInteger(), erosion = new AtomicInteger();

        RandomControl(int seed) {
            random = new Random(seed);
            resumer = daemon(() -> {
                try {
                    for (;;) {
                        waiting.acquire();
                        synchronized (lock) {
                            if (done) return;
                            paused = false;
                            lock.notifyAll();
                        }
                    }
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
            });
            resumer.start();
        }

        @Override
        public int checkpoint(boolean await) {
            synchronized (lock) {
                if (Thread.currentThread().isInterrupted()) throw new CancellationException("random solve interrupted");
                if (await) {
                    assertSame(coordinator, Thread.currentThread());
                    while (paused) {
                        pauses.incrementAndGet();
                        waiting.release();
                        try {
                            lock.wait();
                        } catch (InterruptedException interrupted) {
                            Thread.currentThread().interrupt();
                            throw new CancellationException("random pause interrupted");
                        }
                    }
                } else {
                    if (stage.equals("exclusion")) exclusion.incrementAndGet();
                    if (stage.equals("erosion")) erosion.incrementAndGet();
                    if (!paused) {
                        if (random.nextInt(5) == 0) workers = new int[] { 1, 2, 4, 16 }[random.nextInt(4)];
                        if (random.nextInt(19) == 0) paused = true;
                    }
                }
                return paused ? 0 : workers;
            }
        }

        @Override
        public int threadPriority() {
            return Thread.NORM_PRIORITY - 1;
        }

        @Override
        public boolean cancelled() {
            return false;
        }

        @Override
        public void progress(String stage, double fraction) {
            assertSame(coordinator, Thread.currentThread());
            synchronized (lock) {
                this.stage = stage;
            }
        }

        @Override
        public void close() throws InterruptedException {
            synchronized (lock) {
                done = true;
                paused = false;
                lock.notifyAll();
            }
            waiting.release();
            resumer.join(10000L);
            assertFalse(resumer.isAlive());
        }
    }
}
