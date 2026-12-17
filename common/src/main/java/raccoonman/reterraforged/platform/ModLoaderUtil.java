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
}
