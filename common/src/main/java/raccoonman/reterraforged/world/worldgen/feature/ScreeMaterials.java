package raccoonman.reterraforged.world.worldgen.feature;

import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import raccoonman.reterraforged.world.worldgen.noise.module.Noise;
import raccoonman.reterraforged.world.worldgen.noise.module.Noises;

/** FTF #140 material clusters, sampled in absolute block coordinates. Local Perlin already returns [0,1]. */
record ScreeMaterials(Noise random, Noise cluster, Noise warpX, Noise warpZ) {
    static ScreeMaterials seeded(int seed) {
        return new ScreeMaterials(Noises.white(seed, 1), Noises.perlin(seed + 7777, 2, 1),
            Noises.perlin(seed + 1001, 2, 1), Noises.perlin(seed + 2002, 2, 1));
    }

    BlockState scree(int x, int z) {
        // Gravel : coarse dirt : andesite : tuff : moss = 1 : 1 : 2 : 2 : 1.
        if (warped(x, z, 3) > 6.0F / 7) return Blocks.MOSS_BLOCK.defaultBlockState();
        float value = cluster.compute(x * 0.05F, z * 0.05F, 3) * 7.0F;
        if (value <= 1) return Blocks.GRAVEL.defaultBlockState();
        if (value <= 2) return Blocks.COARSE_DIRT.defaultBlockState();
        if (value <= 4) return Blocks.ANDESITE.defaultBlockState();
        return Blocks.TUFF.defaultBlockState();
    }

    BlockState soil(int x, int z) {
        // Only moss follows the warped boundary. Redistribute unwarped moss over dirt and gravel.
        float moss = warped(x, z, 4);
        if (moss > 0.4F && moss <= 0.8F) return Blocks.MOSS_BLOCK.defaultBlockState();
        float value = cluster.compute(x * 0.05F, z * 0.05F, 4);
        return (value <= 2.0F / 3 ? Blocks.COARSE_DIRT : Blocks.GRAVEL).defaultBlockState();
    }

    private float warped(int x, int z, int salt) {
        float dx = warpX.compute(x * 0.04F, z * 0.04F, salt) * 22.0F;
        float dz = warpZ.compute(x * 0.04F, z * 0.04F, salt + 10) * 22.0F;
        float dither = (random.compute(x, z, salt) - 0.5F) * 0.12F;
        return cluster.compute((x + dx) * 0.05F, (z + dz) * 0.05F, salt) + dither;
    }
}
