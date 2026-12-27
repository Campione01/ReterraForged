package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;
import raccoonman.reterraforged.world.worldgen.hydrology.rill.RillPlan;

import static org.junit.jupiter.api.Assertions.*;

class SideStepsTest {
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
