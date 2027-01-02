package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.List;
import org.junit.jupiter.api.Test;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.RealisticFluvialOverlay;

import static org.junit.jupiter.api.Assertions.*;

class RiverCoastTest {
    @Test
    void theTileSeesTheSamePlumeAndWaterMarginAcrossCellCornersAndOwners() {
        var flat = GateFixtures.flatForm(0, null, 0, 0, "riverSurface", "1");
        double sea = flat.header.seaLevel;
        var v = GateFixtures.drawnVectors(flat, new GateFixtures.Drawn().at(100, 400, sea, 24).to(400, 400, sea, 24, 10));
        var form = new StoredForm(flat.header, flat.tiles, v).withRiverTable(RiverTable.neutral(v, 1));
        var delta = new DeltaColumns.Builder();
        delta.put(-1, -1, DeltaColumns.encode(DeltaColumns.OPEN, -3), 0);
        delta.put(15, 0, DeltaColumns.encode(DeltaColumns.ARM, -1), 11);
        delta.put(16, 16, DeltaColumns.encode(DeltaColumns.ARM, -1), 12);
        delta.put(415, 400, DeltaColumns.encode(DeltaColumns.LAND, -2), 0);
        var tile = new TileChannels(1);
        try (var water = new FluvialReader(form.withDeltas(delta.from(400, 400).build(), form.tiles));
             var plain = new FluvialReader(form)) {
            for (var reader : new FluvialReader[]{water, plain, water}) {
                for (int origin : new int[]{-16, 0, 16, 400}) {
                    for (int i = 0; i < 256; i++) {
                        int x = origin + i % 16, z = origin + i / 16;
                        assertEquals(RiverCoast.wide(reader, x, z), (tile.coast(i, reader, x, z, false) & RiverCoast.WIDE_WATER) != 0);
                        assertEquals(RiverCoast.zone(reader, x, z), tile.coast(i, reader, x, z, true));
                    }
                }
            }
        }
    }

    @Test
    void seaLevelAloneCannotTurnAnInlandPlainIntoAMouth() {
        var flat = GateFixtures.flatForm(0, null, 0, 0, "riverSurface", "1");
        double sea = flat.header.seaLevel;
        var v = GateFixtures.drawnVectors(flat, new GateFixtures.Drawn().at(100, 400, sea, 36).to(800, 400, sea, 36, 10));
        var form = new StoredForm(flat.header, flat.tiles, v).withRiverTable(RiverTable.neutral(v, 1));
        try (var reader = new FluvialReader(form)) {
            assertEquals(0, RiverCoast.zone(reader, 400, 400));
            assertFalse(RiverCoast.wide(reader, 774, 400));
            assertTrue(RiverCoast.wide(reader, 775, 400));
        }
    }

    @Test
    void theSameLimitCoversSmallAndWideMouthsButOnlyWideWaterTakesOceanClimate() {
        var flat = GateFixtures.flatForm(0, null, 0, 0, "riverSurface", "1");
        double sea = flat.header.seaLevel;
        var v = GateFixtures.drawnVectors(flat, new GateFixtures.Drawn().at(100, 400, sea, 24).to(400, 400, sea, 24, 10),
            new GateFixtures.Drawn().at(100, 600, sea, 6).to(400, 600, sea, 6, 10));
        var source = new StoredForm(flat.header, flat.tiles, v).withRiverTable(RiverTable.neutral(v, 1));
        var pool = new DeltaColumns.Builder();
        pool.put(640, 400, DeltaColumns.encode(DeltaColumns.OPEN, -2), 0);
        var form = source.withDeltas(pool.from(400, 400).build(), source.tiles);
        try (var reader = new FluvialReader(form)) {
            var overlay = new RealisticFluvialOverlay(List.of(new RealisticFluvialOverlay.Island(reader, 0, 0, 1000, 1000)), 512);
            assertTrue(overlay.nearMouth(425, 400));
            assertFalse(overlay.nearMouth(426, 400));
            assertTrue(overlay.nearMouth(425, 600));
            assertFalse(RiverCoast.wide(reader, 410, 600));
            assertTrue(RiverCoast.wide(reader, 644, 400));
            assertFalse(RiverCoast.wide(reader, 645, 400));
            var cell = new Cell();
            cell.height = (float) ((sea - 1) / 512);
            overlay.mark(cell, 640, 400);
            assertTrue(cell.fluvialMouthWater());
            assertTrue(cell.terrain.isShallowOcean());
            assertEquals(FluvialLandform.SEA, cell.fluvialLandform);
            overlay.compose(cell, 640, 400);
            assertTrue(cell.fluvialMouthWater());
            assertEquals(FluvialLandform.SEA, cell.fluvialLandform);
            assertTrue((cell.fluvialReach & RiverDeposit.COAST) != 0);
        }
    }

    @Test
    void bankMixingStopsAtThreeBlocksOrTwoAboveTheWater() {
        var flat = GateFixtures.flatForm(0, null, 0, 0, "riverSurface", "1");
        var v = GateFixtures.drawnVectors(flat, new GateFixtures.Drawn().at(100, 400, 90, 24).to(400, 400, 90, 24, 10));
        var form = new StoredForm(flat.header, flat.tiles, v).withRiverTable(RiverTable.neutral(v, 1));
        try (var reader = new FluvialReader(form)) {
            var sample = new BlockSample();
            reader.sample(300, 400, 100, sample);
            assertEquals(24, sample.channelWidth);
            assertTrue((RiverDeposit.describe(reader, sample, 300, 400) & RiverDeposit.LARGE) != 0);
            sample.bankSegment = sample.waterSegment;
            sample.waterSegment = -1;
            sample.landform = BlockSample.BANK;
            sample.edgeLevel = 90;
            sample.height = 91;
            sample.distanceToWater = 2;
            assertTrue((RiverDeposit.describe(reader, sample, 300, 414) & RiverDeposit.LOW) != 0);
            sample.distanceToWater = 3;
            assertEquals(0, RiverDeposit.describe(reader, sample, 300, 415) & RiverDeposit.LOW);
            sample.distanceToWater = 1;
            sample.height = 92;
            assertEquals(0, RiverDeposit.describe(reader, sample, 300, 413) & RiverDeposit.LOW);
        }
    }
}
