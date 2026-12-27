package raccoonman.reterraforged.client.gui.screen.presetconfig;

import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialMessages;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialPreviewCoordinator;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialPreviewState;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialProgressSnapshot;

/**
 * What the editor shows of the computation during one render pass. The 3D preview reports its frame while it paints, and that can complete
 * a publication; so its pending paint runs first, the state is read once, and everything that is drawn goes by that one reading.
 */
final class PreviewRevealLatch {
	enum Cover {
		/** The land alone: before a computation, with its result, and with an old one. */
		NONE,
		/** How far the computation is. */
		PROGRESS,
		/** Why there is no result, or no picture of it. */
		FAILURE
	}

	private boolean realistic;
	private FluvialPreviewCoordinator.Display display = new FluvialPreviewCoordinator.Display(FluvialPreviewState.NO_RESULT, "", null, false);
	private boolean failedWithThisDraft;
	private FluvialProgressSnapshot progress = FluvialProgressSnapshot.idle();

	/** At the start of a render pass, before anything is drawn. */
	void beginPass(Runnable pendingUploads, FluvialPreviewCoordinator coordinator) {
		pendingUploads.run();
		this.latch(coordinator);
	}

	void latch(FluvialPreviewCoordinator coordinator) {
		this.realistic = coordinator.realisticEnabled();
		this.display = coordinator.display();
		this.failedWithThisDraft = coordinator.failedWithThisDraft();
		this.progress = coordinator.liveProgress();
	}

	/** What lies over the preview. A failure goes once the player changes what has failed: the land has to be seen for that. */
	Cover cover() {
		if (!this.realistic) return Cover.NONE;
		FluvialPreviewState state = this.state();
		if (state.busy()) return Cover.PROGRESS;
		if (state == FluvialPreviewState.READY) return FluvialMessages.previewBroken(this.display.previewNotice()) ? Cover.FAILURE : Cover.NONE;
		return this.failed() ? Cover.FAILURE : Cover.NONE;
	}

	/** Whether the settings as they are now have failed. An error that is kept from others explains nothing here, also beside a result. */
	boolean failed() {
		return this.failedWithThisDraft && !this.display.error().isEmpty();
	}

	/** Whether the settings no longer are those of the result there is, and nothing else is said about it. */
	boolean outdated() {
		return this.realistic && this.state() == FluvialPreviewState.STALE && this.cover() == Cover.NONE;
	}

	/** The progress as of this pass. */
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
