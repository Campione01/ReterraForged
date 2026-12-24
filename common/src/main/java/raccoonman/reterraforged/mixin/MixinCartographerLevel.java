package raccoonman.reterraforged.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.saveddata.maps.MapId;
import net.minecraft.world.level.saveddata.maps.MapItemSavedData;
import raccoonman.reterraforged.world.worldgen.structure.CartographerMap;
import raccoonman.reterraforged.world.worldgen.structure.CartographyWork;

@Mixin(ServerLevel.class)
abstract class MixinCartographerLevel implements CartographerMap.LevelHost {
	@Unique
	private CartographyWork reterraforged$cartographyWork;

	@Override
	public CartographyWork reterraforged$cartographyWork() {
		if (this.reterraforged$cartographyWork == null) this.reterraforged$cartographyWork = new CartographyWork();
		return this.reterraforged$cartographyWork;
	}

	@Inject(method = "getMapData", at = @At("RETURN"))
	private void reterraforged$resumeMapPreview(MapId id, CallbackInfoReturnable<MapItemSavedData> callback) {
		CartographerMap.resumePreview((ServerLevel) (Object) this, id, callback.getReturnValue());
	}
}
