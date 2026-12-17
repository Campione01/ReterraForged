package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Crossing;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Bounds;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Leaf;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Sample;

/** Opt-in for an epoch source that owns ordered proof admission and can isolate worker reads. */
public interface AdaptiveSurfaceBatch extends AdaptiveDrainage.Surface {
    int SIZE = 1024;

    /** Includes a pre-admitted 24 KiB replay packet. No staging allocation survives into graph growth. */
    boolean supportsBatches();

    /** Upper bound for all temporary proof scratch, graph rows and retained evictions in this batch. */
    long batchBytes(int requests);

    /** Only a typed shortage of the optional allocation may select the existing scalar path. */
    default boolean scratchShortage(RuntimeException failure) { return false; }

    /** The first failure, including failures inside one support, is consumed in the original request order. */
    void crossings(RowParallel rows, Leaf[] from, Leaf[] to, Crossing[] base, Crossing[] result,
                   RuntimeException[] errors, int count);

    /** Participating leaves in node order, including fixed outlets. */
    void samples(RowParallel rows, Leaf[] leaves, Sample[] result, RuntimeException[] errors, int count);

    /** A single immutable native epoch with a pure support predicate and the original common datum. */
    interface Stable extends AdaptiveSurfaceBatch {
        boolean changes(Bounds support);
        float baselineElevation(float height);

        /** Bits 1/2 identify unchanged left/right supports. Negative replays a failed speculative predicate on the owner. */
        Crossing classifiedCrossing(Leaf a, Leaf b, Crossing certified, int baselineMask);
        void classifiedCrossings(RowParallel rows, Leaf[] a, Leaf[] b, Crossing[] certified, Crossing[] current,
                                 RuntimeException[] errors, int count, byte[] baselineMask);
        Sample classifiedSample(Leaf leaf, int baselineMask);
        void classifiedSamples(RowParallel rows, Leaf[] leaves, Sample[] current, RuntimeException[] errors,
                               int count, byte[] baselineMask);
        default void recordReads(int classifiedSlots, int numericPasses, int detailedPasses) {}
    }
}
