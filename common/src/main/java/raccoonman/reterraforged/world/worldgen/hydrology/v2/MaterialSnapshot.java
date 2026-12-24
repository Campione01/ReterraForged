package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.List;
import java.util.Objects;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.Terminal;

/**
 * A detached material sample for a scoped handoff. Copy only requested sites.
 * The working routing level may differ from the actual lake bed. Heights and
 * layer thicknesses are in blocks, contributing areas in square blocks.
 */
public record MaterialSnapshot(ChangeSet.Revision revision, Site site, byte flags, Terminal terminal,
                               float workingHeight, float ground, float cover, float mobileHeight, float deposited,
                               float rockCoefficient, float localRunoff, double geometricArea, double weightedArea,
                               int lakeSlot, float lakeLevel) {
    /** World lattice address, independent of native leaf and regular work array indices. */
    public record Site(double x, double z, double spacing) {}

    /** Signed sort keys for canonical content. These are independent of physical page and dictionary order. */
    public static long columnOrder(int x, int z) { return BlockWindow.key(x, z); }
    public static long shoreOrder(int x, int z) { return BlockWindow.key(z, x); }

    /** Exact publication facts, detached from any packed reader page before its lease ends.
     * A section-only survey is still a survey. The application mask is independent. */
    public record Published(ChangeSet.Revision revision, BlockFacts.Column column, boolean unattached) {
        public Published {
            Objects.requireNonNull(revision);
            var c = column;
            column = new BlockFacts.Column(c.x(), c.z(), c.solidTopY(), c.waterTopY(), c.wet(), c.material(),
                c.materialDepth(), c.materialSource(), c.bareBedrock(), c.geometrySource(), c.section(),
                List.copyOf(c.faces()), List.copyOf(c.layers()), c.sectionOnly(), c.materialOnly());
        }

        public static Published read(ChangeSet.Lease lease, FluvialReader reader, int x, int z) {
            var revision = lease.revision();
            var column = reader.exactColumn(x, z);
            return column == null ? null : new Published(revision, column, reader.unattachedAt(x, z));
        }
    }

    /** Stable identity supplied by the basin owner. A local lake slot cannot serve as a lineage key. */
    public record LakeKey(String domain, long basinKey, long lineage) {
        public LakeKey { Objects.requireNonNull(domain); }
    }

    /** A separate, optional WP11 receipt. Neither geometric nor rainfall-weighted area implies outflow. */
    public record LakeFlow(ChangeSet.Revision revision, LakeKey lake, Site site, double effectiveFlow,
                           boolean wet, boolean dryBed, boolean localTerminal) {
        public LakeFlow {
            if (!revision.key().domain().equals(lake.domain) || !Double.isFinite(effectiveFlow)
                    || effectiveFlow < 0 || wet && dryBed)
                throw new IllegalArgumentException("Invalid lake receipt");
            Objects.requireNonNull(site);
        }
    }

    public MaterialSnapshot {
        Objects.requireNonNull(revision);
        Objects.requireNonNull(site);
        Objects.requireNonNull(terminal);
    }

    /** Capture after the material projection, before any worker writes. NaN denotes an absent optional column. */
    public static MaterialSnapshot capture(ChangeSet.Lease lease, ErosionState state, EpochDrainage routing, int node) {
        var revision = lease.revision();
        if (!revision.key().equals(routing.key()) || state.lattice.size != routing.nodeCount())
            throw new IllegalArgumentException("Different material projection");
        int lake = state.lakeId.get(node);
        return new MaterialSnapshot(revision, new Site(routing.x(node), routing.z(node), state.lattice.spacing),
            state.flags[node], routing.terminal(node), state.z[node], state.groundAt(node),
            value(state.alluvium, node), value(state.supply, node), value(state.deposited, node),
            state.kRock[node], state.runoff[node], routing.geometricArea(node), routing.weightedArea(node),
            lake, lake < 0 ? Float.NaN : state.lakeLevel[lake]);
    }

    private static float value(float[] column, int node) {
        return column == null ? Float.NaN : column[node];
    }

    private static float value(SparseColumn column, int node) {
        return column == null ? Float.NaN : column.get(node);
    }

    /** EpochDrainage uses the lake level, not the epsilon routing column, inside lakes. */
    public float routingHeight() {
        return lakeSlot >= 0 ? lakeLevel : workingHeight;
    }

    /** No in-flight refund balance or sediment reservation is implied by this opening stock. */
    public double mobileCubicBlocks() {
        return mobileHeight * (site.spacing * site.spacing);
    }

    public double effectiveFlow(ChangeSet.Lease lease, LakeKey expected, LakeFlow receipt) {
        lease.revision().require(revision);
        revision.require(receipt.revision);
        if (!site.equals(receipt.site) || !receipt.lake.equals(expected))
            throw new IllegalArgumentException("Different lake or flow site");
        return receipt.effectiveFlow;
    }
}
