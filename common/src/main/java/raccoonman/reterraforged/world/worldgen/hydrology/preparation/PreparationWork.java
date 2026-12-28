package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

import org.jetbrains.annotations.Nullable;

/** Caller-owned controls. Nonblocking probes may come from workers; only a quiescent coordinator may await admission. */
public interface PreparationWork {
	/**
	 * Whether neither a chunk nor a player waits for the landmass and nobody has asked for it by hand. Such work begins only with room for what
	 * it is expected to need ({@link MemoryNeed#forecast}).
	 */
	default boolean background() { return false; }

	/**
	 * Who waits for this work now. Work somebody waits for gives its place up early instead of waiting for memory in it, and it may ask
	 * for the one explicit collection of a running game when nothing but garbage can still keep a step from fitting.
	 */
	default MemoryWaiter waiter() { return MemoryWaiter.NOBODY; }

	/** Solve ordinal for this island, including retries in later flights. */
	default int attemptNumber() { return 1; }

	/** Memory waits already spent parked in this flight. */
	default long parkedNanos() { return 0L; }

	/** Monotonic clock excluding scheduler suspension, for refused work. */
	default long activeNanos() { return System.nanoTime(); }

	boolean cancelled();
	/** Zero means yield for a probe; an awaiting call returns a positive live worker allowance or throws on cancellation. */
	int checkpoint(boolean await);
	int threadPriority();

	/** Optional preview-only handoff of the final routing array. The receiver may retain it read-only. */
	default @Nullable Consumer<float[]> previewFlow() { return null; }

	/** The live store can take over the solve's reservation after the last cancellation check. */
	default @Nullable CommitGrant commitGrant() { return null; }

	/** The editor tracks native bands and publication batches. Runtime telemetry keeps its existing stages. */
	default boolean reportNativeProgress() { return false; }

	static PreparationWork fixed(int workers, int priority, BooleanSupplier cancelled) {
		if (workers < 1 || priority < Thread.MIN_PRIORITY || priority > Thread.MAX_PRIORITY) {
			throw new IllegalArgumentException("Invalid preparation workers or priority");
		}
		Objects.requireNonNull(cancelled);
		return new PreparationWork() {
			@Override public boolean cancelled() { return Thread.currentThread().isInterrupted() || cancelled.getAsBoolean(); }
			@Override public int checkpoint(boolean await) {
				if (this.cancelled()) throw new CancellationException("Fluvial preparation cancelled");
				return workers;
			}
			@Override public int threadPriority() { return priority; }
		};
	}
}
