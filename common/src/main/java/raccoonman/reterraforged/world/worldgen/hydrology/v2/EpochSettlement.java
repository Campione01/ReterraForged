package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;

/** Coordinates the checked transport offer, private settlement and exact downstream refunds. */
final class EpochSettlement {
    private static final int PROTECTED = NodeFlags.FIXED | NodeFlags.LAKE_OUTLET | NodeFlags.FILLED;
    private final ErosionState state;
    private final FlowRouting routing;
    private final ErosionParameters parameters;
    private final EpochDrainage topology;
    private final EpochTransaction proposal;
    private final SedimentTransport transport;
    private final EpochSlopeRelaxation valley;
    private final EpochDryLakeHeads heads;
    private final BitSet protectedCells = new BitSet();

    EpochSettlement(ErosionState state, FlowRouting routing, ErosionParameters parameters, EpochDrainage topology,
                    EpochTransaction proposal, SedimentTransport transport, EpochSlopeRelaxation valley) {
        this.state = state;
        this.routing = routing;
        this.parameters = parameters;
        this.topology = topology;
        this.proposal = proposal;
        this.transport = transport;
        this.valley = valley;
        this.heads = state.q4Placement == null ? null : new EpochDryLakeHeads(state, topology, proposal, parameters, valley);
    }

    record Work(SedimentTransport.TransportTrial transport, LateralPlanation.RingOffers rings) {}
    record Receipt(double rings, double dryHeads, double refunds, int ringColumns, int dryHeadChecks, int dryHeadVetoes) {}

    Work transport(LateralPlanation planation, RowParallel parallel, StageTimer timer) {
        timer.start("ringOffers");
        valley.markValley(state, routing, parameters, proposal);
        valley.protectOutside(protectedCells);
        for (int node = protectedCells.nextClearBit(0); node < state.lattice.size; node = protectedCells.nextClearBit(node + 1)) {
            if ((state.flags[node] & PROTECTED) != 0
                || (state.floorRecord != null && state.floorRecord.step(node) != 0)
                || (state.minElevation != null && Float.isFinite(state.minElevation[node]))) protectedCells.set(node);
        }
        final double rise = parameters.floodplainRise * state.lattice.spacing;
        var rings = planation.ringOffers(state, routing, parameters, proposal, parallel, protectedCells,
            this::bankClearance, rise);
        if (heads != null) heads.begin();
        EvolutionMetrics.mark(proposal.transactionWorkers(), "sediment");
        timer.start("sediment");
        return new Work(transport.transportTrial(state, routing, parameters, parallel, rings, heads), rings);
    }

    Receipt settle(Work work, SedimentTransport.Report report, StageTimer timer) {
        EvolutionMetrics.mark(proposal.transactionWorkers(), "rings");
        timer.start("ringSettlement");
        LateralPlanation.RingSettlement rings;
        proposal.beginRingSettlement();
        try {
            var sources = work.rings().deliver(proposal, key -> key);
            rings = LateralPlanation.settleRings(proposal, state.lattice, sources, protectedCells,
                parameters.floodplainRise * state.lattice.spacing, parameters.epsilon);
            proposal.closeRingSettlement(work.transport().ringOffered(), rings.carried());
        } finally {
            proposal.endRingSettlement();
        }

        for (var credit : rings.credits()) proposal.recordRingCredit(credit);
        var refunds = new ArrayList<>(rings.refunds());
        EvolutionMetrics.mark(proposal.transactionWorkers(), "dryHead");
        timer.start("dryLakeHeads");
        double dry = heads == null ? 0.0 : heads.settle(refunds);

        EvolutionMetrics.mark(proposal.transactionWorkers(), "refund");
        timer.start("sedimentRefunds");
        var transited = refunds.isEmpty() ? new SedimentTransport.RefundTransit(0, 0, 0, 0, 0, 0, 0)
            : refund(refunds);
        work.transport().post(report, rings.spent(), dry, transited, rings.carried());
        return new Receipt(rings.spent(), dry, transited.delivered(), rings.credits().size(),
            heads == null ? 0 : heads.checked, heads == null ? 0 : heads.rejected);
    }

    /** Drop only the uncommitted inlet loads, lake work and pending receipts. */
    void abort() {
        if (heads != null) heads.abort();
        protectedCells.clear();
    }

    void afterCommit(List<Q4PlacementGate.Admission> admissions) {
        if (heads != null) heads.afterCommit(admissions);
    }

    private double bankClearance(int node) {
        double ceiling = Double.POSITIVE_INFINITY;
        for (int offset : state.lattice.offset) {
            int j = node + offset;
            if (routing.receiver[j] == node) ceiling = Math.min(ceiling, (double) state.z[j] - parameters.epsilon);
        }
        return ceiling;
    }

    private SedimentTransport.RefundTransit refund(List<LateralPlanation.RingRefund> refunds) {
        var ordinary = transport.ordinaryRefunds(state, routing, parameters, topology, new SedimentTransport.RefundScope() {
            @Override public boolean allows(Round6Contracts.MaterialTransfer kind, int node) {
                return switch (kind) {
                    case CHANNEL -> !protectedCells.get(node) && proposal.writeAllowed(node);
                    case LAKE -> state.active(node) && state.lakeId[node] >= 0;
                    case SEA -> !state.wall(node);
                    default -> false;
                };
            }

            @Override public double lakeRemaining(int lake) {
                return heads == null ? Double.POSITIVE_INFINITY : heads.availableAfterDry(lake);
            }
        }, proposal.transactionWorkers());
        return SedimentTransport.resumeRingRefunds(proposal, refunds, topology.refundRanks(), (node, offered) -> {
            var trial = ordinary.trial(node, offered);
            for (var write : trial.writes()) {
                proposal.ledger().transfer(trial.kind(), topology.nodeKey(node), topology.nodeKey(write.node()), write.cubicBlocks());
            }
            var used = ordinary.settle(trial);
            if (heads != null && trial.lake() >= 0) heads.bookWet(trial.lake(), used.lake());
            return used;
        }, (node, terminal, volume) -> {
            if (terminal == Round6Contracts.Terminal.NONE) {
                throw new IllegalStateException("settlement refund has no legal terminal at " + node);
            }
            proposal.ledger().transfer(Round6Contracts.MaterialTransfer.EXPORT, topology.nodeKey(node), topology.nodeKey(node), volume);
        }, (node, receiver, volume) -> {
            if (routing.materialPorts != null) routing.materialPorts.transfer(node, receiver, volume);
        });
    }
}
