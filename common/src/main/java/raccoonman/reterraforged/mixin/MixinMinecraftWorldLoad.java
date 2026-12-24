package raccoonman.reterraforged.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.gui.screens.worldselection.SelectWorldScreen;
import net.minecraft.server.WorldStem;
import net.minecraft.server.packs.repository.PackRepository;
import net.minecraft.world.level.storage.LevelStorageSource.LevelStorageAccess;
import raccoonman.reterraforged.RTFCommon;
import raccoonman.reterraforged.client.gui.screen.FluvialWorldPreflight;
import raccoonman.reterraforged.client.gui.screen.RealisticRefusalScreen;

@Mixin(Minecraft.class)
abstract class MixinMinecraftWorldLoad {
	@Inject(method = "doWorldLoad(Lnet/minecraft/world/level/storage/LevelStorageSource$LevelStorageAccess;Lnet/minecraft/server/packs/repository/PackRepository;Lnet/minecraft/server/WorldStem;Z)V",
		at = @At("HEAD"), cancellable = true, require = 1)
	private void reterraforged$preflightRealisticWorld(LevelStorageAccess storage, PackRepository packs, WorldStem stem, boolean creatingWorld, CallbackInfo callback) {
		FluvialWorldPreflight.Refusal refusal = FluvialWorldPreflight.check(storage, stem, creatingWorld);
		if (refusal == null) {
			return;
		}
		callback.cancel();
		Minecraft minecraft = (Minecraft) (Object) this;
		FluvialWorldPreflight.closeRefusedWorld(storage, stem, refusal);
		if (!creatingWorld) {
			// Opening a saved world can already have loaded its bundled client resource pack.
			try {
				minecraft.getDownloadedPackSource().popAll();
			} catch (RuntimeException failure) {
				RTFCommon.LOGGER.warn("Could not unload the resource pack after refusing a world", failure);
			}
		}
		// A saved world goes back to the world list it was opened from. A creation refused here has already lost its Create World
		// screen and copied datapacks, so it goes there too; Create checks the datapack before this point.
		Runnable worldList = () -> minecraft.setScreen(new SelectWorldScreen(new TitleScreen()));
		minecraft.setScreen(new RealisticRefusalScreen(refusal, RealisticRefusalScreen.choices(refusal, worldList, null)));
	}
}
