package raccoonman.reterraforged.world.worldgen.noise.module;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Random;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.data.worldgen.preset.settings.WorldRules;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.terrain.Populators;
import raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainDetail;
import raccoonman.reterraforged.world.worldgen.util.Seed;

class TerrainDetailBoundsTest {
    private final Random random = new Random(20261230);
    private final AffineBox box = new AffineBox(new AffineWork());
    private final AffineForm form = new AffineForm();

    @BeforeAll
    static void bootstrap() {
        TestContexts.bootstrapMinecraft();
    }

    @Test
    void stretchedRecipesEncloseEveryColumnOfRandomBlocks() {
        var terrain = TestContexts.preset().terrain().copy();
        terrain.mountains.horizontalScale = 5.5756016F;
        terrain.plains.horizontalScale = 2;
        var ground = Noises.constant(0.25F);
        // X and two wider grids, covering two, three and four erosion passes.
        for (int global : new int[] {5, 8, 32}) {
            var seed = new Seed(42);
            var bands = TerrainDetail.of(true, global, terrain.mountains.horizontalScale);
            for (var mountain : Populators.mountainProfiles(seed, ground, terrain.mountains, 1, true, false, 0.65F, bands)) {
                check(mountain.type().getName(), mountain.height(), global);
            }
            check("chain", Populators.makeMountainChain(seed, ground, terrain.mountains, 1, 1, true, false, 0.65F, bands).height(), global);
            check("border", Populators.makeBorder(seed, ground, terrain.plains, terrain.steppe, 1,
                TerrainDetail.of(true, global, terrain.plains.horizontalScale)).height(), global);
            check("abyss", Populators.makeDeepOcean(seed.next(), 0.25F, 64, 0, TerrainDetail.of(true, global, 1)).height(), global);
        }
    }

    private void check(String name, Noise recipe, int global) {
        float frequency = 1.0F / global;
        Noise noise = NoiseGraph.bind(recipe, WorldRules.SUB_OCTAVE_DETAIL, frequency);
        long axis = NoiseRange.of(-65536, 65536);
        long broad = TerrainNoiseBounds.of(noise, axis, axis, 0, false);
        assertTrue(NoiseRange.finite(broad), name + " global " + global);
        for (int i = 0; i < 12; i++) {
            int x = random.nextInt(-60000, 60000), z = random.nextInt(-60000, 60000);
            box.blocks(x, z, 8).scale(frequency);
            long local = TerrainNoiseBounds.of(noise, NoiseRange.of(x * frequency, (x + 7) * frequency),
                NoiseRange.of(z * frequency, (z + 7) * frequency), 0, true);
            AffineNoise.of(noise, box, 0, form);
            String place = name + " at " + global + "x " + x + "," + z;
            assertTrue(NoiseRange.finite(local), "local " + place);
            assertTrue(form.finite(), "affine " + place);
            for (int j = 0; j < 8; j++) for (int k = 0; k < 8; k++) {
                float value = noise.compute((x + k) * frequency, (z + j) * frequency, 0);
                assertTrue(NoiseRange.lo(broad) <= value && value <= NoiseRange.hi(broad), place);
                assertTrue(NoiseRange.lo(local) <= value && value <= NoiseRange.hi(local), place);
                double prediction = form.c() + form.u() * (k / 3.5 - 1) + form.v() * (j / 3.5 - 1);
                assertTrue(Math.abs(prediction - value) <= form.r(), place);
            }
        }
    }

    @Test
    void aGridThatRoundsToZeroOnTheThirdPassHasNoCertificate() {
        var input = Noises.constant(0.5F);
        var erosion = new Erosion(input, 1, 3, 0.65F, 4 * Float.MIN_VALUE, 0.15F, 3.1F, 0.25F, Erosion.BlendMode.CONSTANT);
        assertFalse(NoiseRange.finite(TerrainNoiseBounds.of(erosion, NoiseRange.UNIT, NoiseRange.UNIT, 0, false)));
        assertFalse(AffineNoise.of(erosion, box.blocks(0, 0, 2), 0, form).finite());
    }
}
