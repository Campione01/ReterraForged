package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Collections;
import java.util.Map;

/**
 * Immutable result of a solve: the stored form (correction raster, final elevation, flags with ownership and landform
 * classes, lake index; channel vectors with width, water level and depth; lake levels), the section-6 statistics and a
 * SHA-256 content hash of the stored form. An empty result (nothing drains to the sea inside the lattice) has no tiles.
 */
public final class HydrologyResult {
    public final boolean empty;
    /** Why the result is empty, or null. */
    public final String emptyReason;
    public final StoredForm stored;
    public final Map<String, Object> statistics;
    public final String contentHash;
    /** LAND nodes excluded because their flow left through OUTSIDE. */
    public final int excludedNodes;

    HydrologyResult(boolean empty, String emptyReason, StoredForm stored, Map<String, Object> statistics, int excludedNodes) {
        this.empty = empty;
        this.emptyReason = emptyReason;
        this.stored = stored;
        this.statistics = Collections.unmodifiableMap(statistics);
        this.excludedNodes = excludedNodes;
        this.contentHash = ContentHash.of(stored);
    }

    /** A reader over the stored form in memory. */
    public FluvialReader reader() {
        return new FluvialReader(stored.header, stored.source(), stored.vectors);
    }
}
