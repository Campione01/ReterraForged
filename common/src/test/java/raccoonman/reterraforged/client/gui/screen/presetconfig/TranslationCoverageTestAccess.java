package raccoonman.reterraforged.client.gui.screen.presetconfig;

import com.google.gson.JsonObject;

/** The shipped language files and the placeholder count, for translation tests outside this package. */
public final class TranslationCoverageTestAccess {
	private TranslationCoverageTestAccess() {
	}

	public static JsonObject lang(String name) throws Exception {
		return TranslationCoverageTest.lang(name);
	}

	public static int placeholders(String text) {
		return TranslationCoverageTest.placeholders(text);
	}
}
