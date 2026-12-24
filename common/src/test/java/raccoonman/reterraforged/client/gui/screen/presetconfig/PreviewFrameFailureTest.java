package raccoonman.reterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayDeque;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialBundle;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialComputation;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialDraft;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialPreviewCoordinator;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialPreviewState;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialResult;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialResultIdentity;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.SyntheticOverlay;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels;

class PreviewFrameFailureTest {
	@Test
	void currentMarksFailureEndsPublicationOnTheNextClientTask() {
		var coordinator = new FluvialPreviewCoordinator(Runnable::run, () -> 0);
		var result = new BrokenResult();
		var computed = new CompletableFuture<FluvialResult>();
		coordinator.updateDraft(true, new FluvialDraft(42L, "input", "settings", 0, 0));
		assertTrue(coordinator.start((draft, callback) -> new FluvialComputation.Job() {
			@Override public CompletableFuture<FluvialResult> completion() { return computed; }
			@Override public void cancel() {}
		}));
		computed.complete(result);
		var client = new ArrayDeque<Runnable>();
		try (var session = new PreviewSession()) {
			long generation = session.begin();
			CompletableFuture.completedFuture(result)
				.thenApply(value -> RealisticMarks.of(value, 0, 0, 64, 2))
				.exceptionally(error -> {
					session.reportFailure(generation, error, client::add, coordinator::frameFailed);
					return null;
				});
			assertEquals(FluvialPreviewState.PUBLISHING, coordinator.state());
			assertEquals(1, client.size());
			client.remove().run();
			assertEquals(FluvialPreviewState.FAILED, coordinator.state());
			assertEquals("broken wet sample", coordinator.error());
			assertTrue(result.released);
		}
	}

	@Test
	void currentFrameForwardsTheOriginalFailureIncludingItsWrapper() {
		try (var session = new PreviewSession()) {
			var error = new CompletionException(new OutOfMemoryError("Direct buffer memory"));
			var received = new ArrayDeque<Throwable>();
			session.reportFailure(session.begin(), error, Runnable::run, received::add);
			Throwable delivered = received.remove();
			assertSame(error, delivered);
			assertThrows(AssertionError.class, () -> assertSame(error, delivered.getCause()));
		}
	}

	@Test
	void cancelledAndSupersededFailuresNeverReachTheClientCallback() {
		var client = new ArrayDeque<Runnable>();
		try (var session = new PreviewSession()) {
			long first = session.begin();
			session.reportFailure(first, new CompletionException(new CancellationException()), client::add, cause -> {
				throw new AssertionError(cause);
			});
			assertTrue(client.isEmpty());
			boolean[] reported = {false};
			session.reportFailure(first, new IllegalStateException("obsolete"), client::add, cause -> reported[0] = true);
			session.begin();
			client.remove().run();
			assertFalse(reported[0]);
		}
	}

	private static final class BrokenResult implements FluvialResult {
		boolean released;

		@Override public FluvialResultIdentity identity() { return new FluvialResultIdentity("manifest", "result", 42L, "input", "settings"); }
		@Override public boolean ownsAnchor(int x, int z) { return true; }
		@Override public FluvialOverlay overlay() { return new SyntheticOverlay(SyntheticOverlay.Mode.MASK_ONLY, 0, 0, new Levels(256, 63)); }
		@Override public boolean waterInFootprint(int x0, int z0, int x1, int z1) { throw new IllegalStateException("broken wet sample"); }
		@Override public FluvialBundle bundle() { throw new UnsupportedOperationException(); }
		@Override public void release() { this.released = true; }
	}
}
