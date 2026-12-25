package raccoonman.reterraforged.world.worldgen.cell.terrain.region;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.util.ArrayList;
import java.util.List;
import java.util.SplittableRandom;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.CellPopulator;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.RegionConfig;
import raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainType;
import raccoonman.reterraforged.world.worldgen.cell.terrain.populator.TerrainPopulator;
import raccoonman.reterraforged.world.worldgen.noise.domain.AffineDomain;
import raccoonman.reterraforged.world.worldgen.noise.module.AffineBox;
import raccoonman.reterraforged.world.worldgen.noise.module.AffineForm;
import raccoonman.reterraforged.world.worldgen.noise.module.AffineWork;
import raccoonman.reterraforged.world.worldgen.noise.module.NoiseRange;
import raccoonman.reterraforged.world.worldgen.noise.module.Noises;

class RegionFadeBoundsTest {
    /**
     * Every recipe has one height everywhere, so a mixed height tells the weights of its column. Small regions put the
     * junctions of many sites, and columns whose nearest site is far away, into the squares.
     */
    @Test
    void theHeightOfEveryColumnLiesWithinBothBounds() {
        TestContexts.bootstrapMinecraft();
        List<CellPopulator> recipes = new ArrayList<>();
        for (float height : new float[] {0, 0.125F, 0.3F, 0.55F, 0.7F, 1.5F, 4}) {
            var ground = Noises.constant(height);
            recipes.add(new TerrainPopulator(TerrainType.FLATS,ground, Noises.zero(), ground, ground, 1));
        }
        int mixed = 0, narrower = 0, outer = 0;
        for (int scale : new int[] {90, 400, 1200}) {
            var regions = new RegionModule(new RegionConfig(42, scale, Noises.simplex(8, scale / 4, 1), Noises.simplex(9, scale / 4, 1), scale / 5));
            var fade = new RegionCrossFade(regions, new RegionSelector(recipes), (cell, x, z) -> { throw new AssertionError("legacy border"); });
            var affine = new RegionFadeBounds(fade, true);
            var interval = new RegionFadeBounds(fade, false);
            var answer = new RegionModule.Heights();
            var heights = RegionFadeBounds.forms();
            var work = new AffineWork();
            var blocks = new AffineBox(work);
            var box = new AffineBox(work);
            var height = new AffineForm();
            var cell = new Cell();
            var random = new SplittableRandom(scale);
            for (int k = 0; k < 3000; k++) {
                int side = 4 << k % 4, x0 = random.nextInt(-20000, 20000), z0 = random.nextInt(-20000, 20000);
                work.release(0);
                box.set(AffineDomain.warp(regions.censusWarp(), blocks.blocks(x0, z0, side), 0)).scale(regions.censusFrequency());
                boolean known = affine.weigh(box);
                float low = Float.POSITIVE_INFINITY, high = 0;
                if (known) {
                    for (int i = 0; i < affine.recipes(); i++) {
                        float ground = ground(affine.recipe(i));
                        heights[i].point(ground);
                        low = Math.min(low, ground);
                        high = Math.max(high, ground);
                    }
                    assertTrue(affine.blend(heights, height).finite());
                    // How tight the bound is only matters for squares that are small beside a region, as in a world.
                    if (scale == 1200 && affine.recipes() > 1) {
                        mixed++;
                        if (height.hi() - height.lo() < 0.5F * (high - low)) narrower++;
                    }
                }
                boolean ranged = interval.heightBounds(NoiseRange.of(x0, x0 + side - 1), NoiseRange.of(z0, z0 + side - 1),
                    recipe -> NoiseRange.point(ground(recipe)), answer);
                for (int z = z0; z < z0 + side; z++) for (int x = x0; x < x0 + side; x++) {
                    fade.locate(cell.reset(), x, z);
                    fade.apply(cell, x, z);
                    boolean inside = !known || height.lo() <= cell.height && cell.height <= height.hi();
                    inside &= !ranged || NoiseRange.lo(answer.selected()) <= cell.height && cell.height <= NoiseRange.hi(answer.selected());
                    if (!inside) fail("scale " + scale + " square " + x0 + "," + z0 + "," + side + " column " + x + "," + z + ": " + cell.height
                        + " is not in " + height + " or [" + NoiseRange.lo(answer.selected()) + "," + NoiseRange.hi(answer.selected()) + "]");
                }
                if (known && affine.recipes() == 1) assertEquals(ground(affine.recipe(0)), cell.height);
                if (known && farthest(regions, x0, z0) > 1.35F) outer++;
            }
        }
        assertTrue(mixed > 500 && narrower > mixed / 2, narrower + " of " + mixed + " mixed squares have a bound under half as wide as the hull");
        assertTrue(outer > 0, "no square where sites of the outer ring count");
    }

    private static float ground(CellPopulator recipe) {
        return ((TerrainPopulator) recipe).base().compute(0, 0, 0);
    }

    private static float farthest(RegionModule regions, int x, int z) {
        var sample = new RegionCrossFade.Sample();
        regions.apply(new Cell(), x, z, sample);
        return sample.distance;
    }
}
