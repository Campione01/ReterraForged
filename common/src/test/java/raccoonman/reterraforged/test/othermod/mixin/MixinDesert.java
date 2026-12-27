package raccoonman.reterraforged.test.othermod.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeManager;

/** Brings a distant desert into every column, beyond the reach of the eight corners. */
@Mixin(BiomeManager.class)
abstract class MixinDesert {
	@Inject(method = "getBiome", at = @At("HEAD"), cancellable = true)
	private void othermod$desert(BlockPos pos, CallbackInfoReturnable<Holder<Biome>> callback) {
		callback.setReturnValue(((BiomeManager) (Object) this).getNoiseBiomeAtQuart(1000, 0, 0));
	}
}
