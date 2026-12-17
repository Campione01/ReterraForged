package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.function.LongPredicate;

/** Mutable CSR cursors during construction, then an exact random-access monotone index. */
final class AdaptiveOffsetPages {
    // Same page layout and object allowance as AdaptiveIntPages while mutable.
    private static final int SHIFT = 14, SLOTS = 1 << SHIFT, MASK = SLOTS - 1;
    private static final int GROUP = 32;
    private final int[][] pages;
    private final long length;
    private long savedBytes, payloadSaved;

    AdaptiveOffsetPages(long length) {
        this.length = length;
        pages = new int[Math.toIntExact(Math.ceilDiv(length, SLOTS))][];
        for (int page = 0; page < pages.length; page++) {
            pages[page] = new int[(int) Math.min(SLOTS, length - ((long) page << SHIFT))];
        }
    }

    int get(int index) {
        int[] page = pages[index >>> SHIFT];
        int slot = index & MASK;
        if (page[0] >= 0) return page[slot];
        int bits = ~page[0];
        int group = 1 + (slot / GROUP) * (1 + bits);
        int base = page[group];
        if (bits == 0) return base;
        int bit = (slot % GROUP) * bits;
        return base + ((page[group + 1 + (bit >>> 5)] >>> bit) & ((1 << bits) - 1));
    }

    void set(int index, int value) { pages[index >>> SHIFT][index & MASK] = value; }

    long retainedBytes() { return AdaptiveIntPages.bytes(length) - savedBytes; }
    long payloadBytes() { return Integer.BYTES * length - payloadSaved; }

    /** Each page chooses the smallest width that covers the span of every group on that page. */
    private static int width(int[] raw) {
        int span = 0;
        for (int start = 0; start < raw.length; start += GROUP) {
            span = Math.max(span, raw[Math.min(start + GROUP, raw.length) - 1] - raw[start]);
        }
        return span == 0 ? 0 : span <= 15 ? 4 : span <= 255 ? 8 : span <= 65535 ? 16 : 32;
    }

    private static int packedWords(int length, int bits) {
        return 1 + Math.ceilDiv(length, GROUP) * (1 + bits);
    }

    /** One independent checkpoint and its packed relative fields for each group. */
    private static void encode(int[] raw, int[] packed, int bits) {
        packed[0] = ~bits;
        int out = 1;
        int lanes = bits == 0 ? 0 : 32 / bits;
        for (int start = 0; start < raw.length; start += GROUP) {
            int base = raw[start], end = Math.min(start + GROUP, raw.length);
            packed[out++] = base;
            for (int word = 0; word < bits; word++) {
                int value = 0, first = start + word * lanes, limit = Math.min(first + lanes, end);
                for (int i = first; i < limit; i++) {
                    value |= (raw[i] - base) << ((i - first) * bits);
                }
                packed[out++] = value;
            }
        }
    }

    /** Old and new storage overlap for at most one page across both vectors. */
    static void seal(AdaptiveOffsetPages anchors, AdaptiveOffsetPages incidences, long allowance,
                     LongPredicate admitWorkspace, SolveControl control) {
        int pageLength = (int) Math.min(SLOTS, anchors.length);
        long overlap = AdaptiveLeaves.arrayBytes(4L * packedWords(pageLength, 16));
        if (allowance < overlap || !admitWorkspace.test(overlap)) return;
        anchors.compact(control);
        incidences.compact(control);
    }

    private void compact(SolveControl control) {
        for (int p = 0; p < pages.length; p++) {
            control.check();
            int size = pages[p].length, bits = width(pages[p]);
            int words = packedWords(size, bits);
            long rawBytes = AdaptiveLeaves.arrayBytes(4L * size);
            long packedBytes = AdaptiveLeaves.arrayBytes(4L * words);
            if (packedBytes >= rawBytes) continue;
            int[] packed = new int[words];
            encode(pages[p], packed, bits);
            pages[p] = packed;
            savedBytes += rawBytes - packedBytes;
            payloadSaved += 4L * (size - words);
        }
    }
}
