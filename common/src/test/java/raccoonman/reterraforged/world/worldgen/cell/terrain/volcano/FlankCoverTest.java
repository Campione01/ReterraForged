package raccoonman.reterraforged.world.worldgen.cell.terrain.volcano;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.cell.terrain.ConeTerrain;
import raccoonman.reterraforged.world.worldgen.cell.terrain.ConeTerrain.Surface;

class FlankCoverTest {
    @Test
    void theRoutedEdgeUsesOnlyTheSurvivingFlow() {
        var vent = new VolcanoField.Vent(-4920, 17, 42, 64);
        var palette = new ConeTerrain.Palette(vent.seed(), 800);
        byte[] marks = new byte[16];
        float[] rock = new float[16];
        marks[5] = Flank.FAN;
        marks[6] = (byte) Flank.SCREE;
        marks[9] = marks[10] = Flank.FLOW;
        rock[9] = rock[10] = 8;
        var grid = new Flank(vent, 32, 4, new float[16], rock, marks);

        assertEquals(Surface.FAN, FlankCover.at(palette, grid, 0, .2F, .1F, 500, 1, .3F, 3, 0).surface());
        assertEquals(Surface.SCREE, FlankCover.at(palette, grid, 0, .7F, .1F, 516, 1, .3F, 3, 0).surface());
        assertEquals(Surface.ASH, FlankCover.at(palette, grid, 0, .2F, .05F, 500, 1, .3F, 3, .4F).surface());
        assertEquals(Surface.OLD_FLOW, FlankCover.at(palette, grid, 0, .2F, .1F, 500, 3, .3F, 3, .8F).surface());
        assertEquals(Surface.MARGIN, FlankCover.at(palette, grid, 0, .2F, .4F, 500, 10, .3F, 3, 4).surface());
        var core = FlankCover.at(palette, grid, 0, .2F, .9F, 500, 26, .3F, 3, 8);
        assertEquals(Surface.FRESH_FLOW, core.surface());
        assertSame(core, FlankCover.at(palette, grid, 0, .3F, .9F, 503, 26, .3F, 3, 8));
        assertEquals(Surface.ROCK, FlankCover.at(palette, grid, 0, .2F, .9F, 500, 26, .3F, -12, 0).surface());
    }
}
