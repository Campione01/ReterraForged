package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Bounds;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Coverage;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Crossing;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Kind;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Leaf;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Sample;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Site;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.Terminal;

@NativeEvolutionFixture
public class AdaptiveFlowStorageTest {
    private static final int WEST = -128, NORTH = -4, LAST = 96;
    private static final long LEFT = (1L << 56) + 17, RIGHT = (1L << 56) + 3;

    @Test
    void repeatedPassesShareStorageButNotMembershipAcrossGapsAndWordBoundaries() {
        int edges = 8192;
        var budget = new AdaptiveFlowStorage.Budget(bytes -> {});
        var changes = new AdaptiveFlowStorage.Changes(edges, true);
        long before = budget.bytes();
        for (int i = 0; i < edges; i++) {
            if (i % 64 != 3) changes.append(i, i % 64 == 5 ? Integer.MIN_VALUE : 0, budget);
        }
        for (int i = 0; i < edges; i++) {
            assertEquals(i % 64 == 3 ? 123 : i % 64 == 5 ? Integer.MIN_VALUE : 0, changes.get(i, 123));
        }
        // Three raw runs per word fit a single row page. Two masks plus the rank directory remain live.
        assertEquals(20L * (edges / 64) + 4096 * 4, budget.payload());
        changes.release(budget);
        assertEquals(0, budget.payload());
        assertEquals(before, budget.bytes());
    }

    @Test
    void validationTracksPortCountAndTheLastFloodHeapCopy() {
        int nodes = 65_537;
        long stack = FlowRouting.stackGrowthBytes(nodes);
        long validation = 262_192L + 5L * 8_240;
        long pit = 65_584L + 262_192L + 2L * 524_320 + 262_176L;
        // Per projection: the page directory and one page, then the donor index of 1,025 words with the rows of that page.
        long projection = 2_096L + 22_560 + 32 + 12_336 + 1_056;
        long material = 2 * projection + 128 + 960;
        assertEquals(stack + validation + material, ErosionSolver.validationIncrement(nodes, 11, false));
        assertEquals(stack + pit + material, ErosionSolver.validationIncrement(nodes, 11, true));
    }

    @Test
    void wideEpochAccountsForSavedLayersWithoutCountingTheLiveOriginalsAgain() {
        var lattice = new Lattice(9, 9, 8);
        int nodes = lattice.size;
        float[] driver = new float[nodes];
        var state = new ErosionState(lattice, new float[nodes], new byte[nodes], driver, driver, 0);
        var topology = new EpochDrainage(state, new FlowRouting(lattice));
        var transaction = new EpochTransaction(state, topology, ErosionParameters.builder().build(), SolveControl.NONE, null);
        // Rollback pages are allocated on demand.
        assertEquals(0, transaction.retainedRollbackBytes());
        state.lastDrop.set(1, 1);
        transaction.begin(new Round6Contracts.EpochKey("wide", 30, 5), new SedimentTransport.Report(), true);
        // Two bitmap words and one short page hold the nonzero lastDrop block. The lake ids are all empty.
        long lastDrop = 2L * Long.BYTES + (long) Float.BYTES * nodes;
        long lakeIds = 2L * Long.BYTES;
        assertEquals(2L * Float.BYTES * nodes + lastDrop + lakeIds, transaction.retainedRollbackBytes());
        transaction.rollback();
    }

    @Test
    void materialCreditsOnlyTheAllocatedRoutingAndSedimentBuffers() {
        var lattice = new Lattice(9, 9, 8.0);
        int size = lattice.size;
        float[] driver = new float[size];
        var state = new ErosionState(lattice, new float[size], new byte[size], driver, driver, 0);
        state.supply = new SparseColumn(size, 0f);
        state.lakesChanged = false;
        var flow = new FlowRouting(lattice);
        var transport = new SedimentTransport(lattice);
        var parameters = ErosionParameters.builder().build();
        state.epochColumns = new EpochColumns(size, false);
        var work = new EpochWork();
        work.lakes = new LakeEvolution(lattice, state.epochColumns);
        work.sediment = transport;
        var topology = new EpochDrainage(state, flow);
        var ledger = new EpochLedger(state, topology, flow, work,
            new EpochTransaction(state, topology, parameters, SolveControl.NONE, null), null, 0);
        long common = ledger.columns();
        long initial = flow.retainedStackScratchBytes();
        assertEquals(0, initial);
        long shoals = transport.retainedTransportScratchBytes();
        assertEquals(256L * Integer.BYTES, shoals);
        java.util.Arrays.fill(flow.receiver, -1);
        flow.receiver[2 * lattice.width + 3] = 2 * lattice.width + 2;
        FlowLinks.directions(flow, lattice);
        try (var one = new RowParallel(1); var two = new RowParallel(2)) {
            flow.buildStack(state, one);
            long serial = initial + 1_152L + 2 * 1_072; // directory and counts plus two linked pages
            assertEquals(serial, flow.retainedStackScratchBytes());
            flow.buildStack(state, two);
            long routing = serial; // parallel bands reuse the output stack
            assertEquals(routing, flow.retainedStackScratchBytes());
            assertEquals(common + routing, ledger.besideGraph());
            long beforeTransport = state.heldBytes();
            transport.apply(state, flow, parameters, new SedimentTransport.Report(), two);
            long layers = state.heldBytes() - beforeTransport;
            long loads = 2L * Float.BYTES * size; // what moves and what lakes hold
            assertEquals(loads + shoals, transport.retainedTransportScratchBytes());
            assertEquals(common + layers + loads, ledger.columns());
            state.seaFill = new SparseColumn(size, 0f);
            assertEquals(common + layers + loads + state.seaFill.retainedBytes(), ledger.columns());
            transport.apply(state, flow, parameters, new SedimentTransport.Report(), two);
            layers = state.heldBytes() - beforeTransport;
            long marks = 3L * Long.BYTES * Math.ceilDiv(size, Long.SIZE);
            assertEquals(loads + shoals + marks, transport.retainedTransportScratchBytes());
            assertEquals(common + layers + routing + loads + marks, ledger.besideGraph());
            flow.releaseStackScratch();
            assertEquals(0, flow.retainedStackScratchBytes());
            assertEquals(2, flow.stackSize);
            assertEquals(2 * lattice.width + 3, flow.stack[1]);
        }
    }

    @Test
    void rootBandsCompactInIndexOrderAcrossOverlappingRanges() {
        var lattice = new Lattice(257, 65, 8);
        var routing = new FlowRouting(lattice);
        int n = lattice.size;
        var z = new float[n];
        var state = new ErosionState(lattice, z, new byte[n], z, z, 0);
        java.util.Arrays.fill(routing.receiver, -1);
        int[] expected = new int[n];
        int count = 0;
        for (int row = 1; row < lattice.height - 1; row++) {
            for (int x = 1; x < lattice.width - 2; x += 2) {
                int root = row * lattice.width + x;
                routing.receiver[root + 1] = root;
                expected[count++] = root;
                expected[count++] = root + 1;
            }
        }
        FlowLinks.directions(routing, lattice);
        try (var four = new RowParallel(4); var one = new RowParallel(1)) {
            for (var rows : java.util.List.of(four, one)) {
                routing.buildStack(state, rows);
                assertEquals(count, routing.stackSize);
                for (int i = 0; i < count; i++) assertEquals(expected[i], routing.stack[i]);
            }
        }
    }

    @Test
    void overlappingRootBandShiftsLeftWithoutClobberingUnreadOutlets() {
        var lattice = new Lattice(16, 16, 1);
        var routing = new FlowRouting(lattice);
        var ground = new float[lattice.size];
        var land = new byte[lattice.size];
        var driver = new float[lattice.size];
        java.util.Arrays.fill(routing.receiver, -1);
        // Four slots per band. Roots 1..3 leave one hole, so roots 4..7 move from [4,8) to [3,7).
        for (int root = 1; root <= 7; root++) {
            int donor = root + lattice.width;
            land[donor] = 1;
            driver[donor] = 1;
            routing.receiver[donor] = root;
        }
        FlowLinks.directions(routing, lattice);
        var state = new ErosionState(lattice, ground, land, driver, driver, 0);
        try (var workers = new RowParallel(2)) {
            routing.buildStack(state, workers);
        }
        assertEquals(7, routing.outletCount);
        assertArrayEquals(new int[]{1, 17, 2, 18, 3, 19, 4, 20, 5, 21, 6, 22, 7, 23},
            java.util.Arrays.copyOf(routing.stack, routing.stackSize));
    }

    @Test
    void preparationKeepsTheFinalFlowAndFingerprintWhileDetailedKeepsBothSnapshots() {
        var handbacks = new java.util.ArrayList<Long>();
        AdaptiveDrainage.MaterialAdmission admission = (bytes, resident, material, resume) -> {
            if (resume) handbacks.add(bytes);
        };
        var bounds = new Bounds(WEST, NORTH, WEST + 4 * (LAST + 1), NORTH + 4);
        var domain = new AdaptiveDrainage.Domain(bounds, new AdaptiveDrainage.Profile(128, 32, 4), new Ridge(), 256, admission);
        var surface = ridgeSurface();
        var adaptive = new AdaptiveEpochInput("ridge", domain, (state, topology) -> surface, null, 16);
        int width = 9, size = width * width;
        float[] base = new float[size], rain = new float[size];
        byte[] kind = new byte[size], owned = new byte[size];
        java.util.Arrays.fill(rain, 1f);
        for (int z = 1; z < width - 1; z++) {
            for (int x = 1; x < width - 1; x++) {
                int i = z * width + x;
                kind[i] = HydrologyInput.LAND;
                owned[i] = 1;
                base[i] = 10f + x;
            }
        }
        var p = ErosionParameters.builder().set("epochFlow", "true").set("steps", "15")
            .set("strength", "0").set("diffusion", "0").set("threads", "1").build();
        var input = new HydrologyInput(0, 0, 8, width, width, 0, base, kind, owned, rain, rain,
            p, new ChannelNetwork.Parameters(), new ReadParameters(), SolveControl.NONE).withAdaptiveEpoch(adaptive);
        var detailed = HydrologySolver.solveDetailed(input, false);
        var detailedBytes = java.util.List.copyOf(handbacks);
        handbacks.clear();
        var prepared = HydrologySolver.solveForPreparation(input);
        assertNotNull(detailed.solve.adaptiveBaseFlow);
        assertNull(prepared.solve.adaptiveBaseFlow);
        assertNotNull(prepared.solve.pits);
        assertEquals(detailed.solve.adaptiveBaseFlow.fingerprint(SolveControl.NONE),
            prepared.result.statistics.get("bootstrapFlowFingerprint"));
        assertEquals(p.steps, prepared.solve.adaptiveFlow.key().epoch());
        assertEquals(detailed.solve.adaptiveFlow.fingerprint(SolveControl.NONE), prepared.solve.adaptiveFlow.fingerprint(SolveControl.NONE));
        assertEquals(detailed.result.contentHash, prepared.result.contentHash);
        assertEquals(3 + p.steps, handbacks.size()); // geometry, base, bootstrap working, one working flow per epoch
        assertEquals(handbacks.size(), detailedBytes.size());
        for (int i = 2; i < handbacks.size(); i++) {
            assertEquals(detailed.solve.adaptiveBaseFlow.retainedFlowBytes(), detailedBytes.get(i) - handbacks.get(i));
            assertEquals(handbacks.get(2), handbacks.get(i), "the previous working flow was retained");
        }
        var forPublication = HydrologySolver.solveForPublication(input);
        assertNull(forPublication.solve.adaptiveFlow);
        assertNotNull(forPublication.solve.routing);
        assertEquals(prepared.result.contentHash, forPublication.result.contentHash);
    }

    @Test
    void pairedSlopesKeepPackedRockAndReleaseOpeningCoverBeforePublication() {
        int width = 9, n = width * width, center = n / 2;
        var base = new float[n];
        var driver = new float[n];
        var kinds = new byte[n];
        var owned = new byte[n];
        java.util.Arrays.fill(driver, 1f);
        base[center] = 1f;
        kinds[center] = HydrologyInput.LAND;
        owned[center] = 1;
        var p = ErosionParameters.builder().set("epochFlow", "true").set("steps", "15").set("threads", "1")
            .set("sediment", "true").set("upliftFactor", "0.5").set("upliftSteps", "1")
            .set("strength", "0").set("diffusion", "0").set("captureBudget", "0").build();
        // Hard, dry rock on a gentle slope has a full 255/255 cliff share.
        var mask = new java.util.BitSet();
        mask.set(0, 4);
        var controls = new Drivers.Controls(0, 0, 2, 2, new int[]{13, 13, 13, 13},
            new float[]{-0.7f, -0.7f, -0.7f, -0.7f}, mask);
        var bounds = new Bounds(WEST, NORTH, WEST + 4 * (LAST + 1), NORTH + 4);
        var domain = new AdaptiveDrainage.Domain(bounds, new AdaptiveDrainage.Profile(128, 32, 4), new Ridge(), 256);
        var surface = ridgeSurface();
        var atPack = new java.util.ArrayList<Long>();
        var atFinish = new java.util.ArrayList<Long>();
        var solving = new ErosionState[1];
        var control = new SolveControl() {
            @Override public boolean cancelled() { return false; }
            @Override public void progress(String stage, double fraction) {
                if (!stage.equals("stored form") || fraction != 1.0) return;
                assertTrue(solving[0].openingNativeCover[center] > 0f);
                atPack.add(ErosionSolver.publicationMaterial(solving[0]));
            }
        };
        AdaptiveEpochInput.EpochSurface watched = (state, topology) -> {
            solving[0] = state;
            return surface;
        };
        var adaptive = new AdaptiveEpochInput("ridge", domain, watched, null, 16,
            (form, state, solve) -> {
                int offset = (width / 2 + StoredForm.APRON_LO) * (StoredForm.EDGE + 1);
                assertEquals(255, Byte.toUnsignedInt(form.tiles[0].rock[offset]));
                atFinish.add(ErosionSolver.publicationMaterial(state));
                if (atFinish.size() == 1) {
                    assertEquals(1f, state.cliff[center]);
                    assertNotNull(state.openingNativeCover);
                } else {
                    assertNull(state.cliff);
                    assertNull(state.openingNativeCover);
                }
                return BlockFacts.EMPTY;
            });
        var input = new HydrologyInput(0, 0, 8, width, width, 0, base, kinds, owned, driver, driver, p,
            new ChannelNetwork.Parameters(), new ReadParameters(), control, null, HydrologyInput.BoundaryMode.OWNED_DIVIDE)
            .withDriverControls(new HydrologyInput.DriverControlSource(controls, "a".repeat(64))).withAdaptiveEpoch(adaptive);
        var detailed = HydrologySolver.solveDetailed(input, false);
        var published = HydrologySolver.solveForPublication(input);
        // Only detailed keeps the cliff, the empty last-drop and driver supply layers, and the unleased channel starts
        // through both callbacks. Publication drops the starts after packing, then the opening cover, three empty layers
        // and driver cohesion after the last heritage consumers finish.
        long empty = new SparseColumn(n, 0f).retainedBytes();
        var cohesion = new SparseColumn(n, 0f);
        cohesion.set(center, 1f);
        long starts = RiverPieces.STARTS.on() ? detailed.state.starts.heldBytes(detailed.state.regions) : 0L;
        assertEquals(4L * n + 2 * empty + starts, atPack.get(0) - atPack.get(1));
        assertEquals(atPack.get(0), atFinish.get(0));
        assertEquals(4L * n + 3 * empty + cohesion.retainedBytes(), atPack.get(1) - atFinish.get(1));
        // Rock and rain are copies here and the alluvium stays, with single bits a node beside them.
        assertTrue(atFinish.get(1) >= 12L * n && atFinish.get(1) < 14L * n, atFinish::toString);
        assertTrue(detailed.solve.routing.retainedStackScratchBytes() > 0);
        assertEquals(0, published.solve.routing.retainedStackScratchBytes());
        assertNull(published.solve.routing.exitScratch);
        assertNull(published.solve.adaptiveFlow);
        assertEquals(detailed.result.contentHash, published.result.contentHash);
    }

    private static AdaptiveDrainage.Surface ridgeSurface() {
        return new AdaptiveDrainage.Surface() {
            @Override public Sample sample(Leaf leaf) { return leaf.site().base(); }
            @Override public Crossing crossing(Leaf from, Leaf to, Crossing certified) { return certified; }
        };
    }

    @Test
    void aNewSnapshotMustFitTogetherWithTheResumingMaterialSolver() {
        var bounds = new Bounds(WEST, NORTH, WEST + 4 * (LAST + 1), NORTH + 4);
        long[] limit = {Long.MAX_VALUE}, returned = {0};
        AdaptiveDrainage.MaterialAdmission account = (upper, resident, material, resume) -> {
            assertTrue(upper >= resident && resident >= 0);
            assertEquals(1234L, material);
            if (resume) {
                returned[0]++;
                if (upper > limit[0]) throw new IllegalStateException("material peak exceeds the available heap");
                limit[0] = upper;
            }
        };
        var domain = new AdaptiveDrainage.Domain(bounds, new AdaptiveDrainage.Profile(128, 32, 4), new Ridge(), 256, account);
        var graph = new AdaptiveDrainage(domain, SolveControl.NONE, 1234);
        assertEquals(1, returned[0]);
        var error = assertThrows(IllegalStateException.class,
            () -> graph.solveBase(new Round6Contracts.EpochKey("ridge", 15, 0), 1234));
        assertEquals("material peak exceeds the available heap", error.getMessage());
        assertEquals(2, returned[0]);
    }

    @Test
    void orderedProposalKeepsMovedPortColumnsAndTheIndependentBaseSnapshot() {
        // A one-leaf-wide ridge drains left through node 48 and right from node 49 onward.
        // Both termini are sea with distinct 64-bit IDs. Every eighth leaf boundary is a port.
        var bounds = new Bounds(WEST, NORTH, WEST + 4 * (LAST + 1), NORTH + 4);
        var domain = new AdaptiveDrainage.Domain(bounds, new AdaptiveDrainage.Profile(128, 32, 4), new Ridge(), 256);
        var drainage = new AdaptiveDrainage(domain, SolveControl.NONE);
        var base = drainage.solveBase(new Round6Contracts.EpochKey("ridge", 15, 0));
        int[] calls = {0, 0};
        var proposal = drainage.solve(new Round6Contracts.EpochKey("ridge", 15, 1), new AdaptiveDrainage.Surface() {
            @Override public Crossing crossing(Leaf from, Leaf to, Crossing certified) {
                int visit = calls[0]++;
                int left = 1 + visit / 2;
                int node = index(from.site().x());
                assertEquals(left + (visit & 1), node);
                assertEquals(left + 1 - (visit & 1), index(to.site().x()));
                assertEquals(0, calls[1]);
                int z = NORTH + 1 + node % 3;
                boolean fixed = (node & 1) == 0;
                return new Crossing(certified.fromX(), z, certified.toX(), z - (node & 1), fixed ? -0.0f : .25f, fixed);
            }

            private void recordLeaf(Leaf leaf) {
                assertEquals(2 * (LAST - 2), calls[0]);
                assertEquals(calls[1]++, index(leaf.site().x()));
            }

            @Override public Sample terminal(Leaf leaf) {
                recordLeaf(leaf);
                return leaf.site().base();
            }

            @Override public Sample sample(Leaf leaf) {
                recordLeaf(leaf);
                var sample = leaf.site().base();
                return new Sample(sample.elevation() + .5f, sample.runoff() * 1.25);
            }
        });
        assertEquals(LAST + 1, calls[1]);
        assertEquals(12, proposal.ports().size());
        for (var port : proposal.ports()) {
            int node = port.from();
            boolean pin = port.to() == LAST;
            int z = pin ? NORTH : NORTH + 1 + node % 3;
            assertEquals(z, port.crossing().fromZ());
            assertEquals(pin ? z : z - (node & 1), port.crossing().toZ());
            assertEquals(pin || (node & 1) == 0, port.crossing().fixed());
            float height = pin ? 0.0f : (node & 1) == 0 ? -0.0f : .25f;
            assertEquals(Float.floatToRawIntBits(height), Float.floatToRawIntBits(port.passHeight()));
        }
        // Canonical field digests from the two straight flow chains, including fractional runoff,
        // the equal-grade ridge receiver, and the saddle ordered by outlet ID (right before left).
        assertEquals("a04c01f7b14e3d52fdb775f76501764f207bbae75ef3e25588dae2964ed8e6a8", base.fingerprint(SolveControl.NONE));
        assertEquals("ead63e2545f9210f7a71d0f1fb321820ef599d3986037dfd93a08085745a2bdb", proposal.fingerprint(SolveControl.NONE));
        for (int d = 0; d < LAST / 2; d++) {
            assertEquals(d, proposal.downstreamFirst(2 * d));
            assertEquals(LAST - d, proposal.downstreamFirst(2 * d + 1));
        }
        assertEquals(LAST / 2, proposal.downstreamFirst(LAST));
    }

    private static int index(int x) { return (x - WEST) / 4; }

    /** A small real port set and one locked root suffice to reach the material checkpoint. */
    public static java.util.function.Consumer<SolveControl> materialProjection(int side) {
        return materialProjection(side, null);
    }

    private static java.util.function.Consumer<SolveControl> materialProjection(int side, int[] scratch) {
        var bounds = new Bounds(WEST, NORTH, WEST + 4 * (LAST + 1), NORTH + 4);
        var domain = new AdaptiveDrainage.Domain(bounds, new AdaptiveDrainage.Profile(128, 32, 4), new Ridge(), 256);
        var drainage = new AdaptiveDrainage(domain, SolveControl.NONE);
        var snapshot = drainage.solveBase(new Round6Contracts.EpochKey("ridge", 15, 0));
        assertEquals(12, snapshot.ports().size());
        var lattice = new Lattice(side, side, 8);
        float[] ground = new float[lattice.size];
        var state = new ErosionState(lattice, ground, new byte[lattice.size], ground, ground, 0);
        var routing = new FlowRouting(lattice);
        routing.exitScratch = scratch;
        routing.stackSize = 1;
        routing.receiver[0] = -1;
        return control -> AdaptiveMaterialRouting.project(snapshot, domain.source(), state, routing, i -> ground[i], control);
    }

    @Test
    void pitCheckpointSeesBothCurrentHeapColumnsAndTheVisitArrays() {
        var lattice = new Lattice(257, 257, 8);
        float[] ground = new float[lattice.size];
        var mask = new byte[lattice.size];
        java.util.Arrays.fill(mask, (byte) 1);
        float[] ones = new float[lattice.size];
        java.util.Arrays.fill(ones, 1);
        var state = new ErosionState(lattice, ground, mask, ones, ones, 0);
        class Observer implements SolveControl {
            int[] current;
            int checks;
            @Override public void liveWorkspace(int[] nodes, Object... columns) {
                current = nodes;
                if (nodes == null) return;
                assertEquals(nodes.length, ((float[]) columns[0]).length);
                assertEquals(lattice.size, ((byte[]) columns[1]).length);
                assertEquals(lattice.size, ((float[]) columns[2]).length);
            }
            @Override public void progress(String stage, double fraction) {}
            @Override public boolean cancelled() {
                assertNotNull(current);
                checks++;
                return false;
            }
        }
        var observer = new Observer();
        PitCheck.check(state, observer);
        assertEquals(1, observer.checks);
        assertNull(observer.current);
    }

    @Test
    void theLakeBankIsOverwrittenWithoutASecondIdleCredit() {
        int[] parents = new int[81];
        java.util.Arrays.fill(parents, -123);
        materialProjection(9, parents).accept(new SolveControl() {
            @Override public boolean cancelled() { return false; }
            @Override public void progress(String stage, double fraction) {}
            @Override public void liveWorkspace(int[] exits, Object... columns) {
                throw new AssertionError("the admission already counted lake parents");
            }
        });
        assertEquals(0, parents[0]);
    }

    @Test
    void borrowedLakeParentsPropagateExitsAcrossReroutingAndRollback() {
        var bounds = new Bounds(WEST, NORTH, WEST + 4 * (LAST + 1), NORTH + 4);
        var domain = new AdaptiveDrainage.Domain(bounds, new AdaptiveDrainage.Profile(128, 32, 4), new Ridge(), 256);
        var entry = new Round6Contracts.EpochKey("ridge", 15, 0);
        var next = new Round6Contracts.EpochKey("ridge", 15, 1);
        var snapshot = new AdaptiveDrainage(domain, SolveControl.NONE).solveBase(entry);
        var lattice = new Lattice(6, 5, 1);
        int root = 3, north = 9, donor = 15, east = 16, otherRoot = 17;
        var ground = new float[lattice.size];
        var land = new byte[lattice.size];
        var driver = new float[lattice.size];
        java.util.Arrays.fill(driver, 1f);
        land[north] = land[donor] = land[east] = 1;
        ground[north] = 3;
        ground[donor] = 10;
        ground[east] = 6;
        ground[otherRoot] = 5;
        var state = new ErosionState(lattice, ground, land, driver, driver, 0);
        for (int i = 0; i < lattice.size; i++) {
            if (land[i] == 0 && i != root && i != otherRoot) state.makeWall(i);
        }
        // Put the ridge's eastbound (95,-4) -> (96,-4) crossing on donor -> east.
        state.epochOriginX = 92;
        state.epochOriginZ = NORTH - 2;
        var routing = new FlowRouting(lattice);
        var topology = new EpochDrainage(state, routing);
        var lakeParents = new LakeEvolution(lattice).scratchNodes();
        java.util.Arrays.fill(lakeParents, -123);
        routing.exitScratch = lakeParents;
        var timer = new StageTimer();
        try (var workers = new RowParallel(2)) {
            topology.rebuild(entry, workers, SolveControl.NONE, timer, 1);
            assertEquals(north, routing.receiver[donor]);
            assertEquals(north, routing.receiver[east]);
            topology.applyAdaptive(snapshot, domain.source(), workers, SolveControl.NONE, timer);
            for (int node : new int[]{root, north, donor, east}) assertEquals(root, lakeParents[node]);
            var ports = routing.materialPorts;
            assertEquals(1, ports.changed());
            assertEquals(east, routing.receiver[donor]);
            assertEquals(2, topology.geometricArea(east));
            ports.transfer(donor, east, 0.125);
            var proposal = new EpochTransaction(state, topology, ErosionParameters.builder().build(), SolveControl.NONE, null);
            proposal.begin(next, new SedimentTransport.Report(), false);
            ports.transfer(donor, east, 2);
            proposal.stage(Round6Contracts.Stage.FLOW);
            // East now drains to a different root. Reusing its old exit would allow a cross-basin link.
            state.z[north] = 5.5f;
            topology.rebuild(next, workers, SolveControl.NONE, timer, 1);
            assertEquals(otherRoot, routing.receiver[east]);
            topology.applyAdaptive(snapshot, domain.source(), workers, SolveControl.NONE, timer);
            assertEquals(root, lakeParents[donor]);
            assertEquals(otherRoot, lakeParents[east]);
            assertEquals(0, routing.materialPorts.changed());
            assertEquals(north, routing.receiver[donor]);
            assertEquals(1, topology.geometricArea(east));
            proposal.rollback();
            assertEquals(entry, topology.key());
            assertSame(ports, routing.materialPorts);
            assertEquals(0.125, routing.materialPorts.transported());
            assertEquals(east, routing.receiver[donor]);
            assertEquals(north, routing.receiver[east]);
            assertEquals(2, topology.geometricArea(east));
            assertArrayEquals(new int[]{root, north, east, donor}, java.util.Arrays.copyOf(routing.stack, routing.stackSize));
        }
    }

    @Test
    void exitCreditIsClearedWhenAnInterruptedProjectionUnwinds() {
        var held = new java.util.concurrent.atomic.AtomicReference<int[]>();
        var project = materialProjection(9);
        assertThrows(java.util.concurrent.CancellationException.class, () -> project.accept(new SolveControl() {
            @Override public boolean cancelled() { return held.get() != null; }
            @Override public void progress(String stage, double fraction) {}
            @Override public void liveWorkspace(int[] exits, Object... columns) { held.set(exits); }
        }));
        assertNull(held.get());
    }

    private static final class Ridge implements AdaptiveDrainage.Source {
        @Override public Coverage coverage(Bounds box) {
            int westSea = Math.max(0, Math.min(box.x1(), WEST + 4) - box.x0());
            int eastSea = Math.max(0, box.x1() - Math.max(box.x0(), WEST + 4 * LAST));
            long sea = (long) (westSea + eastSea) * (box.z1() - box.z0());
            return new Coverage(box.area() - sea, sea, 0, 0);
        }

        @Override public boolean needsRefinement(Bounds box, int spacing, Coverage coverage) { return spacing > 4; }

        @Override public Site exactSample(int x, int z) {
            int node = index(x);
            if (node == 0 || node == LAST) {
                return new Site(x, z, new Sample(0f, 0.0), Kind.SEA, Terminal.SEA, node == 0 ? LEFT : RIGHT);
            }
            return new Site(x, z, new Sample(Math.min(node, LAST - node), 1.0 / (node + 1)),
                Kind.OWNED, Terminal.NONE, Round6Contracts.NO_KEY);
        }

        @Override public Crossing crossing(Leaf from, Leaf to) {
            int direction = Integer.compare(to.bounds().x0(), from.bounds().x0());
            int x = direction > 0 ? from.bounds().x1() - 1 : from.bounds().x0();
            return new Crossing(x, NORTH, x + direction, NORTH, 0f, to.site().terminal() != Terminal.NONE);
        }
    }
}
