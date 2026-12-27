package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.concurrent.atomic.AtomicReference;
import java.util.function.IntUnaryOperator;

import it.unimi.dsi.fastutil.longs.LongArrays;

/** The schedule may change, but results and failures belong to the original order. */
public final class RiverWork {
    private RiverWork() {}

    private record Failure(int index, Throwable cause) {}

    /** A batch with independent destinations and no ordering array. */
    public static void rows(RowParallel workers, int height, RowParallel.RowTask work) {
        var failures = new AtomicReference<Failure>();
        workers.forRows(height, (from, to) -> {
            try {
                work.run(from, to);
            } catch (RuntimeException | Error error) {
                record(failures, from, error);
            }
        });
        finish(failures.get());
    }

    static long bytes(int tasks) {
        return AdaptiveLeaves.arrayBytes(8L * tasks) + 128;
    }

    /** For a single remaining river the coordinator can still divide its independent station work. */
    static void stations(RowParallel workers, int count, RowParallel.RowTask task) {
        if (workers == null) {
            task.run(0, count);
            return;
        }
        int parts = Math.min(workers.threads(), count);
        longest(workers, parts, parts, i -> 1, (lane, i) ->
            task.run((int) ((long) i * count / parts), (int) ((long) (i + 1) * count / parts)));
    }

    /** A task number is its place in the input, even when a longer task starts first. */
    static void longest(RowParallel workers, int lanes, int tasks, IntUnaryOperator cost, RowParallel.LaneTask work) {
        long[] order = new long[tasks];
        for (int i = 0; i < tasks; i++) order[i] = (long) -cost.applyAsInt(i) << 32 | i;
        LongArrays.quickSort(order);
        var failures = new AtomicReference<Failure>();
        workers.forLanes(lanes, tasks, (lane, rank) -> {
            int i = (int) order[rank];
            try {
                work.run(lane, i);
            } catch (RuntimeException | Error error) {
                record(failures, i, error);
            }
        });
        finish(failures.get());
    }

    private static void record(AtomicReference<Failure> failures, int index, Throwable error) {
        failures.accumulateAndGet(new Failure(index, error), (old, next) -> old == null || next.index < old.index ? next : old);
    }

    private static void finish(Failure first) {
        if (first == null) return;
        if (first.cause instanceof Error error) throw error;
        throw (RuntimeException) first.cause;
    }
}
