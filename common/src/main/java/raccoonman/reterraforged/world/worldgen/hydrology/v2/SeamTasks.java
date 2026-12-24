package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.function.IntConsumer;

/** One dispatch of numbered tasks that ends as it would with a single worker, whatever the number of workers. */
final class SeamTasks {
    /** No task from here on is needed: the count, or the lowest task that failed. */
    private volatile int end;
    private Throwable failure;

    private SeamTasks(int count) {
        end = count;
    }

    /**
     * Coordinator only. Runs work(0) to work(count - 1) on the pool, each at most once and in any order. Then the calling
     * thread runs merge(0), merge(1) and so on. If tasks failed, the merges stop before the lowest failed task and its
     * failure is thrown.
     */
    static void run(RowParallel pool, int count, IntConsumer work, IntConsumer merge) {
        run(pool, pool.threads(), count, work, merge);
    }

    /** The same with at most {@code lanes} of the workers at once. */
    static void run(RowParallel pool, int lanes, int count, IntConsumer work, IntConsumer merge) {
        var tasks = new SeamTasks(count);
        int wave = lanes < pool.threads() ? lanes : count;
        for (int from = 0; from < count; from += wave) {
            int first = from;
            pool.forTasks(Math.min(wave, count - from), i -> tasks.run(first + i, work));
        }
        Throwable failure = tasks.failure();
        for (int i = 0; i < tasks.end; i++) merge.accept(i);
        if (failure instanceof Error error) throw error;
        if (failure != null) throw (RuntimeException) failure;
    }

    private void run(int task, IntConsumer work) {
        if (task > end) return;
        try {
            work.accept(task);
        } catch (RuntimeException | Error thrown) {
            fail(task, thrown);
        }
    }

    private synchronized void fail(int task, Throwable thrown) {
        if (task >= end) return;
        end = task;
        failure = thrown;
    }

    private synchronized Throwable failure() {
        return failure;
    }
}
