package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicIntegerArray;

/**
 * Raises the closed depressions of a fixed epoch to their spill. The cells without a descending route to base are found and
 * joined into components in bands of rows, and every component is flooded by itself.
 */
final class EpochUnpit {
    private static final boolean METRICS = Boolean.getBoolean("rtf.fluvial.memoryMetrics");

    static int split(int size, int part, int parts) {
        return (int) ((long) size * part / parts);
    }

    // Positive entries count the remaining strictly lower neighbours.
    // Zero is an active cell known to have no descending route to base.
    private static final byte WALL = -1, BASE = -2, PIT = -3, RIM = -4, SETTLED = -5;
    private static final int MOST_BANDS = 64, BAND_ROWS = 16;
    private static final int TASK_CELLS = 8192;
    // Whether a band is free, with a worker, or with one that has to look at it once more.
    private static final int FREE = 0, TAKEN = 1, CALLED = 2;
    // The lists of components may take half a byte per node. The original flood would allocate a whole one.
    private static final int COMPONENT_BYTES = 40;

    /** One band of rows. Its lists lie in its own part of the borrowed columns. */
    private static final class Band {
        /** Pits, and all cells without a route to base that the band knows. */
        int roots, closed;
        /** Closed cells in the first and in the last row, and how many of the bands beyond this one has read. */
        int north, south, aboveRead, belowRead;
        /** Ends of the components in the cell list of the band, their number, and the number of the first one in all bands. */
        int[] ends = {};
        int components, base;
        int cells;
        boolean refused;
        /** Why the band is refused: its first unusable node, or -1 for too many pits. */
        int node;
    }

    private final ErosionState st;
    private final int w, rows;
    private final float[] z, key;
    private final int[] off, queue, cells;
    private final byte[] state;
    private final Band[] bands;
    private final AtomicIntegerArray turn;
    // The closed cells in the first and in the last row of each band that the bands beyond may read.
    private final AtomicIntegerArray sent;
    private final RowParallel workers;
    private final Thread coordinator = Thread.currentThread();
    private final SolveControl control;

    // The components of the bands, then the rim cells that only a cell beyond a seam met. Ranges of the cell lists.
    private int[] start, end, parent;
    private int parts;
    // The parts of every group of joined components, and where its slice of the borrowed columns begins.
    private int[] member, memberStart, slice;
    private int groups;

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
        cells = lakes.scratchIds();
        key = lakes.scratchHeights();
        state = lakes.scratchMarks();
        // Fixed bands make cutoffs worker-independent.
        bands = new Band[Math.min(rows / BAND_ROWS, MOST_BANDS)];
        for (int b = 0; b < bands.length; b++) bands[b] = new Band();
        turn = new AtomicIntegerArray(bands.length);
        sent = new AtomicIntegerArray(2 * bands.length);
    }

    /** Coordinator only. Returns the number of raised cells, or -1 when nothing was done and the original flood has to run. */
    static long attempt(ErosionState st, boolean[] touched, LakeEvolution lakes, RowParallel workers) {
        if (st.lattice.height < 64) {
            if (METRICS) System.err.println("RTF_UNPIT_FALLBACK reason=height n=" + st.z.length
                + " rows=" + st.lattice.height + " minRows=64");
            return -1;
        }
        EpochUnpit run = new EpochUnpit(st, lakes, workers);
        try {
            workers.forTasks(run.bands.length, run::classify);
            int roots = 0;
            for (int b = 0; b < run.bands.length; b++) {
                if (run.bands[b].refused) {
                    if (METRICS) run.reportBandFailure(b);
                    return -1;
                }
                roots += run.bands[b].roots;
            }
            if (roots == 0) {
                if (METRICS) System.err.println("RTF_UNPIT_SUCCESS n=" + run.z.length
                    + " roots=0 groups=0 cells=0 largest=0 tasks=0 raised=0");
                return 0;
            }
            run.exchange();
            workers.forTasks(run.bands.length, run::gather);
            if (!run.join()) {
                if (METRICS) DiagnosticLine.print("RTF_UNPIT_FALLBACK reason=workspace n=", run.z.length, " roots=", roots,
                    " components=", run.parts);
                return -1;
            }
            // Fixed epochs never have a separate footprint. Only the
            // coordinator's final application can change solver state.
            return run.fill(roots, touched);
        } finally {
            Arrays.fill(run.state, (byte) 0);
        }
    }

    private int first(int band) {
        return split(rows, band, bands.length) * w;
    }

    private void poll(int position) {
        if ((position & 4095) != 0) return;
        Thread caller = Thread.currentThread();
        if (caller.isInterrupted()) throw new CancellationException("Epoch flood interrupted");
        if (control instanceof LiveSolveControl live) live.checkpoint(false);
        else if (caller == coordinator) control.check();
    }

    // Report just the first rejected band after the barrier.
    private void reportBandFailure(int band) {
        int node = bands[band].node, roots = bands[band].roots;
        if (node >= 0) {
            System.err.println("RTF_UNPIT_FALLBACK reason=terrain n=" + z.length + " band=" + band
                + " node=" + node + " z=" + z[node] + " wall=" + st.wall(node));
        } else {
            int size = first(band + 1) - first(band);
            System.err.println("RTF_UNPIT_FALLBACK reason=roots n=" + z.length + " band=" + band
                + " cells=" + size + " roots=" + roots + " most=" + size / 16);
        }
    }

    private void classify(int b) {
        Band band = bands[b];
        int from = first(b), to = first(b + 1), tail = from;
        for (int i = from; i < to; i++) {
            poll(i);
            float h = z[i];
            if (!Float.isFinite(h) || (st.wall(i) && h != Float.MAX_VALUE)) {
                band.refused = true;
                band.node = i;
                return;
            }
            // ErosionState guarantees that every active node is interior.
            // A wall is at Float.MAX_VALUE and cannot be a lower neighbour.
            state[i] = st.active(i) ? lower(i, h) : st.wall(i) ? WALL : BASE;
            if (state[i] == 0) queue[tail++] = i;
        }
        band.roots = band.closed = tail - from;
        if (AdaptiveLeaves.arrayBytes(4L * band.roots) > (to - from) / 4L) {
            band.refused = true;
            band.node = -1;
            return;
        }
        close(b, from);
    }

    private byte lower(int i, float h) {
        int count = 0;
        for (int offset : off) count += z[i + offset] < h ? 1 : 0;
        return (byte) count;
    }

    // The lower-neighbour graph is acyclic. Close a cell only when all its descending edges lead to closed cells. Neighbours
    // in the next band count as support until this band has read which cells were closed there.
    private void close(int b, int head) {
        Band band = bands[b];
        int from = first(b), to = first(b + 1), tail = from + band.closed;
        for (int q = head; q < tail; q++) {
            poll(q);
            int c = queue[q];
            if (c < from + w) cells[from + band.north++] = c;
            else if (c >= to - w) cells[from + w + band.south++] = c;
            tail = close(c, from, to, tail);
        }
        band.closed = tail - from;
        sent.set(2 * b, band.north);
        sent.set(2 * b + 1, band.south);
    }

    private int close(int c, int from, int to, int tail) {
        float h = z[c];
        for (int offset : off) {
            int j = c + offset;
            if (j >= from && j < to && state[j] > 0 && z[j] > h && --state[j] == 0) queue[tail++] = j;
        }
        return tail;
    }

    // A band goes on as soon as a neighbour has closed cells along the seam, on the worker that closed them unless another one
    // has the band already. Rounds with a common end would be as many as the seams of the longest descent.
    private void exchange() {
        int[] waiting = new int[bands.length];
        int count = 0;
        for (int b = 0; b < bands.length; b++) {
            if (b > 0 && sent.get(2 * b - 1) != 0 || b + 1 < bands.length && sent.get(2 * b + 2) != 0) {
                waiting[count++] = b;
                turn.set(b, TAKEN);
            }
        }
        workers.forTasks(count, k -> {
            int[] ready = new int[bands.length];
            int size = 1;
            ready[0] = waiting[k];
            while (size > 0) {
                int b = ready[--size];
                do {
                    turn.getAndSet(b, TAKEN);
                    int north = bands[b].north, south = bands[b].south;
                    read(b);
                    if (b > 0 && bands[b].north != north && wake(b - 1)) ready[size++] = b - 1;
                    if (b + 1 < bands.length && bands[b].south != south && wake(b + 1)) ready[size++] = b + 1;
                } while (!turn.compareAndSet(b, TAKEN, FREE));
            }
        });
    }

    private boolean wake(int b) { return turn.getAndUpdate(b, now -> now == FREE ? TAKEN : CALLED) == FREE; }

    private void read(int b) {
        Band band = bands[b];
        int head = first(b) + band.closed, tail = head;
        if (b > 0) {
            for (int q = band.aboveRead, end = band.aboveRead = sent.get(2 * b - 1), list = first(b - 1) + w; q < end; q++) {
                tail = beyond(cells[list + q], w, tail);
            }
        }
        if (b + 1 < bands.length) {
            for (int q = band.belowRead, end = band.belowRead = sent.get(2 * b + 2), list = first(b + 1); q < end; q++) {
                tail = beyond(cells[list + q], -w, tail);
            }
        }
        band.closed = tail - first(b);
        close(b, head);
    }

    private int beyond(int c, int step, int tail) {
        for (int j = c + step - 1; j <= c + step + 1; j++) {
            if (state[j] > 0 && z[j] > z[c] && --state[j] == 0) queue[tail++] = j;
        }
        return tail;
    }

    // Each closed cell connects to a pit through closed cells. Include the kept rim in each component, merging any that share
    // a rim cell. Closed cells are interior: all their neighbours exist, and none of them is met across a side border.
    private void gather(int b) {
        Band band = bands[b];
        int from = first(b), to = first(b + 1), tail = from;
        for (int q = from; q < from + band.closed; q++) {
            if (state[queue[q]] != 0) continue;
            tail = component(queue[q], tail, from, to);
            if (band.components == band.ends.length) band.ends = Arrays.copyOf(band.ends, 2 * band.components + 8);
            band.ends[band.components++] = tail;
        }
        band.cells = tail - from;
        // The closed cells are all in the new list. Along the seams the old one holds the component of each cell from now on.
        for (int k = 0, q = from; k < band.components; k++) {
            for (; q < band.ends[k]; q++) {
                int c = cells[q];
                if (c < from + w || c >= to - w) queue[c] = k;
            }
        }
    }

    private int component(int root, int first, int from, int to) {
        int tail = first;
        state[root] = PIT;
        cells[tail++] = root;
        for (int q = first; q < tail; q++) {
            poll(q);
            int c = cells[q];
            boolean rim = state[c] == RIM;
            for (int offset : off) {
                int j = c + offset;
                if (j < from || j >= to) continue;
                byte s = state[j];
                if (s == 0) state[j] = PIT;
                else if (!rim && (s > 0 || s == BASE)) state[j] = RIM;
                else continue;
                cells[tail++] = j;
            }
        }
        return tail;
    }

    // Joins the components of the bands into groups. False when there are too many to list them.
    private boolean join() {
        for (Band band : bands) {
            band.base = parts;
            parts += band.components;
        }
        if ((long) COMPONENT_BYTES * parts > z.length / 2) return false;
        start = new int[parts];
        end = new int[parts];
        parent = new int[parts];
        for (int b = 0; b < bands.length; b++) {
            for (int k = 0, at = first(b); k < bands[b].components; at = bands[b].ends[k++]) {
                start[bands[b].base + k] = at;
                end[bands[b].base + k] = bands[b].ends[k];
                parent[bands[b].base + k] = bands[b].base + k;
            }
        }
        for (int b = 0; b + 1 < bands.length; b++) {
            if (bands[b].south == 0 && bands[b + 1].north == 0) continue;
            for (int c = first(b + 1) - w + 1; c < first(b + 1) - 1; c++) {
                if (state[c] == PIT) link(c, b, c + w, b + 1);
                if (state[c + w] == PIT) link(c + w, b + 1, c, b);
            }
        }
        group();
        return true;
    }

    // A closed cell and the three cells beyond its seam.
    private void link(int c, int b, int middle, int beyond) {
        int part = find(bands[b].base + queue[c]);
        Band band = bands[beyond];
        for (int j = middle - 1; j <= middle + 1; j++) {
            if (state[j] == WALL) continue;
            if (state[j] == PIT || state[j] == RIM) {
                int other = find(band.base + queue[j]);
                parent[Math.max(part, other)] = Math.min(part, other);
                part = Math.min(part, other);
                continue;
            }
            state[j] = RIM;
            if (parts == start.length) {
                start = Arrays.copyOf(start, 2 * parts);
                end = Arrays.copyOf(end, 2 * parts);
                parent = Arrays.copyOf(parent, 2 * parts);
            }
            int at = first(beyond) + band.cells++;
            cells[at] = j;
            start[parts] = at;
            end[parts] = at + 1;
            parent[parts] = part;
            queue[j] = parts++ - band.base;
        }
    }

    private int find(int part) {
        while (parent[part] != part) part = parent[part] = parent[parent[part]];
        return part;
    }

    // Every group owns the same disjoint slice in the node and the height column, as long as its list of cells.
    private void group() {
        int[] group = new int[parts];
        // The first part of a group has the lowest number.
        for (int p = 0; p < parts; p++) {
            int root = find(p);
            group[p] = root == p ? groups++ : group[root];
        }
        slice = new int[groups + 1];
        memberStart = new int[groups + 1];
        for (int p = 0; p < parts; p++) {
            slice[group[p] + 1] += end[p] - start[p];
            memberStart[group[p] + 1]++;
        }
        for (int g = 0; g < groups; g++) {
            slice[g + 1] += slice[g];
            memberStart[g + 1] += memberStart[g];
        }
        member = new int[parts];
        for (int p = 0; p < parts; p++) member[memberStart[group[p]]++] = p;
        System.arraycopy(memberStart, 0, memberStart, 1, groups);
        memberStart[0] = 0;
    }

    private long fill(int roots, boolean[] touched) {
        // The largest groups begin. Small ones share a task.
        long[] order = new long[groups];
        for (int g = 0; g < groups; g++) order[g] = (long) (slice[g] - slice[g + 1]) << 32 | g;
        Arrays.sort(order);
        int[] from = new int[groups + 1];
        int tasks = 0;
        for (int k = 0, size = 0; k < groups; k++) {
            size -= (int) (order[k] >> 32);
            if (size < TASK_CELLS && k + 1 < groups) continue;
            from[++tasks] = k + 1;
            size = 0;
        }
        int[] raised = new int[groups];
        workers.forTasks(tasks, t -> {
            for (int k = from[t]; k < from[t + 1]; k++) raised[(int) order[k]] = flood((int) order[k]);
        });

        // BitSet pages in EpochWriteMask are shared. Admit each write on
        // the coordinator, then apply the original per-node arithmetic.
        long total = 0;
        float[] alluvium = st.alluvium;
        for (int g = 0; g < groups; g++) {
            for (int q = slice[g + 1] - raised[g]; q < slice[g + 1]; q++, total++) {
                poll((int) total);
                int j = queue[q];
                float before = z[j];
                st.admitDrainageWrite(j);
                z[j] = key[q];
                if (alluvium != null && (st.flags[j] & NodeFlags.LAKE) == 0)
                    alluvium[j] += (float) ((double) z[j] - before);
                touched[j] = true;
            }
        }
        if (METRICS) {
            DiagnosticLine.print("RTF_UNPIT_SUCCESS n=", z.length, " roots=", roots,
                " groups=", groups, " cells=", slice[groups], " largest=", -(order[0] >> 32), " tasks=", tasks, " raised=", total);
        }
        return total;
    }

    /**
     * Floods one group from its rim and returns the number of raised cells. They stand at the end of the slice, the last
     * one raised first. A cell keeps its height when it is above any neighbour that is settled, in whatever order those are
     * found. Otherwise it stands just above its lowest neighbour, so the heap only needs cells beside one that is still open
     * and not above them. A cell takes one place at a time: in the heap at the start of the slice, among the raised ones at
     * its end, or in the queue of kept cells below those.
     */
    private int flood(int g) {
        int from = slice[g], to = slice[g + 1], size = 0, open = 0;
        for (int k = memberStart[g]; k < memberStart[g + 1]; k++) {
            for (int q = start[member[k]]; q < end[member[k]]; q++) {
                poll(q);
                int c = cells[q];
                if (state[c] == RIM) push(from, size++, c, z[c]);
                else open++;
            }
        }
        // Raised cells settle in rising order, so they wait for their turn where they stand.
        int low = to, next = to;
        for (int popped = from; open > 0; popped++) {
            poll(popped);
            int c;
            float h;
            if (next > low && (size == 0 || key[next - 1] <= key[from])) {
                c = queue[--next];
                h = key[next];
            } else if (size > 0) {
                c = queue[from];
                h = key[from];
                pop(from, --size);
            } else {
                // Walls all around.
                return 0;
            }
            int raised = raise(c, h, low);
            open -= low - raised;
            low = raised;
            int top = keep(c, h, low);
            for (int q = low; q > top; ) {
                poll(--q);
                top = keep(queue[q], z[queue[q]], top);
            }
            open -= low - top;
            while (top < low) {
                int j = queue[top++];
                if (beside(j, z[j])) push(from, size++, j, z[j]);
            }
        }
        return to - low;
    }

    private int raise(int c, float h, int low) {
        for (int offset : off) {
            int j = c + offset;
            if (j < 0 || j >= z.length || state[j] != PIT || z[j] > h) continue;
            state[j] = SETTLED;
            queue[--low] = j;
            key[low] = Math.nextUp(h);
        }
        return low;
    }

    private int keep(int c, float h, int top) {
        for (int offset : off) {
            int j = c + offset;
            if (j < 0 || j >= z.length || state[j] != PIT || !(z[j] > h)) continue;
            state[j] = SETTLED;
            queue[--top] = j;
        }
        return top;
    }

    private boolean beside(int c, float h) {
        for (int offset : off) if (state[c + offset] == PIT && !(z[c + offset] > h)) return true;
        return false;
    }

    // Preserve NodeHeap's numeric comparison, including ties at signed zero.
    private static boolean less(float a, int i, float b, int j) {
        return a < b || (a == b && i < j);
    }

    private void push(int from, int size, int node, float h) {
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

    private void pop(int from, int remaining) {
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
