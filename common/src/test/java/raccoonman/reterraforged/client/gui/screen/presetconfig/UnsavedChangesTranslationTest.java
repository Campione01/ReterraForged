package raccoonman.reterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import net.minecraft.data.PackOutput;
import raccoonman.reterraforged.client.data.RTFLanguageProvider;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;

/** The unsaved-changes dialog and the save failure have English and Chinese text, and the English datagen keeps it. */
class UnsavedChangesTranslationTest {
	private static final List<String> KEYS = List.of(RTFTranslationKeys.GUI_UNSAVED_CHANGES_TITLE, RTFTranslationKeys.GUI_UNSAVED_CHANGES_DISCARD_TITLE,
		RTFTranslationKeys.GUI_UNSAVED_CHANGES_MESSAGE,
		RTFTranslationKeys.GUI_UNSAVED_CHANGES_BUILTIN, RTFTranslationKeys.GUI_UNSAVED_CHANGES_SAVE, RTFTranslationKeys.GUI_UNSAVED_CHANGES_DISCARD,
		RTFTranslationKeys.GUI_UNSAVED_CHANGES_KEEP_EDITING, RTFTranslationKeys.GUI_PRESET_SAVE_FAILED);

	@Test
	void everyLineOfTheDialogIsTranslated(@TempDir Path output) throws Exception {
		JsonObject english = TranslationCoverageTest.lang("en_us");
		JsonObject chinese = TranslationCoverageTest.lang("zh_cn");
		for (String key : KEYS) {
			assertTrue(english.has(key), "missing en_us " + key);
			assertTrue(chinese.has(key), "missing zh_cn " + key);
			assertNotEquals(english.get(key), chinese.get(key), "zh_cn " + key + " is translated");
			assertEquals(TranslationCoverageTest.placeholders(english.get(key).getAsString()), TranslationCoverageTest.placeholders(chinese.get(key).getAsString()),
				"placeholders of " + key);
		}
		assertEquals(1, TranslationCoverageTest.placeholders(english.get(RTFTranslationKeys.GUI_UNSAVED_CHANGES_TITLE).getAsString()), "the title names the preset");
		assertEquals(1, TranslationCoverageTest.placeholders(english.get(RTFTranslationKeys.GUI_UNSAVED_CHANGES_DISCARD_TITLE).getAsString()));
		// The built-in message names the real way to keep edits: Copy on the preset list page.
		for (JsonObject lang : List.of(english, chinese)) {
			String builtin = lang.get(RTFTranslationKeys.GUI_UNSAVED_CHANGES_BUILTIN).getAsString();
			assertTrue(builtin.contains(lang.get(RTFTranslationKeys.GUI_BUTTON_COPY).getAsString()), "names the Copy button: " + builtin);
			assertTrue(builtin.contains(lang.get(RTFTranslationKeys.GUI_SELECT_PRESET_TITLE).getAsString()), "names the preset list page: " + builtin);
		}

		AtomicReference<JsonObject> generated = new AtomicReference<>();
		new RTFLanguageProvider.EnglishUS(new PackOutput(output)).run((file, bytes, hash) ->
			generated.set(JsonParser.parseString(new String(bytes, StandardCharsets.UTF_8)).getAsJsonObject())).join();
		assertNotNull(generated.get());
		for (String key : KEYS) {
			assertEquals(english.get(key), generated.get().get(key), "English datagen must preserve " + key);
		}
	}
}
