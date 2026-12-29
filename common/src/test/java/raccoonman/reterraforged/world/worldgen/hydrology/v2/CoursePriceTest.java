package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import java.util.BitSet;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.CourseLine.*;

class CoursePriceTest {
    @Test void quickKeepsTheBankSplineAndTheOrderOfGroundRefusals() throws ReflectiveOperationException {
        var grid = new Lattice(8, 7, 8);
        float[] surface = new float[grid.size], one = new float[grid.size];
        byte[] owned = new byte[grid.size];
        for (int i = 0; i < grid.size; i++) surface[i] = (i * 37 % 59) / 7.0f + 96;
        Arrays.fill(owned, (byte) 1);
        Arrays.fill(one, 1);
        var state = new ErosionState(grid, surface, owned, one, one, 63);
        var net = ChannelNetwork.loopGeometry(new ChannelNetwork.Parameters());
        var lattice = ChannelNetwork.class.getDeclaredField("state");
        var terrain = ChannelNetwork.class.getDeclaredField("terrain");
        lattice.setAccessible(true);
        terrain.setAccessible(true);
        lattice.set(net, state);
        terrain.set(net, surface);
        var ground = net.courseGround(owned);
        for (double x : new double[]{-2.25, 0, 3.5, 12, 27.125, 52, 56, 57.25}) {
            for (double z : new double[]{-1, 0, 4, 19.75, 44, 48, 50.25}) {
                double expected = spline(grid, surface, x / grid.spacing, z / grid.spacing);
                assertEquals(Double.doubleToRawLongBits(expected), Double.doubleToRawLongBits(ground.height(x, z)));
            }
        }

        assertEquals(Refusal.OUTSIDE_LAND, ground.refusal(Math.nextDown(3.5), 8));
        assertNull(ground.refusal(3.5, 8));
        assertEquals(Refusal.OUTSIDE_LAND, ground.refusal(52, 8));
        owned[grid.width + 2] = 0;
        assertNull(ground.refusal(Math.nextDown(11.5), 8));
        assertEquals(Refusal.UNOWNED, ground.refusal(11.5, 8));
        for (float absent : new float[]{Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY}) {
            surface[grid.width + 1] = absent;
            assertEquals(Refusal.UNOWNED, ground.refusal(8, 8));
        }
        int corner = 3 * grid.width + 3;
        Arrays.fill(surface, 100);
        surface[corner] = 96;
        state.flags[corner] = NodeFlags.LAKE;
        state.lakeId.set(corner, state.addLake(100, corner + 1));
        owned[2 * grid.width + 2] = 0;
        assertEquals(Refusal.UNOWNED, ground.refusal(16, 16));
        assertEquals(Refusal.LAKE, ground.refusal(19, 19));
        assertEquals(Refusal.LAKE, ground.refusal(20, 20));
    }

    private static double spline(Lattice grid, float[] surface, double u, double v) {
        int x = (int) Math.floor(u), z = (int) Math.floor(v);
        double[] wx = weights(u - x), wz = weights(v - z);
        double height = 0;
        for (int k = 0; k < 4; k++) {
            int row = Math.clamp(z + k - 1, 0, grid.height - 1) * grid.width;
            double across = 0;
            for (int j = 0; j < 4; j++) across += wx[j] * surface[row + Math.clamp(x + j - 1, 0, grid.width - 1)];
            height += wz[k] * across;
        }
        return height;
    }

    private static double[] weights(double t) {
        double r = 1 - t, t2 = t * t;
        return new double[]{r * r * r / 6, (3 * t2 * t - 6 * t2 + 4) / 6,
            (-3 * t2 * t + 3 * t2 + 3 * t + 1) / 6, t2 * t / 6};
    }

    @Test void curvatureKeepsTheOuterTiesEvenWhenTheWidthChangesDirection() {
        double[] arc = {0, 3, 3, 5, 6, 8, 8, 11};
        double[] width = {2, 4, 16, 6, 6, 4, 20, 6};
        int[] before = new int[arc.length], after = new int[arc.length];
        CourseSwing.curvatureStations(arc, width, before, after);
        for (int i = 0; i < arc.length; i++) {
            double reach = Math.max(1.5, 0.5 * width[i]);
            assertEquals(ChannelNetwork.atOrBefore(arc, arc[i] - reach), before[i]);
            assertEquals(ChannelNetwork.atOrAfter(arc, arc[i] + reach), after[i]);
        }
    }

    @Test void aWideTributaryReservesItsFullMarginAtTheReceiver() {
        var trunk = CourseMotionTest.straight(5, 12, 8);
        var arm = CourseMotionTest.straight(5, 12, 48);
        Arrays.fill(trunk[Z], 0);
        Arrays.fill(arm[Z], 70);
        Arrays.fill(arm[WATER], 80);
        var index = new CourseNeighbours(java.util.List.of(
            new RiverCourses.River(trunk, 4, new BitSet(), 1, -1, -1),
            new RiverCourses.River(arm, 4, new BitSet(), 2, 0, 4, 3, false)), CourseMotionTest.rules(), true);
        var point = new CourseNeighbours.Station(0, 0, Double.POSITIVE_INFINITY, trunk[X][0], 0, 80);
        assertEquals(-2.0, index.free(point, 1));
    }

    @Test void aCellWithADistantArmOfItsOwnRiverIsNotEmpty() {
        var rows = CourseMotionTest.straight(6, 12, 8);
        rows[X] = new double[] {0, 12, 24, 24, 12, 0};
        rows[Z] = new double[] {0, 0, 0, 16, 16, 16};
        Arrays.fill(rows[WATER], 80);
        var river = new RiverCourses.River(rows, 5, new BitSet(), 42, -1, -1);
        var index = new CourseNeighbours(java.util.List.of(river), CourseMotionTest.rules());
        var from = new CourseNeighbours.Station(0, 0, 36, 0, 0, 80);
        assertEquals(10, index.free(from, 100));
        var nearby = index.new Nearby();
        assertFalse(nearby.empty(from, 0, 11, 11));
        assertTrue(nearby.taken(from, 0, 11, 0, 7));
        assertEquals(100, index.free(new CourseNeighbours.Station(0, 0, 64, 0, 0, 80), 100));
    }

    @Test void lakeExitsKeepTheFirstTiedReceiverAndItsLargestSpill() {
        var lake = new SparseIds(10000, -1);
        int[] receiver = new int[10000];
        float[] area = new float[10000];
        for (int i : new int[] {3, 4, 8200, 8300, 9300}) lake.set(i, 0);
        receiver[3] = 4;
        receiver[4] = 7;
        receiver[8200] = receiver[9300] = 8;
        receiver[8300] = 9;
        area[7] = 1;
        area[8] = area[9] = 4;
        area[4] = area[8300] = 10;
        area[8200] = 2;
        area[9300] = 3;
        int[] exit = {-1, -1};
        assertArrayEquals(new int[] {9300, -1}, LatticePasses.outlets(lake, receiver.length, receiver, area, exit));
        assertArrayEquals(new int[] {8, -1}, exit);
    }

    @Test void bothSidesOfAnUncuttableNeckAreHeldIncludingTheDownstreamPartner() {
        var rows = CourseMotionTest.straight(9, 8, 10);
        rows[X] = new double[] {0, 8, 16, 24, 24, 24, 16, 8, 0};
        rows[Z] = new double[] {0, 0, 0, 0, 8, 16, 16, 16, 16};
        var land = new CourseLand(CourseMotionTest.rules(), rows, ChannelNetwork.normals(rows),
            rows[BASE_WIDTH], new BitSet(), null, 0, 0);
        land.parameters.iterations = 1;
        land.parameters.rate = 0;
        var stream = new PlanformStream(land, 0, 42, rows, new PlanformGeometry.MeshBuffer());
        stream.arc = ChannelNetwork.arc(rows);
        stream.act = new double[9];
        stream.w0 = rows[BASE_WIDTH];
        stream.widest = 10;
        stream.fixed = new PlanformGeometry.Grid(stream.pairHold(10, 10), 2);
        var line = stream.mesh(0, 8, 10);
        stream.lines.add(line);
        stream.evolve();
        assertEquals(4, stream.res.held);
        assertArrayEquals(new boolean[] {false, true, true, false, false, false, true, true, false},
            Arrays.copyOf(line.hold, line.m));
    }

    @Test void aSharedEdgeGivesTheSameCurvatureAtBothEndsAndAcrossCoincidentPoints() {
        var line = new PlanformGeometry.Line();
        line.m = 5;
        line.ensure(line.m);
        line.x = new double[] {-1.3, 1.75, 1.75, 2.37, 7.3};
        line.z = new double[] {3.21, 2.2, 2.2, -8.29, -1.83};
        Arrays.fill(line.wv, 11.34);
        PlanformGeometry.curvatures(line);
        for (int i = 0; i < line.m; i++) {
            double ax = i > 0 ? line.x[i - 1] : line.px, az = i > 0 ? line.z[i - 1] : line.pz;
            double bx = i + 1 < line.m ? line.x[i + 1] : line.qx, bz = i + 1 < line.m ? line.z[i + 1] : line.qz;
            assertEquals(PlanformGeometry.menger(ax, az, line.x[i], line.z[i], bx, bz) * line.wv[i], line.cw[i]);
            assertEquals(Math.sqrt((bx - ax) * (bx - ax) + (bz - az) * (bz - az)), line.chord[i]);
        }
    }

    @Test void aReachCanContractOnBothSidesAndOpenAgain() {
        double[] stations = {0, 1, 1, 4, 6, 8, 9};
        double[] values = {4, 3, 1, 6, 8, 5, 7};
        double[] radius = {2, 8, 0, 0, 3, 8, 0};
        assertArrayEquals(ChannelNetwork.movingAverage(values, stations, radius), CourseFilters.average(values.clone(), stations, radius));
        var filters = new CourseFilters(stations);
        filters.plan(radius);
        assertArrayEquals(new double[] {1, 1, 1, 6, 5, 1, 7}, filters.lowest(values));
        double[] half = Arrays.stream(radius).map(r -> 0.5 * r).toArray();
        double[] once = ChannelNetwork.movingAverage(values, stations, half);
        double[] twice = ChannelNetwork.movingAverage(once, stations, half);
        filters.smooth(values);
        assertArrayEquals(twice, values);
    }

    @Test void aNewSearchUsesTheNewMeshEvenInTheSameCell() {
        var fixed = new PlanformGeometry.Grid(20, 3);
        fixed.add(0, 0, -1, 9);
        fixed.add(-12, 4, -1, 32);
        fixed.add(41, 4, -1, 80);
        var mesh = new PlanformGeometry.Grid(20, 2);
        mesh.add(0, 0, 0, 0);
        mesh.add(38, 0, 0, 1);
        var candidates = new CourseSearch();
        candidates.begin();
        candidates.collect(mesh, fixed, 0, 0, 0);
        assertEquals(2, candidates.movingCount);
        assertEquals(2, candidates.fixedCount);
        assertEquals(32, candidates.fixed(0));
        assertEquals(9, candidates.fixed(1));
        mesh.add(1, 1, 0, 2);
        candidates.begin();
        candidates.collect(mesh, fixed, 0, 0, 0);
        assertEquals(3, candidates.movingCount);
        assertEquals(2, candidates.moving(0));
        for (int i = 0; i < 80; i++) mesh.add(i % 20, 0, 1, i);
        candidates.begin();
        candidates.collect(mesh, fixed, 0, 0, 1);
        assertEquals(80, candidates.movingCount);
        assertEquals(3, candidates.otherEnd() - candidates.otherStart);
        assertEquals(2, candidates.fixedCount);
    }

    @Test void aLaterWindowKeepsItsOwnAnchorAndAllDownstreamCandidates() {
        var fixed = new PlanformGeometry.Grid(20, 0);
        var mesh = new PlanformGeometry.Grid(20, 6);
        mesh.add(0, 0, 0, 0);
        for (int i = 0; i < 5; i++) mesh.add(i, 0, 1, i);
        var c = new CourseSearch();
        c.begin();
        c.collect(mesh, fixed, 0, 0, 1, 1, 2);
        assertEquals(3, c.movingCount);
        assertEquals(5, c.moving(0));
        assertEquals(4, c.moving(1));
        assertEquals(1, c.moving(2));
        assertEquals(0, c.moving(c.otherStart));
    }

    @Test void theTwoStraightTableIntervalsInvertAtTheirInterior() {
        for (double[] table : new double[][] {ChannelNetwork.SG_AMP, ChannelNetwork.SG_RADIUS}) {
            double value = 0.3 * table[28] + 0.7 * table[29];
            double angle = CourseSwing.inverse(table, value, table == ChannelNetwork.SG_AMP);
            assertEquals(value, ChannelNetwork.sgAt(table, angle), 1e-12);
        }
    }

    @Test void aSteepKinkTakesTheOrdinaryLineButDoesNotCrossARefusedBank() {
        double[][] steep = corner(0.02, false);
        assertTrue(steep[Z][50] < 1.5);
        assertEquals(78, steep[WATER][50]);
        assertEquals(5, corner(0.02, true)[Z][50]);
        assertEquals(5, corner(0.005, false)[Z][50]);
    }

    private static double[][] corner(double slope, boolean wall) {
        var rows = CourseMotionTest.straight(101, 2, 6);
        Arrays.setAll(rows[WATER], i -> 80 - slope * rows[X][i]);
        double[][] ordinary = rows.clone();
        ordinary[Z] = rows[Z].clone();
        rows[Z][50] = 5;
        var fixed = new BitSet();
        fixed.set(0);
        fixed.set(100);
        var land = new CourseLand(CourseMotionTest.rules(), rows, ChannelNetwork.normals(rows),
            rows[BASE_WIDTH], fixed, null, 0, 0);
        int[] stations = new int[101];
        Arrays.setAll(stations, i -> i);
        CourseCorners.restore(land, (q, r, i) -> wall && q == 50 ? Refusal.HIGH_BANK : null, rows, stations, fixed, () -> {
            assertTrue(slope > 0.01);
            return ordinary;
        });
        return rows;
    }
}
