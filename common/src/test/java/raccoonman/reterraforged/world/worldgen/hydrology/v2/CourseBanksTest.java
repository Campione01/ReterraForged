package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.List;
import java.util.function.DoubleBinaryOperator;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.CourseLine.*;

/** Each bank moves by itself, and only where the river, the ground or the rock beside it gives it a reason. */
class CourseBanksTest {
    private static final double STEP = 4;

    /** A river before and after its banks were drawn. Both banks positive away from the water. */
    private static final class Reach {
        final double[][] before, rows;
        final double[] arc;
        final double[][] normal;
        float[] roomLeft, roomRight;
        BitSet held = new BitSet();
        RiverKinds kinds;

        /** Straight runs and arcs in turn: length in widths, then the turn in degrees, positive to the right. */
        Reach(double width, double... runs) {
            this(width, runs, -1);
        }

        /** @param close station that gets another one a third of a block below it */
        Reach(double width, double[] runs, int close) {
            var x = new ArrayList<Double>();
            var z = new ArrayList<Double>();
            double px = 0, pz = 0, heading = 0;
            x.add(px);
            z.add(pz);
            for (int i = 0; i < runs.length; i += 2) {
                int n = (int) Math.round(runs[i] * width / STEP);
                double turn = Math.toRadians(runs[i + 1]) / n;
                for (int k = 0; k < n; k++) {
                    heading += 0.5 * turn;
                    px += STEP * Math.cos(heading);
                    pz += STEP * Math.sin(heading);
                    heading += 0.5 * turn;
                    x.add(px);
                    z.add(pz);
                    if (x.size() != close) continue;
                    x.add(px + 0.3 * Math.cos(heading));
                    z.add(pz + 0.3 * Math.sin(heading));
                }
            }
            rows = CourseMotionTest.straight(x.size(), STEP, width);
            Arrays.setAll(rows[X], x::get);
            Arrays.setAll(rows[Z], z::get);
            // The network's own unevenness, up to a tenth.
            for (int i = 0; i < x.size(); i++) rows[WIDTH][i] *= 1 + 0.08 * Math.sin(0.11 * i);
            before = new double[rows.length][];
            for (int r = 0; r < rows.length; r++) before[r] = rows[r].clone();
            arc = ChannelNetwork.arc(before);
            normal = ChannelNetwork.normals(before);
            roomLeft = new float[x.size()];
            roomRight = new float[x.size()];
            Arrays.fill(roomLeft, (float) (6 * width));
            Arrays.fill(roomRight, (float) (6 * width));
        }

        double width() { return before[BASE_WIDTH][0]; }

        int at(double widths) { return ChannelNetwork.atOrAfter(arc, widths * width()); }

        /** Blocks by which a bank lies outside of the ordinary half width. */
        double moved(int q, boolean right) {
            double centre = (rows[X][q] - before[X][q]) * normal[X][q] + (rows[Z][q] - before[Z][q]) * normal[Z][q];
            return (right ? centre : -centre) + 0.5 * (rows[WIDTH][q] - width());
        }

        double most(double from, double to, boolean right) {
            double most = Double.NEGATIVE_INFINITY;
            for (int q = at(from); q <= at(to); q++) most = Math.max(most, moved(q, right));
            return most;
        }

        double least(double from, double to, boolean right) {
            double least = Double.POSITIVE_INFINITY;
            for (int q = at(from); q <= at(to); q++) least = Math.min(least, moved(q, right));
            return least;
        }

        /** The most by which a bank changes for one block along the river, and where. */
        double steepest(StringBuilder where) {
            double most = 0;
            for (int q = 1; q < arc.length; q++) for (boolean right : new boolean[] {false, true}) {
                double change = Math.abs(moved(q, right) - moved(q - 1, right)) / (arc[q] - arc[q - 1]);
                if (change <= most) continue;
                most = change;
                where.setLength(0);
                where.append(right ? "right" : "left").append(" bank from ").append(moved(q - 1, right)).append(" to ").append(moved(q, right))
                    .append(" at ").append(arc[q]);
            }
            return most;
        }

        int peak(double from, double to, boolean right) {
            int peak = at(from);
            for (int q = peak; q <= at(to); q++) if (moved(q, right) > moved(peak, right)) peak = q;
            return peak;
        }
    }

    private static Ground ground(DoubleBinaryOperator height) {
        return new Ground() {
            @Override public double height(double x, double z) { return height.applyAsDouble(x, z); }
            @Override public Refusal refusal(double x, double z) { return null; }
            @Override public boolean terrace(double x, double z, double bankTop) { return false; }
        };
    }

    private static final Ground EVEN = ground((x, z) -> 81);

    /** @param erodible of the rock at a place, 0.25 hard to 1 soft */
    private static void banks(Ground ground, DoubleBinaryOperator erodible, Reach... reaches) {
        banks(1, ground, erodible, reaches);
    }

    private static void banks(int threads, Ground ground, DoubleBinaryOperator erodible, Reach... reaches) {
        var valley = new CourseValley(800, 16, 1);
        var base = valley.rules.valley;
        double size = 8192;
        var lattice = new Lattice((int) (size / CourseValley.STEP) + 1, (int) (size / CourseValley.STEP) + 1, CourseValley.STEP);
        float[] rock = new float[lattice.size];
        for (int i = 0; i < rock.length; i++) {
            rock[i] = (float) erodible.applyAsDouble(i % lattice.width * lattice.spacing - 0.5 * size,
                i / lattice.width * lattice.spacing - 0.5 * size);
        }
        var terrain = new CourseTerrain(base.floor(), lattice, -0.5 * size, -0.5 * size, rock, base.rain(), List.of());
        var rules = new CourseRules(valley.rules.network, CourseValley.STEP, new ReadParameters(), terrain);
        var rivers = new ArrayList<RiverCourses.River>();
        var drawn = new Drawn[reaches.length];
        for (int k = 0; k < reaches.length; k++) {
            var reach = reaches[k];
            int[] index = new int[reach.arc.length];
            Arrays.setAll(index, i -> i);
            rivers.add(new RiverCourses.River(reach.rows, index.length - 1, reach.held, 42 + k, -1, -1, -1, false, null, -1, reach.kinds));
            drawn[k] = new Drawn(reach.rows, index, new Census(),
                new CourseMotion.Trace(new CourseLog(), new int[0], List.of(), null, reach.roomLeft, reach.roomRight));
        }
        var joins = new CourseJoins(rivers, drawn, rules, ground, (k, r, from) -> true,
            new int[CourseJoins.Refusal.values().length], SolveControl.NONE);
        try (var workers = new RowParallel(threads)) {
            CourseBanks.finish(rivers, drawn, joins, rules, ground, workers, bytes -> {});
        }
    }

    @Test void oneAndSixteenWorkersDrawTheSameBanks() {
        double[][][] first = null;
        for (int threads : new int[] {1, 16, 16}) {
            // The same bends side by side, ten blocks of dry ground between them: each band asks for its neighbour's.
            var reaches = new Reach[24];
            for (int k = 0; k < reaches.length; k++) {
                reaches[k] = new Reach(12, 6, 0, 5, 60, 2, 0, 5, -60, 6 + k % 7, 0);
                for (int q = 0; q < reaches[k].arc.length; q++) reaches[k].rows[Z][q] = reaches[k].before[Z][q] += 44 * (k - 12);
            }
            banks(threads, EVEN, (x, z) -> 0.3 + 0.7 * Math.abs(Math.sin(0.013 * x) * Math.cos(0.017 * z)), reaches);
            double[][][] drawn = Arrays.stream(reaches).map(reach -> reach.rows).toArray(double[][][]::new);
            if (first == null) {
                first = drawn;
                assertTrue(Arrays.stream(reaches).anyMatch(reach -> reach.most(4, 16, false) > 1), "no bank has moved");
            } else for (int k = 0; k < drawn.length; k++) {
                for (int r : new int[] {X, Z, WIDTH}) assertArrayEquals(first[k][r], drawn[k][r], threads + " workers, river " + k);
            }
        }
    }

    @Test void aBankThatHasToStayLeavesNoStepBehind() {
        // Both banks of a gravel band would go nine blocks and more. On the right a terrace refuses the places from 1.5 to 4.5 blocks
        // behind the bank, not those beyond.
        double foot = 0.5 * 18 + CourseRules.BANK_BLOCKS;
        var terrace = new Ground() {
            @Override public double height(double x, double z) { return 81; }
            @Override public Refusal refusal(double x, double z) { return null; }
            @Override public boolean terrace(double x, double z, double bankTop) { return z > foot + 1.5 && z < foot + 4.5; }
        };
        var reach = gravel();
        banks(terrace, (x, z) -> 1, reach);
        var where = new StringBuilder();
        double steepest = reach.steepest(where);
        assertTrue(steepest <= CourseBanks.MOST_SLANT + 1e-9, steepest + " a block, " + where);
        assertTrue(reach.most(25, 35, false) >= 9, "the free bank " + reach.most(25, 35, false));
        double most = reach.most(20, 40, true);
        assertTrue(most > 1 && most <= 1.5, "as far as the ground allows it on the whole way: " + most);
        for (int q = 0; q < reach.arc.length; q++) assertFalse(terrace.terrace(0, foot + reach.moved(q, true), 82), "in the terrace at " + reach.arc[q]);
    }

    @Test void noBankStepsWhateverHoldsItOrMakesItPay() {
        double foot = 0.5 * 16 + CourseRules.BANK_BLOCKS, most = 0, least = 0;
        for (int seed = 0; seed < 12; seed++) {
            var random = new java.util.Random(seed);
            var reach = new Reach(16, 150, 0);
            System.arraycopy(reach.before[BASE_WIDTH], 0, reach.rows[WIDTH], 0, reach.arc.length);
            float[] room = {0, 3, 100};
            for (int q = 0; q < reach.arc.length; q++) {
                reach.roomLeft[q] = q % 9 == 0 ? room[random.nextInt(3)] : reach.roomLeft[q - 1];
                reach.roomRight[q] = q % 9 == 0 ? room[random.nextInt(3)] : reach.roomRight[q - 1];
            }
            // Pieces of a terrace a little behind either bank, and a cleft in every other stretch of 300 blocks.
            boolean[] left = new boolean[80], right = new boolean[80];
            for (int i = 0; i < 80; i++) {
                left[i] = random.nextInt(4) == 0;
                right[i] = random.nextInt(4) == 0;
            }
            var ground = new Ground() {
                @Override public double height(double x, double z) { return Math.abs(z) > 14 && (int) (x / 300) % 2 == 1 ? 101 : 81; }
                @Override public Refusal refusal(double x, double z) { return null; }
                @Override public boolean terrace(double x, double z, double bankTop) {
                    double behind = Math.abs(z) - foot;
                    return (z < 0 ? left : right)[Math.clamp((int) (x / 31), 0, 79)] && (behind > 0.6 && behind < 1.4 || behind > -0.9 && behind < -0.5);
                }
            };
            banks(ground, (x, z) -> 1, reach);
            var where = new StringBuilder();
            double steepest = reach.steepest(where);
            assertTrue(steepest <= CourseBanks.MOST_SLANT + 1e-9, "seed " + seed + ": " + steepest + " a block, " + where);
            for (boolean side : new boolean[] {false, true}) {
                most = Math.max(most, reach.most(3, 147, side));
                least = Math.min(least, reach.least(3, 147, side));
            }
        }
        assertTrue(most > 1.4 && least < -0.4, "the banks hardly moved: " + least + " to " + most);
    }

    @Test void aSqueezedRiverIsNotWidenedAgainstTheSlopeThatSqueezesIt() {
        var reach = new Reach(40, 40, 0);
        // The network found no room: a sixth narrower than its catchment asks for.
        for (int q = 0; q < reach.arc.length; q++) reach.rows[WIDTH][q] = reach.before[WIDTH][q] = 40 * 0.843;
        Arrays.fill(reach.roomLeft, 0);
        Arrays.fill(reach.roomRight, 0);
        banks(EVEN, (x, z) -> 1, reach);
        for (int q = 0; q < reach.arc.length; q++) assertEquals(40 * 0.843, reach.rows[WIDTH][q], 0.2, "at " + reach.arc[q]);
    }

    /** Straight, 18 wide, with a gravel band from 20 to 40 widths and none of the network's unevenness. */
    private static Reach gravel() {
        var reach = new Reach(18, 60, 0);
        int n = reach.arc.length;
        System.arraycopy(reach.before[BASE_WIDTH], 0, reach.rows[WIDTH], 0, n);
        byte[] kind = new byte[n];
        Arrays.fill(kind, (byte) RiverTypes.MEANDERING);
        Arrays.fill(kind, reach.at(20), reach.at(40), (byte) RiverTypes.BRAIDED);
        reach.kinds = new RiverKinds(reach.rows[PARAM], reach.arc, reach.rows[BASE_WIDTH], kind, new byte[n], kind);
        return reach;
    }

    @Test void aGravelBandOpensAndClosesAlongItsWay() {
        var reach = gravel();
        // At one place the slope leaves the right bank a third of the ground.
        Arrays.fill(reach.roomRight, reach.at(29), reach.at(30), 3);
        banks(EVEN, (x, z) -> 1, reach);
        assertTrue(Arrays.stream(reach.rows[WIDTH]).max().orElseThrow() >= 36);
        var where = new StringBuilder();
        double steepest = reach.steepest(where);
        assertTrue(steepest <= CourseBanks.MOST_SLANT + 1e-9, steepest + " a block, " + where);
    }

    @Test void twoStationsCloseTogetherKeepTheirOrderAtASmallKinkBelowABend() {
        for (int close = 70; close < 90; close++) {
            var reach = new Reach(40, new double[] {6, 0, 1.5, 90, 0.4, 0, 0.1, -14, 6, 0}, close);
            banks(EVEN, (x, z) -> 1, reach);
            assertTrue(reach.most(6, 9, false) > 8, "outer bank " + reach.most(6, 9, false));
            assertTrue(CourseSwingTest.sharpest(reach.rows) < 45, CourseSwingTest.sharpest(reach.rows) + " degrees with a pair at " + close);
        }
    }

    @Test void onlyTheUnevennessOfTheNetworkIsTakenBack() {
        // Towards a lake the network gives the river more width than its catchment asks for.
        for (double width : new double[] {5, 16}) {
            var reach = new Reach(width, 40, 0);
            for (int q = 0; q < reach.arc.length; q++) {
                reach.rows[WIDTH][q] = reach.before[WIDTH][q] = width * (1 + 0.8 * Planform.smooth((reach.arc[q] / width - 34) / 5));
            }
            banks(EVEN, (x, z) -> 1, reach);
            for (int q = reach.at(36); q < reach.arc.length; q++) {
                assertTrue(reach.rows[WIDTH][q] >= reach.before[WIDTH][q] - 0.081 * width,
                    reach.rows[WIDTH][q] + " of " + reach.before[WIDTH][q] + " at " + reach.arc[q]);
            }
        }
    }

    @Test void nothingBeatsInAStraightReachBetweenEvenBanks() {
        for (double width : new double[] {6, 16, 40}) {
            var reach = new Reach(width, 80, 0);
            banks(EVEN, (x, z) -> 1, reach);
            for (int q = reach.at(3); q <= reach.at(77); q++) {
                assertEquals(width, reach.rows[WIDTH][q], 1e-9, "width " + width + " at " + reach.arc[q]);
                assertEquals(0, reach.rows[Z][q], 1e-9);
            }
        }
    }

    @Test void theWidePlacesOfAReachArePaidByItsQuietOnes() {
        double[] winding = {25, 0, 5, 60, 2, 0, 5, -60, 6, 0, 4, 80, 9, 0, 5, -70, 1, 0, 5, 70, 3, 0, 5, -80, 25, 0};
        for (double width : new double[] {6, 16, 40}) {
            var reach = new Reach(width, winding);
            // Up to the seventh bend the slope leaves the right bank no ground.
            Arrays.fill(reach.roomRight, reach.at(45), reach.at(60), 0);
            banks(EVEN, (x, z) -> 1, reach);
            double area = 0, narrowest = width, widest = width;
            for (int q = 1; q < reach.arc.length; q++) {
                double now = reach.rows[WIDTH][q];
                area += 0.5 * (now + reach.rows[WIDTH][q - 1]) * (reach.arc[q] - reach.arc[q - 1]);
                narrowest = Math.min(narrowest, now);
                widest = Math.max(widest, now);
            }
            double mean = area / reach.arc[reach.arc.length - 1];
            assertEquals(width, mean, 0.01 * width, "mean width");
            assertTrue(widest > 1.15 * width && narrowest > 0.75 * width && narrowest < 0.95 * width, narrowest + " to " + widest + " of " + width);
        }
    }

    @Test void onlyTheOuterBankGivesWayAndMostOfAllBelowTheTopOfTheBend() {
        for (int turn : new int[] {90, -90}) {
            boolean outer = turn < 0;
            var reach = new Reach(16, 20, 0, 5, turn, 20, 0);
            banks(EVEN, (x, z) -> 1, reach);
            double most = reach.most(20, 45, outer);
            assertTrue(most >= 0.15 * 16 && most <= 0.4 * 16, turn + " degrees: outer bank " + most);
            double below = reach.arc[reach.peak(20, 45, outer)] / 16 - 22.5;
            assertTrue(below >= 0.4 && below <= 2.6, "widest " + below + " widths below the top");
            assertTrue(reach.most(4, 41, !outer) < 0.25, "inner bank " + reach.most(4, 41, !outer));
            assertTrue(reach.most(4, 18.5, outer) < 0.25, "above the bend " + reach.most(4, 18.5, outer));
            assertTrue(reach.most(33, 41, outer) < 0.25, "far below the bend " + reach.most(33, 41, outer));
        }
    }

    @Test void aBankInHardRockStays() {
        var rock = new Reach(16, 20, 0, 5, 90, 20, 0);
        banks(EVEN, (x, z) -> 0.25, rock);
        for (boolean right : new boolean[] {false, true}) {
            assertEquals(0, rock.most(3, 42, right), 1e-9);
            assertEquals(0, rock.least(3, 42, right), 1e-9);
        }
        // Between two bends the soft bank takes what the hard one refuses.
        var half = new Reach(16, 20, 0, 5, 60, 2, 0, 5, -60, 20, 0);
        var places = RiverCrossings.of(i -> half.before[X][i], i -> half.before[Z][i], i -> half.before[BASE_WIDTH][i], i -> half.arc[i],
            half.arc.length - 1);
        assertEquals(1, places.count());
        int shallow = half.at(places.at(0) / 16);
        double x = half.before[X][shallow], z = half.before[Z][shallow], nx = half.normal[X][shallow], nz = half.normal[Z][shallow];
        banks(EVEN, (a, b) -> (a - x) * nx + (b - z) * nz < 0 ? 0.25 : 1, half);
        assertEquals(0, half.moved(shallow, false), 0.05);
        assertTrue(half.moved(shallow, true) > 0.06 * 16, "soft bank " + half.moved(shallow, true));
    }

    @Test void theBankAtTheSlopeStaysAndTheFreeOneGivesWayWhereTheFloorOpens() {
        var reach = new Reach(16, 60, 0);
        Arrays.fill(reach.roomLeft, 0);
        Arrays.fill(reach.roomRight, 16);
        Arrays.fill(reach.roomRight, reach.at(27), reach.at(33), 80);
        // A wall right behind the bank, which is judged one block outside of the water.
        banks(ground((x, z) -> z < -9.1 ? 101 : 81), (x, z) -> 1, reach);
        assertEquals(0, reach.most(3, 57, false), 1e-9);
        assertEquals(0, reach.least(3, 57, false), 1e-9);
        double open = reach.most(27, 33, true);
        assertTrue(open >= 0.08 * 16 && open <= 0.16 * 16, "free bank " + open);
        assertTrue(reach.most(3, 20, true) < 0.25 && reach.most(40, 57, true) < 0.25);
    }

    @Test void theCrossingBetweenTwoOppositeBendsIsWider() {
        var reach = new Reach(16, 20, 0, 5, 60, 2, 0, 5, -60, 20, 0);
        banks(EVEN, (x, z) -> 1, reach);
        // Without a cause of its own is the inner bank of either bend, first the right one and then the left one.
        int q = reach.at(26);
        double left = reach.moved(q, false) - reach.moved(reach.at(29.5), false), right = reach.moved(q, true) - reach.moved(reach.at(22.5), true);
        assertTrue(right > 0.04 * 16 && left > 0.04 * 16, left + " / " + right + " more than inside of the bends");
        assertTrue(reach.rows[WIDTH][q] > 1.05 * 16, "width " + reach.rows[WIDTH][q]);
        // Two bends to the same side have no crossing between them.
        var same = new Reach(16, 20, 0, 5, 60, 2, 0, 5, 60, 20, 0);
        banks(EVEN, (x, z) -> 1, same);
        assertTrue(same.moved(same.at(26), true) < 0.25, "inner bank " + same.moved(same.at(26), true));
    }

    @Test void aRiverDoesNotSwellRightBeforeItEndsInStandingWater() {
        for (double after : new double[] {1, 3}) {
            var reach = new Reach(16, 20, 0, 5, 90, after, 0);
            banks(EVEN, (x, z) -> 1, reach);
            double end = reach.arc[reach.arc.length - 1];
            for (int q = reach.at(20); q < reach.arc.length; q++) {
                double before = (end - reach.arc[q]) / 16, wider = reach.rows[WIDTH][q] / 16 - 1;
                assertTrue(wider <= 0.4 * Planform.smooth(before / 4) + 0.02, before + " widths before the end " + wider + " wider");
            }
            assertTrue(reach.most(20, 25, false) > 0.05 * 16, "the bend above still cuts its bank: " + reach.most(20, 25, false));
        }
    }

    @Test void nothingGivesWayOnASteepReach() {
        var reach = new Reach(16, 20, 0, 5, 90, 20, 0);
        for (int q = 0; q < reach.arc.length; q++) {
            reach.rows[WATER][q] = reach.before[WATER][q] = 200 - 0.04 * reach.arc[q];
            reach.rows[BED][q] = reach.rows[WATER][q] - 2;
        }
        int[] at = {0};
        var steep = ground((x, z) -> {
            // The nearest station below the last one asked for: the banks are read in order.
            double best = Double.POSITIVE_INFINITY;
            int found = 0;
            for (int q = Math.max(0, at[0] - 40); q < Math.min(reach.arc.length, at[0] + 40); q++) {
                double d = Math.hypot(x - reach.before[X][q], z - reach.before[Z][q]);
                if (d < best) {
                    best = d;
                    found = q;
                }
            }
            at[0] = found;
            return reach.before[WATER][found] + 1;
        });
        banks(steep, (x, z) -> 1, reach);
        assertTrue(reach.most(4, 41, false) < 0.25 && reach.most(4, 41, true) < 0.25,
            reach.most(4, 41, false) + " / " + reach.most(4, 41, true));
    }

    @Test void twoRiversThatWidenTowardsEachOtherKeepTheirDryGround() {
        double apart = 16 + 6;
        var one = new Reach(16, 60, 0);
        var two = new Reach(16, 60, 0);
        for (int q = 0; q < two.arc.length; q++) two.rows[Z][q] = two.before[Z][q] = apart;
        Arrays.fill(one.roomRight, 1);
        Arrays.fill(two.roomLeft, 1);
        Arrays.fill(one.roomRight, one.at(27), one.at(33), 80);
        Arrays.fill(two.roomLeft, two.at(27), two.at(33), 80);
        banks(EVEN, (x, z) -> 1, one, two);
        for (int q = one.at(3); q <= one.at(57); q++) {
            double dry = apart - 16 - one.moved(q, true) - two.moved(q, false);
            assertTrue(dry >= CourseRules.GAP_BLOCKS - 1e-9, "dry ground " + dry + " at " + one.arc[q]);
        }
        assertTrue(one.most(27, 33, true) > 0.5, "moved " + one.most(27, 33, true));
    }
}
