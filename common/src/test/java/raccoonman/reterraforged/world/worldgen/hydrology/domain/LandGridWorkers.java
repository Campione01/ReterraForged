package raccoonman.reterraforged.world.worldgen.hydrology.domain;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/** For tests of what the sampling workers do ahead of a flood: in a new JVM {@link LandGrid} hands it to a quarter of them for some seconds. */
public final class LandGridWorkers {
	private LandGridWorkers() {}

	/** From now on all workers of this JVM look ahead. That decides who samples a tile, never a bit. */
	public static void all() {
		try {
			var passes = LandGrid.class.getDeclaredField("passNanos");
			passes.setAccessible(true);
			((AtomicLong) passes.get(null)).accumulateAndGet(TimeUnit.HOURS.toNanos(1), Math::max);
		} catch (ReflectiveOperationException changed) {
			throw new AssertionError(changed);
		}
	}
}
