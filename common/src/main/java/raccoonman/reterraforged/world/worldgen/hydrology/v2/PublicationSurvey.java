package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/**
 * Publication-only support for a deterministic exact base. Planning may precompute pure heights,
 * but only ordered height and finiteness reads consume them or report a sampling failure.
 */
public interface PublicationSurvey extends AdaptiveLakeShore.OwnedBase {
    int PROFILE_BATCH = 1024;

    /** Only a hybrid final placement view requests the additional component proof. */
    default boolean hybrid() { return false; }

    /** A rejected channel candidate consumes only its classification. A later numeric
     * use of the same cell, including a cached bank read, must still settle the base. */
    final class Probe {
        public double pending = Double.NaN;
    }

    default double candidateHeight(int x, int z, Probe probe) { return height(x, z); }
    default void consumeCandidate(int x, int z, double blocks) {}

    /** Valley transects need the exact predicate, never the magnitude. */
    default boolean finiteHeight(int x, int z) { return Double.isFinite(height(x, z)); }

    /** Optional ordered replay. A denied page selects a complete second walk after global resolution. */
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

    /** Prefetch the first used interleaved x,z entries for a synchronous profile or material pass. */
    default void materialBatch(int[] coordinates, int used, Runnable read) { read.run(); }

    /** Start the named survey phase for publication counters. */
    void stage(String name);
}
