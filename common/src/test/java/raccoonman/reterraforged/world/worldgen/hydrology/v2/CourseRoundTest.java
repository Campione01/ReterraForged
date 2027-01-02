package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import java.util.BitSet;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.CourseLine.*;

class CourseRoundTest {
    private final CourseValley valley = new CourseValley(800, 8, 1);

    @Test void aMovingReceiverCannotTreatNewWaterOnAnUnmovedKeptTailAsAnOldFall() {
        var trunk = CourseMotionTest.straight(13, 8, 16);
        Arrays.fill(trunk[WATER], 80);
        Arrays.fill(trunk[BED], 77);
        var arm = CourseMotionTest.straight(5, 4, 6);
        arm[X] = new double[] {32, 32, 36, 40, 48};
        arm[Z] = new double[] {-20, -12, -8, -4, 0};
        Arrays.setAll(arm[WATER], i -> 84 - i);
        Arrays.setAll(arm[BED], i -> 82 - i);
        var feeder = CourseMotionTest.straight(2, 12, 4);
        feeder[X] = new double[] {20, 32};
        feeder[Z] = new double[] {-12, -12};
        feeder[WATER] = new double[] {84, 83};
        var lines = List.of(line(trunk, false), new RiverCourses.River(arm, 4, new BitSet(), 1, 0, 6),
            new RiverCourses.River(feeder, 1, new BitSet(), 2, 1, 1));
        var joined = new CourseJoins(lines, new Drawn[3], valley.rules, valley, (k, rows, from) -> true,
            new int[CourseJoins.Refusal.values().length], SolveControl.NONE);
        assertTrue(joined.lead().isEmpty());
        var kept = List.of(lines.get(0), new RiverCourses.River(arm, 4, new BitSet(), 1, 0, 6, 0, false), lines.get(2));
        var bands = new CourseNeighbours(kept, valley.rules, true);
        joined.remember(kept, bands);
        var moved = new BitSet();
        moved.set(4);
        var proposal = Arrays.stream(trunk).map(double[]::clone).toArray(double[][]::new);
        proposal[Z][4] = -2;
        assertTrue(joined.conflict(0, proposal, moved) >= 0);
        trunk[Z][4] = -2;
        assertFalse(joined.contact(1, 0, arm, false));
        var graded = Arrays.stream(arm).map(double[]::clone).toArray(double[][]::new);
        assertFalse(joined.contact(1, 0, graded));
        assertEquals(80, graded[WATER][1]);
        assertEquals(feeder[WATER][1], arm[WATER][1]);
        trunk[Z][4] = 0;
        assertTrue(joined.contact(1, 0, arm, false));
        joined.checkContacts();
    }

    @Test void anUnmovedGorgeSurveyCannotHoldOrPublishTheLatticeCornerAt5196() {
        var grid = new Lattice(41, 41, 12);
        var terrain = new CourseTerrain(null, grid, 4956, 7440, new float[grid.size], (x, z) -> 1, List.of());
        var rules = new CourseRules(valley.rules.network, 12, new ReadParameters(), terrain);
        var net = ChannelNetwork.loopGeometry(rules.network);
        var s = new ChannelNetwork.Stream();
        var profile = CourseMotionTest.straight(21, 12, 9.5);
        s.nodes = new int[21];
        for (int i = 0; i < 21; i++) {
            profile[X][i] = 5196 + 12 * Math.min(0, i - 10);
            profile[Z][i] = 7680 + 12 * Math.max(0, i - 10);
            profile[WATER][i] = 81 - 0.0005 * profile[X][i] - rules.network.freeboard;
            profile[BED][i] = profile[WATER][i] - 3;
            s.nodes[i] = (20 + Math.max(0, i - 10)) * 41 + 20 + Math.min(0, i - 10);
        }
        ChannelNetwork.setProfile(s, profile);
        s.mouthVertex = 20;
        s.reaches = new int[] {0};
        net.reaches.add(new ChannelNetwork.Reach());
        net.streams.add(s);
        s.phaseLinks = List.of(link(profile, 9), link(profile, 10));
        net.committedFineSpans = 2;
        try (var workers = new RowParallel(1)) {
            var result = RiverCourses.apply(net, rules, valley, (k, rows, from) -> true, workers, bytes -> {}, SolveControl.NONE);
            assertTrue(result.lost().isEmpty());
        }
        assertEquals(0, net.committedFineSpans);
        assertTrue(s.phaseLinks.isEmpty());
        double x = ChannelNetwork.valueAt(s.x, s.param, 10), z = ChannelNetwork.valueAt(s.z, s.param, 10);
        assertTrue(Math.hypot(x - 5196, z - 7680) > 1);
    }

    private static ChannelNetwork.PhaseLink link(double[][] rows, int i) {
        double[] points = {rows[X][i], rows[Z][i], 81, rows[WATER][i], rows[WIDTH][i], 0,
            rows[X][i + 1], rows[Z][i + 1], 81, rows[WATER][i + 1], rows[WIDTH][i + 1], 1};
        var span = FineCorridor.Span.restore(i, i, i + 1, 0, points, new double[] {144});
        return new ChannelNetwork.PhaseLink(1, i, i + 1, span);
    }

    @Test void onlyBuiltCentresHoldTheCourseBesideARefusedGorge() {
        var grid = new Lattice(12, 8, 8);
        var empty = new float[grid.size];
        var state = new ErosionState(grid, empty, new byte[grid.size], empty, empty, 62);
        var river = new ChannelNetwork.Stream();
        river.nodes = new int[] {25, 26, 27, 28, 29, 30};
        river.mouthVertex = 5;
        river.param = new double[] {0, 1, 2, 3, 4, 5};
        river.width = new double[] {16, 16, 16, 16, 16, 16};
        var course = new GorgeCourses.Course(1, null, null, null, null, river.width, null, null, null, null, null,
            null, new GorgeCourses.Inlet[0], river.nodes);
        var move = new GorgeCourses.Move(1, 2, 3, new double[] {24, 32}, new double[] {16, 16}, new int[] {27, 28});
        var result = new GorgeCourses.Result(river.nodes, new float[6], new byte[6], new int[6],
            new GorgeCourses.Move[] {move}, new GorgeCourses.Join[0], new GorgeCourses.Refusal[0], null);
        var held = new BitSet();
        new GorgeTrace(state, result, List.of(course)).hold(river, held);
        assertArrayEquals(new int[] {2, 3}, held.stream().toArray());
    }

    private static RiverCourses.River line(double[][] rows, boolean held) {
        var fixed = new BitSet();
        int last = rows[X].length - 1;
        fixed.set(0);
        fixed.set(last);
        if (held) fixed.set(0, last);
        return new RiverCourses.River(rows, last, fixed, 42, -1, -1);
    }

    private int fit(RiverCourses.River stream, RiverCourses.River... other) {
        var lines = new java.util.ArrayList<RiverCourses.River>();
        lines.add(stream);
        lines.addAll(List.of(other));
        return CourseRound.apply(0, stream, valley.rules, valley, new CourseNeighbours(lines, valley.rules, true), null);
    }

    @Test void aSteepStraightSwingsInsideItsWaterWithoutClimbingOrCrossingAPin() {
        var rows = CourseMotionTest.straight(241, 2, 6);
        Arrays.setAll(rows[WATER], i -> 80 - i * 0.06);
        Arrays.setAll(rows[BED], i -> rows[WATER][i] - 2);
        var river = line(rows, false);
        river.held().set(120);
        fit(river);
        assertEquals(0, rows[Z][120]);
        assertTrue(Arrays.stream(rows[Z]).min().orElseThrow() < -1.8);
        assertTrue(Arrays.stream(rows[Z]).max().orElseThrow() > 1.8);
        for (int i = 0; i < rows[X].length; i++) {
            assertTrue(Math.abs(rows[Z][i]) <= 3);
            assertEquals(80 - i * 0.06, rows[WATER][i]);
            assertEquals(2, rows[WATER][i] - rows[BED][i]);
        }
    }

    @Test void aRightAngleUsesBothShouldersAndKeepsTheOtherArmClear() {
        var rows = CourseMotionTest.straight(81, 2, 8);
        for (int i = 41; i < 81; i++) {
            rows[X][i] = 80;
            rows[Z][i] = 2 * (i - 40);
        }
        var other = CourseMotionTest.straight(30, 2, 8);
        Arrays.fill(other[Z], 10);
        assertEquals(0, fit(line(rows, false), line(other, true)));
        assertTrue(rows[X][40] < 79 && rows[Z][40] > 1);
        assertTrue(rows[Z][39] > 0 && rows[X][41] < 80);
        for (int i = 0; i < 30; i++) assertEquals(0, rows[Z][i]);
    }

    @Test void aCornerBesideAHeldStationIsRoundedWithoutTearingTheLine() {
        for (int held = 38; held <= 47; held++) {
            double[][] start = CourseSwingTest.turn(100, 8, 40, 40, 1.1, 180), rows = CourseSwingTest.turn(100, 8, 40, 40, 1.1, 180);
            var river = line(rows, false);
            river.held().set(held);
            fit(river);
            assertEquals(start[X][held], rows[X][held]);
            assertEquals(start[Z][held], rows[Z][held]);
            assertEquals(List.of(), CourseSwingTest.jumps(rows), "held at " + held);
            for (int i = held - 1; i <= held + 1; i += 2) {
                double moved = Math.hypot(rows[X][i] - start[X][i], rows[Z][i] - start[Z][i]);
                assertTrue(moved < 2, "Station " + i + " beside " + held + " moved " + moved);
            }
        }
    }

    @Test void aBendThatEntersACleftGivesWayToItsWallsOverAWidth() {
        for (int wall = 20; wall <= 90; wall += 5) {
            int from = wall;
            double[][] rows = CourseSwingTest.turn(100, 8, 40, 40, 1.1, 90);
            var stream = line(rows, false);
            var cleft = new Ground() {
                @Override public double height(double x, double z) { return z > from ? 95 : 81; }
                @Override public Refusal refusal(double x, double z) { return null; }
                @Override public boolean terrace(double x, double z, double top) { return false; }
            };
            CourseRound.apply(0, stream, valley.rules, cleft, new CourseNeighbours(List.of(stream), valley.rules, true), null);
            assertEquals(List.of(), CourseSwingTest.jumps(rows), "walls from " + wall);
        }
    }

    @Test void refusedApproachFindsContactAgainAndGivesBackOnlyTheRefusedShare() {
        double[][] trunk = CourseMotionTest.straight(21, 8, 16);
        Arrays.fill(trunk[WATER], 80);
        Arrays.fill(trunk[BED], 78);
        double[][] branch = CourseMotionTest.straight(6, 12, 8);
        branch[X] = new double[] {56, 56, 68, 68, 80, 80};
        branch[Z] = new double[] {-72, -60, -48, -36, -24, 0};
        Arrays.setAll(branch[WATER], i -> 80 - branch[Z][i] * 0.01);
        Arrays.setAll(branch[BED], i -> branch[WATER][i] - 2);
        var receiver = line(trunk, true);
        var streams = List.of(receiver, new RiverCourses.River(branch, 5, new BitSet(), 1, 0, 10, 0, false));
        var kept = List.of(receiver, new RiverCourses.River(branch, 5, new BitSet(), 1, 0, 10));
        var attempts = new AtomicInteger();
        var drawn = new Drawn[2];
        var joins = new CourseJoins(kept, drawn, valley.rules, valley, (k, rows, from) -> {
            // The refusal and retry cover the whole tail. A later turn certifies just its splice.
            assertEquals(1, k);
            if (from != 0) {
                assertTrue(attempts.get() >= 2);
                assertTrue(from > 0 && from + 1 < rows[X].length - 1);
                assertEquals(branch[BED][0], rows[BED][0]);
                return true;
            }
            if (attempts.getAndIncrement() == 0) {
                rows[BED][0] -= 8;
                return false;
            }
            return true;
        }, new int[CourseJoins.Refusal.values().length], SolveControl.NONE);
        assertTrue(joins.lead().isEmpty());
        var refused = new BitSet();
        refused.set(1);
        try (var workers = new RowParallel(2)) {
            CourseRound.finish(streams, drawn, joins, refused, valley.rules, valley, workers, bytes -> {}, SolveControl.NONE);
        }
        assertTrue(attempts.get() >= 2);
        var finalLine = joins.rows(1);
        assertNotEquals(56, finalLine[X][joins.index(1)[1]]);
        assertEquals(branch[BED][0], finalLine[BED][0]);
        int last = joins.index(1)[5];
        assertTrue(last > 5);
        for (int r : new int[] {X, Z, WATER}) assertEquals(trunk[r][joins.join(1)], finalLine[r][last]);
        for (int q = 1; q <= last; q++) assertTrue(finalLine[WATER][q] <= finalLine[WATER][q - 1]);
    }

    @Test void aReceiverWithoutAWetSegmentCannotBeGraded() {
        var receiver = line(CourseMotionTest.straight(1, 8, 16), true);
        var branch = CourseMotionTest.straight(3, 8, 8);
        Arrays.setAll(branch[X], i -> (i - 2) * 8);
        var joins = new CourseJoins(List.of(receiver, new RiverCourses.River(branch, 2, new BitSet(), 2, 0, 0)),
            new Drawn[2], valley.rules, valley, (k, rows, from) -> fail("no contact"),
            new int[CourseJoins.Refusal.values().length], SolveControl.NONE);
        assertTrue(joins.lead().isEmpty());
        assertFalse(joins.contact(1, 0, branch));
    }

    @Test void aFallKeepsItsLevelsOnlyWhereTheOldBanksAlreadyTouch() {
        var trunk = CourseMotionTest.straight(11, 8, 16);
        Arrays.fill(trunk[WATER], 80);
        Arrays.fill(trunk[BED], 77);
        var arm = CourseMotionTest.straight(5, 4, 6);
        Arrays.fill(arm[X], 40);
        arm[Z] = new double[] {-20, -12, -8, -4, 0};
        Arrays.setAll(arm[WATER], i -> 84 - i);
        Arrays.setAll(arm[BED], i -> 82 - i);
        var joins = new CourseJoins(List.of(line(trunk, true), new RiverCourses.River(arm, 4, new BitSet(), 3, 0, 5)),
            new Drawn[2], valley.rules, valley, (k, rows, from) -> true,
            new int[CourseJoins.Refusal.values().length], SolveControl.NONE);
        assertTrue(joins.lead().isEmpty());
        var trial = Arrays.stream(arm).map(double[]::clone).toArray(double[][]::new);
        trial[Z][2] = -7;
        assertTrue(joins.contact(1, 0, trial));
        assertArrayEquals(arm[WATER], trial[WATER]);
        trial[Z][1] = -10;
        assertTrue(joins.contact(1, 0, trial));
        assertEquals(80, trial[WATER][1]);
        for (int i = 1; i <= 4; i++) assertTrue(trial[WATER][i - 1] >= trial[WATER][i]);
    }

    @Test void theInnerShoulderCanRoundAgainstTheSameTerrace() {
        var rows = CourseMotionTest.straight(81, 2, 8);
        for (int i = 41; i <= 80; i++) {
            rows[X][i] = 80;
            rows[Z][i] = (i - 40) * 2;
        }
        var stream = line(rows, false);
        var bank = new Ground() {
            @Override public double height(double x, double z) { return x < 76 && z >= 4 ? 85 : 81; }
            @Override public Refusal refusal(double x, double z) { return null; }
            @Override public boolean terrace(double x, double z, double top) { return x < 76 && z >= 4; }
        };
        var bands = new CourseNeighbours(List.of(stream), valley.rules, true);
        CourseRound.apply(0, stream, valley.rules, bank, bands, null);
        assertTrue(rows[X][40] < 79 && rows[Z][40] > 1);
        for (int i = 1; i <= 80; i++) {
            double dx = rows[X][i] - Math.min(i, 40) * 2, dz = rows[Z][i] - Math.max(0, i - 40) * 2;
            assertTrue(Math.hypot(dx, dz) <= 4);
        }
    }
}
