package raccoonman.reterraforged.platform;

import java.nio.file.Path;

import raccoonman.reterraforged.RTFCommon;

/** Resolves the loader's config path inside the offline test JVM's scratch. */
public class ConfigUtil {
	public static final Path RTF_CONFIG_PATH = getConfigPath().resolve(RTFCommon.MOD_ID);
	public static final Path LEGACY_CONFIG_PATH = getConfigPath().resolve(RTFCommon.LEGACY_MOD_ID);

	public static Path getConfigPath() {
		return Path.of(System.getProperty("java.io.tmpdir")).resolve("rtf-test-config");
	}

	public static Path rtf(String path) {
		return RTF_CONFIG_PATH.resolve(path);
	}

	public static Path legacy(String path) {
		return LEGACY_CONFIG_PATH.resolve(path);
	}
}
