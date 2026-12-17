package raccoonman.reterraforged.mixin.roadweaver;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import raccoonman.reterraforged.compat.roadweaver.RoadWeaverPreview;

@Pseudo
@Mixin(targets = "net.shiroha233.roadweaver.features.path.decoration.text.SignTextService", remap = false)
abstract class MixinRoadWeaverSignTextService {
	@Inject(method = "onChunkReady", at = @At("HEAD"), cancellable = true, remap = false)
	private static void reterraforged$deferRoadWeaverSignQueue(ServerLevel level, ChunkPos pos, CallbackInfo callback) {
		if (RoadWeaverPreview.deferSignText(level, pos)) callback.cancel();
	}
}
