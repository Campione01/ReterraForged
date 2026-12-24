package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Objects;

import static raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.*;

/** Four read-only preview layers and separate solid/fluid geometry from one ready point reader. */
public final class PreviewProjection {
    private PreviewProjection() {}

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

    @FunctionalInterface
    interface Facts {
        /** May populate optional detail from the same immutable form and in membership order. */
        void sample(int x, int z, double raw, PointFacts point, PointMembershipIndex.Detail detail);
    }

    record Snapshot(Identity identity, RawBase base, Facts reader) {
        Snapshot {
            Objects.requireNonNull(identity, "identity");
            Objects.requireNonNull(base, "base");
            Objects.requireNonNull(reader, "reader");
        }
    }

    /** One caller-owned sample can feed both preview views. */
    public static final class Pixel {
        final PointFacts point = new PointFacts();
        final PointMembershipIndex.Detail detail = new PointMembershipIndex.Detail();
        private FluvialReader.PointDetail production;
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
            point.reset(Double.NaN);
            detail.reset();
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
        public int waterY() { return waterY; }
        public double erosionDepth() { return erosionDepth; }
        public double deposited() { return deposited; }
        public long depositSource() { return depositSource; }
        public long relict() { return relict; }
        public double relictEdge() { return relictEdge; }
        public Valley valley() { return valley; }
        public Material legend() { return legend; }
    }

    static boolean sample(Snapshot snapshot, Request request, int x, int z, Pixel out) {
        out.clear();
        if (request.status != Status.READY || snapshot == null || !snapshot.identity.equals(request.identity)) return false;
        double raw = snapshot.base.at(x, z);
        snapshot.reader.sample(x, z, raw, out.point, out.detail);
        if (Double.doubleToLongBits(raw) != Double.doubleToLongBits(out.point.rawGround)) {
            throw new IllegalStateException("Point and preview have different post-filter inputs");
        }
        if (out.detail.count() != 0 && out.detail.count() != out.point.count()) {
            throw new IllegalStateException("Preview membership details do not match their point");
        }
        finish(snapshot.identity, out, false);
        return true;
    }

    /** The reader uses the same exact solid/fluid projection as world placement. */
    public static boolean sample(Identity identity, Request request, RawBase base, FluvialReader reader,
                                 Quantizer quantizer, int x, int z, Pixel out) {
        out.clear();
        if (request.status != Status.READY || !identity.equals(request.identity)) return false;
        double raw = base.at(x, z);
        if (!Double.isFinite(raw)) return false;
        if (out.production == null) out.production = new FluvialReader.PointDetail();
        reader.samplePoint(x, z, raw, out.point, out.production, quantizer);
        if (!out.point.owned) return false;
        if (Double.doubleToLongBits(raw) != Double.doubleToLongBits(out.point.rawGround)) {
            throw new IllegalStateException("Point and preview have different post-filter inputs");
        }
        out.depositSource = out.production.depositSource;
        finish(identity, out, true);
        return true;
    }

    private static void finish(Identity identity, Pixel out, boolean production) {
        out.identity = identity;
        out.solidY = out.point.solidTopY;
        out.waterY = out.point.waterY;
        out.erosionDepth = out.point.erosionDepth();
        out.deposited = out.point.retainedDeposit;
        out.valley = out.point.valley;
        out.legend = out.point.material;
        for (int i = 0; i < out.point.count(); i++) {
            if (out.point.kind(i) != Membership.RELICT) continue;
            double edge = production ? out.production.membershipSignedEdge(i)
                : out.detail.count() == 0 ? Double.NaN : out.detail.edge(i);
            if (out.relict == NO_KEY || Double.isFinite(edge) && (!Double.isFinite(out.relictEdge) || edge < out.relictEdge)) {
                out.relict = out.point.id(i);
                out.relictEdge = edge;
            }
        }
    }
}

