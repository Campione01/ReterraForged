package raccoonman.reterraforged.client.gui.screen.presetconfig;

/**
 * Frame requests of one preview while the player drags it, zooms it or edits the settings it shows: at most one frame computes and
 * one waits, the waiting one always for the latest view. A request waits until the changes have paused for {@link #DEBOUNCE_MILLIS},
 * or at most {@link #MAX_WAIT_MILLIS} during a long drag, so the final view is computed once; releasing a dragged view submits it at
 * once, even over a frame still computing.
 */
final class ViewportRequests {
	static final long DEBOUNCE_MILLIS = 150L;
	static final long MAX_WAIT_MILLIS = 500L;

	private boolean pending;
	private boolean urgent;
	private boolean inFlight;
	private long firstPending;
	private long lastChange;

	/** The view moved or zoomed, or a setting it shows was edited. */
	void changed(long now) {
		if (!this.pending) {
			this.firstPending = now;
		}
		this.pending = true;
		this.lastChange = now;
	}

	/** The drag ended; the final view is submitted on the next poll. */
	void released(long now) {
		this.changed(now);
		this.urgent = true;
	}

	/** Whether to submit a frame for the current view now; a true answer counts as submitted. */
	boolean poll(long now) {
		if (!this.pending) {
			return false;
		}
		if (!this.urgent) {
			if (this.inFlight) {
				return false;
			}
			if (now - this.lastChange < DEBOUNCE_MILLIS && now - this.firstPending < MAX_WAIT_MILLIS) {
				return false;
			}
		}
		this.pending = false;
		this.urgent = false;
		this.inFlight = true;
		return true;
	}

	/** The submitted frame was shown, failed, or needed no work. */
	void finished() {
		this.inFlight = false;
	}

	/** Another path asked for a frame of the current view at once: it covers any waiting view and computes until it is finished. */
	void submitted() {
		this.pending = false;
		this.urgent = false;
		this.inFlight = true;
	}

	/** The previews were rebuilt by another path, which covers any waiting view. */
	void reset() {
		this.pending = false;
		this.urgent = false;
		this.inFlight = false;
	}

	boolean waiting() {
		return this.pending;
	}
}
