package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.RealisticFluvialOverlay;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.RealisticFluvialOverlay.Island;

class TileOwnersTest {
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void placementReadsTheMarkedIslandAcrossChunkAndOwnershipEdges(boolean soft) {
        var river = RiverBandTest.table(RiverBandTest.straight(16));
        river.header.read.softWaters = soft;
        var slope = GateFixtures.flatForm(0, null, 0, 0)
            .withBlockFacts(BlockFacts.EMPTY.withUnattachedRuns(1, runs -> runs.add(200, 140, 142)));
        try (var first = new FluvialReader(river);
             var exact = FluvialReader.fromStored(slope.header, (tx, tz) -> null, slope.vectors, slope.adaptiveFacts())) {
            var overlay = new RealisticFluvialOverlay(List.of(new Island(first, 128, 192, 151, 207),
                new Island(exact, 140, 200, 141, 200)), 256);
            var placement = overlay.forTile(2);
            var sample = new BlockSample();
            for (int chunk = 3; chunk >= 0; chunk--) {
                var fill = placement.forFill();
                for (int i = 0; i < 256; i++) {
                    int x = 128 + (chunk & 1) * 16 + (i & 15), z = 192 + (chunk >> 1) * 16 + (i >> 4);
                    boolean owned = fill.selectForMark(x, z, chunk & 1, chunk >> 1, i);
                    assertEquals(overlay.owns(x, z), owned);
                    if (!owned) continue;
                    Cell a = terrain(), b = terrain();
                    fill.mark(a, x, z, sample);
                    overlay.mark(b, x, z);
                    assertEquals(b.erosionMask, a.erosionMask);
                    assertEquals(b.fluvialLandform, a.fluvialLandform);
                }
            }
            for (int z = 192; z < 224; z++) {
                for (int x = 128; x < 160; x++) {
                    boolean owned = placement.selectForPlacement(x - 128, z - 192, x, z);
                    assertEquals(x < 152 && z < 208, owned);
                    if (!owned) continue;
                    Cell a = terrain(), b = terrain();
                    assertEquals(overlay.compose(b, x, z), placement.compose(a, x, z, sample));
                    assertEquals(Float.floatToRawIntBits(b.height), Float.floatToRawIntBits(a.height));
                    assertEquals(Float.floatToRawIntBits(b.fluvialWaterLevel), Float.floatToRawIntBits(a.fluvialWaterLevel));
                    assertEquals(b.fluvialLandform, a.fluvialLandform);
                    if (z == 200 && x >= 139 && x <= 142) {
                        assertEquals(x == 139 || x == 142, a.fluvialLandform == FluvialLandform.CHANNEL);
                    }
                }
            }
            assertTrue(exact.owned(140, 200));
            exact.sampleBeforeShore(140, 200, 96, sample);
            assertTrue(sample.owned);
            exact.sampleBeforeShore(142, 200, 96, sample);
            assertFalse(sample.owned);
            first.sampleBeforeShore(140, 200, 96, sample);
            assertTrue(sample.owned);
            first.sampleBeforeShore(-1, 200, 96, sample);
            assertFalse(sample.owned);
        }
    }

    private static Cell terrain() {
        Cell cell = new Cell();
        cell.height = 96f / 256;
        return cell;
    }
}
