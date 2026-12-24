package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.BitSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentSkipListMap;

/** Independent pre-paging settlement from b7c4eb0e. Only used for committed, successful epochs. */
final class LegacyDryLakeHeads implements SedimentTransport.LakeHeadBudget {
    private final ErosionState state;
    private final EpochDrainage flow;
    private final EpochTransaction proposal;
    private final ErosionParameters parameters;
    private final EpochSlopeRelaxation valley;
    private final Map<Integer, SedimentTransport.LakeInletLoad> held = new ConcurrentSkipListMap<>();
    private final Map<Integer, Lake> lakes = new HashMap<>();
    private final Map<Integer, History> history = new HashMap<>();
    private final Pending pending = new Pending();
    int checked;
    int rejected;

    LegacyDryLakeHeads(ErosionState state, EpochDrainage flow, EpochTransaction proposal, ErosionParameters parameters,
                      EpochSlopeRelaxation valley) {
        this.state = state;
        this.flow = flow;
        this.proposal = proposal;
        this.parameters = parameters;
        this.valley = valley;
    }

    void begin() {
        abort();
        checked = rejected = 0;
    }

    /** Does not touch the receipt list owned by committed epochs. Also drops any evidence
     * between a successful placement check and the private material transfer. */
    void abort() {
        pending.clear();
        held.clear();
        lakes.clear();
    }

    long pendingBytes() { return pending.bytes(); }

    @Override public double hold(int inlet, int receiver, int lake, double available) {
        // Native placement is measured at the final datum. Leave early loads to ordinary lake settlement.
        if (state.q4Placement.filteredBase() != null && state.adaptiveDatumScale != 1.0) return 0.0;
        if (!valley.inValley(inlet) || !valley.inValley(receiver)) return 0.0;
        var load = new SedimentTransport.LakeInletLoad(inlet, receiver, lake, available);
        if (held.putIfAbsent(inlet, load) != null) throw new IllegalStateException("duplicate lake-head hold at " + inlet);
        return available;
    }

    double settle(List<LateralPlanation.RingRefund> refunds) {
        if (held.isEmpty()) return 0;
        try {
            return settleHeld(refunds);
        } catch (RuntimeException | Error failure) {
            abort();
            throw failure;
        }
    }

    private double settleHeld(List<LateralPlanation.RingRefund> refunds) {
        collectLakes();
        double paid = 0;
        for (var load : held.values()) {
            proposal.checkCancelled();
            int id = load.lake();
            Lake lake = lakes.get(id);
            if (lake == null || lake.anchor < 0 || !lake.wet.get(load.wetReceiver()) || !(lake.remaining > 0)) {
                refunds.add(new LateralPlanation.RingRefund(load.inlet(), load.wetReceiver(), load.cubicBlocks()));
                continue;
            }
            var gate = state.q4Placement.gate();
            float dryGround = gate.dryHeadGround(state.lakeLevel[id]);
            double mean = lake.originalDepth / lake.originalCount;
            double retainedDepth = Math.max(parameters.lakeKeepDepth, parameters.lakeKeepDepthShare * mean);
            var head = new SedimentTransport.LakeHead(id, flow.nodeKey(lake.outlet), flow.nodeKey(load.inlet()),
                lake.anchor, lake.outlet, state.lakeLevel[id], dryGround, lake.originalCount * state.lattice.cellArea(),
                lake.history.count * state.lattice.cellArea(), lake.remaining, retainedDepth, lake.wet, lake.protectedCells);
            var settled = SedimentTransport.settleDryLakeHead(proposal, state.lattice, load, head, gate.quantizer(),
                (parcel, witness, patch) -> {
                    checked++;
                    lake.evidence = Q4LakePlacement.check(state, proposal, parcel, witness, patch, lake.history.placedCount);
                    if (lake.evidence == null) rejected++;
                    return lake.evidence != null;
                },
                (parcel, witness, patch) -> commit(parcel, witness, patch, lake));
            paid += settled.patch().cubicBlocks();
            if (settled.refund() != null) refunds.add(settled.refund());
        }
        return paid;
    }

    private void collectLakes() {
        for (var load : held.values()) {
            int id = load.lake();
            if (id < 0 || id >= state.lakeCount || state.lakeOutlet[id] < 0) continue;
            int outlet = state.lakeOutlet[id];
            lakes.computeIfAbsent(id, ignored -> new Lake(outlet,
                history.computeIfAbsent(outlet, unused -> new History())));
        }
        for (int rank = 0; rank < flow.orderedCount(); rank++) {
            if ((rank & 65535) == 0) proposal.checkCancelled();
            int node = flow.downstreamFirst(rank);
            int id = state.lakeId.get(node);
            if (id < 0) continue;
            var lake = lakes.get(id);
            if (lake == null) continue;
            lake.wet.set(node);
            lake.depth += Math.max(0, (double) state.lakeLevel[id] - state.bedAt(node));
            lake.wetFill += state.lakeBedFill.get(node);
            if (flow.receiver(node) == lake.outlet) lake.anchor = node;
        }
        var writes = state.epochWriteMask;
        for (Lake lake : lakes.values()) {
            double support = state.lattice.cellArea();
            lake.originalCount = lake.wet.cardinality() + lake.history.count;
            lake.originalDepth = lake.depth + lake.history.removedDepth;
            lake.remaining = Math.max(0, (SedimentTransport.lakeCap(parameters, lake.originalCount, lake.originalDepth)
                - lake.wetFill - lake.history.chargedHeight) * support);
            for (int node = lake.wet.nextSetBit(0); node >= 0; node = lake.wet.nextSetBit(node + 1)) {
                if (!valley.inValley(node) || node == lake.anchor || touchesOutlet(node, lake.outlet)
                    || (writes != null && writes.reservedInlet(node)) || narrow(lake.wet, node)) {
                    lake.protectedCells.set(node);
                }
            }
        }
    }

    private boolean touchesOutlet(int node, int outlet) {
        int w = state.lattice.width;
        return Math.abs(node % w - outlet % w) <= 1 && Math.abs(node / w - outlet / w) <= 1;
    }

    private boolean narrow(BitSet wet, int node) {
        int w = state.lattice.width, col = node % w;
        boolean north = node >= w && wet.get(node - w), south = wet.get(node + w);
        boolean west = col > 0 && wet.get(node - 1), east = col + 1 < w && wet.get(node + 1);
        int sides = (north ? 1 : 0) + (south ? 1 : 0) + (west ? 1 : 0) + (east ? 1 : 0);
        return sides < 2 || (sides == 2 && ((north && south) || (east && west)));
    }

    private boolean commit(SedimentTransport.LakeInletLoad load, SedimentTransport.LakeHead head,
                           SedimentTransport.DryLakePatch patch, Lake lake) {
        double support = state.lattice.cellArea();
        var evidence = lake.evidence;
        lake.evidence = null;
        if (patch.cubicBlocks() > lake.remaining || evidence == null) return false;
        for (var cell : patch.cells()) {
            int node = cell.node();
            if (!lake.wet.get(node) || state.lakeId.get(node) != head.lake()
                || state.groundAt(node) != cell.previousGround()) return false;
        }
        for (var cell : patch.cells()) {
            int node = cell.node();
            float newFill = (float) ((double) cell.surface() - state.bedAt(node));
            proposal.ledger().transfer(Round6Contracts.MaterialTransfer.LAKE, flow.nodeKey(load.inlet()),
                flow.nodeKey(node), cell.chargedCubicBlocks());
            lake.history.removedDepth += (double) head.level() - state.bedAt(node);
            lake.history.chargedHeight += state.lakeBedFill.get(node) + cell.chargedCubicBlocks() / support;
            lake.history.count++;
            lake.wet.clear(node);
            state.z[node] = cell.surface();
            state.alluvium[node] = newFill;
            state.deposited.set(node, newFill);
            state.lakeBedFill.set(node, 0);
            state.lakeId.set(node, -1);
            state.releaseSubmergedBed(node);
            state.flags[node] = (byte) ((state.flags[node] & ~(NodeFlags.LAKE | NodeFlags.FILLED)) | NodeFlags.FLOODPLAIN);
            if (state.minElevation != null) state.minElevation.set(node, cell.surface());
        }
        lake.remaining -= patch.cubicBlocks();
        state.lakesChanged = true;
        lake.history.placedCount += evidence.paidColumns();
        pending.add(evidence);
        return true;
    }

    double availableAfterDry(int lake) {
        var budget = lakes.get(lake);
        return budget == null ? Double.POSITIVE_INFINITY : budget.remaining;
    }

    void bookWet(int lake, double volume) {
        var budget = lakes.get(lake);
        if (budget != null) budget.remaining = Math.max(0, budget.remaining - volume);
    }

    void afterCommit(List<Q4PlacementGate.Admission> receipts) {
        try {
            pending.moveTo(receipts);
        } finally {
            held.clear();
            lakes.clear();
        }
    }

    /** Only the directory is reusable. Each admitted row owns its variable pages. */
    static final class Pending {
        private Q4PlacementGate.Admission[] rows = new Q4PlacementGate.Admission[0];
        private int size;
        private long held;

        void add(Q4PlacementGate.Admission row) {
            if (size == rows.length) rows = java.util.Arrays.copyOf(rows, Math.max(4, Math.multiplyExact(size, 2)));
            rows[size++] = row;
            held = Math.addExact(held, row.bytes());
        }

        long bytes() { return 48 + AdaptiveLeaves.arrayBytes(8L * rows.length) + held; }

        void moveTo(List<Q4PlacementGate.Admission> receipts) {
            int moved = 0;
            try {
                for (; moved < size; moved++) {
                    receipts.add(rows[moved]);
                    held -= rows[moved].bytes();
                    rows[moved] = null;
                }
            } finally {
                java.util.Arrays.fill(rows, moved, size, null);
                held = 0;
                size = 0;
            }
        }

        void clear() {
            java.util.Arrays.fill(rows, 0, size, null);
            held = 0;
            size = 0;
        }
    }

    private static final class Lake {
        final int outlet;
        final History history;
        final BitSet wet = new BitSet(), protectedCells = new BitSet();
        int anchor = -1;
        int originalCount;
        double depth, wetFill, originalDepth, remaining;
        Q4PlacementGate.Admission evidence;

        Lake(int outlet, History history) {
            this.outlet = outlet;
            this.history = history;
        }
    }

    private static final class History {
        int count, placedCount;
        double removedDepth, chargedHeight;
    }
}
