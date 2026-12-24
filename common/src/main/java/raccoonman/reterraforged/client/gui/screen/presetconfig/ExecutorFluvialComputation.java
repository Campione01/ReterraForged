package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialComputation;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialDraft;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialProgressSnapshot;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialResult;

/**
 * Runs a blocking preparation on the preview hydrology executor (one running task, one latest slot). The job completes when the
 * blocking run itself returns or throws, not when the executor's future is cancelled, so CANCELLING lasts until the run has stopped.
 */
final class ExecutorFluvialComputation implements FluvialComputation {
	private final PreviewHydrologyExecutor executor;
	private final String quality;
	private final BlockingRun run;

	ExecutorFluvialComputation(PreviewHydrologyExecutor executor, BlockingRun run) {
		this(executor, "UNKNOWN", run);
	}

	ExecutorFluvialComputation(PreviewHydrologyExecutor executor, String quality, BlockingRun run) {
		this.executor = executor;
		this.quality = quality;
		this.run = run;
	}

	@Override
	public String quality() { return this.quality; }

	@Override
	public Job start(FluvialDraft request, Consumer<FluvialProgressSnapshot> progress) {
		CompletableFuture<FluvialResult> completion = new CompletableFuture<>();
		AtomicBoolean cancelled = new AtomicBoolean();
		AtomicBoolean claimed = new AtomicBoolean();
		CompletableFuture<Void> submitted = this.executor.submit(() -> {
			if (!claimed.compareAndSet(false, true)) {
				return null;
			}
			try {
				if (cancelled.get()) {
					throw new CancellationException("The fluvial computation was cancelled before it started");
				}
				completion.complete(this.run.run(request, cancelled::get, progress));
			} catch (Throwable failure) {
				completion.completeExceptionally(failure);
			}
			return null;
		});
		// A task the executor drops before it starts (superseded or closed) never runs: its job ends here.
		submitted.whenComplete((ignored, failure) -> {
			if (claimed.compareAndSet(false, true)) {
				completion.completeExceptionally(failure != null ? failure : new CancellationException("The fluvial computation did not start"));
			}
		});
		return new Job() {
			@Override
			public CompletableFuture<FluvialResult> completion() {
				return completion;
			}

			@Override
			public void cancel() {
				cancelled.set(true);
			}
		};
	}

	interface BlockingRun {
		/** Computes the result; checks {@code cancelled} often and throws CancellationException when it is set. */
		FluvialResult run(FluvialDraft request, BooleanSupplier cancelled, Consumer<FluvialProgressSnapshot> progress) throws Exception;
	}
}
