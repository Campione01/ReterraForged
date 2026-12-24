package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/** Larger-endpoint contacts in CSR order. The forward and reverse arcs of one contact are consecutive. */
final class AdaptiveIncidenceIndex {
    static final int BOTH = 0, IN_ONLY = 1, OUT_ONLY = 2;
    private static final int SHIFT = 7, SIZE = 1 << SHIFT, MASK = SIZE - 1;
    private static final int MIXED = 4, FLAGS_WORDS = SIZE / 16;

    private final int contacts;
    private final AdaptiveIntPages bases, blocks;
    private AdaptiveIntPages words;

    AdaptiveIncidenceIndex(int contacts) {
        this.contacts = contacts;
        int count = Math.ceilDiv(contacts, SIZE);
        bases = new AdaptiveIntPages(count);
        blocks = new AdaptiveIntPages(count);
    }

    static long directoryBytes(int contacts) {
        return 64 + 2 * AdaptiveIntPages.bytes(Math.ceilDiv(contacts, SIZE));
    }

    /** Select the shared directory only if it also fits when every contact is one-way and needs a full ID. */
    static boolean fitsLegacyIndex(int nodes) {
        // Every unordered touching pair uses a corner. At most three other leaves touch each of four corners.
        int limit = (int) Math.min(Integer.MAX_VALUE, Math.min((long) nodes * (nodes - 1) / 2, 12L * nodes));
        int groups = Math.ceilDiv(limit, SIZE);
        long flags = (long) FLAGS_WORDS * groups;
        long maxWords = limit + flags;
        // Page/header counts grow with capacity. Tail alignment can add up to three int words at a shorter length.
        long dataHeaders = AdaptiveIntPages.bytes(maxWords) - 4 * maxWords + 12;
        long overhead = directoryBytes(limit) + 4 * flags + dataHeaders;
        // Both old direction arrays have fixed overhead, in addition to four bytes per directed arc.
        return 8L * groups + 4 * flags <= 4L * (nodes + 1L)
            && overhead <= AdaptiveIntPages.bytes(nodes + 1L) + 2 * AdaptiveIntPages.bytes(0);
    }

    // The graph visits first edge IDs in increasing order, even when their CSR slots are scattered.
    void measure(int slot, int firstEdge, int direction) {
        int group = slot >>> SHIFT;
        if (blocks.get(group) == 0) {
            bases.set(group, direction == BOTH ? firstEdge : firstEdge | Integer.MIN_VALUE);
        } else if (direction != BOTH) {
            int base = bases.get(group);
            if (base >= 0) bases.set(group, base | Integer.MIN_VALUE);
        }
        blocks.set(group, firstEdge + 1);
    }

    /** Repurpose the measured maxima as word offsets. Every full block starts on an eight-word boundary. */
    long layout(SolveControl control) {
        long offset = 0;
        for (int group = 0; group < blocks.length; group++) {
            if ((group & 4095) == 0) control.check();
            int measured = bases.get(group), base = measured & Integer.MAX_VALUE;
            int span = blocks.get(group) - 1 - base;
            int count = Math.min(SIZE, contacts - (group << SHIFT));
            // A short final block pays for a base only when the packed IDs are actually smaller.
            int format = span <= 255 ? 2 : span <= 65535 ? 1 : 0;
            int dataWords = Math.ceilDiv(count, 1 << format);
            if (dataWords + 1 >= count) {
                format = 0;
                dataWords = count;
            }
            bases.set(group, base);
            blocks.set(group, (int) offset | format | (measured < 0 ? MIXED : 0));
            offset += dataWords + (measured < 0 ? FLAGS_WORDS : 0);
        }
        return offset;
    }

    void allocate(long wordCount) { words = new AdaptiveIntPages(wordCount); }

    void put(int slot, int firstEdge, int direction) {
        int group = slot >>> SHIFT, lane = slot & MASK, meta = blocks.get(group), format = meta & 3;
        long start = Integer.toUnsignedLong(meta & ~7);
        if ((meta & MIXED) != 0) {
            if (direction != BOTH) {
                long flagWord = start + (lane >>> 4);
                words.set(flagWord, words.get(flagWord) | (direction << (2 * (lane & 15))));
            }
            start += FLAGS_WORDS;
        }
        long at = start + (lane >>> format);
        if (format == 0) {
            words.set(at, firstEdge);
        } else {
            int shift = (lane & ((1 << format) - 1)) << (5 - format);
            words.set(at, words.get(at) | ((firstEdge - bases.get(group)) << shift));
        }
    }

    int edge(int slot, boolean outgoing) {
        int group = slot >>> SHIFT, lane = slot & MASK, meta = blocks.get(group), format = meta & 3;
        long start = Integer.toUnsignedLong(meta & ~7);
        int add = outgoing ? 1 : 0;
        if ((meta & MIXED) != 0) {
            if (outgoing && ((words.get(start + (lane >>> 4)) >>> (2 * (lane & 15))) & 3) != BOTH) add = 0;
            start += FLAGS_WORDS;
        }
        int word = words.get(start + (lane >>> format));
        return add + switch (format) {
            case 2 -> bases.get(group) + ((word >>> ((lane & 3) << 3)) & 255);
            case 1 -> bases.get(group) + ((word >>> ((lane & 1) << 4)) & 65535);
            default -> word;
        };
    }

    /** Find the next contact carrying this direction, bounded by the current larger leaf's slice. */
    int next(int slot, int end, boolean incoming) {
        while (slot < end) {
            int meta = blocks.get(slot >>> SHIFT);
            if ((meta & MIXED) == 0) return slot;
            long start = Integer.toUnsignedLong(meta & ~7);
            int flags = words.get(start + ((slot & MASK) >>> 4));
            // OUT_ONLY excludes an incoming visit and IN_ONLY excludes an outgoing visit.
            int candidates = ~(flags >>> (incoming ? 1 : 0)) & 0x55555555 & (-1 << (2 * (slot & 15)));
            if (candidates != 0) return Math.min(end, (slot & ~15) + (Integer.numberOfTrailingZeros(candidates) >>> 1));
            int step = 16 - (slot & 15);
            if (end - slot <= step) return end;
            slot += step;
        }
        return end;
    }

    long retainedBytes() { return directoryBytes(contacts) + (words == null ? 0 : AdaptiveIntPages.bytes(words.length)); }
    long payloadBytes() { return bases.payloadBytes() + blocks.payloadBytes() + (words == null ? 0 : words.payloadBytes()); }
}
