package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.util.List;
import java.util.Locale;
import java.util.function.ToIntFunction;

import net.minecraft.Util;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import raccoonman.reterraforged.client.gui.fluvialui.FluvialCanvas;
import raccoonman.reterraforged.client.gui.fluvialui.FluvialPanel;
import raccoonman.reterraforged.client.gui.fluvialui.FluvialText;
import raccoonman.reterraforged.client.gui.fluvialui.FluvialUiPalette.StatusTone;

/**
 * The REALISTIC publication's status under the editor, exporting, applying or the failure, as a strip in the state's colours. It
 * sits on the settings list's bottom edge, which would otherwise run through the text. A status wider than the screen takes a second
 * line above the first, at full size; what still does not fit ends in an ellipsis.
 */
record PublicationStatusLine(List<String> lines, int left, int top, int width, int height) {
	/** From the bottom of the screen to the top of the last line of text. */
	static final int FROM_BOTTOM = 38;
	static final int MAX_LINES = 2;
	private static final int SIDE_MARGIN = 8;

	static PublicationStatusLine fit(int screenWidth, int screenHeight, String text, ToIntFunction<String> width, Locale locale) {
		int maxText = PreviewStrip.textWidth(screenWidth - 2 * SIDE_MARGIN);
		List<String> lines = FluvialText.wrap(width, text, maxText, MAX_LINES, locale).lines().stream()
			.map(line -> FluvialText.fit(width, line, maxText)).toList();
		int textWidth = lines.stream().mapToInt(width).max().orElse(0);
		int stripWidth = PreviewStrip.TEXT_LEFT + textWidth + PreviewStrip.TEXT_RIGHT + 2;
		int top = screenHeight - FROM_BOTTOM - PreviewStrip.TEXT_TOP - (lines.size() - 1) * PreviewStrip.LINE_HEIGHT;
		return new PublicationStatusLine(lines, (screenWidth - stripWidth) / 2, top, stripWidth, PreviewStrip.height(lines.size()));
	}

	static void draw(GuiGraphics graphics, Font font, String text, Locale locale, int screenWidth, int screenHeight, StatusTone tone) {
		PublicationStatusLine line = fit(screenWidth, screenHeight, text, font::width, locale);
		FluvialCanvas canvas = FluvialCanvas.of(graphics, font);
		FluvialPanel.drawStrip(canvas, line.left, line.top, line.width, line.height, tone, Util.getMillis());
		for (int i = 0; i < line.lines.size(); i++) {
			canvas.text(line.lines.get(i), line.left + PreviewStrip.TEXT_LEFT, line.top + PreviewStrip.TEXT_TOP + i * PreviewStrip.LINE_HEIGHT, tone.badgeText);
		}
	}
}
