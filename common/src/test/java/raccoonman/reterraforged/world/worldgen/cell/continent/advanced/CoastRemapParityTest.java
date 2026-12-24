package raccoonman.reterraforged.world.worldgen.cell.continent.advanced;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Random;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.data.worldgen.preset.settings.IslandGenerationMode;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.noise.NoiseUtil;

/** The edge of the point sampler against both remaps as they were with one cliff sample per pass. */
class CoastRemapParityTest {
    @BeforeAll
    static void bootstrap() {
        TestContexts.bootstrapMinecraft();
    }

    @Test
    void oneCliffSampleServesBothPasses() {
        for (var mode : new IslandGenerationMode[] {IslandGenerationMode.LEGACY, IslandGenerationMode.ENHANCED}) {
            var preset = TestContexts.preset();
            preset.world().continent.continentScale = 400;
            preset.island().enableArchipelago = true;
            preset.island().generationMode = mode;
            var context = GeneratorContext.makeUncached(preset, TestContexts.noise(preset), 11, TestContexts.TILE_SIZE, 1,
                TestContexts.BATCH_COUNT, null);
            try {
                var continent = (AdvancedContinentGenerator) context.generator.getHeightmap().continent();
                var random = new Random(3);
                var cell = new Cell();
                int band = 0, bays = 0;
                for (int i = 0; i < 60_000; i++) {
                    float x = random.nextInt(40_000) - 20_000, z = random.nextInt(40_000) - 20_000;
                    continent.apply(cell.reset(), x, z);
                    if (Float.isNaN(cell.continentEdgeBeforeBay)) continue;
                    float wx = continent.warp.getX(x, z, 0) * continent.frequency, wz = continent.warp.getZ(x, z, 0) * continent.frequency;
                    float before = cell.continentEdgeBeforeBay, shallow = continent.controlPoints.shallowOcean;
                    float expected = mode == IslandGenerationMode.ENHANCED ? continuous(continent, wx, wz, before) : legacy(continent, wx, wz, before);
                    assertEquals(Float.floatToRawIntBits(expected), Float.floatToRawIntBits(cell.continentEdge), mode + " at " + x + ", " + z);
                    if (before > shallow && before < continent.controlPoints.inland) band++;
                    if (before > shallow && cell.continentEdge < shallow) bays++;
                }
                assertTrue(band > 2_000, band + " remapped");
                assertEquals(mode == IslandGenerationMode.LEGACY, bays > 100, bays + " bays");
            } finally {
                context.close();
            }
        }
    }

    private static float legacy(AdvancedContinentGenerator continent, float x, float y, float distance) {
        distance = pass(continent, x, y, distance);
        if (distance < continent.controlPoints.inland && distance >= continent.controlPoints.shallowOcean) distance = pass(continent, x, y, distance);
        return distance;
    }

    private static float pass(AdvancedContinentGenerator continent, float x, float y, float distance) {
        if (distance > continent.controlPoints.shallowOcean && distance < continent.controlPoints.inland) {
            float alpha = distance / continent.controlPoints.inland;
            float cliff = continent.cliffNoise.compute(x, y, 0);
            distance = NoiseUtil.lerp(distance * cliff, distance, alpha);
            if (distance < continent.controlPoints.shallowOcean) {
                distance = continent.controlPoints.shallowOcean * continent.bayNoise.compute(x, y, 0);
            }
        }
        return distance;
    }

    private static float continuous(AdvancedContinentGenerator continent, float x, float y, float distance) {
        float shallow = continent.controlPoints.shallowOcean, inland = continent.controlPoints.inland;
        if (distance <= shallow || distance >= inland) return distance;
        float cliff = continent.cliffNoise.compute(x, y, 0), first = NoiseUtil.lerp(distance * cliff, distance, distance / inland);
        float nativeCoast = NoiseUtil.lerp(first * cliff, first, first / inland), offset = distance - shallow, range = inland - shallow;
        float shore = shallow + offset * NoiseUtil.lerp(cliff, 1.0F, offset / range);
        return Math.max(nativeCoast, Math.min(shore, shallow + range * 0.25F));
    }
}
