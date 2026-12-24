package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.Supplier;

import raccoonman.reterraforged.world.worldgen.hydrology.scheduler.HydrologyParallelism;
import raccoonman.reterraforged.world.worldgen.hydrology.scheduler.HydrologyScheduler;

final class PreviewHydrologyExecutor implements AutoCloseable {
	private final HydrologyScheduler scheduler = HydrologyScheduler.preview();
	private Pending<?> active;
	private Pending<?> latest;
	private boolean closed;

	HydrologyParallelism parallelism() {
		return this.scheduler;
	}

	synchronized <T> CompletableFuture<T> submit(Supplier<T> task) {
		if (this.closed) {
			return CompletableFuture.failedFuture(new CancellationException("Preview hydrology executor is closed"));
		}
		Pending<T> pending = new Pending<>(task);
		if (this.active == null) {
			start(pending);
		} else {
			if (this.latest != null) {
				this.latest.cancel("Preview hydrology request was superseded");
			}
			this.latest = pending;
		}
		return pending.result;
	}

	@Override
	public synchronized void close() {
		if (this.closed) return;
		this.closed = true;
		if (this.latest != null) {
			this.latest.cancel("Preview hydrology executor was closed");
			this.latest = null;
		}
		if (this.active != null) {
			this.active.cancel("Preview hydrology executor was closed");
		}
		this.scheduler.close();
	}

	private <T> void start(Pending<T> pending) {
		this.active = pending;
		try {
			this.scheduler.execute(() -> run(pending));
		} catch (RejectedExecutionException rejected) {
			pending.result.completeExceptionally(new CancellationException("Preview hydrology scheduler rejected a request"));
			finish(pending);
		} catch (OutOfMemoryError exhausted) {
			// Creating a worker can fail before the task gets a chance to complete its job.
			pending.result.completeExceptionally(exhausted);
			finish(pending);
		}
	}

	private <T> void run(Pending<T> pending) {
		try {
			if (!pending.result.isDone()) {
				pending.result.complete(pending.task.get());
			}
		} catch (Throwable failure) {
			pending.result.completeExceptionally(failure);
		} finally {
			finish(pending);
		}
	}

	private synchronized void finish(Pending<?> pending) {
		if (this.active != pending) return;
		this.active = null;
		if (!this.closed && this.latest != null) {
			Pending<?> next = this.latest;
			this.latest = null;
			startUnchecked(next);
		}
	}

	@SuppressWarnings({ "rawtypes", "unchecked" })
	private void startUnchecked(Pending<?> pending) {
		start((Pending) pending);
	}

	private static final class Pending<T> {
		private final Supplier<T> task;
		private final CompletableFuture<T> result = new CompletableFuture<>();

		private Pending(Supplier<T> task) {
			if (task == null) throw new IllegalArgumentException("Preview hydrology task must not be null");
			this.task = task;
		}

		private void cancel(String reason) {
			this.result.completeExceptionally(new CancellationException(reason));
		}
	}
}
