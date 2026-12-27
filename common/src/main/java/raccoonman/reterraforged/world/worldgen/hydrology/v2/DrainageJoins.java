package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;

/** Sparse finishing heights at newly closed dry hollows and the gorge centreline. */
public final class DrainageJoins {
    /** Named island allocation for the temporary seam proof. */
    public interface ProofOwner {
        BlockCompositionAssembly.Lease proofLease();
        java.io.BufferedWriter openSeamTrace();

        /**
         * Coordinator only. The capacity of JOIN_CERTIFY with the named subleases in it, before the arrays are made. A certification
         * asks again before it makes more. Each plan covers the one before and takes its place, until {@link #spillReleased}.
         */
        default void spillWorkspace(SpillWorkspacePlan plan) {}

        /**
         * Like {@link #spillWorkspace}, for a plan whose only new part is scratch for more workers, which the certification can do
         * without.
         *
         * @param whole the most that the certification can come to with these workers. It has to fit now, so that they take nothing
         *        away from a later plan.
         * @return false when it does not fit. The plan before stays then.
         */
        default boolean spillWorkspaceIfFree(SpillWorkspacePlan plan, SpillWorkspacePlan whole) {
            spillWorkspace(plan);
            return true;
        }

        /** F1 handoff after the last reader drains. Both snapshots cover only the
         * pool and forest retained by the carry, never the stored form or trace. */
        default void spillReleased(SpillWorkspacePlan.Retained before, SpillWorkspacePlan.Retained after) {}
    }

    /** The allowance of a running solve can rise. The workspace was planned for this many workers. */
    private record Limited(LiveSolveControl delegate, int workers) implements LiveSolveControl {
        static SolveControl of(SolveControl control, int workers) {
            return control instanceof LiveSolveControl live ? new Limited(live, workers) : control;
        }

        @Override public boolean cancelled() { return delegate.cancelled(); }
        @Override public void progress(String stage, double fraction) { delegate.progress(stage, fraction); }
        @Override public void violation(String message) { delegate.violation(message); }
        @Override public int threadPriority() { return delegate.threadPriority(); }
        @Override public int checkpoint(boolean await) { return Math.min(workers, delegate.checkpoint(await)); }
    }

    /** Closed after the row pool and proof, before tile packing or shore refinement. */
    private record FinalUse(RegionalSpill.Cache cache, ProofOwner owner) implements AutoCloseable {
        @Override public void close() {
            cache.retire(owner);
        }
    }

    public final int dryCuts, dryLifts, outlets, gorgeCentres, gorgeLinks, gorgeCuts;
    public final int selectedFrames, sampledFrames, differingFrames, rasterFrames, vectorFrames, bandFrames;
    public final int joinTiles;
    public final int localEscapeFrames;
    public final long referenceColumnsReused;
    public final Map<String, Integer> fallbackReasons;
    /** Old dry hollows that the formed surface deepened. They are part of dryLifts. */
    public final int deepenedLifts;
    /** Those of the deepened hollows that border no new closure and rise by their growth only. */
    public final int grownLifts;
    /** Columns up to the closure depth below the level of a new closure they are connected to. They are part of dryLifts. */
    public final int marginLifts;
    /** Columns of old hollows that the fills enclose and that no other rule fills. They are part of dryLifts. */
    public final int enclosedLifts;
    private final long payloadBytes;

    private DrainageJoins(StitchedFillPlan.Plan plan, GorgeGrade.Grades grade,
                          DrainageFootprint.Selection support, StoredForm.Tile[] tiles) {
        dryCuts = 0;
        dryLifts = plan.heights().size();
        deepenedLifts = plan.deepened();
        grownLifts = plan.grown();
        marginLifts = plan.margin();
        enclosedLifts = plan.enclosed();
        outlets = 0;
        this.gorgeCentres = grade.centres();
        this.gorgeLinks = grade.links();
        this.gorgeCuts = grade.cuts().size();
        selectedFrames = plan.panels().selected();
        sampledFrames = plan.panels().read();
        differingFrames = plan.panels().recovered();
        localEscapeFrames = 0;
        referenceColumnsReused = 0;
        fallbackReasons = Map.of("STITCHED", plan.panels().built());
        rasterFrames = support.rasterFrames();
        vectorFrames = support.vectorFrames();
        bandFrames = support.bandFrames();
        long bytes = 0;
        int present = 0;
        for (StoredForm.Tile tile : tiles) {
            if (tile == null || tile.joins == null) continue;
            bytes += tile.joins.bytes();
            present++;
        }
        payloadBytes = bytes;
        joinTiles = present;
    }

    public long bytes() {
        return payloadBytes;
    }

    static long key(int x, int z) {
        return ((long) z << 32) | (x & 0xffffffffL);
    }

    static boolean localEnabled() {
        return "local".equals(System.getProperty("rtf.fluvial.seams", "local"));
    }

    static boolean wanted(HydrologyInput in) {
        return in.blockBase != null && (in.network.entrenched || in.read.cliffBands > 0 || in.erosion.beltPlaneMax > 0);
    }

    static StoredForm certify(StoredForm before, StoredForm after, HydrologyInput in) {
        return certify(before, after, in, null, null);
    }

    static StoredForm certify(StoredForm before, StoredForm after, HydrologyInput in, StageTimer timer,
                              StitchedJoinInputs.Carry carry) {
        var metrics = Boolean.getBoolean("rtf.fluvial.publicationMetrics") ? new SeamMetrics() : null;
        var source = in.blockBase.source();
        StoredForm result;
        try (var demand = metrics != null && in.control instanceof ProofOwner owner ? SeamDemand.open(
                StitchedJoinInputs.grid(before.header, after.header, in.blockBase), owner) : null) {
            if (metrics != null) metrics.demand = demand;
            if (demand != null && source instanceof TerraceDrainage.ParallelHeightSource nativeSource)
                nativeSource.traceSeams(demand);
            try {
                result = certify(before, after, in, timer, carry, metrics);
            } finally {
                if (demand != null && source instanceof TerraceDrainage.ParallelHeightSource nativeSource)
                    nativeSource.traceSeams(null);
            }
        }
        if (metrics != null) metrics.report();
        return result;
    }

    private static StoredForm certify(StoredForm before, StoredForm after, HydrologyInput in, StageTimer timer,
                                      StitchedJoinInputs.Carry carry, SeamMetrics metrics) {
        in.control.progress("drainage joins", 0.0);
        var formed = new StitchedJoinInputs.ReaderSurface(after);
        var demand = metrics == null ? null : metrics.demand;
        var source = in.blockBase.source();
        var grade = GorgeGrade.measure(formed.reader.reader(),
            demand == null ? source : demand.points(source, SeamDemand.Reason.GORGE), in.control);
        var support = DrainageFootprint.select(before, after, in.blockBase);
        if (metrics != null && after.vectors.table != null) {
            var rivers = DrainageFootprint.riverFrames(before, after, in.blockBase);
            System.err.println("RTF_JOIN_FRAMES " + rivers + " selected=" + support.frames().size()
                + " raster=" + support.rasterFrames() + " vectors=" + support.vectorFrames() + " bands=" + support.bandFrames());
        }
        var frames = new ArrayList<Long>(support.frames().size());
        for (var frame : support.frames()) frames.add(frame.key());
        var grid = StitchedJoinInputs.grid(before.header, after.header, in.blockBase);
        if (carry != null) carry.rebase(after, grid, in.blockBase);
        StitchedFillPlan.Plan plan;
        boolean local = localEnabled() && in.blockBase.source() instanceof TerraceDrainage.ParallelHeightSource;
        var owner = in.control instanceof ProofOwner observer ? observer : null;
        int lanes = Math.min(RegionalSpill.BATCH, in.erosion.threads);
        var cache = carry == null ? new RegionalSpill.Cache() : carry.cache;
        var room = owner == null ? null : new SpillRoom(owner, grid, cache.retained(), lanes, local, demand != null);
        try (var last = new FinalUse(cache, owner);
             var proof = local ? new SeamProof(grid, in.erosion.threads,
                owner != null ? owner.proofLease() : BlockCompositionAssembly.Lease.none()) : null;
             var pool = new RowParallel(lanes, in.threadFactory, Limited.of(in.control, lanes))) {
            if (metrics != null && proof != null) metrics.proof = proof.stats;
            if (proof != null) {
                proof.footprint = StitchedJoinInputs.footprint(grid, in.blockBase, support.frames());
                proof.room = room;
            }
            var selected = StitchedJoinInputs.panels(grid, in.blockBase, frames);
            if (demand != null) demand.selection(selected);
            plan = StitchedFillPlan.measure(grid, new StitchedJoinInputs.ReaderSurface(before), formed, selected,
                new RegionalSpill.Workers(pool, in.blockBase.source(), in.control, timer, "drainageJoins", metrics, proof),
                last.cache());
        }
        if (metrics != null) metrics.counts = plan.panels();
        var changes = new HashMap<>(grade.cuts());
        for (var edit : plan.heights().entrySet()) {
            if (changes.putIfAbsent(edit.getKey(), edit.getValue()) != null)
                throw new IllegalStateException("Wet centre and dry repair overlap");
        }
        in.control.progress("drainage joins", 1.0);
        if (changes.isEmpty()) return after;
        var joinedTiles = DrainageTile.pack(after, changes);
        StoredForm.Header h = after.header;
        var joins = new DrainageJoins(plan, grade, support, joinedTiles);
        var header = h.withDrainageJoins(joins);
        return new StoredForm(header, joinedTiles, after.vectors, after.captures);
    }
}
