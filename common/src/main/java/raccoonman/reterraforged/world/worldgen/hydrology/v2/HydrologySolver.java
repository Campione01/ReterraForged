package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.IntConsumer;
import java.util.function.IntPredicate;
import java.util.function.IntUnaryOperator;

/**
 * Entry point: input to result. Order: exclusion of basins that drain through OUTSIDE, the solve (stages 0 to 5), the
 * network (stage 6), the statistics (section 6), the stored form (stage 7 data) and its content hash.
 * <p>
 * Legacy cut exclusion: LAND on the lattice border counts as OUTSIDE. When any OUTSIDE node exists, land is conditioned with
 * OCEAN and OUTSIDE nodes as outlets and routed (the solver's first routing); every LAND node whose flow path ends in an
 * OUTSIDE node becomes OUTSIDE. LAND within Chebyshev distance 2 of OUTSIDE (the B-spline support of the seam) is frozen.
 * OUTSIDE and frozen nodes are walls during the solve: not solved, never a receiver, correction exactly zero. What stays is
 * the union of complete basins that reach the sea inside the lattice.
 * FOREIGN_LAND instead forms a fixed, receiving divide at its base elevation, with a frozen support on owned land that
 * spreads only through nodes that are not OCEAN.
 * Drainage to that divide is retained; only drainage through a cut is excluded.
 * OWNED_DIVIDE also retains border LAND and its frozen support as fixed receiving outlets, with no preliminary exclusion.
 * UNOWNED_LAND (land not contiguous with this landmass) is a fixed receiving base at its own elevation with no frozen support:
 * it freezes and excludes nothing.
 */
public final class HydrologySolver {
    public interface ReaderOwner {
        BlockCompositionAssembly.Lease readerLease(StoredForm form);
    }

    /** Chebyshev radius of the frozen LAND support around a cut, foreign divide or owned lattice edge. */
    public static final int FROZEN_BAND = 2;

    private HydrologySolver() {
    }

    /** Everything a solve produced, for the lab and the fixtures; the mod needs only {@link #result}. */
    public static final class Detailed {
        /** Transient reference, released after the block drainage check unless the caller asked to keep it. */
        StoredForm joinReference;
        /** Wall time of the finishing stages, reported as statistic 17_finishing. */
        private final StageTimer finishing = new StageTimer();
        /** What the rivers have brought to the sea, or null in a solve without deltas. Read by the last finishing stage. */
        private RiverDeltas.Rivers rivers;
        /** Perimeter plates handed from one finishing stage to the next. */
        private StitchedJoinInputs.Carry carry;
        private Map<String, Object> statistics;
        public HydrologyResult result;
        public ErosionState state;
        /** Packed physical relief when the gorge surface is restored apart from the hydraulic grade. */
        public float[] restoredSurface;
        public ErosionSolver.Result solve;
        public ChannelNetwork network;
        /** Node kinds after exclusion (frozen land stays LAND here; see frozen). Read only: without a cut they are the input's own. */
        public byte[] kinds;
        public BitSet frozen;
        /** LAND in the foreign divide's frozen support, or null for legacy inputs without FOREIGN_LAND. */
        public BitSet foreignFrozen;
        /** LAND in the lattice edge's frozen support; null in LEGACY_CUT. Overlap with foreignFrozen is retained. */
        public BitSet edgeFrozen;
        /** Ownership diagnostics; null only for LEGACY_CUT inputs without FOREIGN_LAND. */
        public PartitionDiagnostics partition;
    }

    /** A drawn reach ending at the edge support or any physical border node, including open water. */
    public record EdgeEndingChannel(int reach, int stream, int upstreamNode, int outletNode,
                                    double upstreamX, double upstreamZ, double outletX, double outletZ, double drainageArea,
                                    boolean onLatticeBorder, boolean foreignDivide) {
        private Map<String, Object> asMap() {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("reach", reach);
            out.put("stream", stream);
            out.put("upstreamNode", upstreamNode);
            out.put("outletNode", outletNode);
            out.put("upstreamX", upstreamX);
            out.put("upstreamZ", upstreamZ);
            out.put("outletX", outletX);
            out.put("outletZ", outletZ);
            out.put("drainageArea", drainageArea);
            out.put("onLatticeBorder", onLatticeBorder);
            out.put("foreignDivide", foreignDivide);
            return out;
        }
    }

    /** A drawn reach whose last receiver is foreign land or its fixed owned band. Area is rain-weighted blocks squared. */
    public record ForeignEndingChannel(int reach, int stream, int upstreamNode, int outletNode,
                                       double upstreamX, double upstreamZ, double outletX, double outletZ,
                                       double drainageArea) {
        private Map<String, Object> asMap() {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("reach", reach);
            out.put("stream", stream);
            out.put("upstreamNode", upstreamNode);
            out.put("outletNode", outletNode);
            out.put("upstreamX", upstreamX);
            out.put("upstreamZ", upstreamZ);
            out.put("outletX", outletX);
            out.put("outletZ", outletZ);
            out.put("drainageArea", drainageArea);
            return out;
        }
    }

    /** A drawn reach whose last receiver is unowned land. Area is rain-weighted blocks squared. */
    public record UnownedEndingChannel(int reach, int stream, int upstreamNode, int outletNode,
                                       double upstreamX, double upstreamZ, double outletX, double outletZ,
                                       double drainageArea) {
        private Map<String, Object> asMap() {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("reach", reach);
            out.put("stream", stream);
            out.put("upstreamNode", upstreamNode);
            out.put("outletNode", outletNode);
            out.put("upstreamX", upstreamX);
            out.put("upstreamZ", upstreamZ);
            out.put("outletX", outletX);
            out.put("outletZ", outletZ);
            out.put("drainageArea", drainageArea);
            return out;
        }
    }

    /**
     * Geographic areas count owned LAND nodes, not rain-weighted drainage. Foreign/edge totals overlap; their intersection is
     * separate. foreignLandNodes counts only FOREIGN_LAND within FROZEN_BAND of LAND: farther nodes are never resolved by the
     * canonical pipeline, keep FOREIGN_LAND unchecked and cannot affect the solve.
     */
    public record PartitionDiagnostics(int foreignLandNodes, int ownedLandExcludedNodes,
                                       int activeOwnedLandDrainingToForeignNodes, int frozenOwnedLandNodes,
                                       double activeOwnedLandDrainingToForeignArea, double frozenOwnedLandArea,
                                       List<ForeignEndingChannel> foreignEndingChannels,
                                       int edgeLandNodes, int activeOwnedLandDrainingToEdgeNodes, int edgeFrozenOwnedLandNodes,
                                       double activeOwnedLandDrainingToEdgeArea, double edgeFrozenOwnedLandArea,
                                       int activeOwnedLandDrainingToForeignAndEdgeNodes, int foreignAndEdgeFrozenOwnedLandNodes,
                                       double activeOwnedLandDrainingToForeignAndEdgeArea, double foreignAndEdgeFrozenOwnedLandArea,
                                       List<EdgeEndingChannel> edgeEndingChannels,
                                       int unownedLandNodes, List<UnownedEndingChannel> unownedEndingChannels,
                                       int foreignBandAcrossWaterNodes, int activeOwnedLandDrainingToUnownedNodes) {
        public int ownedLandDrainingToForeignNodes() {
            return activeOwnedLandDrainingToForeignNodes + frozenOwnedLandNodes;
        }

        /** Includes the fixed owned band as the receiving part of the divide. */
        public double ownedLandDrainingToForeignArea() {
            return activeOwnedLandDrainingToForeignArea + frozenOwnedLandArea;
        }

        public int ownedLandDrainingToEdgeNodes() {
            return activeOwnedLandDrainingToEdgeNodes + edgeFrozenOwnedLandNodes;
        }

        public double ownedLandDrainingToEdgeArea() {
            return activeOwnedLandDrainingToEdgeArea + edgeFrozenOwnedLandArea;
        }

        public int ownedLandDrainingToForeignAndEdgeNodes() {
            return activeOwnedLandDrainingToForeignAndEdgeNodes + foreignAndEdgeFrozenOwnedLandNodes;
        }

        public double ownedLandDrainingToForeignAndEdgeArea() {
            return activeOwnedLandDrainingToForeignAndEdgeArea + foreignAndEdgeFrozenOwnedLandArea;
        }

        private Map<String, Object> asMap() {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("foreignLandNodes", foreignLandNodes);
            out.put("ownedLandExcludedNodes", ownedLandExcludedNodes);
            out.put("activeOwnedLandDrainingToForeignNodes", activeOwnedLandDrainingToForeignNodes);
            out.put("activeOwnedLandDrainingToForeignArea", activeOwnedLandDrainingToForeignArea);
            out.put("frozenOwnedLandNodes", frozenOwnedLandNodes);
            out.put("frozenOwnedLandArea", frozenOwnedLandArea);
            out.put("ownedLandDrainingToForeignNodes", ownedLandDrainingToForeignNodes());
            out.put("ownedLandDrainingToForeignArea", ownedLandDrainingToForeignArea());
            out.put("foreignEndingChannelCount", foreignEndingChannels.size());
            out.put("foreignEndingChannels", foreignEndingChannels.stream().map(ForeignEndingChannel::asMap).toList());
            out.put("edgeLandNodes", edgeLandNodes);
            out.put("activeOwnedLandDrainingToEdgeNodes", activeOwnedLandDrainingToEdgeNodes);
            out.put("activeOwnedLandDrainingToEdgeArea", activeOwnedLandDrainingToEdgeArea);
            out.put("edgeFrozenOwnedLandNodes", edgeFrozenOwnedLandNodes);
            out.put("edgeFrozenOwnedLandArea", edgeFrozenOwnedLandArea);
            out.put("ownedLandDrainingToEdgeNodes", ownedLandDrainingToEdgeNodes());
            out.put("ownedLandDrainingToEdgeArea", ownedLandDrainingToEdgeArea());
            out.put("activeOwnedLandDrainingToForeignAndEdgeNodes", activeOwnedLandDrainingToForeignAndEdgeNodes);
            out.put("activeOwnedLandDrainingToForeignAndEdgeArea", activeOwnedLandDrainingToForeignAndEdgeArea);
            out.put("foreignAndEdgeFrozenOwnedLandNodes", foreignAndEdgeFrozenOwnedLandNodes);
            out.put("foreignAndEdgeFrozenOwnedLandArea", foreignAndEdgeFrozenOwnedLandArea);
            out.put("ownedLandDrainingToForeignAndEdgeNodes", ownedLandDrainingToForeignAndEdgeNodes());
            out.put("ownedLandDrainingToForeignAndEdgeArea", ownedLandDrainingToForeignAndEdgeArea());
            out.put("edgeEndingChannelCount", edgeEndingChannels.size());
            out.put("edgeEndingChannels", edgeEndingChannels.stream().map(EdgeEndingChannel::asMap).toList());
            out.put("foreignAndEdgeEndingChannelCount", edgeEndingChannels.stream().filter(EdgeEndingChannel::foreignDivide).count());
            out.put("unownedLandNodes", unownedLandNodes);
            out.put("unownedEndingChannelCount", unownedEndingChannels.size());
            out.put("unownedEndingChannels", unownedEndingChannels.stream().map(UnownedEndingChannel::asMap).toList());
            out.put("foreignBandAcrossWaterNodes", foreignBandAcrossWaterNodes);
            out.put("activeOwnedLandDrainingToUnownedNodes", activeOwnedLandDrainingToUnownedNodes);
            return out;
        }
    }

    /**
     * The solve for the game: without the section-6 statistics (the result's statistics hold the stage timings only) and
     * without the final pit check, which the final routing makes redundant (see {@link ErosionSolver#run}).
     */
    public static HydrologyResult solve(HydrologyInput in) {
        return solve(in, false, false, Output.PUBLICATION).result;
    }

    /** The solve; the section-6 statistics (checks 1 to 11, seconds on a large island) and the pit check only when asked for. */
    public static HydrologyResult solve(HydrologyInput in, boolean statistics) {
        return solve(in, statistics, statistics, Output.PUBLICATION).result;
    }

    /** Everything a solve produced, with the statistics (lab and fixtures). */
    public static Detailed solveDetailed(HydrologyInput in) {
        return solveDetailed(in, true);
    }

    /** Everything a solve produced; the pit check always runs here. */
    public static Detailed solveDetailed(HydrologyInput in, boolean statistics) {
        return solve(in, statistics, true, Output.DETAILED);
    }

    /** Keeps final routing and the terminal pit check for preparation, with the exact bootstrap fingerprint. */
    public static Detailed solveForPreparation(HydrologyInput in) {
        return solve(in, false, true, Output.MATERIAL);
    }

    /** Preparation's final consumer needs the stored facts, coarse state, routing and network. */
    public static Detailed solveForPublication(HydrologyInput in) {
        return solve(in, false, true, Output.PUBLICATION);
    }

    private enum Output { PUBLICATION, MATERIAL, DETAILED, JOIN_REFERENCE }

    /**
     * The solve of {@link #solve(HydrologyInput, boolean)} that also keeps the join reference, so an
     * independent recount can compare the result with the surface the joins were certified against.
     */
    static Detailed solveKeepingReference(HydrologyInput in, boolean statistics) {
        return solve(in, statistics, statistics, Output.JOIN_REFERENCE);
    }

    /** Own the erosion result from the end of the loop until publication retires it or the
     * caller takes it. A retry starts with an empty account, even when it borrows the graph. */
    private static final class SolveMaterial {
        ErosionSolver.Result held;

        void release() {
            if (held == null) return;
            held.releaseMaterial();
            held = null;
        }

        boolean discard(Throwable primary) {
            // releaseMaterial detaches the stack, projection and sediment receipt before
            // their respective callbacks. A failed callback leaves only later items to drain.
            boolean clean = true;
            for (int item = 0; held != null && item < 3; item++) {
                try {
                    release();
                } catch (RuntimeException | Error cleanup) {
                    if (cleanup != primary) primary.addSuppressed(cleanup);
                    clean = false;
                }
            }
            return clean;
        }
    }

    private static Detailed solve(HydrologyInput in, boolean statistics, boolean pitCheck, Output output) {
        RiverPieces.check();
        Q4PlacementGate.PackedRefusal rejectedWithCleanup = null;
        var release = in.q4Placement == null ? null : in.q4Placement.releaseForRetry();
        // Only this invocation's lease keeps the immutable arc pages readable across release.run().
        var lease = release instanceof HydrologyInput.Q4Retry owner ? owner : null;
        var graph = lease != null && in.adaptiveEpoch != null ? new ErosionSolver.RetryGraph() : null;
        var material = new SolveMaterial();
        // The second input deliberately has no gate. Keep the original observer until lease close.
        Q4LakePlacement.Pricing prices = null;
        int attempt = 1;
        Throwable primary = null;
        try (lease) {
            prices = Q4LakePlacement.pricing(in.q4Placement);
            if (prices != null) prices.event("Q4_ATTEMPT attempt=1 q4=on");
            try {
                return solveOnce(in, statistics, pitCheck, output, graph, material);
            } catch (Q4PlacementGate.PackedRefusal packed) {
                if (prices != null) prices.event("Q4_PACKED_REFUSAL attempt=1", packed);
                if (release == null || !material.discard(packed)) throw packed;
                if (packed.getSuppressed().length != 0) rejectedWithCleanup = packed;
                in.control.check();
                release.run();
                Q4LakePlacement.transferReceipts(in.q4Placement);
                if (in.control instanceof PublicationProgress progress) progress.recalculating();
                var retry = in.withoutQ4Placement();
                if (prices != null) {
                    attempt = 2;
                    prices.event("Q4_RETRY attempt=2 from=1 target=SOLVE_START q4=off");
                }
                var ordinary = solveOnce(retry, statistics, pitCheck, output, graph, material);
                if (ordinary.statistics != null) {
                    ordinary.statistics.put("q4Admissions", List.of());
                    ordinary.statistics.put("q4PackedFallback", packed.getMessage());
                }
                if (rejectedWithCleanup != null) {
                    // Preserve the original cause chain for the diagnostic consumer.
                    ordinary.result = ordinary.result.withDiagnostic("q4PackedFallbackFailure", rejectedWithCleanup);
                }
                return ordinary;
            }
        } catch (RuntimeException | Error failure) {
            primary = failure;
            if (rejectedWithCleanup != null && rejectedWithCleanup != failure) failure.addSuppressed(rejectedWithCleanup);
            // A failed graph lease close also prevents handoff to the material caller.
            material.discard(failure);
            throw failure;
        } finally {
            java.lang.ref.Reference.reachabilityFence(graph);
            if (prices != null) {
                try {
                    prices.event("Q4_SOLVE_END attempt=" + attempt + " result=" + (primary == null ? "PASS" : "FAILED"), primary);
                } catch (RuntimeException | Error failure) {
                    // An observer error or a failed warning can still prevent the handoff.
                    material.discard(failure);
                    throw failure;
                }
            }
        }
    }

    private static Detailed solveOnce(HydrologyInput in, boolean statistics, boolean pitCheck, Output output,
                                       ErosionSolver.RetryGraph graph, SolveMaterial material) {
        // The other outputs hand the coarse drivers to their caller.
        try (var loan = output == Output.PUBLICATION ? DriverLoan.open(in) : null) {
            return solveOnce(in, statistics, pitCheck, output, graph, material, loan);
        }
    }

    private static Detailed solveOnce(HydrologyInput in, boolean statistics, boolean pitCheck, Output output,
                                       ErosionSolver.RetryGraph graph, SolveMaterial material, DriverLoan loan) {
        Detailed out = in.erosion.stepSchedule.isEmpty()
            ? solveLevel(in, statistics, pitCheck, null, false, 0, output, graph, material, loan)
            : solveScheduled(in, statistics, pitCheck, output, material);
        StoredForm before = out.joinReference;
        if (output != Output.JOIN_REFERENCE) out.joinReference = null;
        if (before != null && !out.result.empty) {
            HydrologyResult result = out.result;
            out.finishing.start("drainageJoins");
            StoredForm joined = DrainageJoins.certify(before, result.stored, in, out.finishing, out.carry);
            out.finishing.stop();
            if (joined != result.stored)
                out.result = new HydrologyResult(false, null, joined, result.statistics, result.excludedNodes);
        }
        if (!out.result.empty && out.solve != null && out.solve.adaptiveFlow != null) {
            var result = out.result;
            out.finishing.start("adaptiveFacts");
            var usedCorridors = in.network.c4Hydraulics && out.network != null
                ? out.network.usedFineCorridors : out.solve.fineCorridors;
            long coverageStart = EvolutionMetrics.startCoverage(), coverageCpu = EvolutionMetrics.coordinator();
            // The columns of the network and the pack have gone.
            RegularDrainage.settle(out.solve.adaptiveFlow, ErosionSolver.networkMaterial(out.solve));
            var stored = result.stored.withAdaptiveFacts(null, usedCorridors, out.solve.adaptiveFlow, in.adaptiveEpoch.coverage());
            EvolutionMetrics.coverage(coverageStart, coverageCpu, out.solve.adaptiveFlow);
            if (out.solve.epochEvents != null) {
                var history = out.solve.epochEvents.stored();
                var planform = out.solve.epochPlanform;
                if (planform != null) {
                    var phases = java.util.stream.Stream.concat(planform.endedIncision().stream(), planform.incision().stream())
                        .map(lineage -> new EpochHistoryFacts.Phase(lineage.later().reach, lineage.later().basin,
                            lineage.earlier().key(), lineage.earlier().geometry(), lineage.earlier().grade(),
                            lineage.laterKey(), lineage.later(), lineage.laterGrade(), lineage.meanCutBlocks(),
                            lineage.debitedCubicBlocks())).toList();
                    history = history.withPhases(phases);
                }
                stored = stored.withEpochHistory(history);
                    var valleys = ValleyPointAssembly.compile(in, out.state, out.solve.routing,
                        DryRivers.activeNetwork(out.network, stored.vectors), stored, in.control);
                PublicationProgress.report(in.control, PublicationProgress.Step.VALLEYS, 1, 1);
                var heritage = RelictTerraceAssembly.finish(out.solve.relictTerraces, out.state, out.network,
                    out.solve.routing, out.solve.adaptiveFlow, in, in.control);
                PublicationProgress.report(in.control, PublicationProgress.Step.TERRACES, 1, 1);
                var membership = new ArrayList<PointMembershipIndex.Entry>(valleys.entries());
                membership.addAll(heritage.memberships());
                var landforms = LandformFacts.of(List.of(), valleys.valleys(), membership, valleys.activePieces())
                    .withHistoryFeatures(heritage.relicts(), heritage.treads());
                stored = stored.withLandformFacts(landforms);
            }
            // Coverage, fine corridors and heritage now own their canonical values. The final
            // placement pass can allocate its tiles without pinning the whole native flow.
            if (output == Output.PUBLICATION) {
                material.release();
                PublicationHandover.toSurvey(out.solve);
                in.control.publicationShape(out.network, out.state.lakeCount, out.solve.q4Admissions);
                out.carry = null;
            }
            if (in.adaptiveEpoch.exactFinish() != null) {
                in.control.check();
                var exact = in.adaptiveEpoch.exactFinish().compile(stored, out.state, in.control);
                stored = stored.withBlockFacts(exact);
                if (out.statistics != null) {
                    out.statistics.put("exactBlockColumns", exact.columns().size());
                    out.statistics.put("safetyShortfalls", out.state.safetyShortfalls);
                    out.statistics.put("safetyFallbackGroups", out.state.safetyFallbackGroups);
                    out.statistics.put("safetyFallbackColumns", out.state.safetyFallbackColumns);
                }
            }
            stored = CaptureTraceAssembly.finish(out.solve.epochEvents, stored, in.blockBase, in.control);
            if (!out.solve.q4Admissions.isEmpty()) {
                try (var reader = FluvialReader.open(stored, BlockCompositionAssembly.Lease.none())) {
                    Q4LakePlacement.verifyFinal(in.q4Placement, out.solve.q4Admissions, reader, in.control);
                }
            }
            if (out.rivers != null) {
                out.finishing.start("riverDeltas");
                var lease = output == Output.PUBLICATION && in.control instanceof ReaderOwner owner
                    ? owner.readerLease(stored) : BlockCompositionAssembly.Lease.none();
                // The deltas leave the lake heads and their lakes alone, so what has been verified above stays true.
                stored = RiverDeltas.grow(in, stored, out.rivers, out.solve.q4Admissions, RiverDeltas.account(lease), lease, out.statistics);
                out.rivers = null;
                PublicationProgress.report(in.control, PublicationProgress.Step.DELTAS, 1, 1);
            }
            // Place of RiverPieces.MOUTHS: after the deltas, which choose their mouths first.
            out.result = new HydrologyResult(false, null, stored, result.statistics, result.excludedNodes);
            out.finishing.stop();
        }
        if (out.state != null) {
            out.state.epochDrivers = null;
            out.state.openingNativeCover = null;
            out.state.finalSlopeCover = java.util.Map.of();
        }
        out.carry = null;
        // Drainage proofs and surveys use the spill surface. Verification and preview use the finished ground.
        out.result.stored.header.read.forProducer(StoredForm.CURRENT_PRODUCER);
        if (out.statistics != null) out.statistics.put("17_finishing", out.finishing.seconds());
        return out;
    }

    /** One level of a 5b-study step schedule: lattice factor (1 = the input's), steps, share of the landscape age. */
    record Level(int factor, int steps, double share) {
    }

    /** Parses and checks {@link ErosionParameters#stepSchedule}: coarse first, each factor a multiple of the next, last 1. */
    static java.util.List<Level> levels(String schedule) {
        java.util.List<Level> out = new java.util.ArrayList<>();
        double total = 0.0;
        for (String part : schedule.split(",")) {
            String[] f = part.trim().split(":");
            if (f.length != 3) throw new IllegalArgumentException("stepSchedule level '" + part + "' is not factor:steps:share");
            Level l = new Level(Integer.parseInt(f[0].trim()), Integer.parseInt(f[1].trim()), Double.parseDouble(f[2].trim()));
            if (l.factor < 1 || l.steps < 1 || !(l.share > 0.0)) throw new IllegalArgumentException("stepSchedule level '" + part + "' out of range");
            if (!out.isEmpty() && out.get(out.size() - 1).factor % l.factor != 0) {
                throw new IllegalArgumentException("stepSchedule factors must each divide the previous one");
            }
            if (!out.isEmpty() && out.get(out.size() - 1).factor == l.factor) throw new IllegalArgumentException("stepSchedule factors must fall");
            total += l.share;
            out.add(l);
        }
        if (out.get(out.size() - 1).factor != 1) throw new IllegalArgumentException("stepSchedule must end on factor 1");
        if (Math.abs(total - 1.0) > 1e-9) throw new IllegalArgumentException("stepSchedule shares must sum to 1, not " + total);
        return out;
    }

    /**
     * 5b study, coarse to fine: each level solves the input injected onto a lattice F times coarser (node (F i, F j), same
     * origin) for its steps with its share of K T; per step the diffusion, lateral planation and graded drop follow the
     * step's share of the age ({@code dt / dt of the fine 30-step run}), the diffusion also 1 / F^2 and the bluff margin
     * 1 / F (both counted in nodes). The cuts of a level (min(dz, 0); fills are redone by the next conditioning) are
     * prolonged bilinearly to the next level's lattice and become its starting surface ({@link ErosionState#initialSurface});
     * where all four cuts are 0 the node starts at RTF's height bit for bit. The last level is the input's lattice and
     * gives the result.
     */
    private static Detailed solveScheduled(HydrologyInput in, boolean statistics, boolean pitCheck, Output output,
                                            SolveMaterial material) {
        ErosionParameters p = in.erosion;
        if (p.uplift()) throw new IllegalArgumentException("stepSchedule with forcing B is not part of the study");
        java.util.List<Level> levels = levels(p.stepSchedule);
        if (levels.size() > 1 && p.captureBudget > 0)
            throw new IllegalArgumentException("captureBudget must be zero in a multilevel stepSchedule");
        float[] prevDz = null;
        int prevFactor = 0;
        Detailed last = null;
        int stepOffset = 0;
        for (int k = 0; k < levels.size(); k++) {
            Level l = levels.get(k);
            HydrologyInput li = levelInput(in, l);
            float[] start = prevDz == null ? null : prolong(prevDz, in, prevFactor, l.factor);
            boolean coarse = k < levels.size() - 1;
            last = solveLevel(li, statistics && !coarse, pitCheck && !coarse, start, coarse, stepOffset, output, null, material, null);
            if (p.climatePulse > 0.0) stepOffset = Math.addExact(stepOffset, l.steps);
            if (coarse) {
                ErosionState st = last.state;
                float[] zf = st.finalElevation();
                float[] dz = new float[zf.length];
                for (int i = 0; i < dz.length; i++) dz[i] = st.active(i) ? Math.min(0f, zf[i] - st.z0[i]) : 0f;
                prevDz = dz;
                prevFactor = l.factor;
            }
        }
        return last;
    }

    /** The input on the level's lattice with the level's erosion parameters. */
    static HydrologyInput levelInput(HydrologyInput in, Level l) {
        ErosionParameters p = in.erosion;
        double dtRatio = l.share * p.steps / l.steps;
        ErosionParameters.Builder b = p.toBuilder();
        b.set("stepSchedule", "");
        b.set("steps", Integer.toString(l.steps));
        b.set("strength", Double.toString(p.strength * l.share));
        b.set("diffusion", Double.toString(p.diffusion * dtRatio / ((double) l.factor * l.factor)));
        b.set("lateralPerStep", Double.toString(p.lateralPerStep * dtRatio));
        b.set("gradedDrop", Double.toString(p.gradedDrop * dtRatio));
        b.set("bluffMarginNodes", Double.toString(p.bluffMarginNodes / l.factor));
        if (p.terraces && l.factor != 1) b.set("terraces", "false");
        if (p.beltPlaneMax > 0 && l.factor != 1) b.set("beltPlaneMax", "0");
        ErosionParameters lp = b.build();
        int f = l.factor;
        if (f == 1) {
            return new HydrologyInput(in.originX, in.originZ, in.spacing, in.width, in.height, in.seaLevel, in.baseElevation, in.nodeKind,
                in.owned, in.erodibility, in.rain, lp, in.network, in.read, in.control, in.threadFactory, in.boundaryMode)
                .withBlockBase(in.blockBase).withClimateRunoff(in.climateRunoff).withAdaptiveEpoch(in.adaptiveEpoch).withCraters(in.craters);
        }
        int w = (in.width - 1) / f + 1;
        int h = (in.height - 1) / f + 1;
        float[] base = new float[w * h];
        byte[] kind = new byte[w * h];
        byte[] owned = new byte[w * h];
        float[] erod = new float[w * h];
        float[] rain = new float[w * h];
        for (int j = 0; j < h; j++) {
            for (int i = 0; i < w; i++) {
                int c = j * w + i;
                int s = (j * f) * in.width + i * f;
                base[c] = in.baseElevation[s];
                kind[c] = in.nodeKind[s];
                owned[c] = in.owned[s];
                erod[c] = in.erodibility[s];
                rain[c] = in.rain[s];
            }
        }
        return new HydrologyInput(in.originX, in.originZ, in.spacing * f, w, h, in.seaLevel, base, kind, owned, erod, rain, lp,
            in.network, in.read, in.control, in.threadFactory, in.boundaryMode)
                .withClimateRunoff(in.climateRunoff).withAdaptiveEpoch(in.adaptiveEpoch).withCraters(in.craters);
    }

    /** Bilinear prolongation of a correction from the lattice {@code from} times coarser to the one {@code to} times coarser. */
    static float[] prolong(float[] dz, HydrologyInput in, int from, int to) {
        int wf = (in.width - 1) / from + 1;
        int hf = (in.height - 1) / from + 1;
        int wt = (in.width - 1) / to + 1;
        int ht = (in.height - 1) / to + 1;
        int q = from / to;
        float[] out = new float[wt * ht];
        for (int j = 0; j < ht; j++) {
            int cj = Math.min(j / q, hf - 1);
            int cj1 = Math.min(cj + 1, hf - 1);
            double tz = cj1 == cj ? 0.0 : (j - cj * q) / (double) q;
            for (int i = 0; i < wt; i++) {
                int ci = Math.min(i / q, wf - 1);
                int ci1 = Math.min(ci + 1, wf - 1);
                double tx = ci1 == ci ? 0.0 : (i - ci * q) / (double) q;
                float a = dz[cj * wf + ci];
                float b = dz[cj * wf + ci1];
                float c = dz[cj1 * wf + ci];
                float d = dz[cj1 * wf + ci1];
                if (a == 0f && b == 0f && c == 0f && d == 0f) continue;
                out[j * wt + i] = (float) ((1 - tz) * ((1 - tx) * a + tx * b) + tz * ((1 - tx) * c + tx * d));
            }
        }
        return out;
    }

    private static Detailed solveLevel(HydrologyInput in, boolean statistics, boolean pitCheck,
                                       float[] startDz, boolean coarse, int stepOffset, Output output,
                                       ErosionSolver.RetryGraph graph, SolveMaterial material, DriverLoan loan) {
        boolean keepBaseFlow = output == Output.DETAILED || output == Output.JOIN_REFERENCE;
        Detailed out = new Detailed();
        SolveControl control = in.control;
        ErosionParameters p = in.erosion;
        Lattice lat = new Lattice(in.width, in.height, in.spacing);
        int n = lat.size;
        boolean ownedDivide = in.boundaryMode == HydrologyInput.BoundaryMode.OWNED_DIVIDE;
        // Only a cut turns land into OUTSIDE.
        byte[] kind = ownedDivide ? in.nodeKind : in.nodeKind.clone();
        if (!ownedDivide) {
            for (int i = 0; i < n; i++) if (kind[i] == HydrologyInput.LAND && lat.onBorder(i)) kind[i] = HydrologyInput.OUTSIDE;
        }
        int givenOutside = 0;
        boolean partitioned = ownedDivide;
        for (int i = 0; i < n; i++) {
            if (kind[i] == HydrologyInput.OUTSIDE) givenOutside++;
            if (kind[i] == HydrologyInput.FOREIGN_LAND) partitioned = true;
        }

        control.check();
        control.progress("exclusion", 0.0);
        int excluded = !ownedDivide && givenOutside > 0 ? exclude(in, lat, kind, partitioned) : 0;
        control.progress("exclusion", 1.0);
        BitSet cutFrozen = frozenBand(lat, kind);
        if (in.craters != null) in.craters.freeze(in, kind, cutFrozen::set);
        BitSet foreignFrozen = partitioned ? foreignBand(lat, kind) : null;
        int acrossWater = partitioned ? acrossWater(in, lat, kind, foreignFrozen) : 0;
        BitSet edgeFrozen = ownedDivide ? edgeFrozenBand(lat, kind) : null;
        if (in.craters != null && edgeFrozen != null) edgeFrozen.andNot(cutFrozen);
        BitSet frozen = cutFrozen;
        if (partitioned) {
            foreignFrozen.andNot(cutFrozen);
            frozen = (BitSet) cutFrozen.clone();
            frozen.or(foreignFrozen);
            if (edgeFrozen != null) frozen.or(edgeFrozen);
        }
        out.kinds = kind;
        out.frozen = frozen;
        out.foreignFrozen = foreignFrozen;
        out.edgeFrozen = edgeFrozen;
        int solvable = 0;
        for (int i = 0; i < n; i++) if (kind[i] == HydrologyInput.LAND && !frozen.get(i)) solvable++;

        ReadParameters read = in.read.copy();
        read.sameLakeInletBed = p.epochFlow && p.uplift();
        read.localBankFreeboard = p.epochFlow && p.uplift();
        read.c4Hydraulics = epochChannels(in);
        read.heldBetweenRivers = in.network.naturalCourses;
        if (!p.terraces || solvable == 0) read.riserWidth = ReadParameters.DEFAULT_RISER_WIDTH;
        int version = in.adaptiveEpoch == null && in.climateRunoff == null ? StoredForm.LEGACY_VERSION : StoredForm.VERSION;
        StoredForm.Header header = new StoredForm.Header(version, in.originX, in.originZ, in.spacing, in.width, in.height,
            in.seaLevel, read);
        if (solvable == 0) {
            if (partitioned && hasOwnedLand(in, kind)) {
                return fixedPartition(in, lat, header, kind, cutFrozen, foreignFrozen, edgeFrozen, frozen, excluded, acrossWater, out);
            }
            Map<String, Object> stats = new LinkedHashMap<>();
            String reason = "no land drains to the sea inside the lattice (" + excluded + " land nodes drain through OUTSIDE)";
            stats.put("empty", reason);
            if (partitioned) {
                out.partition = partitionDiagnostics(in, kind, foreignFrozen, edgeFrozen, null, null, null, acrossWater);
                stats.put("12_partition", out.partition.asMap());
            }
            ChannelVectors none = new ChannelVectors(new int[1], new float[0], new float[0], new float[0], new float[0], new float[0],
                new int[0], new int[0], new byte[0], new float[0], new int[0], in.originX, in.originZ, 1, 1, new int[2], new int[0]);
            out.result = new HydrologyResult(true, reason, new StoredForm(header, new StoredForm.Tile[header.tilesX * header.tilesZ], none),
                stats, excluded);
            return out;
        }

        byte[] land = new byte[n];
        for (int i = 0; i < n; i++) land[i] = (byte) (kind[i] == HydrologyInput.LAND && !frozen.get(i) ? 1 : 0);
        if (in.driverControls != null) out.finishing.start("drivers");
        var drivers = in.driverControls == null ? null : continuousDrivers(in, land, loan);
        if (in.driverControls != null) out.finishing.stop();
        float[] erodibility = drivers == null ? in.erodibility : drivers.rock;
        float[] materialRain = drivers == null ? in.rain : drivers.rain;
        ClimateRunoffControls.Sampled preparedRunoff = null;
        if (in.climateRunoff != null) {
            try (var workers = new RowParallel(p.threads, in.threadFactory, control)) {
                preparedRunoff = in.climateRunoff.sample(in.originX, in.originZ, in.spacing, in.width, in.height, control, workers);
            }
        }
        float[] runoff = preparedRunoff == null ? materialRain : preparedRunoff.weights();
        if (preparedRunoff != null) {
            for (int i = 0; i < n; i++) {
                if (land[i] == 0 || in.owned[i] == 0) runoff[i] = 0f;
            }
        }
        // The fixed epochs only read the input terrain when they can derive every fixed outlet.
        boolean borrowed = in.adaptiveEpoch != null && p.epochFlow && p.uplift();
        ErosionState st = new ErosionState(lat, borrowed ? in.baseElevation : in.baseElevation.clone(), land, erodibility,
            materialRain, runoff, in.seaLevel);
        land = null;
        st.regions = ErosionSolver.regions(control);
        st.epochDrivers = drivers == null || preparedRunoff == null ? drivers : drivers.withRunoff(runoff);
        st.ownsDrivers = drivers != null && loan == null;
        drivers = null;
        if (loan != null) loan.borrower(st);
        for (int i = 0; i < n; i++) if (kind[i] == HydrologyInput.OUTSIDE || cutFrozen.get(i)) st.makeWall(i);
        if (partitioned) partitionOutlets(st, kind, foreignFrozen, edgeFrozen, in.craters);
        if (p.epochFlow) st.configureEpoch(in, kind);
        GlacierBasins.attach(in, st);
        if (borrowed && !st.borrowTerrain()) st.z0 = in.baseElevation.clone();
        if (startDz != null) {
            float[] surface = new float[n];
            for (int i = 0; i < n; i++) {
                if (st.active(i)) {
                    surface[i] = st.z0[i] + startDz[i];
                    st.z[i] = surface[i];
                } else {
                    surface[i] = st.z0[i];
                }
            }
            st.initialSurface = surface;
        }
        // 5b: the hillslope flux reads the stored rock value (Drivers.rockValue) as the cliff share of each node, so the lattice
        // and the reader agree on where valley sides stand as cliffs; the values are computed once for both.
        byte[] rock = null;
        if (p.hillslopeRhoMax > 0.0) {
            rock = rockValues(in, st, n, p.threads);
            // Paired slopes never run CorrectionDiffusion.prepare. Keep the packed rock
            // for publication but only expand it for the flux solver or a detailed caller.
            if (keepBaseFlow || !ErosionSolver.pairedSlopes(st, p)) {
                float[] cliff = new float[n];
                for (int i = 0; i < n; i++) if (st.active(i)) cliff[i] = (rock[i] & 0xff) / 255f;
                st.cliff = cliff;
            }
            if (loan != null) loan.rainToOpeningCover();
        }
        if (read.c4Hydraulics) st.placedChannelParameters = in.network;
        if (RiverPieces.FLOORS.on()) st.floorRule = new FloorShape.Rule(in.network, in.originX, in.originZ);
        // What waits here for the pack, beside the solver and the routing after belt planing. Every array once.
        long callerBytes = st.regions.bytes(rock) + SolverColumns.bytes(cutFrozen) + SolverColumns.bytes(foreignFrozen)
            + SolverColumns.bytes(edgeFrozen) + (frozen == cutFrozen ? 0L : SolverColumns.bytes(frozen))
            + (kind == in.nodeKind ? 0L : st.regions.bytes(kind)) + (loan == null ? 0L : loan.heldBytes());
        ErosionSolver.Result solved = ErosionSolver.run(st, p, null, control, in.threadFactory, pitCheck, stepOffset,
            in.adaptiveEpoch, CourseTerrain.epochs(st, in), keepBaseFlow, callerBytes, graph);
        material.held = solved;
        java.lang.ref.Reference.reachabilityFence(out);
        java.lang.ref.Reference.reachabilityFence(rock);
        if (!p.terraces && p.beltPlaneMax == 0) st.floorRecord = null;
        out.state = st;
        out.solve = solved;
        if (coarse) {
            material.release();
            st.epochDrivers = null;
            st.packColumns = null;
            return out;
        }

        // Every piece that moves ground or sets a mark of a node stands before the first pack, the join reference: the last pack takes
        // over its search for pits only if ground, flags and marks are the same to the bit, and a second search costs a tenth of a solve.
        if (RiverPieces.FANS.on()) RiverFans.beforeNetwork(solved, p, in, pitCheck);
        PublicationProgress.report(control, PublicationProgress.Step.FANS, 1, 1);
        if (output == Output.PUBLICATION) {
            PublicationHandover.toNetwork(solved);
            if (st.epochDrivers instanceof DriverState held) st.epochDrivers = held.withoutSupply();
        }
        control.check();
        st.beginCourses(in.nodeKind, in.read);
        NetworkWorkspace.start(in, st, solved.routing);
        boolean floodplain = in.network.naturalCourses && (RiverPieces.BENDS.on() || RiverPieces.LEVEES.on());
        // Without a flood plain the planed belt routes once more, and a lake below its sill is a pit to that.
        if (in.wornGround != null && (floodplain || p.beltPlaneMax <= 0)) {
            try (var rows = new RowParallel(p.threads, in.threadFactory, control)) {
                LakeRims.settle(in, st, solved.routing, rows);
            }
        }
        SourceGround.lift(in, st, solved.routing);
        // The transaction bank and loop scratch are gone. Restore the network and rill
        // allowance with the final graph still live, before allocating the first selection.
        if (solved.adaptiveHierarchy != null && (st.regularEvolution || solved.adaptiveHierarchy.staged())) {
            NetworkWorkspace.prepare(in, st, solved.routing, statistics);
            solved.adaptiveHierarchy.resumeCoarse(ErosionSolver.networkMaterial(solved),
                solved.adaptiveBaseFlow, solved.adaptiveFlow);
        }
        var selection = solved.epochEvents == null ? null : ActiveChannelSelection.select(st, solved.routing,
            in.originX, in.originZ, in.network.areaChannel, control);
        if (in.blockBase != null) out.carry = new StitchedJoinInputs.Carry();
        // Typed treads come from the epochs. Nothing reads the classes of the lattice then.
        boolean typedTreads = typedTreads(read, in);
        var kindLand = !RiverPieces.TYPES.on() && !RiverPieces.LEVEES.on() ? null : new RiverKinds.Land(solved.routing, rock, in.climateRunoff, in.paleRock,
            st.packColumns == null ? null : st.packColumns.changes());
        ChannelNetwork shared = null;
        RiverPacking single = null;
        BeltPlaning.Report beltPlaning = null;
        if (DrainageJoins.wanted(in)) {
            out.finishing.start("joinReference");
            var reference = referenceNetwork(in, st, solved, selection, kindLand, floodplain, typedTreads);
            if (RiverPieces.GORGES.on()) reference = GorgeRouting.redraw(in, solved, reference, typedTreads, exactOwnedSupport(in), kindLand, statistics);
            if (RiverPieces.LAKES.on()) LakeOutletSill.shape(reference, typedTreads || st.gorges != null || floodplain);
            if (floodplain) beltPlaning = RiverLevees.full(in, solved, reference);
            else RiverPools.apply(in, st, reference, typedTreads || st.gorges != null);
            single = RiverPacking.shared(in, solved, reference, typedTreads);
            if (single == null) out.joinReference = joinReference(in, st, solved, kind, frozen, rock, reference);
            // The reference pack omits the lattice classes carried for the final pack.
            if (typedTreads || st.gorges != null || floodplain) shared = reference;
            else out.joinReference = RiverTable.lay(out.joinReference, reference, in);
        }
        out.finishing.start("network");
        if (solved.evolutionMetrics != null) {
            solved.evolutionMetrics.finish();
            solved.evolutionMetrics = null;
        }
        control.progress("network", 0.0);
        boolean planeBelt = p.beltPlaneMax > 0;
        ChannelNetwork routed = shared != null ? shared : ChannelNetwork.extract(st, solved.routing, in.network, in.originX, in.originZ, p.threads,
            in.threadFactory, planeBelt, !typedTreads, p.epochFlow && p.uplift(), selection,
            !read.c4Hydraulics && solved.epochPlanform == null ? null : solved.fineCorridors,
            solved.adaptiveFlow, exactOwnedSupport(in), control, kindLand);
        if (read.c4Hydraulics && solved.epochPlanform != null) {
            routed.applyCommittedIncision(solved.epochPlanform.incision());
        }
        ChannelNetwork net = RiverPieces.GORGES.on() && out.joinReference == null && single == null
            ? GorgeRouting.redraw(in, solved, routed, typedTreads, exactOwnedSupport(in), kindLand, statistics) : routed;
        if (shared == null && RiverPieces.LAKES.on()) LakeOutletSill.shape(net, true);
        if (shared == null && floodplain) beltPlaning = RiverLevees.full(in, solved, net);
        else if (shared == null) RiverPools.apply(in, st, net);
        if (planeBelt && !floodplain) {
            control.progress("belt planing", 0.0);
            // Without a planform there is no swept belt, whatever the network.
            boolean drawn = selection == null || !ChannelNetwork.evolvesPlanform(in.network);
            ChannelNetwork physical = drawn ? net : ChannelNetwork.extract(st, solved.routing, in.network,
                in.originX, in.originZ, p.threads, in.threadFactory, true, false, p.epochFlow && p.uplift(), null,
                read.c4Hydraulics ? solved.fineCorridors : null, solved.adaptiveFlow, exactOwnedSupport(in), control);
            beltPlaning = BeltPlaning.apply(st, solved, physical, p, in.originX, in.originZ, control);
            if (beltPlaning.lowered > 0) ErosionSolver.routeAfterBelt(solved, p, in, pitCheck);
            control.progress("belt planing", 1.0);
        }
        GorgeRouting.release(st, control);
        BeltRestoration restoration = BeltRestoration.apply(in, st, solved, net);
        if (solved.epochEvents == null) st.epochDrivers = null;
        solved.adaptiveHierarchy = null;
        if (output == Output.PUBLICATION) PublicationHandover.toPack(solved, in.adaptiveEpoch, material::release);
        StoredForm packedBefore = out.joinReference;
        if (restoration != null && in.blockBase != null) {
            out.finishing.start("beltOutlets");
            control.progress("belt outlets", 0.0);
            // Each pack keeps the arrays it has in common with the pack before it.
            var under = pack(in, previewHeader(header), st, solved, net, kind, frozen, rock,
                in.read, planeBelt, false, null, false, true).stored.sharing(out.joinReference);
            BitSet held = frozen;
            byte[] rocks = rock;
            // The restored ground as the readers see it now. Each call packs the current lattice.
            java.util.function.Supplier<StoredForm> restored = () -> pack(in, previewHeader(header), st, solved, net,
                kind, held, rocks, in.read, planeBelt, false, restoration, false, true).stored.sharing(under);
            packedBefore = restoration.limitOutlets(under, restored, in, st, net, out.finishing, out.carry);
            control.progress("belt outlets", 1.0);
        }
        out.finishing.start("network");
        net.finishBeltRelicts();
        out.network = net;
        if (partitioned) out.partition = partitionDiagnostics(in, kind, foreignFrozen, edgeFrozen, st, solved.routing, net, acrossWater);
        control.progress("network", 1.0);
        out.finishing.stop();

        control.check();
        control.progress("statistics", 0.0);
        Map<String, Object> stats;
        if (statistics) {
            long s0 = System.nanoTime();
            stats = Checks.run(solved, net, p);
            long s1 = System.nanoTime();
            control.check();
            stats.put("9_lakeShapes", LakeAudit.summary(LakeAudit.measure(st, in.originX, in.originZ), 0.1, p.lakeMaxArms > 0 ? p.lakeMaxArms : 3));
            long s2 = System.nanoTime();
            control.check();
            stats.put("10_shapeAudit", ShapeAudit.run(st, solved.routing, net, p, in.originX, in.originZ));
            long s3 = System.nanoTime();
            stats.put("13_lakeExits", Checks.lakeExits(solved));
            stats.put("14_lakeBeds", Checks.lakeBeds(solved));
            stats.put("15_lakePieces", Checks.lakePieces(solved));
            @SuppressWarnings("unchecked")
            Map<String, Object> cost = (Map<String, Object>) stats.get("statisticsSeconds");
            cost.put("checks1to8", (s1 - s0) / 1e9);
            cost.put("lakeShapes", (s2 - s1) / 1e9);
            cost.put("shapeAudit", (s3 - s2) / 1e9);
        } else {
            stats = new LinkedHashMap<>();
            stats.put("statistics", "not requested");
            stats.put("8_timing", Checks.timing(solved, p));
        }
        if (partitioned) stats.put("12_partition", out.partition.asMap());
        if (solved.sediment.steps > 0 || beltPlaning != null || restoration != null) {
            Map<String, Object> sediment = solved.sediment.asMap(lat.cellArea());
            if (beltPlaning != null) sediment.put("beltPlaning", beltPlaning.asMap(lat.cellArea(), lat, in.originX, in.originZ));
            if (restoration != null) sediment.put("beltRestoration", restoration.asMap(lat.cellArea()));
            stats.put("13_sediment", sediment);
        }
        if (p.captureBudget > 0) {
            Map<String, Object> cm = new java.util.LinkedHashMap<>(RiverCapture.asMap(solved.captures, lat, in.originX, in.originZ, lat.cellArea()));
            int committed = solved.captures.events.size();
            cm.put("captureBudget", p.captureBudget);
            cm.put("committed", committed);
            cm.put("budgetBinds", committed >= p.captureBudget);
            cm.put("pass", committed < p.captureBudget);
            stats.put("16_captures", cm);
        }
        if (p.stepReport || p.epochFlow) stats.put("16_stepReport", solved.stepReport);
        if (p.epochFlow) {
            stats.put("epochFlow", Round6Contracts.VERSION);
            stats.put("epochValidation", solved.stepReport.size());
            stats.put("landscapeAge", p.steps);
            stats.put("solverSeed", p.seed);
            stats.put("climatePulse", p.climatePulse);
            stats.put("stopReason", solved.stopReason);
        }
        if (preparedRunoff != null) stats.put("climateRunoff", preparedRunoff.receipt());
        String baseFingerprint = solved.adaptiveBaseFlow == null ? solved.adaptiveBaseFingerprint : solved.adaptiveBaseFlow.fingerprint(control);
        if (baseFingerprint != null) {
            stats.put("bootstrapFlowFingerprint", baseFingerprint);
            String ownershipIdentity = in.adaptiveEpoch.domain().source().ownershipFingerprint();
            if (ownershipIdentity != null) stats.put("adaptiveOwnershipFingerprint", ownershipIdentity);
        }
        if (selection != null) {
            stats.put("activeHeads", selection.heads().size());
            stats.put("activeMouths", selection.mouths().size());
            stats.put("committedFineSpans", net.committedFineSpans);
        }
        if (solved.openingCover != null) {
            String driverDigest = in.driverControls.sha256();
            stats.put("driverControlSource", preparedRunoff == null ? driverDigest
                : preparedRunoff.receipt().bindDriverControls(driverDigest));
            stats.put("nativeOpeningCover", solved.openingCover.nativeCubicBlocks());
            stats.put("conditionedOpeningCover", solved.openingCover.conditionedCubicBlocks());
        }
        if (st.joinWetFringe) {
            stats.put("dryRouteCuts", solved.dryRouteCuts);
            stats.put("dryRouteVolume", solved.dryRouteVolume);
        }
        if (in.q4Placement != null) stats.put("q4Admissions", List.copyOf(solved.q4Admissions));
        control.progress("statistics", 1.0);

        control.check();
        control.progress("stored form", 0.0);
        out.finishing.start("storedForm");
        var packed = pack(in, header, st, solved, net, kind, frozen, rock, in.read, planeBelt, p.terraces, restoration, statistics, single == null);
        if (in.network.naturalCourses && st.packColumns != null && RiverDeltas.enabled()) {
            // The columns of the pack still hold the change of every node. Its heights have been stored.
            out.rivers = RiverDeltas.rivers(in, st, net, solved.routing, st.packColumns.changes(), st.packColumns.heights());
        }
        st.packColumns = null;
        packed = new Packed(packed.stored.sharing(packedBefore), packed.delta);
        if (restoration != null) out.restoredSurface = restoration.surface;
        if (st.fans != null) RiverFans.release(st, control);
        if (st.levees != null) RiverLevees.release(st, control);
        st.mouthKinds(null);
        NetworkWorkspace.packed(in, st, output == Output.PUBLICATION);
        StoredForm stored = RiverTable.lay(packed.stored, net, in);
        if (single != null) out.joinReference = single.reference(packed.stored, stored, shared, in);
        else if (shared != null) out.joinReference = RiverTable.reference(out.joinReference, stored, shared, in);
        if (p.terraces && (typedTreads ? st.floorRecord != null : net.terraces != null)) {
            out.finishing.start("terraceDrainage");
            var rounds = new LinkedHashMap<String, Object>();
            stored = TerraceDrainage.certify(stored, in.blockBase, p.threads, in.threadFactory, control, out.finishing,
                out.carry, rounds);
            if (!rounds.isEmpty()) stats.put("18_terraceDrainage", rounds);
        }
        out.finishing.stop();
        if (statistics) stats.put("11_outside", outsideCheck(lat, kind, cutFrozen, packed.delta, net, givenOutside, excluded));
        control.progress("stored form", 1.0);
        out.statistics = stats;
        out.result = new HydrologyResult(false, null, stored, stats, excluded);
        if (solved.adaptiveFlow == null && !solved.q4Admissions.isEmpty()) {
            Q4LakePlacement.verifyFinal(in.q4Placement, solved.q4Admissions, out.result.reader(), control);
        }
        return out;
    }

    private static StoredForm.Header previewHeader(StoredForm.Header h) {
        return new StoredForm.Header(h.version, h.originX, h.originZ, h.spacing, h.width, h.height, h.seaLevel, h.read.copy());
    }

    private record Packed(StoredForm stored, float[] delta) {}

    /** Whether the channels have the epochs' hydraulic dimensions, in the solve and for the readers of the stored form. */
    private static boolean epochChannels(HydrologyInput in) {
        return in.network.c4Hydraulics && in.adaptiveEpoch != null && in.erosion.epochFlow && in.erosion.uplift();
    }

    /** Whether the epochs' own terrace treads replace the classes of the final lattice. */
    private static boolean typedTreads(ReadParameters read, HydrologyInput in) {
        return read.c4Hydraulics && in.adaptiveEpoch.exactFinish() != null;
    }

    /** The network before belt planing and gorges. */
    static ChannelNetwork referenceNetwork(HydrologyInput in, ErosionState st, ErosionSolver.Result solved,
                                           ActiveChannelSelection.Selection selection, RiverKinds.Land land,
                                           boolean floodplain, boolean typedTreads) {
        var parameters = in.network;
        if (ChannelNetwork.evolvesPlanform(in.network)) {
            var plain = new ChannelNetwork.Parameters();
            in.network.asMap().forEach((name, value) -> plain.set(name, value.toString()));
            parameters = plain.set("entrenched", "0");
        }
        return ChannelNetwork.extract(st, solved.routing, parameters, in.originX, in.originZ,
            in.erosion.threads, in.threadFactory, false, floodplain && in.erosion.terraces && !typedTreads,
            in.erosion.epochFlow && in.erosion.uplift(), selection,
            !epochChannels(in) && solved.epochPlanform == null ? null : solved.fineCorridors,
            solved.adaptiveFlow, exactOwnedSupport(in), in.control, land);
    }

    /** The same hydraulic terrain, before either belt manipulation or the terrace reader. */
    static StoredForm joinReference(HydrologyInput in, ErosionState st, ErosionSolver.Result solved,
                                    byte[] kind, BitSet frozen, byte[] rock, ChannelNetwork network) {
        var read = in.read.copy().set("cliffBands", "0");
        read.sameLakeInletBed = in.erosion.epochFlow && in.erosion.uplift();
        read.localBankFreeboard = in.erosion.epochFlow && in.erosion.uplift();
        read.c4Hydraulics = epochChannels(in);
        read.heldBetweenRivers = in.network.naturalCourses;
        int version = in.adaptiveEpoch == null && in.climateRunoff == null ? StoredForm.LEGACY_VERSION : StoredForm.VERSION;
        var header = new StoredForm.Header(version, in.originX, in.originZ, in.spacing, in.width, in.height, in.seaLevel, read);
        return pack(in, header, st, solved, network, kind, frozen, rock, read, false, false, null, false, true).stored;
    }

    private static OwnedBase exactOwnedSupport(HydrologyInput in) {
        if (in.adaptiveEpoch == null || !in.erosion.uplift()) return null;
        var domain = in.adaptiveEpoch.domain();
        var terrain = domain.source();
        return new OwnedBase() {
            @Override public double height(int x, int z) {
                var site = terrain.exactSample(x, z);
                return site == null || site.kind() != AdaptiveDrainage.Kind.OWNED ? Double.NaN : site.base().elevation();
            }

            // The census is immutable and open to workers. It answers without a native read.
            @Override public boolean owns(int x, int z) {
                if (!(terrain instanceof AdaptiveSamplingRows census)) return OwnedBase.super.owns(x, z);
                if (!domain.bounds().contains(x, z)) return false;
                boolean[] owned = {false};
                census.samplingRuns(new AdaptiveDrainage.Bounds(x, z, x + 1, z + 1),
                    (row, x0, x1, kind) -> owned[0] = kind == AdaptiveDrainage.Kind.OWNED);
                return owned[0];
            }
        };
    }

    private static Packed pack(HydrologyInput in, StoredForm.Header header, ErosionState st, ErosionSolver.Result solved,
                               ChannelNetwork net, byte[] kind, BitSet frozen, byte[] knownRock, ReadParameters vectorRead,
                               boolean planeBelt, boolean terraceEnabled, BeltRestoration restoration, boolean keepDelta, boolean anotherPack) {
        int n = st.lattice.size;
        SolveControl control = in.control;
        // The packs of a solve follow one another and each writes every value.
        var columns = st.packColumns == null ? new PackColumns(n) : st.packColumns;
        float[] zFinal = restoration == null ? st.finalElevation(columns.heights()) : restoration.surface;
        float[] dz = columns.changes();
        byte[] flags = columns.flags();
        SparseColumn seaFill = st.seaFill;
        boolean typedTreads = typedTreads(header.read, in);
        byte[] terraces = !terraceEnabled || net.terraces == null || typedTreads ? null : net.terraces.levels;
        if (terraces == null) header.read.riserWidth = ReadParameters.DEFAULT_RISER_WIDTH;
        header.read.confinedTerrainWrites = st.epochWriteMask != null;
        header.read.floorShore = st.floorRule != null;
        byte[] flags2 = st.deposited == null && st.corridor == null && st.fans == null && st.levees == null && terraces == null && restoration == null
            && !header.read.confinedTerrainWrites ? null : columns.details();
        // In a landmass with a river table the mark means a swamp or a fan. Every pack of a solve asks alike, whatever its header.
        boolean captureMarks = st.corridor != null && !RiverPieces.table();
        boolean useNetwork = planeBelt || solved.epochEvents != null || st.starts != null;
        float areaChannel = (float) in.network.areaChannel;
        IntPredicate ocean = i -> kind[i] == HydrologyInput.OCEAN;
        IntConsumer packNode = i -> {
            boolean active = st.active(i);
            if (!active) zFinal[i] = seaFill == null ? st.z0[i] : st.z0[i] + seaFill.get(i);
            byte restored = restoration == null ? 0 : restoration.changed[i];
            float oldGround = restored == 0 ? zFinal[i] : st.z[i];
            dz[i] = active ? oldGround - st.z0[i] : (seaFill == null ? 0f : seaFill.get(i));
            int f = 0;
            boolean outside = notOwnable(kind[i]) || frozen.get(i);
            if (in.owned[i] != 0 && !notOwnable(kind[i])) f |= StoredForm.OWNED;
            byte sf = st.flags[i];
            if ((sf & NodeFlags.LAKE) != 0) {
                f |= StoredForm.LAKE;
                if (st.lakeId.get(i) + 1 > Short.MAX_VALUE) throw new IllegalStateException("more than 32767 lakes");
            }
            // The reference route, which has no epochs, keeps its pinned form.
            boolean floor = in.erosion.epochFlow ? StoredForm.keepsFloor(sf, st.lattice, ocean, i) : (sf & NodeFlags.FLOODPLAIN) != 0;
            if (floor) f |= StoredForm.FLOODPLAIN;
            if ((sf & NodeFlags.FILLED) != 0) f |= StoredForm.FILLED;
            boolean channel = useNetwork ? net.nodeOrder[i] != 0
                : active && (sf & NodeFlags.LAKE) == 0 && solved.routing.area[i] >= areaChannel;
            if (channel) f |= StoredForm.CHANNEL;
            if (active && !channel && (sf & (NodeFlags.LAKE | NodeFlags.FLOODPLAIN | NodeFlags.FILLED)) == 0 && dz[i] < -1f) {
                f |= StoredForm.WALL;
            }
            if (ocean.test(i)) f |= StoredForm.OCEAN;
            if (outside) f |= StoredForm.OUTSIDE;
            if (restored != 0) f = BeltRestoration.flags(f, restored);
            flags[i] = (byte) f;
            if (flags2 != null) {
                float laid = st.deposited == null ? 0f : !active ? (seaFill == null ? 0f : seaFill.get(i))
                    : (sf & NodeFlags.LAKE) != 0 ? st.lakeBedFill.get(i) : st.deposited.get(i);
                int g = 0;
                if (laid > 0f) g |= StoredForm.RAISED;
                if (laid >= 1f && active && (sf & NodeFlags.LAKE) == 0) g |= StoredForm.DEPOSIT;
                if ((captureMarks && st.corridor[i] != 0) || (st.fans != null && st.fans.raised(i))) g |= StoredForm.CORRIDOR;
                if (st.levees != null && floor && st.levees.wet.get(i)) g |= StoredForm.CORRIDOR;
                if (terraces != null && restored == 0) g |= terraces[i];
                if (restored != 0) g |= StoredForm.ENTRENCHED;
                // The retreat mask is read support only. Keep dz and zFinal on the
                // ordinary material path above, including independent later repairs.
                if (header.read.confinedTerrainWrites && active && st.epochWriteMask.supportsRead(i)) g |= StoredForm.WRITE_SUPPORT;
                flags2[i] = (byte) g;
            }
        };
        // The projection changes none of what these read.
        IntUnaryOperator lake = i -> (st.flags[i] & NodeFlags.LAKE) == 0 ? 0 : st.lakeId.get(i) + 1;
        IntUnaryOperator rock = knownRock != null ? i -> knownRock[i]
            : i -> Drivers.rockValue(in.baseElevation, st.kRock, st.rain, in.width, in.height, in.spacing, i);
        IntUnaryOperator alluvium = st.alluvium == null ? null : i -> {
            float h = !st.active(i) ? (seaFill == null ? 0f : seaFill.get(i))
                : (st.flags[i] & NodeFlags.LAKE) != 0 ? (st.lakeBedFill == null ? 0f : st.lakeBedFill.get(i)) : st.alluvium[i];
            return (int) Math.min(255L, Math.round(h / StoredForm.ALLUVIUM_QUANTUM));
        };
        int width = st.lattice.width;
        // A node writes only its own values. The only refusal, too many lakes, is the same for every node.
        try (var rows = new RowParallel(in.erosion.threads, in.threadFactory, control)) {
            rows.forRows(st.lattice.height, (from, to) -> {
                for (int i = from * width, end = to * width; i < end; i++) packNode.accept(i);
            });
        }
        control.check();
        StoredForm.Tile[] tiles;
        try {
            ValleyGradeProjection.project(in, st, solved.routing, net, dz, zFinal, flags, flags2, anotherPack);
            try (var rows = new RowParallel(in.erosion.threads, in.threadFactory, control)) {
                tiles = StoredForm.buildTiles(header, dz, zFinal, flags, lake, rock, alluvium, flags2, st.deposited,
                    restoration == null ? null : st.z0, rows);
            }
        } finally {
            if (restoration != null) ValleyGradeProjection.release(st, zFinal, flags);
        }
        PublicationProgress.report(control, PublicationProgress.Step.TILES, 1, 1);
        ChannelVectors vectors = ChannelVectors.build(net, st, vectorRead, in.originX, in.originZ);
        LakeRidge.shape(header, tiles, vectors, st, control);
        var stored = new StoredForm(header, tiles, vectors, StoredForm.CaptureTable.of(solved.captures));
        return new Packed(stored, keepDelta ? dz : null);
    }

    /** The stored rock value of every node (Drivers.rockValue). */
    private static byte[] rockValues(HydrologyInput in, ErosionState state, int n, int threads) {
        byte[] rock = new byte[n];
        int w = in.width;
        // A pure function per node: rows on the solve's workers give the same bytes as the serial loop.
        try (RowParallel parallel = new RowParallel(threads, in.threadFactory, in.control)) {
            parallel.forRows(in.height, (a, b) -> {
                for (int i = a * w, e = b * w; i < e; i++) {
                    rock[i] = (byte) Drivers.rockValue(in.baseElevation, state.kRock, state.rain, in.width, in.height, in.spacing, i);
                }
            });
        }
        return rock;
    }

    // Bank and supply are zero off the owned land, which is about half of a lattice.
    private record DriverState(float[] rock, float[] rain, float[] runoff, SparseColumn bank, SparseColumn supply,
                               Round6Contracts.ReliefHistory baseLevelHistory) implements Round6Contracts.DriverFields {
        DriverState withRunoff(float[] weights) {
            return new DriverState(rock, null, weights, bank, supply, baseLevelHistory);
        }

        /** After the last epoch: only epoch steps read the loose material. */
        DriverState withoutSupply() { return new DriverState(rock, rain, runoff, bank, null, baseLevelHistory); }

        @Override public float erodibility(int node) { return rock[node]; }
        @Override public float runoff(int node) { return runoff[node]; }
        @Override public float bankResistance(int node) { return bank.get(node); }
        @Override public float sedimentSupply(int node) { return supply.get(node); }
        @Override public boolean hasSedimentSupply() { return supply != null; }
        @Override public long heldBytes() { return SolverColumns.bytes(bank) + SolverColumns.bytes(supply); }
        @Override public double upliftRate() { return 0.0; }
        @Override public double climatePulse() { return 0.0; }
    }

    /** Rock and rain go into the columns of the loan, and without one into copies of the sampled values. */
    private static DriverState continuousDrivers(HydrologyInput in, byte[] land, DriverLoan loan) {
        int ox = Math.toIntExact((long) in.originX);
        int oz = Math.toIntExact((long) in.originZ);
        int spacing = Math.toIntExact((long) in.spacing);
        if (ox != in.originX || oz != in.originZ || spacing != in.spacing) {
            throw new IllegalArgumentException("Raw driver controls use integer world coordinates");
        }
        Math.addExact(ox, Math.multiplyExact(in.width - 1, spacing));
        Math.addExact(oz, Math.multiplyExact(in.height - 1, spacing));
        var nodes = new Drivers.DriverNodes() {
            @Override public int size() { return land.length; }
            @Override public int x(int node) { return ox + node % in.width * spacing; }
            @Override public int z(int node) { return oz + node / in.width * spacing; }
            @Override public float baseSlope(int node) {
                return Drivers.meanSlope(in.baseElevation, in.width, in.height, in.spacing, node);
            }
            @Override public boolean owned(int node) { return land[node] != 0; }
        };
        ErosionParameters p = in.erosion;
        var settings = p.round6();
        var relief = new Round6Contracts.ReliefHistory(p.upliftFactor, p.upliftSteps, p.upliftAdditive);
        in.control.progress("drivers", 0.0);
        try (var workers = new RowParallel(p.threads, in.threadFactory, in.control)) {
            float[] rock = loan == null ? in.erodibility.clone() : loan.rock();
            float[] runoff = loan == null ? in.rain.clone() : loan.rain();
            var bank = new SparseColumn(land.length, 0f);
            var supply = new SparseColumn(land.length, 0f);
            Drivers.fill(in.driverControls.grid(), nodes, settings, workers, rock, runoff, bank, supply);
            in.control.progress("drivers", 1.0);
            return new DriverState(rock, runoff, runoff, bank, supply, relief);
        }
    }

    /** Marks LAND draining through OUTSIDE as OUTSIDE; returns their number. */
    private static int exclude(HydrologyInput in, Lattice lat, byte[] kind, boolean partitioned) {
        int n = lat.size;
        ErosionParameters p = in.erosion;
        byte[] land = new byte[n];
        for (int i = 0; i < n; i++) land[i] = (byte) (kind[i] == HydrologyInput.LAND ? 1 : 0);
        ErosionState pre = new ErosionState(lat, in.baseElevation.clone(), land, in.erodibility, in.rain, in.seaLevel);
        if (partitioned) partitionOutlets(pre, kind, null, null, null);
        if (in.craters != null) in.craters.freeze(in, kind, pre::makeWall);
        FlowRouting fr;
        try (RowParallel parallel = new RowParallel(p.threads, in.threadFactory, in.control)) {
            HydrologicalConditioner.condition(pre, p, pre.z0, p.breachMaxDepth > 0.0, in.control, parallel);
            in.control.check();
            fr = new FlowRouting(lat);
            parallel.forRows(lat.height, (a, b) -> fr.computeReceivers(pre, p, null, a, b));
            fr.buildStack(pre, parallel);
        }
        boolean[] drainsOut = new boolean[n];
        int excluded = 0;
        for (int q = 0; q < fr.stackSize; q++) {
            int i = fr.stack[q];
            int r = fr.receiver[i];
            drainsOut[i] = r < 0 ? kind[i] == HydrologyInput.OUTSIDE : drainsOut[r];
        }
        for (int i = 0; i < n; i++) {
            if (kind[i] == HydrologyInput.LAND && drainsOut[i]) {
                kind[i] = HydrologyInput.OUTSIDE;
                excluded++;
            }
        }
        return excluded;
    }

    private static BitSet frozenBand(Lattice lat, byte[] kind) {
        int w = lat.width;
        int h = lat.height;
        BitSet frozen = new BitSet();
        for (int i = 0; i < lat.size; i++) {
            if (kind[i] != HydrologyInput.OUTSIDE) continue;
            int x = i % w;
            int z = i / w;
            for (int dz = -FROZEN_BAND; dz <= FROZEN_BAND; dz++) {
                for (int dx = -FROZEN_BAND; dx <= FROZEN_BAND; dx++) {
                    int xx = x + dx;
                    int zz = z + dz;
                    if (xx < 0 || zz < 0 || xx >= w || zz >= h) continue;
                    int j = zz * w + xx;
                    if (kind[j] == HydrologyInput.LAND) frozen.set(j);
                }
            }
        }
        return frozen;
    }

    /**
     * LAND reached from FOREIGN_LAND within FROZEN_BAND 8-neighbour steps along land: OCEAN and UNOWNED_LAND (land not
     * contiguous with this landmass) stop the band, and a diagonal step needs one of the two cardinal nodes it passes between
     * to be land that does not stop it. Foreign land across a strait therefore freezes nothing, while land contiguous at the
     * lattice's resolution does.
     */
    private static BitSet foreignBand(Lattice lat, byte[] kind) {
        return landBand(lat, kind, i -> kind[i] == HydrologyInput.FOREIGN_LAND);
    }

    private static boolean stopsBand(byte kind) {
        return kind == HydrologyInput.OCEAN || kind == HydrologyInput.UNOWNED_LAND;
    }

    /** LAND within FROZEN_BAND steps of a seed along land, seeds included; see {@link #foreignBand}. */
    private static BitSet landBand(Lattice lat, byte[] kind, java.util.function.IntPredicate seed) {
        int w = lat.width;
        int h = lat.height;
        BitSet frozen = new BitSet(lat.size);
        byte[] steps = new byte[lat.size];
        java.util.Arrays.fill(steps, Byte.MAX_VALUE);
        int[] queue = new int[lat.size];
        int tail = 0;
        for (int i = 0; i < lat.size; i++) {
            if (seed.test(i)) {
                steps[i] = 0;
                queue[tail++] = i;
                if (kind[i] == HydrologyInput.LAND) frozen.set(i);
            }
        }
        for (int head = 0; head < tail; head++) {
            int i = queue[head];
            if (steps[i] >= FROZEN_BAND) continue;
            int x = i % w;
            int z = i / w;
            for (int k = 0; k < 8; k++) {
                int xx = x + Lattice.DX[k];
                int zz = z + Lattice.DZ[k];
                if (xx < 0 || zz < 0 || xx >= w || zz >= h) continue;
                int j = zz * w + xx;
                if (stopsBand(kind[j]) || steps[j] <= steps[i] + 1) continue;
                if (Lattice.DX[k] != 0 && Lattice.DZ[k] != 0 && stopsBand(kind[z * w + xx]) && stopsBand(kind[zz * w + x])) continue;
                steps[j] = (byte) (steps[i] + 1);
                queue[tail++] = j;
                if (kind[j] == HydrologyInput.LAND) frozen.set(j);
            }
        }
        return frozen;
    }

    /** Owned LAND the square band of the same radius would have frozen across open water (diagnostics only). */
    private static int acrossWater(HydrologyInput in, Lattice lat, byte[] kind, BitSet band) {
        try (var workers = new RowParallel(in.erosion.threads, in.threadFactory, in.control)) {
            return PartitionCensus.foreignReachOutside(lat, kind, band, FROZEN_BAND, workers);
        }
    }

    /**
     * Border land and border land of another kind freeze the LAND support along land, as the foreign band does; border ocean
     * remains an open sea-level outlet and border UNOWNED_LAND seeds nothing.
     */
    private static BitSet edgeFrozenBand(Lattice lat, byte[] kind) {
        return landBand(lat, kind, i -> lat.onBorder(i) && !stopsBand(kind[i]));
    }

    private static void partitionOutlets(ErosionState st, byte[] kind, BitSet foreignFrozen, BitSet edgeFrozen, CraterReserve craters) {
        for (int i = 0; i < kind.length; i++) {
            if (kind[i] == HydrologyInput.OCEAN) st.makeFixedOutlet(i, (float) st.seaLevel);
            else if (kind[i] == HydrologyInput.FOREIGN_LAND || kind[i] == HydrologyInput.UNOWNED_LAND
                || foreignFrozen != null && foreignFrozen.get(i) || edgeFrozen != null && edgeFrozen.get(i)) {
                // 5e: a band outlet is no sea outlet: no capture with it as either catchment's outlet.
                if (craters == null || !st.wall(i)) st.makeBandOutlet(i, st.z0[i]);
            }
        }
    }

    private static boolean notOwnable(byte kind) {
        return kind == HydrologyInput.OUTSIDE || kind == HydrologyInput.FOREIGN_LAND || kind == HydrologyInput.UNOWNED_LAND;
    }

    private static boolean hasOwnedLand(HydrologyInput in, byte[] kind) {
        for (int i = 0; i < kind.length; i++) if (kind[i] == HydrologyInput.LAND && in.owned[i] != 0) return true;
        return false;
    }

    private static Detailed fixedPartition(HydrologyInput in, Lattice lat, StoredForm.Header header, byte[] kind,
                                           BitSet cutFrozen, BitSet foreignFrozen, BitSet edgeFrozen, BitSet frozen, int excluded,
                                           int acrossWater, Detailed out) {
        in.control.check();
        in.control.progress("stored form", 0.0);
        int n = lat.size;
        ErosionState st = new ErosionState(lat, in.baseElevation.clone(), new byte[n], in.erodibility, in.rain, in.seaLevel);
        for (int i = 0; i < n; i++) if (kind[i] == HydrologyInput.OUTSIDE || cutFrozen.get(i)) st.makeWall(i);
        partitionOutlets(st, kind, foreignFrozen, edgeFrozen, in.craters);
        out.state = st;
        byte[] flags = new byte[n];
        for (int i = 0; i < n; i++) {
            int f = 0;
            if (in.owned[i] != 0 && !notOwnable(kind[i])) f |= StoredForm.OWNED;
            if (kind[i] == HydrologyInput.OCEAN) f |= StoredForm.OCEAN;
            if (notOwnable(kind[i]) || frozen.get(i)) f |= StoredForm.OUTSIDE;
            flags[i] = (byte) f;
        }
        byte[] rock = new byte[n];
        for (int i = 0; i < n; i++) rock[i] = (byte) Drivers.rockValue(in.baseElevation, in.erodibility, in.rain, in.width, in.height, in.spacing, i);
        StoredForm.Tile[] tiles = StoredForm.buildTiles(header, new float[n], st.z0, flags, new short[n], rock);
        ChannelVectors none = new ChannelVectors(new int[1], new float[0], new float[0], new float[0], new float[0], new float[0],
            new int[0], new int[0], new byte[0], new float[0], new int[0], in.originX, in.originZ, 1, 1, new int[2], new int[0]);
        out.partition = partitionDiagnostics(in, kind, foreignFrozen, edgeFrozen, st, null, null, acrossWater);
        Map<String, Object> stats = new LinkedHashMap<>();
        stats.put("fixed", "all retained owned land lies in the frozen boundary support");
        stats.put("12_partition", out.partition.asMap());
        in.control.check();
        in.control.progress("stored form", 1.0);
        out.result = new HydrologyResult(false, null, new StoredForm(header, tiles, none), stats, excluded);
        return out;
    }

    private static PartitionDiagnostics partitionDiagnostics(HydrologyInput in, byte[] kind, BitSet foreignFrozen, BitSet edgeFrozen,
                                                             ErosionState st, FlowRouting routing, ChannelNetwork net, int acrossWater) {
        // Two independent outlet bits retain intersections instead of making edge and foreign mutually exclusive.
        PartitionCensus census;
        var active = new PartitionCensus.Active(0, 0, 0, 0);
        try (var workers = new RowParallel(in.erosion.threads, in.threadFactory, in.control)) {
            census = new PartitionCensus(in, kind, foreignFrozen, edgeFrozen, FROZEN_BAND, workers);
            if (routing != null) active = census.passUpstream(st, routing, in.owned, workers);
        }
        List<ForeignEndingChannel> channels = new ArrayList<>();
        List<EdgeEndingChannel> edgeChannels = new ArrayList<>();
        List<UnownedEndingChannel> unownedChannels = new ArrayList<>();
        if (net != null) {
            for (int r = 0; r < net.reaches.size(); r++) {
                ChannelNetwork.Reach reach = net.reaches.get(r);
                int end = reach.endNode;
                int outlet = census.outlets(end);
                if (st.active(end) || outlet == 0) continue;
                int upstream = reach.nodes[reach.nodes.length - 1];
                double upstreamX = in.originX + (upstream % in.width) * in.spacing;
                double upstreamZ = in.originZ + (upstream / in.width) * in.spacing;
                double outletX = in.originX + (end % in.width) * in.spacing;
                double outletZ = in.originZ + (end / in.width) * in.spacing;
                if ((outlet & PartitionCensus.FOREIGN) != 0) {
                    channels.add(new ForeignEndingChannel(r, reach.stream, upstream, end, upstreamX, upstreamZ, outletX, outletZ,
                        routing.area[upstream]));
                }
                if ((outlet & PartitionCensus.EDGE) != 0) {
                    edgeChannels.add(new EdgeEndingChannel(r, reach.stream, upstream, end, upstreamX, upstreamZ, outletX, outletZ,
                        routing.area[upstream], st.lattice.onBorder(end), (outlet & PartitionCensus.FOREIGN) != 0));
                }
                if ((outlet & PartitionCensus.UNOWNED) != 0) {
                    unownedChannels.add(new UnownedEndingChannel(r, reach.stream, upstream, end, upstreamX, upstreamZ, outletX, outletZ,
                        routing.area[upstream]));
                }
            }
        }
        double cell = in.spacing * in.spacing;
        return new PartitionDiagnostics(census.foreign, census.excluded, active.foreign(), census.frozenOwned, active.foreign() * cell, census.frozenOwned * cell,
            List.copyOf(channels), census.edgeLand, active.edge(), census.frozenEdgeOwned, active.edge() * cell, census.frozenEdgeOwned * cell,
            active.both(), census.frozenBothOwned, active.both() * cell, census.frozenBothOwned * cell, List.copyOf(edgeChannels),
            census.unownedLand, List.copyOf(unownedChannels), acrossWater, active.unowned());
    }

    private static Map<String, Object> outsideCheck(Lattice lat, byte[] kind, BitSet frozen, float[] dz, ChannelNetwork net,
                                                    int given, int excluded) {
        int w = lat.width;
        int h = lat.height;
        int frozenCount = 0;
        float maxDz = 0f;
        for (int i = 0; i < lat.size; i++) {
            if (frozen.get(i)) frozenCount++;
            boolean near = false;
            int x = i % w;
            int z = i / w;
            for (int dz2 = -FROZEN_BAND; dz2 <= FROZEN_BAND && !near; dz2++) {
                for (int dx = -FROZEN_BAND; dx <= FROZEN_BAND && !near; dx++) {
                    int xx = x + dx;
                    int zz = z + dz2;
                    if (xx >= 0 && zz >= 0 && xx < w && zz < h) near = kind[zz * w + xx] == HydrologyInput.OUTSIDE;
                }
            }
            if (near) maxDz = Math.max(maxDz, Math.abs(dz[i]));
        }
        int touching = 0;
        for (ChannelNetwork.Reach r : net.reaches) {
            boolean t = kind[r.endNode] == HydrologyInput.OUTSIDE || frozen.get(r.endNode);
            for (int node : r.nodes) if (kind[node] == HydrologyInput.OUTSIDE || frozen.get(node)) t = true;
            if (t) touching++;
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("givenOutsideNodes", given);
        m.put("excludedNodes", excluded);
        m.put("frozenNodes", frozenCount);
        m.put("maxAbsDzInOutsideSupport", maxDz);
        m.put("channelsTouchingOutside", touching);
        m.put("pass", maxDz == 0f && touching == 0);
        return m;
    }
}
