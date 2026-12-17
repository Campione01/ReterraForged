package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.util.List;

import org.jetbrains.annotations.Nullable;

import com.mojang.blaze3d.vertex.PoseStack;

import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;

/**
 * The small note at a preview's right edge while its READY facts are still being refined: a slowly pulsing dot and a word; or, once a
 * view too large for exact values has its last copy, a steady dot and a line that says the view stays coarse. It sits in the lower
 * right corner, or just above the keys of the lower left corner when they are drawn, so the two never overlap, even in a narrow
 * preview.
 */
final class ReadyPreviewHint {
	// ARGB: the box of the uncomputed key, a pale water blue for the dot, and the legend's light text.
	private static final int BOX = 0xC0000000;
	private static final int DOT = 0x7FD8FF;
	private static final int TEXT = 0xE0E0E0;
	private static final int DOT_SIZE = 3;
	private static final long PULSE_MILLIS = 1600L;

	private ReadyPreviewHint() {
	}

	/** Draws the note; {@code keyTop} is the top of the keys in the lower left corner, or the preview's bottom when none is drawn. */
	static void draw(GuiGraphics graphics, int x, int y, int width, int height, int keyTop) {
		draw(graphics, x, y, width, height, keyTop, RTFTranslationKeys.GUI_LABEL_PREVIEW_REFINING, pulse(Util.getMillis()));
	}

	/** The note of a view whose READY facts stay coarse; placed as {@link #draw}. */
	static void drawCoarse(GuiGraphics graphics, int x, int y, int width, int height, int keyTop) {
		draw(graphics, x, y, width, height, keyTop, RTFTranslationKeys.GUI_LABEL_PREVIEW_COARSE, 0xFF);
	}

	private static void draw(GuiGraphics graphics, int x, int y, int width, int height, int keyTop, String key, int dotAlpha) {
		Font font = Minecraft.getInstance().font;
		String label = Component.translatable(key).getString();
		float scale = PreviewLegendLayout.scale(List.of(label), Minecraft.getInstance().getWindow().getGuiScale());
		int textWidth = (int) Math.ceil(font.width(label) * scale);
		int textHeight = (int) Math.ceil(font.lineHeight * scale);
		Box box = place(x, y, width, height, keyTop, DOT_SIZE + textWidth + 9, Math.max(DOT_SIZE, textHeight) + 4);
		if (box == null) return;
		graphics.fill(box.left(), box.top(), box.right(), box.bottom(), BOX);
		int boxHeight = box.bottom() - box.top();
		int dotTop = box.top() + (boxHeight - DOT_SIZE) / 2;
		graphics.fill(box.left() + 3, dotTop, box.left() + 3 + DOT_SIZE, dotTop + DOT_SIZE, dotAlpha << 24 | DOT);
		PoseStack pose = graphics.pose();
		pose.pushPose();
		try {
			pose.translate(box.left() + DOT_SIZE + 6, box.top() + (boxHeight - textHeight) / 2.0F + 1, 0.0F);
			pose.scale(scale, scale, 1.0F);
			graphics.drawString(font, label, 0, 0, TEXT, false);
		} finally {
			pose.popPose();
		}
	}

	/**
	 * Where a note of this size goes in the preview at {@code x, y}: two pixels in from its right edge, and two above its bottom or above
	 * {@code keyTop} when the corner keys are drawn. Null when it does not fit.
	 */
	static @Nullable Box place(int x, int y, int width, int height, int keyTop, int boxWidth, int boxHeight) {
		int bottom = Math.min(keyTop, y + height) - 2;
		int right = x + width - 2;
		Box box = new Box(right - boxWidth, bottom - boxHeight, right, bottom);
		return boxWidth > width - 4 || box.top() < y + 2 ? null : box;
	}

	record Box(int left, int top, int right, int bottom) {
	}

	/** The dot's alpha at this time: a smooth swell between a faint and a full dot. */
	static int pulse(long millis) {
		double phase = (millis % PULSE_MILLIS) / (double) PULSE_MILLIS;
		return 96 + (int) Math.round(159 * (0.5 - 0.5 * Math.cos(2.0 * Math.PI * phase)));
	}
}
