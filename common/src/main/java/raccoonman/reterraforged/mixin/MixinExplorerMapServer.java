package raccoonman.reterraforged.mixin;

import java.util.function.BooleanSupplier;

import net.minecraft.server.MinecraftServer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import raccoonman.reterraforged.world.worldgen.HydrologySearch;
import raccoonman.reterraforged.world.worldgen.structure.CartographerMap;
import raccoonman.reterraforged.world.worldgen.structure.locate.LevelStructureLocateService;
import raccoonman.reterraforged.world.worldgen.structure.locate.PendingExplorerMaps;

@Mixin(MinecraftServer.class)
abstract class MixinExplorerMapServer {
	@Inject(method = "tickChildren", at = @At("HEAD"))
	private void reterraforged$advanceExplorerMaps(BooleanSupplier timeLeft, CallbackInfo ci) {
		var server = (MinecraftServer) (Object) this;
		for (var level : server.getAllLevels()) {
			if (HydrologySearch.enabled(level)) {
				boolean fallback = !LevelStructureLocateService.enabled(level);
				boolean tradesFirst = (server.getTickCount() & 1) == 0;
				if (fallback && tradesFirst) CartographerMap.tickFallbacks(server);
				PendingExplorerMaps.tick(server);
				if (fallback && !tradesFirst) CartographerMap.tickFallbacks(server);
				return;
			}
		}
	}
}
