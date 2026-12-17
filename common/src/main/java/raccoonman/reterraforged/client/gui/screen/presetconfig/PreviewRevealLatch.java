package raccoonman.reterraforged.client.gui.screen.presetconfig;

import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialPreviewCoordinator;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialPreviewState;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialProgressSnapshot;

/**
 * What both previews show of the REALISTIC state during one render pass. The 3D pane reports its last frame while it paints, and
 * that can complete a publication; so its pending paint runs first, the state is read once, and both panes cover or reveal from
 * that one reading.
 */
final class PreviewRevealLatch {
	enum Cover {
		/** Nothing over the preview. */
		NONE,
		/** The state's name in the corner. */
		STATUS_LINE,
		/** The black mask with progress or the state and its message. */
		MASK
	}

	private boolean realistic;
	private FluvialPreviewCoordinator.Display display = new FluvialPreviewCoordinator.Display(FluvialPreviewState.NO_RESULT, "", null, false);
	private boolean masked;
	private FluvialProgressSnapshot progress = FluvialProgressSnapshot.idle();

	/** At the start of a render pass, before either pane is drawn. */
	void beginPass(Runnable pendingUploads, FluvialPreviewCoordinator coordinator) {
		pendingUploads.run();
		this.latch(coordinator);
	}

	void latch(FluvialPreviewCoordinator coordinator) {
		this.realistic = coordinator.realisticEnabled();
		this.display = coordinator.display();
		this.masked = coordinator.masksPreview();
		this.progress = coordinator.liveProgress();
	}

	/** {@code showsMask}: the page covers its previews while there is no current result (the REALISTIC page). */
	Cover cover(boolean showsMask) {
		if (!this.realistic) {
			return Cover.NONE;
		}
		if (showsMask && this.masked) {
			return Cover.MASK;
		}
		return this.state() == FluvialPreviewState.READY ? Cover.NONE : Cover.STATUS_LINE;
	}

	/** Whether the mask carries the progress bar and its details: from Start until both previews have shown the result. */
	boolean showsProgress() {
		return this.state().busy();
	}

	/** The progress both previews print in this pass. */
	FluvialProgressSnapshot progress() {
		return this.progress;
	}

	boolean realistic() {
		return this.realistic;
	}

	FluvialPreviewState state() {
		return this.display.state();
	}

	FluvialPreviewCoordinator.Display display() {
		return this.display;
	}
}
