package raccoonman.reterraforged.mixin;

import java.util.concurrent.atomic.AtomicBoolean;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.logging.LogUtils;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.world.level.LevelReader;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.feature.SimpleBlockFeature;
import raccoonman.reterraforged.world.worldgen.RTFRandomState;
import raccoonman.reterraforged.world.worldgen.surface.fluvial.FluvialFeatureGuard;

@Mixin(SimpleBlockFeature.class)
class MixinSimpleBlockFeature {
	@Unique
	private static final AtomicBoolean reterraforged$survivalChecked = new AtomicBoolean();

	// The patch has picked its destination and the provider has drawn its state exactly once, even for a mixed patch.
	@WrapOperation(
		method = "place", require = 0, expect = 0,
		at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/block/state/BlockState;canSurvive(Lnet/minecraft/world/level/LevelReader;Lnet/minecraft/core/BlockPos;)Z")
	)
	private boolean reterraforged$keepIceLakesClear(BlockState state, LevelReader level, BlockPos pos, Operation<Boolean> original) {
		if (!reterraforged$survivalChecked.get()) reterraforged$survivalChecked.set(true);
		if (!original.call(state, level, pos)) return false;
		boolean aquatic = FluvialFeatureGuard.aquaticPlant(state);
		if (!(level instanceof WorldGenRegion || aquatic && level instanceof ServerLevel)) return true;
		var randomState = ((WorldGenLevel) level).getLevel().getChunkSource().randomState();
		if ((Object) randomState instanceof RTFRandomState rtf) {
			var context = rtf.generatorContext();
			if (context != null && (aquatic ? FluvialFeatureGuard.iceLake(context, pos.getX(), pos.getZ())
					: FluvialFeatureGuard.refusesPlant(context, state, pos))) return false;
		}
		return true;
	}

	// A replacement of place can remove canSurvive. Leave the provider's decision intact.
	@ModifyReturnValue(method = "place", at = @At("RETURN"), require = 0, expect = 0)
	private boolean reterraforged$reportMissingSurvival(boolean placed) {
		if (!reterraforged$survivalChecked.get() && reterraforged$survivalChecked.compareAndSet(false, true)) {
			LogUtils.getLogger().warn("[reterraforged] hook unavailable: ice lake plants -> SimpleBlockFeature.place (missing BlockState.canSurvive)");
		}
		return placed;
	}
}
