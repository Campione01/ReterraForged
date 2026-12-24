package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.io.DataOutputStream;
import java.io.IOException;
import java.util.Arrays;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.PreparationFingerprints.digest;

/** Observe the fixed-age solver itself. CaptureEpochLedgerTest covers the two graph calls
 * with one unpublished capture, including refusal on the second call. */
@NativeEvolutionFixture
public class FoundationEpochBoundaryTest {
    private static final int AGE = 15, WIDTH = 9, CUT = 4 * WIDTH + 4, LAKE = 2 * WIDTH + 4;

    @Test
    void fixedAgeCommitsCaptureBeforeTheReadOnlyTransitionAndBasinHandoff() {
        var plain = new Run(false);
        var observed = new Run(false);
        var reference = plain.solve(false);
        try {
            var result = observed.solve(true);
            try {
                assertEquals(AGE, observed.committed);
                assertEquals(AGE, result.stepReport.size());
                assertEquals(Round6Contracts.FIXED_AGE_COMPLETE, result.stopReason);
                assertEquals(AGE, result.adaptiveFlow.key().epoch());
                assertEquals(1, result.epochEvents.publishedCount());
                assertEquals(1, result.epochEvents.event(0).key().epoch());
                assertEquals(Round6Contracts.EventKind.CAPTURE, result.epochEvents.event(0).kind());
                assertArrayEquals(new int[]{CUT}, result.captures.events.getFirst().corridor);
                assertEquals(reference.stepReport, result.stepReport);
                assertEquals(reference.adaptiveFlow.fingerprint(SolveControl.NONE),
                    result.adaptiveFlow.fingerprint(SolveControl.NONE));
                String events = digest("events", result.epochEvents.stored()::write);
                assertEquals(digest("events", reference.epochEvents.stored()::write), events);
                assertEquals(plain.finished(), observed.finished());

                var state = result.state;
                assertNull(state.epochColumns);
                var mask = state.epochWriteMask;
                assertTrue(observed.transitionBeforeFinish);
                assertTrue(mask.transition(CUT - 1));
                assertTrue(mask.supportsRead(CUT - 1));
                assertFalse(mask.containsCommitted(CUT - 1));
                assertTrue(mask.containsCommittedLand(CUT));
                assertFalse(mask.hasEntryDrainage());
                assertTrue(mask.transitionScratch().isEmpty());
                // Check the final labels against the actual post-capture divide and registered spill.
                assertTrue(state.sameEpochBasin(CUT - 1, CUT));
                assertFalse(state.sameEpochBasin(CUT - 2, CUT));
                for (int i = 0; i < state.lattice.size; i++) {
                    if (state.active(i)) assertTrue(state.sameEpochBasin(i, observed.flow.receiver(i)), "node " + i);
                }
                var finished = observed.finished();
                assertEquals(observed.last.surface(), finished.surface());
                assertEquals(observed.last.receivers(), finished.receivers());
                assertEquals(observed.last.material(), finished.material());
                assertEquals(observed.last.history(), finished.history());
                assertNotEquals(observed.last.rights(), finished.rights());
                assertThrows(IllegalStateException.class, () -> observed.flow.geometricArea(CUT));
                assertThrows(IllegalStateException.class, () -> observed.flow.flatRank(CUT));
                System.out.println("N2 finish " + finished + " events=" + events);
            } finally {
                result.releaseMaterial();
            }
        } finally {
            reference.releaseMaterial();
        }
    }

    @Test
    void retainingTheRevokedCoverDebitIdentifiesItsEpochAndSource() {
        var run = new Run(true);
        assertSame(run.refusal, assertThrows(RuntimeException.class, () -> run.solve(true)));
        assertEquals(0, run.committed);
        assertNotNull(run.reverted);
        assertEquals(run.before, run.reverted);
        assertNull(run.state.corridor);
        assertNull(run.state.epochColumns);
        assertFalse(run.state.epochWriteMask.containsProposed(CUT));
        assertEquals(64.0, (run.coverBefore[CUT] - run.coverDebited) * run.state.lattice.cellArea());
        run.checkDebits();

        // Retain exactly the cover withdrawal seen at graph handback, leaving the rock and mobile layers restored.
        run.state.alluvium[CUT] = run.coverDebited;
        try {
            var difference = assertThrows(AssertionError.class, run::checkDebits);
            assertTrue(difference.getMessage().startsWith("epoch=1 source=" + CUT + " COVER_TO_MOBILE "));
            System.out.println("N2 mutant retained-cover-debit " + difference.getMessage());
        } finally {
            run.state.alluvium[CUT] = run.coverBefore[CUT];
        }
    }

    private static final class Run implements SolveControl, ErosionSolver.MaterialLease, AdaptiveDrainage.StagedAdmission {
        final RuntimeException refusal = new RuntimeException("refuse captured graph handback");
        final boolean refuse;
        ErosionState state;
        Round6Contracts.Topology flow;
        Snapshot last, before, after, reverted;
        int committed = -1;
        boolean transitionBeforeFinish;
        float[] coverBefore;
        float coverDebited;
        int proposedEpoch;

        Run(boolean refuse) { this.refuse = refuse; }

        ErosionSolver.Result solve(boolean observe) {
            var input = ProposalRenewalTest.input(this);
            var grid = new Lattice(input.width, input.height, input.spacing);
            var kinds = input.nodeKind.clone();
            var heights = input.baseElevation.clone();
            // The single saddle from CaptureEpochLedgerTest and a separate one-cell lake.
            // A half-height datum at bootstrap makes both the lake and the cut move in epoch one.
            Arrays.fill(kinds, CUT - 2, CUT + 3, HydrologyInput.LAND);
            Arrays.fill(kinds, LAKE - 2, LAKE + 3, HydrologyInput.LAND);
            System.arraycopy(new float[]{19, 20, 21, 14, 4}, 0, heights, CUT - 2, 5);
            System.arraycopy(new float[]{9, 35, 1, 40, 4}, 0, heights, LAKE - 2, 5);
            state = new ErosionState(grid, heights, kinds, input.erodibility, input.rain, input.seaLevel);
            state.configureEpoch(input, kinds);
            for (int i = 0; i < grid.size; i++) {
                if (i / WIDTH != CUT / WIDTH && i / WIDTH != LAKE / WIDTH) state.makeWall(i);
            }
            // Keep the same initial layers until capture. No intervening sediment transport.
            state.alluvium = new float[grid.size];
            state.deposited = new SparseColumn(grid.size, 0f);
            state.supply = new SparseColumn(grid.size, 0f);
            state.alluvium[CUT] = 1f;
            state.deposited.set(CUT, 0.5f);
            state.supply.set(CUT, 0.25f);
            var parameters = input.erosion.toBuilder().set("sediment", "false").set("dither", "0")
                .set("upliftFactor", "0.5").set("upliftSteps", "1").set("criticalSlope", "0.1")
                .set("lakeMinArea", "64").set("breachMaxDepth", "0")
                .set("captureBudget", "1").set("captureVictimArea", "64").set("captureHeadArea", "128")
                .set("captureReach", "8").set("streamPowerThreshold", "1").build();
            var adaptive = ProposalRenewalTest.adaptive(this, (current, topology) -> {
                flow = topology;
                if (observe) checkLake();
            });
            return ErosionSolver.run(state, parameters, null, observe ? this : SolveControl.NONE, null, false,
                0, adaptive, null, false);
        }

        void checkLake() {
            assertEquals(1, state.lakeCount);
            assertEquals(0, state.lakeId.get(LAKE));
            assertEquals(LAKE - 1, state.lakeOutlet[0]);
            assertEquals(LAKE - 1, flow.receiver(LAKE));
            assertEquals(flow.key().epoch() == 0 ? 17.5f : 35f, state.lakeLevel[0]);
            assertEquals(state.lakeLevel[0], flow.spill(LAKE));
        }

        Snapshot snapshot() { return capture(state, flow, true); }

        /** Without the flat ranks and geometric areas. The solver retires them before it finishes the terrain. */
        Snapshot finished() { return capture(state, flow, false); }

        @Override public void reserveRollback(ErosionSolver.ProposalBudget budget) {
            before = snapshot();
            assertEquals(last, before);
            assertEquals(committed, flow.key().epoch());
            if (refuse) coverBefore = state.alluvium.clone();
        }

        @Override public void admitStage(long graph, long resident, long material, AdaptiveDrainage.Allocation allocation,
                                         long increment, AdaptiveDrainage.IndexCost index) {
            if (allocation != AdaptiveDrainage.Allocation.RESUME || increment == Long.MAX_VALUE || committed < 0) return;
            proposedEpoch = flow.key().epoch();
            assertEquals(committed + 1, proposedEpoch);
            if (proposedEpoch != 1) return;
            assertEquals(1, state.corridor[CUT]);
            assertEquals(CUT, flow.receiver(CUT - 1));
            assertFalse(state.epochWriteMask.containsCommittedLand(CUT));
            assertTrue(state.epochWriteMask.historyAllowed(CUT));
            coverDebited = state.alluvium[CUT];
            assertEquals(0f, coverDebited);
            assertEquals(4.25f, state.supply.get(CUT));
            if (refuse) {
                System.out.println("N2 proposed " + snapshot());
                throw refusal;
            }
        }

        @Override public void releaseRollback() {
            after = snapshot();
            assertFalse(state.epochWriteMask.hasEntryDrainage());
            if (refuse) {
                reverted = after;
                System.out.println("N2 rollback epoch=" + proposedEpoch + " before=" + before + " after=" + after);
            } else {
                assertEquals(committed + 1, flow.key().epoch());
                assertTrue(state.epochWriteMask.containsCommittedLand(CUT));
                System.out.println("N2 commit epoch=" + proposedEpoch + " before=" + before + " after=" + after);
            }
        }

        @Override public void progress(String stage, double fraction) {
            if (!stage.equals("erosion")) return;
            assertEquals(++committed, flow.key().epoch());
            assertEquals(committed / (double) AGE, fraction);
            checkLake();
            last = snapshot();
            if (committed > 0) {
                assertEquals(committed, proposedEpoch);
                assertEquals(after, last);
            }
            if (committed == AGE) {
                assertFalse(state.epochWriteMask.transition(CUT - 1));
                assertFalse(state.sameEpochBasin(CUT - 1, CUT));
            }
        }

        @Override public boolean cancelled() {
            // The next closure sweep polls after installing simultaneous transitions and before finish().
            if (committed == AGE && state.epochWriteMask.transition(CUT - 1) && !state.sameEpochBasin(CUT - 1, CUT)) {
                transitionBeforeFinish = true;
            }
            return false;
        }

        void checkDebits() {
            for (int i = 0; i < coverBefore.length; i++) {
                int expected = Float.floatToRawIntBits(coverBefore[i]);
                int actual = Float.floatToRawIntBits(state.alluvium[i]);
                if (expected != actual) fail("epoch=" + proposedEpoch + " source=" + flow.nodeKey(i)
                    + " COVER_TO_MOBILE expected=0x" + Integer.toHexString(expected) + " actual=0x" + Integer.toHexString(actual));
            }
        }
    }

    /** Take the snapshot synchronously at the same bind or commit boundary on both retry arms. */
    public static String identity(ErosionState state, Round6Contracts.Topology topology) {
        return capture(state, topology, true).toString();
    }

    private record Snapshot(Round6Contracts.EpochKey key, String surface, String receivers, String counts,
                            String material, String history, String rights) {}

    private static Snapshot capture(ErosionState state, Round6Contracts.Topology flow, boolean counted) {
        int n = state.lattice.size;
        assertEquals(n, flow.nodeCount());
        String surface = digest("surface", out -> {
            out.writeLong(Double.doubleToRawLongBits(state.adaptiveDatumScale));
            layers(out, state.z0, state.z, state.bed(), SparseColumns.plain(state.lastDrop), SparseColumns.plain(state.minElevation));
            out.write(state.flags);
            for (int id : SparseColumns.plain(state.lakeId)) out.writeInt(id);
            out.writeInt(state.lakeCount);
            for (int id = 0; id < state.lakeCount; id++) {
                out.writeInt(Float.floatToRawIntBits(state.lakeLevel[id]));
                out.writeInt(state.lakeOutlet[id]);
            }
        });
        String receivers = digest("receivers", out -> {
            out.writeInt(flow.orderedCount());
            for (int at = 0; at < flow.orderedCount(); at++) {
                int node = flow.downstreamFirst(at);
                out.writeInt(node);
                out.writeInt(flow.receiver(node));
                out.writeLong(flow.basinKey(node));
                out.writeInt(Float.floatToRawIntBits(flow.spill(node)));
                out.writeLong(Double.doubleToRawLongBits(flow.weightedArea(node)));
            }
        });
        String counts = !counted ? "NA" : digest("counts", out -> {
            for (int at = 0; at < flow.orderedCount(); at++) {
                int node = flow.downstreamFirst(at);
                out.writeInt(flow.flatRank(node));
                out.writeLong(Double.doubleToRawLongBits(flow.geometricArea(node)));
            }
        });
        String material = digest("material", out -> {
            layers(out, state.alluvium, SparseColumns.plain(state.deposited), SparseColumns.plain(state.supply),
                SparseColumns.plain(state.lakeBedFill), SparseColumns.plain(state.seaFill));
            var ports = flow instanceof EpochDrainage drainage ? drainage.materialPorts() : null;
            out.writeInt(ports == null ? -1 : ports.size());
            if (ports != null) for (int i = 0; i < ports.size(); i++) {
                var row = ports.transfer(i);
                out.writeInt(row.donor());
                out.writeInt(row.receiver());
                out.writeLong(Double.doubleToRawLongBits(row.cubicBlocks()));
            }
        });
        String history = digest("history", out -> {
            out.writeBoolean(state.corridor != null);
            if (state.corridor != null) out.write(state.corridor);
            var floors = state.floorRecord;
            out.writeBoolean(floors != null);
            if (floors != null) for (int i = 0; i < n; i++) {
                out.writeInt(floors.step(i));
                out.writeInt(floors.source(i));
                out.writeInt(Float.floatToRawIntBits(floors.height(i)));
            }
        });
        var mask = state.epochWriteMask;
        String rights = mask == null ? "NA" : digest("rights", out -> {
            boolean open = mask.hasEntryDrainage();
            out.writeBoolean(open);
            for (int i = 0; i < n; i++) {
                out.writeBoolean(mask.containsCommittedLand(i));
                out.writeBoolean(mask.containsCommitted(i));
                out.writeBoolean(mask.containsProposed(i));
                out.writeBoolean(mask.collapse(i));
                out.writeBoolean(mask.passage(i));
                out.writeBoolean(mask.transition(i));
                // Eligibility scratch is borrowed solely by an open proposal.
                if (open) {
                    out.writeBoolean(mask.inValley(i));
                    out.writeBoolean(mask.historyAllowed(i));
                }
            }
        });
        return new Snapshot(flow.key(), surface, receivers, counts, material, history, rights);
    }

    private static void layers(DataOutputStream out, float[]... fields) throws IOException {
        for (var field : fields) {
            out.writeInt(field == null ? -1 : field.length);
            if (field != null) for (float value : field) out.writeInt(Float.floatToRawIntBits(value));
        }
    }
}
