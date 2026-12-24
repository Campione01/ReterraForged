package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.Arrays;
import java.util.Objects;

/**
 * Four bytes per lattice node, where nearly all nodes have the same ones. Only pages of 32 nodes that received others take space.
 * Threads may read and write different nodes at the same time, also of one page. What another thread wrote to a node is certain
 * only after the end of its batch, as with a plain array.
 */
abstract class SparseWords {
    private static final int PAGE_SHIFT = 5, CHUNK_SHIFT = 15, CHUNK = 1 << CHUNK_SHIFT;
    /** Nodes that take space together. */
    static final int PAGE = 1 << PAGE_SHIFT;
    private static final VarHandle PAGE_AT = MethodHandles.arrayElementVarHandle(int[].class);

    private final int size, common;
    /** First position of every page of nodes. Zero, the place of a page that is never used, means no page yet. */
    private final int[] pageAt;
    private final int[][] chunks;
    private int pages;

    SparseWords(int size, int common) {
        this.size = size;
        this.common = common;
        pageAt = new int[Math.ceilDiv(size, PAGE)];
        chunks = new int[Math.ceilDiv(pageAt.length + 1 << PAGE_SHIFT, CHUNK)][];
    }

    /** Heap bytes of a column with every page in use. */
    static long maximumBytes(int nodes) { return bytes(nodes, Math.ceilDiv(nodes, PAGE)); }

    /** Heap bytes of a column with so many pages in use. */
    static long bytes(int nodes, int open) {
        long pages = Math.ceilDiv(nodes, PAGE), directory = Integer.BYTES * pages;
        if (open == 0) return directory;
        return directory + Integer.BYTES * Math.min((pages + 1) * PAGE, Math.ceilDiv((open + 1L) * PAGE, CHUNK) * CHUNK);
    }

    /** Pages in use. Coordinator only, while nothing writes. */
    final int openPages() { return pages; }

    /** Pages in use from node {@code from}, where one begins, to {@code to}. Coordinator only, while nothing writes. */
    final int openPages(int from, int to) {
        int open = 0;
        for (int page = from >>> PAGE_SHIFT, end = Math.ceilDiv(to, PAGE); page < end; page++) if (pageAt[page] != 0) open++;
        return open;
    }

    /** Heap bytes that the column can still take while no more than {@code open} pages are used. Coordinator only. */
    final long growthBytes(int open) { return Math.max(0L, bytes(size, Math.max(open, pages)) - retainedBytes()); }

    /** Number of nodes. */
    public final int size() { return size; }

    /** The word of every node without another one. */
    final int commonWord() { return common; }

    final int word(int node) {
        // Another node of this page may open it meanwhile. Its position must not arrive before its values.
        int page = (int) PAGE_AT.getAcquire(pageAt, node >>> PAGE_SHIFT);
        return page == 0 ? common : chunks[page >>> CHUNK_SHIFT][page & CHUNK - 1 | node & PAGE - 1];
    }

    final void word(int node, int value) {
        Objects.checkIndex(node, size);
        int page = (int) PAGE_AT.getAcquire(pageAt, node >>> PAGE_SHIFT);
        if (page == 0) {
            if (value == common) return;
            page = open(node >>> PAGE_SHIFT);
        }
        chunks[page >>> CHUNK_SHIFT][page & CHUNK - 1 | node & PAGE - 1] = value;
    }

    private synchronized int open(int index) {
        if (pageAt[index] != 0) return pageAt[index];
        int page = pages + 1 << PAGE_SHIFT, chunk = page >>> CHUNK_SHIFT;
        if (chunks[chunk] == null) {
            var values = new int[Math.min(CHUNK, (pageAt.length + 1 << PAGE_SHIFT) - (chunk << CHUNK_SHIFT))];
            Arrays.fill(values, common);
            chunks[chunk] = values;
        }
        pages++;
        // Another writer of this page may read the position without the lock, and then needs the values behind it.
        PAGE_AT.setRelease(pageAt, index, page);
        return page;
    }

    /** First node at or after {@code from} with another value than the common one, or the number of nodes. */
    final int next(int from) { return next(from, size); }

    /** Like {@link #next(int)} for the nodes before {@code to} only, or {@code to}. */
    final int next(int from, int to) {
        for (int node = from; node < to; node++) {
            if ((int) PAGE_AT.getAcquire(pageAt, node >>> PAGE_SHIFT) == 0) node |= PAGE - 1;
            else if (word(node) != common) return node;
        }
        return to;
    }

    /** Gives every node the common value and keeps the storage, so writing the same nodes again allocates nothing. Coordinator only. */
    final void clear() {
        Arrays.fill(pageAt, 0);
        for (int[] chunk : chunks) if (chunk != null) Arrays.fill(chunk, common);
        pages = 0;
    }

    /** Bytes of the arrays held now. Coordinator only, while nothing writes. */
    final long retainedBytes() {
        long bytes = (long) Integer.BYTES * pageAt.length;
        for (int[] chunk : chunks) if (chunk != null) bytes += (long) Integer.BYTES * chunk.length;
        return bytes;
    }
}
