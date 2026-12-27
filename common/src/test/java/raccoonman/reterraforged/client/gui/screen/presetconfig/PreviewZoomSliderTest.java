package raccoonman.reterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** The zoom slider asks for one frame when it stops, not one per step it passes. */
class PreviewZoomSliderTest {
	private long now;

	@Test
	void aDraggedZoomAsksForOneFrameWhenItStops() {
		var requests = new ViewportRequests();
		var slider = this.slider(new PreviewView(), requests);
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
		var view = new PreviewView();
		var fit = view.fit;
		var requests = new ViewportRequests();
		var slider = this.slider(view, requests);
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

	@Test
	void theWheelZoomsUpAndDownAndASidewaysOneDoesNothing() {
		var view = new PreviewView();
		var requests = new ViewportRequests();
		var slider = this.slider(view, requests);
		double first = slider.getValue();
		assertFalse(slider.scroll(0.0D));
		assertEquals(first, slider.getValue());
		assertFalse(requests.waiting());
		assertTrue(slider.scroll(1.0D));
		assertEquals(first + 0.05D, slider.getValue(), 1.0E-9D);
		assertEquals(slider.getValue(), view.zoom, "the next layout goes on from there");
		assertTrue(requests.waiting());
		assertTrue(slider.scroll(-0.4D));
		assertEquals(first, slider.getValue(), 1.0E-9D);
	}

	@Test
	void theWheelAtTheEndOfTheRangeAsksForNoFrame() {
		var view = new PreviewView();
		view.zoom = 1.0D;
		var requests = new ViewportRequests();
		assertTrue(this.slider(view, requests).scroll(1.0D));
		assertEquals(1.0D, view.zoom);
		assertFalse(requests.waiting());
	}

	@Test
	void theWheelNeverComesCloserWhenItZoomsOutOfAFittedIsland() {
		var view = new PreviewView();
		var requests = new ViewportRequests();
		var slider = this.slider(view, requests);
		slider.setValue(0.0D);
		view.fit.fit(new FitIslandView.Choice(1, 65_536));
		assertTrue(slider.scroll(-1.0D));
		assertEquals(65_536, view.fit.span(slider.getLerpedValue()), "wider than the slider's widest view");
		assertFalse(requests.waiting());
		assertTrue(slider.scroll(1.0D));
		assertFalse(view.fit.fitted());
		assertTrue(view.fit.span(slider.getLerpedValue()) < 65_536);
		assertTrue(requests.waiting());
	}

	private PreviewZoomSlider slider(PreviewView view, ViewportRequests requests) {
		var slider = new PreviewZoomSlider(view, requests, () -> this.now);
		slider.setX(0);
		slider.setWidth(208);
		return slider;
	}
}
