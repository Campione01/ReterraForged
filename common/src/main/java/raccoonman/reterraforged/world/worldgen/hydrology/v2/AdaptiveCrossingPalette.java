package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;

/** Exact crossing coordinates and flags from an authenticated page, indexed by its original edge ID. */
final class AdaptiveCrossingPalette {
    private final int[] palette;
    private final long[] indices;
    private final int bits, mask;

    private AdaptiveCrossingPalette(int[] values, int count, char[] codes) {
        palette = Arrays.copyOf(values, count);
        bits = bitWidth(count);
        mask = (1 << bits) - 1;
        indices = new long[wordCount(codes.length, bits)];
        for (int i = 0; bits != 0 && i < codes.length; i++) {
            int bit = i * bits, word = bit >>> 6, shift = bit & 63;
            long value = codes[i];
            indices[word] |= value << shift;
            if (shift + bits > 64) indices[word + 1] |= value >>> (64 - shift);
        }
    }

    private static int bitWidth(int count) { return 32 - Integer.numberOfLeadingZeros(count - 1); }
    private static int wordCount(int size, int bits) { return Math.ceilDiv(size * bits, 64); }

    int get(int slot) {
        if (bits == 0) return palette[0];
        int bit = slot * bits, word = bit >>> 6, shift = bit & 63;
        long index = indices[word] >>> shift;
        if (shift + bits > 64) index |= indices[word + 1] << (64 - shift);
        return palette[(int) index & mask];
    }

    long payload() { return 4L * palette.length + 8L * indices.length; }

    static final class Encoder {
        private final char[] table, codes;
        private final int[] values;
        private int count;

        Encoder(int size) {
            table = new char[2 * size];
            codes = new char[size];
            values = new int[size];
        }

        static long workspaceBytes(int size) {
            return 64 + 2 * AdaptiveLeaves.arrayBytes(4L * size) + AdaptiveLeaves.arrayBytes(2L * size);
        }

        long payload() { return 2L * table.length + 2L * codes.length + 4L * values.length; }

        long index(byte[] raw) {
            Arrays.fill(table, (char) 0);
            count = 0;
            int mask = table.length - 1;
            for (int i = 0; i < codes.length; i++) {
                int key = AdaptiveFloodPage.getInt(raw, 12 * i + 4) & CompactAdaptiveGraph.CROSS_MASK;
                int cell = Integer.rotateLeft(key * 0x9e3779b9, 11) & mask;
                while (table[cell] != 0 && values[table[cell] - 1] != key) cell = (cell + 1) & mask;
                if (table[cell] == 0) {
                    values[count++] = key;
                    table[cell] = (char) count;
                }
                codes[i] = (char) (table[cell] - 1);
            }
            return 48 + AdaptiveLeaves.arrayBytes(4L * count)
                + AdaptiveLeaves.arrayBytes(8L * wordCount(codes.length, bitWidth(count)));
        }

        AdaptiveCrossingPalette finish() { return new AdaptiveCrossingPalette(values, count, codes); }
    }
}
