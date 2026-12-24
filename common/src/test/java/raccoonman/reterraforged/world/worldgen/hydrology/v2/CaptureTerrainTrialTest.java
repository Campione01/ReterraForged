package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import java.util.concurrent.CancellationException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class CaptureTerrainTrialTest {
    private static final int VICTIM = 8, CUT = 9;
    private final RowParallel workers = new RowParallel(1);
    private final RiverCapture.StepCount count = new RiverCapture.StepCount();
    private final StageTimer timer = new StageTimer();
    private ErosionState state;
    private EpochDrainage topology;
    private CaptureEvidence.Baseline baseline;
    private RuntimeException refusal, rollbackFailure;
    private IllegalStateException segmentFailure;

    @BeforeEach
    void twoOutlets() {
        // The only active row runs from sea to sea. Lowering 7 to 4 transfers node 8 east.
        var grid = new Lattice(6, 3, 8);
        var heights = new float[grid.size];
        heights[7] = 5;
        heights[VICTIM] = 6;
        heights[CUT] = 7;
        heights[10] = 2;
        var owned = new byte[grid.size];
        Arrays.fill(owned, 7, 11, (byte) 1);
        var kind = owned.clone();
        Arrays.fill(kind, 0, 6, HydrologyInput.OUTSIDE);
        Arrays.fill(kind, 12, grid.size, HydrologyInput.OUTSIDE);
        var driver = new float[grid.size];
        Arrays.fill(driver, 1f);
        var input = new HydrologyInput(0, 0, grid.spacing, grid.width, grid.height, 0, heights, kind, owned,
            driver, driver, ErosionParameters.builder().build(), new ChannelNetwork.Parameters(), new ReadParameters(), SolveControl.NONE);
        state = new ErosionState(grid, heights, owned, driver, driver, 0);
        state.configureEpoch(input, kind);
        state.alluvium = new float[grid.size];
        state.deposited = new SparseColumn(grid.size, 0f);
        state.supply = new SparseColumn(grid.size, 0f);
        state.alluvium[CUT] = 2;
        state.deposited.set(CUT, 1);
        state.supply.set(CUT, 0.5f);
        count.cutCap = 4;
        topology = new EpochDrainage(state, new FlowRouting(grid), new EpochDrainage.SaddleLease() {
            @Override public void reserve(long bytes) {
                var failure = state.z[CUT] == heights[CUT] ? rollbackFailure : refusal;
                if (failure != null) throw failure;
            }
            @Override public void release(long bytes) {}
            @Override public int inMemoryPages() { return segmentFailure == null ? Integer.MAX_VALUE : 0; }
            @Override public EpochDrainage.SaddleRun openRun() {
                var failure = segmentFailure;
                segmentFailure = null;
                throw failure;
            }
        });
        topology.rebuild(new Round6Contracts.EpochKey("capture", 15, 1), workers, SolveControl.NONE, timer, 1.0);
        baseline = new CaptureEvidence.Baseline(state, topology, SolveControl.NONE);
    }

    @AfterEach
    void close() {
        topology.releaseSaddles();
        workers.close();
    }

    private CaptureTerrainTrial.Receipt trial(float target, SolveControl control) {
        var grade = new CaptureTerrainTrial.Grade(VICTIM, CUT, 6, 11, new int[]{CUT}, new float[]{target}, 10);
        return CaptureTerrainTrial.evaluate(state, topology, baseline, workers, control, timer, grade, null, count, r -> true);
    }

    private void restored(int rejections, int completedRollbacks) {
        assertEquals(1, count.exactChecks);
        assertEquals(1, count.reverted);
        assertEquals(rejections, count.rejectedVerify);
        assertEquals(completedRollbacks, count.rollbackChecks);
        assertEquals(7f, state.z[CUT]);
        assertEquals(2f, state.alluvium[CUT]);
        assertEquals(1f, state.deposited.get(CUT));
        assertEquals(0.5f, state.supply.get(CUT));
        assertNull(state.corridor);
        if (completedRollbacks != 0) assertEquals(7, topology.receiver(VICTIM));
    }

    @Test
    void invalidDrainageStillRejectsOnlyTheCandidate() {
        refusal = new EpochDrainage.InvalidDrainage("no outlet");
        assertNull(trial(4, SolveControl.NONE));
        restored(1, 1);
    }

    @Test
    void cancellationDuringRerouteAbortsTheSolve() {
        var control = new SolveControl() {
            @Override public boolean cancelled() { return topology.receiver(VICTIM) == CUT; }
            @Override public void progress(String stage, double fraction) {}
        };
        assertThrows(CancellationException.class, () -> trial(4, control));
        restored(0, 1);
    }

    @Test
    void externalSaddleFailureIsNotAnInvalidGrade() {
        var failure = new IllegalStateException("saddle segment unavailable");
        segmentFailure = failure;
        assertSame(failure, assertThrows(IllegalStateException.class, () -> trial(4, SolveControl.NONE)));
        restored(0, 1);
    }

    @Test
    void rollbackFailureIsSuppressedOnTheOriginalRefusal() {
        refusal = new RuntimeException("reservation refused");
        rollbackFailure = new IllegalStateException("restore refused");
        var thrown = assertThrows(RuntimeException.class, () -> trial(4, SolveControl.NONE));
        assertSame(refusal, thrown);
        assertArrayEquals(new Throwable[]{rollbackFailure}, thrown.getSuppressed());
        restored(0, 0);
    }

    @Test
    void repeatedRefusalNeverSuppressesItself() {
        refusal = rollbackFailure = new RuntimeException("reservation refused");
        assertSame(refusal, assertThrows(RuntimeException.class, () -> trial(4, SolveControl.NONE)));
        assertEquals(0, refusal.getSuppressed().length);
        restored(0, 0);
    }

    @Test
    void rollbackFailureEscapesAnOrdinaryRejection() {
        rollbackFailure = new IllegalStateException("restore refused");
        assertSame(rollbackFailure, assertThrows(IllegalStateException.class, () -> trial(5.5f, SolveControl.NONE)));
        restored(1, 0);
    }

    @Test
    void aShallowCutStillRejectsTheGradeAndAllowsTheNextTrial() {
        assertNull(trial(5.5f, SolveControl.NONE));
        restored(1, 1);
        assertNotNull(trial(4, SolveControl.NONE));
        assertEquals(CUT, topology.receiver(VICTIM));
        assertEquals(4f, state.z[CUT]);
    }
}
