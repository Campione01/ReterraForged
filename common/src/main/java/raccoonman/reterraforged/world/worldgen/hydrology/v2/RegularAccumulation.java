package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicIntegerArray;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Reason;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Refusal;

/**
 * Stable Kahn accumulation. Each bucket owns whole outlet trees. Projecting the original FIFO onto any union of such trees
 * commutes with both dequeue and release: no donor can ever append work to a different bucket.
 */
final class RegularAccumulation {
    private static final int BUCKETS = 64;
    private static final int UNKNOWN = Integer.MIN_VALUE;

    /** Lease for the scratch of the flood round or of the accumulation after it, whichever is larger. */
    static long scratchBytes(int workers) {
        int bands = RegularFlow.bands(workers);
        long buckets = 1024L + AdaptiveLeaves.arrayBytes(4L * bands * BUCKETS) + AdaptiveLeaves.arrayBytes(8L * BUCKETS)
            + 3L * AdaptiveLeaves.arrayBytes(4L * (bands + 1)) + AdaptiveLeaves.arrayBytes(4L * (BUCKETS + 1))
            + 2L * AdaptiveLeaves.arrayBytes(8L * BUCKETS) + (workers + 2L) * AdaptiveLeaves.arrayBytes(4L * BUCKETS);
        return Math.max(buckets, RegularFloodUpdate.scratchBytes(workers));
    }

    private final RegularFlow f;
    private final RowParallel rows;
    private final RegularPoll poll;
    private final int bands;
    // The flood has returned the work columns of a strip when it hands the strip over, and port publication has not begun.
    private final int[] left, roots, queue, sources, recv;
    /** Per strip: its first node, and the end of the list of receivers outside it. */
    private final int[] strips, crossings;
    /** Per strip and bucket: the end of its sources, which each strip keeps in the order of the buckets. */
    private final int[] seeds;
    private final AtomicIntegerArray sizes = new AtomicIntegerArray(BUCKETS);
    private final int[] offsets = new int[BUCKETS + 1];
    // The runoff is one sum in ordinal order. The strips below the turn are in it. A strip that is being added holds the
    // turn at its complement.
    private final AtomicIntegerArray loaded;
    private final AtomicInteger turn = new AtomicInteger();
    private double runoff;

    /** Accumulates area and discharge in {@link #run}, after {@link #settled} for every strip of the flow. */
    RegularAccumulation(RegularFlow flow, RowParallel rows) {
        f = flow;
        this.rows = rows;
        poll = new RegularPoll(f.mesh.grid.control);
        strips = f.strips;
        bands = strips.length - 1;
        loaded = new AtomicIntegerArray(bands);
        recv = f.recv;
        roots = f.basin;
        left = f.selected;
        queue = f.portNodes;
        sources = f.order;
        crossings = new int[bands];
        seeds = new int[bands * BUCKETS];
    }

    private static int bucket(int id) { return (id * 0x9e3779b9) >>> 26; }

    /** The receivers, areas and supplies of the strip are final. Once per strip, any worker. */
    void settled(int strip) {
        supply(strip);
        local(strip);
    }

    void run() {
        f.forTasks(rows, bands, this::group);
        for (int b = 0; b < BUCKETS; b++) offsets[b + 1] = offsets[b] + sizes.get(b);
        // A few buckets hold the great catchments. Start with them.
        int[] largest = new int[BUCKETS];
        for (int b = 0; b < BUCKETS; b++) {
            int slot = b;
            for (; slot > 0 && sizes.get(largest[slot - 1]) < sizes.get(b); slot--) largest[slot] = largest[slot - 1];
            largest[slot] = b;
        }
        long[] exported = new long[BUCKETS];
        double[] discharge = new double[BUCKETS];
        f.forTasks(rows, BUCKETS, task -> trees(largest[task], exported, discharge));
        long columns = 0;
        double sum = 0;
        for (int b = 0; b < BUCKETS; b++) {
            columns += exported[b];
            sum += discharge[b];
        }
        f.checkDischarge(runoff, columns, sum);
    }

    // Adds every strip whose turn has come, whoever loaded it. A strip that has to wait is left to the one before it.
    private void supply(int strip) {
        loaded.set(strip, 1);
        for (int b; (b = turn.get()) >= 0 && b < bands && loaded.get(b) != 0 && turn.compareAndSet(b, ~b); turn.set(b + 1)) {
            double sum = runoff;
            for (int i = strips[b], end = strips[b + 1]; i < end; i++) {
                if ((i & 16383) == 0) poll.check();
                sum += f.weight[i];
            }
            runoff = sum;
        }
    }

    // The strict (spill, rank) descent proved in the flood permits path
    // compression within each strip. Negative labels refer to first exits.
    private void local(int strip) {
        int begin = strips[strip], end = strips[strip + 1], visits = 0;
        for (int i = begin; i < end; i++) {
            if ((i & 1023) == 0) poll.check();
            roots[i] = UNKNOWN;
            left[i] = 0;
        }
        int cut = begin;
        for (int i = begin; i < end; i++) {
            if ((visits++ & 1023) == 0) poll.check();
            int j = recv[i];
            if (j < 0) roots[i] = f.mesh.anchor(i);
            else if (j < begin || j >= end) queue[cut++] = j;
            else left[j]++;
            if (roots[i] != UNKNOWN) continue;
            int q = i;
            while (q >= begin && q < end && roots[q] == UNKNOWN && recv[q] >= 0) {
                if ((visits++ & 1023) == 0) poll.check();
                q = recv[q];
            }
            int root = q < begin || q >= end ? ~q : roots[q] != UNKNOWN ? roots[q] : f.mesh.anchor(q);
            for (int p = i; p != q; p = recv[p]) {
                if ((visits++ & 1023) == 0) poll.check();
                roots[p] = root;
            }
        }
        crossings[strip] = cut;
    }

    // The outlet of node i. Strips follow shared exits side by side and shorten them as they go: whoever reads such a
    // label finds the next exit or the outlet itself, and both lead to the same outlet.
    private int outlet(int i) {
        int found, visits = 0;
        for (int j = i; (found = roots[j]) < 0; j = ~found) {
            if ((++visits & 1023) == 0) poll.check();
        }
        for (int p = i; ; ) {
            int next = roots[p];
            if (next >= 0) return found;
            roots[p] = found;
            p = ~next;
        }
    }

    private void group(int strip) {
        int begin = strips[strip], end = strips[strip + 1], row = strip * BUCKETS;
        // A receiver outside a strip lies in one of the two beside it.
        for (int near = Math.max(0, strip - 1); near <= Math.min(bands - 1, strip + 1); near++) {
            if (near == strip) continue;
            for (int k = strips[near]; k < crossings[near]; k++) {
                if ((k & 1023) == 0) poll.check();
                int j = queue[k];
                if (j >= begin && j < end) left[j]++;
            }
        }
        int[] nodes = new int[BUCKETS];
        for (int i = begin; i < end; i++) {
            if ((i & 1023) == 0) poll.check();
            int root = roots[i];
            if (root < 0) roots[i] = root = outlet(i);
            int b = bucket(root);
            nodes[b]++;
            if (left[i] == 0) seeds[row + b]++;
        }
        for (int b = 0, at = begin; b < BUCKETS; b++) {
            sizes.addAndGet(b, nodes[b]);
            int count = seeds[row + b];
            seeds[row + b] = at;
            at += count;
        }
        for (int i = begin; i < end; i++) {
            if ((i & 4095) == 0) poll.check();
            if (left[i] == 0) sources[seeds[row + bucket(roots[i])]++] = i;
        }
    }

    private void trees(int b, long[] exported, double[] discharge) {
        int tail = offsets[b], dequeued = 0;
        for (int strip = 0; strip < bands; strip++) {
            int from = b == 0 ? strips[strip] : seeds[strip * BUCKETS + b - 1], count = seeds[strip * BUCKETS + b] - from;
            System.arraycopy(sources, from, queue, tail, count);
            tail += count;
        }
        long columns = 0;
        double sum = 0;
        for (int p = offsets[b]; p < tail; p++) {
            if ((dequeued++ & 1023) == 0) poll.check();
            int i = queue[p], j = recv[i];
            if (j < 0) {
                columns += f.area[i];
                sum += f.weight[i];
                continue;
            }
            f.area[j] += f.area[i];
            f.weight[j] += f.weight[i];
            if (--left[j] == 0) queue[tail++] = j;
        }
        if (tail != offsets[b + 1]) throw new Refusal(Reason.NO_LEGAL_ROUTE, "cyclic regular flow");
        exported[b] = columns;
        discharge[b] = sum;
    }
}
