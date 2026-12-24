package raccoonman.reterraforged.platform.neoforge;

import java.nio.file.Path;

import org.jetbrains.annotations.Nullable;

import net.neoforged.fml.loading.LoadingModList;

public class ModLoaderUtilImpl {
	
	public static boolean isLoaded(String modId) {
		return LoadingModList.get().getModFileById(modId) != null;
	}

	public static @Nullable Path findModResource(String modId, String resource) {
		var mod = LoadingModList.get().getModFileById(modId);
		return mod == null ? null : mod.getFile().findResource(resource);
	}
}
