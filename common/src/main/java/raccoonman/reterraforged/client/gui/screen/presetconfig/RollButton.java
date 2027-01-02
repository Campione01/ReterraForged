package raccoonman.reterraforged.client.gui.screen.presetconfig;

import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.network.chat.Component;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.client.gui.Tooltips;

/** The button beside the seed that rolls another one. */
final class RollButton extends Button {
	private static final String SIGN = "\u21BB";
	// The font has the sign at half the size of its letters.
	private static final float SCALE = 2.0F;
	private static final int SIGN_HEIGHT = 8;

	RollButton(Runnable roll) {
		super(-1, -1, 20, 20, Component.translatable(RTFTranslationKeys.GUI_RANDOM_SEED), button -> roll.run(), DEFAULT_NARRATION);
		this.setTooltip(Tooltips.create(this.getMessage()));
	}

	@Override
	public void renderString(GuiGraphics graphics, Font font, int color) {
		drawSign(graphics, font, this.getX() + this.getWidth() / 2.0F, this.getY() + this.getHeight() / 2.0F, color);
	}

	/** Draws the turning arrow about this middle. */
	static void drawSign(GuiGraphics graphics, Font font, float x, float y, int color) {
		graphics.pose().pushPose();
		graphics.pose().translate(x, y, 0.0F);
		graphics.pose().scale(SCALE, SCALE, 1.0F);
		// Of the width of a sign the last pixel is the gap to the next one.
		graphics.pose().translate(-(font.width(SIGN) - 1) / 2.0F, -SIGN_HEIGHT / 2.0F, 0.0F);
		graphics.drawString(font, SIGN, 0, 0, color);
		graphics.pose().popPose();
	}

	static int signWidth(Font font) {
		return (int) Math.ceil((font.width(SIGN) - 1) * SCALE);
	}
}
