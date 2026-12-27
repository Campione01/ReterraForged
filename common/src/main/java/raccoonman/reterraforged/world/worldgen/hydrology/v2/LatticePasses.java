package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import java.util.function.IntPredicate;

import it.unimi.dsi.fastutil.ints.IntArrayList;

/**
 * Passes over a whole solve lattice on the solve's workers. Every pass gives what one loop in ascending order gives, for any number of
 * workers: a piece writes only its own nodes, and lists of nodes are joined in the order of the pieces.
 */
final class LatticePasses {
    private static final int LIST_NODES = 1 << 16;

    private LatticePasses() {}

    /** In ascending node order, a tie keeps the first exit. Only nodes feeding that very exit
     * compete to be the start of its stream. A larger exit discards all earlier contenders. */
    static int[] outlets(SparseIds lake, int size, int[] receiver, float[] area, int[] exit) {
        int[] from = new int[exit.length];
        if (exit.length == 0) return from;
        Arrays.fill(from, -1);
        for (int i = lake.next(0); i < size; i = lake.next(i + 1)) {
            int id = lake.get(i), to = receiver[i];
            if (id < 0 || to < 0 || lake.get(to) == id) continue;
            int best = exit[id];
            if (best < 0 || area[to] > area[best]) {
                exit[id] = to;
                from[id] = i;
            } else if (best == to && area[i] > area[from[id]]) from[id] = i;
        }
        return from;
    }

    /** The indices from 0 to before {@code count} the test accepts, ascending. The test runs on workers and only reads. */
    static int[] matching(int count, RowParallel workers, IntPredicate test) {
        var parts = new IntArrayList[Math.ceilDiv(count, LIST_NODES)];
        workers.forTasks(parts.length, part -> {
            var found = new IntArrayList();
            int from = part * LIST_NODES, to = from + Math.min(LIST_NODES, count - from);
            for (int i = from; i < to; i++) if (test.test(i)) found.add(i);
            parts[part] = found;
        });
        int size = 0;
        for (var part : parts) size += part.size();
        int[] all = new int[size];
        int at = 0;
        for (var part : parts) {
            part.getElements(0, all, at, part.size());
            at += part.size();
        }
        return all;
    }

    /** Gives every node the value and returns the column. */
    static int[] fill(int[] nodes, Lattice lattice, int value, RowParallel workers) {
        workers.forRows(lattice.height, (from, to) -> Arrays.fill(nodes, from * lattice.width, to * lattice.width, value));
        return nodes;
    }
}
