package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** The bed of a river that ends in a lake of a new landmass and the floor before it, read through placement as the game does. */
class LakeInflowTest {
    private static final float LEVEL = LakeOutlineTest.LEVEL;
    private static final int SHORE = LakeOutlineTest.SHORE;
    /** The river comes along this column and ends on the last row of the lake's nodes. A second lake may begin with the row at its head. */
    private static final int X = 600, END = 564, HEAD = 804;

    private static StoredForm land(LakeOutlineTest.Mask mask, double deep, double depth, GateFixtures.Drawn river) {
        var form = LakeOutlineTest.land(mask, deep, 3, 0, 0, river);
        java.util.Arrays.fill(form.vectors.depth, (float) depth);
        form.vectors.end[0] = ChannelVectors.END_LAKE;
        return form;
    }

    /** A river from the land. It falls within one block of water, too steeply for a fan. */
    private static GateFixtures.Drawn inflow(int width) {
        return new GateFixtures.Drawn().at(X, 800, LEVEL + 0.5, width).to(X, END, LEVEL, width, 12);
    }

    @Test void surveyingTheLakeFloorDoesNotDependOnAnEarlierRiver() {
        var form = land((i, j) -> j < SHORE, 14, 3, inflow(64));
        try (var r = new FluvialReader(form);
             var other = new FluvialReader(land((i, j) -> j < SHORE, 14, 6, inflow(32)))) {
            var point = new BlockSample();
            r.sample(X, END - 6, LEVEL - 14, point);
            assertEquals(LEVEL, point.water);
            double floor = point.height;
            r.sample(X, 600, LEVEL - 14, point);
            r.sample(X, END - 6, LEVEL - 14, point);
            assertEquals(floor, point.height);
            other.sampleForPlacement(X, END - 6, LEVEL - 14, point);
            r.sample(X, END - 6, LEVEL - 14, point);
            assertEquals(floor, point.height);
            r.sampleForPlacement(X, END - 6, LEVEL - 14, point);
            assertTrue(point.height > floor);
        }
    }

    /** Whole blocks of water over the bed, -1 on dry ground. The land beside a lake falls to its floor within one step of the lattice. */
    private static int depth(FluvialReader r, int x, int z, double deep, BlockSample point) {
        double land = Math.min(Math.clamp((z - END) / 12.0, 0, 1), Math.clamp((HEAD - z) / 12.0, 0, 1));
        r.sampleForPlacement(x, z, LEVEL - deep + land * (deep + 3), point);
        if (!Double.isFinite(point.water)) return -1;
        assertEquals(Math.floor(LEVEL), Math.floor(point.water), x + " / " + z);
        return (int) (Math.floor(point.water) - Math.floor(point.height));
    }

    /** The depths along the river's own line, from {@code from} blocks before its end to {@code to} blocks beyond it, without a wall. */
    private static int[] along(FluvialReader r, int from, int to, double deep) {
        var point = new BlockSample();
        int[] depth = new int[from + to + 1];
        var line = new StringBuilder();
        for (int i = 0; i < depth.length; i++) {
            depth[i] = depth(r, X, END + from - i, deep, point);
            line.append(' ').append(depth[i]);
        }
        for (int i = 1; i < depth.length; i++) {
            assertTrue(depth[i] >= 1, "no water " + (i - from) + " blocks past the end:" + line);
            assertTrue(Math.abs(depth[i] - depth[i - 1]) <= 2, "a wall " + (i - from) + " blocks past the end:" + line);
        }
        return depth;
    }

    @Test void aDeepRiverKeepsItsBedAndItsChannelDiesOutInAShallowLake() {
        for (int width : new int[]{12, 20, 40}) {
            try (var r = new FluvialReader(land((i, j) -> j < SHORE, 2, 6, inflow(width)))) {
                int[] depth = along(r, 2 * width, 70, 2);
                for (int before = 0; before <= 10; before++) {
                    assertTrue(depth[2 * width - before] >= 5, width + " wide, " + depth[2 * width - before] + " deep " + before + " blocks before the end");
                }
                int half = depth[2 * width + 5 * width / 8];
                assertTrue(half >= 3 && half <= 5, width + " wide, half-way out " + half);
                for (int past = 5 * width / 4; past <= 70; past++) assertTrue(depth[2 * width + past] <= 4, width + " wide, " + past + " past the end");
            }
        }
    }

    @Test void aBrookThatEndsAtTheSamePlaceLaysNoBarAcrossTheChannelOfARiver() {
        // As on Shelf at -62400 / 15008, in either order of the two.
        for (boolean first : new boolean[]{false, true}) {
            var brook = new GateFixtures.Drawn().at(X - 100, 700, LEVEL + 0.5, 6).to(X, END, LEVEL, 6, 12);
            var form = first ? LakeOutlineTest.land((i, j) -> j < SHORE, 5, 3, 0, 0, brook, inflow(38)) : LakeOutlineTest.land((i, j) -> j < SHORE, 5, 3, 0, 0, inflow(38), brook);
            for (int s = 0; s < 2; s++) {
                form.vectors.end[s] = ChannelVectors.END_LAKE;
                java.util.Arrays.fill(form.vectors.depth, form.vectors.start[s], form.vectors.start[s + 1], (s == 0) == first ? 1.5F : 7);
            }
            try (var r = new FluvialReader(form)) {
                int[] depth = along(r, 0, 30, 5);
                for (int past = 0; past <= 8; past++) assertTrue(depth[past] >= 5, depth[past] + " deep " + past + " blocks past the end");
            }
        }
    }

    @Test void theFloorSlidesDownFromTheRiverIntoADeepLake() {
        for (int width : new int[]{6, 20, 40}) {
            try (var r = new FluvialReader(land((i, j) -> j < SHORE, 14, 3, inflow(width)))) {
                int[] depth = along(r, 2 * width, 40, 14);
                for (int before = 0; before <= 2 * width; before++) {
                    int d = depth[2 * width - before];
                    assertTrue(d >= 2 && d <= 5, width + " wide, " + d + " deep " + before + " blocks before the end");
                }
                assertTrue(depth[2 * width + 36] >= 11, "still " + depth[2 * width + 36] + " deep");
            }
        }
    }

    @Test void aLinkOfTwoLakesOnOneLevelHasNoWallAtEitherEnd() {
        var river = new GateFixtures.Drawn().at(X, HEAD, LEVEL, 30).to(X, END, LEVEL, 30, 12);
        try (var r = new FluvialReader(land((i, j) -> j < SHORE || j >= HEAD / 12, 4, 10, river))) {
            assertTrue(LakeEnds.drowned(r, 0));
            int[] depth = along(r, HEAD - END + 60, 60, 4);
            for (int z : new int[]{END + 3, HEAD - 3}) assertTrue(depth[HEAD + 60 - z] >= 8, depth[HEAD + 60 - z] + " deep at " + z);
            assertTrue(depth[0] <= 6 && depth[depth.length - 1] <= 6);
        }
    }

    @Test void aRiverThatEndsWhereALinkBeginsRunsOnAcrossTheShallowHeadOfTheLink() {
        // As on Shelf at -3360 / -15424, where the lake is a narrow tip and the river comes from the side.
        var link = new GateFixtures.Drawn().at(X, HEAD, LEVEL, 12).to(X, END, LEVEL, 12, 12);
        var river = new GateFixtures.Drawn().at(X - 150, HEAD + 30, LEVEL + 0.5, 26).to(X, HEAD, LEVEL, 26, 12);
        var form = LakeOutlineTest.land((i, j) -> j < SHORE || j >= HEAD / 12 && i >= X / 12, 3, 3, 0, 0, link, river);
        for (int s = 0; s < 2; s++) {
            form.vectors.end[s] = ChannelVectors.END_LAKE;
            java.util.Arrays.fill(form.vectors.depth, form.vectors.start[s], form.vectors.start[s + 1], s == 0 ? 2 : 7);
        }
        try (var r = new FluvialReader(form)) {
            assertTrue(LakeEnds.drowned(r, 0));
            var point = new BlockSample();
            var line = new StringBuilder();
            int last = 0, deepest = 0;
            for (int z = HEAD + 8; z >= HEAD - 40; z--) {
                int d = depth(r, X, z, 3, point);
                line.append(' ').append(d);
                assertTrue(d >= 1 && (last == 0 || Math.abs(d - last) <= 2), "a wall at " + z + ":" + line);
                last = d;
                deepest = Math.max(deepest, d);
            }
            assertTrue(deepest >= 6 && last <= 3, line.toString());
        }
    }

    @Test void theReliefOfTheFloorHasNoStraightBorderBeforeARiver() {
        try (var r = new FluvialReader(land((i, j) -> j < SHORE, 5, 5, inflow(40)))) {
            var point = new BlockSample();
            int longest = 0, where = 0;
            for (int past = 6; past <= 44; past++) {
                int run = 0;
                for (int x = X - 30; x <= X + 30; x++) {
                    run = depth(r, x, END - past, 5, point) == depth(r, x, END - past - 1, 5, point) ? 0 : run + 1;
                    if (run > longest) {
                        longest = run;
                        where = past;
                    }
                }
            }
            assertTrue(longest <= 15, "a straight step of " + longest + " blocks, " + where + " past the end");
        }
    }
}
