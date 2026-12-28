package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.BitSet;

/** Independent bank trials stop before reading other tributaries. The coordinator publishes one at a time. */
final class CourseTrials {
    interface Trial {
        int river();
        long bytes();
        void prepare(boolean onLane);
        boolean accept();
    }

    static long bytes(int streams, int lanes) {
        return 512 + 2 * AdaptiveLeaves.arrayBytes(8L * capacity(lanes)) + RiverWork.bytes(capacity(lanes))
            + AdaptiveLeaves.arrayBytes(8L * Math.ceilDiv(streams, Long.SIZE));
    }

    private static int capacity(int lanes) { return 4 * lanes; }

    private final RowParallel workers;
    private final long room;
    private final Trial[] tasks;
    private final Throwable[] failures;
    private final BitSet pending;
    private final BitSet refused;
    private long held;
    private int count;

    CourseTrials(RowParallel workers, long room, int streams, BitSet refused) {
        this.workers = workers;
        this.room = room;
        this.tasks = new Trial[capacity(Math.min(streams, workers.threads()))];
        this.failures = new Throwable[tasks.length];
        this.pending = new BitSet(streams);
        this.refused = refused;
    }

    void await(int receiver, int prior) {
        if (pending.get(receiver) || prior >= 0 && pending.get(prior)) publish();
    }

    void add(Trial trial) {
        long bytes = trial.bytes();
        if (count == tasks.length || held + bytes > room) publish();
        if (bytes > room) {
            trial.prepare(false);
            if (!trial.accept()) refused.set(trial.river());
            return;
        }
        held += bytes;
        tasks[count++] = trial;
        pending.set(trial.river());
    }

    void publish() {
        if (count == 0) return;
        // A later survey can fail while an earlier bend still awaits its certificate.
        RiverWork.longest(workers, Math.min(count, workers.threads()), count,
            i -> (int) Math.min(Integer.MAX_VALUE, tasks[i].bytes()), (lane, i) -> {
                try {
                    tasks[i].prepare(true);
                } catch (RuntimeException | Error failure) {
                    failures[i] = failure;
                }
            });
        for (int i = 0; i < count; i++) {
            if (failures[i] instanceof RuntimeException failure) throw failure;
            if (failures[i] instanceof Error failure) throw failure;
            Trial trial = tasks[i];
            if (!trial.accept()) refused.set(trial.river());
            pending.clear(trial.river());
            tasks[i] = null;
        }
        count = 0;
        held = 0;
    }
}
