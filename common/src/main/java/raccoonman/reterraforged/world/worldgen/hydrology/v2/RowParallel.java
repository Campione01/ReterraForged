package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.BitSet;
import java.util.Objects;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.IntConsumer;

/**
 * Runs row ranges or numbered tasks. Only for work whose pieces write disjoint data and read nothing another piece writes,
 * so the result is the same for any thread count and any split. Calls and closure belong to one coordinator.
 */
public final class RowParallel implements AutoCloseable {
    // Bound by the coordinator only for the lifetime of a fixed-epoch solve.
    EvolutionMetrics evolutionMetrics;
    private static final int BAND_ROWS = 8;
    private static final long COORDINATOR_WAIT_MILLIS = 5L;

    @FunctionalInterface
    public interface RowTask {
        void run(int rowFrom, int rowTo);
    }

    /** A numbered task that also learns which lane runs it. */
    @FunctionalInterface
    public interface LaneTask {
        void run(int lane, int index);
    }

    /** Lane numbers of one batch. The lowest free number goes first; no two running bodies ever hold the same one. */
    public static final class LaneNumbers {
        private final BitSet used = new BitSet();

        public synchronized int take() {
            int lane = used.nextClearBit(0);
            used.set(lane);
            return lane;
        }

        public synchronized void give(int lane) {
            used.clear(lane);
        }
    }

    /** Optional per-batch executor supplied by an embedding application. */
    public interface BatchFactory extends ThreadFactory {
        BatchExecutor batches(int threads, SolveControl control);
    }

    /** Owns and drains the work for one RowParallel instance. */
    public interface BatchExecutor extends AutoCloseable {
        void forRows(int rows, RowTask task);
        void forTasks(int count, IntConsumer task);

        /** As {@link RowParallel#forLanes}, with the same admission between two tasks as {@link #forTasks}. An executor
         * that wraps another one has to forward this call: lanes built on forTasks would not end before the last task. */
        void forLanes(int lanes, int count, LaneTask task);
        @Override void close();
    }

    private final BatchExecutor shared;
    private final int threads;
    private final ThreadFactory factory;
    private final SolveControl control;
    private final LiveSolveControl live;
    private ThreadPoolExecutor controlledPool;
    /** Every thread the controlled pool made: a terminated executor does not mean its threads have ended. */
    private final java.util.List<Thread> controlledThreads = new java.util.ArrayList<>();
    private volatile boolean closed;

    public RowParallel(int threads) {
        this(threads, null);
    }

    /**
     * A pool of {@code threads} workers made by {@code factory} (the caller's threads: priority, name, daemon state), or by a
     * default factory of daemon threads named "fluvial-worker" when null. The pool ends with {@link #close()}.
     */
    public RowParallel(int threads, ThreadFactory factory) {
        this(threads, factory, null);
    }

    /**
     * Uses the same control as the enclosing solve. Controlled rows have fixed eight-row bands, independently of the worker
     * allowance. A {@link LiveSolveControl} is probed again at actual worker admission; only the quiescent coordinator may
     * wait for it. Ordinary controls are checked only by the coordinator. Null retains the legacy split and inline cases.
     */
    public RowParallel(int threads, ThreadFactory factory, SolveControl control) {
        if (control != null && threads < 1) throw new IllegalArgumentException("Worker count must be positive");
        this.threads = threads;
        this.control = control;
        this.live = control instanceof LiveSolveControl c ? c : null;
        ThreadFactory f = factory != null ? factory : r -> {
            Thread t = new Thread(r, "fluvial-worker");
            t.setDaemon(true);
            return t;
        };
        this.factory = f;
        this.shared = factory instanceof BatchFactory batches ? Objects.requireNonNull(batches.batches(threads, control)) : null;
    }

    public int threads() {
        return threads;
    }

    public void forRows(int rows, RowTask task) {
        if (this.shared != null) {
            this.shared.forRows(rows, task);
            return;
        }
        if (control != null) {
            if (rows < 0) throw new IllegalArgumentException("Row count must not be negative");
            Objects.requireNonNull(task);
            controlledTasks(Math.ceilDiv(rows, BAND_ROWS), Integer.MAX_VALUE, (lane, band) -> {
                int from = band * BAND_ROWS;
                task.run(from, from + Math.min(BAND_ROWS, rows - from));
            });
            return;
        }
        if (threads <= 1) {
            task.run(0, rows);
            return;
        }
        int bands = Math.min(rows, threads * 4);
        if (bands == 0) return;
        legacyTasks(bands, Math.min(bands, threads), (lane, b) -> {
            int from = (int) ((long) rows * b / bands);
            int to = (int) ((long) rows * (b + 1) / bands);
            task.run(from, to);
        });
    }

    /** Runs tasks 0..count-1, handed out dynamically; each task must only write its own outputs. */
    public void forTasks(int count, IntConsumer task) {
        if (this.shared != null) {
            this.shared.forTasks(count, task);
            return;
        }
        if (control != null) {
            Objects.requireNonNull(task);
            controlledTasks(count, Integer.MAX_VALUE, (lane, index) -> task.accept(index));
            return;
        }
        if (threads <= 1 || count <= 1) {
            for (int t = 0; t < count; t++) task.accept(t);
            return;
        }
        legacyTasks(count, threads, (lane, index) -> task.accept(index));
    }

    /**
     * Runs tasks 0..count-1 like {@link #forTasks}, on at most {@code lanes} bodies at once. A body keeps one number in
     * 0..lanes-1 while it runs, so the caller can own one workspace per lane. Under a {@link LiveSolveControl} a pause or
     * a lower allowance takes effect at the next task boundary, never inside a task, so keep the tasks short. A workspace
     * may then pass to another thread, never to two at the same time.
     */
    public void forLanes(int lanes, int count, LaneTask task) {
        if (lanes < 1) throw new IllegalArgumentException("Lane count must be positive");
        Objects.requireNonNull(task);
        if (this.shared != null) {
            this.shared.forLanes(lanes, count, task);
            return;
        }
        if (control != null) {
            controlledTasks(count, lanes, task);
            return;
        }
        if (threads <= 1 || count <= 1 || lanes == 1) {
            for (int t = 0; t < count; t++) task.run(0, t);
            return;
        }
        legacyTasks(count, Math.min(threads, lanes), task);
    }

    // Saturate at the end so late lanes cannot wrap the cursor or reopen a drained batch.
    static int claimNext(AtomicInteger next, int count) {
        int index = next.getAndUpdate(i -> i < count ? i + 1 : i);
        return index < count ? index : -1;
    }

    // Keep the fixed worker count even for short batches. A failure can come from any lane while an
    // earlier one is blocked, so never wait for individual futures in submission order.
    private void legacyTasks(int count, int lanes, LaneTask task) {
        Batch batch = new Batch();
        AtomicInteger next = new AtomicInteger();
        CountDownLatch done = new CountDownLatch(lanes);
        LaneNumbers numbers = new LaneNumbers();
        Runnable worker = () -> {
            int lane = numbers.take();
            try {
                while (batch.failure() == null) {
                    int index = claimNext(next, count);
                    if (index < 0) break;
                    task.run(lane, index);
                }
            } catch (Throwable failure) {
                batch.fail(failure);
            } finally {
                numbers.give(lane);
                done.countDown();
            }
        };
        try {
            ThreadPoolExecutor executor = controlledPool(threads);
            for (int w = 0; w < lanes; w++) {
                batch.checkFailure();
                executor.execute(worker);
            }
            while (!done.await(COORDINATOR_WAIT_MILLIS, TimeUnit.MILLISECONDS)) batch.checkFailure();
            batch.checkFailure();
            return;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            batch.fail(new IllegalStateException(interrupted));
        } catch (RuntimeException | Error failure) {
            batch.fail(failure);
        }
        // A rejected submission can leave unstarted lanes. Interrupt and join the actual workers
        // before the caller can discard a partial result or release its inputs.
        closeControlledPool();
        throw propagate(batch.failure());
    }

    private void controlledTasks(int count, int lanes, LaneTask task) {
        if (count < 0) throw new IllegalArgumentException("Task count must not be negative");
        Objects.requireNonNull(task);
        if (closed) throw new IllegalStateException("Row parallelism is closed");
        Batch batch = new Batch();
        Tasks tasks = new Tasks(count);
        AtomicInteger running = new AtomicInteger();
        LaneNumbers numbers = new LaneNumbers();
        BlockingQueue<Boolean> stopped = new LinkedBlockingQueue<>();
        try {
            // Every task is claimed and no worker runs: each claimed task has completed, or a failure is pending.
            while (tasks.unclaimed() || running.get() > 0) {
                batch.checkFailure();
                int allowance = checkpoint(false);
                int active = running.get();
                if (allowance == 1 && active == 0) {
                    // The loop may have been entered while the last worker was still running; it may have claimed the last task.
                    int index = tasks.claim();
                    if (index < 0) continue;
                    if (!performInline(batch, index, task)) {
                        tasks.giveBack(index);
                        checkpoint(true);
                    }
                    continue;
                }
                allowance = Math.min(allowance, lanes);
                // Each worker claims task after task itself and is admitted again before every one, so a lower allowance or a
                // pause takes effect at the next task boundary while the coordinator stays out of the per-task path.
                while (allowance > active && tasks.unclaimed()) {
                    ThreadPoolExecutor executor = controlledPool(Math.min(count, allowance));
                    running.incrementAndGet();
                    active++;
                    executor.execute(() -> {
                        boolean admitted = false, yielded = true;
                        int lane = numbers.take();
                        try {
                            // A worker holds one admission while it works; before it claims each next task it checks that the
                            // allowance still covers every admitted worker, else it stops, so tasks are still taken in order.
                            admitted = batch.admit(true);
                            if (admitted) {
                                yielded = false;
                                for (boolean first = true; first || batch.stillAdmitted(); first = false) {
                                    int index = tasks.claim();
                                    if (index < 0) break;
                                    run(batch, lane, index, task);
                                }
                                yielded = tasks.unclaimed();
                            }
                        } catch (Throwable failure) {
                            batch.fail(failure);
                            yielded = true;
                        } finally {
                            if (admitted) batch.leave();
                            // Before the count drops, or a new body could find every lane number taken.
                            numbers.give(lane);
                            // Only the last worker, or one that stopped early, wakes the coordinator.
                            if (running.decrementAndGet() == 0 || yielded) stopped.add(Boolean.TRUE);
                        }
                    });
                    allowance = Math.min(checkpoint(false), lanes);
                    batch.checkFailure();
                }
                if (active > 0) {
                    // Also wakes after a short wait, to take a raised allowance and run the control's checks.
                    stopped.poll(COORDINATOR_WAIT_MILLIS, TimeUnit.MILLISECONDS);
                    batch.checkFailure();
                } else if (tasks.unclaimed()) {
                    // No worker may be parked behind this wait: every worker has stopped and handed back what it could not start.
                    checkpoint(true);
                }
            }
            batch.checkFailure();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            CancellationException failure = new CancellationException("Hydrology parallel work was interrupted");
            failure.initCause(interrupted);
            batch.fail(failure);
            closeControlledPool();
            throw propagate(batch.failure());
        } catch (RuntimeException | Error failure) {
            batch.fail(failure);
            closeControlledPool();
            throw propagate(batch.failure());
        }
    }

    /** The tasks of one call: claimed in order, a task a worker was not admitted to is handed back and claimed first. */
    private static final class Tasks {
        private final int count;
        private final AtomicInteger next = new AtomicInteger();
        private final ConcurrentLinkedDeque<Integer> returned = new ConcurrentLinkedDeque<>();

        Tasks(int count) {
            this.count = count;
        }

        int claim() {
            Integer back = returned.pollFirst();
            if (back != null) return back;
            return claimNext(next, count);
        }

        void giveBack(int index) {
            returned.addFirst(index);
        }

        boolean unclaimed() {
            return !returned.isEmpty() || next.get() < count;
        }
    }

    private int checkpoint(boolean await) {
        if (Thread.currentThread().isInterrupted()) throw new CancellationException("Hydrology parallel work was interrupted");
        if (live == null) {
            control.check();
            return threads;
        }
        int allowance = live.checkpoint(await);
        if (allowance < 0 || (await && allowance == 0)) {
            throw new IllegalStateException("Invalid worker allowance at a solve checkpoint: " + allowance);
        }
        return allowance;
    }

    private void run(Batch batch, int lane, int index, LaneTask task) {
        if (live != null) {
            int priority = live.threadPriority();
            if (Thread.currentThread().getPriority() != priority) Thread.currentThread().setPriority(priority);
        }
        try {
            task.run(lane, index);
        } catch (RuntimeException | Error failure) {
            batch.fail(failure);
            throw failure;
        }
    }

    // A task the coordinator runs itself when the allowance is one worker.
    private boolean performInline(Batch batch, int index, LaneTask task) {
        if (!batch.admit(false)) return false;
        try {
            task.run(0, index);
            return true;
        } catch (RuntimeException | Error failure) {
            batch.fail(failure);
            throw failure;
        } finally {
            batch.leave();
        }
    }

    private synchronized ThreadPoolExecutor controlledPool(int allowance) {
        if (closed) throw new IllegalStateException("Row parallelism is closed");
        if (controlledPool == null) {
            controlledPool = new ThreadPoolExecutor(allowance, allowance, 0L, TimeUnit.MILLISECONDS,
                new LinkedBlockingQueue<>(), task -> {
                    Thread thread = factory.newThread(task);
                    if (thread != null) {
                        synchronized (controlledThreads) {
                            controlledThreads.add(thread);
                        }
                    }
                    return thread;
                });
        } else if (allowance > controlledPool.getMaximumPoolSize()) {
            controlledPool.setMaximumPoolSize(allowance);
            controlledPool.setCorePoolSize(allowance);
        }
        return controlledPool;
    }

    private final class Batch {
        private final AtomicInteger active = new AtomicInteger();
        private volatile Throwable failure;

        boolean admit(boolean ownedWorker) {
            if (failure != null) return false;
            if (live == null) {
                // Ordinary SolveControl callbacks remain on the coordinator, as promised by their existing contract; a worker of an
                // ordinary control never exceeds the fixed allowance, so it needs no count.
                if (!ownedWorker) checkpoint(false);
                return failure == null;
            }
            for (;;) {
                int admitted = active.get();
                int allowance = checkpoint(false);
                if (failure != null || admitted >= allowance) return false;
                if (active.compareAndSet(admitted, admitted + 1)) return true;
            }
        }

        /** A nonblocking probe: no failure, and the allowance covers every worker holding an admission. */
        boolean stillAdmitted() {
            if (failure != null) return false;
            return live == null || checkpoint(false) >= active.get();
        }

        void leave() {
            if (live != null) active.decrementAndGet();
        }

        synchronized void fail(Throwable thrown) {
            if (failure == null) failure = thrown;
        }

        Throwable failure() {
            return failure;
        }

        void checkFailure() {
            Throwable thrown = failure;
            if (thrown != null) throw propagate(thrown);
        }
    }

    private static RuntimeException propagate(Throwable failure) {
        if (failure instanceof RuntimeException runtime) return runtime;
        if (failure instanceof Error error) throw error;
        return new IllegalStateException(failure);
    }

    private void closeControlledPool() {
        ThreadPoolExecutor executor;
        synchronized (this) {
            closed = true;
            executor = controlledPool;
        }
        if (executor == null) return;
        boolean interrupted = Thread.interrupted();
        try {
            executor.shutdownNow();
            while (!executor.isTerminated()) {
                try {
                    executor.awaitTermination(1L, TimeUnit.DAYS);
                } catch (InterruptedException requested) {
                    interrupted = true;
                }
            }
            java.util.List<Thread> made;
            synchronized (controlledThreads) {
                made = java.util.List.copyOf(controlledThreads);
            }
            for (Thread thread : made) {
                while (thread.isAlive()) {
                    try {
                        thread.join();
                    } catch (InterruptedException requested) {
                        interrupted = true;
                    }
                }
            }
        } finally {
            if (interrupted) Thread.currentThread().interrupt();
        }
    }

    @Override
    public void close() {
        if (this.shared != null) this.shared.close();
        else closeControlledPool();
    }
}
