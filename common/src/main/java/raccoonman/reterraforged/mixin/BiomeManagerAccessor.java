package raccoonman.reterraforged.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import net.minecraft.world.level.biome.BiomeManager;
import raccoonman.reterraforged.world.worldgen.surface.CornerBiomes;

@Mixin(BiomeManager.class)
public interface BiomeManagerAccessor extends CornerBiomes.Fields {
	@Override
	@Accessor("noiseBiomeSource")
	BiomeManager.NoiseBiomeSource reterraforged$getNoiseBiomeSource();

	@Override
	@Accessor("biomeZoomSeed")
	long reterraforged$getBiomeZoomSeed();
}
