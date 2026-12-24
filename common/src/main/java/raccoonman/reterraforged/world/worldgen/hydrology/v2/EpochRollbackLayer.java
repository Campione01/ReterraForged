package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;

/** A write-only transaction backup of one column of 4-byte values, kept as raw bits. A block in which every value has the
 * column's empty pattern is absent. Any other block keeps all its values or, when that is shorter, a mask of the values
 * that differ from the empty pattern and then those values. */
final class EpochRollbackLayer {
    @FunctionalInterface
    interface Sink {
        void accept(int node, int bits);
    }

    // Different workers may save different parts: no two of them share a bitmap word or a page.
    private static final int PART = 1 << 20;
    private static final int BLOCK = 256, MASK = BLOCK / Integer.SIZE, PAGE = 16_384;
    private final int length;
    private final int[] blank = new int[BLOCK];
    private final long[] present, masked;
    private final int[][] pages;

    EpochRollbackLayer(int length, int empty) {
        this.length = length;
        Arrays.fill(blank, empty);
        int words = Math.ceilDiv(Math.ceilDiv(length, BLOCK), Long.SIZE);
        present = new long[words];
        masked = new long[words];
        pages = new int[Math.ceilDiv(length, PAGE)][];
    }

    static int parts(int nodes) { return Math.ceilDiv(nodes, PART); }

    /** Heap bytes beside the pages while every part of one column is being saved at the same time. */
    static long scratchBytes(int nodes) {
        return parts(nodes) * (AdaptiveLeaves.arrayBytes((long) Integer.BYTES * BLOCK)
            + AdaptiveLeaves.arrayBytes((long) Integer.BYTES * (MASK + BLOCK)));
    }

    /** Heap bytes of a layer with every page in use while all parts are being saved. */
    static long maximumBytes(int nodes) {
        long page = AdaptiveLeaves.arrayBytes((long) Integer.BYTES * PAGE);
        return fixedBytes(nodes) + nodes / PAGE * page
            + (nodes % PAGE == 0 ? 0 : AdaptiveLeaves.arrayBytes((long) Integer.BYTES * (nodes % PAGE)));
    }

    /** Heap bytes at most of the copies of a column of which never more than {@code open} pages are in use, wherever they lie. */
    static long maximumBytes(int nodes, int open) {
        long blocks = Math.ceilDiv(nodes, BLOCK);
        long words = (long) open * SparseWords.PAGE + MASK * Math.min(open, blocks);
        // Each part begins a page of its own.
        return Math.min(maximumBytes(nodes), fixedBytes(nodes)
            + (words / PAGE + parts(nodes)) * AdaptiveLeaves.arrayBytes((long) Integer.BYTES * PAGE));
    }

    /** Heap bytes at most while {@code column} is saved over what {@code old} still holds. A null has nothing. */
    static long bytes(EpochRollbackLayer old, SparseWords column) {
        int nodes = column.size();
        long used = 0;
        for (int part = 0; part < parts(nodes); part++) {
            int from = start(part), to = end(part, nodes), last = Math.ceilDiv(to, PAGE), kept = 0;
            if (old != null) for (int page = from / PAGE; page < last; page++) if (old.pages[page] != null) kept++;
            // A saved block keeps the words of its open pages and a mask, or all its words when that is shorter.
            int open = column.openPages(from, to);
            long words = Math.min(to - from, (long) open * SparseWords.PAGE + (long) MASK * Math.min(open, Math.ceilDiv(to - from, BLOCK)));
            used += Math.max(kept, Math.ceilDiv(words, (long) PAGE));
        }
        return Math.min(maximumBytes(nodes), fixedBytes(nodes) + used * AdaptiveLeaves.arrayBytes((long) Integer.BYTES * PAGE));
    }

    // The layer, its blank block, both bitmaps, the directory and what the save tasks allocate.
    private static long fixedBytes(int nodes) {
        return 56 + AdaptiveLeaves.arrayBytes((long) Integer.BYTES * BLOCK)
            + 3 * AdaptiveLeaves.arrayBytes((long) Long.BYTES * Math.ceilDiv(nodes, PAGE)) + scratchBytes(nodes);
    }

    static int start(int part) { return part * PART; }
    static int end(int part, int nodes) { return (int) Math.min(nodes, (part + 1L) * PART); }

    void save(float[] layer) {
        for (int part = 0; part < parts(length); part++) save(layer, part);
    }

    void save(float[] layer, int part) {
        int at = open(part);
        int[] raw = new int[BLOCK], packed = new int[MASK + BLOCK];
        for (int from = start(part), stop = end(part, length); from < stop; from += BLOCK) {
            int count = Math.min(BLOCK, stop - from);
            for (int i = 0; i < count; i++) raw[i] = Float.floatToRawIntBits(layer[from + i]);
            at = append(from / BLOCK, raw, count, packed, at);
        }
        close(part, at);
    }

    /** The column's common value must be the empty pattern. */
    void save(SparseWords layer, int part) {
        if (layer.commonWord() != blank[0]) throw new IllegalArgumentException("another common value");
        int at = open(part);
        int[] raw = new int[BLOCK], packed = new int[MASK + BLOCK];
        for (int from = start(part), stop = end(part, length); from < stop; from += BLOCK) {
            int count = Math.min(BLOCK, stop - from);
            if (layer.next(from, from + count) == from + count) continue;
            for (int i = 0; i < count; i++) raw[i] = layer.word(from + i);
            at = append(from / BLOCK, raw, count, packed, at);
        }
        close(part, at);
    }

    // A part saves at most one int per node, so its pages start at its own first node.
    private int open(int part) {
        int from = start(part), words = PART / BLOCK / Long.SIZE;
        Arrays.fill(present, part * words, Math.min(present.length, (part + 1) * words), 0L);
        Arrays.fill(masked, part * words, Math.min(masked.length, (part + 1) * words), 0L);
        return from;
    }

    private void close(int part, int at) {
        Arrays.fill(pages, Math.ceilDiv(at, PAGE), Math.ceilDiv(end(part, length), PAGE), null);
    }

    private int append(int block, int[] raw, int count, int[] packed, int at) {
        if (Arrays.mismatch(raw, 0, count, blank, 0, count) < 0) return at;
        int empty = blank[0], used = MASK;
        for (int word = 0, i = 0; word < MASK; word++) {
            int bits = 0;
            for (int end = Math.min(count, (word + 1) * Integer.SIZE); i < end; i++) {
                int value = raw[i], change = value ^ empty;
                // One when any bit differs. The values change at random, a branch would be mispredicted.
                int differs = (change | -change) >>> 31;
                packed[used] = value;
                used += differs;
                bits |= differs << i;
            }
            packed[word] = bits;
        }
        long bit = 1L << block;
        present[block >>> 6] |= bit;
        if (used >= count) return put(raw, count, at);
        masked[block >>> 6] |= bit;
        return put(packed, used, at);
    }

    private int put(int[] source, int count, int at) {
        for (int done = 0; done < count;) {
            int page = at / PAGE, slot = at % PAGE, run = Math.min(count - done, PAGE - slot);
            if (pages[page] == null) pages[page] = new int[Math.min(PAGE, length - page * PAGE)];
            System.arraycopy(source, done, pages[page], slot, run);
            done += run;
            at += run;
        }
        return at;
    }

    private int get(int[] target, int from, int count, int at) {
        for (int done = 0; done < count;) {
            int slot = at % PAGE, run = Math.min(count - done, PAGE - slot);
            System.arraycopy(pages[at / PAGE], slot, target, from + done, run);
            done += run;
            at += run;
        }
        return at;
    }

    /** Every saved value that differs from the empty pattern, in ascending node order. */
    void forEachSaved(Sink sink) {
        int[] values = new int[MASK + BLOCK];
        int empty = blank[0], at = 0;
        for (int word = 0; word < present.length; word++) {
            if (word % (PART / BLOCK / Long.SIZE) == 0) at = word * Long.SIZE * BLOCK;
            for (long left = present[word]; left != 0; left &= left - 1) {
                int first = (word * Long.SIZE + Long.numberOfTrailingZeros(left)) * BLOCK;
                if ((masked[word] & Long.lowestOneBit(left)) == 0) {
                    int count = Math.min(BLOCK, length - first);
                    at = get(values, 0, count, at);
                    for (int i = 0; i < count; i++) if (values[i] != empty) sink.accept(first + i, values[i]);
                    continue;
                }
                at = get(values, 0, MASK, at);
                int count = 0;
                for (int i = 0; i < MASK; i++) count += Integer.bitCount(values[i]);
                at = get(values, MASK, count, at);
                for (int i = 0, next = MASK; i < MASK; i++) {
                    for (int bits = values[i]; bits != 0; bits &= bits - 1) {
                        sink.accept(first + i * Integer.SIZE + Integer.numberOfTrailingZeros(bits), values[next++]);
                    }
                }
            }
        }
    }

    void restore(float[] layer) {
        Arrays.fill(layer, Float.intBitsToFloat(blank[0]));
        forEachSaved((node, bits) -> layer[node] = Float.intBitsToFloat(bits));
    }

    void restore(SparseWords layer) {
        layer.clear();
        forEachSaved(layer::word);
    }

    long payloadBytes() {
        long bytes = (long) Long.BYTES * (present.length + masked.length);
        for (int[] page : pages) if (page != null) bytes += (long) Integer.BYTES * page.length;
        return bytes;
    }
}
