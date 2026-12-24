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
        this(empty, emptyReason, stored, statistics, excludedNodes, ContentHash.of(stored));
    }

    private HydrologyResult(boolean empty, String emptyReason, StoredForm stored, Map<String, Object> statistics,
                            int excludedNodes, String contentHash) {
        this.empty = empty;
        this.emptyReason = emptyReason;
        this.stored = stored;
        this.statistics = Collections.unmodifiableMap(statistics);
        this.excludedNodes = excludedNodes;
        this.contentHash = contentHash;
    }

    /** Adds preparation diagnostics without rebuilding or rehashing the same terrain product. */
    public HydrologyResult withDiagnostic(String name, Object value) {
        var diagnostics = new java.util.LinkedHashMap<>(statistics);
        diagnostics.put(java.util.Objects.requireNonNull(name), java.util.Objects.requireNonNull(value));
        return new HydrologyResult(empty, emptyReason, stored, diagnostics, excludedNodes, contentHash);
    }

    /** A reader over the stored form in memory. */
    public FluvialReader reader() {
        return new FluvialReader(stored);
    }

    public HydrologyResult withCurrentStoredFormVersion() {
        StoredForm current = stored.withCurrentVersion();
        return current == stored ? this : new HydrologyResult(empty, emptyReason, current, statistics, excludedNodes);
    }
}
