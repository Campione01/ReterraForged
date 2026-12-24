package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Objects;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Bounds;

/** Single-layer borrow of a producer's height query. Reading never grants write or consumption rights. */
public final class SurfaceView {
    public enum Layer {
        RAW, CONVERTED, FILTER_INPUT, AFTER_DROPLETS, FILTERED, EPOCH_GROUND, ROUTING, PROJECTED,
        PUBLICATION_BASE, INITIAL_PRODUCT, PROVISIONAL_REPAIR, COMPOSED, PUBLISHED
    }
    public enum Unit { NORMALIZED_FLOAT, BLOCKS_FLOAT, BLOCKS_DOUBLE, SOLID_TOP_Y }

    /** Content identity for raw heights only. Ownership and the current page lease are checked separately. */
    public record RawPage(ChangeSet.Terrain terrain, Bounds bounds, Unit unit) {
        public RawPage {
            Objects.requireNonNull(terrain);
            Objects.requireNonNull(bounds);
            if (unit != Unit.NORMALIZED_FLOAT) throw new IllegalArgumentException("Expected raw float bits");
        }
    }

    public enum Stage { SAMPLING, EVOLUTION, SHORE, FINAL, Q4_TRIAL, Q4_FINAL, PUBLISHED }

    /** Filter and publication dependencies. The layout includes tile dimensions and boundary rules. */
    public record Context(Stage stage, String ownerKey, String overlayHash, String filterVersion, String layout,
                          int halo, String publicationMode, long publicationVersion, long markerVersion, long datumBits) {
        public Context {
            Objects.requireNonNull(stage);
            if (ownerKey.isBlank() || overlayHash.isBlank() || filterVersion.isBlank() || layout.isBlank()
                    || halo < 0 || publicationMode.isBlank() || publicationVersion < 0 || markerVersion < 0)
                throw new IllegalArgumentException("Incomplete height context");
        }
    }

    /** The producer increments pageGeneration before recycling a slot, even within one surface version. */
    public record Key(ChangeSet.Revision revision, Layer layer, Unit unit, Context context, long pageGeneration) {
        public Key {
            Objects.requireNonNull(revision);
            Objects.requireNonNull(layer);
            Objects.requireNonNull(unit);
            Objects.requireNonNull(context);
            if (layer == Layer.RAW && unit != Unit.NORMALIZED_FLOAT)
                throw new IllegalArgumentException("Converted value in raw slot");
            if (pageGeneration < 0) throw new IllegalArgumentException("Negative page generation");
        }
    }

    @FunctionalInterface
    public interface Heights {
        /** Unsigned low 32 bits for float/int sites. No unit conversion or NaN normalization. */
        long bitsAt(int worldX, int worldZ);

        /** Partially populated pages consult their actual validity bitmap without computing a miss. */
        default boolean valid(int worldX, int worldZ) { return true; }
    }

    private final ChangeSet.Lease lease;
    private final Key key;
    private final Bounds bounds;
    private final Heights heights;

    /** The owner keeps the supplied page pinned through the read barrier. */
    public SurfaceView(ChangeSet.Lease lease, Key key, Bounds bounds, Heights heights) {
        lease.revision().require(key.revision);
        this.lease = lease;
        this.key = key;
        this.bounds = Objects.requireNonNull(bounds);
        this.heights = Objects.requireNonNull(heights);
    }

    public Key key() {
        lease.revision();
        return key;
    }

    /** A filtered or trial page cannot supply a raw-cache lookup, even if values happen to match. */
    public RawPage rawPage() {
        if (key().layer != Layer.RAW) throw new IllegalStateException("Not a raw height page");
        return new RawPage(key.revision.identity().terrain(), bounds, key.unit);
    }

    public boolean valid(Key expected, int x, int z) {
        if (!key().equals(expected)) throw new IllegalStateException("Different height layer, unit or generation");
        return bounds.contains(x, z) && heights.valid(x, z);
    }

    public long bitsAt(Key expected, int x, int z) {
        if (!key().equals(expected)) throw new IllegalStateException("Different height layer, unit or generation");
        if (!bounds.contains(x, z)) throw new IndexOutOfBoundsException("Outside height support");
        if (!heights.valid(x, z)) throw new IllegalStateException("Height not computed");
        return heights.bitsAt(x, z);
    }
}
