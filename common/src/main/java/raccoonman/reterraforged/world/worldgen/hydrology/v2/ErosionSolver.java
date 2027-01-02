package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.function.Consumer;
import java.util.function.Supplier;

/** Runs stages 0 to 5 for N steps, then a final routing, the outlet settling and (unless skipped) the pit check. */
public final class ErosionSolver {
    static boolean pairedSlopes(ErosionState state, ErosionParameters parameters) {
        return parameters.epochFlow && parameters.sediment && state.epochDrivers != null;
    }

    @FunctionalInterface
    public interface BaseFlowReuse {
        String fingerprint(AdaptiveDrainage.Source source, Supplier<String> solve);
    }

    /** A single packed retry can borrow the admitted hierarchy. Never retain a Result,
     * Snapshot, material state or worker pool from the rejected attempt. */
    static final class RetryGraph {
        private AdaptiveDrainage saved;

        AdaptiveDrainage acquire(AdaptiveDrainage.Domain domain, AdaptiveBootstrapProgress progress, long material,
                                  boolean canRetry) {
            if (saved == null) {
                var graph = new AdaptiveDrainage(domain, progress, material);
                if (canRetry) saved = graph;
                return graph;
            }
            // Transfer the last reference to the replacement solve, which releases it after belt routing.
            var graph = saved;
            saved = null;
            graph.restart(progress, material);
            return graph;
        }
    }

    public static final class Result {
        EvolutionMetrics evolutionMetrics;
        public ErosionState state;
        public FlowRouting routing;
        public StageTimer timer;
        public HydrologicalConditioner.Report conditioning;
        public StreamPowerIncision.Report incision = new StreamPowerIncision.Report();
        public LateralPlanation.Report planation = new LateralPlanation.Report();
        /** 5b: the sediment ledger over the run (all zero with sediment transport off). */
        public SedimentTransport.Report sediment = new SedimentTransport.Report();
        public long repairRaised;
        public int lakeUpdates;
        /** Outlet settling after the last lake update: rounds that lowered a node, nodes lowered, lakes re-flooded. */
        public int settleRounds;
        public int settleLowered;
        public int settleLakeUpdates;
        public PitCheck.Report pits;
        /** Forcing B: nodes whose height was ever changed by a process (the valley zone); null with forcing A. */
        public boolean[] upliftTouched;
        /** Forcing B: rescalings applied and active nodes outside the zone that do not end bit-equal to RTF (must be 0). */
        public int upliftRescales;
        public long upliftOutsideNotEqual;
        /** Lattice indices outside the independent c1 mask that end different from RTF. */
        public java.util.List<Integer> upliftOutsideNodes = java.util.List.of();
        /** Forcing B: nodes raised by epsilon after a rescale because rounding left them without a strictly lower neighbour. */
        public long upliftPitFixes;
        /** Forcing B: lakes re-flooded at their sill because it rose above their level (LakeEvolution.relevel). */
        public int upliftRelevels;
        /** Forcing B: lake nodes whose bed a rescale lifted above their lake's level; they left the lake at re-levelling. */
        public int upliftLakeNodesDropped;
        /** Forcing B: re-levellings that changed nothing (level, outlet and surface as before); expected 0. */
        public int upliftRelevelNoOps;
        /** 5e: committed captures and what each capture step saw (empty with captureBudget 0). */
        public RiverCapture.Report captures = new RiverCapture.Report();
        /** 5e, with stepReport: per step the largest change of z, receivers changed against the step before, captures. */
        public final java.util.List<java.util.Map<String, Object>> stepReport = new java.util.ArrayList<>();
        public String stopReason;
        public SedimentTransport.OpeningCover openingCover;
        public final java.util.List<Q4PlacementGate.Admission> q4Admissions = new java.util.ArrayList<>();
        public int dryRouteCuts;
        public double dryRouteVolume;
        /** Read-only adaptive BaseFlow and most recently committed geometry, when requested. */
        public AdaptiveDrainage.Snapshot adaptiveBaseFlow;
        String adaptiveBaseFingerprint;
        public AdaptiveDrainage.Snapshot adaptiveFlow;
        EvolutionEngine adaptiveHierarchy;
        // What the caller of the solver keeps beside it, and the topology that stays reachable after the last commit.
        private long callerBytes, topologyBytes;
        EpochEventHistory epochEvents;
        EpochPlanform.Result epochPlanform;
        RelictTerraceAssembly.Result relictTerraces;
        public java.util.List<FineCorridor.Span> fineCorridors = java.util.List.of();
        /** Actual material volume through the admitted ports in the latest committed transport. */
        public java.util.List<PortSediment> adaptiveSediment = java.util.List.of();
        private AdaptiveMaterialRouting.Lease materialOwner = AdaptiveMaterialRouting.Lease.NONE;

        /** Called after the last channel reader, or when a failed solve discards this result. */
        public void releaseMaterial() {
            if (routing != null) {
                routing.releaseStackScratch();
                var projection = routing.materialPorts;
                routing.materialPorts = null;
                if (projection != null) projection.retire();
            }
            releaseSediment();
            materialOwner = AdaptiveMaterialRouting.Lease.NONE;
        }

        /** The volumes through the ports of the last epoch, for a caller that does not hand them on. */
        void releaseSediment() {
            var receipt = adaptiveSediment;
            adaptiveSediment = java.util.List.of();
            AdaptiveMaterialRouting.retireSediment(receipt, materialOwner);
        }
    }

    public record PortSediment(AdaptiveDrainage.Port port, int donor, int receiver, double cubicBlocks) { }

    public static final class InvalidEpoch extends IllegalStateException {
        public final int completed;
        public final Round6Contracts.Stage stage;

        InvalidEpoch(int completed, Round6Contracts.Stage stage, RuntimeException cause) {
            super("Invalid epoch " + (completed + 1) + " at " + stage + ": " + cause.getMessage(), cause);
            this.completed = completed;
            this.stage = stage;
        }
    }

    public static final class EpochCancelled extends java.util.concurrent.CancellationException {
        public final int completed;
        public final Round6Contracts.Stage stage;

        EpochCancelled(int completed, Round6Contracts.Stage stage, java.util.concurrent.CancellationException cause) {
            super("Cancelled epoch " + (completed + 1) + " at " + stage);
            this.completed = completed;
            this.stage = stage;
            initCause(cause);
        }
    }

    private ErosionSolver() {
    }

    public static Result run(ErosionState st, ErosionParameters p, Consumer<String> log) {
        return run(st, p, log, SolveControl.NONE);
    }

    public static Result run(ErosionState st, ErosionParameters p, Consumer<String> log, SolveControl control) {
        return run(st, p, log, control, null);
    }

    /** Runs the solve on {@code p.threads} workers made by {@code threads} (null: default daemon threads). */
    public static Result run(ErosionState st, ErosionParameters p, Consumer<String> log, SolveControl control,
                             java.util.concurrent.ThreadFactory threads) {
        return run(st, p, log, control, threads, true);
    }

    /**
     * As above; {@code pitCheck} false skips the final pit check ({@link Result#pits} stays null). It cannot find anything:
     * the final routing throws when an active node has no strictly lower neighbour and when an active node does not drain
     * to a base node, and a Priority-Flood from the base raises no node that has a strictly descending path to it.
     */
    public static Result run(ErosionState st, ErosionParameters p, Consumer<String> log, SolveControl control,
                             java.util.concurrent.ThreadFactory threads, boolean pitCheck) {
        return run(st, p, log, control, threads, pitCheck, 0);
    }

    static Result run(ErosionState st, ErosionParameters p, Consumer<String> log, SolveControl control,
                      java.util.concurrent.ThreadFactory threads, boolean pitCheck, int stepOffset) {
        return run(st, p, log, control, threads, pitCheck, stepOffset, null);
    }

    static Result run(ErosionState st, ErosionParameters p, Consumer<String> log, SolveControl control,
                      java.util.concurrent.ThreadFactory threads, boolean pitCheck, int stepOffset,
                      AdaptiveEpochInput adaptive) {
        return run(st, p, log, control, threads, pitCheck, stepOffset, adaptive, null);
    }

    static Result run(ErosionState st, ErosionParameters p, Consumer<String> log, SolveControl control,
                      java.util.concurrent.ThreadFactory threads, boolean pitCheck, int stepOffset,
                      AdaptiveEpochInput adaptive, Planform.Parameters movingPlanform) {
        return run(st, p, log, control, threads, pitCheck, stepOffset, adaptive, movingPlanform, true);
    }

    static Result run(ErosionState st, ErosionParameters p, Consumer<String> log, SolveControl control,
                      java.util.concurrent.ThreadFactory threads, boolean pitCheck, int stepOffset,
                      AdaptiveEpochInput adaptive, Planform.Parameters movingPlanform, boolean keepBaseFlow) {
        return run(st, p, log, control, threads, pitCheck, stepOffset, adaptive, movingPlanform, keepBaseFlow, 0L);
    }

    static Result run(ErosionState st, ErosionParameters p, Consumer<String> log, SolveControl control,
                      java.util.concurrent.ThreadFactory threads, boolean pitCheck, int stepOffset,
                      AdaptiveEpochInput adaptive, Planform.Parameters movingPlanform, boolean keepBaseFlow, long callerBytes) {
        return run(st, p, log, control, threads, pitCheck, stepOffset, adaptive, movingPlanform, keepBaseFlow, callerBytes, null);
    }

    static Result run(ErosionState st, ErosionParameters p, Consumer<String> log, SolveControl control,
                      java.util.concurrent.ThreadFactory threads, boolean pitCheck, int stepOffset,
                      AdaptiveEpochInput adaptive, Planform.Parameters movingPlanform, boolean keepBaseFlow, long callerBytes,
                      RetryGraph retry) {
        ClimatePulse pulse = p.climatePulse == 0.0 ? null : new ClimatePulse(p);
        Result result = new Result();
        StageTimer timer = new StageTimer();
        result.state = st;
        result.timer = timer;
        Lattice lat = st.lattice;
        int rows = lat.height;
        float[] rtf = null;
        float[] outletRtf = null;
        boolean[] touched = null;
        boolean[] c1Zone = null;
        double scale = 1.0;
        st.epochWriteMask = adaptive != null && p.epochFlow && p.uplift() ? new EpochWriteMask(st.lattice.size) : null;
        if (p.uplift()) {
            if (st.initialSurface != null) throw new IllegalArgumentException("forcing B does not continue a coarser level");
            // Ownership never changes. Active nodes need the original terrain, fixed outlets
            // need their prescribed height (which may differ from terrain). No node needs both.
            boolean borrowed = st.borrowedTerrain() != null;
            rtf = borrowed ? st.borrowedTerrain() : new float[lat.size];
            outletRtf = rtf;
            if (borrowed) st.z0 = new float[lat.size];
            touched = new boolean[lat.size];
            scale = p.upliftFactor;
            for (int i = 0; i < lat.size; i++) {
                if (!st.active(i)) {
                    float outlet = st.z[i];
                    if (borrowed) st.z0[i] = rtf[i];
                    else outletRtf[i] = outlet;
                    if (!st.wall(i) && outlet > st.seaLevel) st.z[i] = baseAt(outlet, st.seaLevel, scale);
                    continue;
                }
                if (!borrowed) rtf[i] = st.z0[i];
                st.z0[i] = baseAt(rtf[i], st.seaLevel, scale);
                st.z[i] = st.z0[i];
            }
            result.upliftTouched = touched;
            if (st.glaciers != null) st.iceScale = scale;
        }
        try (RowParallel parallel = new RowParallel(p.threads, threads, control)) {
            control.check();
            control.progress("conditioning", 0.0);
            timer.start("conditioning");
            ErosionParameters lakeP = lakeParams(p, scale);
            result.conditioning = p.epochFlow ? HydrologicalConditioner.condition(st, lakeP, control, parallel)
                : HydrologicalConditioner.legacy(st, lakeP, control, parallel);
            control.progress("conditioning", p.epochFlow && adaptive != null ? 0.05 : 1.0);
            st.initSlopeLimits(p, parallel);
            LakeEvolution.initFloors(st, lakeP, parallel);
            if (st.epochDrivers == null) {
                SedimentTransport.init(st, p, parallel);
                st.baseSlope = null;
            }
            timer.start("allocation");
            if (p.epochFlow) st.epochColumns = new EpochColumns(lat.size, !keepBaseFlow);
            var work = new EpochWork();
            work.lakes = new LakeEvolution(lat, st.epochColumns);
            var owner = materialLease(control);
            FlowRouting routing = new FlowRouting(lat, owner.stackLease());
            boolean paidEpoch = pairedSlopes(st, p);
            st.joinWetFringe = paidEpoch;
            work.valley = paidEpoch ? new EpochSlopeRelaxation(lat, p.diffusion > 0.0, st.epochWriteMask) : null;
            work.diffusion = paidEpoch ? null : new CorrectionDiffusion(lat);
            if (work.diffusion != null) work.diffusion.prepare(st, p);
            // Paid settlement and paired slopes protect past floors in both hydraulic solves.
            st.floorRecord = paidEpoch || p.terraces || p.beltPlaneMax > 0
                ? new FloorRecord(lat.size, p.steps, Math.addExact(p.steps, p.beltPlaneMax > 0 ? 1 : 0)) : null;
            work.planation = new LateralPlanation(lat, st.floorRecord != null || paidEpoch, work.lakes);
            work.sediment = p.sediment ? new SedimentTransport(lat, st.epochColumns) : null;
            work.capture = p.captureBudget > 0 ? new RiverCapture(lat) : null;
            float[] zPrev = p.stepReport && !p.epochFlow ? st.z.clone() : null;
            int[] recvPrev = p.stepReport && !p.epochFlow ? new int[lat.size] : null;
            timer.stop();
            result.routing = routing;
            if (p.epochFlow) {
                result.materialOwner = control instanceof AdaptiveMaterialRouting.Lease lease ? lease : owner;
                routing.exitScratch = work.lakes.scratchNodes();
                try (var topology = new TopologyLease(st, routing, owner.saddleLease(), p)) {
                    runFixedEpochs(st, p, log, control, pitCheck, parallel, result, routing, work, rtf, outletRtf, touched,
                        scale, adaptive, movingPlanform, keepBaseFlow, callerBytes, retry, topology, owner);
                    routing.exitScratch = null;
                    st.epochColumns.endEpochs();
                    st.epochColumns = null;
                    topology.topology().retireRouting();
                    result.topologyBytes = topology.topology().heldBytes();
                    var lakes = work.retireSteps();
                    finishEpochs(st, control, pitCheck, parallel, result, topology.topology(), rtf, touched, lakes);
                    st.packColumns = new PackColumns(lat.size);
                    lakes.columns.passOn(st.packColumns);
                } finally {
                    if (result.evolutionMetrics != null) owner.observeEvolution(null);
                    routing.exitScratch = null;
                    st.epochColumns = null;
                }
                return result;
            }
            LakeEvolution lakes = work.lakes;
            CorrectionDiffusion diffusion = work.diffusion;
            LateralPlanation planation = work.planation;
            SedimentTransport sediment = work.sediment;
            RiverCapture capture = work.capture;
            byte[] lakeBefore = null;

            for (int step = 0; step < p.steps; step++) {
                control.check();
                control.progress("erosion", step / (double) p.steps);
                if (rtf != null && step > 0) {
                    double next = scaleAt(p, step);
                    if (next != scale) {
                        timer.start("upliftRescale");
                        scale = rescale(st, p, rtf, outletRtf, touched, scale, next, result);
                        timer.start("upliftUnpit");
                        result.upliftPitFixes += unpit(st, p, parallel, touched, null, lakes);
                    }
                }
                ClimatePulse.Step climate = pulse == null ? null : pulse.at(stepOffset + step + 1);
                double rainMultiplier = climate == null ? 1.0 : climate.rain();
                ErosionParameters stepErosion = climate == null ? p : climate.erosion();
                route(st, p, routing, parallel, timer, step == 0, rainMultiplier);
                int receiversChanged = recvPrev == null ? 0 : receiversChanged(routing, recvPrev, step == 0);
                timer.start("incision");
                StreamPowerIncision.apply(st, routing, stepErosion, result.incision, parallel);
                if (p.diffusion > 0.0) {
                    timer.start("diffusion");
                    diffusion.markZone(st, routing, p);
                    parallel.forRows(rows, (a, b) -> diffusion.proposeRows(st, routing, p, a, b));
                    parallel.forRows(rows, (a, b) -> diffusion.applyRows(st, routing, p, a, b));
                }
                timer.start("planation");
                try (var gorges = GorgeRouting.beforeFloors(st, routing, p, control)) {
                    planation.apply(st, routing, p, result.planation, parallel, step + 1);
                }
                if (sediment != null) {
                    timer.start("sediment");
                    sediment.apply(st, routing, p, result.sediment, parallel);
                }
                timer.start("repair");
                result.repairRaised += DescentRepair.apply(st, routing, p, parallel);
                if (rtf != null && p.upliftAdditive) {
                    timer.start("upliftRelevel");
                    result.upliftRelevels += relevel(st, p, lakes, parallel, touched, result);
                }
                int eventsBefore = result.captures.events.size();
                if (capture != null && (step + 1) % p.lakeUpdateInterval == 0 && step < p.steps - 1 && step + 1 >= p.captureFromStep
                    && eventsBefore < p.captureBudget) {
                    timer.start("capture");
                    double after = rtf == null ? Double.NaN : scaleAt(p, step + 1);
                    double next = rtf != null && after != scale ? after : Double.NaN;
                    capture.apply(st, routing, stepErosion, step, scale, next, rtf, outletRtf, touched,
                        Math.min(p.capturesPerStep, p.captureBudget - eventsBefore), result.captures, parallel);
                }
                if ((step + 1) % p.lakeUpdateInterval == 0 || step == p.steps - 1) {
                    timer.start("lakes");
                    control.check();
                    if (step == p.steps - 1 && p.lakeSettleRounds > 0) lakeBefore = lakeBits(st);
                    result.lakeUpdates += lakes.update(st, lakeParams(p, scale));
                }
                if (zPrev != null) {
                    java.util.Map<String, Object> row = new java.util.LinkedHashMap<>();
                    row.put("step", step + 1);
                    row.put("largestChange", largestChange(st, zPrev));
                    row.put("receiversChanged", receiversChanged);
                    row.put("captures", result.captures.events.size() - eventsBefore);
                    result.stepReport.add(row);
                    System.arraycopy(st.z, 0, zPrev, 0, zPrev.length);
                }
                timer.stop();
                if (log != null && (step == 0 || (step + 1) % 10 == 0 || step == p.steps - 1)) {
                    log.accept(String.format("step %d/%d  maxDrop %.2f  limited %d  floodplain sources %d",
                        step + 1, p.steps, result.incision.maxDrop, result.incision.limitedNodes, result.planation.sources));
                }
            }
            if (touched != null) {
                boolean[] stepZone = touched.clone();
                parallel.forRows(rows, (a, b) -> markTouched(st, stepZone, a, b));
                c1Zone = stepZone;
            }
            control.check();
            control.progress("erosion", 1.0);
            if (rtf != null && scale != 1.0) {
                // Rescale must restore RTF outside the step zone, except for its lake-fill cap writes.
                if (st.lakeBedFill != null && st.supply != null) {
                    for (int i = 0; i < st.lattice.size; i++) {
                        if ((st.flags[i] & NodeFlags.LAKE) != 0) c1Zone[i] = true;
                    }
                }
                scale = rescale(st, p, rtf, outletRtf, touched, scale, 1.0, result);
                result.upliftPitFixes += unpit(st, p, parallel, touched, c1Zone, lakes);
                if (p.upliftAdditive) result.upliftRelevels += relevel(st, p, lakes, parallel, touched, result, c1Zone);
            }
            route(st, p, routing, parallel, timer, false);
            if (lakeBefore != null) settle(st, p, lakes, routing, parallel, timer, lakeBefore, result, control, c1Zone);
            if (st.supply != null) {
                double loose = 0.0;
                for (int i = st.supply.next(0); i < st.supply.size(); i = st.supply.next(i + 1)) loose += st.supply.get(i);
                result.sediment.looseAtEnd = loose;
            }
            if (touched != null) {
                boolean[] marks = touched;
                parallel.forRows(rows, (a, b) -> markTouched(st, marks, a, b));
            }
            if (!result.captures.events.isEmpty()) RiverCapture.finish(st, routing, result.captures);
            if (pitCheck) {
                timer.start("pitCheck");
                result.pits = PitCheck.check(st, control);
                timer.stop();
            }
        } catch (RuntimeException | Error failure) {
            result.releaseMaterial();
            throw failure;
        }
        if (rtf != null) {
            float[] zf = st.finalElevation();
            for (int i = 0; i < lat.size; i++) {
                if (st.active(i) && !c1Zone[i] && Float.floatToRawIntBits(zf[i]) != Float.floatToRawIntBits(rtf[i])) {
                    if (result.upliftOutsideNotEqual++ == 0) result.upliftOutsideNodes = new java.util.ArrayList<>();
                    result.upliftOutsideNodes.add(i);
                }
            }
        }
        return result;
    }

    /** Heap bytes beside the input, {@link SolverColumns#SETTLED} and the graph, once the last step has committed. */
    static long networkMaterial(Result result) {
        return behindEpochs(result, result.topologyBytes);
    }

    private static long behindEpochs(Result result, long topology) {
        var columns = result.state.packColumns;
        var regions = result.state.regions;
        return result.callerBytes + result.state.heldBytes() + topology + regions.bytes(result.upliftTouched)
            + (columns == null ? 0L : columns.heldBytes(regions)) + result.routing.retainedStackScratchBytes();
    }

    /** Heap bytes that the exact survey meets beside the input and {@link SolverColumns#PUBLISHED}. */
    public static long publicationMaterial(ErosionState st) { return st.heldBytes(); }

    /** An owner may provide the verified geometric donor ceiling. No projection may
     * actually allocate a page without first obtaining its own grant. */
    public interface MaterialLease extends AdaptiveMaterialRouting.Lease {
        enum Unmetered implements MaterialLease { INSTANCE }
        default FlowRouting.Lease stackLease() { return FlowRouting.Lease.NONE; }
        default EpochDrainage.SaddleLease saddleLease() { return EpochDrainage.SaddleLease.NONE; }
        default int donorBound(int nodes) { return nodes; }
        /** The regions of the heap that the figures of this solve are about. They stay the same for the whole solve. */
        default HeapRegions regions() { return HeapRegions.NONE; }
        /** What bounds the heap of all epochs, once before the graph is built. */
        default void epochCounts(EpochEnvelope.Counts counts) {}
        default void reserveRollback(ProposalBudget budget) {}
        default void releaseRollback() {}
        /** Heap bytes of a list that a step is about to take beside its columns, or a negative number once one has gone. Any thread
         * may call it, between a reservation of the rollback and its release. What a step keeps longer is in the next proposal. */
        default void kernelScratch(long bytes) {}
        default void reserveTopology(long bytes) {}
        default void releaseTopology() {}
        default void observeEvolution(EvolutionMetrics clock) {}
    }

    private static MaterialLease materialLease(SolveControl control) {
        return control instanceof MaterialLease lease ? lease : MaterialLease.Unmetered.INSTANCE;
    }

    /** The regions of the heap that a solve with this control is admitted to. */
    public static HeapRegions regions(SolveControl control) { return materialLease(control).regions(); }

    private record TopologyLease(EpochDrainage topology, EpochDrainage.SaddleLease saddles) implements AutoCloseable {
        TopologyLease(ErosionState state, FlowRouting routing, EpochDrainage.SaddleLease saddles, ErosionParameters parameters) {
            this(new EpochDrainage(state, routing, saddles, parameters), saddles);
        }

        @Override public void close() { topology.releaseSaddles(); }
    }

    /** Heap bytes of one proposal, each at most and beside the input, the settled columns and the graph.
     * @param live what is there before the bank and the rows, with all that the steps have kept
     * @param growth what the columns, layers and masks can still take
     * @param bankLive the part of {@code rollback} that is already in the heap reading
     * @param marks byte columns that a step or the settling of the lakes makes for a while
     * @param flood without the heap that an earlier flood has left, which is live */
    public record ProposalBudget(long live, long growth, long bankLive, long rollback, long previous, long replacement, long snapshot,
                                 long sediment, long saddles, long retainedSaddles, long stack, long flood, long marks, long pits) {
        /** What the drainage can take while a failed epoch restores it, beside the saved rows. */
        public long abortBytes() { return stack + saddles + flood; }

        /** The part that has a lease and is asked for page by page. */
        public long pages() { return stack + previous + snapshot + Math.max(saddles, retainedSaddles + replacement + sediment); }

        public long increment() {
            long entry = previous + snapshot;
            // Each rebuild drops the replacement before it opens saddle tables. Only one finished generation of saddles survives it.
            long rebuild = entry + abortBytes() + marks;
            // The steps have the first replacement, the graph the second one. The lists of the steps ask for more than fits here.
            long routed = entry + stack + retainedSaddles + replacement + Math.max(marks, flood + sediment);
            // The pit check runs when the transaction has gone, with its bank and the entering rows.
            long committed = stack + flood + retainedSaddles + replacement + sediment + pits;
            return growth + Math.max(rollback + Math.max(rebuild, routed), committed);
        }

        public long total() { return Math.addExact(live, increment()); }
    }

    /** Both generations of projected donors plus the rollback bank and, at the
     * terminal commit only, the independently owned result. */
    public static long materialBound(int nodes, int donors, boolean terminal) {
        long projections = Math.multiplyExact(2L, AdaptiveMaterialRouting.projectionBytes(nodes, donors));
        long saved = AdaptiveMaterialRouting.snapshotBytes(donors);
        long receipt = terminal ? AdaptiveMaterialRouting.sedimentBytes(donors) : 0L;
        return Math.addExact(projections, Math.addExact(saved, receipt));
    }

    // The bank goes before the pit check starts.
    private static long validationScratch(int nodes, int reach, boolean pits, long bank, HeapRegions regions) {
        // The protected exit and the restored lake substrate are not simultaneous.
        long masks = 5L * AdaptiveLeaves.arrayBytes(Long.BYTES * Math.ceilDiv(nodes, Long.SIZE));
        long check = regions.array((long) Float.BYTES * nodes) + masks;
        return Math.addExact(FlowRouting.stackGrowthBytes(nodes, reach),
            Math.max(check, pits ? PitCheck.workspace(nodes, reach, regions) - bank : 0L));
    }

    public static long validationIncrement(int nodes, int candidates, boolean pits) {
        return validationIncrement(nodes, nodes, candidates, pits);
    }

    static long validationIncrement(int nodes, int reach, int candidates, boolean pits) {
        return Math.addExact(validationScratch(nodes, reach, pits, 0L, HeapRegions.NONE), materialBound(nodes, Math.min(nodes, candidates), true));
    }

    // The first projection after deposition is retired by the rebuild. The entry
    // projection and its load snapshot survive both solves, even at zero new ports.
    static long validationIncrement(int nodes, int reach, int ports, int donorBound, boolean pits, boolean terminal,
                                    EpochTransaction proposal) {
        long next = AdaptiveMaterialRouting.projectionBytes(nodes, Math.min(nodes, Math.min(ports, donorBound)));
        return Math.addExact(validationScratch(nodes, reach, pits, proposal.retainedRollbackBytes(), proposal.regions()),
            Math.addExact(proposal.entryMaterialBytes(terminal), next));
    }

    /** What the caller keeps, columns that others borrow, and those of the slopes that are not paired. They stay through the epochs. */
    private static long ownColumns(ErosionState st, EpochWork work, long callerBytes) {
        int nodes = st.lattice.size;
        return callerBytes + st.ownColumns() + (st.epochColumns.lendsToFlow() ? 0L : EpochColumns.lentBytes(nodes, st.regions))
            + (work.diffusion == null ? 0L : CorrectionDiffusion.columnBytes(nodes, st.regions));
    }

    private static void runFixedEpochs(ErosionState st, ErosionParameters p, Consumer<String> log,
                                       SolveControl control, boolean pitCheck, RowParallel parallel,
                                       Result result, FlowRouting routing, EpochWork work,
                                       float[] rtf, float[] outletRtf, boolean[] touched, double scale,
                                       AdaptiveEpochInput adaptive, Planform.Parameters movingPlanform, boolean keepBaseFlow,
                                       long callerBytes, RetryGraph retry, TopologyLease lease, MaterialLease owner) {
        LakeEvolution lakes = work.lakes;
        LateralPlanation planation = work.planation;
        CorrectionDiffusion diffusion = work.diffusion;
        EpochSlopeRelaxation valley = work.valley;
        SedimentTransport transport = work.sediment;
        RiverCapture capture = work.capture;
        var timer = result.timer;
        var topology = lease.topology();
        var maxByBand = new double[64];
        var proposal = new EpochTransaction(st, topology, p, control, touched, parallel, maxByBand, rtf);
        var writeMask = st.epochWriteMask;
        boolean layered = Boolean.parseBoolean(System.getProperty("rtf.fluvial.layeredIncision", "true"));
        var geology = !layered || writeMask == null || st.epochOwned == null ? null
            : StreamPowerIncision.Geology.create(adaptive.strata() == null
                ? NativeStrata.Input.defaults(p.seed, NativeStrata.DEFAULT_SCALE) : adaptive.strata(), rtf);
        var settlement = valley == null ? null : new EpochSettlement(st, routing, p, topology, proposal, transport, valley);
        String domain = st.epochOriginX + "/" + st.epochOriginZ + "/" + st.lattice.spacing
            + "/" + st.lattice.width + "x" + st.lattice.height + "/" + p.seed;
        if (adaptive != null) domain = adaptive.domainKey();
        var cuts = geology == null ? null : CutReceipt.Trace.open(domain, st, routing);
        if (geology != null) {
            geology.trace = cuts;
            geology.trial = KnickpointTrial.open(domain);
        }
        var bootstrap = new Round6Contracts.EpochKey(domain, p.steps, 0);
        st.adaptiveDatumScale = scale;
        result.callerBytes = callerBytes;
        var ledger = new EpochLedger(st, topology, routing, work, proposal, touched, callerBytes);
        var bank = owner == MaterialLease.Unmetered.INSTANCE ? null : new AdaptiveMemoryProjection.RollbackBank(st);
        int reach = bank == null ? st.lattice.size : bank.reach;
        if (bank != null) owner.epochCounts(bank.counts(ownColumns(st, work, callerBytes)));
        var progress = adaptive == null ? null : new AdaptiveBootstrapProgress(control);
        if (progress != null) progress.complete(10);
        var hierarchy = adaptive == null ? null
            : EvolutionEngine.open(adaptive, progress, ledger.besideGraph(), retry, st, topology, rtf, parallel, control);
        result.adaptiveHierarchy = hierarchy;
        if (hierarchy != null) {
            progress.complete(65);
            if (keepBaseFlow) result.adaptiveBaseFlow = hierarchy.solveBase(bootstrap, parallel, ledger.besideGraph());
            else {
                Supplier<String> solve = () -> hierarchy.baseFingerprint(
                    hierarchy.solveBase(bootstrap, parallel, ledger.besideGraph()), parallel, control);
                result.adaptiveBaseFingerprint = !st.regularEvolution && control instanceof BaseFlowReuse reuse
                    ? reuse.fingerprint(adaptive.domain().source(), solve) : solve.get();
            }
            progress.complete(80);
        }
        var trace = LakeControlTrace.open(st, topology, p);
        lakes.trace = trace;
        if (trace != null) trace.begin(0);
        topology.rebuild(bootstrap, parallel, control, timer, 1.0);
        alignLakeRouting(st, topology, routing, bootstrap, parallel, control, timer, lakes);
        if (trace != null) {
            trace.route("bootstrapD8");
            trace.sample("bootstrapD8");
        }
        if (hierarchy != null) {
            progress.complete(82);
            var flow = hierarchy.solve(bootstrap, adaptive.surface().bind(st, topology), parallel,
                ledger.besideGraph(), result.adaptiveBaseFlow);
            progress.complete(98);
            topology.applyAdaptive(flow, adaptive.domain().source(), parallel, control, timer);
        }
        if (st.epochDrivers != null) {
            timer.start("openingCover");
            if (adaptive != null && p.uplift() && !st.openingCoverLent) st.openingNativeCover = new float[st.lattice.size];
            result.openingCover = SedimentTransport.initAfterBootstrap(st, p, topology, st.epochDrivers, parallel);
            st.baseSlope = null;
            timer.stop();
        }
        if (trace != null) trace.finish("bootstrap");
        int rows = st.lattice.height;
        int stable = 0;
        // The captures of an event history ask the topology. Others, which no production solve has, go by the steepest link.
        var captureParameters = capture == null ? p : p.toBuilder().set("naturalReceivers", "false").set("dither", "0").build();
        var history = adaptive == null || !p.uplift() ? null : new EpochEventHistory(p.captureBudget);
        result.epochEvents = history;
        double incomingSlopeCarry = 0.0;
        if (progress != null) {
            progress.complete(100);
            control.progress("erosion", 0.0);
        }

        result.evolutionMetrics = EvolutionMetrics.begin(parallel);
        if (result.evolutionMetrics != null) owner.observeEvolution(result.evolutionMetrics);
        work.lease(owner::kernelScratch);
        for (int epoch = 1; epoch <= p.steps; epoch++) {
            if (scale == 1.0) st.completeRelief();
            EvolutionMetrics.mark(parallel, "other");
            var key = new Round6Contracts.EpochKey(domain, p.steps, epoch);
            double after = rtf == null ? scale : scaleAt(p, epoch);
            boolean changeDatum = after != scale;
            boolean terminal = epoch == p.steps;
            boolean pits = pitCheck && terminal;
            int nodes = st.lattice.size;
            int donors = hierarchy == null ? 0 : owner.donorBound(nodes);
            st.retainFinalSlopeMaterial = adaptive != null && p.uplift() && epoch == p.steps;
            int eventCount = result.captures.events.size();
            Round6Contracts.Stage initial = Round6Contracts.Stage.INCISION;
            // The previous transient Flow is no longer borrowed. Before any backup grows,
            // readmit the entire unallocated coarse balance, not the previous sparse page count.
            if (epoch > 1 && hierarchy != null && hierarchy.staged()) {
                hierarchy.resumeCoarse(ledger.besideGraph(), result.adaptiveBaseFlow, null);
            }
            EvolutionMetrics.mark(parallel, "proposal");
            timer.start("epochProposal");
            ProposalBudget reserved = null;
            GorgeRouting gorges = null;
            try {
                st.epochColumns.reclaim();
                if (hierarchy != null) hierarchy.begin();
                proposal.stage(initial);
                if (bank != null) {
                    long live = Math.addExact(ledger.columns(), geology == null ? 0L : BankCapacity.scratchBytes(nodes));
                    var budget = bank.budget(proposal, topology, routing.materialPorts, live, donors,
                        lease.saddles().inMemoryPages(), terminal && p.lakeSettleRounds > 0 ? 3 : 1, changeDatum, terminal, pits);
                    owner.reserveRollback(budget);
                    reserved = budget;
                }
                proposal.begin(key, result.sediment, changeDatum, reserved);
                if (history != null) history.begin(key);
                EvolutionMetrics.mark(parallel, "eligibility");
                if (writeMask != null) writeMask.prepare(st, topology, routing, p, control, parallel, lakes);
                if (trace != null) trace.begin(epoch);
                EvolutionMetrics.mark(parallel, "incision");
                timer.start("incision");
                // Capacity is live for the whole pass. Its float column must not alias
                // the node IDs compacted independently by each routing chunk.
                var capacity = geology == null ? null
                    : BankCapacity.prepare(st, routing, p, rtf, lakes.scratchHeights(), lakes.scratchNodes(), control, terminal,
                        geology, parallel);
                // Eligibility did not change the entering terrain. Its exact heights
                // are already present in the transaction's immutable rollback bank.
                if (cuts != null) cuts.begin(epoch, rtf);
                int passages = StreamPowerIncision.apply(st, routing, p, result.incision, parallel,
                    writeMask == null ? null : lakes, capacity, geology);
                if (trace != null) {
                    trace.sample("incision");
                    trace.route("incision");
                }
                if (writeMask != null) SlopeRetreat.passage(st, routing, p, proposal.enteringHeights(), control,
                    lakes.scratchNodes(), passages, geology);

                if (capacity != null && DryBankCut.MODE == DryBankCut.SECTION) {
                    capacity.retreat(lakes, passages, control, epoch);
                }
                gorges = GorgeRouting.beforeFloors(st, routing, p, control);
                EvolutionMetrics.mark(parallel, "transport");
                proposal.stage(Round6Contracts.Stage.TRANSPORT, lakes.scratchNodes());
                if (writeMask != null) writeMask.releaseInletFill(st);
                if (trace != null) trace.sample("inlet");
                double releasedBefore = result.sediment.released;
                EpochSettlement.Work settlementWork = null;
                if (settlement != null) {
                    settlementWork = settlement.transport(planation, parallel, timer);
                } else if (transport != null) {
                    timer.start("sediment");
                    transport.apply(st, routing, p, result.sediment, parallel);
                }
                proposal.stage(Round6Contracts.Stage.SETTLEMENT);
                if (trace != null) trace.sample("transport");
                if (cuts != null) cuts.stage("transport");
                var paid = settlement == null ? null : settlement.settle(settlementWork, result.sediment, timer);
                if (trace != null) trace.sample("settlement");
                var materialPorts = routing.materialPorts;
                double transportReleased = (result.sediment.released - releasedBefore) * st.lattice.cellArea();
                EvolutionMetrics.mark(parallel, "shape");
                proposal.stage(Round6Contracts.Stage.SLOPE_RELAXATION);
                timer.start("epochShapeGuard");
                proposal.beginOptionalShape(lakes);
                long boundedShapeCuts;
                try {
                    if (diffusion != null && p.diffusion > 0.0) {
                        timer.start("diffusion");
                        diffusion.markZone(st, routing, p);
                        parallel.forRows(rows, (a, b) -> diffusion.proposeRows(st, routing, p, a, b));
                        parallel.forRows(rows, (a, b) -> diffusion.applyRows(st, routing, p, a, b));
                    }
                    timer.start("planation");
                    planation.apply(st, routing, p, result.planation, parallel, epoch);
                } finally {
                    boundedShapeCuts = st.endOptionalShape();
                }
                if (gorges != null) {
                    gorges.close();
                    gorges = null;
                }
                if (trace != null) trace.sample("shape");
                if (cuts != null) cuts.stage("shape");
                CorrectionDiffusion.Paired.Report slope = null;
                double slopeResidual = 0.0;
                if (valley != null && p.diffusion > 0.0) {
                    EvolutionMetrics.mark(parallel, "slopes");
                    timer.start("pairedSlope");
                    slope = valley.apply(st, routing, p, proposal, parallel);
                    slopeResidual = proposal.pairedResidual();
                    if (trace != null) trace.sample("slopes");
                    if (cuts != null) cuts.stage("slopes");
                }
                EvolutionMetrics.mark(parallel, "terrace");
                var floorStamps = history == null || st.epochDrivers == null ? null
                    : RelictTerraceAssembly.stamp(st, proposal.entryFlow(), key, rtf, control);
                EvolutionMetrics.mark(parallel, "uplift");
                if (changeDatum) {
                    timer.start("upliftRescale");
                    scale = rescaleEpoch(st, p, rtf, outletRtf, touched, scale, after, result, parallel, lakes);
                    st.adaptiveDatumScale = scale;
                    if (trace != null) trace.sample("uplift");
                    EvolutionMetrics.mark(parallel, "unpit");
                    timer.start("upliftUnpit");
                    result.upliftPitFixes += unpitEpoch(st, p, parallel, touched, lakes);
                    if (trace != null) {
                        trace.sample("unpit");
                        trace.route("unpit");
                    }
                }
                if (rtf != null && p.upliftAdditive) {
                    EvolutionMetrics.mark(parallel, "relevel");
                    timer.start("upliftRelevel");
                    int relevels = lakes.relevel(st, touched, routing, parallel);
                    if (trace != null) trace.sample("relevel");
                    result.upliftRelevels += relevels;
                    result.upliftLakeNodesDropped += lakes.lastDropped;
                    result.upliftRelevelNoOps += lakes.lastNoOps;
                    if (relevels > 0 || lakes.lastDropped > 0) result.upliftPitFixes += unpitEpoch(st, p, parallel, touched, lakes);
                    if (trace != null) trace.sample("postRelevelUnpit");
                }
                EvolutionMetrics.mark(parallel, "lakes");
                byte[] lakeBefore = epoch == p.steps && p.lakeSettleRounds > 0 ? lakeBits(st) : null;
                if (epoch % p.lakeUpdateInterval == 0 || epoch == p.steps) {
                    timer.start("lakes");
                    result.lakeUpdates += lakes.update(st, lakeParams(p, scale), null, parallel);
                    if (trace != null) trace.sample("update");
                }

                proposal.stage(Round6Contracts.Stage.FLOW);
                topology.rebuild(key, parallel, control, timer, 1.0);
                if (trace != null) trace.sample("rebuild");
                if (lakeBefore != null) {
                    settleEpoch(st, p, lakes, topology, routing, parallel, timer, lakeBefore, result, control, key);
                }
                if (terminal && p.naturalReceivers) {
                    timer.start("lakes");
                    int lowered = lakes.lowerToRivers(st, p, routing, parallel);
                    result.lakeUpdates += lowered;
                    if (lowered != 0) topology.rebuild(key, parallel, control, timer, 1.0);
                    if (trace != null) trace.sample("rivers");
                }
                if (terminal) {
                    timer.start("lakes");
                    LakeFillReturn.apply(st, topology, routing, p.areaChannel, lakes, result.sediment,
                        () -> topology.rebuild(key, parallel, control, timer, 1.0));
                    if (trace != null) trace.sample("shore");
                }
                EvolutionMetrics.mark(parallel, "capture");
                proposal.stage(Round6Contracts.Stage.CAPTURE);
                RiverCapture.EpochResult acceptedCapture = null;
                if (capture != null && history != null && history.room(Round6Contracts.EventKind.CAPTURE)) {
                    timer.start("capture");
                    acceptedCapture = capture.applyEpoch(st, routing, topology, captureParameters, scale, touched, parallel,
                        control, timer, () -> history.recordAttempt(Round6Contracts.EventKind.CAPTURE), history::stageCapture);
                    if (acceptedCapture.receipt() != null) {
                        for (var debit : acceptedCapture.receipt().debits()) {
                            long node = topology.nodeKey(debit.node());
                            if (debit.bedrockCubicBlocks() > 0.0) proposal.ledger().transfer(
                                Round6Contracts.MaterialTransfer.BEDROCK_TO_MOBILE, node, node, debit.bedrockCubicBlocks());
                            if (debit.coverCubicBlocks() > 0.0) proposal.ledger().transfer(
                                Round6Contracts.MaterialTransfer.COVER_TO_MOBILE, node, node, debit.coverCubicBlocks());
                        }
                    }
                } else if (history == null && capture != null && epoch % p.lakeUpdateInterval == 0 && epoch < p.steps
                    && epoch >= p.captureFromStep && eventCount < p.captureBudget) {
                    timer.start("capture");
                    double future = rtf == null ? scale : scaleAt(p, epoch + 1);
                    double next = future != scale ? future : Double.NaN;
                    int committed = capture.apply(st, routing, captureParameters, epoch - 1, scale, next, rtf,
                        outletRtf, touched, Math.min(p.capturesPerStep, p.captureBudget - eventCount),
                        result.captures, parallel);
                    if (committed != 0) topology.rebuild(key, parallel, control, timer, 1.0);
                }
                proposal.stage(Round6Contracts.Stage.FINE_HISTORY);
                if (trace != null) trace.sample("capture");
                EvolutionMetrics.mark(parallel, "lakes");
                timer.start("epochLakeSpills");
                int raisedSpills = alignLakeRouting(st, topology, routing, key, parallel, control, timer, lakes);
                if (trace != null) trace.sample("align");
                EvolutionMetrics.mark(parallel, "dryGrade");
                var dryGrade = realizeDryRoutes(st, p, topology, routing, key, parallel, control, timer);
                if (trace != null) {
                    trace.route("d8");
                    trace.sample("d8");
                }
                // The entry and its volume copy stay pinned through both graph
                // solves. Only the independent terminal receipt is still pending.
                long entry = hierarchy == null ? 0 : proposal.entryMaterialBytes(false);
                boolean staged = hierarchy != null && hierarchy.staged();
                java.util.function.IntToLongFunction validation = staged
                    ? ports -> Math.subtractExact(validationIncrement(nodes, reach, ports, donors, pits, terminal, proposal),
                        Math.addExact(entry, routing.retainedStackScratchBytes())) : null;
                boolean moving = history != null && movingPlanform != null && movingPlanform.active();
                var index = hierarchy == null ? null : hierarchy.corridor(moving, lakes.scratchNodes());
                EvolutionMetrics.mark(parallel, "routing");
                var nextFlow = hierarchy == null ? null : hierarchy.solveTransaction(key, adaptive.surface().bind(st, topology), parallel,
                    Math.addExact(ledger.besideGraph(), entry), 0L, validation, index, result.adaptiveBaseFlow);
                if (nextFlow != null) topology.applyAdaptive(nextFlow, adaptive.domain().source(), parallel, control, timer);
                if (trace != null) trace.sample("projected");
                EvolutionMetrics.mark(parallel, "planform");
                EpochPlanform.Result nextPlanform = result.epochPlanform;
                java.util.List<FineCorridor.Span> nextCorridors = java.util.List.of();
                if (nextFlow != null && moving) {
                    var prepared = EpochPlanform.prepare(adaptive, nextFlow, st, result.epochPlanform, control);
                    history.eligibleLength(prepared.eligibleBlocks());
                    var relief = st.epochDrivers == null
                        ? new Round6Contracts.ReliefHistory(p.upliftFactor, p.upliftSteps, p.upliftAdditive)
                        : st.epochDrivers.baseLevelHistory();
                    nextPlanform = EpochPlanform.advance(prepared, result.epochPlanform, movingPlanform,
                        proposal.settings(), relief, history, control, index);
                    nextCorridors = nextPlanform.corridors();
                } else if (nextFlow != null) {
                    nextCorridors = adaptive.refine(nextFlow, st, control);
                }
                EvolutionMetrics.mark(parallel, "terrace");
                var nextHistorical = result.relictTerraces;
                if (history != null && st.epochDrivers != null) {
                    nextHistorical = RelictTerraceAssembly.advance(st, topology, proposal, history,
                        result.relictTerraces, movingPlanform, adaptive, floorStamps, control);
                    if (nextHistorical.placedCubicBlocks() > 0.0) {
                        topology.rebuild(key, parallel, control, timer, 1.0);
                        if (topology.changedBasins() != 0) {
                            throw new IllegalStateException("relict sediment changed an outlet basin");
                        }
                        for (int at = 0; at < topology.orderedCount(); at++) {
                            int node = topology.downstreamFirst(at);
                            int lake = st.lakeId.get(node);
                            if (lake >= 0 && topology.spill(node) > st.lakeLevel[lake]) {
                                throw new IllegalStateException("relict sediment raised an existing lake spill");
                            }
                        }
                        // The material ports and planform above now own all the values they need.
                        nextFlow = null;
                        index = hierarchy.corridor(nextPlanform != null, lakes.scratchNodes());
                        // The relict pass can grow the live material columns.
                        EvolutionMetrics.mark(parallel, "routing");
                        nextFlow = hierarchy.solveTransaction(key, adaptive.surface().bind(st, topology), parallel,
                            Math.addExact(ledger.besideGraph(), entry), 0L, validation, index, result.adaptiveBaseFlow);
                        topology.applyAdaptive(nextFlow, adaptive.domain().source(), parallel, control, timer);
                        EvolutionMetrics.mark(parallel, "planform");
                        if (nextPlanform != null) {
                            var prepared = EpochPlanform.prepare(adaptive, nextFlow, st, nextPlanform, control);
                            nextPlanform = EpochPlanform.rebind(prepared, nextPlanform, control, index);
                            nextCorridors = nextPlanform.corridors();
                        } else {
                            nextCorridors = adaptive.refine(nextFlow, st, control);
                        }
                    }
                }
                EvolutionMetrics.mark(parallel, "validation");
                proposal.stage(Round6Contracts.Stage.VALIDATION);
                timer.start("epochValidation");
                double residual = proposal.transportResidual(result.sediment);
                double largest = proposal.validate(maxByBand, parallel, outletRtf, scale);
                stable = largest <= 1e-4 && topology.changedReceivers() == 0 ? stable + 1 : 0;
                var row = new java.util.LinkedHashMap<String, Object>();
                if (nextFlow != null) {
                    row.put("adaptiveNodes", nextFlow.orderedCount());
                    row.put("fineCorridors", nextCorridors.size());
                    row.put("adaptivePortChanges", routing.materialPorts.changed());
                    row.put("adaptivePortUniformFallbacks", routing.materialPorts.fallback());
                    row.put("adaptiveSedimentCubicBlocks", materialPorts.transported());
                }
                row.put("step", epoch);
                row.put("largestChange", largest);
                row.put("receiversChanged", topology.changedReceivers());
                row.put("changedBasins", topology.changedBasins());
                row.put("changedDivides", topology.changedDivides());
                row.put("legalOutlets", routing.outletCount);
                row.put("lakeSpillsRelevelled", raisedSpills);
                row.put("saddles", topology.saddleCount());
                row.put("divideEdges", topology.divideEdges());
                row.put("boundedShapeCuts", boundedShapeCuts);
                row.put("flatNodes", topology.flats());
                row.put("priorityFlood", topology.flooded());
                row.put("transportResidual", residual);
                if (!dryGrade.cuts().isEmpty()) {
                    double volume = recordDryRouteCuts(dryGrade, st, topology, result, proposal);
                    row.put("dryRouteCuts", dryGrade.cuts().size());
                    row.put("dryRouteVolume", volume);
                }
                row.put("stabilityEpochs", stable);
                row.put("captures", result.captures.events.size() - eventCount
                    + (acceptedCapture != null && acceptedCapture.receipt() != null ? 1 : 0));
                if (history != null) {
                    row.put("eventBudget", history.limits().shared());
                    row.put("committedEvents", history.committedCount());
                    row.put("captureAttempts", history.attempts(Round6Contracts.EventKind.CAPTURE));
                    row.put("cutoffAttempts", history.attempts(Round6Contracts.EventKind.CUTOFF));
                }
                if (nextPlanform != null) {
                    row.put("meanderEligibleBlocks", nextPlanform.eligibleBlocks());
                    row.put("meanderMovedStations", nextPlanform.movedStations());
                    row.put("meanderRejectedMigrations", nextPlanform.rejectedMigrations());
                    row.put("meanderMaxDisplacement", nextPlanform.maxDisplacement());
                }
                if (nextHistorical != null) row.put("relictCubicBlocks", nextHistorical.placedCubicBlocks());
                if (st.epochDrivers != null) row.put("transportRelease", transportReleased);
                if (paid != null) {
                    row.put("ringSettled", paid.rings());
                    row.put("ringColumns", paid.ringColumns());
                    row.put("dryHeadsSettled", paid.dryHeads());
                    row.put("refundVolume", paid.refunds());
                    row.put("dryHeadChecks", paid.dryHeadChecks());
                    row.put("dryHeadVetoes", paid.dryHeadVetoes());
                }
                if (slope != null) {
                    row.put("slopeTransferred", slope.pairedCubicBlocks());
                    row.put("slopeTalusTransferred", slope.talusCubicBlocks());
                    row.put("slopeCarryIn", incomingSlopeCarry);
                    row.put("slopeCarryOut", proposal.pairedCarry());
                    row.put("slopeResidual", slopeResidual);
                }
                EvolutionMetrics.mark(parallel, "commit");
                proposal.commit(result, epoch == p.steps);
                if (hierarchy != null) hierarchy.commit();
                if (capacity != null) capacity.publish(epoch, residual, proposal.balanceResidual());
                if (geology != null) geology.publish(epoch, residual, proposal.balanceResidual());
                EvolutionMetrics.mark(parallel, "history");
                if (history != null) history.publish();
                if (acceptedCapture != null) acceptedCapture.publish(result.captures);
                result.epochPlanform = nextPlanform;
                result.relictTerraces = nextHistorical;
                // The next epoch starts from committed material, routing and corridors.
                if (epoch == p.steps) result.adaptiveFlow = nextFlow;
                result.fineCorridors = nextCorridors;
                EvolutionMetrics.mark(parallel, "q4Commit");
                if (settlement != null) settlement.afterCommit(result.q4Admissions);
                EvolutionMetrics.mark(parallel, "other");
                incomingSlopeCarry = proposal.pairedCarry();
                result.stepReport.add(java.util.Collections.unmodifiableMap(row));
            } catch (RuntimeException | Error failure) {
                if (hierarchy != null) hierarchy.abort();
                throw abortEpoch(proposal, settlement, failure, result.stepReport.size(), initial);
            } finally {
                if (gorges != null) gorges.close();
                if (history != null) history.rollback();
                timer.stop();
                if (reserved != null) owner.releaseRollback();
            }
            if (cuts != null) cuts.publish();
            if (trace != null) trace.finish("commit");
            control.progress("erosion", epoch / (double) p.steps);
            if (log != null && (epoch == 1 || epoch % 10 == 0 || epoch == p.steps)) {
                log.accept("committed epoch " + epoch + "/" + p.steps + " with " + routing.outletCount + " outlets");
            }
        }
    }

    /** The reports and the read support of the committed terrain. The scratch columns of {@code lakes} are overwritten. */
    private static void finishEpochs(ErosionState st, SolveControl control, boolean pitCheck, RowParallel parallel, Result result,
                                     EpochDrainage topology, float[] rtf, boolean[] touched, LakeEvolution lakes) {
        var timer = result.timer;
        var routing = result.routing;
        var writeMask = st.epochWriteMask;
        var loose = st.supply;
        if (loose != null) {
            for (int i = loose.next(0); i < loose.size(); i = loose.next(i + 1)) result.sediment.looseAtEnd += loose.get(i);
        }
        if (touched != null) {
            parallel.forRows(st.lattice.height, (a, b) -> markTouched(st, touched, a, b));
            for (int i = 0; i < st.lattice.size; i++) {
                boolean allowed = writeMask == null ? touched[i] : writeMask.containsCommitted(i);
                if (st.active(i) && !allowed && Float.floatToRawIntBits(st.groundAt(i)) != Float.floatToRawIntBits(rtf[i])) {
                    if (result.upliftOutsideNotEqual++ == 0) result.upliftOutsideNodes = new java.util.ArrayList<>();
                    result.upliftOutsideNodes.add(i);
                }
            }
            if (writeMask != null && result.upliftOutsideNotEqual != 0) {
                throw new IllegalStateException("epoch terrain changed outside its committed footprint at node "
                    + result.upliftOutsideNodes.getFirst());
            }
        }
        if (!result.captures.events.isEmpty()) RiverCapture.finish(st, routing, result.captures);
        if (pitCheck) {
            timer.start("pitCheck");
            result.pits = PitCheck.check(st, control, parallel);
            timer.stop();
        }
        PublicationProgress.report(control, PublicationProgress.Step.PITS, 1, 1);
        result.stopReason = Round6Contracts.FIXED_AGE_COMPLETE;
        if (writeMask != null) {
            EvolutionMetrics.mark(parallel, "transition");
            SlopeRetreat.transition(st, topology, lakes, parallel, control);
            writeMask.finish(topology.basinLabels());
        }
        PublicationProgress.report(control, PublicationProgress.Step.RETREAT, 1, 1);
    }

    static RuntimeException abortEpoch(EpochTransaction proposal, EpochSettlement settlement, Throwable failure,
                                       int completed, Round6Contracts.Stage initial) {
        var stage = proposal.stage() == null ? initial : proposal.stage();
        if (settlement != null) settlement.abort();
        if (failure instanceof java.util.concurrent.CancellationException || failure instanceof SolveControl.MemoryRefusal) {
            proposal.abandon(failure);
        } else {
            proposal.abort(failure);
        }
        if (failure instanceof Error error) throw error;
        if (failure instanceof java.util.concurrent.CancellationException cancelled) {
            return new EpochCancelled(completed, stage, cancelled);
        }
        if (failure instanceof IllegalStateException || failure instanceof IllegalArgumentException) {
            return new InvalidEpoch(completed, stage, (RuntimeException) failure);
        }
        // Allocation refusals belong to the caller's admission policy.
        return (RuntimeException) failure;
    }

    private static int alignLakeRouting(ErosionState st, EpochDrainage topology, FlowRouting routing,
                                        Round6Contracts.EpochKey key, RowParallel parallel, SolveControl control,
                                        StageTimer timer, LakeEvolution lakes) {
        int raised = 0;
        do {
            st.fringeChanged = false;
            raised += LakeEvolution.alignEpochSpills(st, topology, routing, st.joinWetFringe, parallel, lakes);
            if (st.fringeChanged) topology.rebuild(key, parallel, control, timer, 1.0);
        } while (st.fringeChanged);
        return raised;
    }

    private static DryRouteGrade.Plan realizeDryRoutes(ErosionState st, ErosionParameters parameters,
                                                         EpochDrainage topology, FlowRouting routing,
                                                         Round6Contracts.EpochKey key, RowParallel parallel,
                                                         SolveControl control, StageTimer timer) {
        if (st.joinWetFringe) timer.start("dryRouteGrade");
        var plan = DryRouteGrade.plan(st, parameters, topology, routing, control, parallel);
        if (!plan.cuts().isEmpty()) {
            control.check();
            for (int node : plan.cuts().keySet()) st.admitDrainageWrite(node);
            plan.apply(st, true);
            try {
                topology.rebuild(key, parallel, control, timer, 1.0);
                if (LakeEvolution.alignEpochSpills(st, topology, routing, false) != 0) {
                    throw new IllegalStateException("dry route cut raised a lake spill");
                }
                plan.verify(st, topology);
            } catch (RuntimeException failure) {
                plan.apply(st, false);
                throw failure;
            }
        }
        return plan;
    }

    private static double recordDryRouteCuts(DryRouteGrade.Plan plan, ErosionState st, EpochDrainage topology,
                                             Result result,
                                             EpochTransaction proposal) {
        double volume = 0;
        for (var cut : plan.cuts().values()) {
            double paid = cut.heightRemoved() * st.lattice.cellArea();
            volume += paid;
            if (proposal != null) {
                long nodeKey = topology.nodeKey(cut.node());
                proposal.ledger().transfer(Round6Contracts.MaterialTransfer.COVER_TO_MOBILE, nodeKey, nodeKey, paid);
            } else {
                // Belt rerouting is after the ordinary final mobile tally.
                result.sediment.looseAtEnd += cut.heightRemoved();
            }
        }
        result.dryRouteCuts += plan.cuts().size();
        result.dryRouteVolume += volume;
        return volume;
    }

    private static void settleEpoch(ErosionState st, ErosionParameters p, LakeEvolution lakes, EpochDrainage topology,
                                    FlowRouting routing, RowParallel parallel, StageTimer timer, byte[] lakeBefore,
                                    Result result, SolveControl control, Round6Contracts.EpochKey key) {
        boolean[] exposed = new boolean[st.lattice.size];
        markExposed(st, lakeBefore, exposed, null);
        for (int round = 0; round < p.lakeSettleRounds; round++) {
            control.check();
            timer.start("settle");
            int lowered = collapse(st, routing, p, exposed, result.sediment);
            if (lowered == 0) break;
            if (lakes.trace != null) lakes.trace.sample("collapse" + round);
            result.settleRounds++;
            result.settleLowered += lowered;
            byte[] before = lakeBits(st);
            result.settleLakeUpdates += lakes.update(st, p, null, parallel);
            markExposed(st, before, exposed, null);
            topology.rebuild(key, parallel, control, timer, 1.0);
            if (lakes.trace != null) lakes.trace.sample("settle" + round);
        }
        timer.stop();
    }

    /**
     * Forcing B: a rescale keeps every order of heights only up to rounding. Two heights of RTF's own ground one ulp apart
     * can round to one value when the relief shrinks them below the ulp of the result, and the one-ulp chains of a lake's
     * routing surface merge where the growing relief carries them into the next binade; a node can then be left without a
     * strictly lower neighbour. When the parallel scan finds such a node, a minimal epsilon fill (priority flood from the
     * base nodes, ties by node index) raises every node that is not strictly above the node it is reached from to the next
     * float above it; nothing else moves. Raised nodes join the zone. Returns the number of raised nodes.
     */
    static long unpit(ErosionState st, ErosionParameters p, RowParallel parallel, boolean[] touched) {
        return unpit(st, p, parallel, touched, null, null);
    }

    static long unpit(ErosionState st, ErosionParameters p, RowParallel parallel, boolean[] touched,
                      boolean[] footprint, LakeEvolution lakes) {
        Lattice lat = st.lattice;
        int w = lat.width;
        int rows = lat.height;
        float[] z = st.z;
        int[] off = lat.offset;
        int[] pits = new int[rows];
        parallel.forRows(rows, (a, b) -> {
            for (int row = a; row < b; row++) {
                int c = 0;
                for (int i = row * w, e = (row + 1) * w; i < e; i++) {
                    if (!st.active(i)) continue;
                    float zi = z[i];
                    boolean lower = false;
                    for (int k = 0; k < 8 && !lower; k++) lower = z[i + off[k]] < zi;
                    if (!lower) c++;
                }
                pits[row] = c;
            }
        });
        long found = 0;
        for (int c : pits) found += c;
        if (found == 0) return 0;
        int n = lat.size;
        // The flood pops in strictly increasing (height, index) order (every key it pushes is above the one popped), so a
        // node's result depends only on its neighbours' results: a node with a strictly descending path of such nodes to a
        // base node keeps its height. Only the others (those draining into a pit) are flooded, from the kept nodes around
        // them; the result is the whole-lattice flood's, bit for bit.
        byte[] seen = new byte[n];
        int[] queue = lakes == null ? new int[n] : lakes.scratchNodes();
        int tail = 0;
        for (int i = 0; i < n; i++) {
            if (st.active(i) || st.wall(i)) continue;
            seen[i] = 1;
            queue[tail++] = i;
        }
        for (int head = 0; head < tail; head++) {
            int c = queue[head];
            int cx = c % w;
            int cz = c / w;
            float zc = z[c];
            for (int k = 0; k < 8; k++) {
                int xx = cx + Lattice.DX[k];
                int zz = cz + Lattice.DZ[k];
                if (xx < 0 || zz < 0 || xx >= w || zz >= rows) continue;
                int j = zz * w + xx;
                if (seen[j] != 0 || !st.active(j) || !(z[j] > zc)) continue;
                seen[j] = 1;
                queue[tail++] = j;
            }
        }
        if (footprint != null) {
            // Inputs with a strictly descending route to base were already reached by the scan.
            for (int i = 0; i < n; i++) if (seen[i] == 0 && st.active(i)) footprint[i] = true;
        }
        // At most one push follows each read of queue[q]. Its highest write is size <= q,
        // so the heap can grow into the consumed prefix without touching unread entries.
        int[] heapNode = queue;
        float[] heapKey = lakes == null ? new float[n] : lakes.scratchHeights();
        int size = 0;
        for (int q = 0; q < tail; q++) {
            int c = queue[q];
            int cx = c % w;
            int cz = c / w;
            boolean border = false;
            for (int k = 0; k < 8 && !border; k++) {
                int xx = cx + Lattice.DX[k];
                int zz = cz + Lattice.DZ[k];
                if (xx < 0 || zz < 0 || xx >= w || zz >= rows) continue;
                int j = zz * w + xx;
                border = seen[j] == 0 && st.active(j);
            }
            if (border) size = push(heapNode, heapKey, size, c, z[c]);
        }
        long raised = 0;
        // 5b: what the fill raises is fill above the rescaled ground, alluvium like the fill of conditioning's basins.
        float[] alluvium = st.alluvium;
        while (size > 0) {
            int c = heapNode[0];
            float zc = heapKey[0];
            size = pop(heapNode, heapKey, size);
            int cx = c % w;
            int cz = c / w;
            for (int k = 0; k < 8; k++) {
                int xx = cx + Lattice.DX[k];
                int zz = cz + Lattice.DZ[k];
                if (xx < 0 || zz < 0 || xx >= w || zz >= rows) continue;
                int j = zz * w + xx;
                if (seen[j] != 0 || !st.active(j)) continue;
                seen[j] = 1;
                if (!(z[j] > zc)) {
                    float before = z[j];
                    st.admitDrainageWrite(j);
                    z[j] = Math.nextUp(zc);
                    if (alluvium != null && (st.flags[j] & NodeFlags.LAKE) == 0) alluvium[j] += (float) ((double) z[j] - before);
                    touched[j] = true;
                    raised++;
                }
                size = push(heapNode, heapKey, size, j, z[j]);
            }
        }
        return raised;
    }

    /**
     * Forcing B, additive form: re-floods the lakes whose outflow stands above their level ({@link LakeEvolution#relevel}), at the end of every
     * step (the rescale, its pit fill and the step's repair, which re-grades the epsilon chains the pit fill flattened, all
     * lift outlets) and after a rescale that follows the last step. A raised lake surface can leave an inflow a few ulps
     * below it: the pit fill runs again when a lake was re-flooded. Returns the number of re-flooded lakes.
     */
    static int relevel(ErosionState st, ErosionParameters p, LakeEvolution lakes, RowParallel parallel, boolean[] touched,
                               Result result) {
        return relevel(st, p, lakes, parallel, touched, result, null);
    }

    private static int relevel(ErosionState st, ErosionParameters p, LakeEvolution lakes, RowParallel parallel, boolean[] touched,
                                Result result, boolean[] footprint) {
        int relevels = lakes.relevel(st, footprint);
        result.upliftLakeNodesDropped += lakes.lastDropped;
        result.upliftRelevelNoOps += lakes.lastNoOps;
        if (relevels > 0 || lakes.lastDropped > 0) result.upliftPitFixes += unpit(st, p, parallel, touched, footprint, lakes);
        return relevels;
    }

    /** 5e step report: receivers that differ from the step before (0 at the first step), then the copy for the next. */
    private static long unpitEpoch(ErosionState st, ErosionParameters p, RowParallel parallel,
                                   boolean[] touched, LakeEvolution lakes) {
        long raised = EpochUnpit.attempt(st, touched, lakes, parallel);
        if (raised >= 0) return raised;
        String prior = EvolutionMetrics.mark(parallel, "originalUnpit");
        long original = unpit(st, p, parallel, touched, null, lakes);
        EvolutionMetrics.mark(parallel, prior);
        return original;
    }

    private static int receiversChanged(FlowRouting routing, int[] previous, boolean first) {
        int changed = 0;
        int[] recv = routing.receiver;
        for (int i = 0; i < recv.length; i++) {
            if (!first && recv[i] != previous[i]) changed++;
            previous[i] = recv[i];
        }
        return changed;
    }

    /** 5e step report: the largest change of z over active nodes since the copy. */
    private static double largestChange(ErosionState st, float[] previous) {
        double largest = 0.0;
        float[] z = st.z;
        for (int i = 0; i < z.length; i++) {
            if (st.active(i)) largest = Math.max(largest, Math.abs((double) z[i] - previous[i]));
        }
        return largest;
    }

    private static int push(int[] node, float[] key, int size, int i, float k) {
        int c = size++;
        while (c > 0) {
            int q = (c - 1) >> 1;
            if (key[q] < k || (key[q] == k && node[q] < i)) break;
            node[c] = node[q];
            key[c] = key[q];
            c = q;
        }
        node[c] = i;
        key[c] = k;
        return size;
    }

    private static int pop(int[] node, float[] key, int size) {
        size--;
        int last = node[size];
        float lk = key[size];
        int c = 0;
        while (true) {
            int l = 2 * c + 1;
            if (l >= size) break;
            int r = l + 1;
            int m = r < size && (key[r] < key[l] || (key[r] == key[l] && node[r] < node[l])) ? r : l;
            if (lk < key[m] || (lk == key[m] && last < node[m])) break;
            node[c] = node[m];
            key[c] = key[m];
            c = m;
        }
        node[c] = last;
        key[c] = lk;
        return size;
    }

    /** Forcing B: marks the active nodes of rows [a, b) whose height differs from their current base (the valley zone). */
    private static void markTouched(ErosionState st, boolean[] touched, int rowFrom, int rowTo) {
        int w = st.lattice.width;
        float[] z = st.z;
        float[] z0 = st.z0;
        for (int i = rowFrom * w, e = rowTo * w; i < e; i++) {
            if (!touched[i] && st.active(i) && Float.floatToRawIntBits(z[i]) != Float.floatToRawIntBits(z0[i])) touched[i] = true;
        }
    }

    /**
     * Forcing B: the lake rules judge depressions by RTF's depths, so the parameters that are depths (lakeMinDepth,
     * tarnMinDepth, breachMaxDepth, lakeDrainMax) are scaled with the relief; scale 1 returns p itself.
     */
    static ErosionParameters lakeParams(ErosionParameters p, double s) {
        if (s == 1.0) return p;
        return p.toBuilder().set("lakeMinDepth", Double.toString(p.lakeMinDepth * s)).set("tarnMinDepth", Double.toString(p.tarnMinDepth * s))
            .set("breachMaxDepth", Double.toString(p.breachMaxDepth * s)).set("lakeDrainMax", Double.toString(p.lakeDrainMax * s)).build();
    }

    /** Forcing B: the share of RTF's height above sea at the start of step k (k = upliftSteps and later: 1). */
    static double scaleAt(ErosionParameters p, int step) {
        if (step >= p.upliftSteps) return 1.0;
        return p.upliftFactor + (1.0 - p.upliftFactor) * step / p.upliftSteps;
    }

    /** Both the rescale and the capture preview use this formula for changed nodes. */
    static float rescaledHeight(float z, float previousBase, float nextBase, double sea, double ratio, boolean additive) {
        return additive ? (float) ((double) z + ((double) nextBase - previousBase))
                        : (float) (sea + ratio * ((double) z - sea));
    }

    /** RTF's height scaled about sea level by s; s = 1 returns RTF's value itself. */
    static float baseAt(float rtf, double sea, double s) {
        return s == 1.0 ? rtf : (float) (sea + s * ((double) rtf - sea));
    }

    /**
     * Forcing B, the relief grows from scale {@code from} to {@code to}: the base of every active node moves to its new
     * value (sea + scale x (RTF - sea), RTF's own at scale 1); a node no process has changed (z equal to its base, bit for
     * bit, and never changed) stays on it. Every other node: scaled form (default), its height above sea, the lake levels
     * and the incision floors are scaled by to / from, which keeps every order of heights (an erosion correction grows by
     * the same factor); additive form, it rises by its own base's rise, so its correction is kept, a lake level rises with
     * its outlet and an incision floor with its node, and uplift that differs along a link can dam a channel. Pits either
     * form leaves (rounding; damming) are filled by {@link #unpit}; lakes whose sill ends a step above their level are
     * re-flooded at it ({@link #relevel}).
     */
    static double rescale(ErosionState st, ErosionParameters p, float[] rtf, float[] outletRtf, boolean[] touched, double from, double to,
                                  Result result) {
        if (to == from) return from;
        rescaleBand(st, p, rtf, outletRtf, touched, from, to, 0, 1, null);
        if (st.lakeCount > 0) rescaleLakes(st, p, result);
        result.upliftRescales++;
        return to;
    }

    private static double rescaleEpoch(ErosionState st, ErosionParameters p, float[] rtf, float[] outletRtf,
                                       boolean[] touched, double from, double to,
                                       Result result, RowParallel workers, LakeEvolution lakes) {
        if (to == from) return from;
        int parts = LakeEvolution.bands(st.lattice.size);
        int[] members = st.lakeCount > 0 && st.lakeBedFill != null && st.supply != null
            ? lakes.scratchNodes() : null;
        int[] lengths = lakes.scratchLengths();
        workers.forTasks(parts, b -> {
            lengths[b] = rescaleBand(st, p, rtf, outletRtf, touched, from, to, b, parts, members);
        });
        if (st.lakeCount > 0) {
            st.lakesChanged = true;
            if (members != null) {
                int count = LakeEvolution.compact(members, st.lattice.size, lengths, parts);
                result.sediment.rescaleCutBack += cutBackLakeFill(st, p, members, count);
            }
        }
        result.upliftRescales++;
        return to;
    }

    // Lake levels use only the old level and immutable outlet datum, so bands can
    // rescale their own levels while other bands are still writing heights.
    private static int rescaleBand(ErosionState st, ErosionParameters p, float[] rtf, float[] outletRtf,
                                   boolean[] touched, double from, double to, int b, int parts, int[] members) {
        double sea = st.seaLevel;
        double r = to / from;
        float[] z = st.z;
        float[] z0 = st.z0;
        FloorRecord floorRecord = st.floorRecord;
        int start = LakeEvolution.edge(z.length, b, parts);
        int put = start;
        for (int i = LakeEvolution.edge(z.length, b, parts), end = LakeEvolution.edge(z.length, b + 1, parts); i < end; i++) {
            if (members != null && st.lakeId.get(i) >= 0 && (st.flags[i] & NodeFlags.LAKE) != 0) {
                members[put++] = i;
            }
            if (!st.active(i)) {
                if (st.wall(i)) continue;
                float outlet = st.outletDatum(outletRtf, i);
                if (outlet > sea) z[i] = baseAt(outlet, sea, to);
                continue;
            }
            float next = baseAt(rtf[i], sea, to);
            if (!touched[i] && Float.floatToRawIntBits(z[i]) == Float.floatToRawIntBits(z0[i])) {
                z[i] = next;
            } else {
                touched[i] = true;
                // Additive: the node rises by its own base's rise (its erosion correction kept). Scaled: its height above
                // sea is scaled with the relief (order-preserving; an erosion correction grows with it).
                z[i] = rescaledHeight(z[i], z0[i], next, sea, r, p.upliftAdditive);
            }
            if (floorRecord != null) floorRecord.rescale(i, p.upliftAdditive, (double) next - z0[i], sea, r);
            st.rescaleSubmergedBed(i, next, r, p.upliftAdditive);
            z0[i] = next;
        }
        for (int k = LakeEvolution.edge(st.lakeCount, b, parts), end = LakeEvolution.edge(st.lakeCount, b + 1, parts); k < end; k++) {
            float level = st.lakeLevel[k];
            int o = st.lakeOutlet[k];
            if (Float.isNaN(level)) continue;
            if (!p.upliftAdditive) {
                st.lakeLevel[k] = (float) (sea + r * ((double) level - sea));
                continue;
            }
            if (o < 0) continue;
            boolean land = st.active(o);
            float src = land ? rtf[o] : st.outletDatum(outletRtf, o);
            if (Float.isNaN(src) || !land && !(src > sea)) continue;
            st.lakeLevel[k] = (float) ((double) level + ((double) baseAt(src, sea, to) - baseAt(src, sea, from)));
        }
        if (st.minElevation != null) {
            SparseColumn floor = st.minElevation;
            int end = LakeEvolution.edge(floor.size(), b + 1, parts);
            for (int i = floor.next(LakeEvolution.edge(floor.size(), b, parts), end); i < end; i = floor.next(i + 1, end)) {
                float old = floor.get(i);
                if (Float.isNaN(old) || !st.active(i)) continue;
                if (!p.upliftAdditive) {
                    floor.set(i, (float) (sea + r * ((double) old - sea)));
                    continue;
                }
                floor.set(i, (float) ((double) old + ((double) baseAt(rtf[i], sea, to) - baseAt(rtf[i], sea, from))));
            }
        }
        return put - start;
    }

    private static double cutBackLakeFill(ErosionState st, ErosionParameters p, int[] nodes, int count) {
        SparseColumn fill = st.lakeBedFill;
        double before = 0.0;
        double after = 0.0;
        // Keep every member, including zero-fill cells, in lattice order.
        for (int q = 0; q < count; q++) {
            int i = nodes[q];
            int id = st.lakeId.get(i);
            float f = fill.get(i);
            if (f == 0f) continue;
            before += f;
            float keep = (float) Math.max(0.0, Math.min(f, (double) st.lakeLevel[id] - p.lakeFillDepth - st.bedAt(i)));
            if (keep < f) {
                st.supply.add(SedimentTransport.passOn(st, i), f - keep);
                fill.set(i, keep);
            }
        }
        if (before == 0.0) return 0.0;
        SedimentTransport.capLakes(st, p, nodes, count);
        for (int q = 0; q < count; q++) after += fill.get(nodes[q]);
        return before - after;
    }

    /**
     * 5b, after a rescale moved lake levels and beds: the sediment pass measures the lakes' volumes and caps again, and fill
     * a level now leaves less than lakeFillDepth under water, or over a cap at the new volume, passes on from the outlet.
     */
    static void rescaleLakes(ErosionState st, ErosionParameters p, Result result) {
        st.lakesChanged = true;
        if (st.lakeBedFill != null && st.supply != null) result.sediment.rescaleCutBack += cutBackLakeFill(st, p);
    }

    /**
     * 5b, after a rescale: every lake node keeps at most {@code level - lakeFillDepth - bed} of its fill, the rest set loose
     * at its lake's outlet; then every lake over its cap at its new volume keeps the share cap / fill on each node, the
     * excess set loose at its outlet ({@link SedimentTransport#capLakes}), as after a re-flood. Returns the fill removed.
     */
    static double cutBackLakeFill(ErosionState st, ErosionParameters p) {
        int n = st.lattice.size;
        int[] nodes = new int[64];
        int count = 0;
        for (int i = 0; i < n; i++) {
            int id = st.lakeId.get(i);
            if (id < 0 || (st.flags[i] & NodeFlags.LAKE) == 0) continue;
            if (count == nodes.length) nodes = java.util.Arrays.copyOf(nodes, count * 2);
            nodes[count++] = i;
        }
        return cutBackLakeFill(st, p, nodes, count);
    }

    /**
     * The last lake update can turn lake nodes into land at their bed with no erosion step after it, while the node below
     * kept incising: a drop beyond any slope limit at the new outlet. Each round applies the threshold hillslope collapse of
     * the incision stage ({@code z <= z_r + Slim d}, downstream first) to the nodes lake updates exposed since the last one,
     * then re-floods the lakes whose rim fell below their level; it stops when a round lowers nothing.
     */
    private static void settle(ErosionState st, ErosionParameters p, LakeEvolution lakes, FlowRouting routing, RowParallel parallel,
                               StageTimer timer, byte[] lakeBefore, Result result, SolveControl control, boolean[] footprint) {
        timer.start("settle");
        int n = st.lattice.size;
        boolean[] exposed = new boolean[n];
        markExposed(st, lakeBefore, exposed, footprint);
        for (int round = 0; round < p.lakeSettleRounds; round++) {
            control.check();
            int lowered = collapse(st, routing, p, exposed, result.sediment);
            if (lowered == 0) break;
            result.settleRounds++;
            result.settleLowered += lowered;
            byte[] before = lakeBits(st);
            result.settleLakeUpdates += lakes.update(st, p, footprint);
            markExposed(st, before, exposed, footprint);
            timer.stop();
            route(st, p, routing, parallel, timer, false);
            timer.start("settle");
        }
        timer.stop();
    }

    private static byte[] lakeBits(ErosionState st) {
        byte[] bits = new byte[st.lattice.size];
        for (int i = 0; i < bits.length; i++) bits[i] = (byte) (st.flags[i] & NodeFlags.LAKE);
        return bits;
    }

    private static void markExposed(ErosionState st, byte[] lakeBefore, boolean[] exposed, boolean[] footprint) {
        for (int i = 0; i < exposed.length; i++) {
            if (lakeBefore[i] != 0 && (st.flags[i] & NodeFlags.LAKE) == 0 && st.active(i)) {
                exposed[i] = true;
                if (footprint != null) footprint[i] = true;
            }
        }
    }

    /** Slope-wall collapse of the marked nodes in stack order (downstream first); returns the number lowered. */
    private static int collapse(ErosionState st, FlowRouting routing, ErosionParameters p, boolean[] marked, SedimentTransport.Report books) {
        float[] z = st.z;
        double[] dist = st.lattice.distance;
        int lowered = 0;
        for (int q = 0; q < routing.stackSize; q++) {
            int i = routing.stack[q];
            if (!marked[i] || (st.flags[i] & NodeFlags.FIXED) != 0) continue;
            int r = routing.receiver[i];
            if (r < 0) continue;
            double d = dist[routing.direction[i]];
            double wall = z[r] + st.slopeLimit(i, r, d, p) * d;
            if (z[i] > wall) {
                float zf = (float) wall;
                if (zf <= z[r]) zf = Math.min(z[i], z[r] + p.epsilon);
                if (zf < z[i]) {
                    double drop = (double) z[i] - zf;
                    z[i] = zf;
                    lowered++;
                    // 5b: what the collapse lowers is set loose where it lies and leaves the layers, as in the incision stage.
                    if (st.supply != null) {
                        st.supply.add(i, (float) drop);
                        books.settleCollapse += drop;
                        st.takeAlluvium(i, drop);
                    }
                }
            }
        }
        return lowered;
    }

    // The native surface retains the previous topology until the belt binds
    // its replacement. A failed allocation or bind must return the extra grant.
    private static final class TopologyOverlap implements AutoCloseable {
        private MaterialLease owner;

        TopologyOverlap(MaterialLease owner, int nodes) {
            owner.reserveTopology(Math.multiplyExact(5L, AdaptiveLeaves.arrayBytes(4L * nodes)));
            this.owner = owner;
        }

        void rebound() {
            var held = owner;
            owner = null;
            if (held != null) held.releaseTopology();
        }

        @Override public void close() { rebound(); }
    }

    private static long beltIncrement(int nodes, int ports, int donors, boolean pitCheck, long liveStack, HeapRegions regions) {
        long remaining = Math.subtractExact(FlowRouting.stackGrowthBytes(nodes), liveStack);
        long projection = AdaptiveMaterialRouting.projectionBytes(nodes, Math.min(nodes, Math.min(ports, donors)));
        // Belt routing has no borrowed lake parent column. Projection releases
        // the protected exits before the second pit check starts.
        long exits = ports == 0 ? 0L : regions.array(4L * nodes);
        long scratch = Math.max(exits, pitCheck ? PitCheck.workspace(nodes, nodes, regions) : 0L);
        return Math.addExact(remaining, Math.addExact(projection, scratch));
    }

    static void routeAfterBelt(Result result, ErosionParameters p, HydrologyInput in, boolean pitCheck) {
        var owner = materialLease(in.control);
        int nodes = result.state.lattice.size;
        try (var parallel = new RowParallel(p.threads, in.threadFactory, in.control);
             var overlap = p.epochFlow && in.adaptiveEpoch != null ? new TopologyOverlap(owner, nodes) : null;
             var lease = p.epochFlow ? new TopologyLease(result.state, result.routing, owner.saddleLease(), p) : null) {
            if (lease != null) {
                var topology = lease.topology();
                var adaptive = in.adaptiveEpoch;
                var key = adaptive == null ? new Round6Contracts.EpochKey("belt", p.steps, p.steps)
                    : result.adaptiveFlow.key();
                var trace = LakeControlTrace.open(result.state, topology, p);
                if (trace != null) trace.begin(p.steps);
                topology.rebuild(key, parallel, in.control, result.timer, 1.0);
                alignLakeRouting(result.state, topology, result.routing, key, parallel, in.control, result.timer, null);
                if (trace != null) trace.sample("beltAlign");
                var dryGrade = realizeDryRoutes(result.state, p, topology, result.routing,
                    key, parallel, in.control, result.timer);
                recordDryRouteCuts(dryGrade, result.state, topology, result, null);
                if (adaptive != null) {
                    // The belt has consumed the former flow. Its key survives into the replacement.
                    result.adaptiveFlow = null;
                    // Fixed epochs have returned the lake bank. Belt rebind has no borrowed prefix.
                    var index = result.adaptiveHierarchy.corridor(result.epochPlanform != null, null);
                    var surface = adaptive.surface().bind(result.state, topology);
                    overlap.rebound();
                    // The write mask still reads the original basin labels.
                    var regions = result.state.regions;
                    long oldBasins = result.state.epochWriteMask == null ? 0 : regions.array(4L * nodes);
                    long resident = behindEpochs(result, topology.heldBytes());
                    long stack = result.routing.retainedStackScratchBytes();
                    result.adaptiveFlow = result.adaptiveHierarchy.solveTransaction(key, surface, parallel,
                        Math.addExact(resident, oldBasins), 0,
                        ports -> beltIncrement(nodes, ports, owner.donorBound(nodes), pitCheck, stack, regions), index, result.adaptiveBaseFlow);
                    topology.applyAdaptive(result.adaptiveFlow, adaptive.domain().source(), parallel, in.control, result.timer);
                    if (result.epochPlanform == null) {
                        result.fineCorridors = adaptive.refine(result.adaptiveFlow, result.state, in.control);
                    } else {
                        var prepared = EpochPlanform.prepare(adaptive, result.adaptiveFlow, result.state, result.epochPlanform, in.control);
                        result.epochPlanform = EpochPlanform.rebind(prepared, result.epochPlanform, in.control, index);
                        result.fineCorridors = result.epochPlanform.corridors();
                    }
                }
                if (trace != null) trace.finish("belt");
                PackColumns.routed(result.state, topology);
            } else {
                route(result.state, p, result.routing, parallel, result.timer, false);
            }
        } catch (RuntimeException | Error failure) {
            result.releaseMaterial();
            throw failure;
        }
        if (pitCheck) result.pits = PitCheck.check(result.state, in.control, null);
    }

    private static void route(ErosionState st, ErosionParameters p, FlowRouting routing, RowParallel parallel,
                              StageTimer timer, boolean first) {
        route(st, p, routing, parallel, timer, first, 1.0);
    }

    private static void route(ErosionState st, ErosionParameters p, FlowRouting routing, RowParallel parallel,
                              StageTimer timer, boolean first, double rainMultiplier) {
        timer.start("receivers");
        float[] previous = first ? null : routing.area;
        parallel.forRows(st.lattice.height, (a, b) -> routing.computeReceivers(st, p, previous, a, b));
        timer.start("stack");
        routing.buildStack(st, parallel);
        timer.start("area");
        routing.accumulateArea(st, parallel, rainMultiplier);
        timer.stop();
        int inStack = routing.stackSize - routing.outletCount;
        if (inStack != st.activeCount) {
            throw new IllegalStateException("stack holds " + inStack + " active nodes of " + st.activeCount);
        }
    }
}
