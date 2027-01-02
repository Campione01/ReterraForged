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
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;

import net.minecraft.client.gui.screens.worldselection.WorldCreationContext;
import net.minecraft.server.RegistryLayer;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.levelgen.WorldOptions;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialBundle;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialComputation;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialDraft;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialPreviewCoordinator;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialPreviewState;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialResult;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialResultIdentity;
import raccoonman.reterraforged.world.worldgen.TestContexts;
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

	/** The land of a canvas is what {@code land} holds: it is replaced where a frame arrives, and stays where one fails. */
	@Test
	void theLandOfTheSeedBeforeIsNotCurrentWhileTheNewOneIsMadeNorAfterItFailed() {
		TestContexts.bootstrapMinecraft();
		var game = new WorldCreationContext(new WorldOptions(42L, true, false), null, null, RegistryLayer.createRegistryAccess(), null, WorldDataConfiguration.DEFAULT);
		var coordinator = new FluvialPreviewCoordinator(Runnable::run, () -> 0L);
		var screen = new PresetConfigScreen(coordinator, Runnable::run, Runnable::run, null) {
			@Override
			public WorldCreationContext getSettings() {
				return game;
			}
		};
		var terrain = new PreviewTerrain(screen, () -> null);
		var land = new AtomicReference<PreviewTerrain.Land>();
		var failures = new ArrayDeque<Throwable>();
		try (var session = new PreviewSession()) {
			this.ask(session, land, failures, game, 0L, 0, true);
			assertTrue(terrain.isCurrent(land.get()));
			this.ask(session, land, failures, game, 0L, 640, true);
			assertTrue(terrain.isCurrent(land.get()), "a view that has moved on shows the same land");
			this.ask(session, land, failures, game, 0L, 1280, false);
			assertEquals(1, failures.size());
			assertEquals(640, land.get().key().centerX());
			assertTrue(terrain.isCurrent(land.get()), "a failed frame of the same settings leaves land that can be picked");

			terrain.changed();
			assertFalse(terrain.isCurrent(land.get()), "seed B is rolled");
			this.ask(session, land, failures, game, 1L, 1280, false);
			assertEquals(2, failures.size());
			assertEquals(0L, land.get().key().revision(), "the picture of seed A is still on display");
			assertFalse(terrain.isCurrent(land.get()));

			this.ask(session, land, failures, game, 1L, 1280, true);
			assertTrue(terrain.isCurrent(land.get()));
		} finally {
			coordinator.close();
		}
	}

	/** Asks for a frame whose biomes are named by a task of their own, as the canvas does. */
	private void ask(PreviewSession session, AtomicReference<PreviewTerrain.Land> land, ArrayDeque<Throwable> failures, WorldCreationContext game, long revision, int centerX,
		boolean named) {
		long generation = session.begin();
		var key = new PreviewTerrain.Key(revision, game.worldgenLoadContext(), FluvialPreviewCoordinator.NO_OVERLAY, centerX, 0, 8.0F);
		session.then(generation, CompletableFuture.completedFuture(key), Runnable::run, tile -> {
			if (!named) throw new IllegalStateException("biomes");
			return new PreviewTerrain.Land(tile, null, null, RenderMode.BIOME_TYPE, false);
		}).thenAccept(land::set).exceptionally(failure -> {
			session.reportFailure(generation, failure, Runnable::run, failures::add);
			return null;
		});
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
