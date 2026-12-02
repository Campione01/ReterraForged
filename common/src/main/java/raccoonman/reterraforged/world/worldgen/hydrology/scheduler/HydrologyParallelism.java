package raccoonman.reterraforged.world.worldgen.hydrology.scheduler;

import java.util.function.BooleanSupplier;

public interface HydrologyParallelism {
	int workers();

	void forEach(int fromInclusive, int toExclusive, BooleanSupplier cancelled, RangeTask task);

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