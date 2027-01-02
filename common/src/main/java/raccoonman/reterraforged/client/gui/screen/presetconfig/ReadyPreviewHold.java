package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * Holds back the RTF tile batches of the frames one view change asks for until the READY drafts of those frames are computed, so that
 * the drafts, the view's first image, have the client's threads to themselves; the batches then go to their pool in the order they came.
 * A draft that fails counts as computed, and the hold lets go after {@link #LIMIT_MILLIS} in any case, so no tile waits longer.
 */
final class ReadyPreviewHold {
	/** The longest the tiles wait for the drafts: the time the first image of a view is meant to take. */
	static final long LIMIT_MILLIS = 1000L;
	private final List<Runnable> held = new ArrayList<>();
	private CompletableFuture<Void> previous;
	private int pending;
	private boolean sealed, released;

	/** Runs one view change with a hold of its own, and seals the hold when the change has asked for its frames. */
	static void around(Consumer<ReadyPreviewHold> change) {
		var hold = new ReadyPreviewHold();
		try {
			change.accept(hold);
		} finally {
			hold.seal();
		}
	}

	/** Where a frame sends its tile batches: to {@code pool}, once the hold lets go. */
	Executor executor(Executor pool) {
		return task -> {
			synchronized (this) {
				if (!this.released) {
					this.held.add(() -> pool.execute(task));
					return;
				}
			}
			pool.execute(task);
		};
	}

	/** The hold waits for this draft too. */
	void await(CompletableFuture<?> draft) {
		synchronized (this) {
			this.pending++;
		}
		draft.whenComplete((value, error) -> this.computed());
	}

	// The focused pane requests its frame first. Both drafts and terrain tiles can run together, but only
	// one source at a time asks for the native tiles of its exact pass. No worker waits on the other pane.
	<T> CompletableFuture<T> beforeExact(CompletableFuture<T> climate) {
		return this.previous == null ? climate : climate.thenCombine(this.previous, (tile, done) -> tile);
	}

	void afterExact(ReadyPreviewJob job) {
		this.previous = job.finished();
	}

	/** The view change has asked for all its frames: the hold lets go when their drafts are computed, or after the limit. */
	void seal() {
		this.seal(CompletableFuture.delayedExecutor(LIMIT_MILLIS, TimeUnit.MILLISECONDS));
	}

	void seal(Executor limit) {
		boolean now;
		synchronized (this) {
			this.sealed = true;
			now = this.pending == 0;
		}
		if (now) this.release();
		else limit.execute(this::release);
	}

	private void computed() {
		boolean now;
		synchronized (this) {
			now = --this.pending == 0 && this.sealed;
		}
		if (now) this.release();
	}

	private void release() {
		List<Runnable> batches;
		synchronized (this) {
			if (this.released) return;
			this.released = true;
			batches = List.copyOf(this.held);
			this.held.clear();
		}
		batches.forEach(Runnable::run);
	}
}
