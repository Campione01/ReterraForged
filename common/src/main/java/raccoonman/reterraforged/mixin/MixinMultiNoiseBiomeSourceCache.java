package raccoonman.reterraforged.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.core.Holder;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.biome.MultiNoiseBiomeSource;
import org.spongepowered.asm.mixin.Mixin;
import raccoonman.reterraforged.config.WorldgenOptions;
import raccoonman.reterraforged.world.worldgen.biome.ClimatePointCache;
import raccoonman.reterraforged.world.worldgen.biome.RTFClimateSampler;

@Mixin(MultiNoiseBiomeSource.class)
abstract class MixinMultiNoiseBiomeSourceCache {
    @org.spongepowered.asm.mixin.Shadow
    private Climate.ParameterList<Holder<Biome>> parameters() {
        throw new AssertionError();
    }

    @WrapMethod(method = "getNoiseBiome(IIILnet/minecraft/world/level/biome/Climate$Sampler;)Lnet/minecraft/core/Holder;", require = 1)
    private Holder<Biome> reterraforged$climate(int x, int y, int z, Climate.Sampler sampler, Operation<Holder<Biome>> original) {
        if (!((Object) sampler instanceof RTFClimateSampler climate)) return original.call(x, y, z, sampler);
        var lookup = WorldgenOptions.climateCache() ? climate.sampleLookup() : null;
        Object token = lookup == null ? null : lookup.sampleIdentity(x << 2, z << 2);
        if (token != null) {
            Holder<Biome> hit = ClimatePointCache.find(this, token, x, y, z);
            if (hit != null) return hit;
        }
        Holder<Biome> result = original.call(x, y, z, sampler);
        // Apply after positional biome resolution (including TerraBlender) and cache only the final answer.
        var banding = climate.undergroundBiomes();
        if (banding != null) result = banding.resolve(this.parameters(), sampler, result, x, y, z);
        if (token != null && lookup.sampleIdentity(x << 2, z << 2) == token) ClimatePointCache.store(this, token, x, y, z, result);
        return result;
    }
}
