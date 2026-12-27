package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.util.function.LongSupplier;

import org.lwjgl.glfw.GLFW;

import net.minecraft.network.chat.Component;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.client.gui.Tooltips;
import raccoonman.reterraforged.client.gui.widget.Slider;

/** The zoom of the preview. It asks for a frame once it stops rather than for every step it passes. */
final class PreviewZoomSlider extends Slider {
	private static final double WHEEL_STEP = 0.05D;
	private final PreviewView view;
	private final ViewportRequests requests;
	private final LongSupplier clock;

	PreviewZoomSlider(PreviewView view, ViewportRequests requests, LongSupplier clock) {
		super(-1, -1, -1, -1, (float) PreviewScale.MIN_ZOOM, (float) PreviewScale.MIN_ZOOM, (float) PreviewScale.MAX_ZOOM,
			Component.translatable(RTFTranslationKeys.GUI_SLIDER_ZOOM), Slider.Format.INT, null);
		this.view = view;
		this.requests = requests;
		this.clock = clock;
		this.setTooltip(Tooltips.create(Tooltips.translationKey(RTFTranslationKeys.GUI_SLIDER_ZOOM)));
		this.setValue(view.zoom);
	}

	@Override
	public void setValue(double value) {
		super.setValue(value);
		this.applyValue();
	}

	@Override
	public void applyValue() {
		super.applyValue();
		this.view.zoom = this.getValue();
	}

	@Override
	public void onClick(double mouseX, double mouseY) {
		double previous = this.getValue();
		super.onClick(mouseX, mouseY);
		this.manualZoom(previous);
	}

	@Override
	protected void onDrag(double mouseX, double mouseY, double dx, double dy) {
		double previous = this.getValue();
		super.onDrag(mouseX, mouseY, dx, dy);
		this.manualZoom(previous);
	}

	@Override
	public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
		double previous = this.getValue();
		boolean consumed = super.keyPressed(keyCode, scanCode, modifiers);
		if (consumed && (keyCode == GLFW.GLFW_KEY_LEFT || keyCode == GLFW.GLFW_KEY_RIGHT)) this.manualZoom(previous);
		return consumed;
	}

	/** A turn of the wheel over the preview, up to come closer. Returns whether it was one: a wheel turned sideways has a scrollY of 0. */
	boolean scroll(double scrollY) {
		if (scrollY == 0) return false;
		double previous = this.getValue();
		// Fit may show more than the slider's widest view. Leaving it there would come closer.
		if (scrollY < 0 && previous == 0 && this.view.fit.fitted()) return true;
		this.setValue(Math.clamp(previous + Math.copySign(WHEEL_STEP, scrollY), 0.0D, 1.0D));
		this.manualZoom(previous);
		return true;
	}

	private void manualZoom(double previous) {
		// Vanilla skips its change callback at a clamped value, but the first zoom gesture still leaves Fit.
		if (this.view.fit.manualZoom() || this.getValue() != previous) this.requests.changed(this.clock.getAsLong());
	}
}
