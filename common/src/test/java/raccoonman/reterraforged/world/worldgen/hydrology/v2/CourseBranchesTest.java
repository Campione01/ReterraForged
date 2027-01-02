package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import java.util.function.IntToDoubleFunction;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import static org.junit.jupiter.api.Assertions.*;

class CourseBranchesTest {
    private static CourseBranches.Plain ground(IntToDoubleFunction heights) {
        return new CourseBranches.Plain(0, 0, 8, 161, 97, 63, heights, (x, z) -> 1.3f, y -> (int) Math.floor(y));
    }

    static ChannelNetwork swamp(double width) {
        var p = new ChannelNetwork.Parameters();
        p.naturalCourses = true;
        var net = ChannelNetwork.loopGeometry(p);
        var reach = new ChannelNetwork.Reach();
        reach.oceanMouth = true;
        reach.stream = 0;
        var s = new ChannelNetwork.Stream();
        var rows = CourseMotionTest.straight(241, 4, width);
        ChannelNetwork.setProfile(s, rows);
        s.nodes = reach.nodes = new int[s.x.length];
        s.mouthVertex = s.x.length - 1;
        s.order = 3;
        s.reaches = new int[] {0};
        var kinds = new byte[s.x.length];
        Arrays.fill(kinds, (byte) RiverTypes.ANASTOMOSING);
        for (int i = 0; i <= s.mouthVertex; i++) {
            s.x[i] += 144;
            s.z[i] = 384 + 16 * StrictMath.sin(s.x[i] / 117);
            s.nodes[i] = 48 * 161 + 18 + i / 2;
            s.water[i] = 80.8 - 0.001 * i;
            s.bed[i] = s.water[i] - 6;
        }
        double[] arc = ChannelNetwork.arc(rows);
        s.length = arc[s.mouthVertex];
        s.kinds = new RiverKinds(s.param, arc, s.width, kinds, new byte[kinds.length], kinds);
        net.reaches.add(reach);
        net.streams.add(s);
        return net;
    }

    @Test void theFirstLongArmUsesTheLongestContinuousBankByDistance() {
        var banks = new BranchBanks();
        var s = swamp(28).streams.getFirst();
        banks.start(s.x.length);
        Arrays.fill(s.z, 384);
        double[] arc = {0, 20, 50, 90, 140, 255, 300};
        for (int i = 0; i < 6; i++) {
            boolean left = i < 3;
            banks.survey(ground(p -> p / 161 == 48 || (p / 161 < 48) == left ? 81 : 120), s, i, arc[i + 1] - arc[i]);
        }
        var longest = banks.longest(arc, s.width, 0, 6);
        assertEquals(new BranchBanks.Opening(3, 6, BranchBanks.RIGHT), longest);
        // A later left run and an equally long earlier right run keep the former left-first tie.
        var tied = new BranchBanks();
        tied.start(s.x.length);
        double[] even = {0, 30, 60, 90, 120, 150, 180};
        for (int i = 0; i < 6; i++) {
            boolean left = i >= 3;
            tied.survey(ground(p -> p / 161 == 48 || (p / 161 < 48) == left ? 81 : 120), s, i, 30);
        }
        assertEquals(new BranchBanks.Opening(3, 6, BranchBanks.LEFT), tied.longest(even, s.width, 0, 6));
        s.width[4] = 23;
        assertEquals(new BranchBanks.Opening(0, 3, BranchBanks.LEFT), banks.longest(arc, s.width, 0, 6));
    }

    @Test void theSmallerArmIsAnActiveRiverWithTwoPinnedContactsAndItsOwnWetRows() {
        var net = swamp(20);
        var parent = net.streams.getFirst();
        var read = new ReadParameters();
        var before = parent.x.clone();
        var result = CourseBranches.lay(net, ground(i -> 82), read, SolveControl.NONE);
        assertTrue(net.streams.size() > 1, result);
        assertArrayEquals(before, parent.x);
        var arm = net.streams.get(1);
        assertEquals(0, arm.nodes.length);
        assertEquals(0, net.reaches.get(arm.reaches[0]).downstreamReach);
        assertTrue(arm.forkStation < arm.joinStation);
        assertTrue(arm.water[0] - arm.bed[0] >= 1.5);
        assertEquals(parent.water[arm.forkStation], arm.water[0]);
        assertEquals(parent.water[arm.joinStation], arm.water[arm.mouthVertex]);
        for (int j = 1; j < arm.x.length; j++) {
            assertTrue(arm.water[j] <= arm.water[j - 1]);
            assertEquals(Math.floor(arm.water[0]), Math.floor(arm.water[j]));
            assertTrue(arm.width[j] >= 9 && arm.width[j] <= 12);
        }

        var grid = new Lattice(161, 97, 8);
        float[] surface = new float[grid.size];
        Arrays.fill(surface, 82);
        var state = new ErosionState(grid, surface, new byte[grid.size], surface, surface, 63);
        var flags = new byte[grid.size];
        Arrays.fill(flags, (byte) (StoredForm.OWNED | StoredForm.FLOODPLAIN));
        var h = new StoredForm.Header(StoredForm.VERSION, 0, 0, 8, grid.width, grid.height, 63, read);
        var tiles = StoredForm.buildTiles(h, new float[grid.size], surface, flags, new short[grid.size], new byte[grid.size]);
        String key = "rtf.fluvial." + RiverPieces.TYPES.key(), old = System.setProperty(key, "true");
        try {
            var form = new StoredForm(h, tiles, ChannelVectors.build(net, state, read, 0, 0));
            var laid = RiverTable.lay(form, net.streams, SolveControl.NONE, net, 1, null);
            var v = laid.vectors;
            assertEquals(0, v.receiving[1]);
            assertEquals(ChannelVectors.END_JOIN, v.end[1]);
            assertEquals(RiverTypes.ANASTOMOSING, v.table.types.type()[v.table.types.pieceAt(v.table.start[1])]);
            for (int i : new int[] {v.start[1], v.start[2] - 1}) {
                int q = 0;
                while (q < v.start[1] && (v.x[q] != v.x[i] || v.z[q] != v.z[i])) q++;
                assertTrue(q < v.start[1]);
                assertEquals(v.water[q], v.water[i]);
            }
            try (var reader = new FluvialReader(laid)) {
                var sample = new BlockSample();
                int q = arm.mouthVertex / 2;
                reader.sample((int) Math.round(arm.x[q]), (int) Math.round(arm.z[q]), 82, sample);
                assertEquals(1, sample.stream);
                assertTrue(sample.bed < sample.water);
                assertTrue(sample.columnClass != 0);
            }
        } finally {
            if (old == null) System.clearProperty(key);
            else System.setProperty(key, old);
        }
    }

    @Test void anIslandCannotBorrowALakeACoastOrAHighBank() {
        var lake = swamp(20);
        CourseBranches.lay(lake, ground(i -> Math.abs(i / 161 - 48) > 4 ? Double.NaN : 82), new ReadParameters(), SolveControl.NONE);
        assertEquals(1, lake.streams.size());
        var delta = swamp(20);
        Arrays.fill(delta.streams.getFirst().water, 63);
        Arrays.fill(delta.streams.getFirst().bed, 57);
        CourseBranches.lay(delta, ground(i -> 64), new ReadParameters(), SolveControl.NONE);
        assertTrue(delta.streams.size() > 1);
        var trunk = delta.streams.getFirst();
        double mouth = trunk.x[trunk.mouthVertex];
        for (var arm : delta.streams.subList(1, delta.streams.size())) {
            assertTrue(mouth - trunk.x[arm.joinStation] >= 11 * 20);
            for (double y : arm.water) assertEquals(63, y);
        }
        var high = swamp(20);
        CourseBranches.lay(high, ground(i -> 84), new ReadParameters(), SolveControl.NONE);
        assertEquals(1, high.streams.size());
    }

    @Test void aWideSwampHasStaggeredNarrowArmsOnBothSidesAtOneLevel() {
        var net = swamp(28.4);
        var trunk = net.streams.getFirst();
        Arrays.fill(trunk.z, 384);
        var water = trunk.water.clone();
        var widths = trunk.width.clone();
        var rows = new java.util.BitSet();
        String report = CourseBranches.lay(net, ground(i -> 82), new ReadParameters(), SolveControl.NONE);
        assertArrayEquals(water, trunk.water);
        assertArrayEquals(widths, trunk.width);
        boolean left = false, right = false;
        int total = 0;
        for (var arm : net.streams.subList(1, net.streams.size())) {
            int fork = arm.forkStation, join = arm.joinStation;
            assertEquals(0, arm.receivingStream);
            assertEquals(trunk.water[fork], arm.water[0]);
            assertEquals(trunk.water[join], arm.water[arm.mouthVertex]);
            rows.set(fork, join);
            total += join - fork;
            double z = arm.z[arm.mouthVertex / 2];
            left |= z < 384;
            right |= z > 384;
            for (int i = 0; i <= arm.mouthVertex; i++) {
                assertTrue(arm.width[i] >= 28.4 / 5 && arm.width[i] <= 28.4 / 3, report);
                assertEquals(80, Math.floor(arm.water[i]));
                assertTrue(arm.water[i] - arm.bed[i] >= 4);
            }
        }
        assertTrue(left && right && total > rows.cardinality(), report);
        assertTrue(rows.cardinality() >= trunk.mouthVertex / 3, report);
        assertTrue(report.contains(" eligible=960 eligibleCovered=" + 4 * rows.cardinality() + " "), report);
        assertTrue(report.contains(" bothSidesLength=" + 4 * (total - rows.cardinality()) + " "), report);
    }

    @Test void sixWidthsMustBeOnTheArmSideAndCoverageCountsEachSegmentOnce() {
        var trunk = swamp(24).streams.getFirst();
        Arrays.fill(trunk.z, 384);
        var banks = new BranchBanks();
        banks.start(trunk.x.length);
        var narrow = ground(i -> Math.abs(i / 161 - 48) > 10 ? 96 : 82);
        var north = ground(i -> i / 161 > 58 ? 96 : 82);
        banks.survey(narrow, trunk, 1, 4);
        banks.survey(north, trunk, 2, 4);
        banks.survey(ground(i -> 82), trunk, 3, 4);
        assertEquals(0, banks.sides(1, BranchBanks.BOTH));
        assertEquals(BranchBanks.LEFT, banks.sides(2, BranchBanks.BOTH));
        assertEquals(BranchBanks.BOTH, banks.sides(3, BranchBanks.BOTH));
        banks.bypass(trunk.x, 1, 4, BranchBanks.RIGHT);
        assertTrue(banks.report().contains(" eligible=8 eligibleCovered=4 eligibleShare=0.5 "));
        banks.bypass(trunk.x, 2, 4, BranchBanks.LEFT);
        assertTrue(banks.report().contains(" covered=12 share=1.0 eligible=8 eligibleCovered=8 eligibleShare=1.0 "));
    }

    @Test void aCrossingTributaryAndAnOldChannelKeepTheirWater() {
        var net = swamp(24);
        var s = net.streams.getFirst();
        var loop = new BranchCourse(s, 40, 72, 104, 64, 42);
        assertTrue(loop.draw(1, ground(i -> 82)), () -> String.valueOf(loop.refusal));
        var other = new ChannelNetwork.Stream();
        other.x = new double[] {loop.arm.x[32], loop.arm.x[32]};
        other.z = new double[] {loop.arm.z[32] - 200, loop.arm.z[32] + 200};
        other.width = new double[] {4, 4};
        net.streams.add(other);
        assertFalse(loop.clear(net));
        net.streams.removeLast();
        var old = new Planform.Relict();
        old.x = other.x;
        old.z = other.z;
        old.width = other.width;
        net.relicts.add(old);
        assertFalse(loop.clear(net));
    }

    @Test void clearanceKeepsWideBanksAndNewArmsAfterSkippingDistantRivers() {
        var net = swamp(24);
        var loop = new BranchCourse(net.streams.getFirst(), 40, 72, 104, 64, 42);
        assertTrue(loop.draw(1, ground(i -> 82)), () -> String.valueOf(loop.refusal));
        var far = new ChannelNetwork.Stream();
        far.x = new double[] {3000, 4000};
        far.z = new double[] {0, 0};
        far.width = new double[] {4, 4};
        while (net.streams.size() < 2 * BranchIndex.GROUP) net.streams.add(far);
        var wide = new ChannelNetwork.Stream();
        double east = Arrays.stream(loop.arm.x).max().orElseThrow();
        wide.x = new double[] {east + 100, east + 100};
        wide.z = new double[] {loop.arm.z[32] - 200, loop.arm.z[32] + 200};
        wide.width = new double[] {4, 200};
        wide.receivingStream = 0;
        wide.joinStation = 104;
        int at = net.streams.size();
        net.streams.add(wide);
        net.streams.add(far);
        var index = new BranchIndex(net);
        assertEquals(at, index.nearby(loop, 1));
        assertTrue(index.hasJoin(net, 0, 40, 104));
        assertTrue(index.hasJoin(net, 0, 104, 130));
        assertFalse(index.hasJoin(net, 0, 40, 103));
        int appended = net.streams.size();
        net.streams.add(loop.arm);
        assertEquals(appended, index.nearby(loop, at + 1));
        assertFalse(loop.clear(net));
        var reason = loop.refusal;
        assertFalse(loop.clear(net, null, index));
        assertEquals(reason, loop.refusal);
    }

    @Test void anArmHasNoStepWhereItsMainRiverBecomesALargeOne() {
        var parent = swamp(23).streams.getFirst();
        // Now a little under and now a little over the 24 blocks of a large river.
        for (int i = 0; i < parent.width.length; i++) parent.width[i] = 24 - 1.5 * StrictMath.cos((i - 72) / 5.0);
        var course = new BranchCourse(parent, 40, 72, 104, 64, 42);
        assertTrue(course.draw(1, ground(i -> 82), false), () -> String.valueOf(course.refusal));
        for (int i = 1; i <= course.arm.mouthVertex; i++) {
            assertEquals(course.arm.width[i - 1], course.arm.width[i], 0.6, "at " + i);
            assertEquals(course.arm.baseWidth[i - 1], course.arm.baseWidth[i], 0.6, "at " + i);
        }
    }

    @Test void aLongArmChangesItsOwnDirectionBetweenTheContacts() {
        var parent = swamp(28.4).streams.getFirst();
        var course = new BranchCourse(parent, 15, 55, 95, 80, 42);
        assertTrue(course.draw(1, ground(i -> 82)), () -> String.valueOf(course.refusal));
        var s = course.arm;
        assertTrue(s.length > 300);
        boolean left = false, right = false;
        for (int i = 10; i <= 70; i++) {
            double bend = ChannelNetwork.menger(s.x, s.z, i - 4, i, i + 4);
            if (bend > 0.001) left = true;
            if (bend < -0.001) right = true;
        }
        assertTrue(left && right);
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "RTF_BRANCH_MAP", matches = ".+")
    void drawTheWetPlain() throws Exception {
        CourseBranchPicture.draw(System.getenv("RTF_BRANCH_MAP"));
    }
}
