package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.concurrent.CancellationException;

/** Never wait for admission from inside an active batch (even on its inline lane). */
final class RegularPoll {
    private final SolveControl control;
    private final Thread coordinator = Thread.currentThread();

    RegularPoll(SolveControl control) {
        this.control = control;
    }

    void check() {
        Thread thread = Thread.currentThread();
        if (thread.isInterrupted()) throw new CancellationException("regular task interrupted");
        if (control instanceof LiveSolveControl live) live.checkpoint(false);
        else if (thread == coordinator) control.check();
    }
}
