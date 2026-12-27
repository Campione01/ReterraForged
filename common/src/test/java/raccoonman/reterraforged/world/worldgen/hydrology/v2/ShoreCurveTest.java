package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

class ShoreCurveTest {
    @Test
    void aRaisedBenchKeepsTheCrossingOnTheOriginalDrySlope() {
        crossing(StoredForm.FLOODPLAIN, 161.36407f, 160.75, 179.3125, 17.5, 0, 6);
    }

    @Test
    void aWallCutToTheWaterKeepsTheCrossingOffTheNextGridLine() {
        crossing(StoredForm.WALL, 226.6156f, 226, 226.625, -1.625, 11, 3);
    }

    private static void crossing(int flag, float level, double bed, double bank, double change, int before, int after) {
        var land = GateFixtures.flatForm(0, new int[]{40, 40, 60, 60}, bed, level);
        var t = land.tiles[0];
        int k = (StoredForm.APRON_LO + 48) * StoredForm.EDGE + StoredForm.APRON_LO + 39;
        t.flags[k] |= flag;
        t.zFinal[k] = StoredForm.quantize(bank, StoredForm.Z_QUANTUM);
        t.dz[k] = StoredForm.quantize(change, StoredForm.DZ_QUANTUM);
        var h = land.header;
        var next = new StoredForm.Header(StoredForm.VERSION, 0, 0, 12, h.width, h.height, h.seaLevel, h.read.copy().set("floorShore", "1"));
        try (var old = new FluvialReader(land); var reader = new FluvialReader(new StoredForm(next, land.tiles, land.vectors))) {
            for (int distance = 0; distance <= 12; distance++) {
                assertEquals(distance <= before ? 0 : -1, LakeColumns.lakeWet(old, t, k, 1 - distance / 12.0, 0));
                assertEquals(distance <= after ? 0 : -1, LakeColumns.lakeAt(reader, 480 - distance, 576, t));
            }
        }
    }

    @Test
    void aRiseFromBelowWaterAndAFilledBreachRetainTheirHeights() {
        var t = GateFixtures.flatForm(0, new int[]{40, 40, 60, 60}, 69, 70).tiles[0];
        int k = (StoredForm.APRON_LO + 48) * StoredForm.EDGE + StoredForm.APRON_LO + 39;
        t.flags[k] |= StoredForm.FLOODPLAIN;
        t.zFinal[k] = StoredForm.quantize(71, StoredForm.Z_QUANTUM);
        t.dz[k] = StoredForm.quantize(2, StoredForm.DZ_QUANTUM);
        assertEquals(1, ShoreCurve.corner(t, k, 0, 70, true));
        t.flags[k] |= StoredForm.FILLED;
        t.zFinal[k] = StoredForm.quantize(70, StoredForm.Z_QUANTUM);
        t.dz[k] = StoredForm.quantize(-2, StoredForm.DZ_QUANTUM);
        assertEquals(-0.5, ShoreCurve.corner(t, k, 0, 70, true));
    }

    @Test
    void twoLandCornersPlanedToOneStoredHeightKeepTheirDifferentSlopes() {
        float level = 71.3956f;
        var land = GateFixtures.flatForm(0, new int[]{40, 40, 60, 60}, 70.375, level);
        var t = land.tiles[0];
        int k = (StoredForm.APRON_LO + 48) * StoredForm.EDGE + StoredForm.APRON_LO + 39;
        for (int e : new int[]{k, k + StoredForm.EDGE}) {
            t.flags[e] |= StoredForm.FLOODPLAIN;
            t.zFinal[e] = StoredForm.quantize(71.375, StoredForm.Z_QUANTUM);
        }
        t.dz[k] = StoredForm.quantize(-0.25, StoredForm.DZ_QUANTUM);
        t.dz[k + StoredForm.EDGE] = StoredForm.quantize(-2.5, StoredForm.DZ_QUANTUM);
        var h = land.header;
        var next = h.read.copy().set("floorShore", "1");
        var header = new StoredForm.Header(StoredForm.VERSION, 0, 0, 12, h.width, h.height, h.seaLevel, next.copy());
        try (var old = new FluvialReader(land); var reader = new FluvialReader(new StoredForm(header, land.tiles, land.vectors))) {
            assertEquals(0, LakeColumns.lakeWet(old, t, k, 0.01, 0.5));
            assertEquals(-1, LakeColumns.lakeWet(reader, t, k, 0.01, 0.5));
            assertEquals(0, LakeColumns.lakeAt(reader, 474, 576, t));
            assertEquals(-1, LakeColumns.lakeAt(reader, 474, 588, t));
            var out = new BlockSample();
            reader.sample(474, 576, 73, out);
            assertEquals(level, out.water);
            reader.sample(474, 588, 73, out);
            assertTrue(Double.isNaN(out.water));
            assertEquals(0, ShoreCurve.corner(t, k, 0, level, false));
        }
    }
}
