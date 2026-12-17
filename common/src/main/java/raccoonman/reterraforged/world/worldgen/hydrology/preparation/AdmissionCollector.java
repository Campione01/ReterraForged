package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;

/**
 * The one explicit collection a memory refusal on the preparation path may ask for. Free heap counts garbage nobody has
 * collected yet, and nothing guarantees a natural collection while a lookup or a resumable computation waits, so every
 * memory preflight (geometry, sampling, growth, compute) handles a refusal the same way: {@link #reread}, then the typed
 * refusal when the fresh figure is still short. The collection runs at most once per {@link #INTERVAL_NANOS} for the whole
 * process, plus one early collection inside the interval, no sooner than {@link #FLOOR_NANOS} after the last one, for a
 * request the free heap read right after the last collection would have covered: that request is short of garbage, not of
 * live data. A large release ({@link #noteRelease}: a computation or flood that ended) makes the reading taken at the last
 * collection stale, so the next refusal after one may also collect once, no sooner than the floor. Any other refusal inside the
 * interval normally only reads free heap again. Only a mandatory ordinary-frame graph allocation in the editor's full solve
 * may request one final collection inside the floor. Gameplay and optional buffers retain the shared limits.
 * Callers ask only after leaving the canonical source's monitor, the
 * overlay's locate lock and the region build lock: a collection never runs while another thread waits on one of them.
 */
public final class AdmissionCollector {
	public static final long INTERVAL_NANOS = TimeUnit.SECONDS.toNanos(30);
	public static final long FLOOR_NANOS = TimeUnit.SECONDS.toNanos(5);
	/** A release at least this large lets the next refusal collect once inside the interval (the floor still applies). */
	public static final long LARGE_RELEASE_BYTES = 64L << 20;
	private static final AdmissionCollector SHARED = new AdmissionCollector(System::nanoTime, System::gc);
	private final LongSupplier clock;
	private final Runnable collection;
	private boolean collected, earlyTaken, releaseNoted;
	private long intervalStart, lastCollection, afterCollection, collections;

	/** Tests supply their own clock and collection; production uses {@link #shared()}. */
	public AdmissionCollector(LongSupplier nanoClock, Runnable collection) {
		this.clock = Objects.requireNonNull(nanoClock);
		this.collection = Objects.requireNonNull(collection);
	}

	public static AdmissionCollector shared() { return SHARED; }

	/** Only the scheduled solve coordinator can give up its slot at a drained graph boundary. */
	public interface GraphCoordinator {
		void awaitCollection(Runnable wait);
	}

	/**
	 * A wide solve can retire one epoch's flow and request the next inside the collection floor.
	 * Defer its single reread until an already eligible early collection can run. Never wait
	 * under the collector lock, extend the deadline after a competing collection, or grant bytes.
	 * Native graph admission is synchronous between row batches. SharedRowBatches drains
	 * its leaves before returning. A leaf or an unscheduled caller only polls cancellation.
	 */
	void awaitCoveredFloor(long requiredBytes, BooleanSupplier cancelled) {
		long last;
		synchronized (this) {
			if (!this.collected || !eligibleForEarlyCollection(requiredBytes)) return;
			last = this.lastCollection;
		}
		if (Thread.currentThread() instanceof GraphCoordinator coordinator && this.clock.getAsLong() - last < FLOOR_NANOS) {
			coordinator.awaitCollection(() -> waitUntilFloor(last, cancelled));
			LatticeSampler.checkCancelled(cancelled);
		} else {
			waitUntilFloor(last, cancelled);
		}
	}

	private void waitUntilFloor(long last, BooleanSupplier cancelled) {
		long remaining;
		while ((remaining = FLOOR_NANOS - (this.clock.getAsLong() - last)) > 0L) {
			LatticeSampler.checkCancelled(cancelled);
			LockSupport.parkNanos(Math.min(remaining, TimeUnit.MILLISECONDS.toNanos(25)));
		}
		LatticeSampler.checkCancelled(cancelled);
	}

	/** Under the collector lock. A large release grants eligibility independently of prior coverage. */
	private boolean eligibleForEarlyCollection(long requiredBytes) {
		return this.releaseNoted || !this.earlyTaken && this.afterCollection >= requiredBytes;
	}

	/**
	 * After a memory refusal of {@code requiredBytes}: the shared collection when one is due, then a fresh reading of free heap.
	 * Concurrent refusals share one collection: a caller that arrives while it runs waits for it, then only reads again.
	 */
	public long reread(LongSupplier freeHeap, long requiredBytes) {
		return measure(freeHeap, requiredBytes, false).available();
	}

	record Reading(long available, boolean collectionRequested) {}

	/** A final projection still has to pass both reservation checks with the new reading. */
	Reading measure(LongSupplier freeHeap, long requiredBytes, boolean finalGraphProjection) {
		synchronized (this) {
			long now = this.clock.getAsLong();
			boolean regular = !this.collected || now - this.intervalStart >= INTERVAL_NANOS;
			boolean released = this.releaseNoted;
			boolean early = !regular && now - this.lastCollection >= FLOOR_NANOS && eligibleForEarlyCollection(requiredBytes);
			if (regular || early || finalGraphProjection) {
				if (regular) this.intervalStart = now;
				// A collection after a release does not use up the interval's covered early collection.
				this.earlyTaken = !regular && (this.earlyTaken || early && !released);
				this.releaseNoted = false;
				this.collected = true;
				this.lastCollection = now;
				this.collections++;
				this.collection.run();
				this.afterCollection = Math.max(0L, freeHeap.getAsLong());
				return new Reading(this.afterCollection, true);
			}
		}
		return new Reading(Math.max(0L, freeHeap.getAsLong()), false);
	}

	public synchronized long collections() { return this.collections; }

	/**
	 * Review A delta: a finished computation or flood (success, failure or cancel) reports what it held. After a large release the
	 * reading taken at the last collection no longer describes the live data, so the next refusal may collect once more.
	 */
	public void noteRelease(long bytes) {
		if (bytes < LARGE_RELEASE_BYTES) return;
		synchronized (this) { this.releaseNoted = true; }
	}

	public static long freeHeap() {
		Runtime vm = Runtime.getRuntime();
		return vm.maxMemory() - (vm.totalMemory() - vm.freeMemory());
	}
}
