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
        var stored = table(plain);
        stored.header.read.softWaters = false;
        try (var reader = new FluvialReader(stored); var old = new FluvialReader(plain)) {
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

    // Project every chord, independently of the dry search and its window. A cap
    // on the next chord can be nearer than the normal to the local centreline.
    static double edge(FluvialReader r, RiverEdges section, int stream, int x, int z) {
        return projection(r, section, stream, x, z).distance();
    }

    record Projection(double distance, double arc) {}

    static Projection projection(FluvialReader r, RiverEdges section, int stream, int x, int z) {
        var v = r.v;
        double nearest = Double.POSITIVE_INFINITY, arc = 0;
        for (int q = v.start[stream]; q < v.start[stream + 1] - 1; q++) {
            double dx = v.x[q + 1] - v.x[q], dz = v.z[q + 1] - v.z[q];
            double t = Math.clamp(((x - v.x[q]) * dx + (z - v.z[q]) * dz) / (dx * dx + dz * dz), 0, 1);
            double offset = RiverSection.offset(v, q, t, x, z);
            double d = section.read(r, q, t).distance(offset);
            if (d < nearest) {
                nearest = d;
                arc = r.arcAt[q] + t * (r.arcAt[q + 1] - r.arcAt[q]);
            }
        }
        return new Projection(nearest, arc);
    }

    @ParameterizedTest
    @ValueSource(doubles = {0, 16})
    void bandsMoveWithBothShoresAndKeepTheirHeightLimits(double reach) {
        var stored = table(straight(reach));
        stored.header.read.softWaters = true;
        var section = new RiverEdges();
        var out = new BlockSample();
        try (var r = new FluvialReader(stored)) {
            for (int side : new int[] {-1, 1}) {
                for (int offset = 6; offset <= 17; offset++) {
                    int z = 200 + side * offset;
                    double d = edge(r, section, 0, 140, z);
                    r.sample(140, z, 90, out);
                    assertTrue(Double.isNaN(out.water));
                    assertEquals(d, out.distanceToWater, 1e-12);
                    int band = d <= 2 && Math.floor(out.height) == 90 ? ColumnClass.BAND_WET_EDGE
                        : d <= 6 ? ColumnClass.BAND_FLOODED : d <= 12 ? ColumnClass.BAND_BANK : ColumnClass.BAND_NONE;
                    assertEquals(ColumnClass.of(0, 0, band, 0), out.columnClass);
                }
            }
            r.sample(140, 216, 93, out);
            assertEquals(ColumnClass.BAND_BANK, ColumnClass.band(out.columnClass));
            r.sample(140, 216, 96, out);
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

    private static StoredForm join(boolean moving) {
        var flat = GateFixtures.flatForm(0, null, 0, 0);
        var v = GateFixtures.drawnVectors(flat, line(190, 86),
            new GateFixtures.Drawn().at(100, 210, 90, 8).to(200, 210, 90, 8, 4).to(240, 190, 86, 8, 4));
        v.end[1] = ChannelVectors.END_JOIN;
        v.receiving[1] = 0;
        var form = table(new StoredForm(flat.header, flat.tiles, v));
        form.header.read.softWaters = moving;
        return form;
    }

    @Test
    void theNearestEdgeWinsAtAJoinAndTiesUseIndexOrder() {
        var out = new BlockSample();
        try (var r = new FluvialReader(join(false))) {
            r.sample(140, 201, 90, out);
            assertEquals(ColumnClass.BAND_FLOODED, ColumnClass.band(out.columnClass));
            r.sample(140, 200, 90, out);
            assertEquals(ColumnClass.BAND_BANK, ColumnClass.band(out.columnClass));
        }
    }

    @Test
    void aTieOfTwoBanksUsesIndexOrder() {
        var out = new BlockSample();
        var section = new RiverEdges();
        try (var r = new FluvialReader(join(true))) {
            for (int x : new int[]{100, 140}) {
                for (int z = 198; z <= 202; z++) {
                    double first = edge(r, section, 0, x, z), second = edge(r, section, 1, x, z);
                    if (z == 200) assertEquals(first, second);
                    r.sample(x, z, 90, out);
                    assertEquals(Math.min(first, second), out.distanceToWater, 1e-12);
                    assertEquals(first <= second ? 86 : 90, out.edgeLevel);
                    int band = second < first && second <= 6 ? ColumnClass.BAND_FLOODED : ColumnClass.BAND_BANK;
                    assertEquals(band, ColumnClass.band(out.columnClass));
                }
            }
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
