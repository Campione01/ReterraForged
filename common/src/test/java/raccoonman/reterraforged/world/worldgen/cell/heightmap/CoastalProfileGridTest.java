package raccoonman.reterraforged.world.worldgen.cell.heightmap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashSet;
import java.util.Set;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.data.worldgen.preset.settings.WorldSettings.ControlPoints;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.CellPopulator;
import raccoonman.reterraforged.world.worldgen.cell.continent.Continent;
import raccoonman.reterraforged.world.worldgen.cell.rivermap.Rivermap;
import raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainType;
import raccoonman.reterraforged.world.worldgen.cell.terrain.populator.OceanPopulator;
import raccoonman.reterraforged.world.worldgen.noise.module.Noises;

class CoastalProfileGridTest {
    private static final Levels LEVELS = new Levels(256, 63);
    private static final ControlPoints POINTS = new ControlPoints(0.8F, 0.4F, 0.2F, 0.3F, 0.4F, 0.5F, 0.7F);
    private static final float SHELF_EDGE = 0.25F;

    @Test
    void theProfileSharesItsCoarseSamplesAcrossAdjacentPatches() {
        Set<Long> samples = new HashSet<>();
        Set<Long> anchors = new HashSet<>();
        Heightmap heightmap = heightmap((cell, x, z) -> {
            int gx = (int) x;
            int gz = (int) z;
            assertEquals(0, Math.floorMod(gx, 32), "world-aligned sample x");
            assertEquals(0, Math.floorMod(gz, 32), "world-aligned sample z");
            long key = ((long) gx << 32) | Integer.toUnsignedLong(gz);
            samples.add(key);
            if (((gx | gz) & 63) == 0) assertTrue(anchors.add(key), "overlapping tiles share exact anchors");
            cell.height = LEVELS.water(z < 200.0F ? -10 : 10);
            cell.terrain = z < 200.0F ? TerrainType.SHALLOW_OCEAN : TerrainType.FLATS;
        });
        heightmap.shapeShore(wetColumn(), -1, -17);
        assertEquals(23 * 23, anchors.size(), "only the first patch's anchor window is sampled");
        heightmap.shapeShore(wetColumn(), 1, -17);
        assertEquals(27 * 23, anchors.size(), "the next patch adds only its four new anchor columns");
        assertTrue(samples.stream().anyMatch(key -> ((int) (key >> 32) & 63) == 32), "the intermediate shore knots are sampled");
    }


    @Test
    void aUniformOceanUsesOnlyTheLargerSamplingGrid() {
        Heightmap map = heightmap((cell, x, z) -> {
            assertEquals(0, Math.floorMod((int) x, 64), "uniform ocean sample x");
            assertEquals(0, Math.floorMod((int) z, 64), "uniform ocean sample z");
            cell.height = LEVELS.water(-10);
            cell.terrain = TerrainType.SHALLOW_OCEAN;
        });
        Cell cell = wetColumn();
        map.shapeShore(cell, -19, 11);
        assertEquals(LEVELS.water(-25), cell.height, 1.0E-6F);
    }

    @Test
    void theOpenOceanJoinRequiresMarineSupport() {
        Heightmap marine = heightmap((cell, x, z) -> {
            cell.height = LEVELS.water(-10);
            cell.terrain = TerrainType.SHALLOW_OCEAN;
        });
        Heightmap isolated = heightmap((cell, x, z) -> {
            cell.height = LEVELS.water(-10);
            cell.terrain = TerrainType.FLATS;
        });
        Cell open = wetColumn();
        Cell closed = wetColumn();
        marine.shapeShore(open, -19, 11);
        isolated.shapeShore(closed, -19, 11);
        assertEquals(LEVELS.water(-25), open.height, 1.0E-6F);
        assertEquals(LEVELS.water(-10), closed.height, 0.0F);
    }


    @Test
    void aSmallBankBetweenKnotsStillShapesTheNearbyShelf() {
        Heightmap map = heightmap((cell, x, z) -> {
            boolean top = x == 16.0F && z == 16.0F;
            boolean shoulder = x == 0.0F && z == 0.0F;
            cell.height = LEVELS.water(top ? 4 : shoulder ? -6 : -20);
            cell.terrain = top || shoulder ? TerrainType.FLATS : TerrainType.SHALLOW_OCEAN;
        });
        Cell nearby = wetColumn();
        nearby.height = LEVELS.water(-20);
        map.shapeShore(nearby, 42, 25);
        assertTrue(nearby.height > LEVELS.water(-10), "the sub-grid bank guides the shelf");
        assertTrue(nearby.height < LEVELS.water, "the bank's shelf stays submerged");
    }

    @Test
    void theMarineFloodStartsWithWetNeighboursOfAnOceanSeed() {
        Heightmap map = heightmap((cell, x, z) -> {
            cell.height = LEVELS.water(-20);
            cell.terrain = x == 0.0F && z == 0.0F ? TerrainType.SHALLOW_OCEAN : TerrainType.FLATS;
        });
        Cell connected = wetColumn();
        Cell outside = wetColumn();
        map.shapeShore(connected, 160, 0);
        map.shapeShore(outside, 512, 0);
        assertEquals(LEVELS.water(-25), connected.height, 1.0E-6F);
        assertEquals(LEVELS.water(-10), outside.height, 0.0F);
    }

    private static Heightmap heightmap(CellPopulator surface) {
        var ocean = new OceanPopulator(TerrainType.DEEP_OCEAN, Noises.constant(LEVELS.water(-25)));
        var continent = new Continent() {
            @Override
            public void apply(Cell cell, float x, float z) {
                cell.continentEdge = SHELF_EDGE;
            }

            @Override
            public float getEdgeValue(float x, float z) {
                return SHELF_EDGE;
            }

            @Override
            public long getNearestCenter(float x, float z) {
                throw new UnsupportedOperationException();
            }

            @Override
            public Rivermap getRivermap(int x, int z) {
                throw new UnsupportedOperationException();
            }
        };
        return new Heightmap(surface, (cell, x, z) -> {}, continent, null, LEVELS, POINTS, 1.0F,
            Noises.constant(0.0F), null, false, 0.0F, false, new CoastalProfile(ocean, 1.0F));
    }

    private static Cell wetColumn() {
        var cell = new Cell();
        cell.height = LEVELS.water(-10);
        cell.terrain = TerrainType.SHALLOW_OCEAN;
        cell.continentEdgeBeforeBay = SHELF_EDGE;
        return cell;
    }
}
