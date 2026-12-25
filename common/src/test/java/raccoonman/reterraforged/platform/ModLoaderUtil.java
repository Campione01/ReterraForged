package raccoonman.reterraforged.platform;

/** Test-only binding of the platform placeholder: offline tests run without any other mod. */
public class ModLoaderUtil {

	public static boolean isLoaded(String modId) {
		return false;
	}
}
