package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Objects;
import raccoonman.reterraforged.world.worldgen.hydrology.rill.RillPlan;

import static raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.*;

/** Four read-only preview layers and separate solid/fluid geometry from one ready point reader. */
public final class PreviewProjection {
    /** The signed distance to the edge, in blocks, of a column in an old channel that stores none: well inside. */
    private static final double INSIDE_OLD_CHANNEL = -6.0;
    /** The width in blocks no river outgrows before its mouth. */
    public static final double WIDEST_CHANNEL = WidthLaw.MAX_WIDTH_BLOCKS;

    private PreviewProjection() {}

    /** The width in blocks of a river with this catchment in square blocks, weighted by runoff. */
    public static double channelWidth(double runoffArea) {
        return WidthLaw.hydraulicWidth(runoffArea);
    }

    /** The water of a sampled point as the world has it. A point itself knows no arm of a mouth, since the solver reads points before it lays any. */
    public static WetKind water(PointFacts point, FluvialReader.PointDetail detail) {
        var sample = detail.materialSample();
        return sample.landform == BlockSample.DELTA_ARM && Double.isFinite(sample.water) ? WetKind.RIVER : point.wet;
    }

    /** Coarse flow has no terrain tile. Use the ownership node's side of the sea and its raw height where stored.
     * Without a height the waterline only classifies the column, it is not a measured floor. */
    public static double flowBase(FluvialReader reader, int x, int z) {
        var h = reader.h;
        double u = (x - h.originX) * reader.invSpacing, v = (z - h.originZ) * reader.invSpacing;
        if (u < 0 || v < 0 || u >= h.width || v >= h.height) return h.seaLevel;
        int tx = (int) u / StoredForm.TILE, tz = (int) v / StoredForm.TILE;
        var tile = reader.tiles.tile(tx, tz);
        if (tile == null) return h.seaLevel;
        int i = (int) (u + 0.5) - tx * StoredForm.TILE + StoredForm.APRON_LO;
        int j = (int) (v + 0.5) - tz * StoredForm.TILE + StoredForm.APRON_LO;
        int node = j * StoredForm.EDGE + i;
        double base = tile.zFinal == null ? h.seaLevel
            : tile.zFinal[node] * StoredForm.Z_QUANTUM - tile.dz[node] * StoredForm.DZ_QUANTUM;
        return (tile.flags[node] & StoredForm.OCEAN) != 0
            ? Math.min(base, h.seaLevel - StoredForm.Z_QUANTUM) : Math.max(base, h.seaLevel);
    }

    public enum Status { READY, STALE, CANCELLED, NO_RESULT }

    public record Identity(String contentHash, long generation, String snapshotKey) {
        Identity(String contentHash, long generation) { this(contentHash, generation, contentHash); }

        public Identity {
            if (contentHash == null || contentHash.isBlank() || generation < 0 || snapshotKey == null || snapshotKey.isBlank()) {
                throw new IllegalArgumentException("Invalid preview identity");
            }
        }
    }

    public record Request(Status status, Identity identity) {
        public Request {
            Objects.requireNonNull(status, "status");
            if (status == Status.READY) Objects.requireNonNull(identity, "ready identity");
        }
    }

    @FunctionalInterface
    public interface RawBase {
        double at(int x, int z);
    }

    /** A caller-owned sampling scope for one explicitly requested frame. */
    public interface Frame extends AutoCloseable {
        boolean sample(Request request, int x, int z, Pixel pixel);
        @Override void close();
    }

    /** One caller-owned sample can feed both preview views. */
    public static final class Pixel {
        final PointFacts point = new PointFacts();
        private FluvialReader.PointDetail production;
        private BlockSample surface;
        private long glacier;
        /** The rule of the world that is shown, {@code Levels.barFront}. The caller sets it; {@link #clear} leaves it alone. */
        public boolean barFront;
        Identity identity;
        int solidY, waterY;
        double erosionDepth, deposited, relictEdge;
        long relict;
        private long depositSource;
        Valley valley;
        Material legend;

        public Pixel() { clear(); }

        public void clear() {
            identity = null;
            surface = null;
            glacier = 0;
            point.reset(Double.NaN);
            solidY = waterY = NO_Y;
            erosionDepth = deposited = 0;
            relictEdge = Double.NaN;
            relict = NO_KEY;
            depositSource = NO_KEY;
            valley = Valley.NONE;
            legend = Material.BASE;
        }

        public PointFacts facts() { return point; }
        public Identity identity() { return identity; }
        public int solidY() { return solidY; }
        public long glacier() { return glacier; }
        public int waterY() { return waterY; }
        public double erosionDepth() { return erosionDepth; }
        public double deposited() { return deposited; }
        public long depositSource() { return depositSource; }
        public long relict() { return relict; }
        public double relictEdge() { return relictEdge; }
        public Valley valley() { return valley; }
        public Material legend() { return legend; }

        /** Read-only until the next sample. Null unless this point belongs to a landmass with river cover. */
        public BlockSample surface() { return surface; }
    }

    /** Provisional facts use a reconstructed raw height, without placement cuts. */
    public static boolean sample(Identity identity, Request request, RawBase base, FluvialReader reader,
                                 Quantizer quantizer, int x, int z, Pixel out) {
        return sample(identity, request, base, reader, null, quantizer, x, z, out);
    }

    public static boolean sample(Identity identity, Request request, RawBase base, FluvialReader reader,
                                 RillPlan placement, Quantizer quantizer, int x, int z, Pixel out) {
        return sample(identity, request, base, reader, placement, false, quantizer, x, z, out);
    }

    public static boolean sample(Identity identity, Request request, RawBase base, FluvialReader reader,
                                 RillPlan placement, boolean snowy, Quantizer quantizer, int x, int z, Pixel out) {
        return sample(identity, request, base, reader, placement, snowy, quantizer, x, z, out, FilterMark.Divide.NONE);
    }

    public static boolean sample(Identity identity, Request request, RawBase base, FluvialReader reader,
                                 RillPlan placement, boolean snowy, Quantizer quantizer, int x, int z, Pixel out,
                                 FilterMark.Divides divides) {
        out.clear();
        if (request.status != Status.READY || !identity.equals(request.identity)) return false;
        double raw = base.at(x, z);
        if (!Double.isFinite(raw)) return false;
        if (out.production == null) out.production = new FluvialReader.PointDetail();
        out.production.materialSample().barFront = out.barFront;
        out.glacier = reader.samplePreviewPoint(x, z, raw, out.point, out.production, quantizer, placement, snowy, divides);
        if (!out.point.owned) return false;
        if (Double.doubleToLongBits(raw) != Double.doubleToLongBits(out.point.rawGround)) {
            throw new IllegalStateException("Point and preview have different post-filter inputs");
        }
        out.depositSource = out.production.depositSource;
        if (reader.header().read.riverSurface) out.surface = out.production.materialSample();
        finish(identity, out);
        return true;
    }

    /** The plan supplies block tops directly, after the underlying column and its section have been read. */
    static void applyRill(RillPlan.Column rill, PointFacts out, FluvialReader.PointDetail detail) {
        if (rill == null) return;
        out.ground = out.solidTopY = rill.bedY();
        out.wet = rill.isWet() ? WetKind.RIVER : WetKind.DRY;
        out.bedY = rill.isWet() ? rill.bedY() : NO_Y;
        out.waterY = rill.isWet() ? rill.waterY() : NO_Y;
        detail.channelWidth = Double.NaN;
        detail.bed = rill.isWet() ? rill.bedY() : Double.NaN;
        detail.water = rill.isWet() ? rill.waterY() : Double.NaN;
    }

    private static void finish(Identity identity, Pixel out) {
        out.identity = identity;
        out.solidY = out.point.solidTopY;
        out.waterY = out.point.waterY;
        out.erosionDepth = out.point.erosionDepth();
        out.deposited = out.point.retainedDeposit;
        out.valley = out.point.valley;
        out.legend = out.point.material;
        for (int i = 0; i < out.point.count(); i++) {
            if (out.point.kind(i) != Membership.RELICT) continue;
            double edge = out.production.membershipSignedEdge(i);
            if (out.relict == NO_KEY || Double.isFinite(edge) && (!Double.isFinite(out.relictEdge) || edge < out.relictEdge)) {
                out.relict = out.point.id(i);
                out.relictEdge = edge;
            }
        }
        // Only the full mode has a history with relics. The loops a river has cut off, in both modes, are streams of the vectors.
        if (out.relict == NO_KEY && out.production.materialSample().relict >= 0) {
            out.relict = out.production.materialSample().relict;
            out.relictEdge = INSIDE_OLD_CHANNEL;
        }
    }
}

