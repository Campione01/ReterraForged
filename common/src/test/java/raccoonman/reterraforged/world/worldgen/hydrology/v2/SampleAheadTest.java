package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.LongAdder;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** The measurement of one compile, with every sample taken in order against the same samples computed ahead. */
class SampleAheadTest {
    private record Outcome(List<BlockFacts.Column> columns, String refusal, List<String> calls) {}

    @Test
    void samplesTakenAheadChangeNeitherTheColumnsNorAnyOrderedCall() {
        var expected = compile(new Survey(null, -1), SolveControl.NONE);
        assertNull(expected.refusal);
        assertTrue(expected.columns.stream().filter(c -> c.section() != null).count() > 40);
        assertTrue(expected.calls.stream().anyMatch(c -> c.startsWith("consume")));
        for (int threads : new int[]{1, 16}) {
            try (var rows = new RowParallel(threads)) {
                var survey = new Survey(rows, -1);
                assertEquals(expected, compile(survey, SolveControl.NONE));
                assertTrue(survey.peeks.sum() > 0);
                assertEquals(1, survey.closed);
            }
        }
    }

    @Test
    void aRefusedReadStopsBothWalksAtTheSameCall() {
        var all = new Survey(null, -1);
        compile(all, SolveControl.NONE);
        for (int at : new int[]{0, all.reads / 2, all.reads - 1}) {
            var expected = compile(new Survey(null, at), SolveControl.NONE);
            assertNotNull(expected.refusal);
            for (int threads : new int[]{1, 16}) {
                try (var rows = new RowParallel(threads)) {
                    var survey = new Survey(rows, at);
                    assertEquals(expected, compile(survey, SolveControl.NONE));
                    assertEquals(1, survey.closed);
                }
            }
        }
    }

    @Test
    void aCancelledSolveStopsAndReturnsTheHeights() {
        for (int threads : new int[]{1, 16}) {
            try (var rows = new RowParallel(threads)) {
                var survey = new Survey(rows, -1);
                var control = new SolveControl() {
                    @Override public boolean cancelled() { return survey.peeks.sum() > 0; }
                    @Override public void progress(String stage, double fraction) {}
                };
                assertThrows(CancellationException.class, () -> compile(survey, control));
                assertEquals(1, survey.closed);
            }
        }
    }

    @Test
    void aReadThatNeedsTheRoomEndsTheSamplesAndTheRestIsWalkedInOrder() {
        var all = new Survey(null, -1);
        var expected = compile(all, SolveControl.NONE);
        try (var rows = new RowParallel(4)) {
            for (int at : new int[]{0, all.reads / 2, all.reads - 1}) {
                var survey = new Survey(rows, -1);
                survey.withdrawAt = at;
                assertEquals(expected, compile(survey, SolveControl.NONE));
                assertEquals(1, survey.closed);
                assertEquals(survey.peeksAtWithdrawal, survey.peeks.sum());
            }
        }
    }

    private static final class Survey implements PublicationSurvey {
        final RowParallel rows;
        final int refused;
        final List<String> calls = new ArrayList<>();
        final LongAdder peeks = new LongAdder();
        int reads, closed;
        /** The ordered read, from zero, that takes the heights back. */
        int withdrawAt = -1;
        long peeksAtWithdrawal;
        private Runnable withdrawn;
        private HeldHeights open;

        Survey(RowParallel rows, int refused) {
            this.rows = rows;
            this.refused = refused;
        }

        /** Values differ within a block. A few columns have none. */
        private static double blocks(int x, int z) {
            int place = Math.floorMod(x * 31 + z * 17, 257);
            return place == 0 ? Double.NaN : 96 + (place & 7) / 16.0;
        }

        private double read(String kind, int x, int z) {
            calls.add(kind + " " + x + " " + z);
            if (reads == withdrawAt) {
                withdrawn.run();
                open.close();
                peeksAtWithdrawal = peeks.sum();
            }
            if (reads++ == refused) throw new IllegalStateException("refused at " + x + ", " + z);
            return blocks(x, z);
        }

        @Override public boolean hybrid() { return true; }
        @Override public double height(int x, int z) { return read("height", x, z); }

        @Override public double candidateHeight(int x, int z, Probe probe) {
            double value = read("candidate", x, z);
            probe.pending = (x + z & 1) == 0 ? value : Double.NaN;
            return value;
        }

        @Override public void consumeCandidate(int x, int z, double blocks) { calls.add("consume " + x + " " + z + " " + blocks); }
        @Override public boolean finiteHeight(int x, int z) { return true; }
        @Override public boolean reserve(long bytes) { return true; }
        @Override public void request(int x, int z) {}
        @Override public void prepare() {}
        @Override public void stage(String name) { calls.add("stage " + name); }

        @Override public HeldHeights heldHeights(long fixedBytes, long laneBytes, Runnable withdrawn) {
            assertTrue(fixedBytes > 0 && laneBytes > 0);
            this.withdrawn = withdrawn;
            return open = rows == null ? null : new HeldHeights() {
                @Override public RowParallel rows() { return rows; }
                @Override public int lanes() { return rows.threads(); }

                @Override public double peek(int x, int z) {
                    peeks.increment();
                    int place = Math.floorMod(x * 7 + z * 13, 211);
                    // Unknown here, or other bits than the ordered read: neither may reach the measurement.
                    return place < 3 ? Double.NaN : place < 6 ? blocks(x, z) + 5 : blocks(x, z);
                }

                @Override public void close() { closed++; }
            };
        }
    }

    private static Outcome compile(Survey survey, SolveControl control) {
        try {
            return new Outcome(SectionRaysTest.columns(survey, control), null, survey.calls);
        } catch (CancellationException cancelled) {
            throw cancelled;
        } catch (IllegalStateException refusal) {
            return new Outcome(null, refusal.getMessage(), survey.calls);
        }
    }
}
