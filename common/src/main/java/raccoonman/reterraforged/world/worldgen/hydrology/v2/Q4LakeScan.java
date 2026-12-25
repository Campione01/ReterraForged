package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.Q4PlacementGate.Column;

/**
 * Compares a lake before and after the patch of one dry-head trial, column by column. One refused column refuses the trial,
 * whichever it is, so the few columns that the patch can change come first. Only a trial that passes them is worth the whole
 * lake, whose terrain can cost thousands of tiles.
 */
final class Q4LakeScan {
    /** A column's ground interpolates over four nodes on each axis, so it changes less than two spacings from a patched node. */
    private static final int REACH_NODES = 2;

    private final ErosionState st;
    private final EpochTransaction proposal;
    private final Round6Contracts.Topology flow;
    private final Round6Contracts.Quantizer quantizer;
    private final boolean nativePlacement;
    private final Q4PlacementGate.FilteredBase previous, proposed;
    private final Q4LakePlacement.TrialStorage storage;
    private final int lake, waterTop;
    private final Column inlet;
    private final long basin;
    private final double radiusSquared;
    private final BlockSample prior = new BlockSample(), next = new BlockSample();
    final Q4LakePlacement.LocalMask paid, dryConnection;
    final Q4LakePlacement.WetRuns wet = new Q4LakePlacement.WetRuns();
    final Q4LakePlacement.Bounds paidBounds = new Q4LakePlacement.Bounds();
    double representedVolume, retainedDepth;

    Q4LakeScan(ErosionState st, EpochTransaction proposal, SedimentTransport.LakeInletLoad load, SedimentTransport.LakeHead head,
               Q4PlacementGate.FilteredBase previous, Q4PlacementGate.FilteredBase proposed, Q4LakePlacement.TrialStorage storage) {
        this.st = st;
        this.proposal = proposal;
        this.flow = proposal.entryFlow();
        this.quantizer = st.q4Placement.gate().quantizer();
        this.nativePlacement = st.q4Placement.filteredBase() != null;
        this.previous = previous;
        this.proposed = proposed;
        this.storage = storage;
        this.lake = head.lake();
        this.waterTop = quantizer.waterTopY(head.level());
        this.inlet = Q4LakePlacement.point(flow, load.inlet());
        this.basin = flow.basinKey(load.inlet());
        this.radiusSquared = 4 * st.lattice.cellArea();
        this.paid = new Q4LakePlacement.LocalMask(inlet, st.lattice.spacing);
        this.dryConnection = new Q4LakePlacement.LocalMask(inlet, st.lattice.spacing);
    }

    /**
     * Native placement only. False if a column that the patch can change refuses the trial, or if some terrain of the footprint
     * cannot be certified. {@link #whole} refuses for all of them too, since they lie in the footprint.
     *
     * @param patch the patched nodes, on the grid
     * @param footprint blocks
     */
    boolean patch(Q4LakePlacement.Bounds patch, Q4LakePlacement.Bounds footprint) {
        // The nodes at the corners of its lattice cell decide whether a column is wet, and by which lake.
        var cells = Q4LakePlacement.blockBounds(st, patch.expand(1));
        for (int z = cells.minZ; z <= cells.maxZ; z++) {
            proposal.checkCancelled();
            for (int x = cells.minX; x <= cells.maxX; x++) {
                int before = previous.lakeAt(x, z, prior), after = proposed.lakeAt(x, z, next);
                if (before != lake) {
                    if (after == lake) return false;
                } else if (after != lake) {
                    if (after >= 0 || !near(x, z) || !sameBasin(x, z)) return false;
                    paid.put(x, z);
                }
            }
        }
        if (paid.isEmpty() || !previous.covers(footprint.minX, footprint.minZ, footprint.maxX, footprint.maxZ)) return false;
        for (var point : paid) if (!column(point.x(), point.z(), false)) return false;
        return rows(Q4LakePlacement.blockBounds(st, patch.expand(REACH_NODES)), false);
    }

    /** Every column of the footprint in z, x order, with the counts of the trial. False refuses it. */
    boolean whole(Q4LakePlacement.Bounds footprint) {
        previous.scan(footprint.minX, footprint.minZ, footprint.maxX, footprint.maxZ);
        proposed.scan(footprint.minX, footprint.minZ, footprint.maxX, footprint.maxZ);
        return rows(footprint, true);
    }

    private boolean rows(Q4LakePlacement.Bounds box, boolean counts) {
        for (int z = box.minZ; z <= box.maxZ; z++) {
            proposal.checkCancelled();
            for (int x = box.minX; x <= box.maxX; x++) if (!column(x, z, counts)) return false;
        }
        return true;
    }

    private boolean column(int x, int z, boolean counts) {
        if (!previous.sample(x, z, prior) || !proposed.sample(x, z, next)) return false;
        boolean oldWet = prior.landform == BlockSample.LAKE && prior.lake == lake;
        boolean newWet = next.landform == BlockSample.LAKE && next.lake == lake;
        if (newWet && !oldWet) return false;
        if (oldWet && !newWet) {
            if (!Double.isNaN(next.water) || quantizer.solidTopY(next.height) != waterTop + 1
                || (next.landform != BlockSample.FLOODPLAIN && next.landform != BlockSample.DEPOSIT)
                || !near(x, z) || nativePlacement && !sameBasin(x, z)) return false;
            double rise = next.height - prior.height;
            if (!(rise > 0) || !Double.isFinite(rise)) return false;
            if (counts) {
                representedVolume += rise;
                paid.put(x, z);
                paidBounds.add(new Column(x, z));
                if (nativePlacement) dryConnection.put(x, z);
            }
            return true;
        }
        if (nativePlacement && !samePlacement(prior, next, quantizer)) return false;
        if (!counts) return true;
        if (oldWet) {
            wet.put(x, z, storage);
            retainedDepth += Math.max(0, waterTop - quantizer.solidTopY(next.height));
        } else if (nativePlacement && near(x, z) && Double.isNaN(prior.water) && Double.isNaN(next.water)
            && quantizer.solidTopY(prior.height) > waterTop && quantizer.solidTopY(next.height) > waterTop && sameBasin(x, z)) {
            dryConnection.put(x, z);
        }
        return true;
    }

    private boolean near(int x, int z) {
        double dx = (double) x - inlet.x(), dz = (double) z - inlet.z();
        return dx * dx + dz * dz <= radiusSquared;
    }

    private boolean sameBasin(int x, int z) {
        int col = (int) Math.floor((x - st.epochOriginX) / st.lattice.spacing + 0.5);
        int row = (int) Math.floor((z - st.epochOriginZ) / st.lattice.spacing + 0.5);
        if (col < 0 || row < 0 || col >= st.lattice.width || row >= st.lattice.height) return false;
        int node = row * st.lattice.width + col;
        return flow.owned(node) && flow.basinKey(node) == basin;
    }

    private static boolean samePlacement(BlockSample before, BlockSample after, Round6Contracts.Quantizer quantizer) {
        return before.owned == after.owned && before.landform == after.landform
            && quantizer.solidTopY(before.height) == quantizer.solidTopY(after.height)
            && placedWater(before, quantizer) == placedWater(after, quantizer)
            && (Double.isNaN(before.water) || before.lake == after.lake);
    }

    private static int placedWater(BlockSample sample, Round6Contracts.Quantizer quantizer) {
        if (Double.isNaN(sample.water)) return Round6Contracts.NO_Y;
        int top = sample.exactColumn == null ? quantizer.waterTopY(sample.water) : sample.exactColumn.waterTopY();
        return top > quantizer.solidTopY(sample.height) ? top : Round6Contracts.NO_Y;
    }
}
