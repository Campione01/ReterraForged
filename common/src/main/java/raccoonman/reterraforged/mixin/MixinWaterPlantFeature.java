package raccoonman.reterraforged.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.feature.KelpFeature;
import net.minecraft.world.level.levelgen.feature.SeagrassFeature;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.RTFRandomState;
import raccoonman.reterraforged.world.worldgen.surface.fluvial.FluvialFeatureGuard;

@Mixin({ SeagrassFeature.class, KelpFeature.class })
class MixinWaterPlantFeature {

	// REALISTIC: the game's seagrass, tall seagrass and kelp grow only in still (source) water of a river or lake with no flowing or
	// falling water within one block; a waterlogged plant on planned flowing water would turn it into a source. Everything but water
	// passes after one block test, and so does a level that is not the game's own (MixinConfiguredFeature). A wrap, not a redirect:
	// another mod's redirect of the same call would make Mixin skip ours and fail the required injection.
	@WrapOperation(
		method = "place",
		at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/WorldGenLevel;getBlockState(Lnet/minecraft/core/BlockPos;)Lnet/minecraft/world/level/block/state/BlockState;")
	)
	private BlockState reterraforged$stillWaterOnly(WorldGenLevel level, BlockPos pos, Operation<BlockState> original) {
		BlockState state = original.call(level, pos);
		if(!state.is(Blocks.WATER) || !(level instanceof WorldGenRegion || level instanceof ServerLevel)) {
			return state;
		}
		RandomState randomState = level.getLevel().getChunkSource().randomState();
		if((Object) randomState instanceof RTFRandomState rtfRandomState) {
			GeneratorContext generatorContext = rtfRandomState.generatorContext();
			if(generatorContext != null && generatorContext.fluvialOverlay() != null) {
				return FluvialFeatureGuard.hidesFlowingWater(generatorContext, level, pos, state);
			}
		}
		return state;
	}
}
