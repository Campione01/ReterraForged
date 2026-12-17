package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.nio.ByteBuffer;

/** Immutable view of one authenticated page. Both masks refer to the original directed
 * edge IDs. All worker reads are absolute, including the two words of a contact. */
final class AdaptiveContactWindow {
    private static final int SHIFT = CompactAdaptiveGraph.CHECKPOINT_SHIFT;
    private static final int BLOCK = 1 << SHIFT;
    private static final int RECORD = 8 + 12 * BLOCK;
    private final ByteBuffer data;
    private final long[] incoming, repeated;

    static long payload(int edges) { return 16L * (edges >>> SHIFT); }

    static long bytes(int edges) {
        // Page view, map owner, cleaner and 32 slice references, even when a
        // mapping holds only this page. File bytes are charged to the arc lease.
        return 2048L + 2 * AdaptiveLeaves.arrayBytes(8L * (edges >>> SHIFT));
    }

    static AdaptiveContactWindow open(ByteBuffer verified, int edges) {
        if (!verified.isReadOnly() || edges <= 0 || edges % BLOCK != 0
                || verified.limit() != (edges >>> SHIFT) * RECORD) {
            throw new IllegalArgumentException("Expected one complete immutable contact page");
        }
        return new AdaptiveContactWindow(verified, edges >>> SHIFT);
    }

    private AdaptiveContactWindow(ByteBuffer data, int groups) {
        this.data = data;
        incoming = new long[groups];
        repeated = new long[groups];
        for (int group = 0; group < groups; group++) {
            int lastOther = -1, lastPass = 0, lastAnchor = 0;
            long directions = 0, repeats = 0;
            boolean contiguous = true;
            int at = group * RECORD + Integer.BYTES;
            for (int i = 0; i < BLOCK; i++, at += 12) {
                int tagged = data.getInt(at), other = tagged ^ (tagged >> 31);
                int anchor = data.getInt(at + 4) >>> CompactAdaptiveGraph.CROSS_BITS;
                int height = data.getInt(at + 8);
                if (tagged < 0) directions |= 1L << i;
                if (anchor != lastAnchor) {
                    contiguous &= anchor != CompactAdaptiveGraph.WIDE_ANCHOR && anchor == lastAnchor + 1;
                    lastAnchor = anchor;
                } else if (other == lastOther && height == lastPass) {
                    repeats |= 1L << i;
                }
                lastPass = height;
                lastOther = other;
            }
            incoming[group] = directions;
            repeated[group] = contiguous ? repeats : 0;
        }
    }

    private static int offset(int slot) {
        return Integer.BYTES + 12 * slot + ((slot >>> SHIFT) << 3);
    }

    int taggedOther(int slot) { return data.getInt(offset(slot)); }
    int geometry(int slot) { return data.getInt(offset(slot) + 4); }
    int passBits(int slot) { return data.getInt(offset(slot) + 8); }
    long profile(int slot) { return data.getLong(offset(slot) + 4) & (((long) CompactAdaptiveGraph.CROSS_MASK << 32) | 0xffff_ffffL); }
    long incomingMask(int slot) { return incoming[slot >>> SHIFT]; }
    boolean repeatsContact(int slot) { return (repeated[slot >>> SHIFT] & (1L << slot)) != 0; }
}
