package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.*;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.EpochKey;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.Stage;

import static org.junit.jupiter.api.Assertions.*;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.EpochEventHistory.actualCaptureLedgerBytes;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.EventKind.CAPTURE;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.MaterialTransfer.*;

class CaptureEpochLedgerTest {
    private static final EpochKey START = new EpochKey("capture", 15, 0);
    private static final EpochKey NEXT = new EpochKey("capture", 15, 1);
    private static final int WIDTH = 7, FIRST = WIDTH + 3, SECOND = 3 * WIDTH + 3;

    @Test
    void bothGraphCallsHoldTheUnpublishedStepEventAndDebit() {
        try (var trial = new Trial()) {
            trial.capture(true);
            var pending = trial.pending;
            var event = pending.event();
            assertEquals(608, actualCaptureLedgerBytes(trial.report, null));
            assertArrayEquals(new int[]{SECOND}, event.corridor);
            assertEquals(SECOND - 1, event.capturePoint);
            assertEquals(SECOND - 3, event.oldOutlet);
            assertEquals(SECOND + 3, event.newOutlet);
            assertEquals(64.0, event.areaMoved);
            assertEquals(1, trial.history.committedCaptures());
            assertFalse(trial.history.room(CAPTURE));
            var receipt = trial.history.event(0);
            trial.graph();
            trial.rebuild();
            trial.graph();
            assertEquals(List.of(1_472L, 1_472L), trial.charges);
            trial.publish();
            assertSame(pending.count(), trial.report.steps.getFirst());
            assertSame(event, trial.report.events.getFirst());
            assertSame(receipt, trial.history.stored().events().getFirst().receipt());
            assertNotNull(trial.history.captureSite(0));
            assertEquals(1_392, actualCaptureLedgerBytes(trial.report, null));
            assertTrue(trial.state.epochWriteMask.containsCommittedLand(SECOND));
            trial.unchanged(FIRST);
        }
    }

    @Test
    void secondGraphRefusalRollsBackTheAcceptedCutAfterAnEarlierVeto() {
        try (var trial = new Trial()) {
            trial.capture(true);
            trial.graph();
            trial.rebuild();
            var staged = trial.history.event(0);
            assertEquals(1, trial.state.corridor[SECOND]);
            assertTrue(trial.touched[SECOND]);
            trial.ledgerLimit = trial.charges.getFirst() - 1;
            var failure = assertThrows(RuntimeException.class, trial::graph);
            assertSame(trial.refusal, failure);
            assertSame(failure, ErosionSolver.abortEpoch(trial.proposal, null, failure, 0, Stage.FLOW));
            trial.history.rollback();
            assertEquals(0, failure.getSuppressed().length);
            assertEquals(START, trial.topology.key());
            trial.unchanged(FIRST);
            trial.unchanged(SECOND);
            assertNull(trial.state.corridor);
            assertNull(trial.history.geometry(staged.formerSpan()));
            assertNull(trial.history.geometry(staged.currentSpan()));
            assertNull(trial.history.captureSite(0));
            assertEquals(0, trial.history.committedCaptures());
            assertEquals(0, trial.history.committedCount());
            assertEquals(2, trial.history.attempts(CAPTURE));
            assertEquals(608, actualCaptureLedgerBytes(trial.report, null));
        }
    }

    @Test
    void anUnsuccessfulStepStillEntersTheLedgerBeforePublication() {
        try (var trial = new Trial()) {
            trial.capture(false);
            assertNull(trial.pending.event());
            assertNull(trial.pending.receipt());
            assertEquals(912, actualCaptureLedgerBytes(trial.report, trial.pending));
            trial.publish();
            assertEquals(912, actualCaptureLedgerBytes(trial.report, null));
            assertTrue(trial.report.events.isEmpty());
            assertEquals(0, trial.history.publishedCount());
        }
    }

    // Two isolated rows have identical saddles. The lower node index wins the tie.
    // Each trial redirects one 8x8 donor by lowering 21 to 17 between 20 and 14.
    private static final class Trial implements AutoCloseable, MaterialAdmission {
        final ErosionParameters parameters = ErosionParameters.builder().set("epochFlow", "true").set("steps", "15")
            .set("captureBudget", "1").set("captureVictimArea", "64").set("captureHeadArea", "128")
            .set("captureReach", "8").set("streamPowerThreshold", "1").build();
        final Lattice grid = new Lattice(WIDTH, 5, 8);
        final FlowRouting routing = new FlowRouting(grid);
        final boolean[] touched = new boolean[grid.size];
        final RiverCapture.Report report = new RiverCapture.Report();
        final EpochEventHistory history = new EpochEventHistory(1);
        final RowParallel rows = new RowParallel(1);
        final StageTimer timer = new StageTimer();
        final RuntimeException refusal = new RuntimeException("capture ledger refused");
        final List<Long> charges = new ArrayList<>();
        final ErosionState state;
        final EpochDrainage topology;
        final EpochTransaction proposal;
        final AdaptiveDrainage hierarchy;
        RiverCapture.EpochResult pending;
        long ledgerLimit = Long.MAX_VALUE;

        Trial() {
            float[] base = new float[grid.size], driver = new float[grid.size];
            byte[] land = new byte[grid.size];
            Arrays.fill(driver, 1f);
            for (int cut : new int[]{FIRST, SECOND}) {
                Arrays.fill(land, cut - 2, cut + 3, HydrologyInput.LAND);
                System.arraycopy(new float[]{19, 20, 21, 14, 4}, 0, base, cut - 2, 5);
            }
            var input = new HydrologyInput(0, 0, grid.spacing, WIDTH, grid.height, 0, base, land, land, driver, driver,
                parameters, new ChannelNetwork.Parameters(), new ReadParameters(), SolveControl.NONE);
            state = new ErosionState(grid, base, land, driver, driver, 0);
            state.configureEpoch(input, land);
            for (int i = 0; i < grid.size; i++) if (i / WIDTH % 2 == 0) state.makeWall(i);
            state.alluvium = new float[grid.size];
            state.deposited = new SparseColumn(grid.size, 0f);
            state.supply = new SparseColumn(grid.size, 0f);
            state.alluvium[FIRST] = state.alluvium[SECOND] = 1f;
            for (int node : new int[] {FIRST, SECOND}) {
                state.deposited.set(node, 0.5f);
                state.supply.set(node, 0.25f);
            }
            state.epochWriteMask = new EpochWriteMask();
            topology = new EpochDrainage(state, routing);
            topology.rebuild(START, rows, SolveControl.NONE, timer, 1.0);
            proposal = new EpochTransaction(state, topology, parameters, SolveControl.NONE, touched);
            hierarchy = new AdaptiveDrainage(new Domain(new Bounds(0, 24, WIDTH * 8, 32),
                new Profile(128, 32, 8), new Strip(state), 16, this), SolveControl.NONE);
        }

        void rebuild() { topology.rebuild(NEXT, rows, SolveControl.NONE, timer, 1.0); }

        void capture(boolean acceptSecond) {
            proposal.begin(NEXT, new SedimentTransport.Report(), false);
            history.begin(NEXT);
            state.epochWriteMask.prepare(state, topology, routing, parameters, SolveControl.NONE);
            proposal.stage(Stage.FLOW);
            rebuild();
            proposal.stage(Stage.CAPTURE);
            pending = new RiverCapture(grid).applyEpoch(state, routing, topology, parameters, 1, touched,
                rows, SolveControl.NONE, timer, () -> {
                    if (history.attempts(CAPTURE) == 1) unchanged(FIRST);
                    return history.recordAttempt(CAPTURE);
                }, receipt -> {
                    int cut = history.attempts(CAPTURE) == 1 ? FIRST : SECOND;
                    assertEquals(cut - 1, receipt.victim());
                    assertEquals(List.of(new CaptureTerrainTrial.Debit(cut, 192, 64, 256)), receipt.debits());
                    assertEquals(17f, state.z[cut]);
                    assertEquals(4.25f, state.supply.get(cut));
                    assertEquals(cut, topology.receiver(cut - 1));
                    return cut == SECOND && acceptSecond && history.stageCapture(receipt);
                });
            var count = pending.count();
            assertEquals(2, count.examined);
            assertEquals(2, count.exactChecks);
            assertEquals(acceptSecond ? 1 : 2, count.skippedShared);
            assertEquals(count.skippedShared, count.reverted);
            assertEquals(count.reverted, count.rollbackChecks);
            assertEquals(acceptSecond ? 1 : 0, count.committed);
            if (acceptSecond) {
                var debit = pending.receipt().debits().getFirst();
                long node = topology.nodeKey(debit.node());
                proposal.ledger().transfer(BEDROCK_TO_MOBILE, node, node, debit.bedrockCubicBlocks());
                proposal.ledger().transfer(COVER_TO_MOBILE, node, node, debit.coverCubicBlocks());
            }
            proposal.stage(Stage.FINE_HISTORY);
        }

        void unchanged(int cut) {
            assertEquals(21f, state.z[cut]);
            assertEquals(1f, state.alluvium[cut]);
            assertEquals(0.5f, state.deposited.get(cut));
            assertEquals(0.25f, state.supply.get(cut));
            assertEquals(cut - 2, topology.receiver(cut - 1));
            assertEquals(cut - 3, topology.basinKey(cut - 1));
            assertFalse(touched[cut]);
            assertFalse(state.epochWriteMask.containsCommittedLand(cut));
        }

        void graph() {
            var flow = hierarchy.solveTransaction(NEXT, leaf -> new Sample(state.z[Strip.node(leaf.site().x())], 1),
                rows, 0L, 0L, null, null);
            assertEquals(17f, flow.elevation(3));
        }

        @Override public void admit(long total, long resident, long material, boolean resume) {
            if (pending == null) return; // Bootstrap has no open capture.
            assertTrue(report.steps.isEmpty() && report.events.isEmpty());
            assertEquals(0, history.publishedCount());
            var paths = pending.receipt().drainage();
            assertEquals(416, EpochEventHistory.actualCapturePathBytes(paths.former().size(), paths.current().size(), false));
            long ledger = actualCaptureLedgerBytes(report, pending);
            if (ledger > ledgerLimit) throw refusal;
            if (resume) charges.add(ledger);
        }

        void publish() {
            proposal.stage(Stage.VALIDATION);
            proposal.validate(new double[1], rows, null, 1);
            proposal.commit();
            history.publish();
            pending.publish(report);
        }

        @Override public void close() {
            topology.releaseSaddles();
            rows.close();
        }
    }

    // One adaptive leaf per material node on the second row, including its two sea outlets.
    private record Strip(ErosionState state) implements Source {
        static int node(int x) { return 3 * WIDTH + x / 8; }
        @Override public Coverage coverage(Bounds box) {
            long owned = 0;
            for (int x = box.x0(); x < box.x1(); x++) if (state.active(node(x))) owned += box.z1() - box.z0();
            return new Coverage(owned, box.area() - owned, 0, 0);
        }
        @Override public boolean needsRefinement(Bounds box, int spacing, Coverage coverage) { return spacing > 8; }
        @Override public Site exactSample(int x, int z) {
            int i = node(x);
            return state.active(i) ? new Site(x, z, new Sample(state.z0[i], 1), Kind.OWNED, Round6Contracts.Terminal.NONE, -1)
                : new Site(x, z, new Sample(0, 0), Kind.SEA, Round6Contracts.Terminal.SEA, i);
        }
        @Override public Crossing crossing(Leaf from, Leaf to) {
            int direction = Integer.compare(to.site().x(), from.site().x());
            int x = direction > 0 ? from.bounds().x1() - 1 : from.bounds().x0();
            return new Crossing(x, 24, x + direction, 24, 0, true);
        }
    }
}
