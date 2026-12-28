package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.ArrayList;
import java.util.BitSet;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.CourseLine.*;

class CourseAnglesTest {
    private static double[][] straight(double x, double z, int last, double heading, double width) {
        var rows = new double[7][last + 1];
        double angle = Math.toRadians(heading);
        for (int i = 0; i <= last; i++) {
            rows[X][i] = x - (last - i) * 4 * Math.cos(angle);
            rows[Z][i] = z - (last - i) * 4 * Math.sin(angle);
            rows[WATER][i] = 80;
            rows[BED][i] = 78;
            rows[WIDTH][i] = rows[BASE_WIDTH][i] = width;
            rows[PARAM][i] = i;
        }
        return rows;
    }

    private static CourseJoins nearMouth(double[][] trunk) {
        var valley = new CourseValley(800, 16, 1);
        var arm = straight(trunk[X][30], 0, 8, 90, 4);
        java.util.Arrays.fill(arm[WATER], trunk[WATER][30]);
        var rivers = java.util.List.of(new RiverCourses.River(trunk, 40, new BitSet(), 1, -1, -1),
            new RiverCourses.River(arm, 8, new BitSet(), 2, 0, 30));
        var joins = new CourseJoins(rivers, new CourseLine.Drawn[2], valley.rules, valley,
            (river, trial, from) -> true, new int[CourseJoins.Refusal.values().length], SolveControl.NONE, false);
        assertTrue(joins.lead().isEmpty());
        joins.remember(rivers, new CourseNeighbours(rivers, valley.rules, true));
        return joins;
    }

    @Test void roundingTheReceiverKeepsHalfAWidthClearAtItsMouth() {
        var trunk = straight(160, 0, 40, 0, 24);
        trunk[Z][34] = 8;
        var joins = nearMouth(trunk);
        trunk[Z][34] = 0;
        joins.refresh(0);
        assertEquals(12, trunk[X][40] - trunk[X][joins.lastStation(1)]);
    }

    @Test void aDownstreamJoinCannotCrossAFallCreatedByFloatStorage() {
        var trunk = straight(160, 0, 40, 0, 24);
        java.util.Arrays.fill(trunk[WATER], 0, 31, 80.999999);
        java.util.Arrays.fill(trunk[WATER], 31, 41, 80.9);
        assertEquals(30, nearMouth(trunk).lastStation(1));
    }

    @Test void keepPinsAndLevelsOfAllJoinsAndRoundBothBanksOnOpenGround() {
        var rules = new CourseValley(800, 16, 1).rules;
        var ground = new CourseLine.Ground() {
            @Override public double height(double x, double z) { return 81; }
            @Override public CourseLine.Refusal refusal(double x, double z) { return null; }
            @Override public boolean terrace(double x, double z, double top) { return false; }
        };
        var rivers = new ArrayList<RiverCourses.River>();
        double[][] trunk = straight(3200, 0, 800, 0, 32);
        rivers.add(new RiverCourses.River(trunk, 800, new BitSet(), 1, -1, -1));
        double[] widths = {4, 12, 24, 10, 8, 8, 10, 20, 20};
        double[] headings = {90, -112, 90, 47, -90, 90, -47, 52, -52};
        var before = new double[widths.length][][];
        var kept = new BitSet();
        int[] order = new int[widths.length + 1];
        for (int i = 0; i < widths.length; i++) {
            int pin = 80 * (i + 1);
            var hold = new BitSet();
            if (i == 4) hold.set(79);
            var rows = straight(trunk[X][pin], 0, 80, headings[i], widths[i]);
            if (i >= 7) {
                // Already turning downstream, but almost flat by the water.
                for (int j = 79; j >= 0; j--) {
                    double approach = Math.toRadians(Math.copySign(52 + 0.6 * (79 - j), headings[i]));
                    rows[X][j] = rows[X][j + 1] - 4 * Math.cos(approach);
                    rows[Z][j] = rows[Z][j + 1] - 4 * Math.sin(approach);
                }
            }
            before[i] = new double[][] {rows[X].clone(), rows[Z].clone()};
            rivers.add(new RiverCourses.River(rows, 80, hold, i, 0, pin));
            kept.set(i + 1);
            order[i + 1] = i + 1;
        }
        var joins = new CourseJoins(rivers, new CourseLine.Drawn[rivers.size()], rules, ground,
            (river, trial, from) -> river != 6, new int[CourseJoins.Refusal.values().length], SolveControl.NONE, false);
        assertTrue(joins.lead().isEmpty());
        joins.remember(rivers, new CourseNeighbours(rivers, rules, true));
        String summary = CourseAngles.finish(rivers, joins, order, kept, SolveControl.NONE);
        joins.checkContacts();
        assertTrue(summary.contains("turnedKept=3"), summary);
        assertTrue(summary.contains("CERTIFICATE=1"), summary);
        assertTrue(summary.contains("SHORT_OR_HELD=1"), summary);
        for (int i = 0; i < widths.length; i++) {
            var line = joins.rows(i + 1);
            int end = line[X].length - 1;
            double[] arc = ChannelNetwork.arc(line);
            double at = arc[end] - 2 * widths[i];
            double dx = line[X][end] - ChannelNetwork.valueAt(line[X], arc, at);
            double dz = line[Z][end] - ChannelNetwork.valueAt(line[Z], arc, at);
            double angle = Math.toDegrees(Math.atan2(dz, dx));
            assertEquals(trunk[X][joins.join(i + 1)], line[X][end]);
            assertEquals(0, line[Z][end]);
            if (i == 4 || i == 5) {
                assertEquals(headings[i], angle, 1e-6);
                assertArrayEquals(before[i][X], line[X]);
                assertArrayEquals(before[i][Z], line[Z]);
            } else {
                assertTrue(Math.abs(angle) >= 35 && Math.abs(angle) <= 65, summary + " angle " + angle);
                assertEquals(Math.signum(headings[i]), Math.signum(angle));
                if (i >= 3) checkBend(line, before[i], arc, widths[i], Math.signum(angle));
            }
            for (int q = 1; q < end; q++) {
                assertEquals(widths[i], line[WIDTH][q]);
                assertEquals(80, line[WATER][q]);
                assertEquals(78, line[BED][q]);
                assertTrue(3 * widths[i] * Math.abs(ChannelNetwork.menger(line[X], line[Z], q - 1, q, q + 1)) <= 1);
            }
        }
    }

    @Test void aShortReverseJoinCanMeetTheSameLevelDownstreamButCannotViolateTheWaterCertificate() {
        var rules = new CourseValley(800, 16, 1).rules;
        var ground = new CourseLine.Ground() {
            @Override public double height(double x, double z) { return 81; }
            @Override public CourseLine.Refusal refusal(double x, double z) { return null; }
            @Override public boolean terrace(double x, double z, double top) { return false; }
        };
        var rivers = new ArrayList<RiverCourses.River>();
        var main = straight(1600, 0, 400, 0, 24);
        for (int i = 0; i <= 400; i++) main[WATER][i] = 80.4 - i * 0.001;
        java.util.Arrays.fill(main[WATER], 284, 401, 79.99);
        rivers.add(new RiverCourses.River(main, 400, new BitSet(), 1, -1, -1));
        for (int i = 1; i <= 3; i++) {
            int pin = 90 * i;
            var arm = straight(main[X][pin], 0, 8, i == 2 ? -90 : 147, 3);
            java.util.Arrays.fill(arm[WATER], main[WATER][pin]);
            rivers.add(new RiverCourses.River(arm, 8, new BitSet(), i, 0, pin));
        }
        var joins = new CourseJoins(rivers, new CourseLine.Drawn[rivers.size()], rules, ground,
            (river, trial, from) -> river != 3, new int[CourseJoins.Refusal.values().length], SolveControl.NONE, false);
        assertTrue(joins.lead().isEmpty());
        joins.remember(rivers, new CourseNeighbours(rivers, rules, true));
        var unchanged = joins.rows(3)[X].clone();
        assertEquals(283, joins.lastStation(3));
        JoinGuide.finish(rivers, joins, joins.receiversFirst(), SolveControl.NONE);
        joins.checkContacts();
        assertTrue(joins.join(1) > 90);
        for (int k = 1; k <= 2; k++) {
            var line = joins.rows(k);
            double angle = Math.toDegrees(CourseAngles.bearing(line, joins.distances(k), 8, 6));
            assertTrue(Math.abs(angle) >= 35 && Math.abs(angle) <= 65, "angle " + angle);
            assertEquals(k == 1 ? 1 : -1, Math.signum(angle));
            assertEquals(main[X][joins.join(k)], line[X][8]);
            assertEquals(main[WATER][joins.join(k)], line[WATER][8]);
            assertEquals(80, ground.waterTopY(line[WATER][8]));
        }
        assertEquals(270, joins.join(3));
        assertArrayEquals(unchanged, joins.rows(3)[X]);
    }

    private static void checkBend(double[][] line, double[][] before, double[] arc, double width, double side) {
        int end = arc.length - 1;
        for (int i = 0; 4 * (end - i) >= 10 * width; i++) {
            assertEquals(before[X][i], line[X][i]);
            assertEquals(before[Z][i], line[Z][i]);
        }
        int first = ChannelNetwork.atOrAfter(arc, arc[end] - 3 * width);
        double previous = 0, away = 0;
        for (int i = first + 1; i < end; i++) {
            double turn = -side * ChannelNetwork.menger(line[X], line[Z], i - 1, i, i + 1);
            assertTrue(turn > previous, "the turn must grow towards the join");
            previous = turn;
            away = Math.max(away, ShoreCurve.distance(line[X][i], line[Z][i], line[X][first], line[Z][first], line[X][end], line[Z][end]));
        }
        assertTrue(away > 1, "three widths still lie along one chord");
    }
}
