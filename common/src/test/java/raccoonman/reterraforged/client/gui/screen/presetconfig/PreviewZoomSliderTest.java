package raccoonman.reterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** The zoom sliders ask their pane for one frame when they stop, not one per step they pass. */
class PreviewZoomSliderTest {
	private long now;

	@Test
	void aDraggedZoomAsksForOneFrameWhenItStops() {
		var requests = new ViewportRequests();
		var slider = this.slider(new FitIslandView(), requests);
		slider.onClick(20, 0);
		int asked = 0;
		for (int step = 1; step <= 20; step++) {
			this.now = step * 16L;
			slider.onDrag(20 + step * 4, 0, 4, 0);
			if (requests.poll(this.now)) asked++;
		}
		assertEquals(0, asked, "no frame while the slider still moves");
		assertFalse(requests.poll(this.now + ViewportRequests.DEBOUNCE_MILLIS - 1), "the slider has not paused yet");
		assertTrue(requests.poll(this.now + ViewportRequests.DEBOUNCE_MILLIS), "the zoom it stopped at");
		requests.finished();
		assertFalse(requests.poll(this.now + 10_000), "once");
	}

	@Test
	void aClickOnAFittedViewAsksEvenWhereTheValueStays() {
		var fit = new FitIslandView();
		var requests = new ViewportRequests();
		var slider = this.slider(fit, requests);
		slider.onClick(4, 0);
		assertTrue(requests.poll(ViewportRequests.DEBOUNCE_MILLIS), "the lowest zoom");
		requests.finished();
		fit.fit(new FitIslandView.Choice(1, 43_264));
		this.now = 1_000;
		slider.onClick(4, 0);
		assertFalse(fit.fitted(), "a zoom gesture leaves Fit");
		assertTrue(requests.poll(1_000 + ViewportRequests.DEBOUNCE_MILLIS), "and asks for the unfitted view at the same value");
		requests.finished();
		this.now = 2_000;
		slider.onClick(4, 0);
		assertFalse(requests.poll(10_000), "the same value on an unfitted view asks for nothing");
	}

	private PresetEditorPage.PreviewZoomSlider slider(FitIslandView fit, ViewportRequests requests) {
		var slider = new PresetEditorPage.PreviewZoomSlider(null, fit, requests, () -> this.now);
		slider.setX(0);
		slider.setWidth(208);
		return slider;
	}
}
