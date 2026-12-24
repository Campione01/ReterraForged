package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.function.IntUnaryOperator;

/**
 * A column of one int per node that keeps only the nodes whose value its reader cannot derive: a bit per node, the number of
 * kept nodes before every 64 nodes, and the values in node order. 3/16 byte per node and 4 bytes per kept node.
 */
final class SparseNodes {
    private static final int BAND_WORDS = 1 << 10;

    /** Workers ask for disjoint ranges side by side. */
    @FunctionalInterface interface Kept {
        /** Bit {@code i - from} for every kept node {@code i} of [from, to), at most 64 nodes. */
        long word(int from, int to);
    }

    private final int nodes;
    private final long[] kept;
    private final int[] before;
    private int[] values = new int[0];

    SparseNodes(int nodes) {
        this.nodes = nodes;
        int words = Math.ceilDiv(nodes, Long.SIZE);
        kept = new long[words];
        before = new int[words];
    }

    /** Replaces the column. Coordinator only, while nobody reads it. */
    void fill(RowParallel workers, Kept test, IntUnaryOperator value) {
        int bands = Math.ceilDiv(kept.length, BAND_WORDS);
        int[] first = new int[bands];
        workers.forTasks(bands, b -> {
            int count = 0;
            for (int w = b * BAND_WORDS, end = Math.min(kept.length, w + BAND_WORDS); w < end; w++) {
                int from = w * Long.SIZE;
                long word = test.word(from, from + Math.min(Long.SIZE, nodes - from));
                kept[w] = word;
                before[w] = count;
                count += Long.bitCount(word);
            }
            first[b] = count;
        });
        int total = 0;
        for (int b = 0; b < bands; b++) {
            int count = first[b];
            first[b] = total;
            total += count;
        }
        if (values.length < total) {
            values = null;
            values = new int[values(total)];
        }
        workers.forTasks(bands, b -> {
            for (int w = b * BAND_WORDS, end = Math.min(kept.length, w + BAND_WORDS); w < end; w++) {
                int at = before[w] += first[b];
                for (long left = kept[w]; left != 0; left &= left - 1) {
                    values[at++] = value.applyAsInt(w * Long.SIZE + Long.numberOfTrailingZeros(left));
                }
            }
        });
    }

    /** Heap bytes of the arrays held now. */
    long retainedBytes() { return (long) Long.BYTES * kept.length + SolverColumns.bytes(before) + SolverColumns.bytes(values); }

    /** Heap bytes that the column can still take while it keeps at most so many nodes. */
    long growthBytes(int most) {
        return Math.max(0L, (long) Integer.BYTES * values(most) - SolverColumns.bytes(values));
    }

    private int values(int kept) { return values(nodes, kept); }

    private static int values(int nodes, int kept) { return Math.min(nodes, kept + kept / 8); }

    /** Heap bytes of a column that has never kept more than so many nodes, at most. */
    static long maximumBytes(int nodes, int kept) {
        return (long) (Long.BYTES + Integer.BYTES) * Math.ceilDiv(nodes, Long.SIZE) + (long) Integer.BYTES * values(nodes, kept);
    }

    boolean keeps(int node) { return (kept[node >>> 6] & 1L << node) != 0; }

    /** The value of a kept node, {@code other} for every other node. */
    int get(int node, int other) {
        int w = node >>> 6;
        long word = kept[w], bit = 1L << node;
        return (word & bit) == 0 ? other : values[before[w] + Long.bitCount(word & bit - 1)];
    }
}
