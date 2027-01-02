package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.data.worldgen.preset.settings.WorldRules;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.RealisticFluvialOverlay;
import raccoonman.reterraforged.world.worldgen.surface.fluvial.BeachPatch;
import raccoonman.reterraforged.world.worldgen.surface.fluvial.DesertBank;
import raccoonman.reterraforged.world.worldgen.surface.fluvial.RiverCover;

class SandBandTest {
    @Test
    void aPointBarTapersTowardsStraightWaterAndThePoolCutsItsBank() {
        double straight = SandBand.width(40, 0, 0, 0.6, 0);
        double shoulder = SandBand.width(40, 0.14, 0, 0.6, 0);
        double inner = SandBand.width(40, 0.4, -0.4, 0.6, 0);
        assertTrue(straight < shoulder && shoulder < inner && inner <= 12);
        assertTrue(SandBand.width(40, -0.4, 0.4, 1, 0.5) <= 2);
        assertTrue(SandBand.width(40, 0.14, 0.4, 0.6, 0) < shoulder);
        assertTrue(SandBand.width(40, 0, 0, 0.2, 0) < straight);
    }

    @Test
    void onlyOrdinaryDryBanksCanChangeCover() {
        try (var reader = new FluvialReader(RiverBandTest.table(RiverBandTest.straight(16)))) {
            var out = new BlockSample();
            reader.sample(140, 209, 90, out);
            assertEquals(SandBand.SOIL, cover(reader, out, RiverTypes.DESERT_GUEST));
            assertEquals(0, cover(reader, out, RiverTypes.DESERT_GUEST | RiverTypes.GORGE));
            out.columnClass = ColumnClass.of(0, ColumnClass.PLACE_LEVEE, ColumnClass.BAND_FLOODED, 0);
            assertEquals(0, cover(reader, out, RiverTypes.DESERT_GUEST));
            out.columnClass = ColumnClass.of(0, 0, ColumnClass.BAND_FLOODED, 0);
            out.lake = 0;
            assertEquals(0, cover(reader, out, RiverTypes.DESERT_GUEST));
            out.lake = -1;
            out.water = 90;
            assertEquals(0, cover(reader, out, RiverTypes.DESERT_GUEST));
        }
    }

    @Test
    void aDesertRiverKeepsTheGorgeMarkAtTheSourceOfItsStrip() {
        var form = RiverBandTest.straight(16);
        var v = form.vectors;
        var rows = RiverTable.rowStarts(v.start, v.x, v.z);
        var table = RiverTable.of(v.start, v.x, v.z, RiverTable.neutralColumns(rows[1], 1),
            new int[]{0}, new byte[]{(byte) (RiverTypes.DESERT_GUEST | RiverTypes.GORGE)}, new byte[]{1});
        try (var reader = GateFixtures.readerWith(form, v.withTable(table), "riverSurface", "1", "riverTable", "1")) {
            var out = new BlockSample();
            reader.sampleForPlacement(140, 200, 90, out);
            assertTrue(out.waterSegment >= 0);
            for (boolean dress : new boolean[]{false, true}) {
                int layers = (int) RiverDeposit.layers(reader, out, 140, 200, true, dress);
                assertTrue(RiverDeposit.guest(layers));
                assertEquals(dress, (layers >>> 16 & RiverGrowth.GORGE) != 0);
            }
        }
    }

    @Test
    void oldUnmanagedTilesNeverGiveAWadiDonorToADryGuestBank() {
        TestContexts.bootstrapMinecraft();
        var preset = TestContexts.withRules(TestContexts.preset(), WorldRules.BAR_FRONT);
        preset.biomes().enabled = false;
        var levels = new Levels(preset);
        assertTrue(levels.riverFaceCover && !levels.beachTurf);
        var form = RiverBandTest.straight(16);
        var v = form.vectors;
        int rows = RiverTable.rowStarts(v.start, v.x, v.z)[1];
        var columns = RiverTable.neutralColumns(rows, 0);
        Arrays.fill(columns[RiverTable.Column.REACH.ordinal()], (byte) ColumnClass.PLACE_BED);
        var table = RiverTable.of(v.start, v.x, v.z, columns, new int[]{0, 15, 25},
            new byte[]{RiverTypes.DESERT_GUEST, RiverTypes.WADI, RiverTypes.DESERT_GUEST}, new byte[]{1, 1, 1});
        try (var reader = GateFixtures.readerWith(form, v.withTable(table), "riverSurface", "1", "riverTable", "1")) {
            var island = new RealisticFluvialOverlay.Island(reader, 0, 0, 1016, 1016);
            var overlay = new RealisticFluvialOverlay(List.of(island), levels.worldHeight);
            var scratch = overlay.newScratch();
            int side = 16 << TestContexts.TILE_SIZE;
            for (int left : new int[]{0, side}) {
                var cells = new Cell[side * side];
                var steps = SideSteps.tile(scratch, cells, side, left, side, levels);
                var beach = new BeachPatch();
                var bank = new DesertBank();
                for (int i = 0; i < cells.length; i++) {
                    var cell = cells[i] = new Cell();
                    cell.height = levels.scale(90);
                    steps.column(i);
                    overlay.composeWithShores(cell, left + i % side, side + i / side, scratch);
                    if (RiverCover.needsPatch(cell)) beach.add(i);
                    if (RiverDeposit.oasis(cell.fluvialReach)) bank.add(i);
                }
                SideSteps.finish(scratch);
                beach.finish(cells, side, levels);
                bank.finish(cells, side);
                int dryGuest = 0, wetGuest = 0;
                for (Cell cell : cells) {
                    // Inspect the packed writer bits independently of the cover decoder.
                    int kind = (cell.fluvialFlags & 255) >>> 5;
                    if (kind == 5) assertEquals(FluvialLandform.CHANNEL, cell.fluvialLandform);
                    if (!RiverDeposit.guest(cell.fluvialReach)) continue;
                    if (cell.fluvialLandform == FluvialLandform.CHANNEL) wetGuest++;
                    else if (kind == SandBand.SOIL || kind == SandBand.BEACH) dryGuest++;
                }
                assertTrue(dryGuest > 0 && wetGuest > 0, "guest banks and water on tile " + left);
            }
        }
    }

    private static int cover(FluvialReader reader, BlockSample out, int type) {
        return SandBand.cover(reader, out, 140, 209, type, 0, 10, 0, 10, 8, RiverTable.CAUSE_RIGHT_SHIFT);
    }
}
