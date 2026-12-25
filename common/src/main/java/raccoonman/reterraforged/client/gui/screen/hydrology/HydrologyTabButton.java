package raccoonman.reterraforged.client.gui.screen.hydrology;

import org.lwjgl.glfw.GLFW;

import net.minecraft.client.gui.components.TabButton;
import net.minecraft.client.gui.components.tabs.Tab;
import net.minecraft.client.gui.components.tabs.TabManager;

/**
 * A vanilla tab button that works without vanilla's full-width tab bar: a click, Enter or Space opens its tab. In vanilla the bar
 * opens a tab when its button takes focus, which a column of the screen cannot use.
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
}
