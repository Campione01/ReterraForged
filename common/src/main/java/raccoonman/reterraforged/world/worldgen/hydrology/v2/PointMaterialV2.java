package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.List;

/** Appended R25 material detail. Existing v1 point and material identifiers are preserved. */
public final class PointMaterialV2 {
    public static final int VERSION = 2;
    public static final int BARE_BEDROCK_BED = 10;

    private PointMaterialV2() {}

    public enum Side {
        NORTH(0), WEST(1), EAST(2), SOUTH(3);

        public final int code;
        Side(int code) { this.code = code; }
    }

    public record Layer(int bottomY, int topY, int materialCode, long source) {
        public Layer { validate(bottomY, topY, materialCode, source); }
    }

    public record FaceSpan(Side side, int bottomY, int topY, int materialCode, long source) {
        public FaceSpan {
            java.util.Objects.requireNonNull(side, "side");
            validate(bottomY, topY, materialCode, source);
        }
    }

    /** Borrow for one checked point query. Heights are placed integer levels and spans are inclusive. */
    public interface Detail {
        int surfaceCode();
        int surfaceDepth();
        long surfaceSource();
        int layerCount();
        Layer layer(int at);
        int faceSpanCount();
        FaceSpan faceSpan(int at);
    }

    public static int surfaceCode(Round6Contracts.Material material, boolean bareBedrock, Round6Contracts.WetKind wet) {
        if (!bareBedrock) return material.code;
        if (wet != Round6Contracts.WetKind.RIVER && wet != Round6Contracts.WetKind.OPEN_BRANCH) {
            throw new IllegalArgumentException("bare bedrock bed requires an active wet course");
        }
        return BARE_BEDROCK_BED;
    }

    /** Validate an emitted column against the actual dimension and the placed ground it exposes. */
    public static void check(int minY, int maxYExclusive, int solidTopY, List<Layer> layers, List<FaceSpan> spans) {
        if (minY >= maxYExclusive || solidTopY < minY || solidTopY >= maxYExclusive) {
            throw new IllegalArgumentException("invalid placed column bounds");
        }
        long previous = (long) minY - 1;
        for (var layer : layers) {
            if (layer.bottomY() <= previous || layer.topY() > solidTopY) {
                throw new IllegalArgumentException("material layers are unsorted, overlapping or outside the column");
            }
            previous = layer.topY();
        }
        int side = -1;
        previous = (long) minY - 1;
        for (var span : spans) {
            if (span.side().code != side) {
                if (span.side().code < side) throw new IllegalArgumentException("unsorted cardinal faces");
                side = span.side().code;
                previous = (long) minY - 1;
            }
            if (span.bottomY() <= previous || span.topY() > solidTopY) {
                throw new IllegalArgumentException("face spans are unsorted, overlapping or outside the column");
            }
            previous = span.topY();
        }
    }

    private static void validate(int bottomY, int topY, int code, long source) {
        if (bottomY == Round6Contracts.NO_Y || bottomY > topY || code <= Round6Contracts.Material.BASE.code
            || code > BARE_BEDROCK_BED || source < Round6Contracts.NO_KEY
            || (code != BARE_BEDROCK_BED && source == Round6Contracts.NO_KEY)) {
            throw new IllegalArgumentException("invalid material span");
        }
    }
}
