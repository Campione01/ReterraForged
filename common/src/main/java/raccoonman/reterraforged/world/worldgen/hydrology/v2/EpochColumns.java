package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;

/**
 * One set of node columns for everything in a fixed epoch that needs one value per node for a while: the steps, the transaction
 * and the epoch's regular flow use them one after another. {@link ErosionState#epochColumns} holds the set while the epochs run.
 * A column is allocated at its first use and holds arbitrary values for its next user, except the marks, which every step
 * leaves clear. Only the coordinator may ask for a column.
 */
final class EpochColumns {
    /** Bytes a node of the whole set, and of the three columns that a flow can borrow. */
    static final int COLUMN_BYTES = 4 * Integer.BYTES + Byte.BYTES, LENT_BYTES = 2 * Integer.BYTES + Byte.BYTES;
    private final int size;
    private boolean lendsToFlow;
    private float[] heights, shape;
    private int[] nodes, ids;
    private byte[] marks;
    private boolean lent;

    /** {@code lendsToFlow} must be false when a flow outlives its epoch. That flow then needs columns of its own. */
    EpochColumns(int size, boolean lendsToFlow) {
        this.size = size;
        this.lendsToFlow = lendsToFlow;
    }

    EpochColumns(int size, float[] heights, byte[] marks) {
        this(size, false);
        this.heights = heights;
        this.marks = marks;
    }

    /** One float per node. The flow has it from its solve to the end of the epoch. */
    float[] heights() {
        checkNotLent();
        return heights == null ? heights = new float[size] : heights;
    }

    /** One int per node. The flow has it from its solve to the end of the epoch. */
    int[] ids() {
        checkNotLent();
        return ids == null ? ids = new int[size] : ids;
    }

    /** One byte per node, all zero. The flow has it from its solve to the end of the epoch. */
    byte[] marks() {
        checkNotLent();
        return marks == null ? marks = new byte[size] : marks;
    }

    /** One int per node, never lent. */
    int[] nodes() { return nodes == null ? nodes = new int[size] : nodes; }

    /** One float per node, never lent. From the shape snapshot to the commit it belongs to the transaction. */
    float[] shape() { return shape == null ? shape = new float[size] : shape; }

    /** Whether the regular flow takes heights, ids and marks for its surface instead of allocating them. */
    boolean lendsToFlow() { return lendsToFlow; }

    /** The flow starts to write the columns it took. Nobody else can ask for them before {@link #reclaim}. */
    void lend() { lent = lendsToFlow; }

    /** Heap bytes of the columns that are not in the payload of the graph. The three that the flow borrows are, from the first to
     * the last epoch and also while a step has them. */
    long heldBytes(HeapRegions regions) {
        long own = regions.bytes(nodes) + regions.bytes(shape);
        return lendsToFlow ? own : own + regions.bytes(heights) + regions.bytes(ids) + regions.bytes(marks);
    }

    /** Heap bytes of the columns that nobody has asked for yet, without those that the payload of the graph contains. */
    long missingBytes(HeapRegions regions) {
        long own = 2 * regions.bytes((long) Integer.BYTES * size);
        return (lendsToFlow ? own : own + lentBytes(size, regions)) - heldBytes(regions);
    }

    /** Heap bytes of the three columns that a flow can borrow. */
    static long lentBytes(int size, HeapRegions regions) {
        return 2 * regions.bytes((long) Integer.BYTES * size) + regions.bytes(size);
    }

    /** Start of an epoch. The flow of the previous one is finished and its values go. */
    void reclaim() {
        if (!lent) return;
        lent = false;
        if (marks != null) Arrays.fill(marks, (byte) 0);
    }

    /** After the last epoch. Its flow stays in use and keeps what it took. The set goes on with the shape column as heights. */
    void endEpochs() {
        lendsToFlow = false;
        if (!lent) return;
        heights = shape;
        shape = null;
        ids = null;
        marks = null;
        lent = false;
    }

    /** After the last user of the steps: every column that the flow does not hold goes to the steps behind the epochs. */
    void passOn(PackColumns next) {
        checkNotLent();
        next.take(heights);
        next.take(shape);
        next.take(nodes);
        next.take(ids);
        next.take(marks);
        heights = shape = null;
        nodes = ids = null;
        marks = null;
    }

    private void checkNotLent() {
        if (lent) throw new IllegalStateException("the flow of this epoch holds the column");
    }
}
