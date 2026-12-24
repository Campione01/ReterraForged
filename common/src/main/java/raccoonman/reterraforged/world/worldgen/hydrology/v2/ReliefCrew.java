package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/**
 * The lanes of one valley pass and the room they borrow. With one lane all work stays on the coordinator, which waits
 * for admission as usual. With more, the pool runs turns. A turn is short and never waits for admission, so a pause or a
 * smaller allowance takes effect at the next one. In a turn without work a lane may wait for the others until it is
 * {@link #late}. All methods except {@link #terrain} and {@link #late} belong to the coordinator.
 */
final class ReliefCrew {
    interface Task {
        /** One turn on a unit. False when there is more to do: the same lane then goes on with it, maybe on another thread. */
        boolean run(int lane, int unit);
    }

    private static final long TURN_NANOS = 100_000_000L;

    final int lanes;
    /** The control of the pass, for code that runs on a lane. */
    final SolveControl control;
    private final SolveControl owner;
    private final Thread coordinator = Thread.currentThread();
    private final ValleyGradeProjection.Counts stats;
    private final TerraceDrainage.HeightSource[] terrain;
    private final long[] since;
    private long borrowed;

    ReliefCrew(TerraceDrainage.HeightSource source, SolveControl control, ValleyGradeProjection.Counts stats) {
        owner = control;
        this.stats = stats;
        // A source may offer samplers although its base has none. There is a pool only when it has.
        var parallel = stats.pool != null && source instanceof TerraceDrainage.ParallelHeightSource p ? p : null;
        lanes = parallel == null ? 1 : Math.max(1, stats.pool.threads());
        this.control = lanes == 1 ? control : onLanes(new RegularPoll(control));
        since = new long[lanes];
        terrain = new TerraceDrainage.HeightSource[lanes];
        for (int i = 0; i < lanes; i++) terrain[i] = parallel == null ? source : parallel.pointSampler();
    }

    private static SolveControl onLanes(RegularPoll poll) {
        return new SolveControl() {
            @Override public boolean cancelled() { return false; }
            @Override public void progress(String stage, double fraction) {}
            @Override public void check() { poll.check(); }
        };
    }

    TerraceDrainage.HeightSource terrain(int lane) { return terrain[lane]; }

    /** Whether the lane should end its turn at the next good place. */
    boolean late(int lane) { return lanes > 1 && System.nanoTime() - since[lane] > TURN_NANOS; }

    /**
     * Runs all units, begun in order, on at most {@code count} lanes. Returns after the last one. A larger count than the
     * crew has lanes changes nothing, even when the allowance has risen above them since.
     */
    void run(int count, int units, Task task) {
        if (lanes == 1) {
            for (int unit = 0; unit < units; unit++) {
                do owner.check();
                while (!task.run(0, unit));
            }
            return;
        }
        int most = Math.min(Math.min(count, lanes), units);
        var turns = new Turns(most, units, task);
        while (turns.left > 0) {
            owner.check();
            // Every batch ends with a wait for its last turn, so it has several for each lane. Spare turns cost nothing.
            stats.pool.forLanes(most, turns.left + 8 * most, (body, index) -> turns.next());
        }
        stats.workerNs += turns.spent;
    }

    // No more turns run at once than there are lanes, so each finds a free one. It prefers a lane with a unit begun, which
    // need not be the number the pool gives its body.
    private final class Turns {
        private final Task task;
        private final int units;
        private final int[] begun;
        private final boolean[] busy;
        private int next;
        private long spent;
        int left;

        Turns(int count, int units, Task task) {
            this.task = task;
            this.units = left = units;
            begun = new int[count];
            busy = new boolean[count];
            java.util.Arrays.fill(begun, -1);
        }

        void next() {
            int lane = take();
            if (lane < 0) return;
            long start = stats.log && Thread.currentThread() != coordinator ? ValleyGradeProjection.cpu() : -1;
            since[lane] = System.nanoTime();
            boolean finished = false;
            try {
                finished = task.run(lane, begun[lane]);
            } finally {
                giveBack(lane, finished, start < 0 ? 0 : ValleyGradeProjection.cpu() - start);
            }
        }

        private synchronized int take() {
            int free = -1;
            for (int lane = 0; lane < busy.length; lane++) {
                if (busy[lane] || begun[lane] < 0 && free >= 0) continue;
                free = lane;
                if (begun[lane] >= 0) break;
            }
            if (begun[free] < 0 && next == units) return -1;
            if (begun[free] < 0) begun[free] = next++;
            busy[free] = true;
            return free;
        }

        private synchronized void giveBack(int lane, boolean finished, long ns) {
            busy[lane] = false;
            spent += ns;
            if (!finished) return;
            begun[lane] = -1;
            left--;
        }
    }

    void borrow(long bytes) {
        stats.workspace.claim(bytes);
        borrowed += bytes;
    }

    void giveBack(long bytes) {
        stats.workspace.release(bytes);
        borrowed -= bytes;
    }

    void close() { giveBack(borrowed); }
}
