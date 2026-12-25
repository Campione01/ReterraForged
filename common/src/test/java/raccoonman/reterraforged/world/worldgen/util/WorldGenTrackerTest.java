package raccoonman.reterraforged.world.worldgen.util;

import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import raccoonman.reterraforged.world.worldgen.util.WorldGenTracker.Stage;

import static org.junit.jupiter.api.Assertions.*;

class WorldGenTrackerTest {
    @Test
    void emptySessionsAndFailuresHaveFiniteMetricsAndReportOnce() {
        WorldGenTracker tracker = new WorldGenTracker();
        tracker.end(Stage.NOISE, tracker.begin(), false, null);
        String report = tracker.finish();
        assertTrue(report.contains("Total Chunks Generated   : 0"));
        assertTrue(report.contains("failed=1 inFlight=0"));
        assertTrue(report.contains("firstPostJoinNoiseToFeaturesMs=n/a"));
        assertFalse(report.contains("NaN") || report.contains("Infinity"));
        assertNull(tracker.finish());
        assertTrue(new WorldGenTracker().finish().contains("Peak Threads In Use      : 0"));
    }

    @Test
    void parallelStageCountsAreIsolatedAndOnlyNoiseCountsChunks() throws Exception {
        WorldGenTracker tracker = new WorldGenTracker();
        CyclicBarrier barrier = new CyclicBarrier(4);
        try (var pool = Executors.newFixedThreadPool(4)) {
            Future<?>[] tasks = new Future<?>[4];
            for (int i = 0; i < tasks.length; i++) {
                tasks[i] = pool.submit(() -> {
                    long now = tracker.begin();
                    barrier.await();
                    tracker.end(Stage.NOISE, now, true, null);
                    tracker.end(Stage.SURFACE, tracker.begin(), true, null);
                    return null;
                });
            }
            for (Future<?> task : tasks) task.get();
        }
        String report = tracker.finish();
        assertTrue(report.contains("Peak Threads In Use      : 4"));
        assertTrue(report.contains("Total Chunks Generated   : 4"));
        assertTrue(report.contains("failed=0 inFlight=0"));
    }

    @Test
    void firstPostJoinMeasurementPairsStagesOnTheSameChunk() {
        class Chunk implements WorldGenTracker.Sample {
            long start;
            public void reterraforged$startFill(long value) { start = value; }
            public long reterraforged$fillStart() { return start; }
        }
        Chunk a = new Chunk(), b = new Chunk();
        WorldGenTracker tracker = new WorldGenTracker();
        tracker.end(Stage.NOISE, tracker.begin(), true, a);
        tracker.playerJoined();
        tracker.end(Stage.NOISE, tracker.begin(), true, b);
        tracker.end(Stage.FEATURES, tracker.begin(), true, a);
        assertEquals(0, a.start);
        assertNotEquals(0, b.start);
        tracker.end(Stage.FEATURES, tracker.begin(), true, b);
        tracker.preparedSpawn(3_500_000);
        String report = tracker.finish();
        assertTrue(report.contains("spawnAreaGenerationMs=3.500"));
        assertFalse(report.contains("firstPostJoinNoiseToFeaturesMs=n/a"));
    }
}
