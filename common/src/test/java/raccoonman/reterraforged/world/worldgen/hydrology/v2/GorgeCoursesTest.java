package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Locale;

import javax.imageio.ImageIO;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.hydrology.preparation.fast.FastPreparation;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.GorgeCourses.Course;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.GorgeCourses.Ground;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.GorgeCourses.Inlet;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.GorgeCourses.Reason;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.GorgeCourses.Result;

import static org.junit.jupiter.api.Assertions.*;

class GorgeCoursesTest {
    private static final int STEP = (int) PublicSettings.Quality.NORMAL.spacing;
    private static final Lattice GRID = new Lattice(161, 291, STEP);
    private static final int CENTRE = 80, BEGIN = 240, LENGTH = 3000, WIDTH = 40, INTERVAL = 6;
    private static final int LAST = LENGTH / INTERVAL;
    private static final int[] TURNS = {0, 168, 332, LAST};
    private static final double TILT = 0.004, DEPTH = 28;
    private static final double FREEBOARD = new ChannelNetwork.Parameters().freeboard;
    private static final double ROCK = FloorShape.sideSlope(0.3, ErosionParameters.builder().build());
    private static final Inlet[] INLETS = {
        new Inlet(at(-72, 84), 84), new Inlet(at(72, 250), 250), new Inlet(at(-72, 416), 416)
    };

    private static int at(int x, int station) {
        return CENTRE + x / STEP + (BEGIN + station * INTERVAL) / STEP * GRID.width;
    }

    private static double water(double z) { return 100 - TILT * (z - BEGIN); }

    private static Ground ground(double depth) {
        float[] h = new float[GRID.size];
        int[] to = new int[GRID.size];
        byte[] flags = new byte[GRID.size];
        SparseIds lakes = new SparseIds(GRID.size, -1);
        int outlet = INLETS[1].node(), row = outlet / GRID.width;
        float level = (float) (water(row * STEP) + 6);
        for (int i = 0; i < h.length; i++) {
            int x = (i % GRID.width - CENTRE) * STEP, z = i / GRID.width * STEP, d = Math.abs(x);
            double relief = depth + 0.3 * Math.sin(z / 131.0) + 0.22 * Math.cos(z / 78.0) + 0.0012 * d;
            double wall = FREEBOARD + 0.008 * d + ROCK * Math.max(0, d - 24);
            double y = water(z) + Math.min(relief, wall);
            for (Inlet in : INLETS) {
                if (Integer.signum(x) != Integer.signum(in.node() % GRID.width - CENTRE)) continue;
                int dz = Math.abs(z - in.node() / GRID.width * STEP);
                y = Math.min(y, water(z) + FREEBOARD + (6 - FREEBOARD) * d / 72 + 0.85 * dz);
            }
            h[i] = (float) y;
            to[i] = x == 0 ? i + GRID.width : i - Integer.signum(x);
            int dz = z - row * STEP;
            if ((x - 144) * (x - 144) / 3600.0 + dz * dz / 2304.0 <= 1) {
                flags[i] = NodeFlags.LAKE;
                lakes.set(i, 0);
                h[i] = level - 3;
                to[i] = dz == 0 ? i - 1 : i - Integer.signum(dz) * GRID.width;
            } else if (i == outlet) {
                flags[i] = NodeFlags.LAKE_OUTLET;
                h[i] = level;
            } else if (i / GRID.width == GRID.height - 1) {
                flags[i] = NodeFlags.BASE;
                h[i] = 62;
                to[i] = -1;
            }
        }
        return new Ground(GRID, h, flags, to, lakes, new float[]{level});
    }

    private static Course course(int id, double width, double slope, boolean narrow) {
        double[] x0 = new double[LAST + 1], z0 = new double[LAST + 1], x = new double[LAST + 1], z = new double[LAST + 1];
        double[] level = new double[LAST + 1];
        double[] swing = {480, -520, 455}, back = {95, narrow ? 315 : 101, 90};
        for (int b = 0; b < swing.length; b++) {
            int first = TURNS[b], last = TURNS[b + 1];
            for (int i = first; i <= last; i++) {
                double angle = Math.PI * (i - first) / (last - first);
                boolean pinned = i == first || i == last;
                x0[i] = CENTRE * STEP;
                z0[i] = BEGIN + i * INTERVAL;
                x[i] = x0[i] + (pinned ? 0 : swing[b] * StrictMath.sin(angle));
                z[i] = z0[i] + (pinned ? 0 : back[b] * StrictMath.sin(4 * angle));
                level[i] = water(z0[i]);
            }
        }
        return new Course(id, x0, z0, x, z, column(width), column(slope), level, routing(level),
            column(22), column(24), column(ROCK), INLETS);
    }

    private static double[] routing(double[] level) {
        double[] heights = level.clone();
        for (int i = 0; i < heights.length; i++) heights[i] += FREEBOARD;
        return heights;
    }

    private static double[] column(double value) {
        double[] out = new double[LAST + 1];
        Arrays.fill(out, value);
        return out;
    }

    /** Eastward valley with rims four grid steps from the axis. The rim receivers run parallel to the river. */
    private static final class Strip {
        final Lattice grid;
        final Ground land;
        final Course c;

        Strip(int intervals, int width, double tailWater, double slope, double left, double right) {
            this(intervals, width, tailWater, slope, left, right, 8);
        }

        Strip(int intervals, int width, double tailWater, double slope, double left, double right, int spacing) {
            int n = intervals + 1;
            grid = new Lattice(n + 40, 81, spacing);
            double[] x = new double[n], z = new double[n], water = new double[n];
            for (int i = 0; i < n; i++) {
                x[i] = (20 + i) * grid.spacing;
                z[i] = 40 * grid.spacing;
                water[i] = tailWater + (intervals - i) * grid.spacing * slope;
            }
            c = new Course(1, x, z, x.clone(), z.clone(), values(n, width), values(n, slope), water, routing(water),
                values(n, 20), values(n, 20), values(n, ROCK), new Inlet[0]);
            land = new Ground(grid, new float[grid.size], new byte[grid.size], new int[grid.size],
                new SparseIds(grid.size, -1), new float[0]);
            for (int k = 0; k < grid.size; k++) {
                int i = k % grid.width - 20, across = k / grid.width - 40;
                double above = Math.abs(across) < 4 ? FREEBOARD : across < 0 ? left : right;
                land.height()[k] = (float) (tailWater + (intervals - i) * grid.spacing * slope + above);
                land.receiver()[k] = k + 1;
                if (k % grid.width == grid.width - 1) {
                    land.flags()[k] = NodeFlags.BASE;
                    land.receiver()[k] = -1;
                }
            }
        }

        private static double[] values(int n, double value) {
            double[] a = new double[n];
            Arrays.fill(a, value);
            return a;
        }

        int node(int i, int blocks) { return (40 + (int) (blocks / grid.spacing)) * grid.width + 20 + i; }

        void displace() {
            for (int i = 17; i < 112; i++) c.z()[i] -= 4 * Math.min(32, Math.min(i - 16, 112 - i));
        }

        Course copy(int id, Inlet... inlets) {
            return new Course(id, c.oldX(), c.oldZ(), c.x(), c.z(), c.width(), c.rawSlope(), c.water(),
                c.routing(), c.left(), c.right(), c.ramp(), inlets);
        }

        ErosionState state() {
            float[] one = new float[grid.size];
            byte[] active = new byte[grid.size];
            Arrays.fill(one, 1);
            Arrays.fill(active, (byte) 1);
            var state = new ErosionState(grid, land.height(), active, one, one, 62);
            for (int i = 0; i < grid.size; i++) state.flags[i] |= land.flags()[i];
            return state;
        }

        Result draw(Course... rivers) {
            try (var rows = new RowParallel(1)) {
                return GorgeCourses.plan(land, rivers, rows);
            }
        }

        Result moved() {
            displace();
            Result result = draw(c);
            assertEquals(0, result.refused().length, () -> Arrays.toString(result.refused()));
            assertEquals(1, result.moves().length);
            return result;
        }
    }

    private static int recordAt(Result r, int node) {
        for (int i = 0; i < r.node().length; i++) if (r.node()[i] == node) return i;
        return fail("Missing node " + node);
    }

    @Test void lastLinkUsesTheRoutingDatumAboveWater() {
        Strip s = new Strip(128, WIDTH, 100, TILT, 28, 28);
        Result r = s.moved();
        int[] spine = r.moves()[0].centres();
        int end = recordAt(r, spine[spine.length - 1]);
        int before = recordAt(r, spine[spine.length - 2]);
        assertEquals(100, s.c.water()[128]);
        assertEquals(101, r.height()[end]);
        assertEquals(s.node(127, 0), r.node()[before]);
        assertEquals(101 + 8 * TILT, r.height()[before], 1e-5);
        assertEquals(r.node()[end], r.receiver()[before]);
    }

    @Test void shortReturnNeedsBothShouldersAndOneWidth() {
        Strip s = new Strip(128, WIDTH, 100, TILT, 28, 28);
        for (int i = 0; i <= 8; i++) {
            s.c.x()[60 + i] = s.c.oldX()[60] + 16 * Math.clamp(i - 2, 0, 4);
            s.c.z()[60 + i] += 32 * Math.min(2, Math.min(i, 8 - i));
        }
        Result r = s.draw(s.c);
        assertTrue(Arrays.asList(r.refused()).contains(new GorgeCourses.Refusal(1, 60, 68, Reason.NECK)));
        assertEquals(0, r.node().length);
    }

    @Test void eastboundArmsCannotShareSixteenBlocksOfFloor() {
        Strip s = new Strip(128, WIDTH, 100, 0, 28, 28);
        int[] station = {0, 16, 24, 76, 86, 98, 106, 128};
        int[] x = {0, 128, 256, 1088, 1088, 800, 800, 1024};
        int[] z = {0, 0, 24, 24, -200, -200, 0, 0};
        for (int j = 1; j < station.length; j++) {
            for (int i = station[j - 1]; i <= station[j]; i++) {
                double t = (double) (i - station[j - 1]) / (station[j] - station[j - 1]);
                s.c.x()[i] = s.c.oldX()[0] + x[j - 1] + t * (x[j] - x[j - 1]);
                s.c.z()[i] = s.c.oldZ()[0] + z[j - 1] + t * (z[j] - z[j - 1]);
            }
        }
        Result r = s.draw(s.c);
        assertTrue(Arrays.stream(r.refused()).anyMatch(f -> f.reason() == Reason.NECK));
        assertTrue(Arrays.stream(r.moves()).noneMatch(m -> m.first() <= 64 && m.last() >= 116));
    }

    @Test void quickRefusesAnIncisionThatWouldLiftTheHead() {
        Strip s = new Strip(128, WIDTH, 98, 1.0 / 256, 28, 28);
        s.displace();
        int shoulder = s.node(64, -128);
        assertEquals(101, s.c.routing()[64]);
        var p = ErosionParameters.builder().set("maxIncision", "72").build();
        int[] links = s.land.receiver().clone();
        try (var rows = new RowParallel(1)) {
            for (boolean lakeFloor : new boolean[]{false, true}) {
                s.land.height()[shoulder] = lakeFloor ? 140 : 200;
                var state = s.state();
                if (lakeFloor) {
                    state.minElevation = new SparseColumn(s.grid.size, Float.NEGATIVE_INFINITY);
                    state.minElevation.set(shoulder, 128);
                }
                var cut = new GorgeCourses.Incision(state, p, new long[0]);
                assertEquals(128, cut.bounded(shoulder, 101));
                Result r = GorgeCourses.plan(s.land, new Course[]{s.c}, rows, ignored -> {}, p.cliffSlope, cut, null);
                assertTrue(Arrays.asList(r.refused()).contains(new GorgeCourses.Refusal(1, 16, 112, Reason.RISE)));
                assertEquals(0, r.moves().length);
                assertEquals(0, r.node().length);
                assertArrayEquals(links, s.land.receiver());
            }
        }
    }

    @Test void confinedGorgeRequiresBothValleysAndTheInletBeforeGrantingReadSupport() {
        Strip s = new Strip(128, WIDTH, 100, 0, 28, 28);
        s.displace();
        Arrays.fill(s.c.ramp(), 0.9);
        int wall = s.node(64, -160), oldBed = s.node(64, 0), centre = s.node(64, -128);
        var writes = new EpochWriteMask(s.grid.size);
        writes.land().set(0, s.grid.size);
        try (var rows = new RowParallel(1)) {
            Course[] course = {s.c};
            for (int missing : new int[]{wall, oldBed}) {
                writes.land().clear(missing);
                Result r = GorgeCourses.plan(s.land, course, rows, ignored -> {}, 0, null, writes);
                assertTrue(Arrays.asList(r.refused()).contains(new GorgeCourses.Refusal(1, 16, 112, Reason.EDGE)));
                assertEquals(0, r.node().length);
                assertFalse(writes.supportsRead(centre));
                writes.land().set(missing);
            }
            Result accepted = GorgeCourses.plan(s.land, course, rows, ignored -> {}, 0, null, writes);
            assertEquals(101, accepted.height()[recordAt(accepted, centre)]);
            assertEquals(128, s.land.height()[wall]);
            assertEquals(111.8, accepted.height()[recordAt(accepted, wall)], 1e-4);
            assertFalse(writes.supportsRead(wall));
            accepted.commitSupport(writes);
            for (int node : accepted.node()) assertTrue(writes.supportsRead(node));
            assertFalse(writes.supportsRead(s.node(64, 128)));

            Strip inlet = sill(99.9f);
            int from = inlet.node(64, 32);
            writes.land().clear(from);
            Result refused = GorgeCourses.plan(inlet.land, new Course[]{inlet.copy(1, new Inlet(from, 64))},
                rows, ignored -> {}, 0, null, writes);
            assertEquals(0, refused.joins().length);
            assertTrue(Arrays.stream(refused.refused()).anyMatch(f -> f.reason() == Reason.EDGE));
            assertFalse(writes.supportsRead(from));
        }
    }

    private static Strip sill(float downstream) {
        Strip s = new Strip(128, WIDTH, 99, 0, 29, 29);
        s.displace();
        Arrays.fill(s.c.routing(), 65, s.c.routing().length, downstream);
        Arrays.fill(s.c.water(), 65, s.c.water().length, downstream - FREEBOARD);
        for (int d = -24; d <= 24; d += 8) {
            int rowEnd = (s.node(65, d) / s.grid.width + 1) * s.grid.width;
            Arrays.fill(s.land.height(), s.node(65, d), rowEnd, downstream);
        }
        int sill = s.node(64, 32);
        s.land.flags()[sill] = NodeFlags.LAKE_OUTLET;
        s.land.height()[sill] = 100;
        for (int d : new int[]{40, 48}) {
            s.land.height()[s.node(64, d)] = 126;
            s.land.receiver()[s.node(64, d)] = s.node(64, d - 8);
        }
        s.land.receiver()[sill] = s.node(65, 24);
        return s;
    }

    @Test void sillPassesTheLevelMouthForOneThatFalls() {
        Strip s = sill(99.9f);
        int from = s.node(64, 32);
        Course course = s.copy(1, new Inlet(from, 64));
        Result r = s.draw(course);
        assertEquals(1, r.joins().length, () -> Arrays.toString(r.refused()));
        assertTrue(new GorgeTrace(s.state(), r, java.util.List.of(course)).sill(from));
        assertEquals(100, r.height()[recordAt(r, s.node(64, -128))]);
        assertEquals(s.node(65, -128), r.joins()[0].mouth());
        int node = from;
        for (int i = 0; i < 20; i++) {
            int k = recordAt(r, node);
            node = r.receiver()[k];
            assertTrue(r.height()[recordAt(r, node)] < r.height()[k]);
        }
        assertEquals(r.joins()[0].mouth(), node);
        assertEquals(99.9f, r.height()[recordAt(r, node)]);
    }

    @Test void oneFloatStepCannotGradeTwentyLinks() {
        Strip s = sill(Math.nextDown(100f));
        Result r = s.draw(s.copy(1, new Inlet(s.node(64, 32), 64)));
        assertTrue(Arrays.asList(r.refused()).contains(new GorgeCourses.Refusal(1, 16, 112, Reason.INLET)));
        assertEquals(0, r.joins().length);
        assertEquals(0, r.node().length);
    }

    @Test void unequalRimsKeepTheirOwnLastInterval() {
        Strip s = new Strip(128, WIDTH, 98, 1.0 / 256, 8, 24);
        Result r = s.moved();
        assertEquals(108, s.land.height()[s.node(64, -32)]);
        assertEquals(124, s.land.height()[s.node(64, 32)]);
        assertEquals(108, r.height()[recordAt(r, s.node(64, -24))]);
        assertEquals(124, r.height()[recordAt(r, s.node(64, 24))]);
    }

    @Test void coincidentFloorBlendsOnlyOnce() {
        Strip s = new Strip(128, 32, 99, 0, 29, 29);
        Result r = s.moved();
        for (int d = -16; d <= 16; d += 8) {
            assertEquals(100, r.height()[recordAt(r, s.node(6, d))]);
        }
        var one = new float[s.grid.size];
        Arrays.fill(one, 1);
        var land = new byte[s.grid.size];
        Arrays.fill(land, (byte) 1);
        var state = new ErosionState(s.grid, s.land.height(), land, one, one, 62);
        var trace = new GorgeTrace(state, r, java.util.List.of(s.c));
        var line = new ChannelNetwork.Stream();
        line.nodes = r.moves()[0].centres();
        int last = line.mouthVertex = line.nodes.length - 1;
        line.baseWidth = Strip.values(last + 1, 32);
        line.param = new double[last + 1];
        Arrays.setAll(line.param, q -> q);
        double[] arc = new double[last + 1], width = Strip.values(last + 1, 32);
        Arrays.setAll(arc, q -> q * s.grid.spacing);
        width[0] = width[last] = 28;
        trace.blendWidths(line, width, arc);
        for (int q : new int[]{0, 6, 12}) {
            assertEquals(28 + q / 3, width[q]);
            assertEquals(width[q], width[last - q]);
        }
    }

    @Test void overlappingHundredLobesDoNotPrepareTheSameSuffixAgain() {
        Strip s = new Strip(400, WIDTH, 100, TILT, 28, 28);
        for (int i = 0; i < 400; i++) {
            s.c.z()[i] += (i / 4 % 2 == 0 ? 4 : -4) * Math.min(i % 4, 4 - i % 4);
        }
        Result r = s.draw(s.c, s.copy(2));
        assertEquals(1, r.moves().length);
        assertEquals(100, r.refused().length);
        for (int i = 0; i < 100; i++) {
            assertEquals(new GorgeCourses.Refusal(2, 4 * i, 4 * i + 4, Reason.OVERLAP), r.refused()[i]);
        }
        assertEquals(401, r.work().prepared());
    }

    private static void switches(boolean enabled, Runnable body) {
        String[] keys = {"rtf.fluvial.floors", "rtf.fluvial.bends", "rtf.fluvial.starts", "rtf.fluvial.gorges"};
        String[] old = Arrays.stream(keys).map(System::getProperty).toArray(String[]::new);
        try {
            for (int i = 0; i < keys.length; i++) System.setProperty(keys[i], Boolean.toString(i < 3 || enabled));
            RiverPieces.check();
            body.run();
        } finally {
            for (int i = 0; i < keys.length; i++) {
                if (old[i] == null) System.clearProperty(keys[i]);
                else System.setProperty(keys[i], old[i]);
            }
        }
    }

    @Test void islandWithoutPlateauKeepsBothStoredForms() {
        var hashes = new String[2][2];
        for (int i = 0; i < 2; i++) {
            var pair = hashes[i];
            switches(i == 1, () -> {
                pair[0] = FastPreparation.solve(QuickSolveMemoryTest.hollows(112, false, 2, SolveControl.NONE)).contentHash;
                pair[1] = HydrologySolver.solve(QuickSolveMemoryTest.hollows(112, false, 2, SolveControl.NONE)).contentHash;
            });
        }
        assertArrayEquals(hashes[0], hashes[1]);
    }

    @Test void rawQuickTrunkCarriesItsGorgeIntoTheDrawing() { routed(true); }
    @Test void settledFullTrunkCarriesItsGorgeIntoTheDrawing() { routed(false); }

    private static void routed(boolean quick) {
        var base = ground(DEPTH);
        int n = GRID.size, sill = INLETS[1].node();
        var rock = new float[n];
        var runoff = new float[n];
        var owned = new byte[n];
        Arrays.fill(rock, 1);
        Arrays.fill(runoff, 1);
        Arrays.fill(owned, (byte) 1);
        // Truncated catchments enter at the trunk and the three existing inlet heads.
        runoff[at(0, 0)] = (float) (25e6 / GRID.cellArea());
        for (var inlet : INLETS) runoff[inlet.node()] = (float) (3.1e6 / GRID.cellArea());
        var state = new ErosionState(GRID, base.height(), owned, rock, runoff, 62);
        var p = ErosionParameters.builder().set("seaLevel", "62").set("threads", "2").build();
        state.initSlopeLimits(p);
        var network = new ChannelNetwork.Parameters();
        network.naturalCourses = true;
        state.floorRule = new FloorShape.Rule(network, 0, 0);
        var flow = new FlowRouting(GRID);
        state.addLake(base.lakeLevel()[0], sill);
        for (int i = 0; i < n; i++) {
            if (GRID.onBorder(i)) {
                flow.receiver[i] = flow.direction[i] = -1;
                continue;
            }
            state.flags[i] = base.flags()[i];
            if (base.lakeId().get(i) >= 0) {
                state.lakeId.set(i, 0);
                state.z[i] = state.lakeLevel[0];
            }
            GorgeTrace.direct(GRID, flow, i, base.receiver()[i]);
        }
        var solved = new ErosionSolver.Result();
        solved.state = state;
        solved.routing = flow;
        // A separate brook drains west to the border. Its hollow supplies enough
        // of the spring's water to gather, but too little to start by area alone.
        int west = 10 * GRID.width, spring = west + 28;
        if (!quick) {
            for (int x = 1; x <= 36; x++) {
                int node = west + x;
                GorgeTrace.direct(GRID, flow, node, node - 1);
                for (int dz = -2; dz <= 2; dz++) {
                    int i = node + dz * GRID.width;
                    state.z0[i] = state.z[i] = x >= 28 && x <= 30 ? 125 : 130;
                }
                state.z[node] = 120 + x / 8f;
            }
            runoff[spring] = (float) (280_000 / GRID.cellArea());
            runoff[west + 24] = (float) (390_000 / GRID.cellArea());
        }
        try (var rows = new RowParallel(2)) {
            flow.buildStack(state, rows);
            flow.accumulateArea(state, rows);
            var reference = quick ? null : ChannelNetwork.extract(state, flow, network, 0, 0);
            float[] heights = state.z.clone();
            int[] links = flow.receiver.clone();
            switches(false, () -> {
                assertFalse(quick ? GorgeRouting.quick(state, flow, p, rows, SolveControl.NONE)
                    : GorgeRouting.full(solved, p, reference, rows, SolveControl.NONE));
                assertNull(state.gorges);
                assertArrayEquals(heights, state.z);
                assertArrayEquals(links, flow.receiver);
            });
            switches(true, () -> {
                int mid = at(0, 180);
                var original = FloorShape.of(state, flow, p).new Reach();
                original.aim(mid);
                double w = network.baseWidth(flow.area[mid]);
                assertTrue(Math.max(original.room(true), original.room(false)) > 2 * w);
                ChannelNetwork drawn;
                if (quick) {
                    assertTrue(GorgeRouting.quick(state, flow, p, rows, SolveControl.NONE));
                    flow.accumulateArea(state, rows);
                    StreamPowerIncision.apply(state, flow, p, new StreamPowerIncision.Report(), rows);
                    ChannelStarts.prepare(ActiveChannelStartsTest.input(state, network), state, flow);
                    drawn = ChannelNetwork.extract(state, flow, network, 0, 0);
                    drawn.drawCourses(state, state.finalElevation(), owned, 0, 0, rows, SolveControl.NONE,
                        ignored -> {}, flow, p);
                } else {
                    var channels = new ChannelNetwork.Parameters();
                    channels.c4Hydraulics = channels.naturalCourses = true;
                    var input = new HydrologyInput(0, 0, STEP, GRID.width, GRID.height, 62, base.height(), owned,
                        owned, rock, runoff, p, channels, new ReadParameters(), SolveControl.NONE);
                    solved.epochEvents = new EpochEventHistory(0);
                    CourseTerrain.epochs(state, input);
                    var rule = state.floorRule;
                    try (var pass = GorgeRouting.beforeFloors(state, flow, p, SolveControl.NONE)) {
                        assertNotNull(pass);
                        checkNarrowFloor(state, p, flow, mid);
                    }
                    assertSame(rule, state.floorRule);
                    ChannelStarts.configure(channels, 1, null, null);
                    ChannelStarts.prepare(input, state, flow);
                    var mask = state.starts;
                    assertFalse(mask.drawn(spring));
                    SourceGround.lift(input, state, flow);
                    assertTrue(mask.drawn(spring));
                    float raised = state.z[spring];
                    assertTrue(raised > heights[spring]);
                    var before = new java.util.BitSet();
                    for (int i = 0; i < n; i++) if (mask.drawn(i)) before.set(i);
                    var kindLand = new RiverKinds.Land(flow, null, null, null, null);
                    drawn = GorgeRouting.redraw(input, solved, reference, true, (x, z) -> {
                        int at = base.nearest(x, z);
                        return at < 0 ? Double.NaN : base.height()[at];
                    }, kindLand, false);
                    assertNotSame(reference, drawn);
                    assertFalse(drawn.streams.isEmpty());
                    for (var stream : drawn.streams) if (stream.nodes.length != 0) assertNotNull(stream.kinds);
                    assertSame(mask, state.starts);
                    assertTrue(mask.drawn(spring), "the west spring was lost when the gorge moved");
                    assertEquals(raised, state.z[spring]);
                    int added = 0, removed = 0, eligible = 0;
                    for (int i = 0; i < n; i++) {
                        if (mask.drawn(i)) eligible++;
                        if (mask.drawn(i) && !before.get(i) && state.gorges.onAxis(i)) added++;
                        if (!mask.drawn(i) && before.get(i)) removed++;
                    }
                    assertEquals(eligible, mask.count());
                    assertTrue(added > 0 && removed > 0);
                    assertTrue(drawn.streams.stream().anyMatch(s -> Arrays.stream(s.nodes).anyMatch(i -> i == at(0, 0))));
                }
                assertEquals(state.activeCount, flow.activeInStack(state));
                assertEquals(sill, flow.receiver[sill + 1]);
                assertEquals(base.lakeLevel()[0], state.lakeLevel[0]);
                if (quick && !state.gorges.sill(sill)) {
                    assertEquals(links[sill], flow.receiver[sill]);
                    var ordinary = new ErosionState(GRID, base.height(), owned, rock, runoff, 62);
                    ordinary.initSlopeLimits(p);
                    ordinary.z[links[sill]] = state.z[links[sill]];
                    assertEquals((float) StreamPowerIncision.projected(ordinary, flow, p).applyAsDouble(sill), state.z[sill]);
                } else assertEquals(heights[sill], state.z[sill]);
                int changed = 0;
                for (var inlet : INLETS) {
                    int i = inlet.node();
                    while (i >= 0 && !state.gorges.onAxis(i)) {
                        int j = flow.receiver[i];
                        if (j < 0) break;
                        assertTrue(state.z[i] >= state.z[j], "Rising inlet at " + i);
                        i = j;
                    }
                    if (i >= 0 && state.gorges.onAxis(i) && i != at(0, inlet.station())) changed++;
                }
                assertTrue(changed > 0);
                assertEquals(links[at(0, 0) - GRID.width], flow.receiver[at(0, 0) - GRID.width]);
                assertEquals(links[at(0, LAST) + 19 * GRID.width], flow.receiver[at(0, LAST) + 19 * GRID.width]);
                int onFloor = 0, narrow = -1;
                for (var s : drawn.streams) {
                    for (int i = 0; i <= s.mouthVertex; i++) {
                        int q = (int) s.param[i];
                        if (q < 0 || q >= s.nodes.length || !state.gorges.onAxis(s.nodes[q])) continue;
                        int node = base.nearest(s.x[i], s.z[i]);
                        int centre = s.nodes[q];
                        assertTrue((state.flags[centre] & NodeFlags.FLOODPLAIN) != 0, "Missing gorge floor at " + centre);
                        if ((state.flags[node] & NodeFlags.FLOODPLAIN) == 0) {
                            // A turn on the outgoing link can move its midpoint. The exit itself is fixed by drainage.
                            int exit = flow.receiver[centre];
                            assertTrue(s.param[i] > q && q + 1 < s.nodes.length && s.nodes[q + 1] == exit
                                && !state.gorges.onAxis(exit) && links[centre] == exit && base.dry(node),
                                "Off floor at " + node + " from " + centre + " at " + s.param[i] + " towards " + exit);
                            assertEquals(0, state.gorges.applyAsDouble(centre), "the cut ends before the outlet");
                            continue;
                        }
                        if (state.gorges.applyAsDouble(s.nodes[q]) == 1) narrow = s.nodes[q];
                        if (Math.abs(node % GRID.width - CENTRE) * STEP > WIDTH / 2) onFloor++;
                    }
                }
                assertTrue(onFloor > 0);
                assertTrue(narrow >= 0);
                checkNarrowFloor(state, p, flow, narrow);
                GorgeRouting.release(state, SolveControl.NONE);
            });
        }
    }

    private static void checkNarrowFloor(ErosionState state, ErosionParameters p, FlowRouting flow, int node) {
        var reach = FloorShape.of(state, flow, p).new Reach();
        reach.aim(node);
        double half = state.floorRule.widths().baseWidth(flow.area[node]) * 0.5;
        assertEquals(half, reach.room(true), 1e-6);
        assertEquals(half, reach.room(false), 1e-6);
    }

    @Test void highGroundBeyondTheBankLimitDoesNotQualify() {
        Strip s = new Strip(128, WIDTH, 100, 0, 28, 28);
        s.displace();
        for (int q = 0; q <= 128; q++) {
            for (int d = -2 * WIDTH; d < 0; d += 8) s.land.height()[s.node(q, d)] = 107;
        }
        var result = s.draw(s.c);
        assertEquals(0, result.node().length);
        assertArrayEquals(new GorgeCourses.Refusal[]{new GorgeCourses.Refusal(1, 0, 128, Reason.RELIEF)}, result.refused());
    }

    @Test void threeWidthsIncludingTheFourthBlockVetoEvenBetweenHighRims() {
        Strip s = new Strip(128, 32, 99, 0, 28, 28);
        s.displace();
        for (int i = 0; i <= 128; i++) {
            for (int d = -40; d <= 56; d += 8) if (Math.abs(d) > 24) s.land.height()[s.node(i, d)] = 104;
        }
        assertEquals(3, GorgeFloor.widths(s.land, null, s.node(64, 0), 0, 1, 32));
        var result = s.draw(s.c);
        assertArrayEquals(new GorgeCourses.Refusal[]{new GorgeCourses.Refusal(1, 0, 128, Reason.BROAD)}, result.refused());
        assertEquals(0, result.node().length);
        assertEquals(0, result.moves().length);
        for (int i = 0; i <= 128; i++) s.land.height()[s.node(i, 56)] = Math.nextUp(104f);
        assertTrue(GorgeFloor.widths(s.land, null, s.node(64, 0), 0, 1, 32) < 3);
        assertTrue(s.draw(s.c).work().prepared() > 0);
    }

    @Test void threeWidthsAtGridCrossingsVetoTwelveWidthsOfPlain() {
        Strip s = new Strip(32, 32, 99, 0, 17, 17, 12);
        for (int i = 0; i <= 32; i++) {
            for (int d : new int[]{-48, -36, 36, 48}) s.land.height()[s.node(i, d)] = 104;
        }
        assertEquals(3, GorgeFloor.widths(s.land, null, s.node(16, 0), 0, 1, 32));
        var result = s.draw(s.c);
        assertArrayEquals(new GorgeCourses.Refusal[]{new GorgeCourses.Refusal(1, 0, 32, Reason.BROAD)}, result.refused());
        assertEquals(0, result.moves().length);
        assertEquals(0, result.node().length);
        s.land.height()[s.node(16, 48)] = Math.nextUp(104f);
        assertTrue(GorgeFloor.widths(s.land, null, s.node(16, 0), 0, 1, 32) < 3);
    }

    @Test void oneOpenInletDoesNotSplitRockButAPlainCannotBeBridged() {
        double[] arc = new double[161], widths = Strip.values(161, 32), spans = Strip.values(161, 2);
        Arrays.setAll(arc, i -> i * 8);
        double[] reach = new double[arc.length];
        Reason[] reason = new Reason[arc.length];
        spans[28] = 8;
        reason[28] = Reason.RELIEF;
        Arrays.fill(spans, 64, 97, 3);
        reason[80] = Reason.RELIEF;
        GorgeFloor.select(reason, arc, widths, spans, reach);
        assertNull(reason[28]);
        assertEquals(3, reach[80]);
        assertEquals(Reason.BROAD, reason[80]);
        assertNull(reason[132]);
    }

    @Test void quickMeasuresEnteringBanksButDoesNotCountTheHighPlateauAsFloor() {
        Strip s = new Strip(128, 32, 99, 0, 28, 28);
        var state = s.state();
        int centre = s.node(64, 0), bank = s.node(64, 32);
        var p = ErosionParameters.builder().set("reachHeight", "8").build();
        var land = new Ground(s.grid, state.z, state.flags, s.land.receiver(), state.lakeId, state.lakeLevel, state.z0);
        for (int d = -48; d <= 48; d += 8) if (Math.abs(d) > 24) state.z[s.node(64, d)] = 104;
        var cut = new GorgeCourses.Incision(state, p, new long[]{(long) centre << 32 | Float.floatToRawIntBits(100),
            (long) bank << 32 | Float.floatToRawIntBits(104)});
        state.z[centre] = state.z[bank] = 92;
        assertEquals(3, GorgeFloor.widths(land, cut, centre, 0, 1, 32));
        assertEquals(1, GorgeFloor.widths(land, null, centre, 0, 1, 32));
        cut.before()[1] = (long) bank << 32 | Float.floatToRawIntBits(110);
        assertTrue(GorgeFloor.widths(land, cut, centre, 0, 1, 32) < 3);
        state.z[centre] = 70;
        assertEquals(1, GorgeFloor.widths(land, cut, centre, 0, 1, 32));
    }

    @Test void existingPlainStaysWideInBothSolversAndDuringEpochPlaning() {
        Strip s = new Strip(128, 32, 99, 0, 28, 28);
        var state = s.state();
        var p = ErosionParameters.builder().build();
        state.initSlopeLimits(p);
        var network = new ChannelNetwork.Parameters();
        state.floorRule = new FloorShape.Rule(network, 0, 0);
        var flow = new FlowRouting(s.grid);
        for (int i = 0; i < s.grid.size; i++) {
            if (s.grid.onBorder(i)) flow.receiver[i] = flow.direction[i] = -1;
            else GorgeTrace.direct(s.grid, flow, i, i + 1);
            if (i / s.grid.width == 40) flow.area[i] = 16_000_000;
        }
        var solved = new ErosionSolver.Result();
        solved.state = state;
        solved.routing = flow;
        try (var rows = new RowParallel(1)) {
            flow.buildStack(state, rows);
            switches(true, () -> {
                var rule = state.floorRule;
                try (var pass = GorgeRouting.beforeFloors(state, flow, p, SolveControl.NONE)) {
                    assertNotNull(pass);
                    checkNarrowFloor(state, p, flow, s.node(64, 0));
                }
                for (int i = 1; i < s.grid.width - 1; i++) {
                    for (int d = -48; d <= 48; d += 8) state.z[s.node(i - 20, d)] = 100;
                }
                var reference = ChannelNetwork.extract(state, flow, network, 0, 0);
                assertFalse(reference.streams.isEmpty());
                float[] before = state.z.clone();
                int[] links = flow.receiver.clone();
                assertNull(GorgeRouting.beforeFloors(state, flow, p, SolveControl.NONE));
                assertSame(rule, state.floorRule);
                assertFalse(GorgeRouting.full(solved, p, reference, rows, SolveControl.NONE));
                assertFalse(GorgeRouting.quick(state, flow, p, rows, SolveControl.NONE));
                assertNull(state.gorges);
                assertArrayEquals(before, state.z);
                assertArrayEquals(links, flow.receiver);
            });
        }
    }

    @Test void onlyOneLowStationInTenAndAtMostTwoWidths() {
        double[] arc = new double[10], width = Strip.values(10, 20);
        Arrays.setAll(arc, i -> i * 25);
        Reason[] accepted = new Reason[10];
        accepted[4] = Reason.RELIEF;
        GorgeBands.select(accepted, arc, width);
        assertArrayEquals(new Reason[10], accepted);
        Reason[] tooMany = new Reason[10];
        tooMany[3] = tooMany[6] = Reason.RELIEF;
        GorgeBands.select(tooMany, arc, width);
        assertTrue(Arrays.stream(tooMany).allMatch(java.util.Objects::nonNull));
        Reason[] tooLong = new Reason[10];
        tooLong[4] = Reason.RELIEF;
        for (int i = 5; i < arc.length; i++) arc[i] += 31;
        GorgeBands.select(tooLong, arc, width);
        assertEquals(Reason.RELIEF, tooLong[4]);
        assertTrue(Arrays.stream(tooLong).allMatch(java.util.Objects::nonNull));
    }

    @Test void aGorgeDoesNotInheritAnIslandFromEitherSide() {
        var types = RiverTypes.of(new int[]{0, 20}, new int[]{0, 5, 14},
            new byte[]{RiverTypes.POOL_RIFFLE, (byte) (RiverTypes.POOL_RIFFLE | RiverTypes.GORGE), RiverTypes.BRAIDED},
            new byte[]{-1, -1, -1});
        for (int i = 0; i < 20; i++) assertEquals(i < 4 || i > 14, GorgeTrace.allowsIsland(types, types.pieceAt(i), i));
    }

    @Test void rockBendIncludesTheCornerAtTheTie() {
        double[] x = {0, 8, 16, 24, 32, 40, 48, 56, 64, 72, 80, 88, 96};
        double[] z = {0, 0, 0, 0, 0, 0, 0, 16, 32, 48, 64, 80, 96};
        double[] width = new double[x.length];
        Arrays.fill(width, 24);
        GorgeBends.round(x, z, width, 0, x.length - 1);
        assertEquals(0, z[0]);
        assertEquals(96, z[z.length - 1]);
        assertTrue(z[6] > 0);
        for (int i = 1; i < x.length - 1; i++) {
            assertTrue(Math.abs(ChannelNetwork.menger(x, z, i - 1, i, i + 1)) * 36 <= 1);
        }
    }

    @Test void bothArmsYieldTheFractionMissingAtTheNeck() {
        double[] x = {0, 0, 0, 0, 33, 67.31, 67.31, 67.31, 67.31};
        double[] z = {0, 40, 80, 120, 154, 120, 80, 40, 0};
        double[] before = {-4, -4, -4, -4, 33, 71, 71, 71, 71};
        var river = new Course(1, before, z, x, z, new double[x.length], null, null, null, null, null, null, new Inlet[0]);
        double[] arc = ChannelNetwork.arc(new double[][]{x, z});
        var neck = new GorgeBends.Retreat(river, x, z, arc, 0, x.length - 1);
        neck.separate(2, 6, 0, -67.31, 0, 67.74, 24);
        neck.apply();
        assertTrue(x[2] < 0 && x[6] > 67.31);
        assertEquals(67.74, x[6] - x[2], 1e-8);
        assertEquals(0, x[0]);
        assertEquals(67.31, x[8]);
    }

    @Test void plateauSwingVariesAlongOneContinuousWindow() {
        var river = course(13, WIDTH, TILT, false);
        var rules = new CourseRules(new ChannelNetwork.Parameters(), STEP, new ReadParameters());
        var land = new GorgeLand(rules, new double[][]{river.oldX(), river.oldZ()}, river.width(), river.id());
        for (int i = 0; i <= LAST; i++) {
            land.left[i] = land.freeLeft[i] = land.limit(i, -1);
            land.right[i] = land.freeRight[i] = land.limit(i, 1);
            land.rock[i] = i < LAST / 2 ? 0.3 : 0.6;
            assertTrue(land.left[i] >= 4 * WIDTH && land.left[i] <= 6 * WIDTH);
            assertTrue(land.right[i] >= 4 * WIDTH && land.right[i] <= 6 * WIDTH);
        }
        var start = land.start(river.water());
        double low = Double.POSITIVE_INFINITY, high = 0;
        int crest = -1, waves = 0;
        for (int i = 1; i < LAST; i++) {
            if (start[0][i] <= start[0][i - 1] || start[0][i] < start[0][i + 1]) continue;
            double amp = (start[0][i] - river.oldX()[i]) / WIDTH;
            low = Math.min(low, amp);
            high = Math.max(high, amp);
            if (crest >= 0) {
                double wave = (i - crest) * INTERVAL;
                assertTrue(wave >= 8 * WIDTH - INTERVAL && wave <= 14 * WIDTH + INTERVAL);
                waves++;
            }
            crest = i;
        }
        assertTrue(waves >= 4 && high > low && low >= 0.99 && high <= 1.5);
        assertEquals(1, land.move(river.id(), river.water(), river.x(), river.z(), new PlanformGeometry.MeshBuffer()));
        for (int i : new int[]{0, LAST}) {
            assertEquals(river.oldX()[i], river.x()[i]);
            assertEquals(river.oldZ()[i], river.z()[i]);
        }
        double arc = ChannelNetwork.arc(new double[][]{river.x(), river.z()})[LAST];
        assertTrue(arc > LENGTH);
        System.out.printf(Locale.ROOT, "Bedrock window %.1f / %d, ratio %.3f%n", arc, LENGTH, arc / LENGTH);
    }

    @Test void thresholds() {
        try (var rows = new RowParallel(1)) {
            Ground plateau = ground(DEPTH);
            unchanged(plateau, course(1, 15, TILT, false), Reason.WIDTH, rows);
            unchanged(plateau, course(2, WIDTH, 0.02, false), Reason.SLOPE, rows);
            unchanged(ground(7), course(3, WIDTH, TILT, false), Reason.RELIEF, rows);
        }
    }

    private static void unchanged(Ground land, Course c, Reason why, RowParallel rows) {
        var result = GorgeCourses.plan(land, new Course[]{c}, rows);
        assertEquals(0, result.node().length);
        assertEquals(0, result.moves().length);
        assertEquals(0, result.joins().length);
        assertArrayEquals(new GorgeCourses.Refusal[]{new GorgeCourses.Refusal(c.id(), 0, LAST, why)}, result.refused());
    }

    @Test void narrowNeckGivesBackOnlyItsOwnBend() {
        try (var rows = new RowParallel(1)) {
            Ground land = ground(DEPTH);
            Course c = course(1, WIDTH, TILT, true);
            Result r = GorgeCourses.plan(land, new Course[]{c}, rows);
            assertArrayEquals(new GorgeCourses.Refusal[]{
                new GorgeCourses.Refusal(1, TURNS[1], TURNS[2], Reason.NECK)
            }, r.refused());
            assertEquals(2, r.moves().length);
            assertEquals(TURNS[1], r.moves()[0].last());
            assertEquals(TURNS[2], r.moves()[1].first());
            assertEquals(2, r.joins().length);
            drain(apply(land, r));
            returnedSill(land, c, r, rows);
        }
    }

    private static void returnedSill(Ground land, Course c, Result r, RowParallel rows) {
        int sill = INLETS[1].node();
        float[] rock = new float[GRID.size];
        byte[] active = new byte[GRID.size];
        Arrays.fill(rock, 1);
        Arrays.fill(active, (byte) 1);
        var state = new ErosionState(GRID, land.height(), active, rock, rock, 62);
        var p = ErosionParameters.builder().set("steps", "1").set("upliftSteps", "0").set("maxIncision", "72").build();
        state.initSlopeLimits(p);
        state.flags[sill] = NodeFlags.LAKE_OUTLET;
        state.minElevation = new SparseColumn(GRID.size, Float.NEGATIVE_INFINITY);
        state.minElevation.set(sill, 94);
        state.gorges = new GorgeTrace(state, r, java.util.List.of(c));
        assertFalse(state.gorges.sill(sill));
        assertEquals(-1, state.gorges.index(sill));
        assertEquals(100, state.z[sill]);
        state.z[sill - 1] = 99;
        var flow = new FlowRouting(GRID);
        GorgeTrace.direct(GRID, flow, sill, sill - 1);
        flow.area[sill] = 1_000_000;
        flow.stack[0] = sill;
        flow.chunkStart[1] = flow.chunkCount = flow.stackSize = 1;
        float ordinary = (float) StreamPowerIncision.projected(state, flow, p).applyAsDouble(sill);
        assertEquals(99.18, ordinary, 0.01);
        StreamPowerIncision.apply(state, flow, p, new StreamPowerIncision.Report(), rows);
        assertEquals(ordinary, state.z[sill]);
    }

    @Test void plateau() throws IOException {
        String picture = System.getenv("RTF_GORGE_PICTURE");
        main(picture == null ? new String[0] : new String[]{picture});
    }

    public static void main(String[] args) throws IOException {
        Ground land = ground(DEPTH);
        Course c = course(1, WIDTH, TILT, false);
        Course second = course(2, WIDTH, TILT, false);
        try (var one = new RowParallel(1); var eight = new RowParallel(8)) {
            Result r = GorgeCourses.plan(land, new Course[]{c, second}, one);
            assertEquals(1, r.moves().length, () -> Arrays.toString(r.refused()));
            assertTrue(r.refused().length > 0);
            for (var refusal : r.refused()) {
                assertEquals(second.id(), refusal.river());
                assertEquals(Reason.OVERLAP, refusal.reason());
            }
            same(r, GorgeCourses.plan(land, new Course[]{second, c}, eight));
            Ground after = apply(land, r);
            drain(after);
            endsAndWalls(c, land, after, r);
            joinsAndLake(land, after, r);
            if (args.length > 0) picture(Path.of(args[0]), land, after, r);
            price(land, new Course[]{c}, one);
        }
    }

    private static void same(Result a, Result b) {
        assertArrayEquals(a.node(), b.node());
        assertArrayEquals(a.receiver(), b.receiver());
        assertArrayEquals(a.kind(), b.kind());
        assertArrayEquals(a.height(), b.height());
        assertArrayEquals(a.joins(), b.joins());
        assertArrayEquals(a.refused(), b.refused());
        assertEquals(a.work(), b.work());
        assertEquals(a.moves().length, b.moves().length);
        for (int i = 0; i < a.moves().length; i++) {
            var x = a.moves()[i];
            var y = b.moves()[i];
            assertEquals(x.river(), y.river());
            assertEquals(x.first(), y.first());
            assertEquals(x.last(), y.last());
            assertArrayEquals(x.x(), y.x());
            assertArrayEquals(x.z(), y.z());
            assertArrayEquals(x.centres(), y.centres());
        }
    }

    private static Ground apply(Ground land, Result r) {
        float[] h = land.height().clone();
        int[] flow = land.receiver().clone();
        boolean[] done = new boolean[GRID.size];
        int fills = 0, cuts = 0, floors = 0;
        for (int i = 0; i < r.node().length; i++) {
            int k = r.node()[i];
            assertFalse(done[k]);
            done[k] = true;
            assertFalse(NodeFlags.fixed(land.flags()[k]));
            h[k] = r.height()[i];
            flow[k] = r.receiver()[i];
            switch (r.kind()[i]) {
                case GorgeCourses.FILLED -> { assertTrue(h[k] > land.height()[k]); fills++; }
                case GorgeCourses.CUT -> { if (h[k] < land.height()[k]) cuts++; }
                case GorgeCourses.FLOOR -> floors++;
                default -> fail("Unclassified node " + k);
            }
        }
        assertTrue(fills > 0 && cuts > 0 && floors > 0);
        return new Ground(GRID, h, land.flags(), flow, land.lakeId(), land.lakeLevel());
    }

    private static void drain(Ground land) {
        byte[] seen = new byte[GRID.size];
        for (int i = 0; i < seen.length; i++) {
            int k = i;
            while (k >= 0 && seen[k] == 0) {
                seen[k] = 1;
                int next = land.receiver()[k];
                if (next < 0) assertEquals(GRID.height - 1, k / GRID.width);
                else {
                    int dx = Math.abs(next % GRID.width - k % GRID.width), dz = Math.abs(next / GRID.width - k / GRID.width);
                    assertEquals(1, Math.max(dx, dz));
                    if (land.level(next) > land.level(k)) fail("Rise at " + k + " to " + next);
                }
                k = next;
            }
            if (k >= 0) assertEquals(2, seen[k], "Drainage loop");
            for (k = i; k >= 0 && seen[k] == 1; k = land.receiver()[k]) seen[k] = 2;
        }
    }

    private static void endsAndWalls(Course c, Ground before, Ground after, Result r) {
        var move = r.moves()[0];
        assertEquals(0, move.first());
        assertEquals(LAST, move.last());
        int[] nodes = move.centres();
        assertEquals(at(0, 0), nodes[0]);
        assertEquals(at(0, LAST), nodes[nodes.length - 1]);
        for (int i = 1; i < nodes.length; i++) assertEquals(nodes[i], after.receiver()[nodes[i - 1]]);
        for (int i : new int[]{0, LAST}) {
            assertEquals(c.oldX()[i], move.x()[i]);
            assertEquals(c.oldZ()[i], move.z()[i]);
            assertEquals(before.height()[at(0, i)], after.height()[at(0, i)]);
        }
        for (int i : new int[]{3 * WIDTH / INTERVAL, LAST - 3 * WIDTH / INTERVAL}) {
            assertEquals(c.x()[i], move.x()[i], 1e-8);
            assertEquals(c.z()[i], move.z()[i], 1e-8);
        }
        int checked = 0;
        double low = Double.POSITIVE_INFINITY, high = Double.NEGATIVE_INFINITY;
        for (int i = 0; i < r.node().length; i++) {
            int k = r.node()[i], x = k % GRID.width - CENTRE;
            if (Math.abs(x) != 5 || r.kind()[i] != GorgeCourses.FILLED) continue;
            int station = (k / GRID.width * STEP - BEGIN) / INTERVAL;
            if (station < 3 * WIDTH / INTERVAL || station > LAST - 3 * WIDTH / INTERVAL) continue;
            int rim = k + Integer.signum(x);
            // The old rim ends where a new wall or tributary cuts across it.
            if (after.height()[rim] != before.height()[rim]) continue;
            double height = after.height()[k];
            assertTrue(height <= before.height()[rim] + 1e-4, "Above plateau at " + k);
            assertTrue(Math.abs(after.height()[rim] - height) <= 1, "Rim step at " + k);
            low = Math.min(low, height - water(k / GRID.width * STEP));
            high = Math.max(high, height - water(k / GRID.width * STEP));
            checked++;
        }
        assertTrue(checked > 100 && high - low > 0.25);
        int crest = at(480, 84);
        assertEquals(water(BEGIN + 84 * INTERVAL) + FREEBOARD, after.height()[crest], 0.1);
        assertEquals(DEPTH, before.height()[crest] - after.height()[crest] + FREEBOARD, 1.5);
        double outside = after.height()[crest + 4] - after.height()[crest + 3];
        double inside = after.height()[crest - 4] - after.height()[crest - 3];
        assertTrue(outside > inside && inside > 0, "The outside wall rises faster");
        int oldBed = at(0, 40);
        assertEquals(DEPTH, after.height()[oldBed] - before.height()[oldBed] + FREEBOARD, 1);
    }

    private static void joinsAndLake(Ground before, Ground after, Result r) {
        int outlet = INLETS[1].node(), spill = outlet + 1;
        assertEquals(3, r.joins().length);
        assertEquals(outlet, after.receiver()[spill]);
        assertEquals(water(outlet / GRID.width * STEP) + 6, after.level(spill), 1e-5);
        assertEquals(after.level(spill), after.height()[outlet]);
        for (int i = 0; i < GRID.size; i++) {
            if (before.lakeId().get(i) < 0) continue;
            assertEquals(before.height()[i], after.height()[i]);
            assertEquals(before.receiver()[i], after.receiver()[i]);
            for (int delta : GRID.offset) {
                int j = i + delta;
                if (j != outlet && before.lakeId().get(j) < 0) assertTrue(after.height()[j] >= after.level(i));
            }
        }
        int[] main = r.moves()[0].centres();
        for (int i = 0; i < INLETS.length; i++) {
            var join = r.joins()[i];
            assertEquals(INLETS[i].node(), join.from());
            assertTrue(Arrays.stream(main).anyMatch(k -> k == join.mouth()));
            assertNotEquals(at(0, INLETS[i].station()), join.mouth());
            assertEquals(before.height()[join.from()], after.height()[join.from()]);
            double grade = Double.NaN;
            int length = 0;
            for (int k = join.from(); k != join.mouth(); ) {
                assertTrue(k >= 0);
                int j = after.receiver()[k];
                double distance = STEP * Math.hypot(k % GRID.width - j % GRID.width, k / GRID.width - j / GRID.width);
                double fall = (after.height()[k] - after.height()[j]) / distance;
                assertTrue(fall > 0);
                if (length++ > 0) assertEquals(grade, fall, 2e-6);
                grade = fall;
                k = j;
            }
            assertTrue(length > 1);
        }
    }

    private static void price(Ground land, Course[] course, RowParallel rows) {
        var cpu = ManagementFactory.getThreadMXBean();
        long[] ns = new long[10];
        Result r = null;
        for (int i = -10; i < ns.length; i++) {
            long start = cpu.getCurrentThreadCpuTime();
            r = GorgeCourses.plan(land, course, rows);
            long elapsed = cpu.getCurrentThreadCpuTime() - start;
            if (i >= 0) ns[i] = elapsed;
        }
        Arrays.sort(ns);
        var work = r.work();
        var m = r.moves()[0];
        double arc = 0;
        for (int i = 1; i < m.x().length; i++) arc += Math.hypot(m.x()[i] - m.x()[i - 1], m.z()[i] - m.z()[i - 1]);
        System.out.printf(Locale.ROOT, "Gorge %d x %d blocks, spacing %d, median CPU %.3f ms, nodes %d, probes %d, "
            + "heap pops %d, sorts %d, peak %d B, retained %d B, records %d, arc %.1f, sinuosity %.3f%n",
            WIDTH, LENGTH, STEP, (ns[4] + ns[5]) / 2e6, work.nodes(), work.probes(), work.pops(), work.sorts(),
            work.peakBytes(), work.retainedBytes(), r.node().length, arc, arc / LENGTH);
    }

    private static final int VIEW = 1500, X0 = CENTRE * STEP - VIEW / 2, Z0 = BEGIN + (LENGTH - VIEW) / 2;

    private static void picture(Path path, Ground before, Ground after, Result r) throws IOException {
        var image = new BufferedImage(VIEW * 2 + 12, VIEW, BufferedImage.TYPE_INT_RGB);
        for (int half = 0; half < 2; half++) {
            Ground land = half == 0 ? before : after;
            int shift = half * (VIEW + 12);
            for (int j = 0; j < VIEW; j++) {
                for (int i = 0; i < VIEW; i++) {
                    int x = X0 + i, z = Z0 + j;
                    double dx = (height(land, x + 4, z) - height(land, x - 4, z)) / 8;
                    double dz = (height(land, x, z + 4) - height(land, x, z - 4)) / 8;
                    double slope = Math.sqrt(dx * dx + dz * dz);
                    double sun = (0.68 + 0.55 * dx + 0.48 * dz) / Math.sqrt(1 + slope * slope);
                    double light = 0.34 + Math.max(0, sun);
                    double rock = Math.min(1, slope * 2);
                    int rgb = channel(light * (182 - 11 * rock)) << 16 | channel(light * (193 - 45 * rock)) << 8
                        | channel(light * (151 - 26 * rock));
                    if (land.lakeId().get(land.nearest(x, z)) >= 0) rgb = 0x227699;
                    image.setRGB(i + shift, j, rgb);
                }
            }
            if (half == 0) {
                for (int z = Z0; z < Z0 + VIEW; z++) water(image, shift, CENTRE * STEP, z, WIDTH / 2);
            } else {
                var m = r.moves()[0];
                for (int i = 1; i < m.x().length; i++) {
                    stroke(image, shift, m.x()[i - 1], m.z()[i - 1], m.x()[i], m.z()[i], WIDTH / 2);
                }
            }
            for (int i = 0; i < INLETS.length; i++) {
                int end = half == 0 ? at(0, INLETS[i].station()) : r.joins()[i].mouth();
                for (int k = INLETS[i].node(); k != end; ) {
                    int j = land.receiver()[k];
                    stroke(image, shift, k % GRID.width * STEP, k / GRID.width * STEP,
                        j % GRID.width * STEP, j / GRID.width * STEP, 3);
                    k = j;
                }
            }
        }
        assertTrue(ImageIO.write(image, "png", path.toFile()));
    }

    private static int channel(double value) { return (int) Math.clamp(value, 0, 255); }

    private static double height(Ground land, int x, int z) {
        int i = x / STEP + z / STEP * GRID.width;
        double u = (x % STEP) / (double) STEP, v = (z % STEP) / (double) STEP;
        return (1 - v) * ((1 - u) * land.level(i) + u * land.level(i + 1))
            + v * ((1 - u) * land.level(i + GRID.width) + u * land.level(i + GRID.width + 1));
    }

    private static void stroke(BufferedImage image, int shift, double x, double z, double a, double b, int radius) {
        int steps = (int) Math.ceil(Math.hypot(a - x, b - z));
        for (int j = 0; j < steps; j++) {
            water(image, shift, (int) Math.round(x + (a - x) * j / steps), (int) Math.round(z + (b - z) * j / steps), radius);
        }
    }

    private static void water(BufferedImage image, int shift, int x, int z, int radius) {
        for (int j = Math.max(0, z - Z0 - radius); j <= Math.min(VIEW - 1, z - Z0 + radius); j++) {
            for (int i = Math.max(0, x - X0 - radius); i <= Math.min(VIEW - 1, x - X0 + radius); i++) {
                int dx = i + X0 - x, dz = j + Z0 - z;
                if (dx * dx + dz * dz <= radius * radius) image.setRGB(shift + i, j, 0x155e83);
            }
        }
    }
}
