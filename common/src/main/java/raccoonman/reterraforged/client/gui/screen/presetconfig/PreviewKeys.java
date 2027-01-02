package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;
import java.util.function.ToIntFunction;

import org.jetbrains.annotations.Nullable;

import com.mojang.blaze3d.vertex.PoseStack;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.client.gui.fluvialui.FluvialUiPalette;

/**
 * What the colours in a preview mean, as one low strip at its lower left: the waters of the flow view and the hatched ground no
 * computation has reached, each only where the picture shows it.
 */
final class PreviewKeys {
	static final int SWATCH = 7;
	/** The panel's scrim, a little clearer, since the map goes on under it. */
	static final int STRIP = 0xB0000000 | FluvialUiPalette.PANEL_SCRIM & 0xFFFFFF;
	static final int MARGIN = 3, PAD_X = 4, PAD_Y = 2;
	static final int LINE = 11;
	private static final int STRIP_SWATCH = 6, SWATCH_GAP = 3, ENTRY_GAP = 7;
	private static final int UNCOMPUTED_GROUND = 0xFF5E8C3E;
	// The key shows a channel a little short of the brightest.
	private static final double FLOW_KEY_WIDTH = 40.0;

	/** One entry of the flow view's key: a colour the view paints water in (ABGR, as NativeImage stores it) and its name. */
	record FlowKey(int color, String label) {
	}

	static final List<FlowKey> FLOW_KEYS = List.of(
		new FlowKey(RenderMode.flowChannel(FLOW_KEY_WIDTH), RTFTranslationKeys.GUI_LABEL_PREVIEW_FLOW_CHANNEL),
		new FlowKey(RenderMode.FLOW_LAKE, RTFTranslationKeys.GUI_LABEL_PREVIEW_FLOW_LAKE),
		new FlowKey(RenderMode.FLOW_WETLAND, RTFTranslationKeys.GUI_LABEL_PREVIEW_FLOW_WETLAND),
		new FlowKey(RenderMode.FLOW_OUTLET, RTFTranslationKeys.GUI_LABEL_PREVIEW_FLOW_OUTLET));

	/** Where an entry of the strip stands, from the strip's inner corner: its swatch at {@code x}, in this line. */
	record Placed(int entry, String label, int x, int line) {
	}

	/** The strip's entries, laid out. {@code width} and {@code height} take in the padding. */
	record Strip(List<Placed> entries, int width, int height) {
	}

	private PreviewKeys() {
	}

	/** The waters of {@link #FLOW_KEYS} that a grid of the flow view shows, a bit each; 0 for any other view. */
	static int waters(RenderMode mode, @Nullable ReadyPreviewFacts.Grid shown) {
		if (mode != RenderMode.FLUVIAL_FLOW || shown == null || !shown.colours(mode)) return 0;
		int waters = 0;
		for (int color : shown.colors()) {
			if (ReadyPreviewFacts.channel(color)) waters |= 1;
			else if (color == RenderMode.FLOW_LAKE) waters |= 2;
			else if (color == RenderMode.FLOW_WETLAND) waters |= 4;
			else if (color == RenderMode.FLOW_OUTLET) waters |= 8;
		}
		return waters;
	}

	/** Lays the entries out in reading order, as many to a line as fit a map of this width; one too long for a line is cut short. */
	static Strip strip(List<String> labels, ToIntFunction<String> textWidth, int mapWidth) {
		int room = mapWidth - 2 * MARGIN - 2 * PAD_X, text = STRIP_SWATCH + SWATCH_GAP;
		var entries = new ArrayList<Placed>();
		int x = 0, line = 0, widest = 0;
		for (int i = 0; i < labels.size(); i++) {
			String label = PreviewLegendLayout.shorten(labels.get(i), room - text, textWidth);
			int width = text + textWidth.applyAsInt(label);
			if (x > 0 && x + ENTRY_GAP + width > room) {
				x = 0;
				line++;
			}
			if (x > 0) x += ENTRY_GAP;
			entries.add(new Placed(i, label, x, line));
			x += width;
			widest = Math.max(widest, x);
		}
		return new Strip(entries, widest + 2 * PAD_X, (line + 1) * LINE + 2 * PAD_Y);
	}

	/**
	 * Draws the strip of these waters and, where the marks show some, of the uncomputed ground, unless it stands aside.
	 *
	 * @param hides asked with the strip's place whether it stands aside
	 * @return the top of the strip's place, or the map's bottom without entries
	 */
	static int draw(GuiGraphics graphics, int x, int y, int width, int height, int waters, boolean uncomputed, Predicate<StepAside.Box> hides) {
		var colors = new ArrayList<Integer>();
		var labels = new ArrayList<String>();
		for (int i = 0; i < FLOW_KEYS.size(); i++) {
			if ((waters & 1 << i) == 0) continue;
			colors.add(argb(FLOW_KEYS.get(i).color()));
			labels.add(Component.translatable(FLOW_KEYS.get(i).label()).getString());
		}
		if (uncomputed) labels.add(Component.translatable(RTFTranslationKeys.GUI_LABEL_PREVIEW_UNCOMPUTED).getString());
		if (labels.isEmpty()) return y + height;
		Font font = Minecraft.getInstance().font;
		float scale = PreviewLegendLayout.scale(labels, Minecraft.getInstance().getWindow().getGuiScale());
		var strip = strip(labels, label -> (int) Math.ceil(font.width(label) * scale), width);
		int left = x + MARGIN, top = y + height - MARGIN - strip.height();
		if (hides.test(new StepAside.Box(left, top, left + strip.width(), top + strip.height()))) return top;
		graphics.fill(left, top, left + strip.width(), top + strip.height(), STRIP);
		for (Placed entry : strip.entries()) {
			int entryX = left + PAD_X + entry.x(), lineTop = top + PAD_Y + entry.line() * LINE;
			int swatchTop = lineTop + (LINE - STRIP_SWATCH) / 2;
			if (entry.entry() < colors.size()) {
				graphics.fill(entryX, swatchTop, entryX + STRIP_SWATCH, swatchTop + STRIP_SWATCH, colors.get(entry.entry()));
			} else {
				hatched(graphics, entryX, swatchTop);
			}
			text(graphics, font, entry.label(), entryX + STRIP_SWATCH + SWATCH_GAP, lineTop, scale);
		}
		return top;
	}

	private static void hatched(GuiGraphics graphics, int x, int y) {
		for (int sz = 0; sz < STRIP_SWATCH; sz++) {
			for (int sx = 0; sx < STRIP_SWATCH; sx++) {
				graphics.fill(x + sx, y + sz, x + sx + 1, y + sz + 1, UncomputedShade.apply(UNCOMPUTED_GROUND, sx, sz));
			}
		}
	}

	/** Text with a shadow, in the middle of a line of a strip that begins at {@code top}. */
	static void text(GuiGraphics graphics, Font font, String text, int x, int top, float scale) {
		PoseStack pose = graphics.pose();
		pose.pushPose();
		try {
			pose.translate(x, top + Math.round((LINE - PreviewLegendLayout.GLYPH_HEIGHT * scale) / 2.0F), 0.0F);
			pose.scale(scale, scale, 1.0F);
			graphics.drawString(font, text, 0, 0, FluvialUiPalette.TEXT_PRIMARY, true);
		} finally {
			pose.popPose();
		}
	}

	// NativeImage stores ABGR; GUI fills take ARGB.
	private static int argb(int abgr) {
		return (abgr & 0xFF00FF00) | ((abgr & 0xFF) << 16) | ((abgr >>> 16) & 0xFF);
	}
}
