package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.List;
import org.junit.jupiter.api.Test;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.RealisticFluvialOverlay;

import static org.junit.jupiter.api.Assertions.*;

class RiverBedCoastTest {
    @Test
    void theChannelCapAndTheSeaLoseRiverPatchesTogetherWithinTheFeatureLimit() {
        var flat = GateFixtures.flatForm(0, null, 0, 0, "riverSurface", "1");
        double sea = flat.header.seaLevel;
        var v = GateFixtures.drawnVectors(flat, new GateFixtures.Drawn().at(100, 400, sea, 48).to(400, 400, sea, 48, 10));
        try (var reader = GateFixtures.readerWith(flat, v)) {
            int previous = -1;
            for (int distance : new int[]{0, 6, 18, 25}) {
                int x = 400 + distance;
                int zone = RiverCoast.zone(reader, x, 400);
                assertTrue((zone & RiverCoast.NEAR) != 0);
                assertTrue(RiverCoast.near(reader, x, 400));
                assertTrue(RiverCoast.wide(reader, x, 400));
                short reach = RiverCoast.reach((short) 0, zone, true);
                assertEquals(RiverDeposit.LARGE, reach & (RiverDeposit.LARGE | RiverDeposit.MEDIUM));
                int local = 0;
                for (int patch = 0; patch < 256; patch++) {
                    boolean channel = RiverCoast.seaBed(reach, false, patch);
                    assertEquals(channel, RiverCoast.seaBed(reach, true, patch));
                    if (channel) local++;
                }
                assertTrue(local > previous);
                if (distance == 0) assertEquals(0, local);
                previous = local;
            }
            assertEquals(256, previous);
            assertEquals(0, RiverCoast.zone(reader, 426, 400));
            assertFalse(RiverCoast.near(reader, 426, 400));
            assertFalse(RiverCoast.wide(reader, 426, 400));
            short upstream = RiverCoast.reach((short) 0, RiverCoast.zone(reader, 380, 400), true);
            assertFalse(RiverCoast.seaBed(upstream, false, 0));
        }
    }

    @Test
    void aFlatBeyondTheStreamIndexUsesTheParentWidthAndAxisEvenOnItsNarrowArm() {
        var flat = GateFixtures.flatForm(0, null, 0, 0, "riverSurface", "1");
        double sea = flat.header.seaLevel;
        var v = GateFixtures.drawnVectors(flat, new GateFixtures.Drawn().at(400, 100, sea, 36).to(400, 400, sea, 36, 10));
        var delta = new DeltaColumns.Builder();
        for (int z = 390; z <= 412; z++) delta.put(540, z, DeltaColumns.encode(DeltaColumns.LAND, 0.4), 0);
        delta.put(540, 398, DeltaColumns.encode(DeltaColumns.ARM, -1), 4);
        delta.put(540, 413, DeltaColumns.encode(DeltaColumns.OPEN, -2), 0);
        try (var reader = GateFixtures.readerWith(flat, v.withDeltas(delta.from(400, 400).build()))) {
            var overlay = new RealisticFluvialOverlay(List.of(new RealisticFluvialOverlay.Island(reader, 0, 0, 1000, 1000)), 512);
            var cell = new Cell();
            for (int z : new int[]{398, 400, 410}) {
                cell.reset().height = (float) ((sea - 3) / 512);
                overlay.compose(cell, 540, z);
                assertEquals(z == 398 ? FluvialLandform.CHANNEL : FluvialLandform.DELTA, cell.fluvialLandform);
                assertTrue((cell.fluvialReach & RiverDeposit.COAST) != 0);
                assertEquals(RiverDeposit.LARGE, cell.fluvialReach & (RiverDeposit.LARGE | RiverDeposit.MEDIUM));
                assertEquals(4, cell.fluvialReach & RiverDeposit.AXIS);
                if (z == 398) assertTrue((cell.fluvialReach & RiverDeposit.SWAMP) != 0);
                else {
                    assertFalse(cell.fluvialMouthWater());
                    assertEquals(z == 410, (cell.fluvialReach & RiverDeposit.LOW) != 0);
                }
            }
            int margin = RiverCoast.zone(reader, 544, 413);
            assertTrue((margin & RiverCoast.WIDE_WATER) != 0);
            assertTrue(RiverCoast.seaBed(RiverCoast.reach((short) 0, margin, true), true, 255));
            assertEquals(0, RiverCoast.zone(reader, 545, 413));
        }
    }
}
