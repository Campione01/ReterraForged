package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.util.List;
import java.util.function.Predicate;

import org.jetbrains.annotations.Nullable;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;

/**
 * The small strip at a preview's upper left once a view too large for exact values has its last copy: it says that the view stays coarse. The
 * keys have the lower left, so the two never push each other about.
 */
final class ReadyPreviewHint {
	private static final int HEIGHT = PreviewKeys.LINE + PreviewKeys.PAD_Y;

	private ReadyPreviewHint() {
	}

	/** Draws the note between {@code top} and {@code bottom}, unless it stands aside, which {@code hides} is asked with its place. */
	static void drawCoarse(GuiGraphics graphics, int x, int top, int width, int bottom, Predicate<StepAside.Box> hides) {
		Font font = Minecraft.getInstance().font;
		String label = Component.translatable(RTFTranslationKeys.GUI_LABEL_PREVIEW_COARSE).getString();
		float scale = PreviewLegendLayout.scale(List.of(label), Minecraft.getInstance().getWindow().getGuiScale());
		var box = place(x, top, width, bottom, (int) Math.ceil(font.width(label) * scale) + 2 * PreviewKeys.PAD_X, HEIGHT);
		if (box == null || hides.test(box)) return;
		graphics.fill(box.left(), box.top(), box.right(), box.bottom(), PreviewKeys.STRIP);
		PreviewKeys.text(graphics, font, label, box.left() + PreviewKeys.PAD_X, box.top() + PreviewKeys.PAD_Y / 2, scale);
	}

	/** Where a note of this size goes on a map from {@code top} to {@code bottom}: at its upper left. Null when it does not fit. */
	static @Nullable StepAside.Box place(int x, int top, int width, int bottom, int boxWidth, int boxHeight) {
		int left = x + PreviewKeys.MARGIN, boxTop = top + PreviewKeys.MARGIN;
		if (boxWidth > width - 2 * PreviewKeys.MARGIN || boxTop + boxHeight > bottom - PreviewKeys.MARGIN) return null;
		return new StepAside.Box(left, boxTop, left + boxWidth, boxTop + boxHeight);
	}
}
