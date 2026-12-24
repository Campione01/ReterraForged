package raccoonman.reterraforged.client.gui.fluvialui;

import com.mojang.blaze3d.vertex.PoseStack;

import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.resources.ResourceLocation;

/**
 * What the hydrology panels draw with: fills, GUI sprites and text, all on whole GUI pixels. Text is drawn at full size without a
 * shadow; only the preview legend's Latin labels are scaled, by {@link FluvialText#integerSafeScale}. The game draws on a
 * {@link GuiGraphics} with its font; tests record the calls and measure text themselves.
 */
public interface FluvialCanvas {
	void fill(int x0, int y0, int x1, int y1, int color);

	/** A whole sprite over this box, nine-sliced when its metadata says so. */
	void sprite(ResourceLocation sprite, int x, int y, int width, int height);

	/** Part of a stretch sprite at its own size: the texels from (u, v), width by height, at (x, y). */
	void spriteRegion(ResourceLocation sprite, int textureWidth, int textureHeight, int u, int v, int x, int y, int width, int height);

	/** The text's width at full size. */
	int width(String text);

	/** Full-size text without a shadow; returns its width. */
	int text(String text, int x, int y, int color);

	/**
	 * Text at {@code (dx, dy)} in a space scaled about the whole GUI pixel {@code (x, y)}. With a scale from
	 * {@link FluvialText#integerSafeScale} every font pixel then covers whole screen pixels.
	 */
	void scaledText(String text, int x, int y, float scale, int dx, int dy, int color);

	static FluvialCanvas of(GuiGraphics graphics, Font font) {
		return new Gui(graphics, font);
	}

	record Gui(GuiGraphics graphics, Font font) implements FluvialCanvas {
		@Override
		public void fill(int x0, int y0, int x1, int y1, int color) {
			this.graphics.fill(x0, y0, x1, y1, color);
		}

		@Override
		public void sprite(ResourceLocation sprite, int x, int y, int width, int height) {
			this.graphics.blitSprite(sprite, x, y, width, height);
		}

		@Override
		public void spriteRegion(ResourceLocation sprite, int textureWidth, int textureHeight, int u, int v, int x, int y, int width, int height) {
			this.graphics.blitSprite(sprite, textureWidth, textureHeight, u, v, x, y, width, height);
		}

		@Override
		public int width(String text) {
			return this.font.width(text);
		}

		@Override
		public int text(String text, int x, int y, int color) {
			this.graphics.drawString(this.font, text, x, y, color, false);
			return this.font.width(text);
		}

		@Override
		public void scaledText(String text, int x, int y, float scale, int dx, int dy, int color) {
			if (scale == 1.0F) {
				this.text(text, x + dx, y + dy, color);
				return;
			}
			PoseStack pose = this.graphics.pose();
			pose.pushPose();
			try {
				pose.translate(x, y, 0.0F);
				pose.scale(scale, scale, 1.0F);
				this.graphics.drawString(this.font, text, dx, dy, color, false);
			} finally {
				pose.popPose();
			}
		}
	}
}
