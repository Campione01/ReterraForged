package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.BitSet;

/**
 * Heap bytes of the node columns of a solve, for the admission before it and for the ledger while it runs. Whoever owns a solve
 * counts {@link #INPUT} and {@link #SETTLED} for every lattice node. Everything else is counted from the arrays that exist, by the
 * {@code heldBytes} of the class that holds them. So the ledger never counts what is gone or not there yet.
 */
public final class SolverColumns {
    /** Bytes a node of the input: heights before erosion, erodibility, rain, node kind and ownership. */
    public static final int INPUT = 3 * Float.BYTES + 2 * Byte.BYTES;
    /** Bytes a node that stay until the island is stored: heights, flags, receivers and upstream areas. */
    public static final int PUBLISHED = 2 * Float.BYTES + Integer.BYTES + Byte.BYTES;
    /** Bytes a node from the first step to the landforms: those, and the stack with the directions of the D8 links. */
    public static final int SETTLED = PUBLISHED + Integer.BYTES + Byte.BYTES;
    /** Bytes a node that the epochs add at most, all layers aside: base level, topology, step columns, alluvium, the packed rock,
     * and the marks of the touched nodes and of the transaction. */
    public static final int EPOCHS = 2 * Float.BYTES + EpochDrainage.COLUMN_BYTES + EpochColumns.COLUMN_BYTES + 3 * Byte.BYTES;

    private SolverColumns() {}

    /** Heap bytes of the {@link #INPUT} of so many nodes, in regions of this kind. */
    public static long input(long nodes, HeapRegions regions) {
        return INPUT * nodes + 3 * regions.end(Float.BYTES * nodes) + 2 * regions.end(nodes);
    }

    /** As {@link #input}, for {@link #PUBLISHED}. */
    public static long published(long nodes, HeapRegions regions) {
        return PUBLISHED * nodes + 3 * regions.end(Float.BYTES * nodes) + regions.end(nodes);
    }

    /** As {@link #input}, for {@link #SETTLED}. */
    public static long settled(long nodes, HeapRegions regions) {
        return SETTLED * nodes + 4 * regions.end(Float.BYTES * nodes) + 2 * regions.end(nodes);
    }

    static long bytes(float[] column) { return column == null ? 0L : (long) Float.BYTES * column.length; }

    static long bytes(int[] column) { return column == null ? 0L : (long) Integer.BYTES * column.length; }

    static long bytes(short[] column) { return column == null ? 0L : (long) Short.BYTES * column.length; }

    static long bytes(double[] column) { return column == null ? 0L : (long) Double.BYTES * column.length; }

    static long bytes(byte[] column) { return column == null ? 0L : column.length; }

    static long bytes(boolean[] column) { return column == null ? 0L : column.length; }

    static long bytes(BitSet bits) { return bits == null ? 0L : bits.size() / Byte.SIZE; }

    static long bytes(SparseWords column) { return column == null ? 0L : column.retainedBytes(); }
}
