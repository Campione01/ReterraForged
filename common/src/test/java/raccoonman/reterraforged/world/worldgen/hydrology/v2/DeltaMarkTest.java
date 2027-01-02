package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.MouthPlanTest.*;

/** The biome mark of a river column under a delta front. Landmasses of 0.0.11 and 0.0.11.1 have deltas and no river table. */
class DeltaMarkTest {
    @Test void aFrontThatStandsAboveTheBedMakesSeaOfAnOldRiverInTheMarkToo() {
        // Twenty-four blocks wide and three deep, level with the sea. The bed rises to one block at the edge.
        var form = shoreAt(400, SEA, 3, SEA, true, new Profile(24, 0, 0, 6, 0)).form();
        assertNull(form.vectors.table);
        var columns = new DeltaColumns.Builder();
        for (int x = -60; x <= 0; x++) for (int z = -11; z <= 11; z++) {
            columns.put(x, z, DeltaColumns.encode(DeltaColumns.LAND, -0.25 * (1 + Math.floorMod(x + 5 * z, 13))), 0);
        }
        int sea = 0, river = 0;
        try (var reader = FluvialReader.forVerification(form.withDeltas(columns.from(24, 0).build(false), form.tiles))) {
            var mark = new BlockSample();
            var placed = new BlockSample();
            // Raw ground above the sea and below it.
            for (double base : new double[]{SEA + 1.5, SEA - 1.5}) for (int x = -60; x <= 0; x++) for (int z = -11; z <= 11; z++) {
                FilterMark.read(reader, x, z, base, mark);
                reader.sampleForPlacement(x, z, base, placed);
                String at = x + "/" + z + " on " + base;
                assertEquals(placed.landform, mark.landform, at);
                assertEquals(placed.stream, mark.stream, at);
                assertEquals(placed.channelWidth, mark.channelWidth, at);
                if (placed.landform == BlockSample.SEA) sea++;
                else if (placed.landform == BlockSample.CHANNEL) river++;
            }
        }
        assertTrue(sea > 200 && river > 200, "sea " + sea + ", river " + river);
    }
}
