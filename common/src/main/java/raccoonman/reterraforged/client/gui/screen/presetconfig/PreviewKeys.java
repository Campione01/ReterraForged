package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.util.List;
import java.util.Locale;

import org.jetbrains.annotations.Nullable;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.client.gui.fluvialui.FluvialCanvas;
import raccoonman.reterraforged.client.gui.fluvialui.FluvialUiPalette;
import raccoonman.reterraforged.client.gui.screen.RealisticRefusalScreen;

/** What the colours in a preview mean, in its lower left corner: the hatched ground no computation has reached, and the waters of the flow view. */
final class PreviewKeys {
	static final int SWATCH = 7;
	// Edge, gap, swatch, gap.
	private static final int TEXT_X = 3 + SWATCH + 3;
	private static final int UNCOMPUTED_GROUND = 0xFF5E8C3E;
	// The key shows a channel a little short of the brightest, as most channels on the map are.
	private static final float FLOW_KEY_AREA = 1048576.0F;

	/** One entry of the flow view's key: a colour the view paints water in (ABGR, as NativeImage stores it) and its name. */
	record FlowKey(int color, String label) {
	}

	static final List<FlowKey> FLOW_KEYS = List.of(
		new FlowKey(RenderMode.flowChannel(Double.NaN, FLOW_KEY_AREA), RTFTranslationKeys.GUI_LABEL_PREVIEW_FLOW_CHANNEL),
		new FlowKey(RenderMode.FLOW_LAKE, RTFTranslationKeys.GUI_LABEL_PREVIEW_FLOW_LAKE),
		new FlowKey(RenderMode.FLOW_WETLAND, RTFTranslationKeys.GUI_LABEL_PREVIEW_FLOW_WETLAND),
		new FlowKey(RenderMode.FLOW_OUTLET, RTFTranslationKeys.GUI_LABEL_PREVIEW_FLOW_OUTLET));

	private PreviewKeys() {
	}

	/** A hatched swatch and its name. Returns the top of its box, above which the next key stands. */
	static int drawUncomputed(GuiGraphics graphics, int x, int y, int width, int height) {
		Font font = Minecraft.getInstance().font;
		FluvialCanvas canvas = FluvialCanvas.of(graphics, font);
		String label = Component.translatable(RTFTranslationKeys.GUI_LABEL_PREVIEW_UNCOMPUTED).getString();
		float scale = scale(List.of(label));
		// The text wraps when it no longer fits beside the swatch, as it can at a low GUI scale, where it is drawn larger.
		int textSpace = (int) ((width - 4 - TEXT_X - 3) / scale);
		List<String> lines = PreviewLegendLayout.keyLines(label, font::width, textSpace, locale());
		int textWidth = lines.stream().mapToInt(font::width).max().orElse(0);
		int textHeight = scaledHeight(lines.size(), scale);
		int boxWidth = Math.min(width - 4, TEXT_X + (int) Math.ceil(textWidth * scale) + 3);
		int boxHeight = Math.max(SWATCH, textHeight) + 6;
		int left = x + 2;
		int top = y + height - boxHeight - 2;
		box(canvas, left, top, boxWidth, boxHeight);
		int swatchTop = top + (boxHeight - SWATCH) / 2;
		for (int sz = 0; sz < SWATCH; sz++) {
			for (int sx = 0; sx < SWATCH; sx++) {
				int color = UncomputedShade.apply(UNCOMPUTED_GROUND, sx, sz);
				canvas.fill(left + 3 + sx, swatchTop + sz, left + 4 + sx, swatchTop + sz + 1, color);
			}
		}
		int textTop = top + (boxHeight - textHeight) / 2;
		for (int i = 0; i < lines.size(); i++) {
			canvas.scaledText(lines.get(i), left + TEXT_X, textTop, scale, 0, i * PreviewLegendLayout.LINE_HEIGHT, FluvialUiPalette.TEXT_PRIMARY);
		}
		return top;
	}

	/** One solid swatch and a name for each water, above {@code bottom}. Returns the top of its box. */
	static int drawFlow(GuiGraphics graphics, int x, int bottom, int width) {
		Font font = Minecraft.getInstance().font;
		FluvialCanvas canvas = FluvialCanvas.of(graphics, font);
		List<String> labels = FLOW_KEYS.stream().map(key -> Component.translatable(key.label()).getString()).toList();
		float scale = scale(labels);
		int textSpace = (int) ((width - 4 - TEXT_X - 3) / scale);
		Locale locale = locale();
		List<List<String>> lines = labels.stream().map(label -> PreviewLegendLayout.keyLines(label, font::width, textSpace, locale)).toList();
		int textWidth = lines.stream().flatMap(List::stream).mapToInt(font::width).max().orElse(0);
		int[] heights = new int[lines.size()];
		int boxHeight = 4;
		for (int i = 0; i < heights.length; i++) {
			heights[i] = Math.max(SWATCH, scaledHeight(lines.get(i).size(), scale)) + 2;
			boxHeight += heights[i];
		}
		int boxWidth = Math.min(width - 4, TEXT_X + (int) Math.ceil(textWidth * scale) + 3);
		int left = x + 2;
		int top = bottom - boxHeight - 2;
		box(canvas, left, top, boxWidth, boxHeight);
		int rowTop = top + 2;
		for (int i = 0; i < lines.size(); i++) {
			int swatchTop = rowTop + (heights[i] - SWATCH) / 2;
			canvas.fill(left + 3, swatchTop, left + 3 + SWATCH, swatchTop + SWATCH, argb(FLOW_KEYS.get(i).color()));
			int textTop = rowTop + (heights[i] - scaledHeight(lines.get(i).size(), scale)) / 2;
			for (int line = 0; line < lines.get(i).size(); line++) {
				canvas.scaledText(lines.get(i).get(line), left + TEXT_X, textTop, scale, 0, line * PreviewLegendLayout.LINE_HEIGHT, FluvialUiPalette.TEXT_PRIMARY);
			}
			rowTop += heights[i];
		}
		return top;
	}

	/** Whether the flow view has colours of a READY result to explain. */
	static boolean explainsFlow(RenderMode mode, @Nullable ReadyPreviewFacts.Grid shown) {
		return mode == RenderMode.FLUVIAL_FLOW && shown != null && shown.colours(mode);
	}

	// An ink edge round the panel's scrim.
	private static void box(FluvialCanvas canvas, int left, int top, int width, int height) {
		canvas.fill(left, top, left + width, top + height, FluvialUiPalette.EDGE_OUTER);
		canvas.fill(left + 1, top + 1, left + width - 1, top + height - 1, FluvialUiPalette.PANEL_SCRIM);
	}

	// How tall these many lines are in GUI pixels at this scale, from the first line's top to the last glyph's foot.
	private static int scaledHeight(int lines, float scale) {
		return (int) Math.ceil(((lines - 1) * PreviewLegendLayout.LINE_HEIGHT + PreviewLegendLayout.GLYPH_HEIGHT) * scale);
	}

	private static float scale(List<String> labels) {
		return PreviewLegendLayout.scale(labels, Minecraft.getInstance().getWindow().getGuiScale());
	}

	private static Locale locale() {
		return RealisticRefusalScreen.locale(Minecraft.getInstance().getLanguageManager().getSelected());
	}

	// NativeImage stores ABGR; GUI fills take ARGB.
	private static int argb(int abgr) {
		return (abgr & 0xFF00FF00) | ((abgr & 0xFF) << 16) | ((abgr >>> 16) & 0xFF);
	}
}
