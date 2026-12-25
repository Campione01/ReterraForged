package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/**
 * Cooperative admission for a solve whose worker allowance can change without restarting it. Progress callbacks retain
 * {@link SolveControl}'s solving-thread contract; nonblocking checkpoints and {@link #threadPriority()} are thread-safe.
 */
public interface LiveSolveControl extends SolveControl {
    /**
     * Checks cancellation and returns the current positive worker allowance, or zero when this computation must yield.
     * With {@code await == false}, this is a nonblocking probe, including on a worker immediately before a band or task.
     * With {@code await == true}, only a coordinator with no outstanding parallel work may call: it acknowledges quiescence
     * and waits for admission, returning a positive allowance or throwing {@link java.util.concurrent.CancellationException}.
     * A pause is not cancellation, and cancellation must wake a waiting checkpoint.
     */
    int checkpoint(boolean await);

    /** Java thread priority, from {@link Thread#MIN_PRIORITY} to {@link Thread#MAX_PRIORITY}, for owned solve workers. */
    int threadPriority();

    @Override
    default void check() {
        if (checkpoint(true) < 1) throw new IllegalStateException("A waiting solve checkpoint must admit work");
    }
}
