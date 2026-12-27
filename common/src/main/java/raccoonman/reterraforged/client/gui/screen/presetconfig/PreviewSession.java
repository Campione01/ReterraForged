package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutionException;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.Function;

public final class PreviewSession implements AutoCloseable {
	private long generation;
	private CompletableFuture<?> active;
	private boolean closed;

	public synchronized long begin() {
		if (this.closed) {
			throw new IllegalStateException("Preview session is closed");
		}
		this.generation++;
		if (this.active != null) {
			this.active.cancel(true);
		}
		this.active = null;
		return this.generation;
	}

	// Cancelling a future does not stop the tasks it waits for: tasks of a generation that is no longer current are
	// dropped here before they start, so a superseded preview stops generating after the batches already running.
	public Executor executor(long generation, Executor delegate) {
		return (task) -> {
			if (this.isCurrent(generation)) {
				delegate.execute(() -> {
					if (this.isCurrent(generation)) {
						task.run();
					}
				});
			}
		};
	}

	// Work on a frame that still needs the context the frame came from: tracked in place of the frame, it keeps the context open until
	// it is done, and a cancel reaches the frame through it.
	public <F, T> CompletableFuture<T> then(long generation, CompletableFuture<F> frame, Executor delegate, Function<F, T> work) {
		return this.then(generation, frame, CompletableFuture.completedFuture(null), delegate, (made, nothing) -> work.apply(made));
	}

	// The same with something else that the work needs. It serves more than this frame, so a cancel does not reach it.
	public <F, U, T> CompletableFuture<T> then(long generation, CompletableFuture<F> frame, CompletableFuture<U> other, Executor delegate, BiFunction<F, U, T> work) {
		CompletableFuture<T> made = frame.thenCombineAsync(other, work, this.executor(generation, delegate));
		made.whenComplete((value, error) -> {
			if (made.isCancelled()) {
				frame.cancel(true);
			}
		});
		return made;
	}

	public <T> CompletableFuture<T> track(long generation, CompletableFuture<T> future) {
		return this.track(generation, future, () -> {});
	}

	// The release runs once, when the future completes, fails or is cancelled by a newer generation or by close.
	public <T> CompletableFuture<T> track(long generation, CompletableFuture<T> future, Runnable release) {
		future.whenComplete((value, error) -> release.run());
		synchronized (this) {
			if (this.closed || generation != this.generation) {
				future.cancel(true);
				return future;
			}
			this.active = future;
			return future;
		}
	}

	public synchronized boolean isCurrent(long generation) {
		return !this.closed && generation == this.generation;
	}

	void reportFailure(long generation, Throwable error, Executor client, Consumer<Throwable> report) {
		Throwable cause = error;
		while ((cause instanceof CompletionException || cause instanceof ExecutionException) && cause.getCause() != null) cause = cause.getCause();
		if (cause instanceof CancellationException || !this.isCurrent(generation)) return;
		client.execute(() -> {
			if (this.isCurrent(generation)) report.accept(error);
		});
	}

	@Override
	public synchronized void close() {
		this.closed = true;
		this.generation++;
		if (this.active != null) {
			this.active.cancel(true);
			this.active = null;
		}
	}
}
