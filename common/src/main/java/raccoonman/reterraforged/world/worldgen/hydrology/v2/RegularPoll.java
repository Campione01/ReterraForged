package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.concurrent.CancellationException;

/** Never wait for admission from inside an active batch (even on its inline lane). */
final class RegularPoll {
    private final SolveControl control;
    // Resolved once. All workers share the class of the control, and an interface test may write to its header.
    private final LiveSolveControl live;
    private final Thread coordinator = Thread.currentThread();

    RegularPoll(SolveControl control) {
        this.control = control;
        live = control instanceof LiveSolveControl shared ? shared : null;
    }

    void check() {
        Thread thread = Thread.currentThread();
        if (thread.isInterrupted()) throw new CancellationException("regular task interrupted");
        if (live != null) live.checkpoint(false);
        else if (thread == coordinator) control.check();
    }
}
