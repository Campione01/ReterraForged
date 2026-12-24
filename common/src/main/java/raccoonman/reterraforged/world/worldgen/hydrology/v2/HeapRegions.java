package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/**
 * What a heap leaves empty behind a large array. G1 gives an array of more than half a region whole regions of its own. The rest of the
 * last one holds nothing else until the array goes, and the heap counts it as used. A column of 8.5 million floats has 34 MB and takes 67
 * MB from a heap with regions of 32 MiB, which common launchers set. Whoever tells an account how much heap it needs or holds counts such
 * columns with their ends.
 *
 * @param regionBytes size of a region, or 0 for a heap that gives an array no more than its size
 */
public record HeapRegions(long regionBytes) {
    public static final HeapRegions NONE = new HeapRegions(0L);
    private static final int HEADER_BYTES = 16, ALIGNMENT = 8;

    public HeapRegions {
        if (regionBytes < 0L) throw new IllegalArgumentException("Negative region size " + regionBytes);
    }

    /** Heap bytes that stay empty behind an array with this many bytes of values. */
    public long end(long payload) {
        if (regionBytes == 0L) return 0L;
        long size = HEADER_BYTES + Math.ceilDiv(payload, ALIGNMENT) * ALIGNMENT;
        return 2 * size <= regionBytes ? 0L : Math.ceilDiv(size, regionBytes) * regionBytes - size;
    }

    /** The values with that end, as the figures of what exists count an array. */
    public long bytes(long payload) { return payload + end(payload); }

    /** The same with the header and its alignment, as the figures of what is about to be made count it. */
    public long array(long payload) { return AdaptiveLeaves.arrayBytes(payload) + end(payload); }

    /** {@link #bytes(long)} of a column, 0 for null. */
    long bytes(float[] column) { return bytes(SolverColumns.bytes(column)); }

    long bytes(int[] column) { return bytes(SolverColumns.bytes(column)); }

    long bytes(short[] column) { return bytes(SolverColumns.bytes(column)); }

    long bytes(byte[] column) { return bytes(SolverColumns.bytes(column)); }

    long bytes(boolean[] column) { return bytes(SolverColumns.bytes(column)); }
}
