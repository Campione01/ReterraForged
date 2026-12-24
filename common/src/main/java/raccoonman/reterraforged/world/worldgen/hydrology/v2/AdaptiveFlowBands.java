package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/** The solver owns admission and checkpoints. Workers only write disjoint ranges or documented atomic indices. */
final class AdaptiveFlowBands {
    static final int SIZE = 512;

    @FunctionalInterface interface Range { void run(int band, int from, int to); }
    @FunctionalInterface interface Node { void run(int slot, int node); }

    private final AdaptiveFlowIndex index;
    private final RowParallel rows;
    private final SolveControl control;
    AdaptiveFlowBands(AdaptiveFlowIndex index, RowParallel rows, SolveControl control) {
        this.index = index;
        this.rows = rows;
        this.control = control;
    }

    static int count(int length) { return Math.ceilDiv(length, SIZE); }
    boolean parallel(int length) { return rows != null && rows.threads() > 1 && length > SIZE; }

    void nodes(Node action) {
        ranges(0, index.size, (band, from, to) -> {
            int node = index.node(from);
            for (int slot = from; slot < to; slot++, node = index.next(node)) action.run(slot, node);
        });
    }

    void ranges(int start, int end, Range action) {
        int length = end - start, count = count(length);
        if (!parallel(length)) {
            for (int band = 0; band < count; band++) {
                control.check();
                int from = start + band * SIZE;
                action.run(band, from, from + Math.min(SIZE, end - from));
            }
            return;
        }
        var failures = new Failures();
        rows.forTasks(count, band -> {
            if (band > failures.first) return;
            int from = start + band * SIZE;
            try {
                action.run(band, from, from + Math.min(SIZE, end - from));
            } catch (RuntimeException error) {
                failures.record(band, error);
            }
        });
        if (failures.error != null) throw failures.error;
    }

    private static final class Failures {
        volatile int first = Integer.MAX_VALUE;
        RuntimeException error;

        synchronized void record(int band, RuntimeException cause) {
            if (band < first) {
                error = cause;
                first = band;
            }
        }
    }
}
