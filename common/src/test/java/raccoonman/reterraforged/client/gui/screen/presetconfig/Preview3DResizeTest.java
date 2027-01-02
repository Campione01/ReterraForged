package raccoonman.reterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayDeque;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;

class Preview3DResizeTest {
	@Test
	void fullscreenKeepsTheAcceptedFrameAndQueuesTheCurrentOneWithoutInput() {
		var frames = new Preview3DFrames<String>();
		var client = new ArrayDeque<Runnable>();
		var displayed = new AtomicReference<Float>();
		var windowed = windowed(frames);
		frames.deliver(windowed, client::add, () -> displayed.set(windowed.sampleScale()));
		client.removeFirst().run();

		var fullscreen = resize(frames, 366);
		assertTrue(fullscreen.keepFrame(), "resize must not clear the finished CPU terrain before its replacement arrives");
		assertTrue(fullscreen.reproject(), "the existing terrain must be available for painting at the new size");
		assertEquals(windowed.sampleScale(), displayed.get().floatValue());
		assertTrue(fullscreen.generate(), "a different sample scale must request a fresh frame from resize itself");
		assertNotEquals(windowed.sampleScale(), fullscreen.sampleScale());
		frames.deliver(fullscreen, client::add, () -> displayed.set(fullscreen.sampleScale()));
		client.removeFirst().run();
		assertEquals(fullscreen.sampleScale(), displayed.get().floatValue());
	}

	@Test
	void fittedIslandAtTheReportedFullscreenSizeReprojectsWithoutRegenerating() {
		var frames = new Preview3DFrames<String>();
		float fittedScale = 16_384.0F / PreviewScale.ISOMETRIC_SAMPLE_RESOLUTION;
		var first = frames.request("owner island, same fitted footprint", fittedScale, 176, 176, false);
		frames.deliver(first, Runnable::run, () -> {});
		var fullscreen = frames.request("owner island, same fitted footprint", fittedScale, 366, 366, true);
		assertTrue(fullscreen.keepFrame());
		assertTrue(fullscreen.reproject());
		assertFalse(fullscreen.generate(), "viewport size does not change the fitted terrain samples");
	}

	@Test
	void consecutiveResizesCancelOldWorkAndRejectItsAlreadyQueuedPresentation() {
		var frames = new Preview3DFrames<String>();
		var client = new ArrayDeque<Runnable>();
		var displayed = new AtomicReference<String>();
		var first = windowed(frames);
		frames.deliver(first, Runnable::run, () -> displayed.set("windowed"));
		var superseded = resize(frames, 230);
		var tile = frames.session().track(superseded.generation(), new CompletableFuture<>());
		frames.deliver(superseded, client::add, () -> displayed.set("superseded"));

		var latest = resize(frames, 366);
		assertTrue(tile.isCancelled());
		assertTrue(latest.keepFrame());
		client.removeFirst().run();
		assertEquals("windowed", displayed.get());
		frames.deliver(latest, client::add, () -> displayed.set("fullscreen"));
		client.removeFirst().run();
		assertEquals("fullscreen", displayed.get());
	}

	@Test
	void equalSizeDoesNotRepaintButReturningToTheAcceptedSizeReprojects() {
		var frames = new Preview3DFrames<String>();
		var initial = windowed(frames);
		frames.deliver(initial, Runnable::run, () -> {});
		var sameSize = resize(frames, 176);
		assertTrue(sameSize.keepFrame());
		assertFalse(sameSize.reproject());
		assertFalse(sameSize.generate());

		assertTrue(resize(frames, 366).generate());
		var returned = resize(frames, 176);
		assertTrue(returned.keepFrame());
		assertTrue(returned.reproject());
		assertFalse(returned.generate(), "the retained terrain already samples the original viewport");
	}

	@Test
	void changedInputsAndPendingContentEditsCannotReuseAnOlderFrame() {
		var frames = new Preview3DFrames<String>();
		var first = frames.request("seed 42 and overlay A", 48, 176, 176, false);
		frames.deliver(first, Runnable::run, () -> {});
		var different = frames.request("seed 43 and overlay B", 48, 366, 366, true);
		assertFalse(different.keepFrame());
		assertTrue(different.generate());

		frames.deliver(different, Runnable::run, () -> {});
		frames.request("seed 43 and overlay B", 48, 366, 366, false); // Same key, a preset setting was changed.
		assertFalse(frames.request("seed 43 and overlay B", 48, 176, 176, true).keepFrame());
	}

	@Test
	void leavingThePageRejectsPresentationEvenIfItWasAlreadyOnTheClientQueue() {
		var frames = new Preview3DFrames<String>();
		var client = new ArrayDeque<Runnable>();
		var displayed = new AtomicReference<String>();
		var requested = windowed(frames);
		frames.deliver(requested, client::add, () -> displayed.set("closed frame"));
		frames.close();
		client.removeFirst().run();
		assertNull(displayed.get());
	}

	@Test
	void resizingOnlyTheFittedRasterKeepsTheTerrainPassAndRejectsOldPixels() {
		var frames = new Preview3DFrames<String>();
		var workers = new ArrayDeque<Runnable>();
		var client = new ArrayDeque<Runnable>();
		var displayed = new AtomicReference<String>();
		var first = frames.request("island", 64.0F, 176, 176, false);
		frames.deliver(first, Runnable::run, () -> {});
		var refinement = frames.session().track(first.generation(), new CompletableFuture<>());
		assertTrue(frames.paint(first.generation(), workers::add, client::add, current -> "window", displayed::set, Preview3DResizeTest::failed));
		workers.removeFirst().run();

		var next = frames.request("island", 64.0F, 366, 366, true);
		assertEquals(first.generation(), next.generation());
		assertFalse(refinement.isCancelled());
		assertFalse(frames.paint(next.generation(), workers::add, client::add, current -> "duplicate", displayed::set, Preview3DResizeTest::failed));
		assertTrue(workers.isEmpty(), "the first raster still owns the slot until the client sees it");
		client.removeFirst().run();
		assertNull(displayed.get());

		assertTrue(frames.paint(next.generation(), workers::add, client::add, current -> "fullscreen", displayed::set, Preview3DResizeTest::failed));
		workers.removeFirst().run();
		assertNull(displayed.get(), "the worker cannot install a texture");
		client.removeFirst().run();
		assertEquals("fullscreen", displayed.get());
		frames.close();
		assertTrue(refinement.isCancelled());
	}

	@Test
	void aTurnOrReadyUpdateCancelsTheWorkerAndClosingDropsItsQueuedSuccessor() {
		var frames = new Preview3DFrames<String>();
		var workers = new ArrayDeque<Runnable>();
		var client = new ArrayDeque<Runnable>();
		var displayed = new AtomicReference<String>();
		long generation = windowed(frames).generation();
		var live = new AtomicReference<Boolean>();
		assertTrue(frames.paint(generation, workers::add, client::add, current -> {
			frames.invalidate();
			live.set(current.getAsBoolean());
			return "old direction";
		}, displayed::set, Preview3DResizeTest::failed));
		workers.removeFirst().run();
		assertEquals(Boolean.FALSE, live.get());
		client.removeFirst().run();
		assertNull(displayed.get());
		assertTrue(frames.session().isCurrent(generation), "a turn must not regenerate the land");

		assertTrue(frames.paint(generation, workers::add, client::add, current -> "coarse", displayed::set, Preview3DResizeTest::failed));
		workers.removeFirst().run();
		frames.invalidate();
		client.removeFirst().run();
		assertNull(displayed.get());

		assertTrue(frames.paint(generation, workers::add, client::add, current -> "exact", displayed::set, Preview3DResizeTest::failed));
		workers.removeFirst().run();
		frames.close();
		client.removeFirst().run();
		assertFalse(frames.painting());
		assertNull(displayed.get());
		assertFalse(frames.paint(generation, workers::add, client::add, current -> "closed", displayed::set, Preview3DResizeTest::failed));
	}

	@Test
	void staleVersionsModesAndDirectionsCannotBePicked() {
		var frame = new PreviewFrame(null, 0, 0, 8.0F, 2048, 1.0F, null, false, true);
		var coarse = new ReadyPreviewFacts.Grid(RenderMode.HYPSOMETRIC, 1, null, new int[1], new int[1], new int[1], new float[1], new int[1]);
		var exact = new ReadyPreviewFacts.Grid(coarse.mode(), coarse.size(), coarse.identity(), coarse.colors(), coarse.solid(), coarse.fluid(), coarse.runoffArea(), coarse.reading());
		var original = new Preview3DRaster.Source(1, frame, coarse, null, RenderMode.HYPSOMETRIC, true, PreviewTurn.SOUTH, 176, 176);
		assertTrue(original.matches(new Preview3DRaster.Source(1, frame, coarse, null, RenderMode.HYPSOMETRIC, true, PreviewTurn.SOUTH, 176, 176)));
		assertFalse(original.matches(null));
		assertFalse(original.matches(new Preview3DRaster.Source(2, frame, coarse, null, RenderMode.HYPSOMETRIC, true, PreviewTurn.SOUTH, 176, 176)));
		assertFalse(original.matches(new Preview3DRaster.Source(1, frame, exact, null, RenderMode.HYPSOMETRIC, true, PreviewTurn.SOUTH, 176, 176)));
		assertFalse(original.matches(new Preview3DRaster.Source(1, frame, coarse, null, RenderMode.ATLAS, true, PreviewTurn.SOUTH, 176, 176)));
		assertFalse(original.matches(new Preview3DRaster.Source(1, frame, coarse, null, RenderMode.HYPSOMETRIC, false, PreviewTurn.SOUTH, 176, 176)));
		assertFalse(original.matches(new Preview3DRaster.Source(1, frame, coarse, null, RenderMode.HYPSOMETRIC, true, PreviewTurn.WEST, 176, 176)));
		assertFalse(original.matches(new Preview3DRaster.Source(1, frame, coarse, null, RenderMode.HYPSOMETRIC, true, PreviewTurn.SOUTH, 176, 177)));
	}

	private static void failed(Throwable failure) {
		throw new AssertionError(failure);
	}

	private static Preview3DFrames.Request<String> windowed(Preview3DFrames<String> frames) {
		return frames.request("same terrain", PreviewScale.isometricSampleScale(57, 176), 176, 176, false);
	}

	private static Preview3DFrames.Request<String> resize(Preview3DFrames<String> frames, int size) {
		return frames.request("same terrain", PreviewScale.isometricSampleScale(57, size), size, size, true);
	}
}
