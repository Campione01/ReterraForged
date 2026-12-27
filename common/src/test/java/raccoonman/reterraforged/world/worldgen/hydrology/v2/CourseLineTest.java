package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.List;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.CourseLine.Refusal;

/** Natural courses over a finished network, and the rules a course obeys on ground of its own. */
class CourseLineTest {
    private static final double NODE = 12, WIDTH = 10, WATER = 70, BANK = 71;
    /** Lattice step of the valley in {@link SharedNetworkTest}. */
    private static final double GRID_NODE = 12;

    @Test
    void aNetworkKeepsItsHeldStationsAndConfluencesForAnyNumberOfWorkers() {
        var valley = new SharedNetworkTest.Valley();
        var before = SharedNetworkTest.extract(valley, SharedNetworkTest.settings(), 1, true);
        var after = SharedNetworkTest.extract(valley, SharedNetworkTest.settings().set("naturalCourses", "1"), 1, true);
        var parallel = SharedNetworkTest.extract(valley, SharedNetworkTest.settings().set("naturalCourses", "1"), 16, true);
        assertEquals(SharedNetworkTest.columns(after), SharedNetworkTest.columns(parallel));
        assertEquals(before.streams.size(), after.streams.size());
        assertTrue(after.streams.stream().anyMatch(s -> s.receivingStream >= 0));

        // The end of a tributary moves with its receiver. All other ends and the committed corridors stay.
        double farthest = 0;
        int moved = 0;
        for (int k = 0; k < after.streams.size(); k++) {
            var old = before.streams.get(k);
            var s = after.streams.get(k);
            var held = new BitSet();
            held.set(0);
            for (var link : old.phaseLinks) {
                held.set(ChannelNetwork.atOrBefore(old.param, link.start()), ChannelNetwork.atOrAfter(old.param, link.end()) + 1);
            }
            if (s.receivingStream < 0) held.set(old.x.length - 1);
            else if (old.x[old.mouthVertex] != s.x[s.mouthVertex] || old.z[old.mouthVertex] != s.z[s.mouthVertex]) moved++;
            for (int i = held.nextSetBit(0); i >= 0; i = held.nextSetBit(i + 1)) {
                int at = ChannelNetwork.atOrAfter(s.param, old.param[i]);
                for (int row = 0; row < 7; row++) {
                    assertEquals(ChannelNetwork.profile(old)[row][i], ChannelNetwork.profile(s)[row][at], "stream " + k + " row " + row);
                }
            }
            for (int i = 1; i < s.x.length; i++) {
                assertTrue(s.param[i] > s.param[i - 1]);
                assertTrue(s.water[i] <= s.water[i - 1]);
                double x = ChannelNetwork.valueAt(old.x, old.param, s.param[i]), z = ChannelNetwork.valueAt(old.z, old.param, s.param[i]);
                farthest = Math.max(farthest, Math.hypot(s.x[i] - x, s.z[i] - z));
            }
            if (s.receivingStream >= 0) {
                var trunk = after.streams.get(s.receivingStream);
                assertEquals(trunk.x[s.joinStation], s.x[s.mouthVertex]);
                assertEquals(trunk.z[s.joinStation], s.z[s.mouthVertex]);
                assertEquals(trunk.water[s.joinStation], s.water[s.mouthVertex]);
                assertEquals(trunk.water[s.joinStation], s.joinWater);
                assertTrue(s.terminalRepairStart < s.param[s.mouthVertex]);
            }
        }
        assertTrue(moved > 0, "every tributary ends at its old station");
        assertTrue(farthest > GRID_NODE / 2, "no river has a course of its own: " + farthest);
    }

    @Test
    void aStoredCourseHasFewerVerticesAndNoWaterBeyondTheMargin() {
        var valley = new SharedNetworkTest.Valley();
        var network = SharedNetworkTest.extract(valley, SharedNetworkTest.settings().set("naturalCourses", "1"), 1, true);
        var stored = ChannelVectors.build(network, valley.state, new ReadParameters(), 0, 0);
        int drawn = 0;
        double farthest = 0, steepest = 0;
        for (int s = 0; s < network.streams.size(); s++) {
            var stream = network.streams.get(s);
            drawn += stream.x.length;
            for (int i = 0; i < stream.x.length; i++) {
                double margin = Double.POSITIVE_INFINITY, level = Double.POSITIVE_INFINITY;
                for (int q = stored.start[s]; q + 1 < stored.start[s + 1]; q++) {
                    double dx = (double) stored.x[q + 1] - stored.x[q], dz = (double) stored.z[q + 1] - stored.z[q];
                    double t = ChannelNetwork.clamp01(((stream.x[i] - stored.x[q]) * dx + (stream.z[i] - stored.z[q]) * dz) / (dx * dx + dz * dz));
                    double offset = Math.hypot(stored.x[q] + t * dx - stream.x[i], stored.z[q] + t * dz - stream.z[i]);
                    double width = EpochPlanformCorridor.lerp(stored.width[q], stored.width[q + 1], t);
                    if (offset + 0.5 * Math.abs(width - stream.width[i]) >= margin) continue;
                    margin = offset + 0.5 * Math.abs(width - stream.width[i]);
                    level = Math.abs(EpochPlanformCorridor.lerp(stored.water[q], stored.water[q + 1], t) - stream.water[i]);
                }
                farthest = Math.max(farthest, margin);
                steepest = Math.max(steepest, level);
            }
            for (int q = stored.start[s] + 1; q < stored.start[s + 1]; q++) assertTrue(stored.water[q] <= stored.water[q - 1]);
        }
        // The stored numbers are floats.
        assertTrue(farthest <= ChannelVectors.THIN_MARGIN + 1e-4, "water " + farthest + " blocks beyond its course");
        assertTrue(steepest <= ChannelVectors.COURSE_LEVEL + 1e-4, "level off by " + steepest);
        assertTrue(stored.x.length < 0.8 * drawn, stored.x.length + " of " + drawn + " vertices stored");
    }

    @Test
    void swingUsesTheFloorAndStaysOutOfHighGroundTerracesAndLakes() {
        var river = river(42, WATER, 0, 0, 80, 0);
        double[][] open = draw(new Floor(), river)[0].rows();
        double most = 0, least = 0;
        for (double z : open[1]) {
            most = Math.max(most, z);
            least = Math.min(least, z);
        }
        assertTrue(most > 8 && least < -8, "no swing on an open floor: " + least + " to " + most);
        for (int i = 1; i + 1 < open[0].length; i++) {
            int a = Math.max(0, i - 2), b = Math.min(open[0].length - 1, i + 2);
            assertTrue(Math.abs(ChannelNetwork.menger(open[0], open[1], a, i, b)) * CourseRules.MIN_RADIUS_WIDTHS * WIDTH < 1.05);
        }

        // The floor ends seven blocks from the water in the south and at a terrace in the north.
        var narrow = new Floor() {
            @Override public double height(double x, double z) { return z > 12 ? BANK + (z - 12) : BANK; }
            @Override public boolean terrace(double x, double z, double bankTop) { return z < -14; }
        };
        double[][] rows = draw(narrow, river)[0].rows(), normal = ChannelNetwork.normals(rows);
        double swing = 0;
        for (int i = 0; i < rows[0].length; i++) {
            swing = Math.max(swing, Math.abs(rows[1][i]));
            for (int side = -1; side <= 1; side += 2) {
                double reach = side * (WIDTH / 2 + CourseRules.BANK_BLOCKS);
                assertTrue(!narrow.terrace(rows[0][i] + reach * normal[0][i], rows[1][i] + reach * normal[1][i], BANK));
            }
        }
        assertTrue(swing > 3, "no swing on the narrow floor: " + swing);
        assertTrue(deepestCut(narrow, rows) <= CourseRules.freeCut(WIDTH) + 0.1);

        // Between two gentle slopes a river of ten blocks cuts deeper than a brook may, but no deeper than its share.
        var valley = new Floor() {
            @Override public double height(double x, double z) { return BANK + Math.max(0, Math.abs(z) - 12) / 3; }
        };
        double cut = deepestCut(valley, draw(valley, river)[0].rows());
        assertEquals(CourseRules.FREE_BANK_BLOCKS, CourseRules.freeCut(3));
        assertTrue(cut > CourseRules.FREE_BANK_BLOCKS && cut <= CourseRules.freeCut(WIDTH) + 0.1, "a cut of " + cut);

        // The stored river touches a lake with its northern bank. It may do that, but not go any deeper into the lake.
        var shore = new Floor() {
            @Override public Refusal refusal(double x, double z) { return z < -WIDTH / 2 ? Refusal.LAKE : null; }
        };
        double south = 0;
        for (double z : draw(shore, river)[0].rows()[1]) {
            assertTrue(z >= -WIDTH / 2);
            south = Math.max(south, z);
        }
        assertTrue(south > 8, "no swing away from the lake: " + south);
    }

    @Test
    void onlyAnAbandonedFloorOverTheBankIsATerrace() {
        int steps = new SharedNetworkTest.Valley().state.floorRecord.steps, abandoned = steps - TerraceClasses.ABANDONED_STEPS;
        float bank = SharedNetworkTest.BANK, terrace = bank + (float) TerraceClasses.MIN_HEIGHT + 1;
        var own = courses(steps, bank);
        assertEquals(own, courses(abandoned, bank));
        assertEquals(own, courses(abandoned + 1, terrace));
        assertNotEquals(own, courses(abandoned, terrace));
    }

    /** The columns of a network with natural courses in a valley that is one floor, left at this step. */
    private static List<String> courses(int step, float height) {
        var valley = new SharedNetworkTest.Valley();
        var floor = valley.state.floorRecord;
        for (int node = 0; node < floor.size(); node++) floor.put(node, height, 0, step);
        return SharedNetworkTest.columns(SharedNetworkTest.extract(valley, SharedNetworkTest.settings().set("naturalCourses", "1"), 1, true));
    }

    @Test
    void aCornerIsRoundedUnlessAHillFillsItsInside() {
        var river = river(42, WATER, 0, 0, 20, 0, 20, 20);
        var round = draw(new Floor(), river)[0];
        assertEquals(0, sum(round.census().smoothingRefused));
        assertTrue(sharpestTurn(round.rows()) < 45, "a corner of " + sharpestTurn(round.rows()));

        // Terraces take the swing and leave the smoothing.
        var terraced = draw(new Floor() {
            @Override public boolean terrace(double x, double z, double bankTop) { return true; }
        }, river)[0];
        assertTrue(terraced.census().swingConfined[Refusal.TERRACE.ordinal()] > terraced.census().length / 2);
        assertEquals(0, terraced.census().stayedAngular);
        assertTrue(sharpestTurn(terraced.rows()) < 45, "a corner of " + sharpestTurn(terraced.rows()));

        // Six blocks inside the corner the ground rises much more than the stored river cuts anywhere.
        var hill = new Floor() {
            @Override public double height(double x, double z) {
                return BANK + 8 * ChannelNetwork.clamp01(Math.min(20 * NODE - 6 - x, z - 6) / 4);
            }
        };
        var kept = draw(hill, river)[0];
        assertTrue(kept.census().smoothingRefused[Refusal.HIGH_BANK.ordinal()] > 0);
        double[][] rows = kept.rows();
        for (int i = 0; i < rows[0].length; i++) assertTrue(hill.height(rows[0][i], rows[1][i]) <= BANK + 2);
        // Vertices of the stored line are still there, and the held ends have not moved at all.
        for (int i : new int[] {0, 1, river.mouth() - 1, river.mouth()}) {
            for (int row = 0; row < 7; row++) assertEquals(river.rows()[row][i], rows[row][kept.index()[i]]);
        }
    }

    @Test
    void anEndKeepsItsPointAndNotTheCornersBesideIt() {
        // A mouth in the sea, one with a way on into it, and the outlet of a lake. Corners in nodes, as the lattice has them.
        double[][] corners = {{1, -22, 1, -2, -1, 0, 0, 0}, {-22, 0, -2, 0, -1, 1, 0, 0, 2, 0}, {0, 0, -1, -1, 0, -2, 0, -22}};
        CourseLine.Ground[] grounds = {
            new Floor() {
                @Override public Refusal refusal(double x, double z) {
                    return Math.max(Math.abs(x), Math.abs(z)) < NODE / 2 || x < 0 && z > NODE / 2 ? Refusal.OUTSIDE_LAND : null;
                }
            },
            new Floor() {
                @Override public Refusal refusal(double x, double z) { return x > -NODE / 2 ? Refusal.OUTSIDE_LAND : null; }
            },
            new Floor() {
                @Override public Refusal refusal(double x, double z) {
                    return x > -NODE / 2 && z > -NODE / 2 || Math.max(Math.abs(x + NODE), Math.abs(z + NODE)) < NODE / 2 ? Refusal.LAKE : null;
                }
            }};
        for (int k = 0; k < corners.length; k++) {
            var river = river(42, WATER, corners[k]);
            int last = river.mouth();
            river.held().clear();
            assertTrue(sharpestTurn(river.rows()) > 60, "no corner to begin with: " + sharpestTurn(river.rows()));
            var drawn = draw(grounds[k], river)[0];
            double[][] rows = drawn.rows();
            assertTrue(sharpestTurn(rows) < 45, "a corner of " + sharpestTurn(rows) + " at end " + k);
            for (int row = 0; row < 7; row++) {
                assertEquals(river.rows()[row][0], rows[row][0]);
                assertEquals(river.rows()[row][last], rows[row][drawn.index()[last]]);
            }
        }

        // The lake goes on along the whole river. Two widths from where the river leaves it, it is foreign ground again.
        var shore = new Floor() {
            @Override public Refusal refusal(double x, double z) { return x < NODE / 2 || z < -WIDTH / 2 ? Refusal.LAKE : null; }
        };
        var river = river(42, WATER, 0, 0, 80, 0);
        river.held().clear();
        double[][] rows = draw(shore, river)[0].rows();
        double end = NODE / 2 + CourseRules.END_NODES * NODE;
        for (int i = 0; i < rows[0].length; i++) assertTrue(rows[0][i] <= end + NODE || rows[1][i] >= -WIDTH / 2, "in the lake at " + rows[0][i]);
    }

    @Test
    void aReceiverBendsThroughTheEndOfItsTributaryAndStaysOffItsAxisBeforeTheMouth() {
        int corner = 20;
        double mouth = CourseRules.MOUTH_WIDTHS * WIDTH + CourseRules.MOUTH_NODES * NODE, taper = CourseRules.MOUTH_TAPER_WIDTHS * WIDTH;
        // The tributary ends on a corner of the receiver, first from the outside of the bend and then from its inside.
        for (double[] source : new double[][] {{32, -12}, {8, 12}}) {
            var receiver = river(42, WATER, 0, 0, corner, 0, corner, corner);
            receiver.held().set(corner);
            double[][] rows = river(7, WATER + 1, source[0], source[1], corner, 0).rows();
            var approach = new BitSet();
            approach.set(0, 2);
            approach.set(rows[0].length - 1 - (int) Math.ceil(2 * WIDTH / NODE), rows[0].length);
            var tributary = new RiverCourses.River(rows, rows[0].length - 1, approach, 7, 0, corner);
            var drawn = draw(new Floor(), receiver, tributary);

            double[][] bent = drawn[0].rows();
            for (int row = 0; row < 7; row++) assertEquals(receiver.rows()[row][corner], bent[row][drawn[0].index()[corner]]);
            double[] arc = ChannelNetwork.arc(drawn[1].rows());
            double end = arc[arc.length - 1];
            assertTrue(sharpestTurn(bent) < 60, "a corner of " + sharpestTurn(bent));
            // The approach was certified on the axis of the tributary. The bank between the two begins a little before.
            assertTrue(gap(bent, upTo(drawn[1].rows(), end - mouth)) + WIDTH / 2 > 1);
            assertTrue(gap(bent, upTo(drawn[1].rows(), end - mouth - taper)) >= CourseRules.GAP_BLOCKS);
        }
    }

    @Test
    void neighboursKeepTheirGapWhicheverIsDrawnFirst() {
        // Two rivers 28 blocks apart, the second one two blocks higher: five dry blocks between them, or what they have today.
        var low = river(42, WATER, 0, 0, 80, 0);
        var high = river(7, WATER + 2, 0, 28 / NODE, 80, 28 / NODE);
        var ground = new Floor() {
            @Override public double height(double x, double z) { return z > 14 ? BANK + 2 : BANK; }
        };
        var one = draw(ground, low, high);
        var other = draw(ground, high, low);
        for (int row = 0; row < 7; row++) {
            assertArrayEquals(one[0].rows()[row], other[1].rows()[row]);
            assertArrayEquals(one[1].rows()[row], other[0].rows()[row]);
        }
        double required = Math.min(28 - WIDTH, CourseRules.gap(2));
        assertTrue(gap(one[0].rows(), one[1].rows()) >= required - 1e-9, "gap " + gap(one[0].rows(), one[1].rows()));
        double alone = gap(draw(new Floor(), low)[0].rows(), draw(new Floor(), high)[0].rows());
        assertTrue(alone < required, "the rivers would not meet without the rule: " + alone);

        // Beside a river that does not move there is more room, up to the same gap.
        high.held().set(0, high.mouth() + 1);
        var beside = draw(ground, low, high);
        assertEquals(null, beside[1]);
        double left = gap(beside[0].rows(), high.rows());
        assertTrue(left >= required - 1e-9 && left < gap(one[0].rows(), high.rows()), "gap " + left);
    }

    /**
     * Four fields of short rivers round a station have more bands than {@link CourseNeighbours.Nearby} keeps, each field alone has fewer. The
     * ground belongs to another river where it does so in one of the fields, whether the bands of all of them fit or not.
     */
    @Test
    void aStationWithMoreBandsThanFitIsComparedWithAllOfThem() {
        var rules = new CourseRules(new ChannelNetwork.Parameters().set("c4Hydraulics", "1"), NODE, new ReadParameters());
        var own = river(42, WATER, -6, 0, 6, 0);
        var all = new ArrayList<RiverCourses.River>(List.of(own));
        var fields = new ArrayList<CourseNeighbours.Nearby>();
        for (int field = 0; field < 4; field++) {
            int east = field % 2 == 0 ? -1 : 1, south = field < 2 ? -1 : 1;
            var rivers = new ArrayList<RiverCourses.River>(List.of(own));
            for (double z = 40; z < 170; z += WIDTH + 4) {
                var river = river(field, WATER + 1, east * 3, south * z / NODE, east * 17, south * z / NODE);
                // The bands of every third river do not move, so that a way may cross one.
                if (rivers.size() % 3 == 0) river.held().set(0, river.mouth() + 1);
                rivers.add(river);
            }
            all.addAll(rivers.subList(1, rivers.size()));
            fields.add(new CourseNeighbours(rivers, rules).new Nearby());
        }
        var together = new CourseNeighbours(all, rules).new Nearby();
        var random = new java.util.Random(7);
        int crowded = 0, roomy = 0, free = 0;
        int[] alone = new int[fields.size()];
        for (int round = 0; round < 4_000; round++) {
            var station = new CourseNeighbours.Station(0, 6 * NODE, rules.farArm(WIDTH), 0, 0, WATER);
            // Two places of one station, the second one usually farther out.
            for (double most : new double[] {30, 90}) {
                double px = most * (2 * random.nextDouble() - 1), pz = most * (2 * random.nextDouble() - 1);
                double dry = 1 + 1.5 * most * random.nextDouble(), relief = random.nextInt(3);
                int inFields = 0, last = -1;
                for (int field = 0; field < fields.size(); field++) {
                    if (!fields.get(field).taken(station, px, pz, relief, dry)) continue;
                    inFields++;
                    last = field;
                }
                assertEquals(inFields > 0, together.taken(station, px, pz, relief, dry), px + " " + pz + " " + dry + " " + relief);
                boolean fits = bandsWithin(all, Math.max(Math.abs(px), Math.abs(pz)) + dry + CourseRules.MAX_GAP_BLOCKS) <= CourseNeighbours.NEARBY_BANDS;
                if (inFields == 0) free++;
                else if (fits) roomy++;
                else crowded++;
                if (inFields == 1 && !fits) alone[last]++;
            }
        }
        assertTrue(free > 100 && roomy > 100 && crowded > 100, free + " free, " + roomy + " taken among few, " + crowded + " among many");
        for (int count : alone) assertTrue(count > 10, "taken by one field alone among many: " + Arrays.toString(alone));
        assertTrue(bandsWithin(all.subList(0, 1 + (all.size() - 1) / 4), 1_000) <= CourseNeighbours.NEARBY_BANDS, "a field alone has too many bands");
    }

    /** Bands whose box reaches into the square round the origin that ends this far away. */
    private static int bandsWithin(List<RiverCourses.River> rivers, double blocks) {
        int bands = 0;
        for (var river : rivers) {
            double[] x = river.rows()[0], z = river.rows()[1];
            for (int i = 0; i + 1 < x.length; i++) {
                if (Math.min(Math.abs(x[i]), Math.abs(x[i + 1])) <= blocks + WIDTH / 2 && Math.abs(z[i]) <= blocks + WIDTH / 2) bands++;
            }
        }
        return bands;
    }

    /** Level ground as high as the banks. */
    private static class Floor implements CourseLine.Ground {
        @Override public double height(double x, double z) { return BANK; }
        @Override public Refusal refusal(double x, double z) { return null; }
        @Override public boolean terrace(double x, double z, double bankTop) { return false; }
    }

    private static CourseLine.Drawn[] draw(CourseLine.Ground ground, RiverCourses.River... rivers) {
        var rules = new CourseRules(new ChannelNetwork.Parameters().set("c4Hydraulics", "1"), NODE, new ReadParameters());
        var drawn = new CourseLine.Drawn[rivers.length];
        try (var workers = new RowParallel(1)) {
            RiverCourses.draw(List.of(rivers), drawn, rules, ground, (river, rows, from) -> true, workers, bytes -> {}, SolveControl.NONE);
        }
        return drawn;
    }

    /** A river with a vertex at every node between the corners, given in nodes. The outer two vertices of each end are held. */
    private static RiverCourses.River river(int seed, double water, double... corners) {
        var points = new ArrayList<double[]>();
        points.add(new double[] {corners[0] * NODE, corners[1] * NODE});
        for (int c = 2; c < corners.length; c += 2) {
            double[] from = {corners[c - 2] * NODE, corners[c - 1] * NODE};
            double dx = corners[c] * NODE - from[0], dz = corners[c + 1] * NODE - from[1];
            int steps = (int) Math.round(Math.max(Math.abs(dx), Math.abs(dz)) / NODE);
            for (int i = 1; i <= steps; i++) points.add(new double[] {from[0] + dx * i / steps, from[1] + dz * i / steps});
        }
        int count = points.size();
        double[][] rows = new double[7][count];
        for (int i = 0; i < count; i++) {
            double[] column = {points.get(i)[0], points.get(i)[1], water - 0.0005 * NODE * i, water - 2, WIDTH, WIDTH, i};
            for (int row = 0; row < 7; row++) rows[row][i] = column[row];
        }
        var held = new BitSet();
        held.set(0, 2);
        held.set(count - 2, count);
        return new RiverCourses.River(rows, count - 1, held, seed, -1, -1);
    }

    /** How far the ground stands over the top of the banks of a drawn river, where it is highest. */
    private static double deepestCut(Floor ground, double[][] rows) {
        double[][] normal = ChannelNetwork.normals(rows);
        double deepest = 0;
        for (int i = 0; i < rows[0].length; i++) {
            for (int side = -1; side <= 1; side += 2) {
                double reach = side * (WIDTH / 2 + CourseRules.BANK_BLOCKS);
                deepest = Math.max(deepest, ground.height(rows[0][i] + reach * normal[0][i], rows[1][i] + reach * normal[1][i]) - rows[2][i] - 1);
            }
        }
        return deepest;
    }

    /** The first blocks of a river. */
    private static double[][] upTo(double[][] rows, double blocks) {
        double[] arc = ChannelNetwork.arc(rows);
        int last = ChannelNetwork.atOrBefore(arc, blocks) + 1;
        double[][] result = new double[rows.length][];
        for (int row = 0; row < rows.length; row++) {
            result[row] = Arrays.copyOf(rows[row], last + 1);
            result[row][last] = ChannelNetwork.valueAt(rows[row], arc, blocks);
        }
        return result;
    }

    private static double sum(double[] values) {
        double sum = 0;
        for (double value : values) sum += value;
        return sum;
    }

    /** Largest change of direction from one width to the next, in degrees. */
    private static double sharpestTurn(double[][] rows) {
        double[] arc = ChannelNetwork.arc(rows);
        double sharpest = 0;
        for (double at = WIDTH; at + WIDTH < arc[arc.length - 1]; at++) {
            double[][] p = new double[3][];
            for (int k = 0; k < 3; k++) {
                double t = at + (k - 1) * WIDTH;
                p[k] = new double[] {ChannelNetwork.valueAt(rows[0], arc, t), ChannelNetwork.valueAt(rows[1], arc, t)};
            }
            double a = Math.atan2(p[1][1] - p[0][1], p[1][0] - p[0][0]), b = Math.atan2(p[2][1] - p[1][1], p[2][0] - p[1][0]);
            sharpest = Math.max(sharpest, Math.abs(Math.toDegrees(Math.IEEEremainder(b - a, 2 * Math.PI))));
        }
        return sharpest;
    }

    /** Smallest dry distance between two bands of equal width, in blocks. */
    private static double gap(double[][] a, double[][] b) {
        double nearest = Double.POSITIVE_INFINITY;
        for (double[][][] pair : new double[][][][] {{a, b}, {b, a}}) {
            double[][] p = pair[0], q = pair[1];
            for (int i = 0; i < p[0].length; i++) {
                for (int k = 0; k + 1 < q[0].length; k++) {
                    double dx = q[0][k + 1] - q[0][k], dz = q[1][k + 1] - q[1][k];
                    double t = ChannelNetwork.clamp01(((p[0][i] - q[0][k]) * dx + (p[1][i] - q[1][k]) * dz) / (dx * dx + dz * dz));
                    nearest = Math.min(nearest, Math.hypot(q[0][k] + t * dx - p[0][i], q[1][k] + t * dz - p[1][i]));
                }
            }
        }
        return nearest - WIDTH;
    }
}
