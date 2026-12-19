package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.Arrays;
import java.util.concurrent.CancellationException;
import org.junit.jupiter.api.Test;

class EpochSlopeRelaxationCancellationTest {
    @Test void selectionPollsEvenWhenAllInteriorNodesAreRejected() {
        checkScans(1, 2);
    }

    @Test void compactionPollsEvenWhenEverySlotIsDiscarded() {
        checkScans(2, 4);
    }

    private static void checkScans(int threads, int expectedChecks) {
        // 69,598 interior nodes. Every multiple of 65,536 falls in the excluded first column.
        var grid = new Lattice(4096, 19, 1);
        var mask = new EpochWriteMask();
        for (int row = 1; row < grid.height - 1; row++) {
            mask.land().set(row * grid.width + 1, (row + 1) * grid.width - 1);
        }
        byte[] land = new byte[grid.size];
        Arrays.fill(land, (byte) 1);
        float[] ones = new float[grid.size];
        Arrays.fill(ones, 1f);
        var state = new ErosionState(grid, new float[grid.size], land, ones, ones, 0);
        var flow = new FlowRouting(grid);
        Arrays.fill(flow.receiver, -1);
        var params = ErosionParameters.builder().build();
        var control = new Polls();
        var proposal = new EpochTransaction(state, new EpochDrainage(state, flow), params, control, null);
        var slopes = new EpochSlopeRelaxation(grid, false, mask);
        // Only the proposal polls this control. No eligible node reaches diffusion.
        try (var workers = new RowParallel(threads)) {
            slopes.apply(state, flow, params, proposal, workers);
            assertEquals(expectedChecks, control.checks);
            control.checks = 0;
            control.cancelAt = expectedChecks;
            assertThrows(CancellationException.class, () -> slopes.apply(state, flow, params, proposal, workers));
        }
    }

    private static final class Polls implements SolveControl {
        int checks;
        int cancelAt;

        @Override public boolean cancelled() { return ++checks == cancelAt; }
        @Override public void progress(String stage, double fraction) {}
    }
}
