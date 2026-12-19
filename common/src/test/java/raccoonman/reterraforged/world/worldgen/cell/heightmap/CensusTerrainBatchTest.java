package raccoonman.reterraforged.world.worldgen.cell.heightmap;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;

import org.junit.jupiter.api.Test;

import com.mojang.serialization.Lifecycle;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.RegistrationInfo;
import raccoonman.reterraforged.data.worldgen.preset.PresetTerrainTypeNoise;
import raccoonman.reterraforged.registries.RTFRegistries;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.continent.Continent;
import raccoonman.reterraforged.world.worldgen.cell.continent.ContinentLerper2;
import raccoonman.reterraforged.world.worldgen.cell.continent.ContinentLerper3;
import raccoonman.reterraforged.world.worldgen.cell.rivermap.Rivermap;
import raccoonman.reterraforged.world.worldgen.cell.terrain.Blender;
import raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainType;
import raccoonman.reterraforged.world.worldgen.cell.terrain.populator.OceanPopulator;
import raccoonman.reterraforged.world.worldgen.cell.terrain.populator.TerrainPopulator;
import raccoonman.reterraforged.world.worldgen.cell.terrain.region.RegionLerper;
import raccoonman.reterraforged.world.worldgen.cell.terrain.region.RegionSelector;
import raccoonman.reterraforged.world.worldgen.noise.module.Noise;
import raccoonman.reterraforged.world.worldgen.noise.module.Noises;

class CensusTerrainBatchTest {
    @Test
    void sharedGroundCacheAcrossShiftedSeedsMatchesPointSampling() {
        TestContexts.bootstrapMinecraft();
        var pointMap = inlandHeightmap();
        var batch = new CensusTerrainBatch(inlandHeightmap(), 256);
        var cells = new Cell[256];
        var x = new float[256];
        var z = new float[256];
        for (int i = 0; i < cells.length; i++) {
            cells[i] = new Cell.GeometrySample();
            x[i] = i % 16;
            z[i] = i / 16;
        }
        batch.lattice(cells, x, z, cells.length);
        var point = new Cell.GeometrySample();
        for (int i = 0; i < cells.length; i++) {
            pointMap.applyLatticeTerrain(point.reset(), x[i], z[i]);
            assertEquals(Float.floatToRawIntBits(point.height), Float.floatToRawIntBits(cells[i].height),
                    "ground at " + x[i] + "," + z[i]);
        }
    }

    @SuppressWarnings("deprecation")
    private static Heightmap inlandHeightmap() {
        // At the origin the first read caches zero. The shifted seed alone would give nonzero noise.
        Noise cached = Noises.cache2d(Noises.white(0, 1));
        var registry = new MappedRegistry<>(RTFRegistries.NOISE, Lifecycle.stable());
        var ground = registry.register(PresetTerrainTypeNoise.GROUND,
                Noises.add(cached, Noises.shiftSeed(cached, 32)), RegistrationInfo.BUILT_IN);
        registry.freeze();

        var zero = Noises.zero();
        var recipe = new TerrainPopulator(TerrainType.FLATS, new Noises.HolderHolder(ground), zero, zero, zero, 1.0F);
        var regional = new RegionLerper(recipe, new RegionSelector(List.of(recipe)));
        var land = new Blender(zero, regional, recipe, 0.3F, 0.8F, 0.5F);
        var ocean = new OceanPopulator(TerrainType.DEEP_OCEAN, zero);
        var points = TestContexts.preset().world().controlPoints;
        var sea = new ContinentLerper3(ocean, ocean, ocean, points.deepOcean, points.shallowOcean, points.coast);
        var terrain = new ContinentLerper2(sea, land, points.shallowOcean, points.inland);
        var continent = new Continent() {
            @Override public void apply(Cell cell, float x, float z) { cell.continentEdge = 1.0F; }
            @Override public float getEdgeValue(float x, float z) { return 1.0F; }
            @Override public long getNearestCenter(float x, float z) { throw new UnsupportedOperationException(); }
            @Override public Rivermap getRivermap(int x, int z) { throw new UnsupportedOperationException(); }
        };
        return new Heightmap(terrain, (cell, x, z) -> cell.terrainRegionEdge = 1.0F, continent, null,
                new Levels(256, 63), points, 0.5F, zero, null);
    }
}
