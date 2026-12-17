package raccoonman.reterraforged.client.gui.screen.hydrology;

import java.util.function.IntConsumer;
import java.util.function.IntFunction;

import org.lwjgl.glfw.GLFW;

import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.network.chat.CommonComponents;

/**
 * A whole-number setting on a vanilla slider. It commits once, when the handle is let go or after an arrow key step, never while
 * dragging; the server's value replaces the shown one only while the player is not holding the handle.
 */
final class HydrologySlider extends AbstractSliderButton {
	private final int min;
	private final int max;
	private final int step;
	private final IntFunction<net.minecraft.network.chat.Component> label;
	private final IntConsumer commit;
	private int committed;
	private boolean held;

	HydrologySlider(int min, int max, int step, int value, IntFunction<net.minecraft.network.chat.Component> label, IntConsumer commit) {
		super(0, 0, 0, HydrologyLayout.ROW, CommonComponents.EMPTY, 0.0D);
		this.min = min;
		this.max = max;
		this.step = step;
		this.label = label;
		this.commit = commit;
		this.committed = this.snap(value);
		this.value = this.share(this.committed);
		this.updateMessage();
	}

	int intValue() {
		return this.snap(this.min + (int) Math.round(this.value * (this.max - this.min)));
	}

	private int snap(int value) {
		int stepped = this.min + Math.round((value - this.min) / (float) this.step) * this.step;
		return Math.max(this.min, Math.min(this.max, stepped));
	}

	private double share(int value) {
		return this.max == this.min ? 0.0D : (value - this.min) / (double) (this.max - this.min);
	}

	/** Shows the server's value unless the player is moving the handle. */
	void showServerValue(int value) {
		if (this.held) {
			return;
		}
		this.committed = this.snap(value);
		this.value = this.share(this.committed);
		this.updateMessage();
	}

	/**
	 * Gives up a drag that can no longer finish because the slider left the view: the release does not reach a hidden control, and a
	 * change made while it was out of sight must neither be sent nor keep the server's value away. The last confirmed value is shown.
	 */
	void cancelDrag() {
		if (this.held) {
			this.held = false;
			this.value = this.share(this.committed);
			this.updateMessage();
		}
	}

	/** Shows the label again, for a label that depends on more than the value. */
	void relabel() {
		this.updateMessage();
	}

	@Override
	protected void updateMessage() {
		this.setMessage(this.label.apply(this.intValue()));
	}

	@Override
	protected void applyValue() {
	}

	@Override
	public void onClick(double mouseX, double mouseY) {
		this.held = true;
		super.onClick(mouseX, mouseY);
	}

	@Override
	protected void onDrag(double mouseX, double mouseY, double dragX, double dragY) {
		if (this.held) {
			super.onDrag(mouseX, mouseY, dragX, dragY);
		}
	}

	@Override
	public void onRelease(double mouseX, double mouseY) {
		super.onRelease(mouseX, mouseY);
		this.released();
	}

	/** The handle is let go: the value snaps to its step and is sent once if it changed. A release of a cancelled drag does nothing. */
	void released() {
		if (!this.held) {
			return;
		}
		this.held = false;
		this.value = this.share(this.intValue());
		this.updateMessage();
		this.commitIfChanged();
	}

	@Override
	public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
		// The screen hands keys to the focused widget even when it is not shown, and a slider that is out of sight must not change.
		if (!this.active || !this.visible) {
			return false;
		}
		if (keyCode == GLFW.GLFW_KEY_LEFT || keyCode == GLFW.GLFW_KEY_RIGHT) {
			int next = this.snap(this.intValue() + (keyCode == GLFW.GLFW_KEY_LEFT ? -this.step : this.step));
			this.value = this.share(next);
			this.updateMessage();
			this.commitIfChanged();
			return true;
		}
		return super.keyPressed(keyCode, scanCode, modifiers);
	}

	private void commitIfChanged() {
		int value = this.intValue();
		if (value != this.committed) {
			this.committed = value;
			this.commit.accept(value);
		}
	}
}
