package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.LongAdder;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.Material;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.Membership;

import static org.junit.jupiter.api.Assertions.*;

/** The dry material of one composition, with every sample taken in order against the same samples computed ahead. */
class DryAheadTest {
    private static final int WIDTH = 40, SPACING = 4, BATCH = 1024;

    private record Outcome(String rows, String refusal, List<String> calls) {}

    @Test
    void samplesTakenAheadChangeNeitherTheRowsNorAnyOrderedCall() {
        var ordered = new Survey(null, -1);
        var orderedLevels = new Levels(Double.NaN);
        var expected = compile(ordered, orderedLevels, SolveControl.NONE);
        assertNull(expected.refusal);
        assertTrue(ordered.rows > 4 * BATCH, "rows of several batches, " + ordered.rows);
        for (int threads : new int[]{1, 16}) {
            try (var pool = new RowParallel(threads)) {
                var survey = new Survey(pool, -1);
                var levels = new Levels(Double.NaN);
                assertEquals(expected, compile(survey, levels, SolveControl.NONE));
                assertEquals(0, survey.lent);
                assertTrue(survey.recalled > 1 && survey.recalled < survey.opened, survey.recalled + " of " + survey.opened + " loans recalled");
                // The workers' own levels are not counted. The coordinator samples what the peeks did not know or got wrong.
                if (threads > 1) assertTrue(2 * levels.grounds.size() < orderedLevels.grounds.size(),
                    levels.grounds.size() + " of " + orderedLevels.grounds.size() + " levels sampled in order");
            }
        }
    }

    @Test
    void aRefusedReadAndADamagedColumnStopBothWalksAtTheSameCall() {
        var all = new Survey(null, -1);
        var levels = new Levels(Double.NaN);
        compile(all, levels, SolveControl.NONE);
        for (int at : new int[]{0, 3 * BATCH + 7, all.reads - 1, -1}) {
            // The last case reads every height, and one ground in the middle has no level.
            double damaged = at < 0 ? levels.grounds.get(levels.grounds.size() / 2) : Double.NaN;
            var expected = compile(new Survey(null, at), new Levels(damaged), SolveControl.NONE);
            assertNotNull(expected.refusal);
            for (int threads : new int[]{1, 16}) {
                try (var pool = new RowParallel(threads)) {
                    var survey = new Survey(pool, at);
                    assertEquals(expected, compile(survey, new Levels(damaged), SolveControl.NONE));
                    assertTrue(survey.opened > 0);
                    assertEquals(0, survey.lent);
                }
            }
        }
    }

    @Test
    void aCancelledSolveStopsAndReturnsTheCredit() {
        for (int threads : new int[]{1, 16}) {
            try (var pool = new RowParallel(threads)) {
                var survey = new Survey(pool, -1);
                var control = new SolveControl() {
                    @Override public boolean cancelled() { return survey.peeks.sum() > 0; }
                    @Override public void progress(String stage, double fraction) {}
                };
                assertThrows(CancellationException.class, () -> compile(survey, new Levels(Double.NaN), control));
                assertEquals(1, survey.opened);
                assertEquals(0, survey.lent);
            }
        }
    }

    private static final class Levels implements Round6Contracts.Quantizer {
        private final Thread coordinator = Thread.currentThread();
        private final double damaged;
        /** What the coordinator asked for, in order. */
        final List<Double> grounds = new ArrayList<>();

        Levels(double damaged) { this.damaged = damaged; }

        @Override public int solidTopY(double ground) {
            if (Thread.currentThread() == coordinator) grounds.add(ground);
            if (ground == damaged) throw new IllegalStateException("damaged column");
            return (int) ground;
        }

        @Override public int waterTopY(double water) { return (int) Math.floor(water); }
    }

    /** Lends credit like the native survey, and counts as the account of the composition. */
    private static final class Survey implements PublicationSurvey, BlockCompositionAssembly.Lease {
        final RowParallel pool;
        final int refused;
        final Thread coordinator = Thread.currentThread();
        final List<String> calls = new ArrayList<>();
        final LongAdder peeks = new LongAdder();
        int reads, rows, opened, recalled, asked;
        long lent;
        private Runnable withdrawn;

        Survey(RowParallel pool, int refused) {
            this.pool = pool;
            this.refused = refused;
        }

        /** Values differ within a block. A few columns have none. */
        private static double blocks(int x, int z) {
            int place = Math.floorMod(x * 31 + z * 17, 257);
            return place == 0 ? Double.NaN : 96 + (place & 7) / 16.0 + place / 4096.0;
        }

        @Override public void reserveRequired(String part, long bytes) {
            assertSame(coordinator, Thread.currentThread(), part);
            if (bytes <= 0) return;
            assertNotEquals("point-index", part, "dry material reads no membership");
            calls.add("reserve " + part + " " + bytes);
            // Every third request within a loan is one that the account could not cover beside it.
            if (lent != 0 && ++asked % 3 == 0) {
                withdrawn.run();
                lent = 0;
                recalled++;
            }
        }

        @Override public boolean hybrid() { return true; }

        @Override public double height(int x, int z) {
            calls.add("height " + x + " " + z);
            if (reads++ == refused) throw new IllegalStateException("refused at " + x + ", " + z);
            return blocks(x, z);
        }

        @Override public boolean reserve(long bytes) { return true; }
        @Override public void request(int x, int z) {}
        @Override public void prepare() {}
        @Override public void stage(String name) { calls.add("stage " + name); }

        @Override public HeldHeights heldHeights(long fixedBytes, long laneBytes, Runnable withdrawn) {
            if (pool == null) return null;
            assertEquals(0, lent);
            lent = fixedBytes + pool.threads() * laneBytes;
            this.withdrawn = withdrawn;
            opened++;
            return new HeldHeights() {
                @Override public RowParallel rows() { return pool; }
                @Override public int lanes() { return pool.threads(); }

                @Override public double peek(int x, int z) {
                    assertTrue(lent > 0);
                    peeks.increment();
                    int place = Math.floorMod(x * 7 + z * 13, 211);
                    // Unknown here, or other bits than the ordered read: neither may reach the material.
                    return place < 3 ? Double.NaN : place < 6 ? blocks(x, z) + 5 : blocks(x, z);
                }

                @Override public void close() {
                    assertTrue(lent > 0, "closed once");
                    lent = 0;
                }
            };
        }
    }

    private static Outcome compile(Survey survey, Levels levels, SolveControl control) {
        try {
            var facts = BlockCompositionAssembly.compile(form(), state(), survey, levels, control).facts();
            survey.rows = facts.columns().size();
            return new Outcome(Arrays.toString(PackedBlockFactsTest.encoded(facts)), null, survey.calls);
        } catch (CancellationException cancelled) {
            throw cancelled;
        } catch (IllegalStateException refusal) {
            return new Outcome(null, refusal.getMessage(), survey.calls);
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    private static final int COUNT = WIDTH * WIDTH, SLOPE = 34 * WIDTH + 34;

    /** A plain of deposits with two valleys over it, an unowned corner, and two slope nodes of their own. */
    private static StoredForm form() {
        var header = new StoredForm.Header(StoredForm.VERSION, 0, 0, SPACING, WIDTH, WIDTH, 64, new ReadParameters());
        byte[] flags = new byte[COUNT], flags2 = new byte[COUNT], cover = new byte[COUNT];
        float[] laid = new float[COUNT], ground = ground(), dz = new float[COUNT];
        Arrays.fill(flags, (byte) StoredForm.OWNED);
        for (int z = 1; z <= 30; z++) for (int x = 1; x <= 30; x++) {
            int at = z * WIDTH + x;
            laid[at] = dz[at] = 1.5F + (x * 5 + z * 3) % 7 / 4F;
            ground[at] += dz[at];
            flags2[at] = StoredForm.RAISED | StoredForm.DEPOSIT;
        }
        for (int z = 0; z < 6; z++) for (int x = 0; x < 6; x++) flags[z * WIDTH + x] = 0;
        cover[SLOPE] = cover[SLOPE + 1] = 8;
        var tiles = StoredForm.buildTiles(header, dz, ground, flags, new short[COUNT], new byte[COUNT], cover, flags2,
            SparseColumns.of(0f, laid));
        var vectors = ChannelVectors.of(new int[]{0}, new float[0], new float[0], new float[0], new float[0], new float[0],
            new int[0], new int[0], new byte[0], new float[0], new int[0], 0, 0, 1, 1, new int[2], new int[0]);
        var band = new PointMembershipIndex.Band(40, 40, 110, 90, 30, 30);
        return new StoredForm(header, tiles, vectors).withLandformFacts(LandformFacts.of(List.of(),
            List.of(new LandformFacts.ValleyRun(0, 0, 0, 0, 4, Round6Contracts.Valley.CANYON)),
            List.of(new PointMembershipIndex.Entry(Membership.BASIN, 0, 0, band),
                new PointMembershipIndex.Entry(Membership.VALLEY, 0, 0, band)), List.of()));
    }

    private static float[] ground() {
        var ground = new float[COUNT];
        Arrays.fill(ground, 96);
        return ground;
    }

    private static ErosionState state() {
        var land = new byte[COUNT];
        Arrays.fill(land, (byte) 1);
        var state = new ErosionState(new Lattice(WIDTH, WIDTH, SPACING), ground(), land, ground(), ground(), 64);
        state.alluvium = new float[COUNT];
        state.alluvium[SLOPE] = state.alluvium[SLOPE + 1] = 2;
        state.finalSlopeCover = Map.of(SLOPE, new ErosionState.SlopeCover(Material.COLLUVIAL_SLOPE, 2, 96, 2),
            SLOPE + 1, new ErosionState.SlopeCover(Material.TALUS, 2, 96, 2));
        return state;
    }
}
