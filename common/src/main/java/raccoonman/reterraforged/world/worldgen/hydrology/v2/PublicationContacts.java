package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.function.IntUnaryOperator;
import java.util.function.LongToIntFunction;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockCompositionAssembly.Lease;

/** A hybrid proposal may move a contact around a bend, but cannot split an existing
 * wet component. Only columns of the tree under consideration can supply a detour. */
final class PublicationContacts implements AutoCloseable {
    private static final String PART = "profile-contacts";
    private final Lease lease;
    private final long[] keys;
    private final int[] next, before, level, bed;
    private final LongToIntFunction find;
    private final SolveControl control;
    // Zero excludes a row, roots hold negative sizes, links are one-based.
    private int[] parent;

    PublicationContacts(Lease lease, long[] keys, int[] next, int[] before, int[] level, int[] bed,
                        LongToIntFunction find, SolveControl control) {
        this.lease = lease;
        this.keys = keys;
        this.next = next;
        this.before = before;
        this.level = level;
        this.bed = bed;
        this.find = find;
        this.control = control;
        long bytes = bytes(keys.length);
        lease.reserveRequired(PART, bytes);
        try {
            parent = new int[keys.length];
            lease.allocated(PART, bytes);
        } catch (RuntimeException | Error failure) {
            lease.releaseReserved(PART, bytes);
            throw failure;
        }
    }

    private static long bytes(int rows) { return 96L + Lease.array(4L * rows); }

    @Override public void close() {
        if (parent == null) return;
        parent = null;
        lease.retire(PART, bytes(keys.length));
    }

    boolean preserves(int first, IntUnaryOperator water) {
        try {
            reset(first, -1);
            boolean preserved = preservesEdges(first, water);
            reset(first, 0);
            return preserved;
        } catch (RuntimeException | Error failure) {
            // An exception ends the entire resolve pass. No later tree needs this workspace.
            close();
            throw failure;
        }
    }

    private void reset(int first, int value) {
        int count = 0;
        for (int i = first; i >= 0; i = next[i]) {
            if ((count++ & 8191) == 0) control.check();
            parent[i] = value;
        }
    }

    private boolean preservesEdges(int first, IntUnaryOperator water) {
        // First form the complete proposed graph. A missing edge may have a path
        // through rows visited later, including newly established contacts.
        boolean lost = false;
        int count = 0;
        for (int i = first; i >= 0; i = next[i]) {
            if ((count++ & 8191) == 0) control.check();
            int top = water.applyAsInt(i);
            for (int side = 0; side < 2; side++) {
                int j = adjacent(i, side);
                if (j < 0 || parent[j] == 0) continue;
                if (overlap(bed[i], top, bed[j], water.applyAsInt(j))) join(i, j);
                else if (overlap(before[i], level[i], before[j], level[j])) lost = true;
            }
        }
        if (!lost) return true;
        // Each old edge must lie within one new component. Old falls impose no edge.
        count = 0;
        for (int i = first; i >= 0; i = next[i]) {
            if ((count++ & 8191) == 0) control.check();
            for (int side = 0; side < 2; side++) {
                int j = adjacent(i, side);
                if (j >= 0 && parent[j] != 0 && overlap(before[i], level[i], before[j], level[j])
                        && root(i) != root(j)) {
                    if (Boolean.getBoolean("rtf.fluvial.publicationMetrics")) {
                        System.err.println("RTF_CONTACT split x=" + BlockWindow.x(keys[i]) + " z=" + BlockWindow.z(keys[i])
                            + " nx=" + BlockWindow.x(keys[j]) + " nz=" + BlockWindow.z(keys[j])
                            + " before=" + level[i] + "/" + level[j]
                            + " after=" + water.applyAsInt(i) + "/" + water.applyAsInt(j));
                    }
                    return false;
                }
            }
        }
        return true;
    }

    private int adjacent(int i, int side) {
        int x = BlockWindow.x(keys[i]), z = BlockWindow.z(keys[i]);
        if (side == 0) return x == Integer.MAX_VALUE ? -1 : find.applyAsInt(BlockWindow.key(x + 1, z));
        return z == Integer.MAX_VALUE ? -1 : find.applyAsInt(BlockWindow.key(x, z + 1));
    }

    private static boolean overlap(int bedA, int waterA, int bedB, int waterB) {
        return Math.max(bedA, bedB) < Math.min(waterA, waterB);
    }

    private int root(int i) {
        while (parent[i] > 0) {
            int p = parent[i] - 1;
            if (parent[p] > 0) parent[i] = parent[p];
            i = parent[i] - 1;
        }
        return i;
    }

    private void join(int a, int b) {
        a = root(a);
        b = root(b);
        if (a == b) return;
        if (parent[a] > parent[b]) {
            int swap = a;
            a = b;
            b = swap;
        }
        parent[a] += parent[b];
        parent[b] = a + 1;
    }
}
