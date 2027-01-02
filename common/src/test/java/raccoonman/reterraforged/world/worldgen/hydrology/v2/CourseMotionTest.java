package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.List;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.CourseLine.*;

class CourseMotionTest {
    @Test void sixThousandMouthsTakeOneEntryEachEvenAcrossNegativeCellBoundaries() {
        int count = 6_000;
        var mouths = new CourseMouthIndex(count);
        for (int i = 0; i < count; i++) mouths.add(i * 2048 - 1, -1);
        assertEquals(count, mouths.size());
        assertTrue(CourseMouthIndex.bytes(count) < 350_000);
        double reach = DeltaMouths.FARTHEST + 12;
        assertTrue(mouths.covers(-reach, -1, 12));
        assertFalse(mouths.covers(-1 - reach, -1, 12));
        assertTrue(mouths.covers((count - 1) * 2048 - 1, reach - 2, 12));
        assertFalse(mouths.covers(-reach, -reach, 12));
    }

    @Test
    @org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable(named = "RTF_BENDS_PNG", matches = ".+")
    void pictureOfTheThreeValleys() throws java.io.IOException {
        String path = System.getenv("RTF_BENDS_PNG");
        CourseBendsPicture.main(new String[] {path});
        assertTrue(java.nio.file.Files.size(java.nio.file.Path.of(path)) > 0);
    }

    @Test void independentBanksKeepTheEndsAndTheDepthOfAnOpenReach() {
        var valley = new CourseValley(800, 16, 1);
        var data = valley.rules;
        var rows = straight(201, 4, 16);
        var held = new BitSet();
        held.set(100);
        var river = new RiverCourses.River(rows, 200, held, 42, -1, -1);
        // The ground opens on the right alone, above and below the held station.
        float[] left = new float[201], right = new float[201];
        Arrays.fill(left, 16);
        Arrays.fill(right, 16);
        Arrays.fill(right, 90, 111, 64);
        int[] index = new int[201];
        Arrays.setAll(index, i -> i);
        var trace = new CourseMotion.Trace(new CourseLog(), new int[0], List.of(), null, left, right);
        var drawn = new Drawn[] {new Drawn(rows, index, new Census(), trace)};
        var joins = new CourseJoins(List.of(river), drawn, data, valley, (k, r, from) -> true,
            new int[CourseJoins.Refusal.values().length], SolveControl.NONE);
        try (var workers = new RowParallel(1)) {
            CourseBanks.finish(List.of(river), drawn, joins, data, valley, workers, bytes -> {});
        }
        for (int q : new int[] {0, 100, 200}) {
            assertEquals(16, rows[WIDTH][q]);
            assertEquals(0, rows[Z][q]);
        }
        assertTrue(rows[WIDTH][94] > 16.5 && rows[WIDTH][106] > 16.5);
        double wider = 0;
        for (int q = 0; q <= 200; q++) {
            // The left bank has no reason to go out. It only pays its part of what the right one wins, and the mean width stays.
            double left0 = rows[Z][q] - 0.5 * rows[WIDTH][q];
            assertTrue(left0 >= -8 - 1e-9 && left0 < -7.6, left0 + " at " + q);
            wider += rows[WIDTH][q] - 16;
            assertEquals(2, rows[WATER][q] - rows[BED][q], 1e-9);
        }
        assertEquals(0, wider / 201, 0.01 * 16);
        assertEquals(-1, new ChannelNetwork.Stream().forkStation);
    }

    private static CourseLand room(CourseRules rules, double[][] rows, double free) {
        var land = new CourseLand(rules, rows, ChannelNetwork.normals(rows), rows[BASE_WIDTH], new BitSet(), null, 0, 0);
        Arrays.fill(land.freeLeft, free);
        Arrays.fill(land.freeRight, free);
        Arrays.fill(land.rock, 1);
        return land;
    }

    @Test void openGroundBeyondTheFloorCarriesTheFullSpeedOfASmallRiver() {
        double[][] rows = straight(101, 2, 7);
        var land = room(rules(), rows, 21);
        Arrays.fill(land.left, 6);
        Arrays.fill(land.right, 9);
        assertEquals(1, land.activity(50, 0.012), 1e-12);
        assertEquals(0, land.activity(50, 0.015));
        var moving = new PlanformStream(land, 0, 42, rows, new PlanformGeometry.MeshBuffer());
        assertTrue(moving.prepare());
        assertEquals(6.4, moving.meshAt(50));
        Arrays.fill(land.freeRight, 0);
        Arrays.fill(land.freeLeft, 0);
        assertFalse(new PlanformStream(land, 0, 42, rows, new PlanformGeometry.MeshBuffer()).prepare());
    }

    @Test void aBrookWindsOnItsOwnInSoftGentleGroundAndStaysStraightInRock() {
        for (int width : new int[] {3, 4}) {
            var soft = new CourseValley(1200, width, 2);
            for (var brook : soft.draw(2, true)) {
                assertTrue(way(brook.rows()) > 1.3, width + " wide: " + way(brook.rows()));
                var turns = new ArrayList<Double>();
                double[][] rows = brook.rows();
                double[] arc = ChannelNetwork.arc(rows);
                for (int i = 1; i < arc.length; i++) {
                    if ((rows[Z][i - 1] - rows[Z][0]) * (rows[Z][i] - rows[Z][0]) < 0) turns.add(arc[i]);
                }
                double[] runs = new double[turns.size() - 1];
                Arrays.setAll(runs, i -> turns.get(i + 1) - turns.get(i));
                double mean = Arrays.stream(runs).average().orElseThrow();
                double spread = Math.sqrt(Arrays.stream(runs).map(run -> (run - mean) * (run - mean)).average().orElseThrow());
                assertTrue(spread > 0.25 * mean, "Bends of one length: " + spread + " of " + mean);
            }
            var hard = new CourseValley(1200, width, 2);
            Arrays.fill(hard.rules.valley.rock(), 0.25F);
            for (var brook : hard.draw(2, true)) assertTrue(way(brook.rows()) < 1.12, width + " wide in rock: " + way(brook.rows()));
        }
    }

    private static double way(double[][] rows) {
        int last = rows[X].length - 1;
        return ChannelNetwork.arc(rows)[last] / Math.hypot(rows[X][last] - rows[X][0], rows[Z][last] - rows[Z][0]);
    }

    @Test void aCornerOneWidthBeforeTheMouthUsesTheLongerUpstreamShoulder() {
        var rows = straight(41, 2, 8);
        var held = new BitSet();
        held.set(0);
        held.set(40);
        var fair = new CourseFairing(rows, ChannelNetwork.arc(rows), held);
        for (int i = 0; i <= 40; i++) fair.start(i, rows[X][i], i == 36 ? 7 : 0, i == 36);
        fair.fit();
        assertEquals(0, fair.z[0]);
        assertEquals(0, fair.z[40]);
        assertEquals(3.6, fair.z[36], 1e-9);
        assertTrue(fair.z[28] < 0);
        assertTrue(Math.abs(fair.z[28]) > Math.abs(fair.z[39]));
    }

    @Test void aRiverSlidesAlongTheWallAndTurnsAway() {
        var valley = new CourseValley(800, 16, 1);
        var rows = straight(201, 4, 16);
        var land = room(valley.rules, rows, 20);
        land.leftWall.set(30, 90);
        double[] offset = new double[rows[X].length];
        Arrays.fill(offset, -10);
        new CourseSteering(land, ChannelNetwork.arc(rows), 42).shape(offset);
        assertEquals(-20, offset[30]);
        assertEquals(-20, offset[38]);
        assertTrue(Arrays.stream(offset, 46, 60).max().orElseThrow() > 0);
        assertEquals(1, valley.rules.cut(6));
        assertEquals(2, valley.rules.cut(16));
        assertEquals(3, valley.rules.cut(40));
    }

    @Test void aSteepCleftKeepsTheJointTurnsInsideThreeBlocks() {
        var rows = straight(201, 2, 6);
        var land = room(rules(), rows, 3);
        land.steep.set(1, 200);
        double[] offset = new double[201];
        new CourseSteering(land, ChannelNetwork.arc(rows), 42).shape(offset);
        double low = Arrays.stream(offset).min().orElseThrow(), high = Arrays.stream(offset).max().orElseThrow();
        assertTrue(low < -0.9 && high > 0.9 && low >= -3 && high <= 3);
    }

    @Test void thePlugSlowsOnlyTheTwoAbandonedEnds() {
        var plugs = new CoursePlugs();
        plugs.leave(horseshoe(16));
        assertTrue(plugs.softness(-8, 16) < 0.05 && plugs.softness(8, 16) < 0.05);
        assertEquals(1, plugs.softness(0, 90));
    }

    @Test void oppositeTributariesCancelBeforeTheRoomIsApplied() {
        var valley = new CourseValley(800, 16, 1);
        double[][] rows = straight(101, 8, 16);
        double[] arc = ChannelNetwork.arc(rows);
        int[] index = new int[101];
        Arrays.setAll(index, i -> i);
        double[] previous = null;
        for (int sign : new int[] {-1, 1}) {
            var approach = new CourseApproach();
            for (int side : new int[] {sign, -sign}) {
                var branch = straight(3, 8, 8);
                Arrays.fill(branch[X], 400);
                branch[Z] = new double[] {side * 80, side * 40, 0};
                approach.tributaries.add(new RiverCourses.River(branch, 2, new BitSet(), 42, 0, 50, 0, false));
            }
            var offset = new double[101];
            approach.deflect(room(valley.rules, rows, 2), index, arc, offset);
            assertEquals(0, offset[48]);
            if (previous != null) assertArrayEquals(previous, offset);
            previous = offset;
        }
    }

    @Test void returningTheSwingRestoresItsBankRoomAndLeavesTheUpstreamReachAlone() {
        double[][] rows = straight(33, 4, 16);
        var land = room(rules(), rows, 12);
        var trial = new CourseMotion.TrialRoom(land, ChannelNetwork.arc(rows));
        int a = 8, b = 24;
        double[][] moved = straight(b - a + 1, 4, 16);
        int[] v = new int[moved[X].length];
        Arrays.setAll(v, i -> a + i);
        var window = new CourseMotion.Window(a, b, moved, v);
        moved[Z][1] = 6;
        trial.narrow(window, 1);
        assertEquals(12, land.freeRight[a - 2]);
        assertEquals(12, land.freeRight[a]);
        assertEquals(0, land.freeRight[a + 1]);
        assertEquals(0, land.freeRight[a + 5]);
        moved[Z][3] = 10;
        trial.narrow(window, 3);
        trial.restore(a, a + 5);
        assertEquals(12, land.freeRight[a + 3]);
        assertEquals(2, land.freeRight[a + 6]);
        trial.restore(a + 5, b);
        assertArrayEquals(land.freeLeft, land.freeRight);
    }

    @Test void theTrunkGivesWayBeforeTheTributaryAndBesideAFan() {
        var rows = straight(101, 8, 16);
        var valley = new CourseValley(800, 16, 1);
        var land = room(valley.rules, rows, 80);
        var branch = straight(3, 8, 8);
        branch[Z] = new double[] {-80, -40, 0};
        var approach = new CourseApproach();
        approach.tributaries.add(new RiverCourses.River(branch, 2, new BitSet(), 42, 0, 50, 0, false));
        double[] arc = ChannelNetwork.arc(rows), offset = new double[101];
        int[] index = new int[101];
        Arrays.setAll(index, i -> i);
        approach.limit(land, index, arc, rows[WIDTH]);
        approach.deflect(land, index, arc, offset);
        assertTrue(offset[48] >= 5 && offset[48] <= 15);
        assertEquals(40, land.join[50]);
        var base = valley.rules.valley;
        int above = valley.rivers.getFirst().nodes()[50] - 5 * base.lattice().width;
        var terrain = new CourseTerrain(base.floor(), base.lattice(), base.originX(), base.originZ(), base.rock(), base.rain(),
            List.of(new RiverFans.Fan(above, 0, 1, 90, 4)));
        var rules = new CourseRules(valley.rules.network, 8, new ReadParameters(), terrain);
        Arrays.fill(offset, 0);
        new CourseApproach().deflect(room(rules, rows, 80), index, arc, offset);
        assertTrue(offset[50] > 0 && offset[50] <= 2.5 * 16);
        assertTrue(terrain.besideFan(400, offset[50], 16));
    }

    @Test void theEndsSiltUpAtTheLevelOfTheCrescentBelowItsLowestEdge() {
        var ground = new Ground() {
            @Override public double height(double x, double z) { return z > 70 ? 74 : 76; }
            @Override public Refusal refusal(double x, double z) { return z < -8 ? Refusal.LAKE : null; }
            @Override public boolean terrace(double x, double z, double bankTop) { return false; }
        };
        var pools = new CourseOxbows(rules(), ground, null);
        pools.add(new double[] {-100, 100}, new double[] {0, 0}, new double[] {16, 16}, false);
        var cut = horseshoe(16);
        cut.iteration = 408;
        assertFalse(pools.free(0, 16, 16, 0.15));
        pools.loop(cut, new double[] {16, 16});
        assertEquals(1, pools.channels().size());
        var lake = pools.channels().getFirst();
        assertEquals(Planform.OXBOW, lake.kind);
        assertEquals(0.15, lake.age);
        assertEquals(0.5, lake.fill);
        assertEquals(73, lake.level);
        double crown = Arrays.stream(lake.width).max().orElseThrow();
        assertEquals(0.45, crown / 16, 1e-9);
        assertTrue(lake.length >= 6 * crown);
        for (int i = 0; i < lake.width.length; i++) {
            assertTrue(lake.z[i] - rules().halfWidth(lake.width[i]) >= 8 + 4);
            assertTrue(lake.depth[i] >= 1);
        }
        assertTrue(lake.width[0] < 0.1 && lake.width[lake.width.length - 1] < 0.1);
        assertEquals(1, pools(lake).size());
        var older = new CourseOxbows(rules(), ground, null);
        var small = horseshoe(6);
        small.iteration = 350;
        older.loop(small, new double[] {6, 6});
        assertEquals(1, older.channels().size());
        assertHollow(older.channels().getFirst());
    }

    /** First and last point of every stretch of open water. */
    private static List<int[]> pools(Planform.Relict lake) {
        var pools = new java.util.ArrayList<int[]>();
        for (int i = 0; i < lake.width.length; i++) {
            if (lake.width[i] < LoopSilt.OPEN) continue;
            int from = i;
            while (i + 1 < lake.width.length && lake.width[i + 1] >= LoopSilt.OPEN) i++;
            pools.add(new int[] {from, i});
        }
        return pools;
    }

    @Test void aYoungLoopIsOpenAndSandClosesTheEndsAndTheStraightStretchOfAnOldOne() {
        var valley = new CourseValley(800, 16, 1);
        var found = new Planform.Relict[2];
        double upper = 0, lower = 0;
        for (int k = 0; k < 40; k++) {
            boolean old = k > 0;
            var pools = new CourseOxbows(valley.rules, valley, null);
            var cut = new Planform.Cutoff();
            cut.width = 16;
            // Two bends with a straight stretch between them.
            cut.loopX = new double[] {-8, -60, -110, -128, -110, -60, 0, 60, 110, 128, 110, 60, 8};
            cut.loopZ = new double[] {0, 20, 45, 80, 115, 125, 126, 125, 115, 80, 45, 20, 0};
            for (int i = 0; i < cut.loopX.length; i++) cut.loopX[i] += 37 * k;
            cut.loopT = new double[cut.loopX.length];
            Arrays.setAll(cut.loopT, i -> i / (cut.loopX.length - 1.0));
            cut.iteration = old ? 365 : 476;
            pools.loop(cut, new double[] {16, 16});
            var lake = pools.channels().getFirst();
            assertEquals(Planform.OXBOW, lake.kind);
            var open = pools(lake);
            assertEquals(1, open.size(), "The water stays one piece");
            var arc = ChannelNetwork.arc(new double[][] {lake.x, lake.z});
            int n = arc.length - 1;
            if (old) {
                upper += arc[open.getFirst()[0]];
                lower += arc[n] - arc[open.getFirst()[1]];
            } else assertTrue(arc[open.getFirst()[1]] - arc[open.getFirst()[0]] > 0.9 * arc[n]);
            if (k < 2) found[k] = lake;
        }
        assertTrue(upper > 1.1 * lower, upper + " / " + lower);
        assertTrue(upper / 39 > 16 && upper / 39 < 64, "upper end " + upper / 39);

        var young = found[0];
        var old = found[1];
        int middle = young.x.length / 2, bend = young.x.length / 4;
        assertTrue(young.width[middle] > 0.9 * young.width[bend]);
        double pool = 0;
        for (int i = bend / 2; i < middle; i++) pool = Math.max(pool, old.width[i]);
        assertTrue(old.width[middle] < 0.7 * pool, old.width[middle] + " beside " + pool);
        // Within the bed that was tested for the loop of this age, the pool of a bend lies at the outer bank.
        double tested = 16 * (0.55 - 0.20 * old.fill), aside = 0;
        for (int i = 0; i < old.x.length; i++) {
            double gap = Double.POSITIVE_INFINITY;
            for (int j = 1; j < young.x.length; j++) {
                gap = Math.min(gap, ShoreCurve.distance(old.x[i] - 37, old.z[i], young.x[j - 1], young.z[j - 1], young.x[j], young.z[j]));
            }
            aside = Math.max(aside, gap);
            assertTrue(gap + 0.5 * old.width[i] <= 0.5 * tested + 0.2, "At " + i + ": " + gap + " and " + old.width[i]);
        }
        assertTrue(aside > 0.25, "aside " + aside);
    }

    @Test void anOldLoopNeverStandsBelowTheSea() {
        for (double sea : new double[] {73.4, 74}) {
            var ground = new Ground() {
                @Override public double height(double x, double z) { return 74; }
                @Override public Refusal refusal(double x, double z) { return null; }
                @Override public boolean terrace(double x, double z, double bankTop) { return false; }
                @Override public double seaLevel() { return sea; }
            };
            var pools = new CourseOxbows(rules(), ground, null);
            var cut = horseshoe(16);
            cut.iteration = 408;
            pools.loop(cut, new double[] {16, 16});
            var loop = pools.channels().getFirst();
            if (sea < 74) {
                assertEquals(Planform.OXBOW, loop.kind);
                assertEquals(sea, loop.level);
            } else assertHollow(loop);
        }
    }

    private static void assertHollow(Planform.Relict r) {
        assertEquals(Planform.WETLAND, r.kind);
        for (double d : r.depth) assertEquals(0, d);
    }

    @Test void shortAndPinchedLoopsLeaveOnlyWetGround() {
        var valley = new CourseValley(800, 16, 1);
        var pools = new CourseOxbows(valley.rules, valley, null);
        var shortLoop = horseshoe(16);
        shortLoop.iteration = 480;
        for (int i = 0; i < shortLoop.loopX.length; i++) {
            shortLoop.loopX[i] *= 0.2;
            shortLoop.loopZ[i] *= 0.2;
        }
        pools.loop(shortLoop, new double[] {16, 16});
        var shortBed = pools.channels().getFirst();
        assertTrue(shortBed.length < 6 * 8.8);
        assertHollow(shortBed);

        var narrow = new CourseOxbows(valley.rules, valley, null);
        var pinch = horseshoe(16);
        pinch.iteration = 480;
        pinch.loopX[0] = -4;
        pinch.loopX[pinch.loopX.length - 1] = 4;
        narrow.loop(pinch, new double[] {16, 16});
        var longBed = narrow.channels().getFirst();
        assertTrue(longBed.length > 6 * 8.8);
        assertHollow(longBed);
    }

    @Test void onlyTheLongerOfTwoNearbyCutoffsKeepsOpenWater() {
        var valley = new CourseValley(800, 16, 1);
        var pools = new CourseOxbows(valley.rules, valley, null);
        pools.add(new double[] {-300, 300}, new double[] {0, 0}, new double[] {16, 16}, false);
        var longer = horseshoe(16);
        longer.iteration = 408;
        var shorter = horseshoe(16);
        shorter.iteration = 480;
        shorter.index = 1;
        for (int i = 0; i < shorter.loopX.length; i++) {
            shorter.loopX[i] += 108;
            shorter.loopZ[i] *= 0.85;
        }
        pools.loops(List.of(shorter, longer), k -> new double[] {16, 16});
        assertEquals(2, pools.channels().size());
        var hollow = pools.channels().getFirst();
        var lake = pools.channels().getLast();
        assertHollow(hollow);
        assertEquals(1, hollow.cutoff);
        assertTrue(lake.length > hollow.length);
        assertEquals(Planform.OXBOW, lake.kind);
        assertEquals(0, lake.cutoff);
    }

    @Test void theColumnExactlyOneRadiusFromTheStoredCrownIsDryRim() {
        var floor = new Ground() {
            @Override public double height(double x, double z) { return x == 0 && z == 93 ? 98 : 100; }
            @Override public Refusal refusal(double x, double z) { return null; }
            @Override public boolean terrace(double x, double z, double top) { return false; }
        };
        var pools = new CourseOxbows(rules(), floor, null);
        var cut = horseshoe(20);
        cut.iteration = 444;
        cut.loopX[0] = -14;
        cut.loopX[10] = 14;
        cut.loopZ[5] = 92; // The rounded crown lies at (0, 88).
        pools.loop(cut, new double[] {20, 20});
        assertEquals(1, pools.channels().size());
        var lake = pools.channels().getFirst();
        int crown = lake.x.length / 2;
        assertEquals(0, lake.x[crown], 1e-9);
        assertEquals(88, lake.z[crown], 1e-9);
        assertEquals(10, lake.width[crown], 1e-9);
        for (var piece : pools.channels()) assertEquals(97, piece.level);
    }

    @Test void simultaneousLoopsClaimWaterInGeometryOrder() {
        var valley = new CourseValley(800, 16, 1);
        for (int west : new int[] {0, 1}) {
            var pools = new CourseOxbows(valley.rules, valley, null);
            var cuts = new java.util.ArrayList<Planform.Cutoff>();
            for (int k = 0; k < 2; k++) {
                int dx = k == west ? 0 : 1;
                pools.add(new double[] {-100 + dx, 100 + dx}, new double[] {0, 0}, new double[] {16, 16}, false);
                var cut = horseshoe(16);
                cut.stream = k;
                cut.iteration = 408;
                for (int i = 0; i < cut.loopX.length; i++) cut.loopX[i] += dx;
                cuts.add(cut);
            }
            pools.loops(cuts, k -> new double[] {16, 16});
            assertEquals(1, pools.channels().size());
            for (var part : pools.channels()) assertEquals(west, part.stream);
        }
    }

    @Test void clearLoopSamplesDoNotVisitDistantRiverBands() {
        var rows = straight(450_000 / 4 + 1, 4, 16);
        var line = new RiverCourses.River(rows, rows[X].length - 1, new BitSet(), 42, -1, -1);
        var valley = new CourseValley(800, 16, 1);
        var joined = new CourseNeighbours(List.of(line), valley.rules, true);
        var pools = new CourseOxbows(valley.rules, valley, joined);
        pools.add(rows[X], rows[Z], rows[WIDTH], false);
        for (int loop = 0; loop < 100; loop++) for (int sample = 0; sample < 100; sample++) {
            double x = loop * 4_500 + sample;
            assertFalse(joined.anyWater(x, 128, 13, (river, segment) -> true));
            assertTrue(pools.free(x, 128, 16, 0));
        }
        assertFalse(pools.free(449_996, 8, 16, 0));
    }

    @Test void theGrantIncludesAllThreeCellRowsOfTheWideRiverAndBothPrefixes() {
        var main = straight(1025, 8, 96);
        Arrays.fill(main[Z], 168);
        var brook = straight(2, 8, 6);
        var rivers = List.of(new RiverCourses.River(main, 1024, new BitSet(), 42, -1, -1),
            new RiverCourses.River(brook, 1, new BitSet(), 7, -1, -1));
        var grants = new java.util.ArrayList<Long>();
        new CourseNeighbours(rivers, rules(), true, grants::add);
        // Each group of eight wide bands spans 21 slots on each of three rows. The brook fits in one cell.
        int entries = 128 * 21 * 3 + 1;
        int prefix = 130 * 5 + 1;
        long minimum = 5 * AdaptiveLeaves.arrayBytes(8L * 1027) + AdaptiveLeaves.arrayBytes(4L * 1027)
            + 2 * AdaptiveLeaves.arrayBytes(4L * prefix) + AdaptiveLeaves.arrayBytes(4L * entries);
        assertTrue(grants.getLast() >= minimum, grants.toString());
    }

    @Test void aLaneReusesTheSameFiveBuffersForAllRemeshes() {
        var rows = straight(10_000, 8, 10);
        var land = room(rules(), rows, 64);
        Arrays.fill(land.left, 64);
        Arrays.fill(land.right, 64);
        var buffer = new PlanformGeometry.MeshBuffer();
        var stream = new PlanformStream(land, 0, 42, rows, buffer);
        assertTrue(stream.prepare());
        var line = stream.mesh(0, 9_999, 10);
        assertEquals(10_000, line.m);
        line.hold[123] = true;
        stream.remesh(line);
        double[] x = buffer.x, z = buffer.z, t = buffer.t;
        int[] v = buffer.v;
        boolean[] held = buffer.hold;
        int count = stream.iterations / stream.p.searchEvery;
        assertEquals(120, count);
        for (int i = 1; i < count; i++) stream.remesh(line);
        assertSame(x, buffer.x);
        assertSame(z, buffer.z);
        assertSame(t, buffer.t);
        assertSame(v, buffer.v);
        assertSame(held, buffer.hold);
        assertEquals(10_000, line.m);
        assertTrue(line.hold[123]);
        assertArrayEquals(rows[X], Arrays.copyOf(line.x, line.m));
    }

    private static Planform.Cutoff horseshoe(double width) {
        var cut = new Planform.Cutoff();
        cut.width = width;
        cut.loopX = new double[] {-6, -8, -30, -40, -30, 0, 30, 40, 30, 8, 6};
        cut.loopZ = new double[] {0, 20, 32, 55, 80, 90, 80, 55, 32, 20, 0};
        cut.loopT = new double[cut.loopX.length];
        Arrays.setAll(cut.loopT, i -> i / (cut.loopX.length - 1.0));
        return cut;
    }

    @Test void theSameRiversOnOneFourAndEightWorkers() {
        var valley = new CourseValley(2400, 16, 8);
        var first = valley.draw(1, true);
        int swept = 0;
        for (var line : first) {
            swept += line.trace().swept().length;
            var rows = line.rows();
            for (int i = 1; i < rows[X].length; i++) {
                assertTrue(rows[WATER][i] <= rows[WATER][i - 1]);
                assertTrue(rows[PARAM][i] > rows[PARAM][i - 1]);
                assertEquals(2, rows[WATER][i] - rows[BED][i], 1e-9);
            }
        }
        assertTrue(swept > 0);
        for (int threads : new int[] {4, 8, 1}) {
            var again = valley.draw(threads, true);
            for (int k = 0; k < first.length; k++) {
                assertArrayEquals(first[k].trace().swept(), again[k].trace().swept());
                assertArrayEquals(first[k].index(), again[k].index());
                for (int r = 0; r < 7; r++) assertArrayEquals(first[k].rows()[r], again[k].rows()[r]);
            }
        }
    }

    @Test void priceOfOneHundredKilometres() {
        var clock = java.lang.management.ManagementFactory.getThreadMXBean();
        var report = new StringBuilder("RTF_BENDS CPU ms/100km");
        for (int width : new int[] {6, 16, 40}) {
            var valley = new CourseValley(100_000, width, 1);
            long[] measured = new long[10];
            for (int i = -10; i < measured.length; i++) {
                long start = clock.getCurrentThreadCpuTime();
                var line = valley.draw(1, true)[0];
                valley.channels(line);
                long elapsed = clock.getCurrentThreadCpuTime() - start;
                if (i >= 0) measured[i] = elapsed;
                assertEquals(100_000, line.rows()[X][line.rows()[X].length - 1]);
            }
            Arrays.sort(measured);
            report.append(" W").append(width).append('=').append((measured[4] + measured[5]) / 2_000_000.0);
        }
        System.out.println(report);
    }

    @Test void theApproachUsesTheWidthOfTheReceiver() {
        assertEquals(24, CourseApproach.length(6));
        assertEquals(80, CourseApproach.length(16));
        assertEquals(144, CourseApproach.length(24));
        assertEquals(200, CourseApproach.length(40));
    }

    static CourseRules rules() {
        var network = new ChannelNetwork.Parameters();
        network.c4Hydraulics = true;
        return new CourseRules(network, 8, new ReadParameters());
    }

    static double[][] straight(int n, double step, double width) {
        double[][] rows = new double[7][n];
        for (int i = 0; i < n; i++) {
            rows[X][i] = i * step;
            rows[WATER][i] = 80 - 0.0005 * i * step;
            rows[BED][i] = rows[WATER][i] - 2;
            rows[WIDTH][i] = rows[BASE_WIDTH][i] = width;
            rows[PARAM][i] = i;
        }
        return rows;
    }

    @Test void theFloorRunsEvenlyBetweenNodesWithNorthOnTheLeft() {
        var lattice = new Lattice(33, 65, 8);
        var flow = new FlowRouting(lattice);
        int middle = lattice.size / 2;
        int[] nodes = {middle - 1, middle, middle + 1};
        float[] rock = new float[lattice.size], base = new float[lattice.size];
        Arrays.fill(rock, 1);
        Arrays.fill(base, 0, middle - lattice.width / 2, 20);
        Arrays.fill(flow.receiver, -1);
        for (int node : nodes) {
            flow.receiver[node] = node + 1;
            flow.area[node] = 3_600_000;
        }
        var rules = rules();
        var floor = new FloorShape(lattice, base, rock, flow, new FloorShape.Rule(rules.network, 0, 0), ErosionParameters.builder().build());
        var rows = straight(5, 4, 18);
        var land = new CourseLand(rules, rows, ChannelNetwork.normals(rows), rows[BASE_WIDTH], new BitSet(), lattice, 0, 0);
        land.survey(floor, nodes, rock, new double[] {0, 0.5, 1, 1.5, 2});
        var reach = floor.new Reach();
        for (int i = 0; i < nodes.length; i++) {
            reach.aim(nodes[i]);
            assertEquals(reach.room(true), land.floor(2 * i, 0, -1));
            assertEquals(reach.room(false), land.floor(2 * i, 0, 1));
            assertTrue(land.left[2 * i] < land.right[2 * i]);
        }
        assertEquals(0.5 * (land.left[0] + land.left[2]), land.left[1], 1e-9);
        assertEquals(0.5 * (land.right[2] + land.right[4]), land.right[3], 1e-9);
    }

    @Test void contactBeforeTheFarArmDistanceIsACrossing() {
        var start = straight(6, 1, 6);
        var arms = new CourseArms(rules(), start, ChannelNetwork.arc(start));
        double[][] turn = straight(6, 1, 6);
        turn[X] = new double[] {0, 2, 2, 1, 1, 1};
        turn[Z] = new double[] {0, 0, 2, 1, 0, -2};
        var contact = arms.place(0, 5, turn, ChannelNetwork.arc(turn));
        assertNotNull(contact);
        assertTrue(contact.crossing());
        assertEquals(0, contact.other());
        assertTrue(PlanformGeometry.segmentsMeet(0, 0, 2, 0, 1, 0, 3, 0));
        assertFalse(PlanformGeometry.segmentsMeet(0, 0, 2, 0, 3, 0, 4, 0));

        double[][] splice = straight(3, 1, 6);
        splice[X] = new double[] {1, 0.5, 3};
        assertTrue(arms.place(1, 3, splice, ChannelNetwork.arc(splice)).crossing());
        splice[X][1] = 2;
        assertNull(arms.place(1, 3, splice, ChannelNetwork.arc(splice)));
        double[][] downstream = straight(3, 1, 6);
        downstream[X] = new double[] {3, 4, 5};
        assertNull(arms.place(3, 5, downstream, ChannelNetwork.arc(downstream)));
    }

    @Test void oneCrossingGivesBackOnlyItsOwnWindow() {
        double[][] start = straight(31, 10, 6);
        var arms = new CourseArms(rules(), start, ChannelNetwork.arc(start));
        double[][] first = straight(11, 10, 6), last = straight(11, 10, 6);
        first[Z][5] = 10;
        last[Z][5] = -12;
        for (int q = 0; q <= 10; q++) last[X][q] += 200;
        assertNull(arms.place(new CourseMotion.Window(0, 10, first, null), ChannelNetwork.arc(first)));
        double[][] crossed = straight(6, 20, 6);
        crossed[X] = new double[] {100, 120, 170, 120, 170, 200};
        crossed[Z] = new double[] {0, -30, 30, 30, -30, 0};
        var refusal = arms.place(new CourseMotion.Window(10, 20, crossed, null), ChannelNetwork.arc(crossed));
        assertNotNull(refusal);
        assertTrue(refusal.crossing());
        assertNull(arms.place(new CourseMotion.Window(20, 30, last, null), ChannelNetwork.arc(last)));
        assertEquals(2, arms.accepted.size());
        double[][] out = CourseMotion.assemble(start, arms.accepted);
        assertEquals(10, out[Z][5]);
        for (int i = 10; i <= 20; i++) assertEquals(start[Z][i], out[Z][i]);
        assertEquals(-12, out[Z][25]);
    }

    @Test void depthFollowsTheCourseWhileTheValleyTurnsBack() {
        var d = straight(13, 5, 10);
        for (int i = 0; i < d[X].length; i++) d[BED][i] -= i * 0.1;
        var l = new PlanformGeometry.Line();
        l.ensure(5);
        l.m = 5;
        l.b = 12;
        l.x = new double[] {0, 30, 15, 40, 60};
        l.z = new double[] {0, 10, 20, 30, 0};
        l.v = new int[] {0, 6, 3, 8, 12};
        double level = d[WATER][0];
        for (int i = 0; i < l.m; i++) {
            l.lv[i] = level = Math.min(level, d[WATER][l.v[i]]);
            l.t[i] = 3 * i;
            l.wv[i] = 10;
        }
        var out = CourseMotion.rounded(l, d, d, List.of()).rows();
        for (int i = 1; i < out[0].length; i++) {
            assertTrue(out[WATER][i] <= out[WATER][i - 1]);
            assertTrue(out[PARAM][i] > out[PARAM][i - 1]);
            assertEquals(2 + 0.1 * out[PARAM][i], out[WATER][i] - out[BED][i], 1e-9);
        }
    }
}
