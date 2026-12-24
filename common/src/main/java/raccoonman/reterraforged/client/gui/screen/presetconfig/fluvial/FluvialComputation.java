package raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial;

import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

/** The REALISTIC computation as the editor drives it; the preparation service is adapted to this. */
public interface FluvialComputation {
	/** Diagnostic label from the frozen preset, independent of later edits. */
	default String quality() { return "UNKNOWN"; }

	/** Starts one run for the frozen draft. Progress may be reported from any thread. */
	Job start(FluvialDraft request, Consumer<FluvialProgressSnapshot> progress);

	interface Job {
		/**
		 * Completes once the run has stopped and holds no memory: with the result, a failure, or a CancellationException. A
		 * cancelled run must not complete before it has really stopped.
		 */
		CompletableFuture<FluvialResult> completion();

		/** Asks the run to stop; {@link #completion()} follows when it has. */
		void cancel();
	}
}
