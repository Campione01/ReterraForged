package raccoonman.reterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

/** Love's drag contract: debounce, one computing plus the latest waiting, and the final viewport on release. */
class ViewportRequestsTest {

	@Test
	void aPausedDragAsksOnceAfterTheDebounce() {
		ViewportRequests requests = new ViewportRequests();
		assertFalse(requests.poll(0), "nothing moved");
		requests.changed(1_000);
		assertFalse(requests.poll(1_000 + ViewportRequests.DEBOUNCE_MILLIS - 1), "still inside the debounce");
		assertTrue(requests.poll(1_000 + ViewportRequests.DEBOUNCE_MILLIS), "the drag paused");
		assertFalse(requests.poll(5_000), "one request per pause");
	}

	@Test
	void aLongDragStillRefreshesButNeverRunsTwoAtOnce() {
		ViewportRequests requests = new ViewportRequests();
		List<Long> submitted = new ArrayList<>();
		long finishAt = -1;
		for (long now = 0; now <= 2_000; now += 16) {
			requests.changed(now);
			if (finishAt >= 0 && now >= finishAt) {
				requests.finished();
				finishAt = -1;
			}
			if (requests.poll(now)) {
				assertEquals(-1, finishAt, "a request was submitted while another computed");
				submitted.add(now);
				finishAt = now + 300;
			}
		}
		assertTrue(submitted.size() >= 2, "the view refreshes during a long drag: " + submitted);
		assertTrue(submitted.size() <= 2_000 / ViewportRequests.MAX_WAIT_MILLIS + 1, "at most one per max wait: " + submitted);
		assertTrue(submitted.getFirst() >= ViewportRequests.MAX_WAIT_MILLIS, "a moving drag waits for the max wait: " + submitted);
	}

	@Test
	void movesDuringAComputationCollapseIntoOneLatestRequest() {
		ViewportRequests requests = new ViewportRequests();
		requests.changed(0);
		assertTrue(requests.poll(ViewportRequests.DEBOUNCE_MILLIS));
		for (long now = 200; now < 1_000; now += 10) {
			requests.changed(now);
			assertFalse(requests.poll(now + ViewportRequests.MAX_WAIT_MILLIS), "only one frame computes at a time");
		}
		requests.finished();
		assertTrue(requests.poll(2_000), "the latest view is asked for once the running frame is done");
		assertFalse(requests.poll(3_000), "the moves in between were merged into that one");
	}

	@Test
	void releasingSubmitsTheFinalViewAtOnce() {
		ViewportRequests requests = new ViewportRequests();
		requests.changed(0);
		assertTrue(requests.poll(ViewportRequests.DEBOUNCE_MILLIS));
		requests.changed(200);
		requests.released(210);
		assertTrue(requests.poll(211), "the final viewport does not wait for the debounce or the running frame");
		assertFalse(requests.waiting());
	}

	@Test
	void aRebuildDropsWhatWaited() {
		ViewportRequests requests = new ViewportRequests();
		requests.changed(0);
		requests.reset();
		assertFalse(requests.poll(10_000));
	}

	// A settings slider or a zoom slider dragged for a second, a step every frame, while each frame takes 300 ms to compute.
	@Test
	void aDraggedSliderComputesItsFinalStateOnce() {
		ViewportRequests requests = new ViewportRequests();
		List<Long> submitted = new ArrayList<>();
		long lastEdit = 62 * 16;
		long finishAt = -1;
		for (long now = 0; now <= 4_000; now += 16) {
			if (now <= lastEdit) requests.changed(now);
			if (finishAt >= 0 && now >= finishAt) {
				requests.finished();
				finishAt = -1;
			}
			if (requests.poll(now)) {
				submitted.add(now);
				finishAt = now + 300;
			}
		}
		assertTrue(submitted.size() < 1_000 / 16 / 4, "far fewer frames than slider steps: " + submitted);
		assertEquals(1, submitted.stream().filter(at -> at >= lastEdit).count(), "the final state is computed once: " + submitted);
		assertTrue(submitted.getLast() - lastEdit <= ViewportRequests.MAX_WAIT_MILLIS, "and soon after the slider stops: " + submitted);
	}

	@Test
	void aFrameAskedForAtOnceCoversWhatWaitedAndComputesUntilFinished() {
		ViewportRequests requests = new ViewportRequests();
		requests.changed(0);
		requests.submitted();
		assertFalse(requests.poll(10_000), "the frame asked for at once already shows the edit");
		requests.changed(20_000);
		assertFalse(requests.poll(20_000 + ViewportRequests.DEBOUNCE_MILLIS), "it still computes");
		requests.finished();
		assertTrue(requests.poll(20_000 + ViewportRequests.DEBOUNCE_MILLIS), "the next edit follows once it is done");
	}
}
