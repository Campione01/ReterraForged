package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Random;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The pages answer what one full column for each of height, source and step answers. */
class FloorRecordTest {
    private static final float[] HEIGHTS = {0f, -0f, 63.25f, -17.5f, 1e-40f, Float.NaN, Float.NEGATIVE_INFINITY};

    private record Columns(float[] heights, int[] sources, int[] steps) {
        Columns(int size) {
            this(new float[size], new int[size], new int[size]);
        }

        void put(int node, float height, int source, int step) {
            heights[node] = height;
            sources[node] = source;
            steps[node] = step;
        }

        void rescale(int node, boolean additive, double baseRise, double sea, double ratio) {
            if (steps[node] == 0) return;
            double old = heights[node];
            heights[node] = additive ? (float) (old + baseRise) : (float) (sea + ratio * (old - sea));
        }

        void verify(FloorRecord record) {
            assertEquals(steps.length, record.size());
            int next = record.next(0, steps.length);
            for (int i = 0; i < steps.length; i++) {
                assertEquals(steps[i], record.step(i), "step at " + i);
                assertEquals(sources[i], record.source(i), "source at " + i);
                assertEquals(Float.floatToRawIntBits(heights[i]), Float.floatToRawIntBits(record.height(i)), "height at " + i);
                if (steps[i] == 0) continue;
                assertEquals(i, next);
                next = record.next(i + 1, steps.length);
            }
            assertEquals(steps.length, next);
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 31, 32, 33, 70_001})
    void anyOrderOfWritesReadsBackLikeFullColumns(int size) {
        var random = new Random(size);
        var record = new FloorRecord(size, 60, 61);
        var columns = new Columns(size);
        columns.verify(record);
        for (int round = 0; round < 6; round++) {
            for (int strip = 0; strip < 40; strip++) {
                int from = random.nextInt(size), to = Math.min(size, from + random.nextInt(90));
                for (int node = from; node < to; node++) {
                    boolean clear = random.nextInt(4) == 0;
                    float height = clear ? 0f : HEIGHTS[random.nextInt(HEIGHTS.length)] + random.nextInt(3) * 0.75f;
                    int source = clear ? 0 : random.nextInt(-1, size), step = clear ? 0 : random.nextInt(62);
                    record.put(node, height, source, step);
                    columns.put(node, height, source, step);
                }
            }
            boolean additive = round % 2 == 0;
            for (int node = 0; node < size; node++) {
                double rise = random.nextDouble() - 0.5;
                record.rescale(node, additive, rise, 63, 1.0625);
                columns.rescale(node, additive, rise, 63, 1.0625);
            }
            columns.verify(record);
        }
        int from = size / 3, to = size - size / 3;
        int first = from;
        while (first < to && columns.steps[first] == 0) first++;
        assertEquals(first, record.next(from, to));
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 16})
    void neighbouringNodesMayBeWrittenByDifferentWorkers(int workers) {
        int size = 300_007, tasks = 64;
        var record = new FloorRecord(size, 60);
        var columns = new Columns(size);
        try (var rows = new RowParallel(workers)) {
            for (int epoch = 1; epoch <= 3; epoch++) {
                int step = epoch;
                // Every page is shared by half of the tasks, and later epochs add pages between the first ones.
                rows.forTasks(tasks, task -> {
                    for (int node = task; node < size; node += tasks) {
                        if ((node >>> 7) % (5 - step) == 0) record.put(node, node * 0.5f + step, size - 1 - node, step);
                    }
                });
                for (int node = 0; node < size; node++) {
                    if ((node >>> 7) % (5 - step) == 0) columns.put(node, node * 0.5f + step, size - 1 - node, step);
                }
                columns.verify(record);
            }
        }
    }

    @Test
    void aFullRecordStaysBelowTheNineBytesPerNodeOfItsAdmission() {
        int size = 200_003;
        var record = new FloorRecord(size, 60, 61);
        assertTrue(record.retainedBytes() <= size / 7, "empty " + record.retainedBytes());
        for (int node = size - 1; node >= 0; node--) record.put(node, 70f, node, 61);
        assertTrue(record.retainedBytes() <= 9L * size, "full " + record.retainedBytes());
    }

    @Test
    void theLargestLatticeKeepsItsSourcesBesideTheStepsOfAnEpochRun() {
        int size = 24 << 20;
        var record = new FloorRecord(size, 60, 61);
        record.put(size - 1, 80f, size - 1, 61);
        record.put(0, 81f, -1, 61);
        assertEquals(size - 1, record.source(size - 1));
        assertEquals(61, record.step(size - 1));
        assertEquals(-1, record.source(0));
        assertEquals(61, record.step(0));
        assertTrue(record.retainedBytes() < size, "two floors " + record.retainedBytes());
    }

    @Test
    void longRunsOnLargeLatticesKeepTheirStepsApart() {
        int size = 1 << 23;
        var record = new FloorRecord(size, 300);
        record.put(size - 1, 80f, size - 1, 300);
        record.put(5000, 0f, 0, 299);
        record.put(4, 81f, -1, 256);
        assertEquals(4, record.next(0, size));
        assertEquals(5000, record.next(5, size));
        assertEquals(size - 1, record.next(5001, size));
        assertEquals(300, record.step(size - 1));
        assertEquals(size - 1, record.source(size - 1));
        assertEquals(256, record.step(4));
        assertEquals(-1, record.source(4));
        record.rescale(5000, true, 2.5, 63, 1);
        assertEquals(2.5f, record.height(5000));
        assertEquals(299, record.step(5000));
    }

    @Test
    void valuesThatDoNotFitAreRefusedAndChangeNothing() {
        int size = 1 << 20;
        var record = new FloorRecord(size, 60);
        record.put(7, 64f, 9, 3);
        assertThrows(IllegalArgumentException.class, () -> record.put(7, 1f, size, 4));
        assertThrows(IllegalArgumentException.class, () -> record.put(7, 1f, -2, 4));
        assertThrows(IllegalArgumentException.class, () -> record.put(7, 1f, 9, 1 << 11));
        assertThrows(IllegalArgumentException.class, () -> record.put(7, 1f, 9, -1));
        assertThrows(IndexOutOfBoundsException.class, () -> record.put(size, 1f, 9, 4));
        assertEquals(64f, record.height(7));
        assertEquals(9, record.source(7));
        assertEquals(3, record.step(7));
    }
}
