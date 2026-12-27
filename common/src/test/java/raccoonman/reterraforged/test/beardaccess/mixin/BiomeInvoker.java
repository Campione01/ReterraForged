package raccoonman.reterraforged.test.beardaccess.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeManager;

@Mixin(BiomeManager.class)
public interface BiomeInvoker {
	@Invoker("getBiome")
	Holder<Biome> stranger$lookup(BlockPos pos);
}
