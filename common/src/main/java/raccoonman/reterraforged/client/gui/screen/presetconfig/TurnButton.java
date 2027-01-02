package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.util.function.IntConsumer;

import org.lwjgl.glfw.GLFW;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.client.gui.Tooltips;

/** Turns the 3D preview by a quarter and names the direction it faces. The right button and Shift turn it back. */
final class TurnButton extends Button {
	/** Clockwise from north, which the preview faces at first. */
	private static final String[] DIRECTIONS = { RTFTranslationKeys.GUI_VIEW_NORTH, RTFTranslationKeys.GUI_VIEW_EAST, RTFTranslationKeys.GUI_VIEW_SOUTH,
		RTFTranslationKeys.GUI_VIEW_WEST };
	private final IntConsumer turn;

	/** @param turn given 1 for a quarter clockwise and -1 for one back */
	TurnButton(IntConsumer turn) {
		super(-1, -1, 28, 20, CommonComponents.EMPTY, button -> turn.accept(Screen.hasShiftDown() ? -1 : 1), DEFAULT_NARRATION);
		this.turn = turn;
		this.setTooltip(Tooltips.create(RTFTranslationKeys.GUI_VIEW_HELP_TURN));
	}

	/** @param quarters how far from north the preview faces, in quarters clockwise */
	static Component direction(int quarters) {
		return Component.translatable(DIRECTIONS[quarters & 3]);
	}

	void face(int quarters) {
		this.setMessage(direction(quarters));
	}

	@Override
	public boolean mouseClicked(double mouseX, double mouseY, int button) {
		if (button != GLFW.GLFW_MOUSE_BUTTON_RIGHT || !this.active || !this.visible || !this.clicked(mouseX, mouseY)) return super.mouseClicked(mouseX, mouseY, button);
		this.playDownSound(Minecraft.getInstance().getSoundManager());
		this.turn.accept(-1);
		return true;
	}

	@Override
	public void renderString(GuiGraphics graphics, Font font, int color) {
		int label = font.width(this.getMessage()), sign = RollButton.signWidth(font);
		int free = this.getWidth() - label - sign;
		int gap = Math.clamp(free / 3, 1, 4);
		int left = this.getX() + (free - gap) / 2;
		int middle = this.getY() + this.getHeight() / 2;
		graphics.drawString(font, this.getMessage(), left, middle - 4, color);
		RollButton.drawSign(graphics, font, left + label + gap + sign / 2.0F, middle, color);
	}
}
