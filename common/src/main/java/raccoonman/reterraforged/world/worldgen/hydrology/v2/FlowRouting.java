package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.nio.ByteOrder;

/**
 * Stage 1. Steepest-descent receivers with a fixed per-node dither between the steepest link and its steeper 45-degree
 * neighbour (against the 8-direction bias), the downstream-first stack and rain-weighted area.
 * <p>
 * The stack is a depth-first walk from every outlet (base node with donors) in index order, so each outlet's basin is one
 * contiguous range. Outlets are grouped into a fixed number of chunks; chunks are independent drainage basins, so the
 * sequential passes (area, incision, repair) can run one chunk per task and still give the same bytes for any thread count.
 * Donors are found by asking the 8 neighbours for a direction pointing back, so no donor lists are built.
 */
public final class FlowRouting {
    /** Fixed number of outlet chunks; independent of the thread count by design. */
    public static final int CHUNKS = 1024;

    private final Lattice lattice;
    /** The node that takes the flow, -1 for none. Whoever changes it changes the direction with it. */
    public final int[] receiver;
    /** Direction index of the receiver link, -1 without a receiver. {@link #buildStack} finds the links by the directions alone. */
    public byte[] direction;
    /** Nodes in downstream-to-upstream order: every node comes after its receiver. */
    public int[] stack;
    public int stackSize;
    public final float[] area;
    /** Stack range of chunk c is [chunkStart[c], chunkStart[c + 1]). */
    public final int[] chunkStart = new int[CHUNKS + 1];
    public int chunkCount;
    /** Number of outlets (base nodes with donors); every other stack entry is an active node. */
    public int outletCount;
    AdaptiveMaterialRouting materialPorts;
    // Available only during fixed epochs. Projection reads a complete downstream-first
    // forest before the next lake pass can reuse the same column.
    int[] exitScratch;
    /** Great basins of this stack in parts. Only an epoch drainage chooses cuts. */
    final BasinCuts cuts = new BasinCuts();

    private static final VarHandle RISING = MethodHandles.byteArrayViewVarHandle(int[].class, ByteOrder.LITTLE_ENDIAN);
    private static final VarHandle FALLING = MethodHandles.byteArrayViewVarHandle(int[].class, ByteOrder.BIG_ENDIAN);
    // Byte k holds the direction that leads back from direction k, the second time as the donors of a cut node have it.
    private static final long BACK = 0x0302010007060504L, HIDDEN_BACK = BACK | BasinCuts.HIDDEN * 0x0101010101010101L;
    private static final long LOW_BITS = 0x7f7f7f7f7f7f7f7fL;

    /** Index bands in which the outlets are collected in parallel (any number gives the same order). */
    private static final int ROOT_BANDS = 64;
    // Both stacks use the same pool. Links live in the page itself, outside its payload.
    private static final int PAGE = 256, NEXT = PAGE, PREVIOUS = PAGE + 1;
    private static final long PAGE_BYTES = AdaptiveLeaves.arrayBytes((PAGE + 2L) * Integer.BYTES);
    private final Lease lease;
    private final java.util.function.IntFunction<int[]> scratchArray;
    private int[] bandLength, chunkLength;
    // Filled during a build only. The paid ones that are missing are made again as the next build reaches them.
    private int[][] pages;
    private int allocatedPages, usedPages;

    /** Callbacks are serialized per routing, including when a worker requests an overflow page. */
    public interface Lease {
        Lease NONE = new Lease() {};
        default void reserveRequired(long bytes) {}
        /** Return a grant that never became live. */
        default void cancelReservation(long bytes) {}
        default void allocated(long bytes) {}
        default void retire(long bytes) {}
    }

    /** Private traversal buffers in addition to the receiver, direction, stack and area columns, as large as a build needs them. */
    public long retainedStackScratchBytes() {
        return pages == null ? 0 : bytes(chunkLength.length, pages.length, allocatedPages);
    }

    /** Owned primitive columns, including the actual stack pages. Borrowed exit
     * scratch and separately leased material projections are excluded. */
    public long bytes() { return Math.addExact(retainedStackScratchBytes(), columnBytes(lattice.size, HeapRegions.NONE)); }

    /** The columns of a routing without its stack pages, with what these regions leave empty behind them. */
    public static long columnBytes(int nodes, HeapRegions regions) {
        return 3 * regions.array((long) Integer.BYTES * nodes) + regions.array(nodes) + regions.array(Integer.BYTES * (CHUNKS + 1L));
    }

    private static long bytes(int chunks, int slots, int allocated) {
        long counts = Math.addExact(AdaptiveLeaves.arrayBytes((long) Integer.BYTES * ROOT_BANDS),
            AdaptiveLeaves.arrayBytes((long) Integer.BYTES * chunks));
        long directory = AdaptiveLeaves.arrayBytes(8L * slots);
        return Math.addExact(Math.addExact(counts, directory), Math.multiplyExact(PAGE_BYTES, allocated));
    }

    // Every outlet has a distinct non-outlet donor. In each stack, the sum over chunks of the
    // high-water marks is at most n: even the pending entries belong to disjoint forests.
    // One entry starts each first page and each additional page needs PAGE more entries.
    private static int pageSlots(int nodes, int chunks) {
        long perStack = Math.addExact(chunks, ((long) nodes - chunks) / PAGE);
        return Math.toIntExact(Math.multiplyExact(2L, perStack));
    }

    // The cuts that the page bound still has room for. Their nodes leave the walks of the chunks, but each starts two pages.
    private int cutRoom(ErosionState st, int roots, int chunks) {
        if (roots == 0) return 0;
        long nodes = Math.min(lattice.size, (long) st.activeCount + roots);
        return (int) Math.max(0, pages.length / 2 - nodes / PAGE - 1 - chunks);
    }

    /** Maximum live traversal storage, including the directory and a partial page per stack per chunk. */
    public static long stackGrowthBytes(int nodes) { return stackGrowthBytes(nodes, nodes); }

    /** The same when at most {@code reach} nodes of the lattice are ever on the stack. The directory has a slot for all of them. */
    public static long stackGrowthBytes(int nodes, int reach) {
        if (nodes < 0 || reach < 0) throw new IllegalArgumentException("negative node count");
        int chunks = Math.min(CHUNKS, nodes / 2);
        if (chunks == 0) return 0;
        int slots = pageSlots(nodes, chunks);
        // Each walk, of a chunk or of a cut basin, starts one page of either stack. PAGE more entries take the next one.
        return bytes(chunks, slots, (int) Math.min(slots, 2L * (chunks + BasinCuts.LIMIT + reach / PAGE)));
    }

    private void openStackScratch() {
        if (pages != null) return;
        int chunks = Math.min(CHUNKS, lattice.size / 2);
        int slots = pageSlots(lattice.size, chunks);
        long bytes = bytes(chunks, slots, 0);
        lease.reserveRequired(bytes);
        try {
            int[] bands = scratchArray.apply(ROOT_BANDS);
            int[] lengths = scratchArray.apply(chunks);
            int[][] directory = new int[slots][];
            lease.allocated(bytes);
            bandLength = bands;
            chunkLength = lengths;
            pages = directory;
        } catch (RuntimeException | Error failure) {
            cancelReservation(bytes, failure);
            throw failure;
        }
    }

    private void cancelReservation(long bytes, Throwable failure) {
        try {
            lease.cancelReservation(bytes);
        } catch (RuntimeException | Error secondary) {
            if (secondary != failure) failure.addSuppressed(secondary);
        }
    }

    // Reassign the entire old prefix on every build, regardless of which chunk grew last time.
    // The directory never moves and no old page needs to be copied during growth.
    private void ensurePages(int from, int count) {
        if (count > allocatedPages) payPages(count);
        for (int i = from; i < count; i++) if (pages[i] == null) pages[i] = scratchArray.apply(PAGE + 2);
    }

    private void payPages(int count) {
        if (count > pages.length) throw new IllegalStateException("routing page bound exceeded");
        long bytes = Math.multiplyExact(PAGE_BYTES, count - allocatedPages);
        lease.reserveRequired(bytes);
        // Only a fully paid batch joins the prefix retired by releaseStackScratch().
        try {
            for (int i = allocatedPages; i < count; i++) pages[i] = scratchArray.apply(PAGE + 2);
            lease.allocated(bytes);
            allocatedPages = count;
        } catch (RuntimeException | Error failure) {
            java.util.Arrays.fill(pages, allocatedPages, count, null);
            cancelReservation(bytes, failure);
            throw failure;
        }
    }

    private synchronized int overflowPage() {
        ensurePages(usedPages, usedPages + 1);
        return usedPages++;
    }

    private void trimPages() {
        if (usedPages == allocatedPages) return;
        long bytes = Math.multiplyExact(PAGE_BYTES, allocatedPages - usedPages);
        java.util.Arrays.fill(pages, usedPages, allocatedPages, null);
        allocatedPages = usedPages;
        lease.retire(bytes);
    }

    public void releaseStackScratch() {
        if (pages == null) return;
        long bytes = retainedStackScratchBytes();
        pages = null;
        bandLength = chunkLength = null;
        allocatedPages = usedPages = 0;
        lease.retire(bytes);
    }

    /** Gives the traversal back. Receivers and areas stay, nothing can route or walk the stack from now on. */
    void keepReceivers() {
        direction = null;
        stack = null;
    }

    public FlowRouting(Lattice lattice) {
        this(lattice, Lease.NONE);
    }

    public FlowRouting(Lattice lattice, Lease lease) {
        this(lattice, lease, int[]::new);
    }

    FlowRouting(Lattice lattice, Lease lease, java.util.function.IntFunction<int[]> scratchArray) {
        this.lattice = lattice;
        this.lease = java.util.Objects.requireNonNull(lease);
        this.scratchArray = java.util.Objects.requireNonNull(scratchArray);
        int n = lattice.size;
        receiver = new int[n];
        direction = new byte[n];
        stack = new int[n];
        area = new float[n];
    }

    /** Uniform hash in [0, 1) that depends only on (seed, node). */
    static double ditherHash(int seed, int node) {
        int h = seed * 0x9E3779B1 + node * 0x85EBCA6B;
        h ^= h >>> 16;
        h *= 0x7FEB352D;
        h ^= h >>> 15;
        h *= 0x846CA68B;
        h ^= h >>> 16;
        return (h >>> 8) * (1.0 / 16777216.0);
    }

    /**
     * The direction in which a node drains, so that rivers do not run straight along the eight directions. {@code best} is the
     * direction of its steepest link and {@code bestSlope} the fall per block there, {@code left} and {@code right} are the falls
     * in the directions 45 degrees before and after it. Zero or less stands for a neighbour that may not take the node, in the
     * epochs by {@link #sideFall}. The steeper of these two takes the node with probability dither * side / (bestSlope + side), by
     * a hash that the node keeps for the whole solve.
     * <p>
     * This share is chosen for the look of the rivers, not for a true mean direction. On a plane the steepest link draws the course
     * towards the nearest of the eight directions, and this one draws it away from it, by up to 20 degrees where the plane falls
     * almost along one of them.
     * <p>
     * In the epochs the hash counts from the other end for a left neighbour. The right one of two links is then taken more surely
     * the more of the fall it has, so a river that lowers the bed it has chosen keeps it. With the plain hash of FAST the lowered
     * bed becomes the steepest link and the same hash points back to the other one.
     */
    static int spread(ErosionParameters p, int node, int best, double bestSlope, double left, double right) {
        boolean onLeft = left >= right;
        double side = onLeft ? left : right;
        if (!(side > 0.0)) return best;
        double hash = ditherHash(p.seed, node);
        if (onLeft && p.naturalReceivers) hash = 1.0 - hash;
        return hash < side / (bestSlope + side) * p.dither ? best + (onLeft ? 7 : 1) & 7 : best;
    }

    /**
     * Fall per block to a legal neighbour beside the steepest link {@code best}, or zero where it may not take the node. A diagonal
     * beside a straight steepest link has to end lower than that link. It then ends on the lowest corner of its lattice cell, as a
     * steepest diagonal does, and two falling links never cross in a cell. Rounded slopes would not tell this, so the heights do.
     */
    static double sideFall(int best, float ground, float steepest, float side, double inverseDistance) {
        return side < ground && ((best & 1) != 0 || side < steepest) ? ((double) ground - side) * inverseDistance : 0.0;
    }

    /**
     * Receivers for rows [rowFrom, rowTo). A pure function of z and the previous area, so rows may be computed in any order or
     * in parallel. {@code previousArea} may be null (no node is stable yet).
     */
    public void computeReceivers(ErosionState st, ErosionParameters p, float[] previousArea, int rowFrom, int rowTo) {
        receivers(st, p, previousArea, rowFrom * lattice.width, rowTo * lattice.width);
    }

    /** A changed competing slope matters even when dither chose a different neighbour. */
    public void routeFans(ErosionState st, ErosionParameters p, SolveControl control) {
        routeFans(st, p, control, st.fans.raised);
    }

    void routeFans(ErosionState st, ErosionParameters p, SolveControl control, java.util.BitSet raised) {
        for (int i = raised.nextSetBit(0); i >= 0; i = raised.nextSetBit(i + 1)) {
            control.check();
            if (canRouteFan(st, i)) receivers(st, p, null, i, i + 1);
            for (int offset : lattice.offset) {
                int donor = i + offset;
                if ((p.dither > 0 || receiver[donor] == i) && !raised.get(donor) && canRouteFan(st, donor)) {
                    receivers(st, p, null, donor, donor + 1);
                }
            }
        }
    }

    // Keep settled lake trees, closed sinks and the inlets deliberately joined to a shore.
    boolean canRouteFan(ErosionState st, int node) {
        int next = receiver[node];
        return next >= 0 && !NodeFlags.fixed(st.flags[node]) && (st.flags[next] & NodeFlags.LAKE) == 0;
    }

    private void receivers(ErosionState st, ErosionParameters p, float[] previousArea, int from, int to) {
        float[] z = st.z;
        byte[] flags = st.flags;
        int[] off = lattice.offset;
        double[] inv = lattice.inverseDistance;
        double dither = p.dither;
        double areaStable = p.areaStable;
        // The non-epoch belt is routed after the gorge flood has assigned its flat spills. The belt only
        // cuts, so any link still level is part of that acyclic forest. Every other link will descend.
        boolean gorgeSpills = previousArea != null && !p.epochFlow && st.gorges != null;
        for (int i = from; i < to; i++) {
            if ((flags[i] & NodeFlags.BASE) != 0) {
                receiver[i] = -1;
                direction[i] = -1;
                continue;
            }
            if (gorgeSpills && receiver[i] >= 0 && z[i] == z[receiver[i]]) continue;
            int best = downhill(p, i, z[i], z, i, off, inv, dither > 0.0 && (previousArea == null || previousArea[i] < areaStable));
            if (best < 0) throw new EpochDrainage.InvalidDrainage("node " + i + " has no lower neighbour (pit)");
            receiver[i] = i + off[best];
            direction[i] = (byte) best;
        }
    }

    /** The same choice on a fan's private window and on the committed ground. Hash the lattice node in both. */
    static int downhill(ErosionParameters p, int node, float zi, float[] z, int center, int[] off, double[] inv, boolean dither) {
        int best = -1;
        double bestSlope = 0.0;
        for (int k = 0; k < 8; k++) {
            double s = (zi - z[center + off[k]]) * inv[k];
            if (s > bestSlope) {
                bestSlope = s;
                best = k;
            }
        }
        if (best < 0 || !dither) return best;
        int left = (best + 7) & 7;
        int right = (best + 1) & 7;
        double sl = (zi - z[center + off[left]]) * inv[left];
        double sr = (zi - z[center + off[right]]) * inv[right];
        return spread(p, node, best, bestSlope, sl, sr);
    }

    /** Builds the stack: outlets in index order, depth-first per outlet, chunks walked in parallel and concatenated in order. */
    public void buildStack(ErosionState st, RowParallel parallel) {
        openStackScratch();
        parallel.forTasks(ROOT_BANDS, this::collectRootBand);
        int count = 0;
        // Each band occupies at most its original span. Compacting left in band order
        // never overwrites a later band. The final stack is written only after all walks join.
        for (int b = 0; b < ROOT_BANDS; b++) {
            int start = (int) ((long) lattice.size * b / ROOT_BANDS);
            System.arraycopy(stack, start, stack, count, bandLength[b]);
            count += bandLength[b];
        }
        int rootCount = count;
        outletCount = count;
        int chunks = Math.max(1, Math.min(CHUNKS, rootCount));
        chunkCount = chunks;
        int cut = cuts.detach(direction, lattice, parallel.threads() <= 1 ? 0 : cutRoom(st, rootCount, chunks));
        try {
            // Each nonempty walk starts at two fixed slots. Workers only claim pages on overflow.
            int firstPages = rootCount == 0 ? 0 : 2 * (chunks + cut);
            ensurePages(0, firstPages);
            usedPages = firstPages;
            parallel.forTasks(cut + chunks, task -> {
                int c = task - cut;
                if (c < 0) cuts.walked(task, walk(chunks + task, 0, 1, cuts.node(task)));
                else chunkLength[c] = walk(c, (int) ((long) rootCount * c / chunks), (int) ((long) rootCount * (c + 1) / chunks), -1);
            });
        } finally {
            cuts.attach(direction, lattice);
        }
        trimPages();
        stackSize = cuts.place(chunks, chunkLength, chunkStart);
        parallel.forTasks(cut + chunks, task -> {
            int c = task - cut;
            if (c < 0) copy(chunks + task, cuts.start(task), cuts.length(task));
            else copy(c, chunkStart[c], chunkLength[c]);
        });
        java.util.Arrays.fill(pages, 0, allocatedPages, null);
        if (rootCount == 0) releaseStackScratch();
    }

    /** Whether the link of a node in direction {@code k} stays on the lattice. */
    static boolean inside(Lattice lattice, int node, int k) {
        int x = node % lattice.width + Lattice.DX[k], z = node / lattice.width + Lattice.DZ[k];
        return x >= 0 && z >= 0 && x < lattice.width && z < lattice.height;
    }

    /** The directions of the neighbours of a node: byte {@code k} is the one of the neighbour in direction {@code k}. */
    private long around(int node, boolean border) {
        byte[] direction = this.direction;
        if (border) {
            long links = 0;
            for (int k = 0; k < 8; k++) {
                links |= ((inside(lattice, node, k) ? direction[node + lattice.offset[k]] : -1) & 0xffL) << 8 * k;
            }
            return links;
        }
        // Three bytes of three rows. The fourth byte of a load lies on the side where the lattice goes on.
        int above = (int) RISING.get(direction, node - lattice.width - 1), same = (int) RISING.get(direction, node - 1);
        int below = (int) FALLING.get(direction, node + lattice.width - 2);
        return (long) above << 40 | (same & 0xffL) << 32 | (below & 0xffffffL) << 8 | same >>> 16 & 0xffL;
    }

    /** Bit {@code 8 * k + 7} for every direction {@code k} in which both words have the same byte. */
    private static long same(long links, long wanted) {
        long differs = links ^ wanted;
        return ~((differs & LOW_BITS) + LOW_BITS | differs | LOW_BITS);
    }

    /** Outlets of the index band b of ROOT_BANDS equal bands, in index order. */
    private void collectRootBand(int b) {
        int from = (int) ((long) lattice.size * b / ROOT_BANDS);
        int to = (int) ((long) lattice.size * (b + 1) / ROOT_BANDS);
        int len = 0, w = lattice.width, last = lattice.size - w;
        for (int i = from, x = from % w; i < to; i++, x++) {
            if (x == w) x = 0;
            if (direction[i] >= 0) continue;
            if (same(around(i, x == 0 || x == w - 1 || i < w || i >= last), BACK) != 0) stack[from + len++] = i;
        }
        bandLength[b] = len;
    }

    // The subtree of a cut node stands right behind it, before the rest of the walk that met it.
    private void copy(int walk, int start, int length) {
        if (length == 0) return;
        int[] out = pages[2 * walk];
        for (int done = 0, link = cuts.first(walk); done < length; link++) {
            boolean cut = cuts.met(link, walk);
            for (int end = cut ? cuts.position(cuts.cut(link)) + 1 : length; done < end; ) {
                int at = done % PAGE, count = Math.min(PAGE - at, end - done);
                System.arraycopy(out, at, stack, start + done, count);
                done += count;
                if (at + count == PAGE && done < length) out = pages[out[NEXT]];
            }
            if (cut) start += cuts.size(cuts.cut(link));
        }
    }

    /**
     * Walks from the outlets of a chunk, or from the donors of the cut node {@code head}, which its own walk leaves out.
     * Returns the number of nodes.
     */
    private int walk(int walk, int rootFrom, int rootTo, int head) {
        if (rootFrom == rootTo) return 0;
        int[] out = pages[2 * walk];
        int pendingPage = 2 * walk + 1;
        int[] pending = pages[pendingPage];
        pending[PREVIOUS] = pending[NEXT] = -1;
        int full = 0, len = 0;
        int[] off = lattice.offset;
        for (int q = rootFrom; q < rootTo; q++) {
            int top = 0;
            pending[top++] = head < 0 ? stack[q] : head;
            // Only an outlet can lie on the border of the lattice.
            boolean border = head < 0 && lattice.onBorder(stack[q]);
            while (true) {
                if (top == 0) {
                    if (pending[PREVIOUS] < 0) break;
                    pendingPage = pending[PREVIOUS];
                    pending = pages[pendingPage];
                    top = PAGE;
                }
                int node = pending[--top];
                long links = around(node, border), donors;
                border = false;
                if (node == head) donors = same(links, HIDDEN_BACK);
                else {
                    if (len == PAGE) {
                        out[NEXT] = overflowPage();
                        out = pages[out[NEXT]];
                        full += PAGE;
                        len = 0;
                    }
                    out[len++] = node;
                    donors = same(links, BACK);
                    // Either all donors of a node are hidden or none is.
                    if (donors == 0 && same(links, HIDDEN_BACK) != 0) cuts.meet(walk, node, full + len - 1);
                }
                // Push in reverse direction order so donors come off the pending stack in direction order.
                while (donors != 0) {
                    int bit = 63 - Long.numberOfLeadingZeros(donors);
                    donors ^= 1L << bit;
                    if (top == PAGE) {
                        // A popped page stays attached to this stack until the chunk is done.
                        if (pending[NEXT] < 0) {
                            pending[NEXT] = overflowPage();
                            int[] next = pages[pending[NEXT]];
                            next[PREVIOUS] = pendingPage;
                            next[NEXT] = -1;
                        }
                        pendingPage = pending[NEXT];
                        pending = pages[pendingPage];
                        top = 0;
                    }
                    pending[top++] = node + off[bit >>> 3];
                }
            }
        }
        return full + len;
    }

    /** Runoff-weighted drainage area in blocks^2, accumulated upstream-first within each chunk. */
    public void accumulateArea(ErosionState st, RowParallel parallel) {
        accumulateArea(st, parallel, 1.0);
    }

    void accumulateArea(ErosionState st, RowParallel parallel, double rainMultiplier) {
        seedArea(st, parallel, rainMultiplier);
        cuts.upstreamFirst(this, parallel, (c, from, to) -> {
            for (int k = to - 1; k >= from; k--) {
                int i = stack[k];
                int r = receiver[i];
                if (r >= 0) area[r] += area[i];
            }
        });
    }

    /** The local term, rounded before any donors arrive. Quick can add donors in the sediment traversal. */
    public void seedArea(ErosionState st, RowParallel parallel, double rainMultiplier) {
        double cell = lattice.cellArea() * rainMultiplier;
        float[] runoff = st.runoff;
        byte[] flags = st.flags;
        int w = lattice.width;
        parallel.forRows(lattice.height, (a, b) -> {
            for (int i = a * w, e = b * w; i < e; i++) {
                area[i] = (flags[i] & NodeFlags.BASE) != 0 ? 0f : (float) (cell * runoff[i]);
            }
        });
    }

    /** Number of stack entries that are active nodes; must equal the active count when every node drains. */
    public int activeInStack(ErosionState st) {
        int c = 0;
        for (int k = 0; k < stackSize; k++) if (st.active(stack[k])) c++;
        return c;
    }
}
