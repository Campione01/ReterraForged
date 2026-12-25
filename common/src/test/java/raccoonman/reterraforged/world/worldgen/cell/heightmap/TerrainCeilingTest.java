package raccoonman.reterraforged.world.worldgen.cell.heightmap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;

class TerrainCeilingTest {
    @BeforeAll
    static void bootstrap() {
        TestContexts.bootstrapMinecraft();
    }

    @Test
    void preservesLowTerrainAndPeakOrderingEvenBeyondTheBuildLimit() {
        var world = TestContexts.preset().world().properties;
        world.worldHeight = 512;
        world.seaLevel = 63;
        var ceiling = TerrainCeiling.make(world);
        assertEquals(384 / 256.0F, ceiling.start());
        assertEquals(496 / 256.0F, ceiling.maximum());
        assertEquals(-0.2F, ceiling.apply(-0.2F));
        assertEquals(ceiling.start(), ceiling.apply(ceiling.start()));
        assertEquals(ceiling.tail(), ceiling.apply(ceiling.start() + 1.0F));
        assertTrue(ceiling.apply(449 / 256.0F) < ceiling.apply(486 / 256.0F));
        assertTrue(ceiling.apply(3.0F) < ceiling.apply(4.0F));
        assertTrue(ceiling.apply(1000.0F) < ceiling.maximum());
    }

    @Test
    void shortWorldReservesHeadroomAndCompressesOnlyOnceAfterBlending() {
        var world = TestContexts.preset().world().properties;
        world.worldHeight = 128;
        world.seaLevel = 63;
        var ceiling = TerrainCeiling.make(world);
        Cell cell = new Cell();
        ceiling.wrap((target, x, z) -> target.height = 1.5F).apply(cell, 0, 0);
        assertEquals(ceiling.apply(1.5F), cell.height);
        assertTrue(cell.height < 120.0F / 128);
        assertTrue(cell.height > ceiling.start());
        assertEquals(63.0F / 128, ceiling.apply(63.0F / 128));
    }
}
