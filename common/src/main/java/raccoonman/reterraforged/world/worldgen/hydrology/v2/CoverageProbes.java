package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Kind;

/**
 * Worker-safe checks of single columns for the coverage publication of one {@link AdaptiveDrainage.Source} that also offers
 * {@link AdaptiveSamplingRows}. Preparation side only. The source itself stays with the solving thread.
 */
public interface CoverageProbes {
    /** Bytes one open probe holds, including what a single call allocates. */
    long probeBytes();

    /** The most workers of the source's pool that can ever run at once, also after a live allowance has grown. */
    int workers();

    /** Called by a worker. The probe is private to its caller and never null. */
    Probe open();

    /**
     * Called by the solving thread once the workers' product is complete, with its number of leaves. A publication that fell
     * back to the solving thread never calls it.
     */
    void published(int leaves);

    @FunctionalInterface
    interface Probe {
        /**
         * True certifies that {@code exactSample(x, z)} returns this column with the given census kind, a finite elevation, a
         * valid runoff and no terminal. False decides nothing: the solving thread then asks the source itself, which also names
         * every refusal in canonical order. Coordinates are blocks inside the source's bounds.
         */
        boolean plain(int x, int z, Kind kind);
    }
}
