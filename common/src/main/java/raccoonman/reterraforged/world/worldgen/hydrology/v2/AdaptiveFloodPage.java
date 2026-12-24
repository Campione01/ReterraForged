package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/** A lossless projection of one authenticated arc page. Reverse contacts often share both
 * the larger endpoint and the raw pass bits. Edge ordinals and directions remain independent. */
final class AdaptiveFloodPage {
    private static final int SHIFT = CompactAdaptiveGraph.CHECKPOINT_SHIFT;
    private final long[] records, incoming, anchorChanges;
    private final int[] layout, heightPrefix;
    private final byte[] words;

    private AdaptiveFloodPage(long[] records, long[] incoming, long[] anchorChanges, int[] layout,
                              int[] heightPrefix, byte[] words) {
        this.records = records;
        this.incoming = incoming;
        this.anchorChanges = anchorChanges;
        this.layout = layout;
        this.heightPrefix = heightPrefix;
        this.words = words;
    }

    static long limitBytes(int edges) {
        return bytesFor(edges >>> SHIFT, 8L * edges);
    }

    private static long bytesFor(int groups, long words) {
        return 64 + 3 * AdaptiveLeaves.arrayBytes(8L * groups)
            + 2 * AdaptiveLeaves.arrayBytes(4L * groups) + AdaptiveLeaves.arrayBytes(words);
    }

    long bytes() { return bytesFor(layout.length, words.length); }
    long payload() { return 32L * layout.length + words.length; }

    /** The immutable packed store has verified CRC and copied the three network-order int words per arc. */
    static AdaptiveFloodPage encode(byte[] source, int[] anchors, long allowance) {
        int groups = anchors.length;
        if (bytesFor(groups, 0) > allowance) return null;
        long[] records = new long[groups], incoming = new long[groups], anchorChanges = new long[groups];
        int[] layout = new int[groups], prefix = new int[groups];
        int total = 0;
        for (int group = 0; group < groups; group++) {
            int first = group << SHIFT;
            int anchor = anchors[group] & CompactAdaptiveGraph.CHECKPOINT_ANCHOR;
            int initial = getInt(source, 12 * first + 8);
            int maxDelta = 0, differences = 0, previousOther = -1, previousHeight = 0, previousAnchor = 0;
            long starts = 0, directions = 0, steps = 0;
            boolean contiguous = true;
            for (int i = 0; i < 64; i++) {
                int at = 12 * (first + i);
                int tagged = getInt(source, at), other = tagged ^ (tagged >> 31);
                int height = getInt(source, at + 8);
                int delta = getInt(source, at + 4) >>> CompactAdaptiveGraph.CROSS_BITS;
                if (delta != previousAnchor) {
                    steps |= 1L << i;
                    contiguous &= delta != CompactAdaptiveGraph.WIDE_ANCHOR && delta == previousAnchor + 1;
                    previousAnchor = delta;
                }
                if (tagged < 0) directions |= 1L << i;
                if (other != previousOther || height != previousHeight) starts |= 1L << i;
                maxDelta |= other - anchor;
                differences |= height ^ initial;
                previousOther = other;
                previousHeight = height;
            }
            int endpointWidth = width(maxDelta), heightWidth = width(differences);
            records[group] = starts;
            incoming[group] = directions;
            anchorChanges[group] = steps;
            prefix[group] = heightWidth == 4 ? 0 : (initial & (-1 << (8 * heightWidth)));
            layout[group] = (total << 6) | (endpointWidth << 3) | heightWidth | (contiguous ? 0 : Integer.MIN_VALUE);
            total += Long.bitCount(starts) * (endpointWidth + heightWidth);
        }
        if (bytesFor(groups, total) > allowance) return null;
        byte[] words = new byte[total];
        int out = 0;
        for (int group = 0; group < groups; group++) {
            int code = layout[group], anchor = anchors[group] & CompactAdaptiveGraph.CHECKPOINT_ANCHOR;
            for (long changes = records[group]; changes != 0; changes &= changes - 1) {
                int edge = (group << SHIFT) + Long.numberOfTrailingZeros(changes);
                int tagged = getInt(source, 12 * edge);
                out = write(words, out, (code >>> 3) & 7, (tagged ^ (tagged >> 31)) - anchor);
                out = write(words, out, code & 7, getInt(source, 12 * edge + 8));
            }
        }
        return new AdaptiveFloodPage(records, incoming, anchorChanges, layout, prefix, words);
    }

    private static int width(int value) { return (39 - Integer.numberOfLeadingZeros(value)) >>> 3; }

    static int getInt(byte[] data, int at) {
        return data[at] << 24 | (data[at + 1] & 255) << 16 | (data[at + 2] & 255) << 8 | data[at + 3] & 255;
    }

    private static int write(byte[] data, int at, int width, int word) {
        for (int i = 0; i < width; i++) {
            data[at++] = (byte) word;
            word >>>= 8;
        }
        return at;
    }

    private static int read(byte[] data, int at, int width) {
        if (width == 0) return 0;
        // Keep the original unpadded page size. Mask bytes of the following field only within the array.
        if (at <= data.length - Integer.BYTES) {
            return AdaptivePackedArcWindow.littleEndianWord(data, at) & (-1 >>> ((4 - width) << 3));
        }
        return switch (width) {
            case 1 -> data[at] & 255;
            case 2 -> (data[at] & 255) | (data[at + 1] & 255) << 8;
            default -> (data[at] & 255) | (data[at + 1] & 255) << 8 | (data[at + 2] & 255) << 16;
        };
    }

    boolean incoming(int slot) { return (incoming[slot >>> SHIFT] & (1L << slot)) != 0; }
    long incomingMask(int slot) { return incoming[slot >>> SHIFT]; }

    /** The first slot of every group starts a record. Gapped anchor groups need a full owner lookup. */
    boolean repeatsContact(int slot) {
        int group = slot >>> SHIFT;
        return layout[group] >= 0 && ((records[group] | anchorChanges[group]) & (1L << slot)) == 0;
    }

    /** A gapped group uses the graph's original monotone owner offsets. */
    int anchorDelta(int slot) {
        int group = slot >>> SHIFT;
        return layout[group] < 0 ? -1 : Long.bitCount(anchorChanges[group] & through(slot));
    }

    private static long through(int slot) { return -1L >>> (63 - (slot & 63)); }

    /** High word is the unsigned larger-endpoint delta from the group's first anchor. */
    long otherAndPass(int slot) {
        int group = slot >>> SHIFT, code = layout[group];
        int endpointWidth = (code >>> 3) & 7, heightWidth = code & 7;
        int index = Long.bitCount(records[group] & through(slot)) - 1;
        int at = ((code & Integer.MAX_VALUE) >>> 6) + index * (endpointWidth + heightWidth);
        int other = read(words, at, endpointWidth);
        int height = heightPrefix[group] | read(words, at + endpointWidth, heightWidth);
        return ((long) other << 32) | Integer.toUnsignedLong(height);
    }

    /** When the smaller endpoint is the predecessor, its ID already comes from the anchor index. */
    int passBits(int slot) {
        int group = slot >>> SHIFT, code = layout[group];
        int heightWidth = code & 7;
        if (heightWidth == 0) return heightPrefix[group];
        int endpointWidth = (code >>> 3) & 7;
        int end = ((code & Integer.MAX_VALUE) >>> 6)
            + Long.bitCount(records[group] & through(slot)) * (endpointWidth + heightWidth);
        return heightPrefix[group] | read(words, end - heightWidth, heightWidth);
    }

}
