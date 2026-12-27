package raccoonman.reterraforged.platform.fabric;

import java.nio.file.Path;

import org.jetbrains.annotations.Nullable;

import net.fabricmc.loader.api.FabricLoader;

public final class ModLoaderUtilImpl {
	
	public static boolean isLoaded(String modId) {
		return FabricLoader.getInstance().isModLoaded(modId);
	}

	public static @Nullable Path findModResource(String modId, String resource) {
		return FabricLoader.getInstance().getModContainer(modId).flatMap(mod -> mod.findPath(resource)).orElse(null);
	}

	public static @Nullable String displayName(String modId) {
		return FabricLoader.getInstance().getModContainer(modId).map(mod -> mod.getMetadata().getName()).orElse(null);
	}
}
