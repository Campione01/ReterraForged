package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.List;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.hydrology.rill.RillPlan;

import static org.junit.jupiter.api.Assertions.*;

class LakeSurveyTest {
    private static final float LEVEL = 147.8837f;
    private static final int NODES = 64, SHORE = 32;

    @FunctionalInterface private interface Surface { double at(int i, int j); }

    private static StoredForm land(int step, LakeOutlineTest.Mask lake, Surface surface) {
        var read = GateFixtures.flatForm(0, null, 0, 0).header.read.copy();
        read.lakeEnds = read.sameLakeInletBed = read.softWaters = read.riverTable = true;
        read.forProducer(StoredForm.CURRENT_PRODUCER);
        var h = new StoredForm.Header(StoredForm.VERSION, 0, 0, step, NODES, NODES, 64, read);
        int n = NODES * NODES, count = 0;
        var flags = new byte[n];
        var ids = new short[n];
        var height = new float[n];
        for (int p = 0; p < n; p++) {
            int i = p % NODES - SHORE, j = p / NODES - SHORE;
            height[p] = (float) surface.at(i, j);
            flags[p] = StoredForm.OWNED;
            if (lake.lake(i, j)) {
                flags[p] |= StoredForm.LAKE;
                ids[p] = 1;
                count++;
            }
        }
        var tiles = StoredForm.buildTiles(h, new float[n], height, flags, ids, new byte[n]);
        int cells = (NODES - 1) * step / ChannelVectors.INDEX_CELL + 2;
        var v = ChannelVectors.of(new int[]{0}, new float[0], new float[0], new float[0], new float[0], new float[0],
            new int[0], new int[0], new byte[0], new float[]{LEVEL}, new int[]{count}, 0, 0, cells, cells, new int[cells * cells + 1], new int[0]);
        return new StoredForm(h, tiles, v.withTable(RiverTable.neutral(v, 1)));
    }

    @Test void aCrackInHighGroundCannotLeadAFourNodeLakeUpTheGully() {
        // Quick 14382 / 184. The sixteen surveyed heights around the crack, with just the four lake nodes in this square.
        double[][] survey = {
            {190.25, 189.875, 185.3125, 182.3125},
            {183.5, 159.0625, 175.8125, 193.5625},
            {156.25, 185.5625, 146.625, 153.5},
            {148.1875, 129.75, 129.375, 139.8125}
        };
        var form = land(12, (i, j) -> j == 1 && i == 1 || j == 2 && i >= 0 && i <= 2,
            (i, j) -> i < -1 || i > 2 || j < -1 || j > 2 ? LEVEL + 20 : survey[j + 1][i + 1]);
        int x = SHORE * 12 + 6, z = SHORE * 12 + 4;
        var brook = RillPlan.of(List.of(new RillPlan.Column(x, z - 3, 146, 147)));
        try (var r = new FluvialReader(form)) {
            var scratch = new BlockSample();
            for (var other : new RillPlan[]{null, brook}) {
                var line = LakeOutline.at(r, null, x, z, other, scratch);
                assertTrue(line.out >= 0 && line.out < LakeOutline.most(r));
                assertEquals(other != null, line.guarded);
                checkWater(r, x, z, 144, 154, other, false);
                checkWater(r, x + 6, z + 8, 146, 146, other, true);
            }
        }
    }

    private static void checkWater(FluvialReader r, int x, int z, double base, double filtered, RillPlan rills, boolean wet) {
        var tile = new BlockSample();
        FilterMark.read(r, x, z, base, tile);
        var word = FilterMark.divide(r, x, z, base, rills, tile);
        r.sampleForPlacement(x, z, filtered, tile, false, rills, word);
        var point = new BlockSample();
        r.sampleForPlacement(x, z, filtered, point, false, rills, (px, pz, level) -> FilterMark.Divide.on(base, level));
        assertEquals(tile.water, point.water);
        assertEquals(tile.landform, point.landform);
        assertEquals(wet, Double.isFinite(tile.water), "lake over ground at " + filtered + " with mark " + word + " at " + x + " / " + z);
        if (wet) assertEquals(LEVEL, tile.water);
        else assertNotEquals(FilterMark.Divide.WET, word);
    }

    @Test void aLowArmAtTheFootOfACliffKeepsItsWholeWidth() {
        var form = land(12, (i, j) -> j < 0, (i, j) -> LEVEL + (j < 0 ? -5 : i == 0 || i == 1 ? 0.5 : 20));
        try (var r = new FluvialReader(form)) {
            int foot = SHORE * 12;
            for (int x = foot; x <= foot + 12; x++) {
                for (int z = foot; z <= foot + 6; z++) checkWater(r, x, z, 143, 150, null, true);
            }
        }
    }

    @Test void aSteepSurveyChangesTheReachByLessThanTwoBlocksPerStepEvenAcrossTheGuard() {
        for (int step : new int[]{8, 12, 16, 32}) {
            var form = land(step, (i, j) -> j < 0, (i, j) -> LEVEL + (j < 0 ? -4 : i <= 0 ? 0.5 : 80));
            int edge = SHORE * step, z = edge + step;
            var brook = RillPlan.of(List.of(new RillPlan.Column(edge + 8 + step / 2, z, 146, 147)));
            try (var r = new FluvialReader(form)) {
                var sample = new BlockSample();
                double last = LakeOutline.most(r);
                for (int x = edge - step; x <= edge + 2 * step; x++) {
                    double open = LakeOutline.at(r, null, x, z, null, sample).wide;
                    var line = LakeOutline.at(r, null, x, z, brook, sample);
                    assertEquals(open, line.wide);
                    assertTrue(Math.abs(last - open) < 2, step + " spacing at " + x + " from " + last + " to " + open);
                    last = open;
                }
                assertEquals(0, last, "the survey stands eighty blocks above the lake");
            }
        }
    }
}
