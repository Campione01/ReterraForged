package raccoonman.reterraforged.platform;

import java.nio.file.Path;

import org.jetbrains.annotations.Nullable;

/** Test-only binding of the platform placeholder: offline tests run without any other mod. */
public class ModLoaderUtil {

	public static boolean isLoaded(String modId) {
		return false;
	}

	public static @Nullable Path findModResource(String modId, String resource) {
		return null;
	}
}
