package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.Objects;

/**
 * Last floor written by planation, with its height, source node, and one-based step. Step zero means unwritten, with height
 * and source zero. Floors are narrow strips along the rivers, so only pages that hold one take space. Threads may write
 * different nodes at the same time, also of one page. A reader needs the end of their batch before it, as with a plain array.
 */
public final class FloorRecord {
    // The columns are chunks and not one array per page, so that a step costs few cache lines and a full record stays below
    // the nine bytes per node that the admission counts.
    private static final int PAGE_SHIFT = 5, PAGE = 1 << PAGE_SHIFT, CHUNK_SHIFT = 15, CHUNK = 1 << CHUNK_SHIFT;
    private static final VarHandle PAGE_AT = MethodHandles.arrayElementVarHandle(int[].class);

    public final int steps;
    private final int size;
    /** First column position of every page of nodes. Zero, the place of a page that is never used, means no page yet. */
    private final int[] pageAt;
    private final float[][] heights;
    /** The source above {@link #stepBits} bits of step. */
    private final int[][] marks;
    private final int stepBits, stepMask;
    /** The steps, where the source leaves too few bits for the last one. Otherwise null. */
    private final int[] wideSteps;
    private int pages;

    FloorRecord(int size, int steps) {
        this(size, steps, steps);
    }

    FloorRecord(int size, int steps, int lastStep) {
        this.steps = steps;
        this.size = size;
        pageAt = new int[Math.ceilDiv(size, PAGE)];
        int chunks = Math.ceilDiv(pageAt.length + 1 << PAGE_SHIFT, CHUNK);
        heights = new float[chunks][];
        marks = new int[chunks][];
        // The source keeps the bits of the node count. All of them set stand for -1.
        int spare = Integer.numberOfLeadingZeros(size), mask = (1 << spare) - 1;
        wideSteps = lastStep <= mask ? null : new int[size];
        stepBits = wideSteps == null ? spare : 0;
        stepMask = wideSteps == null ? mask : 0;
    }

    /** Heap bytes of a record with every page in use, for steps that its marks can hold. */
    static long maximumBytes(int nodes) { return bytes(nodes, Math.ceilDiv(nodes, PAGE)); }

    /** Heap bytes of a record with so many pages in use. It has the pages of a sparse column with two words a node. */
    static long bytes(int nodes, int open) {
        return 2 * SparseWords.bytes(nodes, open) - (long) Integer.BYTES * Math.ceilDiv(nodes, PAGE);
    }

    /** Pages in use. Coordinator only, while nothing writes. */
    int openPages() { return pages; }

    /** Heap bytes that the record can still take while no more than {@code open} pages are used. Coordinator only. */
    long growthBytes(int open) {
        long steps = wideSteps == null ? 0L : (long) Integer.BYTES * size;
        return Math.max(0L, bytes(size, Math.max(open, pages)) + steps - retainedBytes());
    }

    /** Lattice nodes, written or not. */
    public int size() {
        return size;
    }

    /** One-based step of the last floor at the node, zero when there is none. */
    public int step(int node) {
        return wideSteps == null ? mark(node) & stepMask : wideSteps[node];
    }

    /** Height of the last floor in blocks. */
    public float height(int node) {
        int page = pageAt[node >>> PAGE_SHIFT];
        return page == 0 ? 0f : heights[page >>> CHUNK_SHIFT][page & CHUNK - 1 | node & PAGE - 1];
    }

    /** Lattice node of the channel that planed the floor, or -1 when it is unknown. */
    public int source(int node) {
        int source = mark(node) >>> stepBits;
        return source == -1 >>> stepBits ? -1 : source;
    }

    private int mark(int node) {
        int page = pageAt[node >>> PAGE_SHIFT];
        return page == 0 ? 0 : marks[page >>> CHUNK_SHIFT][page & CHUNK - 1 | node & PAGE - 1];
    }

    /** First node with a floor in {@code from} (inclusive) to {@code to} (exclusive, at most the size), or {@code to}. */
    int next(int from, int to) {
        for (int node = from; node < to; node++) {
            if (step(node) != 0) return node;
            if (wideSteps == null && pageAt[node >>> PAGE_SHIFT] == 0) node |= PAGE - 1;
        }
        return to;
    }

    void put(int node, float z, int source, int step) {
        Objects.checkIndex(node, size);
        if (source < -1 || source >= size || step < 0 || wideSteps == null && step > stepMask) {
            throw new IllegalArgumentException("Floor source " + source + " or step " + step + " does not fit the record");
        }
        if (wideSteps != null) wideSteps[node] = step;
        int mark = source << stepBits | step & stepMask;
        int page = (int) PAGE_AT.getAcquire(pageAt, node >>> PAGE_SHIFT);
        if (page == 0) {
            if (mark == 0 && Float.floatToRawIntBits(z) == 0) return;
            page = open(node >>> PAGE_SHIFT);
        }
        int chunk = page >>> CHUNK_SHIFT, slot = page & CHUNK - 1 | node & PAGE - 1;
        heights[chunk][slot] = z;
        marks[chunk][slot] = mark;
    }

    private synchronized int open(int index) {
        if (pageAt[index] != 0) return pageAt[index];
        int page = pages + 1 << PAGE_SHIFT, chunk = page >>> CHUNK_SHIFT;
        if (marks[chunk] == null) {
            int length = Math.min(CHUNK, (pageAt.length + 1 << PAGE_SHIFT) - (chunk << CHUNK_SHIFT));
            var height = new float[length];
            marks[chunk] = new int[length];
            heights[chunk] = height;
        }
        pages++;
        // Another writer of this page may read the position without the lock, and then needs the columns behind it.
        PAGE_AT.setRelease(pageAt, index, page);
        return page;
    }

    void rescale(int node, boolean additive, double baseRise, double sea, double ratio) {
        int step = step(node);
        if (step == 0) return;
        double old = height(node);
        put(node, additive ? (float) (old + baseRise) : (float) (sea + ratio * (old - sea)), source(node), step);
    }

    /** Bytes of the arrays held now. Pages are never given back. Coordinator only, while nothing writes. */
    long retainedBytes() {
        long bytes = (long) Integer.BYTES * pageAt.length;
        for (var column : marks) if (column != null) bytes += (long) (Integer.BYTES + Float.BYTES) * column.length;
        return wideSteps == null ? bytes : bytes + (long) Integer.BYTES * size;
    }
}
