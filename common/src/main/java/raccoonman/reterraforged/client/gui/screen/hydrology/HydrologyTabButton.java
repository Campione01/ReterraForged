package raccoonman.reterraforged.client.gui.screen.hydrology;

import org.lwjgl.glfw.GLFW;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.TabButton;
import net.minecraft.client.gui.components.tabs.Tab;
import net.minecraft.client.gui.components.tabs.TabManager;

/**
 * A vanilla tab button that works without vanilla's full-width tab bar: a click, Enter or Space opens its tab. In vanilla the bar
 * opens a tab when its button takes focus, which a column of the screen cannot use. It is drawn as the top of the panel under it:
 * the open tab in the panel's own glass with a brass bar along its top and no edge below, the others a shade darker and edged all
 * round, so the row and the panel read as one piece.
 */
final class HydrologyTabButton extends TabButton {
	private final TabManager manager;
	private final boolean sound;

	/**
	 * @param sound whether switching plays the click, as vanilla's tabs do; off where no game is running
	 */
	HydrologyTabButton(TabManager manager, Tab tab, int width, int height, boolean sound) {
		super(manager, tab, width, height);
		this.manager = manager;
		this.sound = sound;
	}

	@Override
	public void onClick(double mouseX, double mouseY) {
		this.open();
	}

	@Override
	public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
		if (this.active && this.visible && (keyCode == GLFW.GLFW_KEY_ENTER || keyCode == GLFW.GLFW_KEY_KP_ENTER || keyCode == GLFW.GLFW_KEY_SPACE)) {
			this.open();
			return true;
		}
		return super.keyPressed(keyCode, scanCode, modifiers);
	}

	void open() {
		if (this.manager.getCurrentTab() != this.tab()) {
			this.manager.setCurrentTab(this.tab(), this.sound);
		}
	}

	@Override
	public void renderWidget(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
		int x = this.getX(), y = this.getY(), right = this.getRight(), bottom = this.getBottom();
		boolean selected = this.isSelected();
		if (selected) {
			graphics.fill(x, y, right, bottom, HydrologyPalette.PANEL);
			graphics.fill(x, y, right, y + 1, HydrologyPalette.EDGE);
			graphics.fill(x, y + 1, x + 1, bottom, HydrologyPalette.EDGE);
			graphics.fill(right - 1, y + 1, right, bottom, HydrologyPalette.EDGE);
			graphics.fill(x + 1, y + 1, right - 1, y + 3, HydrologyPalette.BRASS);
		} else {
			graphics.fill(x + 1, y + 1, right - 1, bottom - 1, this.isHovered() ? HydrologyPalette.TAB_HOVER : HydrologyPalette.TAB);
			graphics.renderOutline(x, y, this.getWidth(), this.getHeight(), HydrologyPalette.EDGE);
			graphics.fill(x + 1, bottom - 2, right - 1, bottom - 1, HydrologyPalette.RULE);
		}
		if (this.isFocused() && keyboard()) {
			graphics.renderOutline(x + 1, y + 1, this.getWidth() - 2, this.getHeight() - 2, HydrologyPalette.TAB_FOCUS);
		}
		Minecraft minecraft = Minecraft.getInstance();
		if (minecraft == null) {
			return;
		}
		int color = selected ? HydrologyPalette.TITLE : this.isHovered() ? HydrologyPalette.TEXT_TAB_HOVER : HydrologyPalette.TEXT_FAINT;
		renderScrollingString(graphics, minecraft.font, this.getMessage(), x + 2, y + 2, right - 2, bottom, color);
	}

	private static boolean keyboard() {
		Minecraft minecraft = Minecraft.getInstance();
		return minecraft != null && minecraft.getLastInputType().isKeyboard();
	}
}
