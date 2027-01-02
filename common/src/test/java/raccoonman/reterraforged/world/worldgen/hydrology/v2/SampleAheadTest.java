package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentHashMap;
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

    /** Every column belongs to one of the chords, and a few to none. */
    private static final class Strip implements SampleAhead.Walk {
        final ConcurrentHashMap<Long, Integer> sampled = new ConcurrentHashMap<>();

        @Override public boolean sample(int x, int z, double raw, BlockSample out) {
            sampled.merge(BlockWindow.key(x, z), 1, Integer::sum);
            out.owned = true;
            out.height = raw + 3 * x - z;
            out.water = (x + z) % 5 == 0 ? Double.NaN : raw;
            out.geometryParameter = x / 256.0;
            out.geometrySegment = Math.floorMod(x, CHORDS);
            out.stream = z;
            out.lake = x - z;
            out.landform = BlockSample.CHANNEL;
            return Math.floorMod(x * 5 + z, 31) != 0;
        }

        @Override public boolean wet(int segment, BlockSample sample) { return sample.geometrySegment == segment; }
    }

    private static final int CHORDS = 12;

    @Test
    void aColumnOfManyChordsIsSampledOnceAndTheWalkGetsEveryHeldOne() {
        for (int threads : new int[]{1, 16}) {
            try (var rows = new RowParallel(threads)) {
                var walk = new Strip();
                var direct = new BlockSample();
                var taken = new BlockSample();
                int[] asked = {0}, held = {0};
                var ahead = SampleAhead.open(new Survey(rows, -1), walk, SolveControl.NONE);
                Runnable packet = () -> {
                    ahead.fill();
                    var own = new Strip();
                    for (int i = 0; i < ahead.count(); i++) {
                        for (int side = -1; side < 4; side++) {
                            int x = ahead.x(i) + (side < 0 ? 0 : ExactProfileAssembly.DX[side]);
                            int z = ahead.z(i) + (side < 0 ? 0 : ExactProfileAssembly.DZ[side]);
                            double blocks = Survey.blocks(x, z);
                            boolean valid = Double.isFinite(blocks) && own.sample(x, z, blocks, direct);
                            if (side < 0 && !(valid && own.wet(ahead.segment(i), direct))) side = 4; // Only a wet one has contacts.
                            if (!Double.isFinite(blocks)) continue;
                            asked[0]++;
                            if (!ahead.holds(x, z, blocks)) continue;
                            held[0]++;
                            assertEquals(valid, ahead.take(taken));
                            if (!valid) continue;
                            assertEquals(direct.height, taken.height);
                            assertEquals(direct.water, taken.water);
                            assertEquals(direct.geometryParameter, taken.geometryParameter);
                            assertEquals(direct.geometrySegment, taken.geometrySegment);
                            assertEquals(direct.stream, taken.stream);
                            assertEquals(direct.lake, taken.lake);
                            assertEquals(direct.landform, taken.landform);
                        }
                    }
                    ahead.clear();
                };
                // The land west and north of zero, where a column's place in the window must not depend on the sign.
                for (int q = 0; q < CHORDS; q++) for (int z = -70; z < 40; z++) for (int x = -90; x < 25; x++) {
                    if (ahead.add(q, x, z)) packet.run();
                }
                packet.run();
                assertTrue(walk.sampled.values().stream().allMatch(n -> n == 1));
                assertTrue(held[0] > 0.96 * asked[0], held[0] + " of " + asked[0]);

                // Two columns of one packet that lie a window apart have one place: the second one is left to the walk.
                ahead.add(0, 1000, 5);
                ahead.add(0, 1128, 5);
                ahead.fill();
                assertTrue(ahead.holds(1000, 5, Survey.blocks(1000, 5)));
                assertFalse(ahead.holds(1128, 5, Survey.blocks(1128, 5)));
                assertFalse(ahead.holds(1000, 5, Survey.blocks(1000, 5) + 1));
                ahead.clear();
                ahead.add(0, 1128, 5);
                ahead.fill();
                assertTrue(ahead.holds(1128, 5, Survey.blocks(1128, 5)));
                assertFalse(ahead.holds(1000, 5, Survey.blocks(1000, 5)));
                ahead.close();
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
