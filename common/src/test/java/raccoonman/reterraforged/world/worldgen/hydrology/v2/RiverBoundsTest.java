package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.RealisticFluvialOverlay;
import raccoonman.reterraforged.world.worldgen.hydrology.rill.RillPlan;

class RiverBoundsTest {
    @Test void everyWetColumnAndItsFarthestBankSeeTheStreamCreekOrArm() {
        var ground = GateFixtures.flatForm(0, null, 0, 0);
        var river = new GateFixtures.Drawn().at(80, 152, 90, 10).to(240, 190, 85, 24, 8);
        var arms = new DeltaColumns.Builder();
        for (int x = 398; x <= 423; x++) arms.put(x, 186, DeltaColumns.encode(DeltaColumns.ARM, -2), 12);
        var line = GateFixtures.drawnVectors(ground, river).withDeltas(arms.build());
        var creeks = RillPlan.of(List.of(new RillPlan.Column(320, 144, 63, 64), new RillPlan.Column(320, 176, 64, 65)));
        try (var reader = GateFixtures.readerWith(ground, line)) {
            var island = new RealisticFluvialOverlay.Island(reader, 0, 0, 1015, 1015).withRills(creeks);
            var overlay = new RealisticFluvialOverlay(List.of(island), 256);
            var cell = new Cell();
            var scratch = overlay.newScratch();
            int stream = 0, creek = 0, arm = 0;
            for (int z = 132; z <= 206; z++) for (int x = 64; x <= 440; x++) {
                cell.reset().height = 101 / 256F;
                overlay.compose(cell, x, z, scratch);
                if (FluvialLandform.isRill(cell.fluvialLandform)) creek++;
                else if (cell.fluvialLandform == FluvialLandform.CHANNEL) {
                    if (x >= 398) arm++;
                    else stream++;
                } else continue;
                assertTrue(overlay.mayWetRiver(x, z, x, z));
                assertTrue(overlay.mayWetRiver(x - 96, z, x, z + 96));
                assertTrue(overlay.mayWetRiver(x, z - 96, x + 96, z));
            }
            assertTrue(stream > 100);
            assertEquals(2, creek);
            assertEquals(26, arm);
            assertFalse(overlay.mayWetRiver(480, 480, 576, 576));
        }
    }
}
