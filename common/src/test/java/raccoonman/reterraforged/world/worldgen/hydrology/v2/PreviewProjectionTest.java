package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.List;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.RealisticFluvialOverlay;

import static org.junit.jupiter.api.Assertions.*;

class PreviewProjectionTest {
    private record Hill(int units) implements PreviewProjection.RawBase, FilterMark.Divides {
        public double at(int x, int z) {
            double height = LakeOutlineTest.LEVEL + 0.3 * (z - 570 - 6 * Math.sin(x / 17.0));
            return (float) (height / units) * units;
        }

        public FilterMark.Divide at(int x, int z, double level) {
            return FilterMark.Divide.on(at(x, z), level);
        }
    }

    @Test
    void exactPointsAndFlowSeeTheSameWorkedShoreFloorAsTheTile() {
        int x = 459, z = 564, units = 512;
        var hill = new Hill(units);
        var land = LakeOutlineTest.land((i, j) -> j < LakeOutlineTest.SHORE, 2, 3, 0, 0);
        var id = new PreviewProjection.Identity("shore", 1);
        var request = new PreviewProjection.Request(PreviewProjection.Status.READY, id);
        var pixel = new PreviewProjection.Pixel();
        var tops = new Round6Contracts.Quantizer() {
            public int solidTopY(double ground) { return (int) Math.floor(ground); }
            public int waterTopY(double water) { return (int) Math.floor(water); }
        };
        try (var reader = new FluvialReader(land); var detail = new FluvialReader.PointDetail()) {
            var island = new RealisticFluvialOverlay.Island(reader, 0, 0, 1140, 1140);
            var tile = new RealisticFluvialOverlay(List.of(island), units);
            var sample = tile.newScratch();
            var flow = new Round6Contracts.PointFacts();
            for (int change : new int[] {-3, 0, 1}) {
                Cell cell = new Cell();
                cell.height = (float) (hill.at(x, z) / units);
                tile.mark(cell, x, z, sample);
                assertEquals(FluvialLandform.LAKE, cell.fluvialLandform);
                assertFalse(cell.erosionMask);
                cell.height += (float) change / units;
                double raw = cell.height * units;
                tile.compose(cell, x, z, sample);
                double floor = cell.height * units;
                assertTrue(PreviewProjection.sample(id, request, (a, b) -> raw, reader, island.rills(), false, tops, x, z, pixel, hill));
                reader.samplePreviewPoint(x, z, raw, flow, detail, tops, island.rills(), false, hill);
                assertAll(
                    () -> assertEquals(floor, pixel.facts().ground, 1e-4),
                    () -> assertEquals(tops.solidTopY(floor), pixel.solidY()),
                    () -> assertEquals(tops.solidTopY(floor), flow.solidTopY),
                    () -> assertEquals(raw, flow.rawGround),
                    () -> assertEquals(0, detail.materialSample().filtered));
            }
        }
    }
}
