package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.concurrent.atomic.AtomicIntegerArray;

/**
 * Several steps over neighbouring strips in one batch of tasks. A step may read what its own strip and the two beside it left
 * one step before, and nothing that they write during the same step. No worker waits for strips that are far away.
 */
final class StripSteps {
    @FunctionalInterface interface Step { void run(int strip, int step); }

    private StripSteps() {}

    /** Coordinator only. Runs steps 0 to {@code steps} in order on each of the strips 0 to {@code strips}. */
    static void run(RowParallel workers, int strips, int steps, Step task) {
        var missing = new AtomicIntegerArray(Math.multiplyExact(strips, steps));
        for (int at = strips; at < missing.length(); at++) {
            int strip = at % strips;
            missing.setPlain(at, 1 + Math.min(strip, 1) + Math.min(strips - 1 - strip, 1));
        }
        workers.forTasks(strips, first -> {
            // A worker goes on with the steps that only waited for it. Each adds at most three and takes one away.
            int[] ready = new int[2 * steps + 1];
            int size = 1;
            ready[0] = first;
            while (size > 0) {
                int at = ready[--size], strip = at % strips, step = at / strips;
                task.run(strip, step);
                if (step + 1 == steps) continue;
                for (int s = Math.min(strip + 1, strips - 1); s >= Math.max(strip - 1, 0); s--) {
                    int next = at - strip + strips + s;
                    if (missing.decrementAndGet(next) == 0) ready[size++] = next;
                }
            }
        });
    }
}
