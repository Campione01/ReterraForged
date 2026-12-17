package raccoonman.reterraforged.mixin;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.TagKey;
import net.minecraft.world.entity.animal.Dolphin;
import net.minecraft.world.level.levelgen.structure.Structure;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import raccoonman.reterraforged.world.worldgen.HydrologySearch;
import raccoonman.reterraforged.world.worldgen.structure.locate.DolphinTreasureSearch;
import raccoonman.reterraforged.world.worldgen.structure.locate.StructureLocateService;

@Mixin(targets = "net.minecraft.world.entity.animal.Dolphin$DolphinSwimToTreasureGoal")
abstract class MixinDolphinSwimToTreasureGoal {
	@Shadow @Final private Dolphin dolphin;
	@Unique private boolean reterraforged$unstarted;

	@ModifyReturnValue(method = "canUse", at = @At("RETURN"))
	private boolean reterraforged$awaitTreasure(boolean vanilla) {
		if (!vanilla || !(this.dolphin.level() instanceof ServerLevel level) || !HydrologySearch.enabled(level)) return vanilla;
		var service = StructureLocateService.get(level);
		return service == null || DolphinTreasureSearch.forFeeding(this.dolphin, level).ready(this.dolphin, level, service);
	}

	@WrapMethod(method = "start")
	private void reterraforged$consumeTreasure(Operation<Void> original) {
		if (!(this.dolphin.level() instanceof ServerLevel level) || !HydrologySearch.enabled(level) || StructureLocateService.get(level) == null) {
			original.call();
			return;
		}
		var search = ((DolphinTreasureSearch.Host) this.dolphin).reterraforged$treasureSearch();
		this.reterraforged$unstarted = search == null || !search.consume(this.dolphin, level);
		if (!this.reterraforged$unstarted) original.call();
	}

	@ModifyReturnValue(method = "canContinueToUse", at = @At("RETURN"))
	private boolean reterraforged$continueStartedGuidance(boolean vanilla) {
		return vanilla && !this.reterraforged$unstarted;
	}

	@Inject(method = "tick", at = @At("HEAD"), cancellable = true)
	private void reterraforged$skipUnstartedGuidance(CallbackInfo ci) {
		if (this.reterraforged$unstarted) ci.cancel();
	}

	@Inject(method = "stop", at = @At("HEAD"), cancellable = true)
	private void reterraforged$keepFeedingAfterDeferredStart(CallbackInfo ci) {
		if (this.reterraforged$unstarted) {
			this.reterraforged$unstarted = false;
			ci.cancel();
		}
	}
	@WrapOperation(method = "start", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/server/level/ServerLevel;findNearestMapStructure(Lnet/minecraft/tags/TagKey;Lnet/minecraft/core/BlockPos;IZ)Lnet/minecraft/core/BlockPos;"))
	private BlockPos reterraforged$useClaimedTreasure(ServerLevel level, TagKey<Structure> destination, BlockPos origin,
			int radius, boolean skipKnown, Operation<BlockPos> original) {
		if (!HydrologySearch.enabled(level) || StructureLocateService.get(level) == null) {
			return original.call(level, destination, origin, radius, skipKnown);
		}
		return ((DolphinTreasureSearch.Host) this.dolphin).reterraforged$treasureSearch().target();
	}
}
