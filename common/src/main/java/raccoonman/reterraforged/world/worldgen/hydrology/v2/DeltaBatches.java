package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import java.util.List;
import java.util.function.IntToDoubleFunction;

/** A round contains at most one mouth per coast group. Keep its order across batches so the first failure still wins. */
final class DeltaBatches {
    private static final long SMALLEST = RiverDeltas.workBytes(0.0);

    @FunctionalInterface
    interface Task {
        void make(DeltaSquares.Planes planes, int index);
    }

    private long room;
    private int sideBySide;

    /** The grant after the copied nodes and the order array, including columns still to be made. */
    private DeltaBatches(long room) {
        this.room = room;
    }

    /** Keep the grant for the largest simultaneous windows. Nodes and the work order live across batches. */
    static DeltaBatches reserve(RiverDeltas.Account account, List<DeltaMouths.Mouth> found, int most, double spacing, long nodes) {
        if (found.isEmpty()) return new DeltaBatches(0L);
        long columns = 0L;
        long[] work = new long[found.size()];
        for (int d = 0; d < work.length; d++) {
            double reach = found.get(d).reach();
            work[d] = RiverDeltas.workBytes(reach);
            nodes += DeltaSea.nodeBytes(spacing, reach);
            columns += RiverDeltas.columnBytes(reach);
        }
        Arrays.sort(work);
        long order = RiverWork.bytes(found.size());
        for (int lanes = most; ; lanes--) {
            long working = 0L;
            for (int k = 0; k < lanes; k++) working += work[work.length - 1 - k];
            long bytes = RiverDeltas.bytes(nodes, columns, working + order);
            if (lanes == 1) account.take(bytes);
            else if (!account.takeIfFree(bytes)) continue;
            return new DeltaBatches(bytes - nodes - order);
        }
    }

    int sideBySide() { return sideBySide; }

    void run(RowParallel rows, int count, IntToDoubleFunction reach, Task task) {
        for (int first = 0; first < count;) {
            // At least the largest window fits even with all output retained. Charge each output
            // before its work starts. Only the allowances of unstarted deltas can pay for more lanes.
            double start = reach.applyAsDouble(first);
            room -= RiverDeltas.columnBytes(start);
            long work = RiverDeltas.workBytes(start);
            int end = first + 1;
            while (end < count && end - first < rows.threads()) {
                double next = reach.applyAsDouble(end);
                long columns = RiverDeltas.columnBytes(next), window = RiverDeltas.workBytes(next);
                if (work + window + columns > room) break;
                work += window;
                room -= columns;
                end++;
            }
            int lanes = end - first;
            // Short reaches all use the same floor size. Let the next free lane keep going
            // while its window and all the outputs of the longer queue still fit.
            if (work == lanes * SMALLEST) {
                while (end < count) {
                    double next = reach.applyAsDouble(end);
                    long columns = RiverDeltas.columnBytes(next);
                    if (RiverDeltas.workBytes(next) != SMALLEST || work + columns > room) break;
                    room -= columns;
                    end++;
                }
            }
            sideBySide = Math.max(sideBySide, lanes);
            build(rows, first, end, lanes, reach, task);
            first = end;
        }
    }

    private static void build(RowParallel rows, int first, int end, int lanes, IntToDoubleFunction reach, Task task) {
        var planes = new DeltaSquares.Planes[lanes];
        Arrays.setAll(planes, lane -> new DeltaSquares.Planes());
        RiverWork.longest(rows, lanes, end - first, i -> (int) Math.ceil(reach.applyAsDouble(first + i)), (lane, i) -> {
            try {
                task.make(planes[lane], first + i);
            } finally {
                planes[lane].release();
            }
        });
        Arrays.fill(planes, null);
    }
}
