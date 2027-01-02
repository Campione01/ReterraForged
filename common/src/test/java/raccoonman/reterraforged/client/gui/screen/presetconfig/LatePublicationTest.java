package raccoonman.reterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayDeque;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.Test;

import net.minecraft.core.RegistryAccess;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialBundle;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialComputation;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialDraft;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialPreviewCoordinator;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialPreviewState;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialResult;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialResultIdentity;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;

/** A verified result whose 3D picture takes longer than its publication waits. */
class LatePublicationTest {
	private static final FluvialDraft DRAFT = new FluvialDraft(42L, "input", "settings", 0, 0);

	private final AtomicLong now = new AtomicLong();
	private final FluvialPreviewCoordinator coordinator = new FluvialPreviewCoordinator(Runnable::run, this.now::get);
	private final Preview3DFrames<IsometricPreview.Inputs> frames = new Preview3DFrames<>();
	private final ArrayDeque<Runnable> client = new ArrayDeque<>(), workers = new ArrayDeque<>();
	private final AtomicInteger asked = new AtomicInteger();

	/** As the canvas asks for a frame. */
	private Preview3DFrames.Request<IsometricPreview.Inputs> ask() {
		this.asked.incrementAndGet();
		var inputs = new IsometricPreview.Inputs(1L, 42L, RegistryAccess.EMPTY, this.coordinator.drawnIdentity(), IsometricPreview.Inputs.readyIdentity(this.coordinator),
			RenderMode.HYPSOMETRIC, false, 0, 0, 68.0D, 2048, false);
		return this.frames.request(inputs, 8.0F, 270, 270, false);
	}

	/** Paints the frame as the canvas does and reports it if it may still go on display. Returns whether it did. */
	private boolean paint(Preview3DFrames.Request<IsometricPreview.Inputs> request) {
		if (!request.inputs().current(this.coordinator)) return false;
		assertTrue(this.frames.paint(request.generation(), this.workers::add, this.client::add, current -> "picture", picture -> {
			if (request.inputs().current(this.coordinator)) this.coordinator.frameShown(true, request.inputs().overlay());
		}, failure -> {
			throw new AssertionError(failure);
		}));
		this.workers.removeFirst().run();
		this.client.removeFirst().run();
		return true;
	}

	@Test
	void aPictureThatComesAfterTheTimeIsAcceptedAndEndsTheWaiting() {
		var completion = new CompletableFuture<FluvialResult>();
		this.coordinator.setPreviewsOnDisplay(false, true);
		this.coordinator.updateDraft(true, DRAFT);
		this.coordinator.start((draft, progress) -> new FluvialComputation.Job() {
			@Override
			public CompletableFuture<FluvialResult> completion() {
				return completion;
			}

			@Override
			public void cancel() {
			}
		});
		this.coordinator.setDrawnChangedListener(this::ask);
		completion.complete(new Verified());
		assertEquals(FluvialPreviewState.PUBLISHING, this.coordinator.state());
		assertEquals(1, this.asked.get());
		var late = this.ask();
		assertNull(late.inputs().ready());

		this.now.addAndGet(TimeUnit.MINUTES.toMillis(10));
		this.coordinator.tick();
		assertEquals(FluvialPreviewState.READY, this.coordinator.state());
		assertTrue(this.coordinator.awaitingFrames());
		assertEquals(2, this.asked.get(), "the same result is drawn, so nothing asks for another picture");
		assertNull(this.coordinator.pictureFacts());

		assertTrue(this.paint(late));
		assertFalse(this.coordinator.awaitingFrames());
		assertNull(this.coordinator.display().previewNotice());

		assertNotNull(this.coordinator.pictureFacts(), "from now on the pictures have the facts of the result");
		assertFalse(late.inputs().current(this.coordinator));
		assertTrue(this.paint(this.ask()));
	}

	@Test
	void aViewMovedDuringTheWaitingEndsItToo() {
		this.aPublicationThatRanOut();
		var moved = this.ask();
		assertNull(moved.inputs().ready());
		assertTrue(this.paint(moved));
		assertFalse(this.coordinator.awaitingFrames());
	}

	private void aPublicationThatRanOut() {
		this.coordinator.setPreviewsOnDisplay(false, true);
		this.coordinator.updateDraft(true, DRAFT);
		this.coordinator.start((draft, progress) -> new FluvialComputation.Job() {
			@Override
			public CompletableFuture<FluvialResult> completion() {
				return CompletableFuture.completedFuture(new Verified());
			}

			@Override
			public void cancel() {
			}
		});
		this.now.addAndGet(TimeUnit.MINUTES.toMillis(10));
		this.coordinator.tick();
		assertTrue(this.coordinator.awaitingFrames());
	}

	private static final class Verified implements FluvialResult {
		private final FluvialResultIdentity identity = new FluvialResultIdentity("manifest", "content", DRAFT.seed(), DRAFT.inputFingerprint(), DRAFT.settingsFingerprint(), DRAFT.islands());
		private final FluvialOverlay overlay = new FluvialOverlay() {
			@Override
			public boolean owns(float x, float z) {
				return true;
			}

			@Override
			public void mark(Cell cell, float x, float z) {
			}

			@Override
			public boolean compose(Cell cell, float x, float z) {
				return false;
			}

			@Override
			public void release() {
			}
		};

		@Override
		public boolean verifiedForPublication() {
			return true;
		}

		@Override
		public FluvialResultIdentity identity() {
			return this.identity;
		}

		@Override
		public boolean ownsAnchor(int x, int z) {
			return true;
		}

		@Override
		public FluvialOverlay overlay() {
			return this.overlay;
		}

		@Override
		public FluvialBundle bundle() {
			return List::of;
		}

		@Override
		public void release() {
		}
	}
}
