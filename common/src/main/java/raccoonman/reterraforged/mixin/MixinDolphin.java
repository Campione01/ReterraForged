package raccoonman.reterraforged.mixin;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.animal.Dolphin;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import raccoonman.reterraforged.world.worldgen.structure.locate.DolphinTreasureSearch;

@Mixin(Dolphin.class)
abstract class MixinDolphin implements DolphinTreasureSearch.Host {
	@Unique private DolphinTreasureSearch reterraforged$treasureSearch;

	@Override
	public DolphinTreasureSearch reterraforged$treasureSearch() {
		return this.reterraforged$treasureSearch;
	}

	@Override
	public void reterraforged$treasureSearch(DolphinTreasureSearch search) {
		this.reterraforged$treasureSearch = search;
	}

	@Inject(method = "setGotFish", at = @At("HEAD"))
	private void reterraforged$newFeeding(boolean fed, CallbackInfo ci) {
		if (this.reterraforged$treasureSearch != null) DolphinTreasureSearch.reset((Dolphin) (Object) this);
	}

	@Inject(method = "addAdditionalSaveData", at = @At("TAIL"))
	private void reterraforged$saveTreasureSearch(CompoundTag tag, CallbackInfo ci) {
		if (this.reterraforged$treasureSearch != null) DolphinTreasureSearch.save((Dolphin) (Object) this, tag);
	}

	@Inject(method = "readAdditionalSaveData", at = @At("TAIL"))
	private void reterraforged$loadTreasureSearch(CompoundTag tag, CallbackInfo ci) {
		Dolphin dolphin = (Dolphin) (Object) this;
		if (dolphin.level() instanceof ServerLevel level && tag.contains(DolphinTreasureSearch.SAVE_KEY)) {
			DolphinTreasureSearch.load(dolphin, level, tag);
		}
	}
}
