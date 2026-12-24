package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.atomic.AtomicIntegerArray;

import org.junit.jupiter.api.Test;

class StripStepsTest {
    @Test void everyStepFollowsTheOneBeforeItOnItsStripAndBesideIt() {
        for (int workers : new int[] {1, 16}) {
            try (var rows = new RowParallel(workers, null, SolveControl.NONE)) {
                for (int strips : new int[] {1, 2, 7, 64}) {
                    for (int steps : new int[] {1, 2, 6}) {
                        String run = workers + " workers, " + strips + " strips, " + steps + " steps";
                        var done = new AtomicIntegerArray(strips);
                        StripSteps.run(rows, strips, steps, (strip, step) -> {
                            assertEquals(step, done.get(strip), run);
                            for (int near = Math.max(0, strip - 1); near <= Math.min(strips - 1, strip + 1); near++) {
                                int steady = done.get(near);
                                // A strip beside this one can finish the same step, never the next.
                                boolean level = steady == step || near != strip && steady == step + 1;
                                assertTrue(level, run + ", strip " + strip + " beside " + near);
                            }
                            // Neighbours that start too early or late meet a strip that is still at work.
                            if ((strip + step) % 5 == 0) Thread.yield();
                            assertTrue(done.compareAndSet(strip, step, step + 1), run);
                        });
                        for (int s = 0; s < strips; s++) assertEquals(steps, done.get(s), run);
                    }
                }
            }
        }
    }
}
