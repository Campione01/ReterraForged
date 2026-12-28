package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

import net.minecraft.core.BlockPos;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.LandmassLog;

/** One preparation call, including any internal geometry retry. Only terminal refusals format a line. */
final class RefusalLog {
	private final LongSupplier active;
	private final long started;
	private long waiting, activeWaiting;

	RefusalLog(LongSupplier active) {
		this.active = active;
		this.started = active.getAsLong();
	}

	interface Wait extends AutoCloseable {
		@Override void close();
	}

	/** A drained coordinator can be suspended during recovery. Subtract that interval only once. */
	Wait waiting() {
		long from = System.nanoTime(), running = this.active.getAsLong();
		LandmassLog.memoryWait(true);
		return () -> {
			LandmassLog.memoryWait(false);
			this.activeWaiting += this.active.getAsLong() - running;
			this.waiting += System.nanoTime() - from;
		};
	}

	String solve(LandmassPreparation.Plan plan, PreparationWork work, long reserved) {
		var island = plan.descriptor();
		long discarded = Math.max(0L, this.active.getAsLong() - this.started - this.activeWaiting);
		return fields(island.id().value(), island.canonicalAnchorX(), island.canonicalAnchorZ(), work.attemptNumber(),
			reserved, this.waiting + work.parkedNanos(), discarded);
	}

	static String forecast(LandmassPreparation.Plan plan, long reserved) {
		var island = plan.descriptor();
		return fields(island.id().value(), island.canonicalAnchorX(), island.canonicalAnchorZ(), 0, reserved, 0L, 0L);
	}

	static String discovery(BlockPos point, long reserved) {
		return fields("unresolved", point.getX(), point.getZ(), 0, reserved, 0L, 0L);
	}

	private static String fields(String id, int x, int z, int attempt, long reserved, long waited, long discarded) {
		return String.format(Locale.ROOT, " landmassId=%s x=%d z=%d attempt=%d reservedByOthersBytes=%d waitedMillis=%d discardedSeconds=%.3f",
			id, x, z, attempt, reserved, TimeUnit.NANOSECONDS.toMillis(waited), discarded / 1_000_000_000.0);
	}
}
