package raccoonman.reterraforged.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.gui.screens.worldselection.SelectWorldScreen;
import net.minecraft.server.WorldStem;
import net.minecraft.server.packs.repository.PackRepository;
import net.minecraft.world.level.storage.LevelStorageSource.LevelStorageAccess;
import raccoonman.reterraforged.RTFCommon;
import raccoonman.reterraforged.client.gui.screen.FluvialWorldPreflight;
import raccoonman.reterraforged.client.gui.screen.RealisticRefusalScreen;
import raccoonman.reterraforged.client.gui.screen.RealisticWorldImportScreen;

@Mixin(Minecraft.class)
abstract class MixinMinecraftWorldLoad {
	@WrapMethod(method = "doWorldLoad(Lnet/minecraft/world/level/storage/LevelStorageSource$LevelStorageAccess;Lnet/minecraft/server/packs/repository/PackRepository;Lnet/minecraft/server/WorldStem;Z)V", require = 1)
	private void reterraforged$preflightRealisticWorld(LevelStorageAccess storage, PackRepository packs, WorldStem stem, boolean creatingWorld, Operation<Void> original) {
		Minecraft minecraft = (Minecraft) (Object) this;
		if (creatingWorld && RealisticWorldImportScreen.begin(minecraft, storage, stem,
				() -> original.call(storage, packs, stem, true),
				refusal -> reterraforged$refuse(minecraft, storage, stem, refusal))) {
			return;
		}
		FluvialWorldPreflight.Refusal refusal = FluvialWorldPreflight.check(storage, stem, creatingWorld);
		if (refusal == null) {
			original.call(storage, packs, stem, creatingWorld);
		} else {
			this.reterraforged$refuse(minecraft, storage, stem, refusal);
		}
	}

	@org.spongepowered.asm.mixin.Unique
	private void reterraforged$refuse(Minecraft minecraft, LevelStorageAccess storage, WorldStem stem, FluvialWorldPreflight.Refusal refusal) {
		FluvialWorldPreflight.closeRefusedWorld(storage, stem, refusal);
		if (!refusal.creatingWorld()) {
			// Opening a saved world can already have loaded its bundled client resource pack.
			try {
				minecraft.getDownloadedPackSource().popAll();
			} catch (RuntimeException failure) {
				RTFCommon.LOGGER.warn("Could not unload the resource pack after refusing a world", failure);
			}
		}
		// Vanilla has already discarded the creation screen's temporary packs here.
		Runnable worldList = () -> minecraft.setScreen(new SelectWorldScreen(new TitleScreen()));
		minecraft.setScreen(new RealisticRefusalScreen(refusal, RealisticRefusalScreen.choices(refusal, worldList, null)));
	}
}
