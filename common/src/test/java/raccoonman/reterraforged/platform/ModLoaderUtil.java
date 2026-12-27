package raccoonman.reterraforged.platform;

import java.nio.file.Path;
import java.util.List;

import org.jetbrains.annotations.Nullable;

/** Test-only binding of the platform placeholder: offline tests run without any other mod, except in a woven game that names some. */
public class ModLoaderUtil {
	/** The system property with the names of the other mods, separated by commas. */
	public static final String OTHER_MODS = "rtf.test.otherMods";

	public static boolean isLoaded(String modId) {
		return List.of(System.getProperty(OTHER_MODS, "").split(",")).contains(modId);
	}

	public static @Nullable Path findModResource(String modId, String resource) {
		return null;
	}

	/** One name shows that it is asked for; every other mod is one without a name. */
	public static @Nullable String displayName(String modId) {
		return modId.equals("region_mod") ? "The Region Mod" : null;
	}
}
