package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.lang.ref.Reference;
import java.util.IdentityHashMap;
import java.util.function.IntToLongFunction;
import java.util.function.LongConsumer;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Allocation;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.AllocationAdmission;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Domain;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.GraphSize;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.IndexCost;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.MaterialAdmission;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Snapshot;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.StagedAdmission;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Surface;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.EpochKey;

/** Solve-local regular routing with the native proposal, index and publication leases. */
final class RegularDrainage extends EvolutionEngine {
    private final RegularGrid grid;
    private final LongConsumer admission;
    private final long transientBytes;

    RegularDrainage(AdaptiveEpochInput input, long material, ErosionState state, EpochDrainage topology,
                    float[] original, RowParallel rows, SolveControl control) {
        var domain = input.domain();
        admission = domain.graphAdmission();
        long census = RegularGrid.censusStart(state, input, rows.threads());
        AllocationAdmission.forward(admission, census, 0L, material, Allocation.REQUIRED);
        grid = new RegularGrid(state, topology, input, control, original, material, rows);
        transientBytes = grid.masks(rows.threads());
        long arena = RegularFlow.Storage.payload(grid);
        long total = grid.payload() + arena + transientBytes + 12288;
        AllocationAdmission.forward(admission, total, grid.payload(), material, Allocation.REQUIRED);
        grid.work = new RegularFlow.Storage(grid);
        // Bind actual resident primitive columns, not an edge capacity over the entire island.
        // The graph counts still bound all possible material donors and index rows.
        int edges = Math.multiplyExact(8, state.activeCount);
        domain.source().graphReady(envelope(grid.capacity, edges, total, material));
        if (Boolean.getBoolean("rtf.fluvial.memoryMetrics")) {
            System.err.println("RTF_ARENA cells=" + grid.cells + " capacity=" + grid.capacity
                + " censusPeak=" + grid.censusPeak + " census=" + grid.payload() + " arena=" + arena
                + " transient=" + transientBytes + " total=" + total);
        }
        resume(new Live(), material);
    }

    private GraphSize envelope(int nodes, int edges, long geometry, long material) {
        int sea = 0, foreign = 0, unowned = 0, partition = 0;
        for (int w = 0; w < grid.pins.words(); w++) {
            if ((w & 255) == 0) grid.control.check();
            for (long pins = grid.pins.word(w); pins != 0; pins &= pins - 1) {
                switch (grid.st.terminal(grid.controlAt(w * Long.SIZE + Long.numberOfTrailingZeros(pins)))) {
                    case SEA -> sea++;
                    case FOREIGN_FIXED -> foreign++;
                    case UNOWNED_FIXED -> unowned++;
                    case AUTHORIZED_PARTITION -> partition++;
                    case NONE -> {}
                }
            }
        }
        int owned = grid.st.activeCount;
        return new GraphSize(grid.domain.bounds(), grid.coverage.owned(), nodes, nodes, nodes, edges,
            CompactAdaptiveGraph.pageSize(nodes), 0L, geometry,
            sea + foreign + unowned + partition, owned, owned, edges / 2, owned, edges, edges,
            sea, foreign, unowned, partition, besideSquares(grid), grid.payload() + grid.work.payload(), material);
    }

    // A material row belongs to a link between two squares of the profile. In the finest layout only the outer nodes of a square
    // have one. A layout with cells of several sizes can have more, and each page of rows is asked for before it is filled.
    static int besideSquares(RegularGrid grid) {
        int square = grid.domain.profile().square(grid.s), count = 0;
        var outer = new boolean[grid.width];
        for (int col = 0; col < grid.width; col++) outer[col] = AdaptiveDrainage.Profile.besideSquare(grid.ox + (long) col * grid.s, grid.s, square);
        for (int row = 0; row < grid.height; row++) {
            boolean all = AdaptiveDrainage.Profile.besideSquare(grid.oz + (long) row * grid.s, grid.s, square);
            for (int col = 0; col < grid.width; col++) {
                if ((all || outer[col]) && grid.st.active(row * grid.st.lattice.width + col)) count++;
            }
        }
        return count;
    }

    @Override boolean staged() { return admission instanceof StagedAdmission stage && stage.stageCoarse(); }

    @Override EpochPlanformCorridor.Workspace corridor(boolean needed, int[] prefix) {
        return needed && admission instanceof StagedAdmission ? new EpochPlanformCorridor.Workspace(prefix, grid.st.regions) : null;
    }

    @Override void begin() { grid.begin(); }
    @Override void abort() { grid.abort(); }
    @Override void commit() { grid.commit(); }

    // One application of routing owns the work columns up to the next handoff.
    // Caller-retained flows (notably T1's E0) get a distinct arena.
    private final class Live {
        private final IdentityHashMap<RegularFlow.Storage, Boolean> seen = new IdentityHashMap<>();
        long total = grid.payload() + transientBytes + 4096L;
        long payload = grid.payload();

        Live(Snapshot... retained) {
            include(grid.work);
            for (Snapshot snapshot : retained)
                if (snapshot instanceof RegularFlow f) include(f.data);
        }

        private void include(RegularFlow.Storage storage) {
            if (seen.put(storage, Boolean.TRUE) != null) return;
            long columns = storage.payload();
            payload += columns;
            total += columns + 8192L;
        }
    }

    private void resume(Live live, long material) {
        if (admission instanceof MaterialAdmission owner) owner.admit(live.total, live.payload, material, true);
    }

    @Override void resumeCoarse(long material, Snapshot base, Snapshot last) {
        resume(new Live(base, last), material);
        settle(base, material);
        settle(last, material);
        Reference.reachabilityFence(base);
        Reference.reachabilityFence(last);
    }

    @Override Snapshot solveBase(EpochKey key, RowParallel rows, long extraMaterial) {
        return route(key, true, rows, extraMaterial, 0L, null, null);
    }

    // Before the first refinement the masks of the transient grant do not exist yet.
    @Override String baseFingerprint(Snapshot base, RowParallel rows, SolveControl control) {
        return base instanceof RegularFlow flow && !grid.refined() ? RegularFlowDigest.of(flow, rows, control, transientBytes)
            : base.fingerprint(control);
    }

    @Override Snapshot solve(EpochKey key, Surface surface, RowParallel rows, long extraMaterial, Snapshot... retained) {
        return route(key, false, rows, extraMaterial, 0L, null, null, retained);
    }

    @Override Snapshot solveTransaction(EpochKey key, Surface surface, RowParallel rows, long extraMaterial,
                                        long atResume, IntToLongFunction untilCommit, EpochPlanformCorridor.Workspace index,
                                        Snapshot... retained) {
        return route(key, false, rows, extraMaterial, atResume, untilCommit, index, retained);
    }

    private RegularFlow route(EpochKey key, boolean base, RowParallel rows, long material, long atResume,
                              IntToLongFunction untilCommit, EpochPlanformCorridor.Workspace index, Snapshot... retained) {
        var prior = new Live(retained);
        boolean pinned = false;
        for (Snapshot snapshot : retained) {
            if (snapshot instanceof RegularFlow f && f.data == grid.work) pinned = true;
        }
        long extra = pinned ? RegularFlow.Storage.payload(grid) + 8192L
            : grid.work.missing() + grid.work.mesh.missingRootBytes(grid.step(key.epoch()));
        AllocationAdmission.forward(admission, prior.total + extra, prior.payload, material, Allocation.REQUIRED);
        if (pinned) grid.work = new RegularFlow.Storage(grid);
        else if (grid.work.pairs.length != 0) {
            // The E0 digest or an earlier observer finished with these saddle rows.
            grid.work.pairs = new long[0];
            grid.work.crests = new float[0];
        }
        var flow = grid.route(key, base, rows);
        var live = new Live(retained);
        if ((untilCommit != null || index != null) && admission instanceof StagedAdmission stage) {
            long increment = untilCommit == null ? Long.MAX_VALUE : untilCommit.applyAsLong(flow.ports().size());
            java.util.function.Consumer<IndexCost> grant = cost -> stage.admitStage(live.total + cost.reserved(),
                live.payload, material + atResume, Allocation.RESUME, increment, cost);
            if (index == null) grant.accept(IndexCost.NONE);
            else index.start(flow.orderedCount(), grant);
        } else {
            resume(live, material);
        }
        flow.publication = new Publication(grid.domain, grid.control, live.total, live.payload, material,
            grid.census.payload());
        Reference.reachabilityFence(retained);
        return flow;
    }

    /** @param material heap bytes that the solver holds beside the input, the settled columns and the graph */
    record Publication(Domain domain, SolveControl control, long total, long payload, long material, long census) {}

    /** The solver holds something else now than when it routed the flow. Whoever still reads the flow asks for memory beside this. */
    static void settle(Snapshot snapshot, long material) {
        if (!(snapshot instanceof RegularFlow flow) || flow.publication == null) return;
        var published = flow.publication;
        flow.publication = new Publication(published.domain, published.control, published.total, published.payload, material, published.census);
    }

    static Domain coverageDomain(RegularFlow flow) { return flow.publication.domain(); }
    static SolveControl coverageControl(RegularFlow flow) { return flow.publication.control(); }

    static void reserveSaddles(RegularFlow flow, int count) {
        var published = flow.publication;
        long bytes = flow.data.saddleBytes(count);
        AllocationAdmission.forward(published.domain.graphAdmission(), published.total + bytes + 128L,
            published.payload, published.material, Allocation.REQUIRED);
    }

    static void resumeSaddles(RegularFlow flow) {
        var published = flow.publication;
        if (published.domain.graphAdmission() instanceof MaterialAdmission owner) {
            long extra = flow.data.saddleBytes(flow.data.pairs.length);
            owner.admit(published.total + extra + 128L, published.payload + extra, published.material, true);
        }
    }

    static void reserveCoverage(RegularFlow flow, long additionalBytes, long additionalPayload) {
        // The solver released its hierarchy. Only the compact layout, flow
        // fields, immutable census and the independent publication survive.
        var published = flow.publication;
        long payload = published.census + flow.data.payload();
        AllocationAdmission.forward(published.domain.graphAdmission(), payload + 12288L + additionalBytes,
            payload + additionalPayload, published.material, Allocation.REQUIRED);
    }
}
