package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.List;
import org.junit.jupiter.api.Test;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.RealisticFluvialOverlay;

import static org.junit.jupiter.api.Assertions.*;

class RiverCoastTest {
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
