package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.Logger;
import org.apache.logging.log4j.core.appender.AbstractAppender;
import org.apache.logging.log4j.core.config.Property;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.ProductionBatches;
import static org.junit.jupiter.api.Assertions.*;

class ValleyReliefParityTest {
    private static final int STRIDE = 24, WIDTH = 8 * STRIDE, FIRST = 8 * WIDTH + 8;

    @Test void progressivePanelsMatchLegacyBitsJournalAndReplay() {
        var reference = new ReliefPairs(false);
        reference.settle(1, true);
        var expected = reference.stats.capture.book.relief();
        assertNotNull(expected);
        assertTrue(reference.in.dz()[FIRST] > -36);
        assertTrue(reference.in.dz()[FIRST + 1] > -36);
        assertTrue(reference.in.dz()[FIRST + STRIDE] > -36);
        assertTrue(Arrays.stream(expected.queries()).anyMatch(node -> node < 0));
        assertEquals(FIRST, expected.queries()[0]);

        for (int workers : new int[]{1, 2, 4, 8, 16}) {
            String label = "workers=" + workers;
            var run = new ReliefPairs(false);
            var in = run.in;
            float[] dz = in.dz().clone(), beds = in.floor().clone();
            run.settle(workers, false);
            assertTrue(run.stats.reliefCaptured, label);
            assertFalse(run.stats.reliefReplayed, label);
            var actual = run.stats.capture.book.relief();
            assertNotNull(actual, label);
            assertArrayEquals(expected.key(), actual.key(), label);
            assertArrayEquals(expected.nodes(), actual.nodes(), label);
            assertArrayEquals(expected.before(), actual.before(), label);
            assertArrayEquals(expected.after(), actual.after(), label);
            assertArrayEquals(expected.queries(), actual.queries(), label);
            assertEquals(reference.stats.journalPeak, run.stats.journalPeak, label);
            assertEquals(reference.stats.memoBytes(), run.stats.memoBytes(), label);
            assertArrayEquals(bits(reference.in.dz()), bits(in.dz()), label);
            assertArrayEquals(bits(reference.in.floor()), bits(in.floor()), label);

            System.arraycopy(dz, 0, in.dz(), 0, dz.length);
            System.arraycopy(beds, 0, in.floor(), 0, beds.length);
            var replay = new ValleyGradeProjection.Counts();
            replay.previous = run.stats.capture;
            try {
                ValleyRelief.settle(in, run.read, (x, z) -> fail("resampled during replay " + label), 0, 0, replay);
            } finally {
                replay.workspace.close();
            }
            assertTrue(replay.reliefReplayed, label);
            assertArrayEquals(bits(reference.in.dz()), bits(in.dz()), label);
            assertArrayEquals(bits(reference.in.floor()), bits(in.floor()), label);
            assertArrayEquals(bits(beds), bits(in.state().z), label);
        }
    }

    @Test void cancellationRestoresEarlierPanelsAndTheCurrentTrial() {
        var run = new ReliefPairs(true);
        int[] dz = bits(run.in.dz()), beds = bits(run.in.floor()), physical = bits(run.in.state().z);
        long bytes = run.stats.memoBytes();
        assertThrows(CancellationException.class, () -> run.settle(4, false));
        assertTrue(run.sawSecondTrial);
        assertArrayEquals(dz, bits(run.in.dz()));
        assertArrayEquals(beds, bits(run.in.floor()));
        assertArrayEquals(physical, bits(run.in.state().z));
        assertFalse(run.stats.reliefCaptured);
        assertNull(run.stats.capture.book.relief());
        assertEquals(bytes, run.stats.memoBytes());
    }

    @Test void widePanelBorrowsTheLaneBudgetAfterTheBarrier() {
        // The dry trough crosses the first two panel rims but stops inside
        // the last one. Only the centre knot may be recovered.
        int width = 139, centre = width * width / 2;
        long serialPeak = 0;
        int[] expected = null;
        for (int workers : new int[]{0, 1, 16}) {
            boolean legacy = workers == 0;
            var grid = new Lattice(width, width, 8);
            float[] raw = new float[grid.size], dz = new float[grid.size];
            byte[] flags = new byte[grid.size], extra = new byte[grid.size];
            Arrays.fill(raw, 160);
            Arrays.fill(flags, (byte) StoredForm.OWNED);
            Arrays.fill(extra, (byte) StoredForm.WRITE_SUPPORT);
            var state = new ErosionState(grid, raw, flags.clone(), raw, raw, 62);
            var mask = state.epochWriteMask = new EpochWriteMask(grid.size);
            mask.begin(grid.size);
            mask.land().set(centre);
            mask.commit();
            mask.finish(new int[grid.size]);
            for (int z = -54; z <= 54; z++) {
                int row = centre + z * width;
                Arrays.fill(dz, row - 4, row + 5, -30);
            }
            flags[centre] |= StoredForm.WALL;
            state.z[centre] = 130;
            var input = new ValleyGradeProjection.Inputs(state, new FlowRouting(grid), dz,
                state.z.clone(), flags, extra, SolveControl.NONE, new BitSet());
            var base = new TerraceDrainage.ParallelHeightSource() {
                @Override public float height(int x, int z) { return 160; }
                @Override public TerraceDrainage.HeightSource pointSampler() { return this; }
            };
            var stats = new ValleyGradeProjection.Counts();
            long[] grant = {0};
            stats.workspace = new ValleyGradeProjection.Workspace(new BlockCompositionAssembly.Lease() {
                @Override public void reserveRequired(String name, long bytes) { grant[0] += bytes; }
            });
            try (var pool = workers < 2 ? null : new RowParallel(workers, null, input.control())) {
                stats.pool = pool;
                if (legacy) LegacyRelief.settle(input, new ReadParameters(), base, 0, 0, stats);
                else ValleyRelief.settle(input, new ReadParameters(), base, 0, 0, stats);
                assertTrue(dz[centre] > -30);
                if (legacy) expected = bits(dz);
                else assertArrayEquals(expected, bits(dz));
                if (workers == 1) {
                    serialPeak = grant[0];
                    assertTrue(serialPeak >= ReliefPanel.bytes(768, 8, 0));
                } else if (!legacy) {
                    // Batch bookkeeping may round up by one workspace page,
                    // but no lane-private section may overlap the full panel.
                    assertTrue(grant[0] <= serialPeak + (1L << 20), "parallel grant=" + grant[0]);
                    System.out.println("WIDE_PANEL serial=" + serialPeak + " parallel=" + grant[0]);
                }
            } finally {
                stats.workspace.close();
            }
            assertEquals(0, grant[0]);
        }
    }

    // Long chains (3, 107), many trials on one panel (133), native proofs and corrections on the middle panel (132).
    @ParameterizedTest
    @ValueSource(longs = {3, 107, 133, 132})
    void overlappingHollowsMatchLegacy(long seed) {
        var hollows = new Hollows(seed);
        var expected = hollows.settle(1, null, SolveControl.NONE, true);
        assertNotNull(expected.receipt);
        assertTrue(expected.receipt.nodes().length > 0);
        for (int workers : new int[]{1, 16}) {
            expected.assertSame(hollows.settle(workers, null, SolveControl.NONE, false), "workers=" + workers);
        }
    }

    @Test void aPanelWithoutTrialsLeftKeepsItsAcceptedRows() {
        var hollows = new Hollows(133);
        var whole = hollows.settle(1, null, SolveControl.NONE, true);
        hollows.trials = 3;
        var expected = hollows.settle(1, null, SolveControl.NONE, true);
        assertTrue(expected.receipt.nodes().length > 0);
        assertFalse(Arrays.equals(whole.dz, expected.dz), "no panel has used up its trials");
        var ended = limits(() -> expected.assertSame(hollows.settle(1, null, SolveControl.NONE, false), "one worker"));
        assertFalse(ended.isEmpty());
        String form = "DEBUG .* landmass=" + hollows.ox + "," + hollows.oz
            + " x=-?\\d+ z=-?\\d+ radius=\\d+ trials=\\d+";
        for (String line : ended) {
            assertTrue(line.matches(form), line);
            assertTrue(Integer.parseInt(line.substring(line.lastIndexOf('=') + 1)) >= hollows.trials, line);
        }
        var again = limits(() -> expected.assertSame(hollows.settle(16, null, SolveControl.NONE, false), "16 workers"));
        assertEquals(ended, again);
        hollows.trials = ReliefPanel.TRIALS;
        var none = limits(() -> whole.assertSame(hollows.settle(1, null, SolveControl.NONE, false), "whole"));
        assertEquals(List.of(), none);
    }

    /** What the log says about panels that the limit of trials has ended, each line with its level. */
    private static List<String> limits(Runnable run) {
        var logger = (Logger) LogManager.getLogger("ReTerraForged");
        var lines = new ArrayList<String>();
        var appender = new AbstractAppender("ReliefLimits", null, null, true, Property.EMPTY_ARRAY) {
            @Override public void append(LogEvent event) {
                String text = event.getMessage().getFormattedMessage();
                if (text.startsWith("Relief panel ended by the limit")) lines.add(event.getLevel() + " " + text);
            }
        };
        appender.start();
        var level = logger.getLevel();
        logger.addAppender(appender);
        logger.setLevel(Level.DEBUG);
        try {
            run.run();
        } finally {
            logger.removeAppender(appender);
            logger.setLevel(level);
            appender.stop();
        }
        return lines;
    }

    // The scan has settled the later site, then the correction of the earlier one raises a sill near the rim of its
    // panel. A window that reckons with a shorter reach keeps the old answer.
    @Test void aCorrectionFarAwayBringsASettledSiteBack() {
        var trench = new Hollows(new Random(1270), 34);
        trench.settle(1, null, SolveControl.NONE, true).assertSame(trench.settle(1, null, SolveControl.NONE, false), "one worker");
    }

    /** The background solve of a running game, through the pool that production uses. */
    @Test void pausesAndAMovingAllowanceChangeNoBit() {
        int[] allowances = {7, 2, 0, 1, 16, 3, 0, 5};
        var probes = new AtomicInteger();
        var pauses = new AtomicInteger();
        var live = new LiveAllowance() {
            @Override int allowance(boolean await) {
                int now = allowances[Math.floorMod(probes.getAndIncrement() / 11, allowances.length)];
                if (!await || now > 0) return now;
                pauses.incrementAndGet();
                return 1;
            }
        };
        var hollows = new Hollows(132);
        var expected = hollows.settle(1, null, SolveControl.NONE, false);
        expected.assertSame(hollows.settle(8, ProductionBatches.of(live), live, false), "moving allowance");
        assertTrue(pauses.get() > 0);
    }

    /** Whole, with few tiles, and with a pause at every chance, against the old scan and the dense panel. */
    @ParameterizedTest
    @ValueSource(longs = {3, 107, 133, 132})
    void scansAnswerAsBefore(long seed) {
        var hollows = new Hollows(seed);
        var in = hollows.inputs(SolveControl.NONE);
        int proven = 0;
        for (int radius : new int[]{8 * hollows.h, 384}) {
            var check = new ScanCheck(hollows.state, in, hollows.read, hollows.base, hollows.ox, hollows.oz, radius);
            for (int site = 0, n = 0; site < in.dz().length; site++) {
                if (in.dz()[site] > -4 || !ValleyGradeProjection.dryBasis(in, site) || radius == 384 && n++ % 16 != 0) continue;
                check.site(site);
            }
            proven += check.proven;
        }
        assertEquals(seed == 132, proven > 0);
    }

    // The flood leaves the hollow over the dam at 146, then visits the whole valley behind it, which is lower.
    @Test void aPauseBehindTheCrestKeepsTheSpill() {
        int width = 110, centre = 55 * width + 55, radius = 384;
        var grid = new Lattice(width, width, 8);
        float[] raw = new float[grid.size], dz = new float[grid.size];
        byte[] flags = new byte[grid.size], extra = new byte[grid.size];
        Arrays.fill(raw, 160);
        Arrays.fill(flags, (byte) StoredForm.OWNED);
        Arrays.fill(extra, (byte) StoredForm.WRITE_SUPPORT);
        for (int i = 0; i < grid.size; i++) {
            int x = i % width - 55, z = i / width - 55, away = Math.max(Math.abs(x), Math.abs(z));
            if (away <= 3) dz[i] = -42;
            else if (away <= 6) dz[i] = -14;
            else if (Math.abs(x) <= 30 && Math.abs(z) <= 14 || x >= 26 && x <= 30 && z > 0) dz[i] = -36;
        }
        flags[centre] |= StoredForm.WALL;
        var state = new ErosionState(grid, raw, flags.clone(), raw, raw, 62);
        var mask = state.epochWriteMask = new EpochWriteMask(grid.size);
        mask.begin(grid.size);
        mask.land().set(centre);
        mask.commit();
        mask.finish(new int[grid.size]);
        var in = new ValleyGradeProjection.Inputs(state, new FlowRouting(grid), dz, state.z.clone(), flags, extra, SolveControl.NONE, new BitSet());
        var check = new ScanCheck(state, in, new ReadParameters(), (x, z) -> 160, 0, 0, radius);
        assertEquals(ReliefScan.DENSE, check.site(centre));
        assertTrue(check.pauses > 8, "pauses " + check.pauses);
        assertEquals(2, check.solve(centre, true).result);
    }

    private static final class ScanCheck {
        final LegacyRelief old;
        final ReliefPanel panel;
        final ReliefScan whole, few, slow, last;
        final ValleySection section;
        final TerraceDrainage.HeightSource base;
        final int width, h, radius, shiftX, shiftZ;
        int pauses, proven;

        ScanCheck(ErosionState state, ValleyGradeProjection.Inputs in, ReadParameters read, TerraceDrainage.HeightSource base,
                  int ox, int oz, int radius) {
            this.base = base;
            this.radius = radius;
            width = state.lattice.width;
            h = (int) state.lattice.spacing;
            shiftX = Math.floorMod(ox, ReliefScan.EDGE);
            shiftZ = Math.floorMod(oz, ReliefScan.EDGE);
            old = new LegacyRelief(in, read, base, ox, oz, new ValleyGradeProjection.Counts());
            section = new ValleySection(state, ox, oz, in.dz(), in.floor(), in.flags(), in.extra(), read, 0);
            panel = new ReliefPanel(in, section, radius, 0, false, ReliefPanel.TRIALS, SolveControl.NONE);
            int tiles = ReliefScan.tiles(radius);
            whole = scan(tiles, false);
            few = scan(tiles / 3, true);
            slow = scan(tiles, true);
            last = scan(tiles, true);
        }

        private ReliefScan scan(int tiles, boolean late) {
            var reader = section.reader();
            return new ReliefScan(new ReliefScan.Ground() {
                @Override public void load(int x, int z, float[] base, float[] surface, int offset) {
                    reader.load(x - shiftX, z - shiftZ, ReliefScan.EDGE, ReliefScan.EDGE, ScanCheck.this.base, base, surface, offset, ReliefScan.EDGE);
                }
                @Override public void change(int x, int z, float base, double[] splineAndFade) {
                    reader.compose(x - shiftX, z - shiftZ, base);
                    splineAndFade[0] = reader.spline();
                    splineAndFade[1] = reader.fade();
                }
            }, h, radius, tiles, ReliefScan.NATIVE_BUDGET, SolveControl.NONE, () -> late);
        }

        private int decide(ReliefScan scan, int site, boolean both) {
            int answer = scan.decide(site % width * h - radius + shiftX, site / width * h - radius + shiftZ, radius,
                both, scan != last);
            for (; answer == ReliefScan.PAUSED; answer = scan.resume()) pauses++;
            return answer;
        }

        /** The answer of the first and the last stage. */
        int site(int site) {
            int result = 0;
            for (boolean both : new boolean[]{false, true}) {
                String label = "site " + site + " radius " + radius + " both " + both;
                int expected = old.scan(site, radius, both), answer = decide(whole, site, both);
                assertEquals(expected & 4, whole.dry ? 4 : 0, label);
                // Without the native proof the old scan asked for every such panel. The new one may know that it is idle.
                if (both || (expected & 3) != 1) assertEquals((expected & 3) != 0, answer == ReliefScan.DENSE, label);
                if (answer == ReliefScan.DENSE || !both) assertEquals(expected & 3, whole.reason, label);
                for (var scan : new ReliefScan[]{few, slow}) {
                    int again = decide(scan, site, both);
                    if (scan == few && again == ReliefScan.FULL) continue;
                    assertEquals(answer, again, label);
                    assertEquals(whole.dry, scan.dry, label);
                    assertEquals(whole.reason, scan.reason, label);
                }
                // The last stage asks for no exit.
                assertEquals(answer, decide(last, site, both), label);
                assertEquals(whole.reason, last.reason, label);
                if (answer == ReliefScan.SETTLED) {
                    if (whole.reason != 0) proven++;
                    var outcome = solve(site, whole.dry);
                    assertTrue(outcome.result < 2, label);
                    assertEquals(whole.dry, outcome.dry, label);
                }
                result = answer;
            }
            return result;
        }

        ReliefPanel.Outcome solve(int site, boolean dry) {
            var crew = new ReliefCrew(base, SolveControl.NONE, new ValleyGradeProjection.Counts());
            select(panel, site, dry, section, crew);
            ReliefRows.solve(new ReliefPanel[]{panel}, 1, section, h, ReliefRows.parts(radius), crew, 0, 0);
            return panel.outcome();
        }
    }

    private static void select(ReliefPanel panel, int site, boolean dry, ValleySection section, ReliefCrew crew) {
        panel.open(site, dry);
        for (int row = 0; row < panel.rows(); row++) panel.sample(row, section, crew.terrain(0));
        ReliefLevels.label(new ReliefPanel[]{panel}, 1, crew);
        panel.select();
    }

    @Test void theLocalLabelsSeeOutletsOfTheWholePanel() {
        for (int seed : new int[]{133, 240, 71}) {
            var hollows = new Hollows(seed);
            var in = hollows.inputs(SolveControl.NONE);
            var section = new ValleySection(hollows.state, hollows.ox, hollows.oz, in.dz(), in.floor(),
                in.flags(), in.extra(), hollows.read, 0);
            var crew = new ReliefCrew(hollows.base, SolveControl.NONE, new ValleyGradeProjection.Counts());
            var whole = new ReliefPanel(in, section, 384, 0, false, ReliefPanel.TRIALS, SolveControl.NONE);
            var local = new ReliefPanel(in, section, 384, 0, false, ReliefPanel.TRIALS, SolveControl.NONE);
            int site = hollows.rows / 2 * hollows.width + hollows.width / 2;
            select(whole, site, true, section, crew);
            local.open(site, true);
            local.local(section, crew.terrain(0), true);
            int known = 0;
            for (int p = 0; p < local.level.length; p++) {
                if (Float.isNaN(local.level[p])) continue;
                known++;
                assertEquals(whole.level[p], local.level[p]);
                assertEquals(whole.natural[p], local.natural[p]);
            }
            assertTrue(known >= 128 * 128);
            assertTrue(known < whole.level.length);
        }
    }

    // The solve can be paused only between two steps of a row.
    @Test void aStepOfARowIsAtMostOneTrial() {
        var hollows = new Hollows(133);
        var in = hollows.inputs(SolveControl.NONE);
        var section = new ValleySection(hollows.state, hollows.ox, hollows.oz, in.dz(), in.floor(), in.flags(), in.extra(), hollows.read, 0);
        var panel = new ReliefPanel(in, section, 8 * hollows.h, 0, false, ReliefPanel.TRIALS, SolveControl.NONE);
        var row = new ReliefRow(panel.edge, 128, section, hollows.h, SolveControl.NONE);
        float[] levels = panel.level;
        var crew = new ReliefCrew(hollows.base, SolveControl.NONE, new ValleyGradeProjection.Counts());
        int most = 0;
        for (int site = 0; site < in.dz().length; site++) {
            if (in.dz()[site] > -4 || !ValleyGradeProjection.dryBasis(in, site)) continue;
            select(panel, site, false, section, crew);
            assertSame(levels, panel.level);
            for (int low = 0; low < panel.lows(); low++) {
                row.open(panel, low);
                for (boolean ended = false; !ended; ) {
                    int trials = row.trials;
                    ended = row.advance();
                    assertTrue(row.trials <= trials + 1);
                }
                most = Math.max(most, row.trials);
            }
        }
        assertTrue(most > 2, "no low needed several trials");
    }

    // A panel with many lows, on few parts at first and on enough.
    @Test void rowsWithoutRoomBeginAgainWithMore() {
        var hollows = new Hollows(133);
        int trials = 0;
        for (int workers : new int[]{1, 8}) {
            var in = hollows.inputs(SolveControl.NONE);
            var stats = new ValleyGradeProjection.Counts();
            long[] booked = {0};
            stats.workspace = new ValleyGradeProjection.Workspace(new BlockCompositionAssembly.Lease() {
                @Override public void reserveRequired(String name, long bytes) { booked[0] += bytes; }
            });
            try (var pool = workers == 1 ? null : new RowParallel(workers, null, SolveControl.NONE)) {
                stats.pool = pool;
                var crew = new ReliefCrew(hollows.base, SolveControl.NONE, stats);
                var section = new ValleySection(hollows.state, hollows.ox, hollows.oz, in.dz(), in.floor(), in.flags(), in.extra(), hollows.read, 0);
                var panels = new ReliefPanel[2];
                for (int i = 0; i < 2; i++) panels[i] = new ReliefPanel(in, section, 96, 1 << 14, true, ReliefPanel.TRIALS, crew.control);
                for (int site = 0; site < in.dz().length; site++) {
                    if (in.dz()[site] > -4 || !ValleyGradeProjection.dryBasis(in, site)) continue;
                    for (int i = 0; i < 2; i++) {
                        select(panels[i], site, false, section, crew);
                        ReliefRows.solve(new ReliefPanel[]{panels[i]}, 1, section, hollows.h, i == 0 ? 1 : 128, crew, 0, 1 << 24);
                    }
                    var few = panels[0].outcome();
                    var enough = panels[1].outcome();
                    String label = "workers " + workers + " site " + site;
                    assertArrayEquals(enough.nodes, few.nodes, label);
                    assertArrayEquals(bits(enough.dz), bits(few.dz), label);
                    assertArrayEquals(bits(enough.floor), bits(few.floor), label);
                    assertArrayEquals(enough.events, few.events, label);
                    assertEquals(enough.floods, few.floods, label);
                    assertEquals(enough.residual, few.residual, label);
                    trials += few.floods;
                }
                crew.close();
                assertEquals(0, stats.workspace.used(), "workers " + workers);
                // Every lane has had a row with enough parts. The workspace books whole pages.
                long rows = workers * ReliefRow.bytes(panels[1].edge, 128, hollows.h);
                assertTrue(booked[0] >= rows && booked[0] < rows + (1 << 20), rows + " bytes, booked " + booked[0]);
            } finally {
                stats.workspace.close();
            }
        }
        assertTrue(trials > 100, "trials " + trials);
    }

    private static int[] bits(float[] values) {
        int[] bits = new int[values.length];
        for (int i = 0; i < bits.length; i++) bits[i] = Float.floatToRawIntBits(values[i]);
        return bits;
    }

    /** What a relief pass leaves behind. */
    record Result(int[] dz, int[] floor, ValleyReceipts.Relief receipt, long journalPeak) {
        void assertSame(Result actual, String label) {
            assertArrayEquals(dz, actual.dz, label);
            assertArrayEquals(floor, actual.floor, label);
            assertArrayEquals(receipt.key(), actual.receipt.key(), label);
            assertArrayEquals(receipt.nodes(), actual.receipt.nodes(), label);
            assertArrayEquals(receipt.before(), actual.receipt.before(), label);
            assertArrayEquals(receipt.after(), actual.receipt.after(), label);
            assertArrayEquals(receipt.queries(), actual.receipt.queries(), label);
            assertEquals(journalPeak, actual.journalPeak, label);
        }
    }

    /**
     * Random hollows and cuts that overlap, in several basins, on a strip wide enough for a finite rim on the middle
     * panel. Some strips have a trough that only the widest panel can close, with a few knots that may give. Others have
     * a closed basin of the base with a cut through its rim: a hollow in there is deep, but no deeper than the base. The
     * base has ties, gaps and, for every other seed, list reads.
     */
    static final class Hollows {
        final int h, width, rows, ox, oz;
        private final ReadParameters read = new ReadParameters();
        private final ErosionState state;
        private final float[] dz, heights;
        private final byte[] flags, extra;
        private final boolean lists;
        private int trials = ReliefPanel.TRIALS;

        Hollows(long seed) {
            var random = new Random(seed);
            h = new int[]{4, 8, 12}[random.nextInt(3)];
            width = 900 / h + random.nextInt(8);
            rows = 20 + random.nextInt(14);
            ox = random.nextInt(2000) - 1000;
            oz = random.nextInt(2000) - 1000;
            lists = random.nextBoolean();
            read.c4Hydraulics = random.nextBoolean();
            var grid = new Lattice(width, rows, h);
            float[] raw = new float[grid.size];
            dz = new float[grid.size];
            flags = new byte[grid.size];
            extra = new byte[grid.size];
            Arrays.fill(raw, 160);
            Arrays.fill(flags, (byte) StoredForm.OWNED);
            Arrays.fill(extra, (byte) StoredForm.WRITE_SUPPORT);
            state = new ErosionState(grid, raw, flags.clone(), raw, raw, 62);
            var mask = state.epochWriteMask = new EpochWriteMask(grid.size);
            mask.begin(grid.size);
            for (int left = 12 + random.nextInt(50); left > 0; ) {
                int x = 6 + random.nextInt(width - 12), z = 6 + random.nextInt(rows - 12);
                int reach = random.nextInt(3), depth = 6 + random.nextInt(34);
                int dx = random.nextInt(3) - 1, dy = random.nextInt(3) - 1;
                byte kind = (byte) (random.nextInt(3) == 0 ? StoredForm.FLOODPLAIN : StoredForm.WALL);
                for (int length = 1 + random.nextInt(random.nextInt(4) == 0 ? 20 : 5); length > 0 && left > 0; length--) {
                    for (int p = 0; p < (2 * reach + 1) * (2 * reach + 1); p++) {
                        int a = p % (2 * reach + 1) - reach, b = p / (2 * reach + 1) - reach;
                        if (x + a < 4 || z + b < 4 || x + a >= width - 4 || z + b >= rows - 4) continue;
                        int i = (z + b) * width + x + a;
                        float cut = -depth * (1 - 0.15f * Math.max(Math.abs(a), Math.abs(b))) - random.nextInt(3) * 0.5f;
                        if (dz[i] <= cut) continue;
                        if (dz[i] == 0) left--;
                        dz[i] = cut;
                        flags[i] = (byte) (StoredForm.OWNED | kind);
                        mask.land().set(i);
                    }
                    x += dx;
                    z += dy;
                }
            }
            double[] basin = new double[grid.size];
            int form = random.nextInt(3);
            if (form == 0) {
                int column = 30 + random.nextInt(width - 66), half = rows / 2 - 3, deep = 20 + random.nextInt(20);
                int depth = 10 + random.nextInt(5);
                for (int i = 0; i < grid.size; i++) {
                    int x = i % width - column, z = Math.abs(i / width - rows / 2);
                    basin[i] = deep * Math.clamp(2.5 * (1 - Math.max(Math.abs(x) / 26.0, (double) z / half)), 0, 1);
                    if (z > 1) continue;
                    if (x >= 14) dz[i] = (float) (basin[i] - deep - 4);
                    else if (Math.abs(x) <= 10) {
                        dz[i] = -depth;
                        if (random.nextInt(4) != 0) continue;
                        flags[i] = StoredForm.OWNED | StoredForm.WALL;
                        mask.land().set(i);
                    }
                }
            } else if (form == 1) {
                int from = 6 + random.nextInt(60 / h), to = width - 7 - random.nextInt(60 / h);
                int middle = 7 + random.nextInt(rows - 14), half = 1 + random.nextInt(2), depth = 14 + random.nextInt(20);
                for (int i = 0; i < grid.size; i++) {
                    int x = i % width;
                    if (x < from || x > to || Math.abs(i / width - middle) > half || dz[i] < 0) continue;
                    dz[i] = -depth;
                    if (random.nextInt(to - from) > 3) continue;
                    flags[i] = StoredForm.OWNED | StoredForm.WALL;
                    mask.land().set(i);
                }
            }
            int[] basins = new int[grid.size];
            int holes = random.nextInt(3) * 2;
            for (int i = 0; i < grid.size; i++) {
                basins[i] = i % width / 25 + i / width / 15 * 100;
                if (random.nextInt(5000) < holes) extra[i] = 0;
                if (random.nextInt(4000) == 0) flags[i] |= StoredForm.LAKE;
                if (random.nextInt(4000) == 0) flags[i] |= StoredForm.CHANNEL;
                if (random.nextInt(300) == 0) extra[i] |= StoredForm.DEPOSIT;
                state.z[i] = 160 + dz[i];
            }
            mask.commit();
            mask.finish(basins);
            heights = new float[width * h * rows * h];
            double[] waves = random.doubles(4).toArray();
            double most = form == 0 ? 3 : 12, broad = most * random.nextDouble(), narrow = most * random.nextDouble();
            // A gap is an outlet, so the basin has none.
            int rough = random.nextInt(4), gaps = form == 0 ? 0 : random.nextInt(3);
            for (int p = 0; p < heights.length; p++) {
                int x = p % (width * h), z = p / (width * h);
                double value = 160 - basin[z / h * width + x / h] + broad * Math.sin(x * waves[0] * 0.03) * Math.cos(z * waves[1] * 0.03)
                    + narrow * Math.sin(x * (0.04 + waves[2] * 0.1)) * Math.sin(z * (0.04 + waves[3] * 0.1)) + rough * random.nextDouble();
                heights[p] = random.nextInt(10000) < gaps ? Float.NaN : lists ? (float) value : Math.round(value * 2) / 2f;
            }
        }

        /** A trench of random depth in flat ground with a few sites far apart on its bottom. */
        Hollows(Random random, int length) {
            h = 4;
            width = length + 16;
            rows = 17;
            ox = oz = 0;
            lists = false;
            var grid = new Lattice(width, rows, h);
            float[] raw = new float[grid.size];
            dz = new float[grid.size];
            flags = new byte[grid.size];
            extra = new byte[grid.size];
            heights = new float[width * h * rows * h];
            Arrays.fill(raw, 160);
            Arrays.fill(heights, 160);
            Arrays.fill(flags, (byte) StoredForm.OWNED);
            Arrays.fill(extra, (byte) StoredForm.WRITE_SUPPORT);
            state = new ErosionState(grid, raw, flags.clone(), raw, raw, 62);
            var mask = state.epochWriteMask = new EpochWriteMask(grid.size);
            mask.begin(grid.size);
            for (int x = 8, depth = 0, left = 0, next = x + random.nextInt(4); x < 8 + length; x++) {
                if (left-- == 0) {
                    depth = 6 + random.nextInt(40);
                    left = random.nextInt(4);
                }
                for (int z = rows / 2 - 1; z <= rows / 2 + 1; z++) dz[z * width + x] = -depth;
                if (x < next) continue;
                if (random.nextInt(3) != 0) next = x + 6 + random.nextInt(8);
                int site = rows / 2 * width + x;
                flags[site] |= StoredForm.WALL;
                mask.land().set(site);
            }
            for (int i = 0; i < grid.size; i++) state.z[i] = 160 + dz[i];
            mask.commit();
            mask.finish(new int[grid.size]);
        }

        private float height(int x, int z) { return heights[(z - oz) * width * h + x - ox]; }

        private final TerraceDrainage.ParallelHeightSource base = new TerraceDrainage.ParallelHeightSource() {
            @Override public float height(int x, int z) { return Hollows.this.height(x, z); }

            @Override public TerraceDrainage.HeightSource pointSampler() {
                var lone = new LoneSampler(Hollows.this::height);
                return lists ? lone : lone::height;
            }
        };

        ValleyGradeProjection.Inputs inputs(SolveControl control) {
            return new ValleyGradeProjection.Inputs(state, new FlowRouting(state.lattice), dz.clone(), state.z.clone(),
                flags, extra, control, new BitSet());
        }

        Result settle(int workers, ThreadFactory threads, SolveControl control, boolean legacy) {
            var in = inputs(control);
            var stats = new ValleyGradeProjection.Counts();
            stats.panelTrials = trials;
            stats.capture = new ValleyGradeProjection.Memo(null, state, in.flow(), read);
            try (var pool = workers == 1 ? null : new RowParallel(workers, threads, control)) {
                stats.pool = pool;
                if (legacy) LegacyRelief.settle(in, read, base, ox, oz, stats);
                else ValleyRelief.settle(in, read, base, ox, oz, stats);
            } finally {
                stats.workspace.close();
            }
            return new Result(bits(in.dz()), bits(in.floor()), stats.capture.book.relief(), stats.journalPeak);
        }
    }

    private static final class ReliefPairs {
        final ReadParameters read = new ReadParameters();
        final ValleyGradeProjection.Counts stats = new ValleyGradeProjection.Counts();
        final ValleyGradeProjection.Inputs in;
        boolean sawSecondTrial;

        ReliefPairs(boolean cancel) {
            var grid = new Lattice(WIDTH, 17, 4);
            float[] raw = new float[grid.size], dz = new float[grid.size];
            byte[] flags = new byte[grid.size], extra = new byte[grid.size];
            Arrays.fill(raw, 160);
            Arrays.fill(flags, (byte) StoredForm.OWNED);
            Arrays.fill(extra, (byte) StoredForm.WRITE_SUPPORT);
            var state = new ErosionState(grid, raw, flags.clone(), raw, raw, 62);
            var mask = state.epochWriteMask = new EpochWriteMask(grid.size);
            mask.begin(grid.size);
            int[] basins = new int[grid.size];
            // Each pair shares a low. The first anchor can lift both controls
            // except in the third pair, whose foreign neighbour is journalled.
            for (int i = FIRST; i < FIRST + WIDTH; i += STRIDE) {
                mask.land().set(i, i + 2);
                for (int node = i; node <= i + 1; node++) {
                    flags[node] |= StoredForm.WALL;
                    dz[node] = -36;
                    state.z[node] = 124;
                    basins[node] = i;
                }
            }
            basins[FIRST + 2 * STRIDE + 1]++;
            mask.commit();
            mask.finish(basins);
            float[] beds = state.z.clone();
            var control = cancel ? new SolveControl() {
                @Override public boolean cancelled() {
                    // The second pair lies outside the first panel.
                    sawSecondTrial = dz[FIRST] > -36 && beds[FIRST] > 124
                        && dz[FIRST + STRIDE] > -36 && beds[FIRST + STRIDE] > 124;
                    return sawSecondTrial;
                }
                @Override public void progress(String stage, double fraction) {}
            } : SolveControl.NONE;
            in = new ValleyGradeProjection.Inputs(state, new FlowRouting(grid), dz, beds, flags, extra, control, new BitSet());
            stats.capture = new ValleyGradeProjection.Memo(null, state, in.flow(), read);
        }

        void settle(int workers, boolean legacy) {
            var owner = Thread.currentThread();
            var sampled = new AtomicBoolean();
            var base = new TerraceDrainage.ParallelHeightSource() {
                @Override public float height(int x, int z) {
                    if (Thread.currentThread() != owner) fail("worker shared coordinator sampler");
                    return 160;
                }
                @Override public TerraceDrainage.HeightSource pointSampler() {
                    return (x, z) -> {
                        if (Thread.currentThread() != owner) sampled.set(true);
                        return 160;
                    };
                }
            };
            int[] physical = bits(in.state().z);
            try (var rows = workers == 1 ? null : new RowParallel(workers, null, in.control())) {
                stats.pool = rows;
                if (legacy) LegacyRelief.settle(in, read, base, 0, 0, stats);
                else ValleyRelief.settle(in, read, base, 0, 0, stats);
            } finally {
                stats.workspace.close();
            }
            assertEquals(workers > 1, sampled.get(), "sampling workers=" + workers);
            assertArrayEquals(physical, bits(in.state().z));
        }
    }
}
