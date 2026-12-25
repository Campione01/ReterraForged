package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;

/** Caller-owned controls. Nonblocking probes may come from workers; only a quiescent coordinator may await admission. */
public interface PreparationWork {
	boolean cancelled();
	/** Zero means yield for a probe; an awaiting call returns a positive live worker allowance or throws on cancellation. */
	int checkpoint(boolean await);
	int threadPriority();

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
