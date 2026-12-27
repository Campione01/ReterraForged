package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.util.List;
import java.util.Locale;
import java.util.function.ToIntFunction;

import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import raccoonman.reterraforged.client.gui.fluvialui.FluvialText;

/**
 * What becomes of Done, under the list of the settings: that the world is being prepared, or in red why it could not be. The list ends above
 * it. A message of the system that is longer ends in an ellipsis.
 */
record PublicationStatusLine(List<String> lines, int left, int top) {
	/** Enough for a name of {@link PresetFiles#MAX_NAME_LENGTH} in the text on a preset that could not be saved. */
	static final int MAX_LINES = 5;
	static final int LINE_HEIGHT = 11;
	/** Between the end of the list and the text. */
	private static final int GAP = 5;
	private static final int BUSY = 0xFFD8D8D8;
	private static final int FAILURE = 0xFFFF5555;

	static PublicationStatusLine fit(EditorLayout layout, String text, ToIntFunction<String> width, Locale locale) {
		List<String> lines = FluvialText.wrap(width, text, layout.settingsRowWidth(), MAX_LINES, locale).lines().stream()
			.map(line -> FluvialText.fit(width, line, layout.settingsRowWidth())).toList();
		return new PublicationStatusLine(lines, layout.settingsX() + (layout.settingsWidth() - layout.settingsRowWidth()) / 2,
			layout.settingsY() + layout.settingsHeight() - lines.size() * LINE_HEIGHT);
	}

	/** Where the list ends. */
	int listBottom() {
		return this.top - GAP;
	}

	void draw(GuiGraphics graphics, Font font, boolean busy) {
		for (int i = 0; i < this.lines.size(); i++) {
			graphics.drawString(font, this.lines.get(i), this.left, this.top + i * LINE_HEIGHT, busy ? BUSY : FAILURE);
		}
	}
}
