package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/**
 * Node columns for what follows the last epoch of a solve: the channel network and then every pack of its stored form.
 * {@link ErosionState#packColumns} holds the set in that time. The step columns of the epochs become these, so the heap does not have
 * to grow for new ones while it still holds what the epochs left. A column that nobody passed on is made at its first use. Its values
 * are arbitrary. Coordinator only.
 */
final class PackColumns {
    private final int size;
    private float[] heights, changes;
    private int[] streams, places;
    private int[] routing;
    private byte[] flags, details;

    PackColumns(int size) { this.size = size; }

    /** Between epochs and extraction the lookup columns are idle. The first descent overwrites every rank.
     * While lent, the topology's geometric column carries the charge. */
    static int[] ranks(ErosionState state) {
        var bank = state.packColumns;
        if (bank == null || bank.streams == null || !RiverPieces.table()) return new int[state.lattice.size];
        bank.routing = bank.streams;
        bank.streams = null;
        return bank.routing;
    }

    static void routed(ErosionState state, EpochDrainage topology) {
        var bank = state.packColumns;
        if (bank == null || bank.routing == null) return;
        topology.retireRouting();
        bank.streams = bank.routing;
        bank.routing = null;
    }

    /** Final heights, for the network and for a pack. */
    float[] heights() { return heights == null ? heights = new float[size] : heights; }

    /** The second column of floats of a pack. */
    float[] changes() { return changes == null ? changes = new float[size] : changes; }

    /** The stream of a node, for the network. */
    int[] streams() { return streams == null ? streams = new int[size] : streams; }

    /** The place of a node in its stream, for the network. */
    int[] places() { return places == null ? places = new int[size] : places; }

    byte[] flags() { return flags == null ? flags = new byte[size] : flags; }

    /** The second column of bytes of a pack. */
    byte[] details() { return details == null ? details = new byte[size] : details; }

    /** Heap bytes of the columns that exist. */
    long heldBytes(HeapRegions regions) {
        return regions.bytes(heights) + regions.bytes(changes) + regions.bytes(streams) + regions.bytes(places) + regions.bytes(flags)
            + regions.bytes(details);
    }

    /** The network is drawn. No pack looks up streams. */
    void dropLookups() { streams = places = null; }

    /** A column that its owner no longer uses, or null. One that does not fit a node each, or a third of its kind, is left to the
     * collector. */
    void take(float[] column) {
        if (column == null || column.length != size) return;
        if (heights == null) heights = column;
        else if (changes == null) changes = column;
    }

    /** As {@link #take(float[])}. */
    void take(int[] column) {
        if (column == null || column.length != size) return;
        if (streams == null) streams = column;
        else if (places == null) places = column;
    }

    /** As {@link #take(float[])}. */
    void take(byte[] column) {
        if (column == null || column.length != size) return;
        if (flags == null) flags = column;
        else if (details == null) details = column;
    }
}
