package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldSettings.ControlPoints;
import raccoonman.reterraforged.world.worldgen.biome.territory.BiomePatches;
import raccoonman.reterraforged.world.worldgen.biome.territory.Site;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels;
import raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainType;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.RealisticFluvialOverlay;
import raccoonman.reterraforged.world.worldgen.hydrology.rill.RillPlan;

import static org.junit.jupiter.api.Assertions.*;

class RiverStripTest {
    @Test void stripsMeasureTheRiseFromSignedBrookAndChannelTops() {
        var levels = new Levels(256, -17);
        var map = new Heightmap(null, null, null, null, levels,
            new ControlPoints(0, 0, 0.1F, 0.25F, 0.32F, 0.44F, 0.52F), 1, null, null);
        for (boolean current : new boolean[]{false, true}) {
            var flat = GateFixtures.flatForm(0, null, 0, 0);
            var h = flat.header;
            var header = new StoredForm.Header(h.version, h.originX, h.originZ, h.spacing, h.width, h.height,
                levels.waterY, h.read.forProducer(current ? StoredForm.CURRENT_PRODUCER : 33));
            var line = new GateFixtures.Drawn().at(160, 64, -1.25, 8).at(256, 64, -1.25, 8);
            var rills = RillPlan.of(List.of(new RillPlan.Column(64, 64, -1, 0), new RillPlan.Column(80, 64, -2, -1)));
            try (var reader = new FluvialReader(new StoredForm(header, flat.tiles, GateFixtures.drawnVectors(flat, line)))) {
                var island = new RealisticFluvialOverlay.Island(reader, 0, 0, 1016, 1016).withRills(rills);
                var overlay = new RealisticFluvialOverlay(List.of(island), levels.worldHeight);
                var zero = signedColumn(overlay, 64);
                var below = signedColumn(overlay, 80);
                var channel = signedColumn(overlay, 200);
                assertEquals(0, zero.fluvialRill.waterY());
                assertEquals(-1, below.fluvialRill.waterY());
                assertEquals(FluvialLandform.CHANNEL, channel.fluvialLandform);
                assertAll(() -> assertEquals(current, strip(map, zero, 3), "brook at zero"),
                    () -> assertEquals(current, strip(map, below, 2), "brook at minus one"),
                    () -> assertTrue(strip(map, channel, 1), "three above the channel"),
                    () -> assertEquals(!current, strip(map, channel, 2), "four above the channel"));
            }
        }
    }

    private static Cell signedColumn(RealisticFluvialOverlay overlay, int x) {
        var cell = new Cell();
        cell.terrain = TerrainType.HILLS;
        cell.height = 5F / 256;
        overlay.mark(cell, x, 64);
        overlay.compose(cell, x, 64);
        return cell;
    }

    private static boolean strip(Heightmap map, Cell water, int height) {
        var bank = new Cell();
        bank.terrain = TerrainType.HILLS;
        bank.height = map.levels().scale(height);
        bank.continentEdge = 0.7F;
        bank.moisture = -0.6F;
        bank.erosion = 0.2F;
        var window = new BiomePatches.Window((x, z) -> x == 64 ? water : bank);
        for (int z = 0; z < 1024; z += 4) {
            if (Site.of(bank, map, true, 68, z, window) == Site.GREEN_STRIP) return true;
        }
        return false;
    }

    @Test void aBrookWatersGroundThreeBlocksAboveItsStoredTop() {
        var levels = new Levels(224, 63);
        var map = new Heightmap(null, null, null, null, levels,
            new ControlPoints(0, 0, 0.1F, 0.25F, 0.32F, 0.44F, 0.52F), 1, null, null);
        var bank = new Cell();
        bank.terrain = TerrainType.HILLS;
        bank.height = 127.5f / 224;
        bank.continentEdge = 0.7F;
        bank.moisture = -0.6F;
        bank.erosion = 0.2F;
        var form = GateFixtures.flatForm(0, null, 0, 0);
        form.header.read.forProducer(StoredForm.CURRENT_PRODUCER);
        try (var reader = new FluvialReader(form)) {
            var columns = RillPlan.of(List.of(new RillPlan.Column(64, 64, 123, 124)));
            var island = new RealisticFluvialOverlay.Island(reader, 0, 0, 1016, 1016).withRills(columns);
            var overlay = new RealisticFluvialOverlay(List.of(island), levels.worldHeight);
            var brook = new Cell();
            brook.copyFrom(bank);
            overlay.mark(brook, 64, 64);
            overlay.compose(brook, 64, 64);
            assertEquals(124, brook.fluvialRill.waterY());
            var window = new BiomePatches.Window((x, z) -> x == 64 ? brook : bank);
            int strips = 0;
            for (int z = 0; z < 1024; z += 4) {
                if (Site.of(bank, map, true, 68, z, window) == Site.GREEN_STRIP) strips++;
            }
            assertTrue(strips > 0, "three blocks above the brook at 124");
            assertEquals(124, levels.scale(brook.fluvialWaterLevel));
        }
    }

    @Test void steppedCreeksAndRillsWaterTheSameLowBank() {
        var levels = new Levels(256, 63);
        var map = new Heightmap(null, null, null, null, levels,
            new ControlPoints(0, 0, 0.1F, 0.25F, 0.32F, 0.44F, 0.52F), 1, null, null);
        var bank = new Cell();
        bank.terrain = TerrainType.HILLS;
        bank.height = levels.scale(91);
        bank.continentEdge = 0.7F;
        bank.moisture = -0.6F;
        bank.erosion = 0.2F;
        var water = new Cell();
        water.copyFrom(bank);
        // Rills carry their own water top. The underlying terrain can be higher.
        water.height = levels.scale(98);
        water.fluvialWaterLevel = levels.scale(90);
        water.fluvialLandform = FluvialLandform.RILL;
        var steps = new Cell();
        steps.copyFrom(water);
        steps.fluvialLandform = FluvialLandform.CREEK;
        var rill = new BiomePatches.Window((x, z) -> x == 64 ? water : bank);
        var creek = new BiomePatches.Window((x, z) -> x == 64 ? steps : bank);
        var dry = new BiomePatches.Window((x, z) -> bank);
        int strips = 0;
        for (int z = 0; z < 1024; z += 4) {
            Site expected = Site.of(bank, map, true, 68, z, rill);
            assertEquals(expected, Site.of(bank, map, true, 68, z, creek));
            assertEquals(Site.NONE, Site.of(bank, map, true, 68, z, dry));
            if (expected == Site.GREEN_STRIP) strips++;
        }
        assertTrue(strips > 0);
    }

    private static FluvialReader reach(int width, int shallow, int cause, int type, int phase) {
        return reach(width, shallow, cause, type, phase, true);
    }

    private static FluvialReader reach(int width, int shallow, int cause, int type, int phase, boolean moving) {
        var flat = GateFixtures.flatForm(0, null, 0, 0, "riverSurface", "1");
        var line = GateFixtures.drawnVectors(flat, new GateFixtures.Drawn().at(100, 400, 90, width).to(500, 400, 90, width, 20));
        var rows = RiverTable.neutral(line, 1);
        rows.types.type()[0] = (byte) type;
        Arrays.fill(rows.bankRight, (byte) 0);
        Arrays.fill(rows.barRight, (byte) (shallow / RiverTable.FINE_BLOCKS));
        Arrays.fill(rows.causes, (byte) (cause << RiverTable.CAUSE_RIGHT_SHIFT));
        Arrays.fill(rows.phase, (byte) phase);
        Arrays.fill(rows.reach, (byte) ColumnClass.PLACE_BED);
        var form = new StoredForm(flat.header, flat.tiles, line).withRiverTable(rows);
        // This fixture measures the level strip. CreekSidesTest covers the sloping banks of narrow streams.
        form.header.read.valleySides = false;
        form.header.read.softWaters = moving;
        return new FluvialReader(form);
    }

    @Test void theRisingSlopeStartsBehindTheInsideBeach() {
        for (int width : new int[]{4, 14, 30}) {
            int span = width == 4 ? 1 : width == 14 ? 4 : 7;
            int bar = width == 4 ? 1 : width == 14 ? 6 : 15;
            int cause = width == 4 ? RiverTable.CAUSE_NONE : RiverTable.CAUSE_BAR;
            try (var r = reach(width, bar, cause, RiverTypes.MEANDERING, 128, false)) {
                double ground = width == 4 ? 91 : width == 14 ? 92 : 93;
                int right = 400 + width / 2;
                var p = new BlockSample();
                for (int step = 0; step < span; step++) {
                    r.sampleForPlacement(256, right + step, ground, p);
                    assertEquals(90, p.height, "inside at " + step + " of " + span);
                    assertTrue(Double.isNaN(p.water));
                    assertEquals(ColumnClass.PLACE_BAR, ColumnClass.place(p.columnClass));
                    assertEquals(ColumnClass.GRAIN_FINE_SAND, ColumnClass.grain(p.columnClass));
                    assertTrue(ColumnClass.band(p.columnClass) != ColumnClass.BAND_NONE);
                }
                r.sampleForPlacement(256, right + span, ground, p);
                assertTrue(p.height > 90 && p.height <= 91);
                r.sampleForPlacement(256, 400 - width / 2, ground, p);
                assertEquals(91, p.height);
                r.sampleForPlacement(256, right + 1, 110, p);
                assertTrue(p.height <= 92, "the valley must still descend to the beach");
                p.sideCut = 17;
                double y = DryBankCut.strip(r, 256, right, 7, 0.8, 0, width, 100, StoredForm.OWNED, p);
                assertEquals(100 - (ground - 90), y);
                assertEquals(17 + ground - 90, p.sideCut);
            }
        }
    }

    // The side supplies its upper bound before the strip spends any of the cut. Where that stands
    // more than a block above the water the rise begins behind the first block, else behind the strip.
    private static double rise(BlockSample p, double span, double edge) {
        double end = edge >= 1 && p.highBound > 91 ? 1 : span;
        return edge < end ? 0 : 1 + edge - end;
    }

    private static void check(BlockSample p, int width, double span, double edge) {
        double limit = width < 8 ? 1 : width < 21 ? 2 : 3;
        double cut = Math.max(0, Math.min(p.highBound - 90, limit) - rise(p, span, edge));
        assertEquals(p.highBound - cut, p.height, 1e-12, "edge " + edge);
        assertTrue(Double.isNaN(p.water));
    }

    @Test void theBeachEndsWhereTheGroundStandsABlockAboveTheWater() {
        try (var r = reach(30, 15, RiverTable.CAUSE_BAR, RiverTypes.MEANDERING, 128)) {
            var p = new BlockSample();
            int narrow = 20, wide = 0;
            for (int x = 160; x < 440; x++) {
                int sand = 0;
                for (int d = 0; d < 7; d++) {
                    double ground = Math.max(90.2, 90.5 + 0.4 * (d - 3 - 2 * Math.sin(0.11 * x)));
                    r.sampleForPlacement(x, 415 + d, ground, p);
                    String at = x + ", " + d + " from the water, ground " + ground;
                    assertTrue(Double.isNaN(p.water), at);
                    boolean low = ground <= 91 || d == 0;
                    assertEquals(low ? 90 : Math.floor(ground), Math.floor(p.height), at);
                    assertEquals(low, ColumnClass.place(p.columnClass) == ColumnClass.PLACE_BAR, at);
                    if (low) sand++;
                }
                narrow = Math.min(narrow, sand);
                wide = Math.max(wide, sand);
            }
            assertTrue(narrow <= 3 && wide == 7, narrow + " to " + wide + " wide");
        }
    }

    @Test void theBeachReachesFromTheShoreToTheRise() {
        for (int width : new int[]{4, 14, 30}) {
            int span = width == 4 ? 1 : width == 14 ? 4 : 7;
            int bar = width == 4 ? 1 : width == 14 ? 6 : 15;
            int cause = width == 4 ? RiverTable.CAUSE_NONE : RiverTable.CAUSE_BAR;
            try (var r = reach(width, bar, cause, RiverTypes.MEANDERING, 128)) {
                double ground = width == 4 ? 91 : width == 14 ? 92 : 93;
                var p = new BlockSample();
                var section = new RiverEdges();
                int right = 400 + (int) Math.ceil(section.read(r, 7, 0.8).right());
                int left = 400 + (int) Math.floor(section.left());
                int flat = 0;
                for (int step = 0; step <= 2 * span + 2; step++) {
                    int z = right + step;
                    double edge = RiverBandTest.edge(r, section, 0, 256, z);
                    r.sampleForPlacement(256, z, ground, p);
                    check(p, width, span, edge);
                    if (rise(p, span, edge) == 0 && p.height == 90) {
                        assertEquals(ColumnClass.PLACE_BAR, ColumnClass.place(p.columnClass));
                        assertEquals(ColumnClass.GRAIN_FINE_SAND, ColumnClass.grain(p.columnClass));
                        assertTrue(ColumnClass.band(p.columnClass) != ColumnClass.BAND_NONE);
                        flat++;
                    }
                }
                assertTrue(flat > 0 && p.height > 90);
                r.sampleForPlacement(256, left, ground, p);
                assertEquals(91, p.height);
                r.sampleForPlacement(256, right + 1, 110, p);
                assertTrue(p.height <= 92, "the valley must still descend to the beach");
                p.sideCut = 17;
                double y = DryBankCut.strip(r, 256, right, 7, 0.8, 0, width, 100, StoredForm.OWNED, p);
                assertEquals(100 - (ground - 90), y);
                assertEquals(17 + ground - 90, p.sideCut);
            }
        }
    }

    @Test void theBackOfTheStripCannotDipForJustOneColumn() {
        heldRow(false);
        heldRow(true);
    }

    private static void heldRow(boolean moving) {
        var flat = GateFixtures.flatForm(0, null, 0, 0, "riverSurface", "1");
        var line = GateFixtures.drawnVectors(flat, new GateFixtures.Drawn().at(100, 400, 90, 14).to(500, 400, 90, 14, 20));
        var rows = RiverTable.neutral(line, 1);
        rows.types.type()[0] = RiverTypes.MEANDERING;
        Arrays.fill(rows.bankRight, (byte) 0);
        Arrays.fill(rows.reach, (byte) ColumnClass.PLACE_BED);
        rows.phase[20] = 65;
        var form = new StoredForm(flat.header, flat.tiles, line).withRiverTable(rows);
        form.header.read.softWaters = moving;
        try (var r = new FluvialReader(form)) {
            var p = new BlockSample();
            var section = new RiverEdges();
            for (int x = 178; x <= 182; x++) {
                if (moving) {
                    // Hold the centre phase at full strength for three columns.
                    double span = 1 + (Math.abs(x - 180) <= 1 ? 65 / 64.0 : 65 / 128.0);
                    for (int z = 405; z <= 414; z++) {
                        double d = RiverBandTest.edge(r, section, 0, x, z);
                        r.sampleForPlacement(x, z, 92, p);
                        if (d < 0) assertEquals(90, p.water);
                        else check(p, 14, span, d);
                    }
                    continue;
                }
                r.sampleForPlacement(x, 409, 92, p);
                if (Math.abs(x - 180) <= 1) assertEquals(90, p.height);
                else assertTrue(p.height >= 91);
            }
        }
    }

    @Test void straightLowBanksHaveTheirOwnWidthsAndWateringPlacesStayLevel() {
        for (int width : new int[]{14, 30}) {
            int right = 400 + width / 2;
            int span = width == 14 ? 3 : 6;
            try (var r = reach(width, 0, RiverTable.CAUSE_WATERING_PLACE, RiverTypes.POOL_RIFFLE, 128, false)) {
                var p = new BlockSample();
                r.sample(255, right + span - 1, 92, p);
                assertEquals(90, p.height);
                assertEquals(ColumnClass.PLACE_WATERING_PLACE, ColumnClass.place(p.columnClass));
                r.sample(255, right + span, 92, p);
                assertEquals(91, p.height);
            }
        }
    }

    @Test void theWateringPlaceStartsAtTheMovingRecess() {
        for (int width : new int[]{14, 30}) {
            int span = width == 14 ? 3 : 6;
            int move = width == 14 ? 1 : 3;
            try (var r = reach(width, 0, RiverTable.CAUSE_WATERING_PLACE, RiverTypes.POOL_RIFFLE, 128)) {
                var section = new RiverEdges();
                var p = new BlockSample();
                int flats = 0;
                for (int x = 251; x <= 259; x++) {
                    int right = 400 + width / 2;
                    for (int z = right; z <= right + 2 * span + 3; z++) {
                        double edge = RiverBandTest.edge(r, section, 0, x, z);
                        r.sample(x, z, 91, p);
                        if (edge < move) {
                            assertEquals(90, p.water);
                        } else {
                            check(p, width, span, edge);
                            if (rise(p, span, edge) == 0) {
                                assertEquals(ColumnClass.PLACE_WATERING_PLACE, ColumnClass.place(p.columnClass));
                                flats++;
                            }
                        }
                    }
                }
                assertTrue(flats > 0);
            }
        }
    }

    @Test void noStripAtACutBankAWallOrInAGorge() {
        for (int cause : new int[]{RiverTable.CAUSE_SCAR, RiverTable.CAUSE_SLUMP, RiverTable.CAUSE_ROCK, RiverTable.CAUSE_NONE}) {
            int type = RiverTypes.MEANDERING | (cause == RiverTable.CAUSE_NONE ? RiverTypes.GORGE : 0);
            try (var r = reach(30, 0, cause, type, 128)) {
                var p = new BlockSample();
                r.sample(257, 419, 93, p);
                assertTrue(p.height > 90);
                assertEquals(ColumnClass.PLACE_NONE, ColumnClass.place(p.columnClass));
            }
        }
        try (var r = reach(4, 0, RiverTable.CAUSE_NONE, RiverTypes.POOL_RIFFLE, 0)) {
            var p = new BlockSample();
            r.sample(257, 403, 91, p);
            assertTrue(p.height > 90);
            assertEquals(ColumnClass.PLACE_NONE, ColumnClass.place(p.columnClass));
        }
    }
}
