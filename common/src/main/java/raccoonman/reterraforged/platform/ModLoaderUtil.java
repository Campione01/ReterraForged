package raccoonman.reterraforged.platform;

import java.nio.file.Path;

import org.jetbrains.annotations.Nullable;

import dev.architectury.injectables.annotations.ExpectPlatform;

public class ModLoaderUtil {
	
	@ExpectPlatform
	public static boolean isLoaded(String modId) {
		throw new IllegalStateException();
	}

	/** Resolve a resource inside the loader-selected mod file, including during mixin configuration. */
	@ExpectPlatform
	public static @Nullable Path findModResource(String modId, String resource) {
		throw new IllegalStateException();
	}

	/** The name a mod shows in the list of mods, the game itself being "minecraft"; null where there is no such mod. After all mods are loaded, on any thread. */
	@ExpectPlatform
	public static @Nullable String displayName(String modId) {
		throw new IllegalStateException();
	}
}
