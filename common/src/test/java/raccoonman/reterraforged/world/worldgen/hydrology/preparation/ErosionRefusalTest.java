package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static org.junit.jupiter.api.Assertions.*;

import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CancellationException;

import org.junit.jupiter.api.Test;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ErosionParameters;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ErosionSolver;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ErosionState;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Lattice;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SolveControl;

class ErosionRefusalTest {
    @Test
    void aRefusedOrCancelledEpochDoesNotRebuildThePreviousDrainage() {
        var account = HeapReservations.shared();
        var denied = account.refusal(0, 8192, 0, account.snapshot());
        assertSame(denied, runUntilFlow(denied));
        assertEquals(0, denied.getStackTrace().length);
        var refusal = new LandmassPreparation.HeapRefusal("epoch", "", new LandmassPreparation.Budget(90),
            8192, 0, true, denied);
        assertSame(refusal, runUntilFlow(refusal));
        var cancel = new CancellationException("test");
        assertSame(cancel, runUntilFlow(cancel).getCause());
        // Every rebuild fails in this solve and would leave its failure here.
        for (var failure : List.of(denied, refusal, cancel)) assertEquals(0, failure.getSuppressed().length);
    }

    @Test
    void anyOtherFailureWinsEvenWhenRestoringThePreviousDrainageFails() {
        var failure = new ArithmeticException("test");
        assertSame(failure, runUntilFlow(failure));
        assertEquals(1, failure.getSuppressed().length);
        assertTrue(failure.getSuppressed()[0].getMessage().contains("stack does not cover"));
    }

    @Test
    void cancellationStillNamesTheFailedStageAndPreservesItsCause() {
        var cancel = new CancellationException("test");
        var stopped = assertInstanceOf(ErosionSolver.EpochCancelled.class, runUntilFlow(cancel));
        assertSame(cancel, stopped.getCause());
        assertEquals(0, stopped.completed);
        assertEquals(Round6Contracts.Stage.FLOW, stopped.stage);
    }

    private static RuntimeException runUntilFlow(RuntimeException refusal) {
        var lattice = new Lattice(10, 9, 12.0);
        var heights = new float[lattice.size];
        var land = new byte[lattice.size];
        var driver = new float[lattice.size];
        Arrays.fill(driver, 1f);
        for (int i = 0; i < land.length; i++) {
            if (!lattice.onBorder(i)) {
                heights[i] = 20f;
                land[i] = 1;
            }
        }
        var state = new ErosionState(lattice, heights, land, driver, driver, 0);
        var parameters = ErosionParameters.builder().set("steps", "15").set("epochFlow", "true")
            .set("strength", "0").set("diffusion", "0").set("threads", "1").build();
        var control = new SolveControl() {
            int stages;
            @Override public void progress(String stage, double fraction) {}
            @Override public boolean cancelled() { return false; }
            @Override public void check() {
                boolean enteringStage = StackWalker.getInstance().walk(frames -> frames.skip(1).findFirst().map(frame ->
                    frame.getClassName().endsWith(".EpochTransaction") && frame.getMethodName().equals("stage")).orElse(false));
                if (enteringStage && ++stages == 5) {
                    // The previous drainage is valid. Make the restore check alone reject its coverage.
                    state.activeCount++;
                    throw refusal;
                }
            }
        };
        return assertThrows(RuntimeException.class, () -> ErosionSolver.run(state, parameters, null, control));
    }
}
