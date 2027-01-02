package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.biome.type.BiomeType;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.RealisticFluvialOverlay;
import raccoonman.reterraforged.world.worldgen.hydrology.rill.RillPlan;
import raccoonman.reterraforged.world.worldgen.surface.fluvial.WaterSurfaceResolver;

import static org.junit.jupiter.api.Assertions.*;

class SideStepsTest {
    @Test void fourBlocksAboveTheSeaIsNoBluffForEitherReader() {
        var levels = new Levels(112, 63);
        var map = new Heightmap(null, null, null, null, levels, null, 1, null, null);
        double sea = levels.water * levels.worldHeight;
        var flat = GateFixtures.flatForm(0, null, 0, 0);
        var h = flat.header;
        h.read.valleySides = true;
        var header = new StoredForm.Header(h.version, h.originX, h.originZ, h.spacing, h.width, h.height, sea,
            h.read.forProducer(StoredForm.CURRENT_PRODUCER));
        var line = new GateFixtures.Drawn().at(300, 500, sea, 12).at(700, 500, sea, 12);
        try (var reader = new FluvialReader(new StoredForm(header, flat.tiles, GateFixtures.drawnVectors(flat, line)))) {
            var island = new RealisticFluvialOverlay.Island(reader, 0, 0, 1016, 1016);
            var overlay = new RealisticFluvialOverlay(java.util.List.of(island), levels.worldHeight);
            var wet = new Cell();
            wet.height = 66.25f / levels.worldHeight;
            overlay.mark(wet, 500, 500);
            overlay.compose(wet, 500, 500);
            assertEquals(FluvialLandform.CHANNEL, wet.fluvialLandform);
            assertEquals(62, WaterSurfaceResolver.surfaceY(wet, levels));
            int n = 25, mid = n / 2;
            var cells = new Cell[n * n];
            var banks = new java.util.BitSet();
            for (int p = 0; p < cells.length; p++) {
                var c = cells[p] = new Cell();
                if (p % n < mid) c.copyFrom(wet);
                else {
                    c.height = 66.25f / levels.worldHeight;
                    c.fluvialLandform = FluvialLandform.BANK;
                    banks.set(p);
                }
            }
            var point = new Cell();
            point.copyFrom(cells[mid * n + mid]);
            RiverBluffs.tile(cells, banks, null, false, n, -mid, -mid, levels.worldHeight);
            var sample = new BlockSample();
            sample.height = 66.25;
            RiverBluffs.points(map).place((land, c, x, z, out) -> {
                out.owned = true;
                out.relict = -1;
                out.height = x < 0 ? 60 : 66.25;
                out.water = x < 0 ? sea : Double.NaN;
                out.landform = x < 0 ? BlockSample.CHANNEL : BlockSample.BANK;
                return reader;
            }, point, 0, 0, sample);
            assertAll(() -> assertEquals(66, levels.scale(cells[mid * n + mid].height), "tile"),
                () -> assertEquals(66, levels.scale(point.height), "point"));
        }
    }

    @Test void aFailedBluffRefillCannotPutTheOtherPagesRiverBesideThePoint() {
        TestContexts.bootstrapMinecraft();
        var form = GateFixtures.flatForm(0, null, 0, 0);
        form.header.read.softWaters = form.header.read.valleySides = true;
        var preset = TestContexts.withRules(TestContexts.preset(), 9);
        var ctx = GeneratorContext.makeUncached(preset, TestContexts.noise(preset), 42, 3, 0, 2, null);
        try (var reader = new FluvialReader(form)) {
            var bluffs = RiverBluffs.points(ctx.generator.getHeightmap());
            int units = ctx.levels.worldHeight;
            SideSteps.Columns source = (map, cell, x, z, out) -> {
                // At the second page the west neighbour is copied before this read fails.
                if (x == 256 && z == 0) throw new java.util.concurrent.CancellationException();
                cell.reset();
                boolean river = x == 255;
                out.owned = true;
                out.relict = -1;
                out.landform = river ? BlockSample.CHANNEL : BlockSample.BANK;
                out.height = river ? 78 : 82;
                out.water = river ? 80 : Double.NaN;
                return reader;
            };
            Cell point = new Cell();
            point.height = 82F / units;
            BlockSample out = new BlockSample();
            out.height = 82;
            assertFalse(bluffs.place(source, point, 0, 0, out));
            assertThrows(java.util.concurrent.CancellationException.class, () -> bluffs.place(source, point, 256, 0, out));
            point.height = 89F / units;
            out.height = 89;
            assertFalse(bluffs.place(source, point, 0, 0, out));
            assertEquals(89F / units, point.height);
        } finally {
            ctx.close();
        }
    }

    // A bent river in steps of its water, banks of uneven height, snow, a pond and bare ground between them.
    private static int ground(int x, int z, boolean water) {
        int level = 80 - Math.floorDiv(z, 24);
        double off = Math.abs(x - 40 - 9 * Math.sin(z / 7.0));
        if (off < 3) return water ? level : level - 2;
        if (Math.hypot(x - 52, z - 30) < 3) return water ? 84 : 81;
        if (water) return -1;
        return level + 1 + (int) (off * 0.8) + (x * 7 + z * 13 & 3) + (Math.floorMod(x / 5 + z / 9, 4) == 0 ? 9 : 0);
    }

    @Test void aLoneColumnReadsNoFartherThanAFaceReachesAndAgreesWithTheTileInAnyOrder() {
        TestContexts.bootstrapMinecraft();
        var form = GateFixtures.flatForm(0, null, 0, 0);
        form.header.read.softWaters = form.header.read.valleySides = true;
        var preset = TestContexts.withRules(TestContexts.preset(), 9);
        var ctx = GeneratorContext.makeUncached(preset, TestContexts.noise(preset), 42, 3, 0, 2, null);
        try (var reader = new FluvialReader(form)) {
            var map = ctx.generator.getHeightmap();
            int n = 90, units = map.levels().worldHeight;
            var cells = new Cell[n * n];
            var banks = new java.util.BitSet();
            int[] asked = new int[3]; // columns, x, z
            SideSteps.Columns source = (land, cell, x, z, out) -> {
                asked[0]++;
                assertTrue(Math.abs(x - asked[1]) + Math.abs(z - asked[2]) <= 11, "a column " + (x - asked[1]) + " / " + (z - asked[2]) + " away");
                cell.reset();
                int level = ground(x, z, true);
                boolean pond = level == 84;
                out.owned = true;
                out.relict = -1;
                out.height = ground(x, z, false);
                out.water = level < 0 ? Double.NaN : level;
                out.distanceToWater = 30;
                out.landform = level >= 0 ? pond ? BlockSample.LAKE : BlockSample.CHANNEL
                    : (x ^ z) % 23 == 0 ? BlockSample.NONE : BlockSample.BANK;
                cell.biome = z > 66 ? BiomeType.ALPINE : BiomeType.TEMPERATE_FOREST;
                return reader;
            };
            for (int p = 0; p < cells.length; p++) {
                int x = p % n, z = p / n, level = ground(x, z, true);
                Cell c = cells[p] = new Cell();
                c.height = (float) ground(x, z, false) / units;
                c.biome = z > 66 ? BiomeType.ALPINE : BiomeType.TEMPERATE_FOREST;
                if (level < 0) {
                    if ((x ^ z) % 23 != 0) banks.set(p);
                } else {
                    c.fluvialLandform = level == 84 ? FluvialLandform.LAKE : FluvialLandform.CHANNEL;
                    c.fluvialWaterLevel = (float) level / units;
                }
            }
            RiverBluffs.tile(cells, banks, banks, true, n, 0, 0, units);
            var kept = RiverBluffs.points(map);
            int lowered = 0, dressed = 0, most = 0;
            // Far steps first, so that neighbours meet a cache with holes, and then every column on an empty one.
            for (int i = 0; i < n * n; i++) for (boolean alone : new boolean[] {false, true}) {
                int p = (int) (i * 1009L % (n * n)), x = p % n, z = p / n;
                if (!banks.get(p) || x < 12 || z < 12 || x >= n - 12 || z >= n - 12 || alone && i % 5 != 0) continue;
                var point = new Cell();
                point.height = (float) ground(x, z, false) / units;
                point.biome = cells[p].biome;
                var out = new BlockSample();
                out.height = ground(x, z, false);
                asked[0] = 0;
                asked[1] = x;
                asked[2] = z;
                (alone ? RiverBluffs.points(map) : kept).place(source, point, x, z, out);
                assertEquals(cells[p].height, point.height, x + " / " + z);
                assertEquals(cells[p].fluvialClass, point.fluvialClass, x + " / " + z);
                assertEquals(cells[p].fluvialFlags, point.fluvialFlags, x + " / " + z);
                most = Math.max(most, asked[0]);
                if ((int) (point.height * units) < ground(x, z, false)) lowered++;
                if (point.fluvialFlags != 0) dressed++;
            }
            assertTrue(lowered > 100 && dressed > lowered, lowered + " lowered, " + dressed + " dressed");
            assertTrue(most <= 250, most + " columns read for one");
        } finally {
            ctx.close();
        }
    }

    @Test void thePointKeepsItsOwnCentreAndTheFractionOfItsShoulder() {
        TestContexts.bootstrapMinecraft();
        var form = GateFixtures.flatForm(0, null, 0, 0);
        form.header.read.softWaters = form.header.read.valleySides = true;
        try (var reader = new FluvialReader(form)) {
            for (int rules : new int[]{8, 9}) {
                var preset = TestContexts.withRules(TestContexts.preset(), rules);
                var ctx = GeneratorContext.makeUncached(preset, TestContexts.noise(preset), 42, 3, 0, 2, null);
                try {
                    var map = ctx.generator.getHeightmap();
                    centre(reader, map, rules);
                    fraction(reader, map, rules);
                } finally {
                    ctx.close();
                }
            }
        }
    }

    private static void centre(FluvialReader reader, Heightmap map, int rules) {
        int units = map.levels().worldHeight;
        SideSteps.Columns raw = (land, cell, x, z, out) -> {
            cell.reset();
            out.owned = true;
            out.relict = -1;
            out.landform = x < 0 ? BlockSample.CHANNEL : BlockSample.BANK;
            out.height = x < 0 ? 78 : 82;
            out.water = x < 0 ? 80 : Double.NaN;
            return reader;
        };
        var bluff = RiverBluffs.points(map);
        // Warm this page with a higher centre, revisit it at the sampled height and back again.
        for (int y : new int[]{89, 82, 89}) {
            int n = 27, mid = n / 2, p = mid * n + mid;
            Cell[] cells = new Cell[n * n];
            var banks = new java.util.BitSet();
            for (int i = 0; i < cells.length; i++) {
                Cell c = cells[i] = new Cell();
                c.height = 82F / units;
                if (i % n < mid) {
                    c.height = 78F / units;
                    c.fluvialLandform = FluvialLandform.CHANNEL;
                    c.fluvialWaterLevel = 80F / units;
                } else banks.set(i);
            }
            var point = new Cell();
            cells[p].height = point.height = (float) y / units;
            RiverBluffs.tile(cells, banks, banks, true, n, -mid, -mid, units);
            var out = new BlockSample();
            out.height = y;
            bluff.place(raw, point, 0, 0, out);
            if (y == 89) assertTrue(cells[p].height < 89F / units);
            assertEquals(rules == 8 ? (float) y / units : cells[p].height, point.height);
            assertEquals(rules == 8 ? 0 : cells[p].fluvialClass, point.fluvialClass);
            assertEquals(rules == 8 ? 0 : cells[p].fluvialFlags, point.fluvialFlags);
        }
    }

    private static void fraction(FluvialReader reader, Heightmap map, int rules) {
        SideSteps.Columns rim = (land, cell, x, z, out) -> {
            out.owned = true;
            out.water = Double.NaN;
            out.height = x == 1 ? 179 : 174.25;
            return reader;
        };
        var point = new BlockSample();
        point.owned = true;
        point.water = point.floor = Double.NaN;
        point.relict = point.entrenched = -1;
        point.height = 174.25;
        point.sideCut = 0.875;
        point.shape = ColumnComposer.VALLEY_SIDE;
        point.distanceToWater = point.shoulderDistance = 17;
        SideSteps.place(rim, 0, 0, 175.125, RillPlan.EMPTY, point, map);
        assertEquals(rules == 8 ? 175.125 : 175.25, point.height);
        assertEquals(0, point.sideCut);
    }

    @Test void aRaisedLakeRimFillsAnUnlockedShaftToItsLowestDryFace() {
        assertEquals(401 / 512F, rimFloor(true));
    }

    @Test void fourNativeFacesLeaveTheSameHollowAlone() {
        assertEquals(396 / 512F, rimFloor(false));
    }

    private static float rimFloor(boolean raised) {
        int n = 5, p = 2 * n + 2;
        var cells = new Cell[n * n];
        java.util.Arrays.setAll(cells, i -> new Cell());
        cells[p].height = 396 / 512F;
        cells[p - n].height = 415 / 512F;
        cells[p - 1].height = 417 / 512F;
        cells[p + 1].height = 415 / 512F;
        cells[p + n].height = 401 / 512F;
        var form = GateFixtures.flatForm(0, null, 0, 0);
        form.header.read.softWaters = true;
        try (var reader = new FluvialReader(form)) {
            var out = new BlockSample();
            var steps = SideSteps.tile(out, cells, n, 0, 0, 512);
            out.owned = true;
            out.water = Double.NaN;
            out.seal = Double.NEGATIVE_INFINITY;
            out.distanceToWater = 24;
            for (int i : new int[]{p - n, p - 1, p, p + 1, p + n}) {
                steps.column(i);
                out.height = cells[i].height * 512;
                out.absolute = raised && i == p + 1;
                out.floor = out.absolute ? out.height : Double.NaN;
                out.landform = out.absolute ? BlockSample.BANK : BlockSample.NONE;
                out.correction = out.absolute ? 41 : 0;
                SideSteps.bluff(reader, i % n, i / n, null, out, cells[i]);
            }
            SideSteps.finish(out);
            return cells[p].height;
        }
    }

    @Test void onlyShortDryGapsBehindARaisedLakeLipHaveARockBackstop() {
        for (int width = 1; width <= 4; width++) {
            assertTrue(lakeSlot(35, width, 175, FluvialLandform.NONE, false) >= 173);
        }
        assertEquals(154, lakeSlot(34, 3, 178, FluvialLandform.NONE, false));
        assertEquals(154, lakeSlot(35, 5, 178, FluvialLandform.NONE, false));
        assertEquals(154, lakeSlot(35, 4, 174, FluvialLandform.NONE, false));
        assertEquals(154, lakeSlot(35, 4, 178, FluvialLandform.LAKE, false));
        assertEquals(154, lakeSlot(35, 4, 178, FluvialLandform.CHANNEL, false));
        assertEquals(154, lakeSlot(35, 4, 178, FluvialLandform.NONE, true));
    }

    @Test void theFootOfTheLakesOwnBankIsPartOfSuchAGap() {
        // The bank runs out over the floor of the gap and has raised it by less than a block, as at 29141 / 11814 of the quick X 42.
        for (int width = 1; width <= 4; width++) {
            assertTrue(lakeSlot(35, width, 175, FluvialLandform.BANK, false, true) >= 173, "a gap of " + width);
        }
        assertEquals(154, lakeSlot(35, 5, 178, FluvialLandform.BANK, false, true));
        assertEquals(154, lakeSlot(35, 4, 174, FluvialLandform.BANK, false, true));
        assertEquals(154, lakeSlot(35, 4, 178, FluvialLandform.BANK, true, true), "beside a river");
        assertEquals(154, lakeSlot(35, 4, 178, FluvialLandform.BANK, false, false), "the bank of a river");
    }

    @Test void aLakeSlotLiftClosesTheShaftItLeavesOnEitherAxis() {
        int n = 12, p = 5 * n + 5;
        var form = GateFixtures.flatForm(0, new int[]{30, 30, 36, 36}, 166, 176);
        form.header.read.forProducer(35).softWaters = true;
        try (var reader = new FluvialReader(form)) {
            for (int step : new int[]{1, n}) {
                var cells = new Cell[n * n];
                java.util.Arrays.setAll(cells, i -> new Cell());
                for (var c : cells) c.height = 178 / 256F;
                cells[p].height = 175 / 256F;
                cells[p].fluvialLandform = FluvialLandform.BANK;
                cells[p + step].height = cells[p + n + 1].height = 154 / 256F;
                var out = new BlockSample();
                var steps = SideSteps.tile(out, cells, n, 0, 0, 256);
                out.owned = true;
                out.stream = -1;
                out.water = Double.NaN;
                out.seal = Double.NEGATIVE_INFINITY;
                for (int i : new int[]{p, p + step, p + n + 1}) {
                    steps.column(i);
                    out.absolute = i == p;
                    out.lake = i == p ? 0 : -1;
                    out.floor = i == p ? 175 : Double.NaN;
                    out.height = cells[i].height * 256;
                    SideSteps.bluff(reader, i % n, i / n, null, out, cells[i]);
                }
                SideSteps.finish(out);
                assertTrue(cells[p + step].height >= 173 / 256F);
                assertEquals(cells[p + step].height, cells[p + n + 1].height);
                assertEquals(175 / 256F, cells[p].height);
            }
        }
    }

    private static int lakeSlot(int producer, int width, int far, byte crossing, boolean besideRiver) {
        return lakeSlot(producer, width, far, crossing, besideRiver, false);
    }

    /** @param own the crossing was laid by the lake, like the bank before the gap */
    private static int lakeSlot(int producer, int width, int far, byte crossing, boolean besideRiver, boolean own) {
        int n = 12, p = 5 * n + 2;
        var cells = new Cell[n * n];
        java.util.Arrays.setAll(cells, i -> new Cell());
        cells[p].height = 175 / 256F;
        cells[p].fluvialLandform = FluvialLandform.BANK;
        for (int i = 1; i <= width; i++) cells[p + i].height = 154 / 256F;
        cells[p + width].fluvialLandform = crossing;
        cells[p + width + 1].height = far / 256F;
        if (besideRiver) cells[p + n + 1].fluvialLandform = FluvialLandform.CHANNEL;
        var form = GateFixtures.flatForm(0, new int[]{30, 30, 36, 36}, 166, 176);
        form.header.read.forProducer(producer).softWaters = true;
        try (var reader = new FluvialReader(form)) {
            var out = new BlockSample();
            var steps = SideSteps.tile(out, cells, n, 0, 0, 256);
            out.owned = out.absolute = true;
            out.stream = -1;
            out.water = Double.NaN;
            out.seal = Double.NEGATIVE_INFINITY;
            out.lake = 0;
            for (int q : own ? new int[]{p, p + width} : new int[]{p}) {
                steps.column(q);
                out.height = out.floor = q == p ? 175 : 154;
                SideSteps.bluff(reader, q % n, q / n, null, out, cells[q]);
            }
            SideSteps.finish(out);
            assertEquals(175 / 256F, cells[p].height);
            assertEquals(far / 256F, cells[p + width + 1].height);
            return (int) (cells[p + 1].height * 256);
        }
    }

    @Test void aLoneLockedFloorRisesOnlyOnMarkedLandWithFourDryNeighbours() {
        assertEquals(71 / 256F, finishedFloor(true, false));
        assertEquals(62 / 256F, finishedFloor(true, true));
        assertEquals(62 / 256F, finishedFloor(false, false));
    }

    private static float finishedFloor(boolean softWaters, boolean wetEast) {
        int n = 5, p = 2 * n + 2;
        var cells = new Cell[n * n];
        java.util.Arrays.setAll(cells, i -> new Cell());
        cells[p].height = 62 / 256F;
        cells[p].erosionMask = true;
        var form = GateFixtures.flatForm(0, null, 0, 0);
        form.header.read.softWaters = softWaters;
        try (var reader = new FluvialReader(form)) {
            var out = new BlockSample();
            var steps = SideSteps.tile(out, cells, n, 0, 0, 256);
            steps.column(p);
            out.owned = out.absolute = true;
            out.height = 62;
            out.water = Double.NaN;
            out.seal = Double.NEGATIVE_INFINITY;
            SideSteps.bluff(reader, 2, 2, null, out, cells[p]);
            // Placement supplies the final rim and may wet a previously unlocked face.
            cells[p - n].height = 74 / 256F;
            cells[p - 1].height = 72 / 256F;
            cells[p + 1].height = 73 / 256F;
            cells[p + n].height = 71 / 256F;
            if (wetEast) {
                cells[p + 1].fluvialLandform = FluvialLandform.CHANNEL;
                cells[p + 1].fluvialWaterLevel = 74 / 256F;
            }
            SideSteps.finish(out);
            return cells[p].height;
        }
    }

    @Test void aThreeBlockFaceGetsCoverOnlyAgainstRisingLandWithNewRules() {
        int n = 9, p = 4 * n + 4;
        var banks = new java.util.BitSet();
        banks.set(p);
        for (int drop : new int[]{1, 2, 3, 4}) {
            for (boolean uphill : new boolean[]{true, false}) for (boolean on : new boolean[]{true, false}) {
                var cells = new Cell[n * n];
                java.util.Arrays.setAll(cells, i -> new Cell());
                cells[p].height = (80 + drop) / 256F;
                cells[p - 1].height = (80 + drop + (uphill ? 1 : 0)) / 256F;
                cells[p + 1].fluvialLandform = FluvialLandform.CHANNEL;
                cells[p + 1].fluvialWaterLevel = 80 / 256F;
                RiverBluffs.tile(cells, banks, null, on, n, 0, 0, 256);
                boolean marked = on && uphill && drop >= 3;
                assertEquals(marked, (cells[p].fluvialFlags & Cell.BLUFF) != 0);
                assertEquals(marked ? drop : 0, ColumnClass.bluffDepth(cells[p].fluvialClass));
                assertEquals(80 + drop, (int) (cells[p].height * 256F));
            }
        }
    }

    @Test void aDryGullyBehindTheBankContributesItsBedToTheRise() {
        int n = 9, p = 4 * n + 4;
        var banks = new java.util.BitSet();
        banks.set(p);
        for (int bed : new int[]{82, 84}) {
            var cells = new Cell[n * n];
            java.util.Arrays.setAll(cells, i -> new Cell());
            cells[p].height = 83 / 256F;
            cells[p - 1].height = 86 / 256F;
            cells[p - 1].fluvialRill = new RillPlan.Column(3, 4, bed, bed, RillPlan.Role.DRY_GULLY);
            cells[p + 1].fluvialLandform = FluvialLandform.CHANNEL;
            cells[p + 1].fluvialWaterLevel = 80 / 256F;
            RiverBluffs.tile(cells, banks, null, true, n, 0, 0, 256);
            assertEquals(bed > 83, (cells[p].fluvialFlags & Cell.BLUFF) != 0);
        }
    }

    @Test void theDirtBelowSnowCanChangeButAHighFrozenBankCannotRetreat() {
        int n = 32, p = n * 16 + 16;
        var banks = new java.util.BitSet();
        banks.set(p);
        var cells = new Cell[n * n];
        java.util.Arrays.setAll(cells, i -> new Cell());
        cells[p].height = 89 / 256F;
        cells[p].biome = BiomeType.ALPINE;
        cells[p + 1].fluvialLandform = FluvialLandform.CHANNEL;
        cells[p + 1].fluvialWaterLevel = 80 / 256F;
        RiverBluffs.tile(cells, banks, null, true, n, 0, 0, 256);
        assertEquals(89, (int) (cells[p].height * 256F));
        assertEquals(9, ColumnClass.bluffDepth(cells[p].fluvialClass));
    }

    @Test void aLoneHighContactAtAFallDoesNotCutATrenchBehindTheBank() {
        int n = 32, lip = 16 * n + 16;
        for (int step : new int[]{1, n}) for (boolean moved : new boolean[]{false, true}) {
            var cells = new Cell[n * n];
            var banks = new java.util.BitSet();
            for (int i = 0; i < cells.length; i++) {
                int d = step == 1 ? i % n - 16 : i / n - 16;
                Cell c = cells[i] = new Cell();
                c.height = (85 + Math.max(0, d)) / 256F;
                banks.set(i);
            }
            banks.clear(lip - step);
            cells[lip - step].height = 78 / 256F;
            cells[lip - step].fluvialLandform = FluvialLandform.CHANNEL;
            cells[lip - step].fluvialWaterLevel = 80 / 256F;
            RiverBluffs.tile(cells, banks, moved ? banks : null, true, n, 0, 0, 256);
            int toe = (int) (cells[lip].height * 256);
            assertTrue(toe >= 81 && toe <= 84);
            int trench = 0;
            for (int d = 1; d <= 8; d++) {
                int top = (int) (cells[lip + d * step].height * 256);
                if (moved) assertEquals(85 + d, top);
                if (top < 85 + d) trench++;
            }
            if (!moved) assertTrue(trench >= 5);
        }
    }

    @Test void aShoulderChainFitsInFullOrLeavesTheLedge() {
        // The rightmost column would lift each of the five columns to its left
        // by four. One short allowance must cancel the entire chain.
        int[] cut = {82, 86, 90, 94, 98, 106};
        for (int room : new int[]{3, 4}) {
            var cells = new Cell[32 * 32];
            var out = new BlockSample();
            int origin = 1 << 24;
            var steps = SideSteps.tile(out, cells, 32, origin, origin, 256);
            for (int i = 0; i < cells.length; i++) {
                int x = i % 32, z = i / 32, j = x - 12;
                Cell c = cells[i] = new Cell();
                c.fluvialLandform = FluvialLandform.WALL;
                c.height = cut[Math.clamp(j, 0, 5)] / 256F;
                if (j < 0 || j >= 5) continue;
                out.height = cut[j];
                out.water = out.floor = Double.NaN;
                out.relict = out.entrenched = -1;
                out.sideCut = j == 0 ? room : 5;
                out.shape = ColumnComposer.VALLEY_SIDE;
                out.distanceToWater = out.shoulderDistance = 30;
                // The final padded row rounds to origin + 32 on the overlay path.
                steps.column(i);
                SideSteps.place(null, (int) (float) (origin + x), (int) (float) (origin + z),
                    out.height + out.sideCut, RillPlan.EMPTY, out, null);
            }
            // Record a bank on that same padded row. The bluff pass must skip it as a border cell.
            var form = GateFixtures.flatForm(0, null, 0, 0);
            form.header.read.valleySides = true;
            try (var reader = new FluvialReader(form)) {
                int last = 31 * 32 + 12;
                steps.column(last);
                out.owned = true;
                out.landform = BlockSample.BANK;
                SideSteps.bluff(reader, origin + 12, (int) (float) (origin + 31), null, out, cells[last]);
                SideSteps.finish(out);
            }
            for (int j = 0; j < cut.length; j++) {
                int expected = room == 4 ? 106 - 4 * (5 - j) : cut[j];
                assertEquals(expected, (int) (cells[16 * 32 + 12 + j].height * 256F));
            }
        }
    }
}
