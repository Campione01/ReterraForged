package raccoonman.reterraforged.world.worldgen.util;

import net.minecraft.core.Holder;
import net.minecraft.world.level.biome.*;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.biome.ClimatePointCache;
import raccoonman.reterraforged.world.worldgen.densityfunction.CellSampler;
import raccoonman.reterraforged.world.worldgen.densityfunction.PointCellCache;

import static org.junit.jupiter.api.Assertions.*;

class WorldgenReuseTest {
    @BeforeAll static void bootstrap() { TestContexts.bootstrapMinecraft(); }

    @Test void regionKeyIncludesStatusAndRequiredFlag() {
        Object status = new Object();
        var entry = new RegionChunkMemo<>(-2, 8, status, true, "chunk");
        assertEquals("chunk", entry.find(-2, 8, status, true));
        assertNull(entry.find(-2, 8, status, false));
        assertNull(entry.find(-2, 8, new Object(), true));
        assertNull(entry.find(-2, 9, status, true));
        assertNull(entry.find(2, 8, status, true));
    }

    @Test void biomeCacheChecksWholeCoordinatesAndSamplerIdentity() {
        var biome = Holder.direct(new Biome.BiomeBuilder().hasPrecipitation(true).temperature(0.8f).downfall(0.4f)
            .specialEffects(new BiomeSpecialEffects.Builder().waterColor(0).waterFogColor(0).fogColor(0).skyColor(0).build())
            .mobSpawnSettings(MobSpawnSettings.EMPTY).generationSettings(BiomeGenerationSettings.EMPTY).build());
        Object source = new Object(), sampler = new Object();
        ClimatePointCache.store(source, sampler, -1, -127, -6, biome);
        assertSame(biome, ClimatePointCache.find(source, sampler, -1, -127, -6));
        assertNull(ClimatePointCache.find(source, sampler, -1, -127, (1 << 21) - 6));
        assertNull(ClimatePointCache.find(source, new Object(), -1, -127, -6));
        assertNull(ClimatePointCache.find(new Object(), sampler, -1, -127, -6));
    }

    @Test void repeatedPointsMatchAllSingleSlotFieldsBeforeAndAfterTilePublication() {
        var context = TestContexts.cached(87654321);
        try {
            var lookup = context.lookup;
            var direct = lookup.sampleIdentity(0, 0);
            for (int pass = 0; pass < 2; pass++) {
                if (pass == 1) {
                    context.cache.provide(0, 0);
                    assertNotSame(direct, lookup.sampleIdentity(0, 0));
                }
                var expected = new CellSampler.Cache2d();
                for (int i = 0; i < 256; i++) {
                    int x = (i * 13) % 97, z = (i * 31) % 97;
                    var a = expected.getAndUpdate(lookup, x, z, true);
                    var b = PointCellCache.get(lookup, x, z, true);
                    assertNotNull(b);
                    for (var field : CellSampler.Field.values()) {
                        assertEquals(field.read(a, lookup.getHeightmap()), field.read(b, lookup.getHeightmap()), field.name());
                    }
                }
            }
        } finally {
            CellSampler.clearThreadLocalCache();
            GeneratorContext.closeQuietly(context);
        }
    }
}
