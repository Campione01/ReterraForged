package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import org.junit.jupiter.api.Test;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldSettings.ControlPoints;
import raccoonman.reterraforged.world.worldgen.biome.territory.BiomePatches;
import raccoonman.reterraforged.world.worldgen.biome.territory.Site;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels;
import raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainType;

import static org.junit.jupiter.api.Assertions.*;

class RiverStripTest {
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
        return new FluvialReader(form);
    }

    @Test void theRisingSlopeStartsBehindTheInsideBeach() {
        for (int width : new int[]{4, 14, 30}) {
            int span = width == 4 ? 1 : width == 14 ? 4 : 7;
            int bar = width == 4 ? 1 : width == 14 ? 6 : 15;
            int cause = width == 4 ? RiverTable.CAUSE_NONE : RiverTable.CAUSE_BAR;
            try (var r = reach(width, bar, cause, RiverTypes.MEANDERING, 128)) {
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

    @Test void theBackOfTheStripCannotDipForJustOneColumn() {
        var flat = GateFixtures.flatForm(0, null, 0, 0, "riverSurface", "1");
        var line = GateFixtures.drawnVectors(flat, new GateFixtures.Drawn().at(100, 400, 90, 14).to(500, 400, 90, 14, 20));
        var rows = RiverTable.neutral(line, 1);
        rows.types.type()[0] = RiverTypes.MEANDERING;
        Arrays.fill(rows.bankRight, (byte) 0);
        Arrays.fill(rows.reach, (byte) ColumnClass.PLACE_BED);
        rows.phase[20] = 65;
        try (var r = new FluvialReader(new StoredForm(flat.header, flat.tiles, line).withRiverTable(rows))) {
            var p = new BlockSample();
            for (int x = 178; x <= 182; x++) {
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
            try (var r = reach(width, 0, RiverTable.CAUSE_WATERING_PLACE, RiverTypes.POOL_RIFFLE, 128)) {
                var p = new BlockSample();
                r.sample(255, right + span - 1, 92, p);
                assertEquals(90, p.height);
                assertEquals(ColumnClass.PLACE_WATERING_PLACE, ColumnClass.place(p.columnClass));
                r.sample(255, right + span, 92, p);
                assertEquals(91, p.height);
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
