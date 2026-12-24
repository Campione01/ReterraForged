package raccoonman.reterraforged.world.worldgen.hydrology.scheduler;

import java.util.function.BooleanSupplier;

public interface HydrologyParallelism {
	int workers();

	void forEach(int fromInclusive, int toExclusive, BooleanSupplier cancelled, RangeTask task);

	/**
	 * Hands one independent leaf to a worker without waiting for it. False means that it will never run: no worker is free, the
	 * caller is a worker itself, or this has no workers. The leaf must not wait for other leaves and keeps its own failure.
	 */
	default boolean tryStart(Runnable leaf) {
		return false;
	}

	/**
	 * Polled by a leaf of tryStart between short steps, on its worker. False asks it to leave its work unfinished: the
	 * computation is paused or may use fewer workers now, and the owner does that work itself later.
	 */
	default boolean mayGoOn() {
		return true;
	}

	/**
	 * Called by the owner of such leaves between two steps of its own, holding no lock. Waits as long as the computation is
	 * paused, after every running leaf has left. Throws CancellationException if it is cancelled during the pause.
	 */
	default void pausePoint() {
	}

	static HydrologyParallelism direct() {
		return Direct.INSTANCE;
	}

	@FunctionalInterface
	interface RangeTask {
		void run(int fromInclusive, int toExclusive);
	}

	enum Direct implements HydrologyParallelism {
		INSTANCE;

		@Override
		public int workers() {
			return 1;
		}

		@Override
		public void forEach(int fromInclusive, int toExclusive, BooleanSupplier cancelled, RangeTask task) {
			if (fromInclusive < 0 || toExclusive < fromInclusive || cancelled == null || task == null) {
				throw new IllegalArgumentException("Invalid direct hydrology range");
			}
			if (cancelled.getAsBoolean()) {
				throw new java.util.concurrent.CancellationException("Hydrology computation was cancelled");
			}
			if (fromInclusive < toExclusive) task.run(fromInclusive, toExclusive);
		}
	}
}