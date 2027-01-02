package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.List;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.RealisticFluvialOverlay;
import raccoonman.reterraforged.world.worldgen.surface.fluvial.FluvialWaterPlanner;
import raccoonman.reterraforged.world.worldgen.surface.fluvial.WaterSurfaceResolver;

import static org.junit.jupiter.api.Assertions.*;

class SignedWaterOverlayTest {
    @Test void gravelAcrossTheRiverKeepsItsRunningWaterAtAndBelowZero() {
        TestContexts.bootstrapMinecraft();
        var scale = new Levels(256, -17);
        for (int top : new int[]{-1, 0}) {
            var river = RapidRocksTest.river(StoredForm.CURRENT_PRODUCER, RiverTypes.NONE, 12, 0, 0, RapidRocksTest.HEAD);
            var h = river.header;
            h.read.riverSurface = h.read.poolLips = true;
            var header = new StoredForm.Header(h.version, h.originX, h.originZ, h.spacing, h.width, h.height, scale.waterY, h.read);
            var line = river.vectors;
            line.water[0] = line.water[1] = top;
            line.water[2] = line.water[3] = top - .25f;
            try (var reader = new FluvialReader(new StoredForm(header, river.tiles, line))) {
                var island = new RealisticFluvialOverlay.Island(reader, 0, 0, 1016, 1016);
                var overlay = new RealisticFluvialOverlay(List.of(island), scale.worldHeight);
                var cell = new Cell();
                var scratch = overlay.newScratch();
                FluvialWaterPlanner.ColumnSampler columns = (x, z) -> {
                    cell.reset().height = scale.scale(top + 20);
                    overlay.mark(cell, x, z, scratch);
                    overlay.compose(cell, x, z, scratch);
                    return cell;
                };
                var sample = new BlockSample();
                int first = 507, last = 493;
                for (int north : new int[]{480, 496}) {
                    var plan = FluvialWaterPlanner.plan(scale, columns, 480, north);
                    for (int z = Math.max(494, north); z <= Math.min(506, north + 15); z++) {
                        for (int x = 480; x < 496; x++) {
                            reader.sampleForPlacement(x, z, top + 20, sample);
                            if (!ColumnClass.running(sample.columnClass) || sample.landform != BlockSample.CHANNEL) continue;
                            first = Math.min(first, z);
                            last = Math.max(last, z);
                            columns.sample(x, z);
                            String where = x + "/" + z + " at " + top;
                            assertEquals(FluvialLandform.CHANNEL, cell.fluvialLandform, where);
                            assertTrue(ColumnClass.running(cell.fluvialClass), where);
                            assertEquals(top - 1, WaterSurfaceResolver.floorY(cell, scale), where);
                            assertEquals(top, WaterSurfaceResolver.surfaceY(cell, scale), where);
                            int p = x - 480 + 16 * (z - north);
                            assertEquals(top, plan.waterTop(p), where);
                            assertTrue(plan.hasWater(p), where);
                        }
                    }
                }
                assertTrue(first < 500 && last > 500, "gravel on both sides of the centre");
            }
        }
    }
}
