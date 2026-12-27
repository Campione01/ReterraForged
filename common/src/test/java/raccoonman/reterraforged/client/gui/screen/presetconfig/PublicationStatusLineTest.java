package raccoonman.reterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Locale;

import org.junit.jupiter.api.Test;

import net.minecraft.locale.Language;
import net.minecraft.network.chat.Component;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.client.gui.fluvialui.FluvialText;
import raccoonman.reterraforged.client.gui.fluvialui.RecordingCanvas;

class PublicationStatusLineTest {
	private static final String EXPORTING = "Exporting the data pack\u2026";
	private static final String FAILURE = "Could not publish the data pack: the world folder could not be written. Check that the disk has room and is "
		+ "not read-only, then press Start again.";

	private static PublicationStatusLine fit(EditorLayout layout, String text) {
		var line = PublicationStatusLine.fit(layout, text, RecordingCanvas.GAME_WIDTH, Locale.US);
		int listEnd = layout.settingsY() + layout.settingsHeight();
		assertEquals(listEnd, line.top() + line.lines().size() * PublicationStatusLine.LINE_HEIGHT, "at the end of the settings, above the footer");
		assertTrue(line.listBottom() < line.top() && line.listBottom() > layout.settingsY(), "the list ends above it");
		for (String shown : line.lines()) {
			assertTrue(line.left() >= layout.settingsX() && line.left() + RecordingCanvas.GAME_WIDTH.applyAsInt(shown) <= layout.settingsX() + layout.settingsWidth(),
				"beside the preview, not over it: " + shown);
		}
		return line;
	}

	@Test
	void theTextStandsBetweenTheListAndTheFooter() {
		for (EditorLayout layout : List.of(EditorLayout.of(640, 400), EditorLayout.of(480, 270))) {
			assertEquals(List.of(EXPORTING), fit(layout, EXPORTING).lines());
			var failure = fit(layout, FAILURE);
			assertTrue(failure.lines().size() > 1 && failure.lines().size() <= PublicationStatusLine.MAX_LINES, failure.lines()::toString);
			var huge = fit(layout, FAILURE.repeat(4) + " E:\\" + "a".repeat(300));
			assertEquals(PublicationStatusLine.MAX_LINES, huge.lines().size());
			assertTrue(huge.lines().getLast().endsWith(FluvialText.ELLIPSIS), "what does not fit ends in an ellipsis");
			fit(layout, "E:\\" + "a".repeat(300));
		}
	}

	@Test
	void theReasonWhyAPresetWithALongNameWasNotSavedIsWhole() throws Exception {
		var previous = Language.getInstance();
		try {
			for (String code : List.of("en_us", "zh_cn")) {
				GameLanguage.use(code);
				for (String name : List.of("My mountains with long rivers and many lakes, third attempt, big", "山".repeat(PresetFiles.MAX_NAME_LENGTH))) {
					assertEquals(PresetFiles.MAX_NAME_LENGTH, name.length());
					String text = Component.translatable(RTFTranslationKeys.GUI_PRESET_SAVE_FAILED_STAY, name, Component.translatable(RTFTranslationKeys.GUI_PRESET_SAVE_READ_ONLY)).getString();
					for (EditorLayout layout : List.of(EditorLayout.of(640, 400), EditorLayout.of(480, 270))) {
						var line = PublicationStatusLine.fit(layout, text, GameFontWidth.INSTANCE, GameLanguage.locale(code));
						assertTrue(line.lines().stream().noneMatch(shown -> shown.contains(FluvialText.ELLIPSIS)), code + " " + layout.screenWidth() + " " + line.lines());
					}
				}
			}
		} finally {
			Language.inject(previous);
		}
	}
}
