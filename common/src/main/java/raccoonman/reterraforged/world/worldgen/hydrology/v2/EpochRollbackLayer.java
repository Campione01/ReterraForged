package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;

/** A write-only transaction backup. Empty blocks represent positive zero; every other bit pattern is copied. */
final class EpochRollbackLayer {
    private static final int BLOCK = 256, PAGE = 16_384;
    private final long[] present;
    private final float[][] pages;
    private final int length;

    EpochRollbackLayer(int length) {
        this.length = length;
        present = new long[Math.ceilDiv(Math.ceilDiv(length, BLOCK), Long.SIZE)];
        pages = new float[Math.ceilDiv(length, PAGE)][];
    }

    void save(float[] layer) {
        Arrays.fill(present, 0L);
        int used = 0;
        for (int from = 0, block = 0; from < length; block++) {
            int count = Math.min(BLOCK, length - from);
            int end = from + count;
            int i = from;
            while (i < end && Float.floatToRawIntBits(layer[i]) == 0) i++;
            if (i != end) {
                present[block >>> 6] |= 1L << block;
                int page = used / PAGE;
                if (pages[page] == null) pages[page] = new float[Math.min(PAGE, length - page * PAGE)];
                System.arraycopy(layer, from, pages[page], used % PAGE, count);
                used += count;
            }
            from = end;
        }
        Arrays.fill(pages, Math.ceilDiv(used, PAGE), pages.length, null);
    }

    void restore(float[] layer) {
        int used = 0;
        for (int from = 0, block = 0; from < length; block++) {
            int count = Math.min(BLOCK, length - from);
            if ((present[block >>> 6] & (1L << block)) == 0) {
                Arrays.fill(layer, from, from + count, 0f);
            } else {
                System.arraycopy(pages[used / PAGE], used % PAGE, layer, from, count);
                used += count;
            }
            from += count;
        }
    }

    long payloadBytes() {
        long bytes = (long) Long.BYTES * present.length;
        for (float[] page : pages) if (page != null) bytes += (long) Float.BYTES * page.length;
        return bytes;
    }
}
