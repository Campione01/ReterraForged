package raccoonman.reterraforged.world.worldgen.util;

import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.LongAccumulator;
import java.util.concurrent.atomic.LongAdder;

import raccoonman.reterraforged.config.WorldgenOptions;

/** FTF #132 metrics, owned by a single integrated or dedicated server, never by the process.
 * Counts successful noise fills, not disk loads. Stage time is elapsed time, not CPU time. */
public final class WorldGenTracker {
    public interface Host {
        WorldGenTracker reterraforged$metrics();
    }

    /** A protochunk carries its own timing across worker changes without a global position map. */
    public interface Sample {
        void reterraforged$startFill(long nanos);
        long reterraforged$fillStart();
    }

    public enum Stage { STRUCTURES, NOISE, SURFACE, FEATURES }

    private final LongAdder[] elapsed = { new LongAdder(), new LongAdder(), new LongAdder(), new LongAdder() };
    private final LongAdder chunks = new LongAdder();
    private final LongAdder failures = new LongAdder();
    private final LongAdder requestedNoiseCells = new LongAdder();
    private final LongAdder skippedNoiseCells = new LongAdder();
    private final AtomicInteger active = new AtomicInteger();
    private final AtomicInteger peak = new AtomicInteger();
    private final LongAccumulator first = new LongAccumulator(Long::min, Long.MAX_VALUE);
    private final LongAccumulator last = new LongAccumulator(Long::max, Long.MIN_VALUE);
    private final AtomicBoolean reported = new AtomicBoolean();
    private final AtomicLong firstExploration = new AtomicLong(-1);
    private final AtomicLong firstJoin = new AtomicLong(Long.MAX_VALUE);
    private volatile long spawnAreaNanos = -1;
    private volatile long startupNanos = -1;
    private final long created = System.nanoTime();

    public static WorldGenTracker of(Object server) {
        return server instanceof Host host ? host.reterraforged$metrics() : null;
    }

    public void playerJoined() { firstJoin.compareAndSet(Long.MAX_VALUE, System.nanoTime()); }
    public void serverReady() { startupNanos = System.nanoTime() - created; }
    public void preparedSpawn(long nanos) { spawnAreaNanos = nanos; }

    /** Records vertical noise cells requested and skipped by terrain-aware fill clipping. */
    public void recordNoiseCellCounts(int requested, int executed) {
        if (requested <= 0 || executed < 0 || executed > requested) return;
        requestedNoiseCells.add(requested);
        skippedNoiseCells.add(requested - executed);
    }

    public long requestedNoiseCells() { return requestedNoiseCells.sum(); }
    public long skippedNoiseCells() { return skippedNoiseCells.sum(); }

    public long begin() {
        int count = active.incrementAndGet();
        peak.accumulateAndGet(count, Math::max);
        return System.nanoTime();
    }

    public void end(Stage stage, long start, boolean success, Object chunk) {
        long now = System.nanoTime();
        active.decrementAndGet();
        if (!success) {
            failures.increment();
            return;
        }
        first.accumulate(start);
        last.accumulate(now);
        elapsed[stage.ordinal()].add(now - start);
        if (stage == Stage.NOISE) {
            chunks.increment();
            if (start >= firstJoin.get() && firstExploration.get() < 0 && chunk instanceof Sample sample) {
                sample.reterraforged$startFill(start);
            }
        } else if (stage == Stage.FEATURES && firstExploration.get() < 0 && chunk instanceof Sample sample) {
            long fill = sample.reterraforged$fillStart();
            if (fill != 0 && now >= fill) firstExploration.compareAndSet(-1, now - fill);
        }
    }

    private static String millis(long nanos) {
        return nanos < 0 ? "n/a" : String.format(Locale.ROOT, "%.3f", nanos / 1e6);
    }

    /** Called after the server's chunk sources close while the logger is still alive. */
    public String finish() {
        if (!reported.compareAndSet(false, true)) return null;
        long count = chunks.sum();
        long total = 0;
        StringBuilder stages = new StringBuilder();
        for (Stage stage : Stage.values()) {
            long nanos = elapsed[stage.ordinal()].sum();
            total += nanos;
            stages.append(' ').append(stage).append('=').append(millis(nanos));
        }
        int threads = peak.get();
        long wall = first.get() == Long.MAX_VALUE ? 0 : last.get() - first.get();
        double perThread = total > 0 ? count * 1e9 / total : 0;
        double actual = wall > 0 ? count * 1e9 / wall : 0;
        double ideal = perThread * threads;
        return String.format(Locale.ROOT, """
                ReTerraForged Native World Gen Performance Report
                 Total Chunks Generated   : %d
                 Total Thread Time Spent  : %s ms
                 Thread Time Per Chunk    : %.2f ms
                 Chunks per Thread Second : %.2f
                 Peak Threads In Use      : %d
                 Wall Clock Time          : %s ms
                 Real Chunks Per Second   : %.2f
                 Theoretical Max/Second   : %.2f
                 Parallel Efficiency      : %.1f%%
                 Scope: successful noise fills, all dimensions; elapsed stage times, wall includes idle gaps
                 Stage ms:%s failed=%d inFlight=%d
                 serverInitToReadyMs=%s spawnAreaGenerationMs=%s firstPostJoinNoiseToFeaturesMs=%s
                 terrainAwareNoiseCellsSkipped=%d/%d (%.2f%%)
                 %s""", count, millis(total), count > 0 ? total / 1e6 / count : 0, perThread, threads,
                millis(wall), actual, ideal, ideal > 0 ? actual * 100 / ideal : 0, stages, failures.sum(), active.get(),
                millis(startupNanos), millis(spawnAreaNanos), millis(firstExploration.get()),
                skippedNoiseCells(), requestedNoiseCells(), requestedNoiseCells() > 0 ? skippedNoiseCells() * 100.0 / requestedNoiseCells() : 0.0,
                WorldgenOptions.summary());
    }
}
