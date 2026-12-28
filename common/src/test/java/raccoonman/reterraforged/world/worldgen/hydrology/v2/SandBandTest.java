package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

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

    private static int cover(FluvialReader reader, BlockSample out, int type) {
        return SandBand.cover(reader, out, 140, 209, type, 0, 10, 0, 10, 8, RiverTable.CAUSE_RIGHT_SHIFT);
    }
}
