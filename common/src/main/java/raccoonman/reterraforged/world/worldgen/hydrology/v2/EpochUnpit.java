package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.concurrent.CancellationException;

/** Flood disjoint components after joining the lower-neighbour graphs across band seams. */
final class EpochUnpit {
    private static final boolean METRICS = Boolean.getBoolean("rtf.fluvial.memoryMetrics");

    static int split(int size, int part, int parts) {
        return (int) ((long) size * part / parts);
    }

    // Positive entries count the remaining strictly lower neighbours.
    // Zero is an active cell known to have no descending route to base.
    private static final byte WALL = -1, BASE = -2, PIT = -3, RIM = -4, DONE = -5, RAISED = -6;
    private final ErosionState st;
    private final int w, rows, bands;
    private final float[] z;
    private final int[] off, queue;
    private final byte[] state;
    private final int[][] pits;
    private final int[] seams;

    private final RowParallel workers;
    private final Thread coordinator = Thread.currentThread();
    private final SolveControl control;

    private EpochUnpit(ErosionState st, LakeEvolution lakes, RowParallel workers) {
        this.st = st;
        this.workers = workers;
        control = st.epochWriteMask == null ? SolveControl.NONE : st.epochWriteMask.epochControl();
        Lattice grid = st.lattice;
        w = grid.width;
        rows = grid.height;
        off = grid.offset;
        z = st.z;
        queue = lakes.scratchNodes();
        state = lakes.scratchMarks();
        // The root directory fits the original int[rows] scan even for
        // eight-byte references. Fixed bands make cutoffs worker-independent.
        bands = Math.min(rows / 4, 16);
        pits = new int[bands][];
        seams = lakes.scratchLengths();
        java.util.Arrays.fill(seams, 0, bands, 0);
    }

    static long attempt(ErosionState st, boolean[] touched, LakeEvolution lakes, RowParallel workers) {
        // Leave room for the fixed holder as well as the root directory
        // within the old row-count allocation, including before the first pit.
        if (st.lattice.height < 64) {
            if (METRICS) System.err.println("RTF_UNPIT_FALLBACK reason=height n=" + st.z.length
                + " rows=" + st.lattice.height + " minRows=64");
            return -1;
        }
        EpochUnpit run = new EpochUnpit(st, lakes, workers);
        try {
            workers.forTasks(run.bands, run::classify);
            int roots = 0;
            for (int b = 0; b < run.bands; b++) {
                if (run.seams[b] < 0) {
                    if (METRICS) run.reportBandFailure(b);
                    return -1;
                }
                if (run.pits[b] != null) roots += run.pits[b].length;
            }
            if (roots == 0) {
                if (METRICS) System.err.println("RTF_UNPIT_SUCCESS n=" + run.z.length
                    + " roots=0 groups=0 cells=0 largest=0 tasks=0 raised=0");
                return 0;
            }
            run.stitch();
            // Fixed epochs never have a separate footprint. Only the
            // coordinator's final application can change solver state.
            return run.fill(roots, touched, null, lakes);
        } finally {
            java.util.Arrays.fill(run.state, (byte) 0);
        }
    }

    private int first(int band) {
        return split(rows, band, bands) * w;
    }

    // Use contiguous work positions, including across disjoint slices.
    // Node IDs, heap size and the number of distinct pits can all skip a poll.
    private void poll(long position) {
        if ((position & 0xffff) != 0) return;
        Thread caller = Thread.currentThread();
        if (caller.isInterrupted()) throw new CancellationException("Epoch flood interrupted");
        if (control instanceof LiveSolveControl live) live.checkpoint(false);
        else if (caller == coordinator) control.check();
    }

    // Report just the first rejected band after the barrier. A spare scratch
    // slot holds its terrain index or the negative count of saved roots.
    private void reportBandFailure(int band) {
        int value = seams[bands + band];
        if (value >= 0) {
            System.err.println("RTF_UNPIT_FALLBACK reason=terrain n=" + z.length + " band=" + band
                + " node=" + value + " z=" + z[value] + " wall=" + st.wall(value));
        } else {
            int cells = first(band + 1) - first(band);
            System.err.println("RTF_UNPIT_FALLBACK reason=roots n=" + z.length + " band=" + band
                + " cells=" + cells + " roots=" + -value + " required=" + AdaptiveLeaves.arrayBytes(-4L * value)
                + " room=" + cells / 4L);
        }
    }

    // The lower-neighbour graph is acyclic. Remove a cell only when all
    // its descending edges lead to cells already removed. Cross-band
    // neighbours count as support until the coordinator processes the seam.
    private void classify(int band) {
        int from = first(band), to = first(band + 1), tail = from;
        for (int i = from; i < to; i++) {
            poll(i);
            float h = z[i];
            if (!Float.isFinite(h) || (st.wall(i) && h != Float.MAX_VALUE)) {
                if (METRICS) seams[bands + band] = i;
                seams[band] = -1;
                return;
            }
            if (!st.active(i)) {
                state[i] = st.wall(i) ? WALL : BASE;
                continue;
            }
            // ErosionState guarantees that every active node is interior.
            // A wall is at Float.MAX_VALUE and cannot be a lower neighbour.
            int count = 0;
            for (int k = 0; k < 8; k++) count += z[i + off[k]] < h ? 1 : 0;
            state[i] = (byte) count;
            if (count == 0) queue[tail++] = i;
        }
        if (tail == from) return;
        // A pit was found, so the original path would allocate byte[n].
        // The borrowed marks replace it. Allow at most 1/4 for saved roots.
        if (AdaptiveLeaves.arrayBytes(4L * (tail - from)) > (to - from) / 4L) {
            if (METRICS) seams[bands + band] = from - tail;
            seams[band] = -1;
            return;
        }
        pits[band] = java.util.Arrays.copyOfRange(queue, from, tail);
        int sent = from;
        for (int head = from; head < tail; head++) {
            poll(head);
            int c = queue[head];
            // Reuse only the consumed prefix. Negative encodes north.
            if (c < from + w) queue[sent++] = ~c;
            else if (c >= to - w) queue[sent++] = c;
            for (int k = 0; k < 8; k++) {
                int j = c + off[k];
                if (j >= from && j < to && state[j] > 0 && z[j] > z[c] && --state[j] == 0)
                    queue[tail++] = j;
            }
        }
        seams[band] = sent - from;
    }

    private void stitch() {
        int edges = 0;
        for (int b = 0; b < bands; b++) {
            if (seams[b] == 0) continue;
            System.arraycopy(queue, first(b), queue, edges, seams[b]);
            edges += seams[b];
        }
        // One event per locally removed seam cell. Each additional cell
        // enters the queue at most once, so the lattice-sized buffer suffices.
        int tail = edges;
        for (int q = 0; q < edges; q++) {
            poll(q);
            int code = queue[q], c = code < 0 ? ~code : code;
            int mid = code < 0 ? c - w : c + w;
            for (int j = mid - 1; j <= mid + 1; j++)
                if (state[j] > 0 && z[j] > z[c] && --state[j] == 0) queue[tail++] = j;
        }
        for (int q = edges; q < tail; q++) {
            poll(q);
            int c = queue[q];
            for (int k = 0; k < 8; k++) {
                int j = c + off[k];
                if (state[j] > 0 && z[j] > z[c] && --state[j] == 0) queue[tail++] = j;
            }
        }
    }

    // Each removed cell connects to a pit through removed cells. Include
    // the kept rim in each component, merging any that share a rim seed.
    // There are no rim-to-rim edges in the original flood.
    private int component(int root, int start, boolean[] footprint) {
        int tail = start;
        state[root] = PIT;
        queue[tail++] = root;
        for (int q = start; q < tail; q++) {
            poll(q);
            int c = queue[q], x = c % w;
            boolean rim = state[c] == RIM;
            if (!rim && footprint != null) footprint[c] = true;
            for (int k = 0; k < 8; k++) {
                int j = c + off[k], xx = x + Lattice.DX[k];
                if (j < 0 || j >= z.length || xx < 0 || xx >= w) continue;
                byte s = state[j];
                if (s == 0) state[j] = PIT;
                else if (!rim && (s > 0 || s == BASE)) state[j] = RIM;
                else continue;
                queue[tail++] = j;
            }
        }
        return tail;
    }

    private long fill(int roots, boolean[] touched, boolean[] footprint, LakeEvolution lakes) {
        // start and raised have at most roots+1 entries apiece.
        long room = z.length - z.length / 4L;
        long required = 2L * AdaptiveLeaves.arrayBytes(4L * (roots + 1L));
        if (required > room) {
            if (METRICS) System.err.println("RTF_UNPIT_FALLBACK reason=workspace n=" + z.length
                + " roots=" + roots + " required=" + required + " room=" + room);
            return -1;
        }
        int[] start = new int[roots + 1];
        int groups = 0, end = 0, visited = 0;
        for (int[] band : pits) {
            if (band == null) continue;
            for (int root : band) {
                poll(visited++);
                if (state[root] != 0) continue;
                end = component(root, end, footprint);
                start[++groups] = end;
            }
        }
        int tasks = Math.min(groups, bands);
        // Each group owns the same disjoint slice in both borrowed columns.
        int[] raised = new int[groups];
        float[] next = lakes.scratchHeights();
        RowParallel.RowTask work = (lo, hi) -> {
            for (int g = lo; g < hi; g++)
                raised[g] = flood(start[g], start[g + 1], next);
        };
        if (groups == 1) work.run(0, 1);
        else workers.forTasks(tasks, b -> work.run(split(raised.length, b, tasks), split(raised.length, b + 1, tasks)));

        // BitSet pages in EpochWriteMask are shared. Admit each write on
        // the coordinator, then apply the original per-node arithmetic.
        long total = 0;
        float[] alluvium = st.alluvium;
        for (int g = 0; g < groups; g++) {
            poll(g);
            int limit = start[g + 1];
            for (int q = limit - raised[g]; q < limit; q++, total++) {
                poll(total);
                int j = queue[q];
                float before = z[j];
                st.admitDrainageWrite(j);
                z[j] = next[q];
                if (alluvium != null && (st.flags[j] & NodeFlags.LAKE) == 0)
                    alluvium[j] += (float) ((double) z[j] - before);
                touched[j] = true;
            }
        }
        if (METRICS) {
            int largest = 0;
            for (int g = 0; g < groups; g++) largest = Math.max(largest, start[g + 1] - start[g]);
            System.err.println("RTF_UNPIT_SUCCESS n=" + z.length + " roots=" + roots
                + " groups=" + groups + " cells=" + end + " largest=" + largest + " tasks=" + tasks
                + " raised=" + total);
        }
        return total;
    }

    // The live heap grows from the start of this component's borrowed
    // (node, height) slice. Final edits grow from the other end, only on
    // pop. Every node is enqueued at most once, so the ranges cannot meet
    // while another push is possible. No-rim components get no edits.
    private int flood(int from, int to, float[] key) {
        int size = 0;
        for (int q = from; q < to; q++) {
            poll(q);
            int c = queue[q];
            // Each read can add just one seed, in the consumed prefix.
            if (state[c] == RIM) push(key, from, size++, c, z[c]);
        }
        // Count pops, not heap size or raised nodes. Offset by the slice
        // start so that many tiny groups do not each trigger a callback.
        int put = to, popped = from;
        while (size > 0) {
            poll(popped++);
            int c = queue[from], x = c % w;
            float zc = key[from];
            pop(key, from, --size);
            if (state[c] == RAISED) {
                queue[--put] = c;
                key[put] = zc;
            }
            for (int k = 0; k < 8; k++) {
                int j = c + off[k], xx = x + Lattice.DX[k];
                if (j < 0 || j >= z.length || xx < 0 || xx >= w || state[j] != PIT) continue;
                float h = z[j];
                if (!(h > zc)) {
                    state[j] = RAISED;
                    h = Math.nextUp(zc);
                } else {
                    state[j] = DONE;
                }
                push(key, from, size++, j, h);
            }
        }
        return to - put;
    }

    // Preserve NodeHeap's numeric comparison, including ties at signed zero.
    private static boolean less(float a, int i, float b, int j) {
        return a < b || (a == b && i < j);
    }

    private void push(float[] key, int from, int size, int node, float h) {
        int q = from + size;
        while (q > from) {
            int parent = from + ((q - from - 1) >>> 1);
            if (!less(h, node, key[parent], queue[parent])) break;
            queue[q] = queue[parent];
            key[q] = key[parent];
            q = parent;
        }
        queue[q] = node;
        key[q] = h;
    }

    private void pop(float[] key, int from, int remaining) {
        if (remaining == 0) return;
        int end = from + remaining, q = from;
        int node = queue[end];
        float h = key[end];
        while (q - from < (remaining >>> 1)) {
            int child = q + (q - from) + 1;
            if (child + 1 < end && less(key[child + 1], queue[child + 1], key[child], queue[child])) child++;
            if (!less(key[child], queue[child], h, node)) break;
            queue[q] = queue[child];
            key[q] = key[child];
            q = child;
        }
        queue[q] = node;
        key[q] = h;
    }
}
