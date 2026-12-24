package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.BitSet;
import java.util.concurrent.atomic.AtomicLongArray;

/** One bit per regular control. Workers may set bits side by side, reading needs a barrier after the last of them. */
final class CellBits {
    private final AtomicLongArray words;

    CellBits(int cells) { words = new AtomicLongArray(words(cells)); }

    static int words(int cells) { return Math.ceilDiv(cells, Long.SIZE); }
    static long payload(int cells) { return (long) Long.BYTES * words(cells); }

    boolean get(int p) { return (words.getPlain(p >>> 6) & 1L << p) != 0; }
    int words() { return words.length(); }
    long word(int w) { return words.getPlain(w); }
    void set(int p) { or(p >>> 6, 1L << p); }

    void or(int w, long bits) {
        long old = words.getPlain(w);
        while ((old | bits) != old) {
            long seen = words.compareAndExchange(w, old, old | bits);
            if (seen == old) return;
            old = seen;
        }
    }

    /** Adds these bits to {@code target} on one thread, over two transient copies of {@link #payload} bytes. */
    void addTo(BitSet target) {
        var copy = new long[words()];
        for (int w = 0; w < copy.length; w++) copy[w] = word(w);
        target.or(BitSet.valueOf(copy));
    }
}
