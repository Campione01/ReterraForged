package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.hydrology.rill.RillPlan;

import static org.junit.jupiter.api.Assertions.*;

class SmallLakeTest {
    private static StoredForm lake(int[] rect, GateFixtures.Drawn... streams) {
        var flat = GateFixtures.flatForm(0, rect, 77, 95);
        var h = flat.header;
        var read = h.read.copy();
        read.lakeEnds = read.riverTable = true;
        read.lakeStrip = 2;
        var v = GateFixtures.drawnVectors(flat, streams);
        var table = RiverTable.neutral(v, read.freeboard);
        var header = new StoredForm.Header(StoredForm.VERSION, h.originX, h.originZ, h.spacing, h.width, h.height, h.seaLevel, read);
        return new StoredForm(header, flat.tiles, v.withTable(table));
    }

    @Test void oneBasinAcrossAnIndentedShoreAndPatchBoundaries() {
        var form = lake(new int[]{40, 40, 52, 52});
        var tile = form.tiles[0];
        int node = (40 + StoredForm.APRON_LO) * StoredForm.EDGE + 46 + StoredForm.APRON_LO;
        tile.flags[node] = StoredForm.OWNED;
        tile.lake[node] = 0;
        tile.zFinal[node] = (short) (98 / StoredForm.Z_QUANTUM);
        var out = new BlockSample();
        try (var r = new FluvialReader(form)) {
            int area = 0, original = 0, straight = 0, north = -1;
            int[] west = new int[111], prior = new int[111];
            java.util.Arrays.fill(west, 95);
            java.util.Arrays.fill(prior, 95);
            for (int x = 313; x <= 423; x++) {
                int first = -1, a = 95, b = 95;
                for (int z = 313; z <= 423; z++) {
                    if (r.latticeLakeAt(x, z) >= 0) original++;
                    r.sampleForPlacement(x, z, 104, out);
                    int k = z - 313;
                    if (out.landform != BlockSample.LAKE) {
                        west[k] = prior[k] = 95;
                        continue;
                    }
                    if (first == -1) first = z;
                    area++;
                    assertEquals(95, out.water);
                    int c = (int) Math.floor(out.bed);
                    assertTrue(b - Math.max(a, c) < 2, x + "," + z);
                    assertTrue(prior[k] - Math.max(west[k], c) < 2, x + "," + z);
                    west[k] = prior[k];
                    prior[k] = c;
                    a = b;
                    b = c;
                }
                if (first < 0) continue;
                straight = first == north ? straight + 1 : 1;
                assertTrue(straight <= 12);
                north = first;
            }
            assertTrue(original > 9000);
            assertEquals(original, area, 0.02 * original);
        }
    }

    @Test void aShortOutletCrossesTheShoreAndTheRoundCapOnOneStoneStep() {
        var trunk = new GateFixtures.Drawn().at(416, 400, 94, 20).to(512, 400, 94, 22, 8);
        var spill = new GateFixtures.Drawn().at(400, 400, 95, 2.34).at(408, 400, 95, 3)
            .at(408.8, 400, 94, 3).at(416, 400, 94, 3);
        var form = lake(new int[]{40, 40, 50, 60}, trunk, spill);
        var v = form.vectors;
        v.receiving[1] = 0;
        v.end[1] = ChannelVectors.END_JOIN;
        v.table.reach[v.table.start[1]] = ColumnClass.PLACE_ROCK;
        var out = new BlockSample();
        try (var reader = new FluvialReader(form)) {
            for (int z = 398; z <= 401; z++) {
                int fall = 0, previous = 95;
                boolean stone = false;
                for (int x = 394; x <= 420; x++) {
                    reader.sampleForPlacement(x, z, 92, out);
                    assertTrue(Double.isFinite(out.water));
                    int y = (int) Math.floor(out.water);
                    if (y != previous) {
                        assertEquals(previous - 1, y);
                        assertTrue(stone);
                        fall++;
                    }
                    stone = ColumnClass.sill(out.columnClass);
                    if (stone) assertTrue(out.water - out.bed >= 1 && out.water - out.bed <= 2);
                    previous = y;
                }
                assertEquals(1, fall);
            }
        }
    }

    @Test void theDivideIsThreeBlocksThickAndTheDryBackOfTheShoreHasNoPit() {
        var river = new GateFixtures.Drawn().at(411, 330, 94, 20).to(411, 470, 94, 20, 8);
        var form = lake(new int[]{40, 40, 50, 60}, river);
        try (var reader = new FluvialReader(form)) {
            var out = new BlockSample();
            for (int z = 360; z <= 440; z++) {
                int last = -1;
                for (int x = 390; x <= 405; x++) {
                    reader.sampleForPlacement(x, z, 92, out);
                    if (out.landform == BlockSample.LAKE) last = x;
                    else if (Double.isFinite(out.water)) {
                        assertTrue(last >= 390 && x - last >= 4);
                        break;
                    } else if (last >= 0 && x - last <= 3) assertTrue(out.height >= 96);
                }
            }
            for (int x = 344; x <= 374; x++) {
                int last = -1;
                for (int z = 326; z >= 310; z--) {
                    reader.sampleForPlacement(x, z, 87, out);
                    if (out.landform == BlockSample.LAKE) last = z;
                    else if (last >= 0 && last - z <= 6) assertTrue(out.height >= 94);
                }
                assertTrue(last >= 318 && last < 326);
            }
        }
    }

    @Test void theFullModesRecoveredWaterSharesTheShelfAndKeepsItsPlane() {
        var form = lake(new int[]{40, 40, 50, 60});
        var rows = new java.util.ArrayList<LakeShoreRefinement.WetColumn>();
        for (int x = 401; x <= 405; x++) for (int z = 385; z <= 415; z++) {
            rows.add(new LakeShoreRefinement.WetColumn(x, z, 89, 77, 95, 0));
        }
        var refined = form.withAdaptiveFacts(new LakeShoreRefinement(rows), java.util.List.of());
        try (var r = new FluvialReader(refined)) {
            var out = new BlockSample();
            r.sample(403, 400, 89, out);
            assertEquals(77, out.bed);
            r.sampleForPlacement(403, 400, 89, out);
            assertEquals(95, out.water);
            assertTrue(out.bed >= 87 && out.bed <= 94);
            r.sampleForPlacement(409, 400, 87, out);
            assertTrue(Double.isNaN(out.water));
            assertTrue(out.height >= 94);
        }
    }

    @Test void aNarrowOutletOnDeepWaterHasARoundedToe() {
        var stream = new GateFixtures.Drawn().at(400, 400, 95, 4).to(480, 440, 95, 4, 8);
        var form = lake(new int[]{40, 40, 60, 60}, stream);
        form.vectors.table.reach[0] = ColumnClass.PLACE_ROCK;
        try (var r = new FluvialReader(form)) {
            var out = new BlockSample();
            for (int z = 390; z <= 410; z++) {
                double previous = Double.NaN;
                for (int x = 390; x <= 410; x++) {
                    r.sampleForPlacement(x, z, 100, out);
                    assertEquals(95, out.water);
                    if (x > 390) assertTrue(Math.abs(previous - out.bed) <= 1.00001);
                    previous = out.bed;
                }
            }
        }
    }

    @Test void separationFollowsTheNotchesRatherThanTheStraightStation() {
        var stream = new GateFixtures.Drawn().at(392, 400, 95, 24).at(405.5, 400, 95, 24)
            .at(406.1, 400, 92.2, 24).to(480, 400, 92.2, 24, 8);
        var form = lake(new int[]{40, 40, 51, 60}, stream);
        var table = form.vectors.table;
        table.types.type()[0] = RiverTypes.STEP_POOL;
        RiverSteps.finish(form);
        try (var r = new FluvialReader(form)) {
            var out = new BlockSample();
            int earliest = 410;
            for (int z = 390; z <= 410; z++) {
                int shore = -1;
                for (int x = 388; x <= 410; x++) {
                    r.sampleForPlacement(x, z, 100, out);
                    if (out.landform == BlockSample.LAKE) shore = x;
                    if (out.water < 95) {
                        assertTrue(shore >= 388 && x - shore >= 4);
                        earliest = Math.min(earliest, x);
                        break;
                    }
                }
            }
            assertTrue(earliest <= 403);
        }
    }

    @Test void theMovingShoreKeepsTheSurveyedRillAndItsWetExit() throws java.io.IOException {
        var form = lake(new int[]{40, 40, 50, 60});
        try (var r = new FluvialReader(form)) {
            var out = new BlockSample();
            for (int z = 395; z <= 410; z++) {
                int row = z;
                var plan = RillPlan.readOrdered(5, true, true,
                    i -> new RillPlan.Column(401 + i, row, 94 + i / 2, 95 + i / 2));
                r.sampleForPlacement(400, row, 104, out, false, plan);
                assertEquals(95, out.water);
                assertEquals(BlockSample.LAKE, out.landform);
                r.sampleForPlacement(401, row, 104, out, false, plan);
                assertTrue(Double.isNaN(out.water));
                assertEquals(95, out.rillAt(plan, 401, row).waterY());
            }
        }
    }
}
