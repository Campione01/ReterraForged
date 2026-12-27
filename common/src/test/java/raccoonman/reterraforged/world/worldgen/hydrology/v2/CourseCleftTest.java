package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import java.util.BitSet;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.CourseLine.*;

class CourseCleftTest {
    @Test void waterTurnsThroughConsecutivePinnedStationsWithoutMovingTheirKnots() {
        var floor = new CourseValley(480, 6, 1);
        var path = CourseMotionTest.straight(6, 12, 6);
        path[Z] = new double[] {0, 0, 0, 12, 12, 12};
        var pins = new BitSet();
        pins.set(0, 6);
        var list = java.util.List.of(new RiverCourses.River(path, 5, pins, 41, -1, -1));
        var drawn = new Drawn[1];
        var joins = new CourseJoins(list, drawn, floor.rules, floor, (k, rows, from) -> true,
            new int[CourseJoins.Refusal.values().length], SolveControl.NONE);
        assertTrue(joins.lead().isEmpty());
        try (var workers = new RowParallel(1)) {
            CourseRound.finish(list, drawn, joins, new BitSet(), floor.rules, floor, workers, n -> {}, SolveControl.NONE);
        }
        var line = joins.rows(0);
        var knots = joins.index(0);
        double largest = 0;
        for (int i = 0; i < knots.length; i++) {
            for (int r = 0; r < line.length; r++) assertEquals(path[r][i], line[r][knots[i]]);
            if (i == 0) continue;
            for (int q = knots[i - 1] + 1; q < knots[i]; q++) {
                double shift = ShoreCurve.distance(line[X][q], line[Z][q], path[X][i - 1], path[Z][i - 1], path[X][i], path[Z][i]);
                assertTrue(shift <= 3);
                largest = Math.max(largest, shift);
            }
        }
        assertTrue(largest > 0.5);
    }

    private static double centre(double x) {
        return 10 * StrictMath.sin(x / 64);
    }

    private static class Rock implements Ground {
        @Override public double height(double x, double z) {
            return 81 - 0.04 * x + (Math.abs(z - centre(x)) > 4 ? 16 : 0);
        }

        @Override public Refusal refusal(double x, double z) { return null; }
        @Override public boolean terrace(double x, double z, double bankTop) { return false; }
    }

    @Test void theWholeCourseKeepsItsJointTurnsAboutTheOrdinaryBed() {
        var floor = new CourseValley(960, 16, 1);
        var river = floor.rivers.getFirst();
        double[][] ordinary = river.rows();
        Arrays.setAll(ordinary[Z], i -> centre(ordinary[X][i]));
        Arrays.setAll(ordinary[WATER], i -> 80 - 0.04 * ordinary[X][i]);
        Arrays.setAll(ordinary[BED], i -> ordinary[WATER][i] - 2);
        river.held().set(60);
        var drawn = new Drawn[1];
        try (var workers = new RowParallel(1)) {
            var result = RiverCourses.drawPass(floor.rivers, drawn, floor.rules, new Rock(), (k, rows, from) -> true,
                workers, bytes -> {}, SolveControl.NONE, true);
            assertTrue(result.lost().isEmpty());
            assertTrue(drawn[0].trace().cuts().isEmpty());
            assertTrue(drawn[0].census().farthestShift <= 3);
            var line = result.joins().rows(0);
            assertArrayEquals(ordinary[PARAM], line[PARAM]);
            double biggest = 0;
            for (int i = 0; i <= river.mouth(); i++) {
                double shift = Math.hypot(line[X][i] - ordinary[X][i], line[Z][i] - ordinary[Z][i]);
                assertTrue(shift <= 3 + 1e-9, "station " + i + " moved " + shift);
                if (i == 0 || i == 60 || i == river.mouth()) assertEquals(0, shift);
                assertEquals(ordinary[WATER][i], line[WATER][i]);
                assertEquals(ordinary[BED][i], line[BED][i]);
                biggest = Math.max(biggest, shift);
            }
            assertTrue(biggest >= 1, "no joint turn in the cleft");
        }
    }

    @Test void bankAndShoulderShareTheRadiusAtAnInsertedStation() {
        var rules = new CourseValley(128, 16, 1).rules;
        var ordinary = CourseMotionTest.straight(3, 12, 16);
        var line = CourseMotionTest.straight(5, 6, 16);
        Arrays.setAll(line[PARAM], i -> 0.5 * i);
        line[Z][1] = 2;
        assertEquals(Math.sqrt(5) / 3, CourseCleft.share(ordinary, line, 1, 3, 0, rules, new Rock()), 1e-12);
        assertEquals(1, CourseCleft.share(ordinary, line, 1, 0, -4, rules, new Rock()));
        assertEquals(5.0 / 8, CourseCleft.share(ordinary, line, 1, 0, -8, rules, new Rock()));
        var wall = new Rock() {
            @Override public double height(double x, double z) { return z < 0 ? 81 : 96; }
        };
        assertEquals(1, CourseCleft.share(ordinary, line, 1, 0, -8, rules, wall));
    }

    @Test void aMovedApproachChecksBothInsertedAndBypassedStations() {
        var rules = new CourseValley(128, 16, 1).rules;
        var ordinary = CourseMotionTest.straight(3, 12, 16);
        var line = CourseMotionTest.straight(2, 24, 16);
        line[PARAM][1] = 2;
        ordinary[Z][1] = 4;
        assertFalse(CourseCleft.fits(ordinary, line, 0, rules, new Rock()));
        assertFalse(CourseCleft.fits(line, ordinary, 0, rules, new Rock()));
        ordinary[Z][1] = 3;
        assertTrue(CourseCleft.fits(ordinary, line, 0, rules, new Rock()));
        assertTrue(CourseCleft.fits(line, ordinary, 0, rules, new Rock()));
    }

    @Test void smallRiversStillMoveAndCutShortLoopsButDoNotLeaveLargeOxbows() {
        var rules = new CourseValley(400, 6, 1).rules;
        for (int width : new int[] {5, 6, 7}) {
            var rows = CourseMotionTest.straight(201, 2, width);
            var land = new CourseLand(rules, rows, ChannelNetwork.normals(rows), rows[BASE_WIDTH], new BitSet(), null, 0, 0);
            Arrays.fill(land.freeLeft, 40);
            Arrays.fill(land.freeRight, 40);
            Arrays.fill(land.rock, 1);
            var stream = new PlanformStream(land, 0, 42, rows, new PlanformGeometry.MeshBuffer());
            assertTrue(stream.prepare());
            double length = land.parameters.relictMinWidths * width;
            assertTrue(land.neck(loop(width, length - 1), 0, 3));
            assertEquals(width > 6, land.neck(loop(width, length), 0, 3));
            assertEquals(width > 6, land.neck(loop(width, 2 * length), 0, 3));
        }
    }

    private static PlanformGeometry.Line loop(double width, double length) {
        var line = new PlanformGeometry.Line();
        line.m = 4;
        line.ensure(line.m);
        line.x[2] = line.x[3] = width;
        line.z[1] = line.z[2] = 0.5 * (length - width);
        for (int i = 0; i < line.m; i++) {
            line.wv[i] = width;
            line.t[i] = line.v[i] = i;
            if (i > 0) line.arcL[i] = line.arcL[i - 1] + Math.hypot(line.x[i] - line.x[i - 1], line.z[i] - line.z[i - 1]);
        }
        return line;
    }
}
