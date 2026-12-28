package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.BitSet;
import java.util.List;

import org.junit.jupiter.api.Test;

/** Tributaries of a receiver that flows east along z = 0 and is 20 blocks wide. They are half as wide. */
class CourseJoinsTest {
    @Test void aLaterSurveyFailureCannotPassAnEarlierCertificate() {
        try (var workers = new RowParallel(4)) {
            var batch = new CourseTrials(workers, 1024, 4, new BitSet());
            var order = new java.util.ArrayList<Integer>();
            for (int k = 0; k < 4; k++) {
                int river = k;
                batch.add(new CourseTrials.Trial() {
                    @Override public int river() { return river; }
                    @Override public long bytes() { return 4 - river; }
                    @Override public void prepare(boolean onLane) {
                        if (river == 2) throw new IllegalArgumentException("survey");
                    }
                    @Override public boolean accept() {
                        order.add(river);
                        if (river == 1) throw new IllegalStateException("certificate");
                        return true;
                    }
                });
            }
            assertEquals("certificate", assertThrows(IllegalStateException.class, batch::publish).getMessage());
            assertEquals(List.of(0, 1), order);
        }
    }

    @Test void anIndexedReturnFindsBothSidesAndKeepsTheEarlierChordOnATie() {
        double[][] line = new double[2][130];
        for (int i = 0; i <= 64; i++) {
            line[0][i] = line[0][129 - i] = 4 * i;
            line[1][129 - i] = 20;
        }
        var chords = new CourseChords(line, line[0].length, 120, Double.POSITIVE_INFINITY);
        chords.index();
        chords.nearest(33, 19);
        assertEquals(120, chords.before);
        chords.nearest(33, 10);
        assertEquals(8, chords.before);
        assertEquals(0.25, chords.fraction);
        assertTrue(chords.within(33, 10, 10));
        assertFalse(chords.within(33, 10, Math.nextDown(10.0)));
    }

    @Test
    void rainOpensTheAngleWithinTheApprovedRange() {
        double dry = CourseApproach.angle(50, Drivers.CLIFF_RAIN_DRY);
        double wet = CourseApproach.angle(50, Drivers.CLIFF_RAIN_HUMID);
        assertTrue(dry >= 35 && dry < 50 && wet > 50 && wet <= 65);
        assertEquals(35, CourseApproach.angle(15, 0));
        assertEquals(65, CourseApproach.angle(90, 2));
    }

    private static final double NODE = 8, WIDTH = 20, NARROW = 10, WATER = 70, BANK = 71;
    /** Slope of the receiver, and vertex of its old station where most tributaries end. */
    private static final double SLOPE = 0.002;
    private static final int JOIN = 40;

    @Test void competingOpenTailsKeepBothContactsOnASparseTrunkInEitherOrder() {
        var terrain = new CourseValley(800, 16, 1).rules.valley;
        var land = new CourseTerrain(terrain.floor(), terrain.lattice(), terrain.originX(), terrain.originZ(), terrain.rock(),
            (x, z) -> 0.85F, List.of());
        var rules = new CourseRules(rules().network, NODE, new ReadParameters(), land);
        double[][] trunk = new double[7][3];
        for (int i = 0; i < 3; i++) put(trunk, i, (i - 1) * 20, 0, WATER, 3, 16);
        BitSet held = new BitSet();
        held.set(0, 3);
        var receiver = new RiverCourses.River(trunk, 2, held, 42, -1, -1);
        var west = openTail(-56);
        var east = openTail(-40);
        double[][][] expected = new double[2][][];
        for (int swap = 0; swap < 2; swap++) {
            var rivers = swap == 0 ? List.of(receiver, west, east) : List.of(receiver, east, west);
            try (var workers = new RowParallel(swap == 0 ? 1 : 4)) {
                var network = RiverCourses.draw(rivers, new CourseLine.Drawn[3], rules, new Floor(),
                    (river, rows, from) -> true, workers, bytes -> {}, SolveControl.NONE);
                assertTrue(network.lost().isEmpty(), network.lost().toString());
                var joins = network.joins();
                int a = 1 + swap, b = 2 - swap;
                assertTrue(trunk[0][joins.join(b)] - trunk[0][joins.join(a)] >= 10);
                for (int k = 0; k < 2; k++) {
                    int n = k == 0 ? a : b;
                    double[][] line = joins.rows(n);
                    assertTrue(joins.bend(n) >= 0);
                    assertEquals(trunk[0][joins.join(n)], line[0][line[0].length - 1]);
                    if (swap == 0) expected[k] = line;
                    else for (int r = 0; r < line.length; r++) assertArrayEquals(expected[k][r], line[r]);
                }
            }
        }
    }

    private static RiverCourses.River openTail(double x) {
        double[][] rows = new double[7][2];
        put(rows, 0, x, -48, WATER, 2, 8);
        put(rows, 1, 0, 0, WATER, 2, 8);
        return new RiverCourses.River(rows, 1, new BitSet(), 7, 0, 1, 0, true);
    }

    @Test
    void theRaisedPrefixAndTheSpliceMustHaveBanksBeforeCertification() {
        var valley = new CourseValley(800, 16, 1);
        var trunk = receiver();
        Arrays.fill(trunk.rows()[2], 105);
        Arrays.fill(trunk.rows()[3], 102);
        var branch = tributary(3, WATER, JOIN, 0, -12);
        for (int i = 0; i <= branch.mouth(); i++) {
            double level = i == 0 ? 110 : i == 1 ? 101 : 100;
            branch.rows()[2][i] = level;
            branch.rows()[3][i] = level - 2;
        }
        // First contact at 100 becomes 105. The prefix at 101 rises to 105.5 over a bank at 102.
        for (int side : new int[] {-1, 1}) {
            var ground = new Floor() {
                @Override public double height(double x, double z) {
                    if (z <= -95) return 111;
                    return z < -81 && side * (x - JOIN * NODE) > 0 ? 102 : 106;
                }
            };
            var joins = new CourseJoins(List.of(trunk, branch), new CourseLine.Drawn[2], valley.rules, ground,
                (k, rows, from) -> from >= 1, new int[CourseJoins.Refusal.values().length], SolveControl.NONE);
            assertTrue(joins.lead().get(1));
            assertTrue(joins.refused(1)[CourseJoins.Refusal.LOW_BANK.ordinal()] > 0);
            assertEquals(101, joins.rows(1)[2][1]);
        }
    }

    @Test
    void aTributaryMeetsItsReceiverDownstreamAtAnAcuteAngleWhateverItsOldLineDid() {
        // From behind, square, and against the flow, from both sides. The last nodes of the square one are a staircase.
        double[][] sources = {{-20, -20}, {0, -24}, {16, -16}, {-20, 20}, {0, 24}, {16, 16}};
        for (double[] source : sources) {
            var receiver = receiver();
            var tributary = tributary(3, WATER, JOIN, source[0], source[1]);
            var net = draw(new Floor(), receiver, tributary);
            check(net, 1);
            double angle = angle(net.joins(), 1);
            assertTrue(angle >= 20 && angle <= 75, "an angle of " + angle + " from " + source[0] + " " + source[1]);
            // The receiver passes as if there were no tributary: without a corner, and nowhere near the old station.
            double alone = sharpest(draw(new Floor(), receiver).joins().rows(0));
            assertTrue(sharpest(net.joins().rows(0)) <= alone + 3, "a corner in the receiver");
            assertTrue(distance(net.joins().rows(0), JOIN * NODE, 0) > 3);
            assertTrue(sharpest(net.joins().rows(1)) < 50, "a corner of " + sharpest(net.joins().rows(1)));
        }
    }

    @Test
    void twoTributariesAtOnePlaceStayApartUpToTheBank() {
        double[][][] pairs = {{{0, -24}, {0, 24}}, {{-20, -20}, {0, -24}}, {{-20, -20}, {16, -16}}};
        for (double[][] pair : pairs) {
            var net = draw(new Floor(), receiver(), tributary(3, WATER, JOIN, pair[0][0], pair[0][1]), tributary(4, WATER + 1, JOIN, pair[1][0], pair[1][1]));
            check(net, 1);
            check(net, 2);
            double[][] trunk = net.joins().rows(0), a = net.joins().rows(1), b = net.joins().rows(2);
            for (int i = 0; i < a[0].length; i++) {
                if (distance(trunk, a[0][i], a[1][i]) <= WIDTH / 2) continue;
                for (int k = 0; k < b[0].length; k++) {
                    if (distance(trunk, b[0][k], b[1][k]) <= WIDTH / 2) continue;
                    assertTrue(Math.hypot(a[0][i] - b[0][k], a[1][i] - b[1][k]) - NARROW >= CourseRules.GAP_BLOCKS,
                        "no bank between them at " + a[0][i] + " " + a[1][i]);
                }
            }
        }
    }

    @Test
    void aTributaryShorterThanTwoWidthsOfItsReceiverBendsFromItsSourceOn() {
        for (int nodes = 3; nodes <= 5; nodes++) {
            var tributary = tributary(3, WATER, JOIN, 0, -nodes);
            assertTrue(ChannelNetwork.arc(tributary.rows())[tributary.mouth()] <= 2 * WIDTH);
            assertEquals(0, tributary.tail());
            var net = draw(new Floor(), receiver(), tributary);
            check(net, 1);
            assertEquals(-nodes * NODE, net.joins().rows(1)[1][0]);
        }
    }

    @Test
    void aSteepTributaryFallsToTheLevelOfItsReceiverBeforeItIsInItsWater() {
        double[][] rows = tributary(3, WATER, JOIN, -20, -20).rows();
        int end = rows[0].length - 1;
        for (int i = 0; i < end; i++) {
            rows[2][i] += 0.4 * NODE * (end - i);
            rows[3][i] += 0.4 * NODE * (end - i);
        }
        var net = draw(new Slope(), receiver(), tributary(rows, 3, JOIN));
        check(net, 1);
        double[][] drawn = net.joins().rows(1), trunk = net.joins().rows(0);
        int inside = 0;
        for (int i = 0; i < drawn[0].length; i++) {
            if (distance(trunk, drawn[0][i], drawn[1][i]) >= (WIDTH + NARROW) / 2) continue;
            assertEquals(nearestWater(trunk, drawn[0][i], drawn[1][i]), drawn[2][i], 0.05);
            inside++;
        }
        assertTrue(inside > 2);
    }

    @Test
    void besideALakeAndASeaMouthTheBendKeepsToItsLandAndItsRiver() {
        // A lake begins six nodes downstream of the old station, on the side of the tributary.
        double shore = (JOIN + 6) * NODE;
        var lake = new Floor() {
            @Override public CourseLine.Refusal refusal(double x, double z) { return x > shore && z < -WIDTH / 2 ? CourseLine.Refusal.LAKE : null; }
        };
        var net = draw(lake, receiver(), tributary(3, WATER, JOIN, 0, -24));
        check(net, 1);
        for (int i = 0; i < net.joins().rows(1)[0].length; i++) assertTrue(net.joins().rows(1)[0][i] <= shore);

        // The receiver ends in the sea two nodes after the old station.
        var last = receiver(0, WATER, JOIN + 2);
        net = draw(new Floor(), last, tributary(3, WATER, JOIN, 0, -24));
        check(net, 1);
        assertTrue(net.joins().join(1) < net.joins().index(0)[last.mouth()]);
    }

    @Test
    void aTributaryEndsAboveOrBelowAWaterfallAndNotAtIt() {
        double reach = rules().sideReach;
        for (int fall = JOIN - 2; fall <= JOIN + 3; fall++) {
            // The receiver falls by 20 blocks from this node to the next one, and the ground with it.
            double edge = (fall + 0.5) * NODE;
            var receiver = receiver();
            for (int i = fall + 1; i <= receiver.mouth(); i++) for (int row = 2; row < 4; row++) receiver.rows()[row][i] -= 20;
            var ground = new Floor() {
                @Override public double height(double x, double z) { return x > edge ? BANK - 20 : BANK; }
            };
            var tributary = tributary(3, WATER + 1, JOIN, 0, -24);
            if (fall < JOIN) for (int row = 2; row < 4; row++) for (int i = 0; i <= tributary.mouth(); i++) tributary.rows()[row][i] -= 20;
            var net = draw(ground, receiver, tributary);
            check(net, 1);
            double[][] trunk = net.joins().rows(0);
            double[] arc = ChannelNetwork.arc(trunk);
            double end = arc[net.joins().join(1)];
            double drop = ChannelNetwork.valueAt(trunk[2], arc, end - WIDTH / 2) - ChannelNetwork.valueAt(trunk[2], arc, end + reach);
            assertTrue(drop <= CourseRules.JOIN_FALL_BLOCKS, "ends " + drop + " blocks above the foot of a fall at node " + fall);
        }
    }

    @Test
    void aTributaryDoesNotRunBesideItsReceiverBehindAStrip() {
        // It comes down to four blocks from the receiver and runs beside it, first shorter than its tail and then much longer.
        double most = CourseRules.STRIP_WIDTHS * NARROW;
        for (int beside : new int[] {8, 26}) {
            double[][] rows = beside(beside);
            assertTrue(strip(receiver().rows(), rows) > most);
            var net = draw(new Floor(), receiver(), tributary(rows, 3, JOIN));
            check(net, 1);
            double strip = strip(net.joins().rows(0), net.joins().rows(1));
            assertTrue(strip <= most, "a strip of " + strip + " blocks");
            assertEquals(rows[1][0], net.joins().rows(1)[1][0]);
        }

        // A bend with a strip is still better than the old end, if the certificate allows no other.
        var receiver = receiver();
        receiver.held().set(0, receiver.mouth() + 1);
        var net = draw(new Floor(), (river, rows, from) -> strip(receiver.rows(), rows) > most, 1, receiver, tributary(beside(8), 3, JOIN));
        check(net, 1);
        assertTrue(net.refusedBends()[CourseJoins.Refusal.THIN_STRIP.ordinal()] > 0);
        assertTrue(strip(receiver.rows(), net.joins().rows(1)) > most);
    }

    /** A tributary from five nodes farther away that runs beside its receiver over this many nodes, with four blocks between them. */
    private static double[][] beside(int nodes) {
        int steps = nodes + 12;
        double[][] rows = new double[7][steps + 1];
        double near = (WIDTH + NARROW) / 2 + 4;
        for (int i = 0; i <= steps; i++) {
            int left = steps - i;
            double away = left < 2 ? left * near / 2 : near + Math.clamp(left - 2 - nodes, 0, 5) * NODE;
            put(rows, i, (JOIN - left) * NODE, -away, WATER - SLOPE * NODE * (JOIN - left), 2, NARROW);
        }
        return rows;
    }

    /** Blocks along a tributary with less ground than its own width between it and its receiver, up to where they meet. */
    private static double strip(double[][] trunk, double[][] rows) {
        double[] arc = ChannelNetwork.arc(rows);
        int touch = arc.length - 1;
        while (distance(trunk, rows[0][touch - 1], rows[1][touch - 1]) < (WIDTH + NARROW) / 2) touch--;
        int from = touch;
        while (from > 0 && distance(trunk, rows[0][from - 1], rows[1][from - 1]) < (WIDTH + NARROW) / 2 + NARROW) from--;
        return arc[touch] - arc[from];
    }

    @Test
    void aJoinWithoutRoomForAnyBendStaysWhereItWas() {
        // Lakes on both sides of the old approach. Its own columns are free.
        var narrow = new Floor() {
            @Override public CourseLine.Refusal refusal(double x, double z) {
                return z < -WIDTH / 2 && Math.abs(x - JOIN * NODE) > NARROW / 2 ? CourseLine.Refusal.LAKE : null;
            }
        };
        var receiver = receiver();
        receiver.held().set(0, receiver.mouth() + 1);
        var tributary = tributary(3, WATER, JOIN, 0, -24);
        var net = draw(narrow, receiver, tributary);
        assertEquals(1, net.kept().cardinality());
        assertTrue(net.refusedBends()[CourseJoins.Refusal.FOREIGN_GROUND.ordinal()] > 0);
        assertOldPlace(net, receiver, tributary);

        // The certificate of the network stage has the last word.
        receiver = receiver();
        net = draw(new Floor(), (river, rows, from) -> false, 1, receiver, tributary);
        assertTrue(net.refusedBends()[CourseJoins.Refusal.CERTIFICATE.ordinal()] > 0);
        assertOldPlace(net, receiver, tributary);
    }

    @Test
    void anOpenTributaryTakesAFartherWayInAndIsLostOnlyWithoutAny() {
        // A lake lies along the whole bank, but for a gap farther downstream than any other tributary would go.
        double gap = JOIN * NODE + 2 * CourseRules.JOIN_DOWNSTREAM_WIDTHS * WIDTH;
        var shore = new Floor() {
            @Override public CourseLine.Refusal refusal(double x, double z) {
                return z < -WIDTH / 2 && z > -2 * WIDTH && Math.abs(x - gap) > 2 * WIDTH ? CourseLine.Refusal.LAKE : null;
            }
        };
        var receiver = receiver();
        receiver.held().set(0, receiver.mouth() + 1);
        var other = tributary(4, WATER, JOIN + 4, 0, 24);
        var net = draw(shore, receiver, open(tributary(3, WATER, JOIN, -8, -24)), other);
        assertEquals(List.of(), net.lost());
        assertTrue(net.kept().isEmpty());
        check(net, 1);
        check(net, 2);
        assertTrue(net.joins().rows(1)[0][net.joins().rows(1)[0].length - 1] > JOIN * NODE + CourseRules.JOIN_DOWNSTREAM_WIDTHS * WIDTH);

        // Without the gap a certified one keeps its old end. An open one has none, and says what was in its way.
        var closed = new Floor() {
            @Override public CourseLine.Refusal refusal(double x, double z) {
                return z < -WIDTH / 2 && z > -2 * WIDTH ? CourseLine.Refusal.LAKE : null;
            }
        };
        net = draw(closed, receiver, tributary(3, WATER, JOIN, 0, -24), other);
        assertTrue(net.lost().isEmpty() && net.kept().get(1));
        net = draw(closed, receiver, open(tributary(3, WATER, JOIN, 0, -24)), other);
        assertEquals(1, net.lost().size());
        assertEquals(1, net.lost().getFirst().river());
        assertTrue(net.lost().getFirst().reasons().get("FOREIGN_GROUND") > 0);
        assertTrue(net.kept().isEmpty());
    }

    @Test
    void anOpenTributaryEndsAboveAWaterfallWhereItHasNoOtherWayIn() {
        // A lake lies along the whole bank, but for a gap farther downstream. The receiver falls by 20 blocks in the last part of it.
        double gap = JOIN * NODE + 2 * CourseRules.JOIN_DOWNSTREAM_WIDTHS * WIDTH;
        for (double edge : new double[] {gap + 28, gap + 36}) {
            var receiver = receiver();
            for (int i = (int) (edge / NODE) + 1; i <= receiver.mouth(); i++) for (int row = 2; row < 4; row++) receiver.rows()[row][i] -= 20;
            receiver.held().set(0, receiver.mouth() + 1);
            var shore = new Floor() {
                @Override public double height(double x, double z) { return x > edge ? BANK - 20 : BANK; }
                @Override public CourseLine.Refusal refusal(double x, double z) {
                    return z < -WIDTH / 2 && z > -2 * WIDTH && Math.abs(x - gap) > 2 * WIDTH ? CourseLine.Refusal.LAKE : null;
                }
            };
            var net = draw(shore, receiver, open(tributary(3, WATER, JOIN, -8, -24)));
            assertEquals(List.of(), net.lost());
            check(net, 1);
            double[] x = net.joins().rows(1)[0];
            assertTrue(x[x.length - 1] > gap - 2 * WIDTH && x[x.length - 1] < edge);
            assertTrue(net.refusedBends()[CourseJoins.Refusal.FALL.ordinal()] > 0);
        }
    }

    private static RiverCourses.River open(RiverCourses.River river) {
        return new RiverCourses.River(river.rows(), river.mouth(), river.held(), river.seed(), river.receiver(), river.join(), river.tail(), true);
    }

    @Test
    void aDistantRedrawKeepsTheDecisionButMovingABankIntoOrOutOfReachDoesNot() {
        var trunk = receiver();
        var branch = tributary(3, WATER, JOIN, 0, -24);
        var other = receiver();
        Arrays.fill(other.rows()[1], 400);
        var rivers = List.of(trunk, branch, other);
        int[] checked = {0};
        var joins = new CourseJoins(rivers, new CourseLine.Drawn[3], rules(), new Floor(), (k, rows, start) -> {
            checked[0]++;
            return true;
        }, new int[CourseJoins.Refusal.values().length], SolveControl.NONE, true);
        assertTrue(joins.lead().isEmpty());
        assertTrue(checked[0] > 0);
        var accepted = joins.rows(1);
        for (int z : new int[]{500, 20, 600}) {
            int before = checked[0];
            BitSet changed = new BitSet();
            changed.set(2);
            var moved = receiver();
            Arrays.fill(moved.rows()[1], z);
            joins.release(List.of(trunk, branch, moved), changed);
            joins.retry(changed);
            assertTrue(joins.lead().isEmpty());
            if (z == 500) {
                assertEquals(before, checked[0]);
                assertSame(accepted, joins.rows(1));
            } else assertTrue(checked[0] > before);
            for (int r = 0; r < accepted.length; r++) assertArrayEquals(accepted[r], joins.rows(1)[r]);
        }
    }

    @Test
    void aJoinThatStaysDoesNotHoldTheOthers() {
        var receiver = receiver();
        var first = tributary(3, WATER, JOIN - 16, 0, -24);
        var second = tributary(4, WATER, JOIN + 16, 0, 24);
        CourseJoins.Certificate onlySecond = (river, rows, from) -> river == 2;
        var net = draw(new Floor(), onlySecond, 1, receiver, first, second);
        assertEquals(List.of(1), net.kept().stream().boxed().toList());
        check(net, 2);
        assertEquals(receiver.rows()[1][JOIN - 16], net.joins().rows(0)[1][net.joins().join(1)]);
        // Any number of workers draws the same.
        var parallel = draw(new Floor(), onlySecond, 16, receiver, first, second);
        for (int k = 0; k < 3; k++) {
            assertEquals(net.joins().join(k), parallel.joins().join(k));
            for (int row = 0; row < 7; row++) assertArrayEquals(net.joins().rows(k)[row], parallel.joins().rows(k)[row]);
        }
    }

    private static void assertOldPlace(RiverCourses.Network net, RiverCourses.River receiver, RiverCourses.River tributary) {
        double[][] trunk = net.joins().rows(0), rows = net.joins().rows(1);
        assertEquals(-1, net.joins().bend(1));
        for (int row = 0; row < 7; row++) assertEquals(receiver.rows()[row][JOIN], trunk[row][net.joins().join(1)]);
        for (int i = tributary.tail(); i <= tributary.mouth(); i++) {
            for (int row = 0; row < 7; row++) assertEquals(tributary.rows()[row][i], rows[row][net.joins().index(1)[i]]);
        }
    }

    /** One tributary has a drawn end on a vertex of its receiver, one contact with it, and levels that never rise. */
    private static void check(RiverCourses.Network net, int river) {
        var joins = net.joins();
        assertTrue(!net.kept().get(river) && joins.bend(river) >= 0, () -> "refused bends " + Arrays.toString(net.refusedBends()));
        double[][] rows = joins.rows(river), trunk = joins.rows(0);
        int end = rows[0].length - 1;
        for (int row = 0; row < 3; row++) assertEquals(trunk[row][joins.join(river)], rows[row][end]);
        boolean near = false;
        double before = Double.POSITIVE_INFINITY;
        for (int i = 0; i <= end; i++) {
            double away = distance(trunk, rows[0][i], rows[1][i]);
            if (near) assertTrue(away <= before + CourseRules.JOIN_TOLERANCE_BLOCKS, "leaves its receiver again at " + rows[0][i] + " " + rows[1][i]);
            near |= away < (WIDTH + NARROW) / 2 + CourseRules.GAP_BLOCKS;
            before = away;
            assertTrue(rows[3][i] < rows[2][i]);
            if (i > 0) assertTrue(rows[2][i] <= rows[2][i - 1] && rows[6][i] > rows[6][i - 1]);
        }
    }

    /** Between the receiver and the tributary where its axis crosses the bank, over six blocks. */
    private static double angle(CourseJoins joins, int river) {
        double[][] rows = joins.rows(river), trunk = joins.rows(0);
        int i = rows[0].length - 1;
        while (distance(trunk, rows[0][i], rows[1][i]) < WIDTH / 2) i--;
        double[] arc = ChannelNetwork.arc(rows);
        double dx = ChannelNetwork.valueAt(rows[0], arc, arc[i] + 3) - ChannelNetwork.valueAt(rows[0], arc, arc[i] - 3);
        double dz = ChannelNetwork.valueAt(rows[1], arc, arc[i] + 3) - ChannelNetwork.valueAt(rows[1], arc, arc[i] - 3);
        int at = joins.join(river);
        double tx = trunk[0][at + 1] - trunk[0][at - 1], tz = trunk[1][at + 1] - trunk[1][at - 1];
        return Math.toDegrees(Math.acos((dx * tx + dz * tz) / Math.hypot(dx, dz) / Math.hypot(tx, tz)));
    }

    /** Largest change of direction from one width to the next, in degrees. */
    private static double sharpest(double[][] rows) {
        double[] arc = ChannelNetwork.arc(rows);
        double sharpest = 0;
        for (double at = NARROW; at + NARROW < arc[arc.length - 1]; at++) {
            double[] x = new double[3], z = new double[3];
            for (int k = 0; k < 3; k++) {
                x[k] = ChannelNetwork.valueAt(rows[0], arc, at + (k - 1) * NARROW);
                z[k] = ChannelNetwork.valueAt(rows[1], arc, at + (k - 1) * NARROW);
            }
            double turn = Math.atan2(z[2] - z[1], x[2] - x[1]) - Math.atan2(z[1] - z[0], x[1] - x[0]);
            sharpest = Math.max(sharpest, Math.abs(Math.toDegrees(Math.IEEEremainder(turn, 2 * Math.PI))));
        }
        return sharpest;
    }

    private static double distance(double[][] line, double x, double z) { return nearest(line, x, z)[0]; }

    private static double nearestWater(double[][] line, double x, double z) { return nearest(line, x, z)[1]; }

    private static double[] nearest(double[][] line, double x, double z) {
        double best = Double.POSITIVE_INFINITY, water = 0;
        for (int q = 0; q + 1 < line[0].length; q++) {
            double dx = line[0][q + 1] - line[0][q], dz = line[1][q + 1] - line[1][q];
            double t = ChannelNetwork.clamp01(((x - line[0][q]) * dx + (z - line[1][q]) * dz) / (dx * dx + dz * dz));
            double away = Math.hypot(line[0][q] + t * dx - x, line[1][q] + t * dz - z);
            if (away >= best) continue;
            best = away;
            water = line[2][q] + t * (line[2][q + 1] - line[2][q]);
        }
        return new double[] {best, water};
    }

    /** Level ground as high as the banks. */
    private static class Floor implements CourseLine.Ground {
        @Override public double height(double x, double z) { return BANK; }
        @Override public CourseLine.Refusal refusal(double x, double z) { return null; }
        @Override public boolean terrace(double x, double z, double bankTop) { return false; }
    }

    /** Ground that rises north of the receiver like the steep tributary. */
    private static final class Slope extends Floor {
        @Override public double height(double x, double z) { return BANK + Math.max(0, 0.4 * (-z - WIDTH / 2)); }
    }

    private static RiverCourses.Network draw(CourseLine.Ground ground, RiverCourses.River... rivers) {
        return draw(ground, (river, rows, from) -> true, 1, rivers);
    }

    private static RiverCourses.Network draw(CourseLine.Ground ground, CourseJoins.Certificate certificate, int threads, RiverCourses.River... rivers) {
        try (var workers = new RowParallel(threads)) {
            return RiverCourses.draw(List.of(rivers), new CourseLine.Drawn[rivers.length], rules(), ground, certificate, workers, bytes -> {}, SolveControl.NONE);
        }
    }

    private static CourseRules rules() {
        return new CourseRules(new ChannelNetwork.Parameters().set("c4Hydraulics", "1"), NODE, new ReadParameters());
    }

    private static RiverCourses.River receiver() { return receiver(42, WATER, 2 * JOIN); }

    /** A receiver with a vertex at every node. Its source and its mouth in the sea are held. */
    private static RiverCourses.River receiver(int seed, double water, int last) {
        double[][] rows = new double[7][last + 1];
        for (int i = 0; i <= last; i++) put(rows, i, i * NODE, 0, water - SLOPE * NODE * i, 3, WIDTH);
        var held = new BitSet();
        held.set(0, 2);
        held.set(last - 1, last + 1);
        return new RiverCourses.River(rows, last, held, seed, -1, -1);
    }

    /** A tributary with a source this many nodes from a vertex of the receiver, along the lattice: diagonal first, then straight. */
    private static RiverCourses.River tributary(int seed, double water, int join, double fromX, double fromZ) {
        int steps = (int) Math.max(Math.abs(fromX), Math.abs(fromZ));
        double[][] rows = new double[7][steps + 1];
        double end = WATER - SLOPE * NODE * join;
        for (int i = 0; i <= steps; i++) {
            int left = steps - i;
            double x = Math.signum(fromX) * Math.min(left, Math.abs(fromX)), z = Math.signum(fromZ) * Math.min(left, Math.abs(fromZ));
            put(rows, i, (join + x) * NODE, z * NODE, end + (water - WATER + SLOPE * NODE) * left / steps, 2, NARROW);
        }
        return tributary(rows, seed, join);
    }

    private static RiverCourses.River tributary(double[][] rows, int seed, int join) {
        int last = rows[0].length - 1;
        double[] arc = ChannelNetwork.arc(rows);
        int tail = ChannelNetwork.atOrBefore(arc, Math.max(0, arc[last] - rules().join(WIDTH)));
        return new RiverCourses.River(rows, last, new BitSet(), seed, 0, join, tail, false);
    }

    private static void put(double[][] rows, int i, double x, double z, double water, double depth, double width) {
        double[] column = {x, z, water, water - depth, width, width, i};
        for (int row = 0; row < 7; row++) rows[row][i] = column[row];
    }
}
