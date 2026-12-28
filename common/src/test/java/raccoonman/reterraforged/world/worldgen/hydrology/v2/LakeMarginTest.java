package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class LakeMarginTest {
    @Test
    void theWidthBelongsToTheLakeRatherThanTheInlet() {
        assertEquals(2, LakeMargin.width(42, 0));
        assertEquals(5, LakeMargin.width(42, 1));
        assertEquals(6, LakeMargin.width(166, 0));
        assertEquals(16, LakeMargin.width(166, 1));
        assertEquals(12, LakeMargin.width(600, 0));
        assertEquals(24, LakeMargin.width(600, 1));
    }

    @Test
    void aShoreUsesTheExistingTileWithoutMovingTheWaterOrChangingTheRiverClass() {
        var flat = GateFixtures.flatForm(0, new int[] {40, 40, 80, 80}, 97, 100);
        var h = flat.header;
        var read = h.read.copy();
        read.lakeEnds = read.riverTable = true;
        var lines = flat.vectors.withTable(RiverTable.neutral(flat.vectors, read.freeboard));
        for (boolean enabled : new boolean[] {false, true}) {
            read.riverSurface = enabled;
            var header = new StoredForm.Header(StoredForm.VERSION, h.originX, h.originZ, h.spacing, h.width, h.height, h.seaLevel, read);
            try (var reader = new FluvialReader(new StoredForm(header, flat.tiles, lines))) {
                int marked = 0;
                var sample = new BlockSample();
                for (int z = 344; z < 616; z++) {
                    reader.sampleForPlacement(318, z, 101, sample);
                    assertTrue(Double.isNaN(sample.water));
                    double y = sample.height;
                    short kind = sample.columnClass;
                    int marks = RiverDeposit.column(reader, sample, 318, z, true);
                    assertEquals(y, sample.height);
                    assertEquals(kind, sample.columnClass);
                    assertEquals((short) marks, RiverDeposit.describe(reader, sample, 318, z));
                    if (RiverDeposit.shore(marks)) {
                        marked++;
                        reader.sampleForPlacement(319, z, 101, sample);
                        boolean wet = westEdge(z);
                        assertEquals(wet ? 100.0 : Double.NaN, sample.water, "water at 319," + z);
                        assertEquals(!wet, RiverDeposit.shore(RiverDeposit.describe(reader, sample, 319, z)), "shore at 319," + z);
                        reader.sampleForPlacement(312, z, 101, sample);
                        assertFalse(RiverDeposit.shore(RiverDeposit.describe(reader, sample, 312, z)));
                    }
                }
                assertEquals(enabled, marked > 0);
                reader.sampleForPlacement(400, 400, 101, sample);
                assertEquals(BlockSample.LAKE, sample.landform);
                assertFalse(RiverDeposit.shore(RiverDeposit.column(reader, sample, 400, 400, true)));
            }
        }
    }

    @Test void bayGrassFollowsTheStoredShelfAndLeavesItsCaneAlone() {
        var read = new ReadParameters();
        read.bayGrass = true;
        assertTrue(read.copy().bayGrass);
        int bay = LakeMargin.encode(3, 4, 3, false, false, false);
        int stands = 0;
        for (int x = 0; x < 256; x++) {
            int old = LakeMargin.cover(bay, 42, x, 71, 166, 0, 3, false, true);
            int marks = LakeMargin.cover(bay, 42, x, 71, 166, 0, 3, false, true, true);
            assertEquals(old == 0 ? 0 : old | (RiverGrowth.BAY_GRASS << 16), marks);
            if (marks != 0) stands++;
            assertEquals(LakeMargin.cover(bay, 42, x, 71, 166, 0, 1, true, true),
                LakeMargin.cover(bay, 42, x, 71, 166, 0, 1, true, true, true));
        }
        assertTrue(stands > 0 && stands < 256);
    }

    private static boolean westEdge(int z) {
        // The cliff keeps 319 dry unless the shift reaches 320. On this straight
        // shore the four bins contain 0, 4, 12 and 12 wet columns out of twelve.
        if (LakeBasin.shear(z, 373) != 1) return false;
        double[] weights = CubicBSpline.weights(2.5 / 12);
        double coverage = weights[1] / 3 + weights[2] + weights[3];
        int row = z + LakeBasin.shear(320, 109);
        return coverage >= 0.5 + ShoreCurve.noise(431, 320, row, 10) / 9;
    }

    @Test
    void aBeachIsTwoToFiveBlocksDeepAndDoesNotTurnIntoAMudBand() {
        assertEquals(2, LakeMargin.beachWidth(.43));
        assertEquals(5, LakeMargin.beachWidth(.99));
        int beach = LakeMargin.encode(0, 4, 4, false, true, true);
        assertEquals(ColumnClass.GRAIN_GRAVEL_SAND, RiverDeposit.shoreGrain(
            LakeMargin.cover(beach, 42, 17, 23, 166, 1, 4, false, true)));
        assertEquals(0, LakeMargin.cover(beach, 42, 19, 23, 166, 1, 6, false, true));
        int back = LakeMargin.seepHint(0, 4, 6);
        assertEquals(0, LakeMargin.cover(back, 42, 19, 23, 166, 0, 6, false, true));
    }

    @Test
    void aBayHasStandsAndGapsAndTheSameSoilWithPlantsOff() {
        int reeds = 0, empty = 0;
        int bay = LakeMargin.encode(3, 4, 1, false, false, false);
        for (int x = 0; x < 256; x++) {
            int both = LakeMargin.cover(bay, 42, x, 71, 166, 0, 1, true, true);
            int soil = LakeMargin.cover(bay, 42, x, 71, 166, 0, 1, true, false);
            assertEquals(soil, both & 0xffff);
            if (soil == 0) {
                empty++;
                continue;
            }
            assertTrue(RiverDeposit.shore(soil));
            assertEquals(RiverGrowth.BELT, both >>> 16);
            assertEquals(ColumnClass.GRAIN_MUD, RiverDeposit.shoreGrain(soil));
            assertTrue((soil & RiverDeposit.LOW) != 0);
            for (boolean steep : new boolean[] {false, true}) {
                int shore = LakeMargin.encode(3, 4, 1, steep, !steep, false);
                int gravel = LakeMargin.cover(shore, 42, x, 71, 166, 0, 1, true, true);
                assertEquals(RiverGrowth.ROCKS, gravel >>> 16);
                assertEquals(steep ? ColumnClass.GRAIN_ROCK : ColumnClass.GRAIN_GRAVEL_SAND, RiverDeposit.shoreGrain(gravel));
            }
            reeds++;
        }
        assertTrue(reeds > 0 && empty > 0);
    }

    @Test
    void onlyClosedBasinsLeaveDampTracesAboveTheShore() {
        int open = LakeMargin.encode(0, 0, 10, true, false, false);
        int closed = LakeMargin.encode(0, 0, 10, true, false, true);
        int seeps = 0;
        for (int x = 0; x < 256; x++) {
            assertEquals(0, LakeMargin.cover(open, 42, x, 33, 166, 4, 10, false, true));
            int marks = LakeMargin.cover(closed, 42, x, 33, 166, 4, 10, false, true);
            if ((marks & RiverDeposit.SWAMP) == 0) continue;
            assertEquals(0, marks & RiverDeposit.LOW);
            assertEquals(ColumnClass.GRAIN_MUD, RiverDeposit.shoreGrain(marks));
            seeps++;
        }
        assertTrue(seeps > 0 && seeps < 128);
    }
}
