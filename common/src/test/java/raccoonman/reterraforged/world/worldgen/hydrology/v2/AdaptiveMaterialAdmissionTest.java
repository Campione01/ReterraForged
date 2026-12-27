package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.GraphAdmissionFixture;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.PreparationWork;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Bounds;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Coverage;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Crossing;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Leaf;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Sample;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Site;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologyInput.BoundaryMode;

@NativeEvolutionFixture
public class AdaptiveMaterialAdmissionTest {
    // The preparation fixture freezes strata through the vanilla registries.
    @BeforeAll
    static void bootstrapMinecraft() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    private static final int SIDE = 9, NODES = SIDE * SIDE;
    private static final long WIDE_NODES = 3_205L * 2_629;
    private static final Bounds WIDE = new Bounds(0, 0, 51_265, 42_049);
    private static final Bounds SMALL = new Bounds(0, 0, 65, 65);
    // Bytes on this small grid. The state has its own base level and the directories of two empty layers.
    private static final long STATE = 4L * NODES + 2 * 12;
    // Ranks, basins and link history, the kept nodes of two passes, the active nodes of a row, a heap and the sums of the outlets.
    private static final long TOPOLOGY = 10L * NODES + 2 * 24 + 4 * SIDE + 8 * 1_024 + (4 + 8) * FlowRouting.CHUNKS + 8 * 128;
    // The two step columns that no flow borrows, the marks of the transaction, the diffusion, and the lists of the lakes and knobs.
    private static final long STEPS = 8L * NODES + NODES + kernels(NODES);
    private static final long INITIAL = STATE + TOPOLOGY + STEPS;

    /** What the steps hold beside their shared columns when there is no rock and nothing has grown a list. */
    private static long kernels(int nodes) { return 4L * nodes + 4 * 4_096 + 8 * 4_096 + 3 * 4_096; }

    private record Call(long graph, long resident, long material, boolean resume) {}

    private static final class RecordingSource implements AdaptiveDrainage.Source, AdaptiveDrainage.MaterialAdmission {
        final List<Call> calls = new ArrayList<>();
        boolean stopAtFirst;

        @Override public void admit(long graph, long resident, long material, boolean resume) {
            calls.add(new Call(graph, resident, material, resume));
            if (stopAtFirst) throw new FirstAdmission();
        }

        @Override public Coverage coverage(Bounds box) { return new Coverage(0, box.area(), 0, 0); }
        @Override public Site exactSample(int x, int z) {
            return new Site(x, z, new Sample(0, 0), AdaptiveDrainage.Kind.SEA, Round6Contracts.Terminal.SEA, 0);
        }
        @Override public Crossing crossing(Leaf from, Leaf to) { return null; }
    }

    private static HydrologyInput input(Bounds bounds, BoundaryMode mode, boolean rock, boolean band,
                                        RecordingSource source) {
        var domain = new AdaptiveDrainage.Domain(bounds, new AdaptiveDrainage.Profile(256, 64, 8), source, 65536, source);
        var adaptive = new AdaptiveEpochInput("admission", domain, (state, topology) -> leaf -> leaf.site().base(), null, 16);
        var parameters = ErosionParameters.builder().set("epochFlow", "true").set("steps", "15")
            .set("strength", "0").set("diffusion", "0").set("sediment", "false").set("alluviumMax", "0")
            .set("captureBudget", "0").set("hillslopeRhoMax", rock ? "0.85" : "0").build();
        float[] base = new float[NODES], driver = new float[NODES];
        byte[] kind = new byte[NODES], owned = new byte[NODES];
        Arrays.fill(driver, 1f);
        int center = NODES / 2;
        kind[center] = HydrologyInput.LAND;
        owned[center] = 1;
        base[center] = 1;
        if (band) kind[0] = HydrologyInput.UNOWNED_LAND;
        return new HydrologyInput(0, 0, 8, SIDE, SIDE, 0, base, kind, owned, driver, driver, parameters,
            new ChannelNetwork.Parameters(), new ReadParameters(), SolveControl.NONE, null, mode).withAdaptiveEpoch(adaptive);
    }

    private static final class FirstAdmission extends RuntimeException {}

    private static long callerBytes(Bounds bounds, BoundaryMode mode, boolean rock, boolean band) {
        var source = new RecordingSource();
        // Stop before sampling the full frame. Only the first reservation needs its actual bounds.
        source.stopAtFirst = true;
        var in = input(bounds, mode, rock, band, source);
        assertThrows(FirstAdmission.class, () -> HydrologySolver.solveForPreparation(in));
        return source.calls.getFirst().material() - INITIAL;
    }

    @Test
    void everyFrameCountsWhatItsCallerKeepsForThePack() {
        long set = Long.BYTES, bitPerNode = 2 * Long.BYTES;
        // The packed rock, and as floats the cliff share and the critical slopes that the diffusion makes of it.
        long rock = (1L + 4 + 4) * NODES;
        for (var bounds : List.of(SMALL, WIDE)) {
            // A cut copies the kinds and marks the cut nodes. An owned divide has empty sets for cut, foreign, edge and all of them.
            assertEquals(NODES + set, callerBytes(bounds, BoundaryMode.LEGACY_CUT, false, false));
            assertEquals(4 * set, callerBytes(bounds, BoundaryMode.OWNED_DIVIDE, false, false));
            assertEquals(4 * set + rock, callerBytes(bounds, BoundaryMode.OWNED_DIVIDE, true, false));
            assertEquals(4 * set + bitPerNode, callerBytes(bounds, BoundaryMode.OWNED_DIVIDE, false, true));
            assertEquals(4 * set + bitPerNode + rock, callerBytes(bounds, BoundaryMode.OWNED_DIVIDE, true, true));
        }
    }

    @Test
    void masksStayResidentAcrossGraphCallsButRollbackStorageEndsBeforeBeltRouting() {
        var source = new RecordingSource();
        var in = input(SMALL, BoundaryMode.OWNED_DIVIDE, false, true, source);
        // Inject the wide mask payload at the solver boundary without allocating a continent.
        solveThroughBelt(in, 5L * WIDE_NODES);

        // The band outlets of a direct caller have a byte a node.
        long solver = INITIAL + NODES;
        // One outlet uses one traversal chunk and one pending stack. No lakes, sediment or datum changes.
        long stack = 1_152L + 2 * 1_072;
        // The saved z and the two bitmap words of the empty lastDrop and lake id backups.
        long rollback = (long) NODES * Float.BYTES + 4L * Long.BYTES;
        // Only the pack columns that the belt topology has not borrowed count beside it.
        long packing = (2L * Float.BYTES + 2L * Integer.BYTES + Byte.BYTES) * NODES - borrowedRanks(NODES);
        int cursor = checkStage(source.calls, 0, "construction", solver);
        cursor = checkStage(source.calls, cursor, "base", solver);
        cursor = checkStage(source.calls, cursor, "bootstrap", solver + stack);
        for (int epoch = 1; epoch <= in.erosion.steps; epoch++) {
            cursor = checkStage(source.calls, cursor, "epoch " + epoch, solver + stack + rollback);
        }
        cursor = checkStage(source.calls, cursor, "belt", solver - STEPS + packing + stack);
        assertEquals(source.calls.size(), cursor);
    }

    // With a river table the belt uses the pack's stream lookup for ranks, so the two owners share one int column.
    private static long borrowedRanks(int nodes) {
        return RiverPieces.table() ? (long) Integer.BYTES * nodes : 0;
    }

    /** Exercise a sparse-to-dense proposal without a continent-sized lattice. */
    public static long denseProposalGrowth(int side) {
        var lattice = new Lattice(side, side, 8);
        int n = lattice.size;
        float[] driver = new float[n];
        var state = new ErosionState(lattice, new float[n], new byte[n], driver, driver, 0);
        state.lakeBedFill = new SparseColumn(n, 0f);
        state.seaFill = new SparseColumn(n, 0f);
        state.minElevation = new SparseColumn(n, Float.NEGATIVE_INFINITY);
        state.floorRecord = new FloorRecord(n, 30);
        var bank = new EpochTransaction(state, new EpochDrainage(state, new FlowRouting(lattice)),
            ErosionParameters.builder().build(), SolveControl.NONE, null);
        bank.begin(new Round6Contracts.EpochKey("dense", 30, 1), new SedimentTransport.Report(), false);
        long initial = bank.retainedRollbackBytes();
        for (int i = 0; i < n; i++) {
            state.lakeBedFill.set(i, 1f);
            state.seaFill.set(i, 1f);
            state.minElevation.set(i, 1f);
            state.floorRecord.put(i, 1f, i, 1);
        }
        bank.commit();
        bank.begin(new Round6Contracts.EpochKey("dense", 30, 2), new SedimentTransport.Report(), false);
        return bank.retainedRollbackBytes() - initial;
    }

    /** Run the same small material fixture through the real post-belt topology replacement. */
    public static void solveThroughBelt(HydrologyInput in, long maskBytes) {
        var state = new ErosionState(new Lattice(SIDE, SIDE, 8), in.baseElevation.clone(), in.owned,
            in.erodibility, in.rain, 0);
        state.bandBase = new boolean[NODES];
        state.bandBase[0] = true;
        state.configureEpoch(in, in.nodeKind);
        var result = ErosionSolver.run(state, in.erosion, null, in.control, null, false, 0, in.adaptiveEpoch,
            null, false, maskBytes);
        ErosionSolver.routeAfterBelt(result, in.erosion, in, false);
    }

    /** Two owned leaves drain east, then south to the same outlet as the material grid. */
    private static final class Bend implements AdaptiveDrainage.Source, FineCorridor.Field {
        private static final int OUTLET = 10 * 19 + 9;

        @Override public Coverage coverage(Bounds box) {
            long sea = (long) (box.x1() - box.x0()) * Math.max(0, box.z1() - 128);
            return new Coverage(box.area() - sea, sea, 0, 0);
        }

        @Override public Site exactSample(int x, int z) {
            if (z == 128) return new Site(x, z, new Sample(0, 0), AdaptiveDrainage.Kind.SEA, Round6Contracts.Terminal.SEA, OUTLET);
            return new Site(x, z, new Sample((float) ground(x, z), 1), AdaptiveDrainage.Kind.OWNED,
                Round6Contracts.Terminal.NONE, Round6Contracts.NO_KEY);
        }

        @Override public Crossing crossing(Leaf from, Leaf to) {
            if (to.bounds().x0() != 0) return null;
            if (from.bounds().x0() == 0) return new Crossing(31, 127, 31, 128, 5, true);
            return to.bounds().z0() == 0 ? new Crossing(-1, 63, 0, 63, 5, true) : null;
        }

        @Override public double ground(double x, double z) {
            // The 8-block stations between (-33,63) and (31,63) pass through two necks at
            // z=57 and a raised bend at z=69,71,69. Its old bed remains below both banks.
            double d = Math.abs(x + 1);
            return Math.min(5, Math.abs(z - (d <= 8 ? 71 - d / 4 : 57)));
        }

        @Override public boolean legal(long basin, double ax, double az, double aw, double bx, double bz, double bw) {
            return basin == OUTLET;
        }

        @Override public double ownedArea(int from, double first, double last) { return 64 * 128 * (last - first); }
    }

    @Test
    void sourceSlotsCoverTheActiveRangeWithoutAllocatingPerSegment() {
        int active = 33_554_432;
        long heads = 32L + 4 * 1_048_576;
        long references = 32L + 8L * active;
        long extra = 32L + 4L * (active - 1_048_576);
        var window = new EpochPlanformCorridor.Workspace(new int[1_048_576]);
        var calls = new ArrayList<AdaptiveDrainage.IndexCost>();
        window.start(active, calls::add);
        assertEquals(List.of(new AdaptiveDrainage.IndexCost(2048 + heads + references + extra, 0)), calls);
        assertEquals(2048 + heads + references + 32 + 4L * active, EpochPlanformCorridor.Workspace.bytes(active, 0));
    }

    @Test
    void realIndexReleasesTheSavedBaselineAndAllowsTheNextCheckpointBeforeCollection() {
        var domain = new AdaptiveDrainage.Domain(new Bounds(-64, 0, 64, 129),
            new AdaptiveDrainage.Profile(128, 32, 8), new Bend(), 4);
        var drainage = new AdaptiveDrainage(domain, SolveControl.NONE);
        var key = new Round6Contracts.EpochKey("bend", 15, 0);
        var flow = drainage.solveBase(key);
        try (var fixture = GraphAdmissionFixture.idleEpoch()) {
            var control = fixture.materialControl(new PreparationWork() {
                @Override public boolean cancelled() { return false; }
                @Override public int threadPriority() { return Thread.NORM_PRIORITY; }
                @Override public int checkpoint(boolean await) {
                    return fixture.reservations.underPressureFor(Thread.currentThread()) ? 0 : 1;
                }
            });
            var window = new EpochPlanformCorridor.Workspace(new int[1]);
            int[] attempts = {0};
            java.util.function.Consumer<AdaptiveDrainage.IndexCost> admit = charge -> {
                long available = charge.reserved();
                if (++attempts[0] == 2) available--;
                try {
                    fixture.corridorWindow(charge.reserved(), charge.residentTail(), available);
                } catch (java.io.IOException failure) {
                    throw new AssertionError(failure);
                }
            };
            window.start(flow.orderedCount(), admit);
            var index = new EpochPlanformCorridor.Index(flow, 0, control, window);
            var previous = fixture.retainedColumns();
            assertTrue(previous.getAsBoolean());
            double[] zero = {0, 0};
            var reach = new Planform.EpochReach(1, 1, new double[]{0, 64 * 260}, zero, zero, zero, new double[]{1, 1},
                zero, zero, new long[]{1, 2});
            // Crossing the old 256-cell growth boundary no longer needs a new grant.
            for (int i = 0; i < 3; i++) index.put(1, reach);
            assertEquals(1, attempts[0]);
            var next = new EpochPlanformCorridor.Workspace(null);
            var refusal = assertThrows(RuntimeException.class, () -> next.start(flow.orderedCount(), admit));
            assertEquals("HeapRefusal", refusal.getClass().getSimpleName());
            assertTrue(previous.getAsBoolean());
            next.start(flow.orderedCount(), admit);
            assertEquals(3, attempts[0]);
            assertTrue(!previous.getAsBoolean());
            new EpochPlanformCorridor.Index(flow, 0, control, next);
            var current = fixture.retainedColumns();
            assertTrue(current.getAsBoolean());
            control.liveIndex(null);
            assertTrue(!current.getAsBoolean());
            fixture.pendingWithoutRetiredIndex();
            assertTrue(fixture.reservations.underPressure());
            control.check();
            assertEquals(1, fixture.collector.collections());
            assertEquals(flow.fingerprint(SolveControl.NONE), drainage.solveBase(key).fingerprint(SolveControl.NONE));
        }
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({"false,false", "true,false", "true,true"})
    void relictDepositResolvesWithOneMaskCreditInTheOpenTransaction(boolean indexed, boolean wide) {
        boolean staged = indexed && !wide;
        var grid = new Lattice(19, 11, 4);
        int n = grid.size;
        float[] base = new float[n], driver = new float[n];
        byte[] land = new byte[n];
        Arrays.fill(driver, 1f);
        for (int i = 0; i < n; i++) {
            if (grid.onBorder(i)) continue;
            land[i] = 1;
            base[i] = (10 - i / 19) / 8f + Math.abs(i % 19 - 9) / 16f;
        }
        var state = new ErosionState(grid, base, land, driver, driver, 0);
        for (int i = 0; i < n; i++) if (grid.onBorder(i) && i != Bend.OUTLET) state.makeWall(i);
        state.epochOriginX = -37;
        state.epochOriginZ = 47;
        state.epochDrivers = new Round6Contracts.DriverFields() {
            @Override public float erodibility(int node) { return 1; }
            @Override public float runoff(int node) { return 1; }
            @Override public float bankResistance(int node) { return 0; }
            @Override public float sedimentSupply(int node) { return 1; }
            @Override public Round6Contracts.ReliefHistory baseLevelHistory() {
                return new Round6Contracts.ReliefHistory(0.5, 1, false);
            }
            @Override public double upliftRate() { return 0; }
            @Override public double climatePulse() { return 0; }
        };
        // Start with cover and a single mobile parcel beside the former course at (-1,71).
        // Leave transport off so the history pass can spend that parcel after the cutoff.
        state.alluvium = new float[n];
        Arrays.fill(state.alluvium, 0.5f);
        state.supply = new SparseColumn(n, 0f);
        int donor = 7 * grid.width + 9;
        state.flags[donor] |= NodeFlags.FLOODPLAIN;
        state.supply.set(donor, 1f / 64);
        var parameters = ErosionParameters.builder().set("epochFlow", "true").set("steps", "15")
            .set("upliftFactor", "0.5").set("upliftSteps", "1").set("areaChannel", "1")
            .set("strength", "0").set("diffusion", "0").set("sediment", "false").set("alluviumMax", "0")
            .set("captureBudget", "1").set("hillslopeRhoMax", "0").build();
        var plan = new Planform.Parameters();
        plan.migration = 1;
        plan.rate = 0;
        plan.neckGap = 43;
        plan.neckArcRatio = 1.1;
        plan.relictMinWidths = 1;
        var bend = new Bend();
        var recorder = new RecordingSource();
        var charges = new ArrayList<Long>();
        var handbacks = new ArrayList<Long>();
        AdaptiveDrainage.StagedAdmission ordinary = new AdaptiveDrainage.StagedAdmission() {
            @Override public boolean stageCoarse() { return !wide; }
            @Override public void admitStage(long total, long resident, long material, AdaptiveDrainage.Allocation allocation,
                                             long increment, AdaptiveDrainage.IndexCost indexCost) {
                if (allocation == AdaptiveDrainage.Allocation.RESUME) handbacks.add(increment);
                if (indexCost.reserved() > 0) charges.add(indexCost.reserved());
                recorder.admit(total, resident, material, allocation == AdaptiveDrainage.Allocation.RESUME);
            }
        };
        var domain = new AdaptiveDrainage.Domain(new Bounds(-64, 0, 64, 129),
            new AdaptiveDrainage.Profile(128, 32, 8), bend, 4, indexed ? ordinary : recorder);
        var reach = new FineCorridor.Reach(0, 0, 1, 6, 6, 8, 8, 0, 2, 0);
        var secondEpoch = new ArrayList<Integer>();
        var pinned = new ArrayList<Long>();
        var solver = new ArrayList<Long>();
        var material = new long[1];
        var adaptive = new AdaptiveEpochInput("bend", domain, (st, topology) -> {
            if (topology.key().epoch() == 2) {
                secondEpoch.add(recorder.calls.size());
                pinned.add(material[0]);
                solver.add(solverColumns(st, topology));
            }
            return leaf -> leaf.site().base();
        }, (flow, st) -> List.of(new AdaptiveEpochInput.Candidate(reach, bend, 8, 1, 1)), 16);
        class IndexObserver implements SolveControl, AdaptiveMaterialRouting.Lease {
            int[] held;
            int openings;
            @Override public void allocated(long bytes) { material[0] += bytes; }
            @Override public void retire(long bytes) { material[0] -= bytes; }
            @Override public void liveWorkspace(int[] column, Object... others) {
                if (column != null && others.length == 2) {
                    assertEquals(indexed ? 0 : 4, ((int[]) others[0]).length);
                    assertEquals(4, ((Object[]) others[1]).length);
                    if (held == null) openings++;
                    held = column;
                } else if (column == null) held = null;
            }
            @Override public boolean cancelled() { return false; }
            @Override public void progress(String stage, double fraction) {
                assertTrue(held == null, "corridor index survived validation");
            }
        }
        var observer = new IndexObserver();
        var result = ErosionSolver.run(state, parameters, null, observer, null, false, 0, adaptive,
            plan, false, staged ? 0 : 5L * WIDE_NODES);

        assertTrue(observer.openings > parameters.steps, "both advance and rebind must notify");
        assertTrue((double) result.stepReport.get(1).get("relictCubicBlocks") > 0, () -> result.stepReport.get(1).toString());
        assertEquals(2, secondEpoch.size());
        if (indexed) {
            assertEquals(observer.openings, charges.size());
            long firstGrant = 2048L + 96 + 64;
            assertEquals(firstGrant, charges.getLast());
            var network = new ChannelNetwork.Parameters();
            network.planform = plan;
            var in = new HydrologyInput(-37, 47, 4, 19, 11, 0, base, new byte[n], land, driver, driver,
                parameters, network, new ReadParameters(), SolveControl.NONE, null).withAdaptiveEpoch(adaptive);
            ErosionSolver.routeAfterBelt(result, parameters, in, false);
            assertEquals(firstGrant + 48, charges.getLast(), "belt must admit four new slots and a header");
            if (wide) assertTrue(handbacks.subList(0, handbacks.size() - 1).stream().allMatch(i -> i == Long.MAX_VALUE));
            assertTrue(handbacks.getLast() < Long.MAX_VALUE, "the belt validation is charged on both frame widths");
            // The write mask retains the original basins. Rebinding needs ranks and a short link history per node.
            long oldBasins = AdaptiveLeaves.arrayBytes((long) Integer.BYTES * n);
            long routing = (long) (Integer.BYTES + Short.BYTES) * n - borrowedRanks(n);
            assertEquals(ErosionSolver.networkMaterial(result) + routing + oldBasins, recorder.calls.getLast().material());
        }
        // One outlet chunk.
        long stack = 2_432L + 2 * 1_072;
        // Saved z, the alluvium and supply pages, two bitmap words for each of the four backups and one bit per node of the
        // touched mask. z0 follows from the original terrain. The sparse and floor rollback pages are still empty here.
        long rollback = 3L * n * Float.BYTES + 4L * 2 * Long.BYTES + (long) Long.BYTES * Math.ceilDiv(n, 64);
        // The transaction and the uplift mark a byte a node each.
        long marks = 2L * n;
        assertEquals(pinned.getFirst(), pinned.getLast());
        assertEquals(solver.getFirst(), solver.getLast());
        long transaction = solver.getFirst() + kernels(n) + marks + stack + rollback + pinned.getFirst();
        if (!staged) {
            for (int start : secondEpoch) checkStage(recorder.calls, start, "relict deposit", transaction);
            return;
        }
        for (int start : secondEpoch) {
            var calls = recorder.calls.subList(start, recorder.calls.size());
            var handback = calls.stream().filter(Call::resume).findFirst().orElseThrow();
            // The first budget request is the hierarchy plus the 4096-byte empty flow.
            // This bend always has the same four leaves and outlet, including on rebind.
            long hierarchy = calls.getFirst().graph() - 4096;
            long index = 2048L + 96 + 64; // All four links fit the existing lake bank.
            assertEquals(hierarchy + result.adaptiveFlow.retainedFlowBytes() + index, handback.graph());
            assertEquals(transaction, calls.getFirst().material());
            assertEquals(transaction, handback.material());
        }
    }

    /** What the state and the topology of an epoch hold beside the input, the settled columns and the graph. */
    private static long solverColumns(ErosionState state, Round6Contracts.Topology topology) {
        var routing = (FlowRouting) HeldArrays.field(topology, "flow");
        var columns = state.epochColumns;
        var held = new HeldArrays(state.kRock, state.rain, state.z, state.flags, routing.receiver, routing.area, routing.stack, routing.direction)
            .from(state, topology);
        return held.bytes() - (new HeldArrays().from(columns).bytes() - columns.heldBytes(state.regions));
    }

    private static int checkStage(List<Call> calls, int start, String stage, long otherMaterial) {
        long masks = (4L + 1) * WIDE_NODES; // four packing masks and bandBase
        for (int i = start; i < calls.size(); i++) {
            var call = calls.get(i);
            if (call.resume()) {
                assertTrue(i > start, stage + " must reserve before resuming");
                // Restore 365 bytes/node, with the input and the settled columns already resident.
                long full = (365L - SolverColumns.INPUT - SolverColumns.SETTLED) * WIDE_NODES + call.graph() - call.resident() - otherMaterial;
                long available = full - (16L << 20);
                long pending = full - (call.material() - otherMaterial);
                assertTrue(pending <= available, stage + " refused at the 16 MiB boundary");
                for (var entry : calls.subList(start, i + 1)) {
                    assertEquals(otherMaterial + masks, entry.material(), stage + " resume=" + entry.resume());
                }
                return i + 1;
            }
        }
        throw new AssertionError("missing resume for " + stage);
    }
}
