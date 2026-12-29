package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

public class RiverBandTest {
    public static StoredForm straight(double sideReach) {
        var flat = GateFixtures.flatForm(0, null, 0, 0, "sideReach", Double.toString(sideReach));
        var v = GateFixtures.drawnVectors(flat, line(200, 90));
        return new StoredForm(flat.header, flat.tiles, v);
    }

    public static StoredForm table(StoredForm form) {
        return form.withRiverTable(RiverTable.neutral(form.vectors, form.header.read.freeboard));
    }

    private static GateFixtures.Drawn line(int z, double water) {
        return new GateFixtures.Drawn().at(100, z, water, 8).to(260, z, water, 8, 4);
    }

    @ParameterizedTest
    @ValueSource(doubles = {0, 16})
    void distancesStartAtTheWetEdgeAndHeightsUseFinishedBlocks(double reach) {
        var plain = straight(reach);
        var out = new BlockSample();
        try (var reader = new FluvialReader(table(plain)); var old = new FluvialReader(plain)) {
            for (int side : new int[] {-1, 1}) {
                for (int distance : new int[] {2, 6, 12, 13}) {
                    int z = 200 + side * (4 + distance);
                    reader.sample(140, z, 90, out);
                    int band = switch (distance) {
                        case 2 -> ColumnClass.BAND_WET_EDGE;
                        case 6 -> ColumnClass.BAND_FLOODED;
                        case 12 -> ColumnClass.BAND_BANK;
                        default -> ColumnClass.BAND_NONE;
                    };
                    assertEquals(ColumnClass.of(0, 0, band, 0), out.columnClass);
                    old.sample(140, z, 90, out);
                    assertEquals(0, out.columnClass);
                }
            }
            reader.sample(140, 216, 93, out);
            assertEquals(ColumnClass.BAND_BANK, ColumnClass.band(out.columnClass));
            reader.sample(140, 216, 96, out);
            assertEquals(0, out.columnClass);
        }
    }

    @Test
    void aGroundMarkDoesNotHideItsBand() {
        var out = new BlockSample();
        out.edgeLevel = 90;
        out.height = 91;
        out.water = Double.NaN;
        out.lake = out.relict = -1;
        out.distanceToWater = 6;
        for (int place : new int[] {ColumnClass.PLACE_FAN, ColumnClass.PLACE_BACK_SWAMP}) {
            out.columnClass = ColumnClass.of(0, place, 0, 0);
            RiverBand.apply(out);
            assertEquals(ColumnClass.of(0, place, ColumnClass.BAND_FLOODED, 0), out.columnClass);
        }
    }

    @Test
    void theNearestEdgeWinsAtAJoinAndTiesUseIndexOrder() {
        var flat = GateFixtures.flatForm(0, null, 0, 0);
        var v = GateFixtures.drawnVectors(flat, line(190, 86),
            new GateFixtures.Drawn().at(100, 210, 90, 8).to(200, 210, 90, 8, 4).to(240, 190, 86, 8, 4));
        v.end[1] = ChannelVectors.END_JOIN;
        v.receiving[1] = 0;
        var out = new BlockSample();
        try (var r = new FluvialReader(table(new StoredForm(flat.header, flat.tiles, v)))) {
            r.sample(140, 201, 90, out);
            assertEquals(ColumnClass.BAND_FLOODED, ColumnClass.band(out.columnClass));
            r.sample(140, 200, 90, out);
            assertEquals(ColumnClass.BAND_BANK, ColumnClass.band(out.columnClass));
        }
    }

    @Test
    void neitherDryBedsNorOldWaterGiveBands() {
        var out = new BlockSample();
        try (var r = new FluvialReader(oldWater())) {
            r.sample(140, 212, 92, out);
            assertTrue(Double.isNaN(out.water));
            assertEquals(1, out.relict);
            assertEquals(0, out.columnClass);
            r.sample(140, 266, 90, out);
            assertEquals(0, out.columnClass);
        }
    }

    /** Quick Hydrology leaves no history, from which the full mode takes its relics. */
    @Test
    void theMapOfTheEditorKnowsOldChannelsWithoutAHistory() {
        var id = new PreviewProjection.Identity("old water", 0);
        var request = new PreviewProjection.Request(PreviewProjection.Status.READY, id);
        var pixel = new PreviewProjection.Pixel();
        var tops = new Round6Contracts.Quantizer() {
            @Override public int solidTopY(double ground) { return (int) Math.floor(ground); }
            @Override public int waterTopY(double water) { return (int) Math.floor(water); }
        };
        try (var r = new FluvialReader(oldWater())) {
            assertTrue(PreviewProjection.sample(id, request, (x, z) -> 92, r, tops, 140, 260, pixel));
            assertEquals(2, pixel.relict(), "the loop");
            assertTrue(pixel.relictEdge() < 0);
            assertTrue(PreviewProjection.sample(id, request, (x, z) -> 92, r, tops, 140, 212, pixel));
            assertEquals(1, pixel.relict(), "the dry bed");
            for (int z : new int[] {200, 330}) {
                assertTrue(PreviewProjection.sample(id, request, (x, y) -> 92, r, tops, 140, z, pixel));
                assertEquals(Round6Contracts.NO_KEY, pixel.relict(), "the river and the plain, z " + z);
            }
        }
    }

    /** A river, a dry bed beside it and a loop that it has left. */
    private static StoredForm oldWater() {
        var flat = GateFixtures.flatForm(0, null, 0, 0);
        var lines = GateFixtures.drawnVectors(flat, line(200, 90), line(212, 90), line(260, 90));
        var v = ChannelVectors.of(lines.start, lines.x, lines.z, lines.water, lines.depth, lines.width, lines.order,
            lines.receiving, new byte[] {ChannelVectors.END_OCEAN, ChannelVectors.END_CLOSED, ChannelVectors.END_CLOSED},
            new byte[] {ChannelVectors.KIND_ACTIVE, ChannelVectors.KIND_DRY_RIVER, ChannelVectors.KIND_OXBOW},
            new int[] {-1, -1, 0}, new float[] {0, 0, 0.5f}, lines.lakeLevel, lines.lakeNodes,
            0, 0, lines.cellsX, lines.cellsZ, lines.cellStart, lines.cellSegment);
        return new StoredForm(table(flat).header, flat.tiles, v.withTable(RiverTable.neutral(v, 1)));
    }
}
