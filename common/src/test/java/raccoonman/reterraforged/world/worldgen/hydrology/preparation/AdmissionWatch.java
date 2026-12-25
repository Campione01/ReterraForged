package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.BooleanSupplier;

import raccoonman.reterraforged.world.worldgen.hydrology.domain.CanonicalLandmassResolver;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.GeodesicLandRegions;

/** A test admission collector on a hand-driven clock that records every collection taken while a named lock is held. */
public final class AdmissionWatch {
	private final AtomicLong clock = new AtomicLong(1_000_000_000L);
	private final List<String> violations = new ArrayList<>();
	private final List<Named> watched = new ArrayList<>();
	private final AdmissionCollector collector = new AdmissionCollector(this.clock::get, this::collected);

	private record Named(String name, BooleanSupplier held) {}

	public AdmissionCollector collector() { return this.collector; }
	public long collections() { return this.collector.collections(); }
	public void advance(long nanos) { this.clock.addAndGet(nanos); }
	public synchronized List<String> violations() { return List.copyOf(this.violations); }

	public AdmissionWatch monitor(String name, Object monitor) {
		this.watched.add(new Named(name, () -> Thread.holdsLock(monitor)));
		return this;
	}

	public AdmissionWatch buildLock(CanonicalLandmassResolver.SharedCache topology) {
		ReentrantLock lock = (ReentrantLock) field(field(topology, CanonicalLandmassResolver.SharedCache.class, "regions"),
			GeodesicLandRegions.class, "buildLock");
		this.watched.add(new Named("region build lock", lock::isHeldByCurrentThread));
		return this;
	}

	public static Object field(Object owner, Class<?> type, String name) {
		try {
			Field field = type.getDeclaredField(name);
			field.setAccessible(true);
			return field.get(owner);
		} catch (ReflectiveOperationException missing) {
			throw new AssertionError("No field " + name + " on " + type.getName(), missing);
		}
	}

	private synchronized void collected() {
		for (Named lock : this.watched) if (lock.held().getAsBoolean()) this.violations.add(lock.name());
	}
}
