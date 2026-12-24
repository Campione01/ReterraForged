package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/** The control of a background solve for tests. Like the scheduler it lets only the thread of the solve wait. */
abstract class LiveAllowance implements LiveSolveControl {
    private final Thread owner = Thread.currentThread();

    /** Workers allowed at this probe. Zero is a pause, which a waiting solve sits out: then the answer is above zero. */
    abstract int allowance(boolean await);

    @Override public final int checkpoint(boolean await) {
        if (await && Thread.currentThread() != owner) throw new IllegalStateException("only the coordinator may wait");
        return allowance(await);
    }

    @Override public int threadPriority() { return Thread.NORM_PRIORITY; }
    @Override public boolean cancelled() { return false; }
    @Override public void progress(String stage, double fraction) {}
}
