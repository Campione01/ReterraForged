package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import static org.junit.jupiter.api.Assertions.*;

import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.RealisticFluvialOverlay;
import raccoonman.reterraforged.world.worldgen.hydrology.rill.RillPlan;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.RiverLevels;
import raccoonman.reterraforged.world.worldgen.surface.fluvial.FluvialWaterPlacement;
import raccoonman.reterraforged.world.worldgen.surface.fluvial.WaterPlan;

class RiverBoundsTest {
    @Test void theWetScreenOfAWideRiverEndsAtItsStoredEdge() {
        var flat = GateFixtures.flatForm(0, null, 0, 0);
        var line = new GateFixtures.Drawn().at(64, 512, 90, 100).at(960, 512, 90, 100);
        var v = GateFixtures.drawnVectors(flat, line);
        var form = RiverEdgesTest.river(flat, v, RiverEdgesTest.meander(v.start, v.x, v.z));
        form.header.read.poolLips = form.header.read.riffleFronts = true;
        try (var marked = RiverEdgesTest.reader(form, true, true);
             var original = RiverEdgesTest.reader(form, false, true)) {
            var out = new BlockSample();
            for (var reader : new FluvialReader[]{marked, original}) {
                reader.sampleForPlacement(322, 561, 90, out);
                assertEquals(90, out.water);
                assertTrue(RiverBounds.mayWet(reader, 322, 561, 322, 561));
                reader.sampleForPlacement(322, 566, 90, out);
                assertTrue(Double.isNaN(out.water));
                assertFalse(RiverBounds.mayWet(reader, 322, 566, 322, 566));
            }
        }
    }

    @Test void aRillCannotMissMovingWaterOnASlant() {
        var flat = GateFixtures.flatForm(0, null, 0, 0);
        var line = new GateFixtures.Drawn().at(64, 128, 90, 5).at(160, 160, 90, 16).at(224, 144, 90, 16);
        var v = GateFixtures.drawnVectors(flat, line);
        var river = RiverEdgesTest.river(flat, v, RiverTable.neutral(v, 1));
        try (var reader = RiverEdgesTest.reader(river, true, true)) {
            var sample = new BlockSample();
            int wet = 0, skipped = 0;
            for (int z = 116; z <= 176; z++) for (int x = 52; x <= 224; x++) {
                reader.sample(x, z, 96, sample);
                boolean possible = RiverBounds.mayReceive(reader, x, z);
                if (!possible) skipped++;
                if (sample.stream < 0 || !Double.isFinite(sample.water)) continue;
                assertTrue(possible, x + "/" + z);
                wet++;
            }
            assertTrue(wet > 0 && skipped > 0);
        }
    }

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
                double level = cell.fluvialWaterLevel * 256.0 - 1e-3;
                assertTrue(RiverLevels.highest(overlay, x, z, new int[] { x, z, x, z }, false) >= level, x + "/" + z);
                assertTrue(RiverLevels.highest(overlay, x, z, new int[] { x - 96, z, x, z + 1 }, false) >= level, x + "/" + z);
            }
            assertTrue(stream > 100);
            assertEquals(2, creek);
            assertEquals(26, arm);
            assertFalse(overlay.mayWetRiver(480, 480, 576, 576));
            assertEquals(Double.NEGATIVE_INFINITY, RiverLevels.highest(overlay, 240, 190, new int[] { 480, 480, 576, 576 }, false));
            assertEquals(Double.NEGATIVE_INFINITY, RiverLevels.highest(overlay, 240, 190, new int[] { 64, 132, 440, 206 }, true), "old land has no such river");
        }
    }

    // A river 96 wide ends in a lake, its last step of a block on the slant right at the shore. The far corner of the flood lies in a
    // chunk that has the lake alone in its halo. Only the stored lines can tell it of the river.
    @Test void aChunkOfALakeTakesPartInTheFloodOfARiverItDoesNotSee() {
        TestContexts.bootstrapMinecraft();
        var preset = TestContexts.preset();
        var flat = GateFixtures.flatForm(0, new int[] { 20, 60, 64, 104 }, 96, 100.5F);
        double slant = Math.sqrt(.5);
        var line = new GateFixtures.Drawn().at(500 + 320 * slant, 500 - 320 * slant, 101.4, 96)
            .to(500 + 20 * slant, 500 - 20 * slant, 101.3, 96, 24).to(500 + 12 * slant, 500 - 12 * slant, 100.5, 96, 4).to(500, 500, 100.5, 96, 24);
        var v = GateFixtures.drawnVectors(flat, line);
        v.end[0] = ChannelVectors.END_LAKE;
        // A bed without any material has no mark of new land.
        var table = RiverTable.neutral(v, 1);
        Arrays.fill(table.grain, (byte) ColumnClass.GRAIN_GRAVEL_SAND);
        var form = RiverEdgesTest.river(flat, v, table);
        form.header.read.riverSurface = true;
        try (var reader = RiverEdgesTest.reader(form, true, true)) {
            var island = new RealisticFluvialOverlay.Island(reader, 0, 0, 1015, 1015);
            var overlay = new RealisticFluvialOverlay(List.of(island), new Levels(preset).worldHeight);
            var context = GeneratorContext.makeUncached(preset, TestContexts.noise(preset), 0, TestContexts.TILE_SIZE, 0, TestContexts.BATCH_COUNT, overlay);
            try {
                var cell = new Cell();
                for (int z = 512 - 17; z < 528 + 17; z++) for (int x = 480 - 17; x < 496 + 17; x++) {
                    context.lookup.applyCell(cell.reset(), x, z, false, false);
                    assertNotEquals(FluvialLandform.CHANNEL, cell.fluvialLandform, "the halo shows the river at " + x + "/" + z);
                }
                WaterPlan lake = FluvialWaterPlacement.plan(context, 480, 512);
                WaterPlan north = FluvialWaterPlacement.plan(context, 480, 496), east = FluvialWaterPlacement.plan(context, 496, 512);
                int flooded = 0;
                for (int i = 0; i < WaterPlan.CHUNK_SIZE; i++) {
                    int beside = source(east, WaterPlan.column(0, i)), above = source(north, WaterPlan.column(i, 15));
                    assertEquals(beside, source(lake, WaterPlan.column(15, i)), "x 495 and 496, z " + (512 + i));
                    assertEquals(above, source(lake, WaterPlan.column(i, 0)), "z 511 and 512, x " + (480 + i));
                    if (beside == 101) flooded++;
                    if (above == 101) flooded++;
                }
                assertTrue(flooded >= 16, "the river floods the lake by a block, " + flooded);
            } finally {
                context.close();
            }
        }
    }

    private static int source(WaterPlan plan, int column) {
        byte[] water = plan.profile(column);
        int i = water.length;
        while (i > 0 && water[i - 1] != WaterPlan.SOURCE) i--;
        return plan.bed(column) + i;
    }

    @Test void noColumnStandsHigherThanItsLineWhereverAFrontOrASillPutsTheWater() {
        var flat = GateFixtures.flatForm(0, null, 0, 0);
        // Nine steps in 896 blocks, first in a wide bed, then in one too narrow for a flood to be followed.
        var line = new GateFixtures.Drawn().at(64, 512, 99, 44).to(512, 512, 94.5, 44, 32).to(960, 512, 90, 12, 32);
        var v = GateFixtures.drawnVectors(flat, line);
        var form = RiverEdgesTest.river(flat, v, RiverEdgesTest.meander(v.start, v.x, v.z));
        form.header.read.poolLips = form.header.read.riffleFronts = form.header.read.riverSurface = true;
        try (var reader = RiverEdgesTest.reader(form, true, true)) {
            var out = new BlockSample();
            int wet = 0, moved = 0;
            for (int z = 476; z <= 548; z++) for (int x = 72; x <= 952; x++) {
                reader.sampleForPlacement(x, z, 104, out);
                if (!Double.isFinite(out.water)) continue;
                wet++;
                assertTrue(RiverBounds.highest(reader, x, z, x, z, false) >= out.water, x + "/" + z);
                if (x < 480) assertTrue(RiverBounds.highest(reader, x, z, x, z, true) >= out.water, x + "/" + z);
                // Along x the line falls evenly. A front keeps its column a block above or below that.
                if (Math.floor(out.water) != Math.floor(99 - (x - 64) / 896.0 * 9)) moved++;
            }
            assertTrue(wet > 10_000 && moved > 100, wet + " wet columns, " + moved + " moved");
            // The chord begins at 928. One flight of 32 blocks above it the line stands at 90.64.
            assertEquals(90.64, RiverBounds.highest(reader, 950, 500, 952, 524, false), .01);
            assertEquals(Double.NEGATIVE_INFINITY, RiverBounds.highest(reader, 900, 500, 952, 524, true), "12 wide");
            assertEquals(Double.NEGATIVE_INFINITY, RiverBounds.highest(reader, 100, 700, 400, 900, false));
        }
    }

    // In a flight of steps a front also takes the level of a station further up the stream. It stays within the flight.
    @Test void noColumnStandsHigherThanItsLineInARapidOrAtTheOutletOfALake() {
        assertBounded("four steps in 24 blocks", null, 10, 10, 24, 4);
        assertBounded("a step right at a lake", new int[] { 20, 20, 43, 64 }, 24, 4, 4, 1);
    }

    /** A stream along x with level water for lead blocks and its steps in the next run blocks. A lake is given by its nodes. */
    private static void assertBounded(String name, int[] lake, int width, int lead, int run, int steps) {
        var flat = GateFixtures.flatForm(0, lake, 104, 110.4F);
        var line = new GateFixtures.Drawn().at(340, 340, 110.4, width).to(340 + lead, 340, 110.4, width, 8)
            .to(340 + lead + run, 340, 110.4 - steps, width, 4).to(500 + lead + run, 340, 110.3 - steps, width, 8);
        var v = GateFixtures.drawnVectors(flat, line);
        var form = RiverEdgesTest.river(flat, v, RiverTable.neutral(v, 1));
        form.header.read.poolLips = form.header.read.riffleFronts = form.header.read.riverSurface = true;
        try (var reader = RiverEdgesTest.reader(form, true, true)) {
            var out = new BlockSample();
            int up = 0;
            double farthest = 0;
            for (int z = 340 - width; z <= 340 + width; z++) for (int x = 341; x <= 470; x++) {
                reader.sampleForPlacement(x, z, 118, out);
                if (!Double.isFinite(out.water) || out.waterSegment < 0) continue;
                double bound = RiverBounds.highest(reader, x, z, x, z, false);
                assertTrue(bound >= out.water, name + ", " + x + "/" + z + ": " + out.water + " over " + bound);
                int q = out.waterSegment;
                double back = x - 340 - (reader.arcAt[q] + out.waterParameter * (reader.arcAt[q + 1] - reader.arcAt[q]));
                if (back > 1) up++;
                farthest = Math.max(farthest, back);
            }
            assertTrue(up > 50 && farthest > 7, name + ": " + up + " columns with water from up the stream, farthest " + farthest);
        }
    }
}
