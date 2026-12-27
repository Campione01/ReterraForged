package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/**
 * Publication-only support for a deterministic exact base. Planning may precompute pure heights,
 * but only ordered height and finiteness reads consume them or report a sampling failure.
 */
public interface PublicationSurvey extends AdaptiveLakeShore.OwnedBase {
    int PROFILE_BATCH = 1024;

    /** Only a hybrid final placement view requests the additional component proof. */
    default boolean hybrid() { return false; }

    /** Whether the top water block of a river may lie level with a bank, which still holds it. Natural courses allow it. */
    default boolean levelBanks() { return false; }

    /** A rejected channel candidate consumes only its classification. A later numeric
     * use of the same cell, including a cached bank read, must still settle the base. */
    final class Probe {
        public double pending = Double.NaN;
    }

    default double candidateHeight(int x, int z, Probe probe) { return height(x, z); }
    default void consumeCandidate(int x, int z, double blocks) {}

    /** Keep uncovered LIGHT placements at the edge of a row, mask in north, west, east, south order. */
    default void publishEdge(int x, int z, int mask, boolean edit) {}

    /** Valley transects need the exact predicate, never the magnitude. */
    default boolean finiteHeight(int x, int z) { return Double.isFinite(height(x, z)); }

    /** What is known about finiteHeight at a column without reading a height. */
    enum Finite { PROVED, UNPROVEN, UNKNOWN }

    /**
     * Finiteness facts for valley transects that run out of order. A PROVED column answers true in finiteHeight
     * and cannot be refused there. Every other column keeps its ordered read.
     */
    interface RayEvidence extends AutoCloseable {
        RowParallel rows();

        /** At least one. A lane serves one worker at a time. */
        int lanes();

        /**
         * Coordinator, before each batch of probes. An ordered read may have taken storage back since the last one. False when
         * the survey cannot spare it again, and the batch has to be walked in order.
         */
        boolean ready();

        /**
         * Any worker. An UNKNOWN column is registered with the lane and decided by the next settle(). One that is UNKNOWN again
         * after that belongs to the coordinator alone, whose ordered read of it is prepared.
         */
        Finite probe(int lane, int x, int z);

        /** Any worker, after each row. An abandoned row leaves no trace in the publication counters. */
        void row(int lane, boolean finished);

        /** Coordinator, with no worker running. Decides the registered columns and checks the view is still current. */
        void settle();

        /** Coordinator. Returns the borrowed credit and adds the lanes' counters. */
        @Override void close();
    }

    /**
     * Opened once by the coordinator before the transects, or null when each of them has to be walked in order. The
     * survey accounts for its own storage, fixedBytes and laneBytes per lane. It uses credit that it already holds, and asks
     * for an optional grant only when that is spent.
     *
     * A mandatory request, of an ordered read or of another part of the island, may need that credit. The survey then calls
     * withdrawn on the coordinator, within that request and at most once, and closes the evidence. The caller drops what
     * fixedBytes and laneBytes stand for before it returns, and walks all further transects in order.
     */
    default RayEvidence rayEvidence(long fixedBytes, long laneBytes, Runnable withdrawn) { return null; }

    /** Heights that a measurement looks at out of order, ahead of the same ordered reads. Looking consumes nothing. */
    interface HeldHeights extends AutoCloseable {
        RowParallel rows();

        /** At least one. A lane serves one worker at a time. */
        int lanes();

        /** Any worker. The block height that an ordered read of this column would return, or NaN when only that read can tell. */
        double peek(int x, int z);

        /** Coordinator. Returns the borrowed credit. */
        @Override void close();
    }

    /**
     * Opened by the coordinator, or null when heights can only be read in order, others are still open or the survey has no
     * unused credit for these bytes. A peek within the callback of a material batch also finds the heights of that batch.
     *
     * The survey takes the credit back when a request would otherwise be denied, and closes the heights. It then calls withdrawn
     * on the coordinator, within that request and at most once. The caller drops what fixedBytes and laneBytes stand for before
     * it returns, and peeks no more.
     */
    default HeldHeights heldHeights(long fixedBytes, long laneBytes, Runnable withdrawn) { return null; }

    /** Optional ordered replay. A denied page selects a complete second walk. */
    boolean reserve(long bytes);

    /** All replay pages are unreachable after emission or the first denied page. */
    default void releaseReplay() {}

    /** The permanent height plan did not fit. Both walks must use ordered tile batches. */
    default boolean batchProfiles() { return false; }

    default void replayWalk() {}

    /** Reserve the reusable coordinate buffer separately from channel replay. */
    default boolean reserveMaterial(long bytes) { return reserve(bytes); }

    /** Queue this candidate and its four cardinal neighbours without consuming the sample. */
    void request(int x, int z);

    /** Finish all outstanding requests before the first ordered read. */
    void prepare();

    /** A profile can measure any bank beside a wet candidate, including one on a FULL tile. */
    default void profileBatch(int[] coordinates, int used, Runnable read) { materialBatch(coordinates, used, read); }

    /** Prefetch the first used interleaved x,z entries for a synchronous material pass. */
    default void materialBatch(int[] coordinates, int used, Runnable read) { read.run(); }

    /** Start the named survey phase for publication counters. */
    void stage(String name);
}
