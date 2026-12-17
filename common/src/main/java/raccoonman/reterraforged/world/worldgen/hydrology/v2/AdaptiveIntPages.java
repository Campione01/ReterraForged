package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/** Fixed-capacity ordinal slots for the sampling index and temporary terminal dictionary. */
final class AdaptiveIntPages {
    private static final int SHIFT = 14, SLOTS = 1 << SHIFT, MASK = SLOTS - 1;
    final long length;
    private final int[][] pages;

    AdaptiveIntPages(long length) {
        this.length = length;
        pages = new int[Math.toIntExact(Math.ceilDiv(length, SLOTS))][];
        for (int page = 0; page < pages.length; page++) {
            pages[page] = new int[(int) Math.min(SLOTS, length - ((long) page << SHIFT))];
        }
    }

    int get(long index) { return pages[(int) (index >>> SHIFT)][(int) index & MASK]; }
    void set(long index, int value) { pages[(int) (index >>> SHIFT)][(int) index & MASK] = value; }
    long payloadBytes() { return Integer.BYTES * length; }

    static long bytes(long length) {
        long full = length >>> SHIFT, tail = length & MASK;
        return 48 + AdaptiveLeaves.arrayBytes(8L * Math.ceilDiv(length, SLOTS))
            + full * AdaptiveLeaves.arrayBytes(4L * SLOTS)
            + (tail == 0 ? 0 : AdaptiveLeaves.arrayBytes(4L * tail));
    }
}
