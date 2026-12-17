package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/**
 * Only the adaptive hierarchy of a fixed-epoch solve reports conditioning work. Keep the
 * original control on the solver and worker pool (including live checkpoints and BaseFlow reuse).
 * Direct graph users and subsequent epochs must not restart the stage.
 */
final class AdaptiveBootstrapProgress implements SolveControl {
    private final SolveControl delegate;
    private int reported;

    AdaptiveBootstrapProgress(SolveControl delegate) {
        this.delegate = delegate;
    }

    @Override public boolean cancelled() { return delegate.cancelled(); }
    @Override public void check() { delegate.check(); }
    @Override public void progress(String stage, double fraction) { delegate.progress(stage, fraction); }
    @Override public void violation(String message) { delegate.violation(message); }

    // Percentages weight the passes, not elapsed time. Publish only whole points on the
    // coordinator, even for millions of leaves. Reusing a completed pass skips its interval.
    void complete(int percent) {
        if (percent <= reported) return;
        reported = percent;
        delegate.progress("conditioning", percent / 100.0);
    }

    static void complete(SolveControl control, int percent) {
        if (control instanceof AdaptiveBootstrapProgress progress) progress.complete(percent);
    }

    static void advance(SolveControl control, int start, int end, long done, long total) {
        if (control instanceof AdaptiveBootstrapProgress progress && progress.reported < end && total > 0) {
            progress.complete(start + (int) ((end - start) * done / total));
        }
    }
}
