package raccoonman.reterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

/** A preview request ends when a newer one starts or the preview closes: its result is dropped, its queued work never runs and its resources are released once. */
class PreviewSessionTest {

	@Test
	void aNewerRequestCancelsAndInvalidatesTheOlderOne() {
		PreviewSession session = new PreviewSession();
		CompletableFuture<Integer> first = new CompletableFuture<>();
		long firstGeneration = session.begin();
		session.track(firstGeneration, first);
		long secondGeneration = session.begin();
		assertTrue(first.isCancelled());
		assertFalse(session.isCurrent(firstGeneration));
		assertTrue(session.isCurrent(secondGeneration));

		CompletableFuture<Integer> second = new CompletableFuture<>();
		session.track(secondGeneration, second);
		session.close();
		assertTrue(second.isCancelled());
		assertFalse(session.isCurrent(secondGeneration));
		assertThrows(IllegalStateException.class, session::begin);
	}

	@Test
	void queuedWorkOfASupersededRequestNeverRuns() {
		PreviewSession session = new PreviewSession();
		List<Runnable> queue = new ArrayList<>();
		Executor pool = queue::add;
		AtomicInteger ran = new AtomicInteger();

		long first = session.begin();
		Executor firstExecutor = session.executor(first, pool);
		firstExecutor.execute(ran::incrementAndGet);
		firstExecutor.execute(ran::incrementAndGet);
		queue.remove(0).run();
		assertEquals(1, ran.get(), "a current task runs");

		long second = session.begin();
		firstExecutor.execute(ran::incrementAndGet);
		assertEquals(1, queue.size(), "a superseded request submits nothing new");
		queue.remove(0).run();
		assertEquals(1, ran.get(), "a queued task of a superseded request is dropped");

		session.executor(second, pool).execute(ran::incrementAndGet);
		session.close();
		queue.remove(0).run();
		assertEquals(1, ran.get(), "a queued task of a closed preview is dropped");
	}

	@Test
	void everyRequestIsReleasedExactlyOnce() {
		PreviewSession session = new PreviewSession();
		AtomicInteger completedReleases = new AtomicInteger();
		AtomicInteger supersededReleases = new AtomicInteger();
		AtomicInteger staleReleases = new AtomicInteger();
		AtomicInteger closedReleases = new AtomicInteger();

		long completed = session.begin();
		CompletableFuture<String> done = new CompletableFuture<>();
		session.track(completed, done, completedReleases::incrementAndGet);
		assertEquals(0, completedReleases.get(), "a running request keeps its resources");
		done.complete("tile");
		assertEquals(1, completedReleases.get(), "a finished request releases its resources");

		long superseded = session.begin();
		CompletableFuture<String> running = new CompletableFuture<>();
		session.track(superseded, running, supersededReleases::incrementAndGet);
		long current = session.begin();
		assertEquals(1, supersededReleases.get(), "a superseded request is released at once");
		running.complete("late tile");
		assertEquals(1, supersededReleases.get());

		CompletableFuture<String> stale = new CompletableFuture<>();
		session.track(superseded, stale, staleReleases::incrementAndGet);
		assertTrue(stale.isCancelled(), "a request tracked after it was superseded is cancelled");
		assertEquals(1, staleReleases.get());

		CompletableFuture<String> last = new CompletableFuture<>();
		session.track(current, last, closedReleases::incrementAndGet);
		session.close();
		assertEquals(1, closedReleases.get(), "closing the preview releases its request");
		session.close();
		assertEquals(1, closedReleases.get());
		assertEquals(1, completedReleases.get());
	}

	@Test
	void bothPreviewsCoverTheSameArea() {
		for (double zoom : new double[] { 1.0D, 68.0D, 100.0D }) {
			int span = PreviewScale.worldSpan(zoom);
			assertEquals(span, PreviewScale.sampleScale(zoom) * PreviewScale.MAP_SAMPLE_RESOLUTION);
			for (int viewportWidth : new int[] { 96, 128, 150, 256 }) {
				int visibleSamples = PreviewScale.isometricVisibleSamples(viewportWidth, PreviewScale.ISOMETRIC_SAMPLE_RESOLUTION);
				assertEquals(span, visibleSamples * PreviewScale.isometricSampleScale(zoom, viewportWidth), 0.01F);
			}
		}
		assertEquals(38400, PreviewScale.worldSpan(1.0D));
		assertEquals(3.0F, PreviewScale.heightScaleFactor(1.0D));
		assertEquals(35.0F, PreviewScale.heightScaleFactor(100.0D));
	}
}
