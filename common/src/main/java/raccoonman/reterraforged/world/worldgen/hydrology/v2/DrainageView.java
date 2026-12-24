package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Objects;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Bounds;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Coverage;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Leaf;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Port;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Profile;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Snapshot;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.EpochKey;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.Saddle;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.Terminal;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.Topology;

/**
 * Borrowed physical flow. Preserve the producer's exact order, IDs and
 * fingerprint. All dense indices (including port endpoints) expire together.
 * Read ports one at a time: the regular list is backed by a reusable arena.
 */
public abstract sealed class DrainageView implements Topology permits NativeDrainageView, RegularDrainageView {
    private final ChangeSet.Lease lease;
    private final Snapshot source;

    DrainageView(ChangeSet.Lease lease, Snapshot source) {
        this.lease = Objects.requireNonNull(lease);
        this.source = Objects.requireNonNull(source);
        if (!source.key().equals(lease.revision().key())) throw new IllegalArgumentException("Wrong routing epoch");
    }

    public static DrainageView borrow(ChangeSet.Lease lease, Snapshot source) {
        return source instanceof RegularFlow regular
            ? new RegularDrainageView(lease, regular)
            : new NativeDrainageView(lease, source);
    }

    public final ChangeSet.Revision revision() { return lease.revision(); }
    public final long layoutVersion() { return revision().layout(); }

    private Snapshot flow() {
        lease.revision();
        return source;
    }

    /** A world support survives reordering. A split or merged support must be intersected anew. */
    public record SupportKey(Bounds bounds, int spacing, int siteX, int siteZ) {}

    public final SupportKey supportKey(int node) {
        Leaf leaf = leaf(node);
        return new SupportKey(leaf.bounds(), leaf.spacing(), leaf.site().x(), leaf.site().z());
    }

    /** A publication ordinal can differ from the live node even on the same layout.
     * Only the publisher's certified anchor mapping supplies this ordinal. */
    public static SupportKey publishedSupport(AdaptiveCoverage coverage, int ordinal) {
        var leaf = coverage.leaf(ordinal);
        return new SupportKey(leaf.bounds(), leaf.spacing(), leaf.x(), leaf.z());
    }

    public static int ownedAtAnchor(AdaptiveCoverage coverage, long ordinal, double x, double z) {
        return coverage.ownedAtAnchor(ordinal, x, z);
    }

    public final Profile profile() { return flow().profile(); }
    public final Bounds bounds() { return flow().bounds(); }
    public final Coverage coverage() { return flow().coverage(); }
    public final int sampledNodeCount() { return flow().sampledNodeCount(); }
    public final Leaf leaf(int node) { return flow().leaf(node); }
    public final int portCount() { return flow().ports().size(); }
    public final Port port(int at) { return flow().ports().get(at); }
    public final long outletId(int node) { return flow().outletId(node); }
    public final float elevation(int node) { return flow().elevation(node); }
    public final long exactGeometricArea(int node) { return flow().exactGeometricArea(node); }
    public final long retainedFlowBytes() { return flow().retainedFlowBytes(); }
    public final String fingerprint(SolveControl control) { return flow().fingerprint(control); }

    @Override public final EpochKey key() { return revision().key(); }
    @Override public final int nodeCount() { return flow().nodeCount(); }
    @Override public final long nodeKey(int node) { return flow().nodeKey(node); }
    @Override public final double x(int node) { return flow().x(node); }
    @Override public final double z(int node) { return flow().z(node); }
    @Override public final double ownedArea(int node) { return flow().ownedArea(node); }
    @Override public final boolean owned(int node) { return flow().owned(node); }
    @Override public final int receiver(int node) { return flow().receiver(node); }
    @Override public final Terminal terminal(int node) { return flow().terminal(node); }
    @Override public final long basinKey(int node) { return flow().basinKey(node); }
    @Override public final float spill(int node) { return flow().spill(node); }
    @Override public final int flatRank(int node) { return flow().flatRank(node); }
    @Override public final double geometricArea(int node) { return flow().geometricArea(node); }
    @Override public final double weightedArea(int node) { return flow().weightedArea(node); }
    @Override public final int orderedCount() { return flow().orderedCount(); }
    @Override public final int downstreamFirst(int at) { return flow().downstreamFirst(at); }
    @Override public final int saddleCount() { return flow().saddleCount(); }
    @Override public final Saddle saddle(int at) { return flow().saddle(at); }
}
