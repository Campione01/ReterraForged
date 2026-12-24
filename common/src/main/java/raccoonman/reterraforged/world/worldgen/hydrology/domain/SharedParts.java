package raccoonman.reterraforged.world.worldgen.hydrology.domain;

import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReferenceArray;
import java.util.function.IntFunction;

import org.jetbrains.annotations.Nullable;

import raccoonman.reterraforged.world.worldgen.hydrology.scheduler.HydrologyWorkers;

/**
 * A pure evaluation cut into numbered parts, done by the calling thread and by whichever pool workers come along. The values, and the failure
 * the caller sees, are those of a plain loop over the parts. The caller never waits for a worker: a part a worker has begun and not finished
 * when nothing else is left is evaluated again by the caller. A helper is one part: the pool's threads also serve other work, which gets its
 * turn after each of them.
 */
final class SharedParts<T> {
	/** Helpers in the pool's hands at a time: one running and one waiting for each of its threads. */
	private static final int MOST_HELPERS = 2 * HydrologyWorkers.capacity();

	private final AtomicReferenceArray<T> values;
	private final AtomicInteger next = new AtomicInteger();
	private final AtomicInteger helpers = new AtomicInteger();

	private SharedParts(int parts) { this.values = new AtomicReferenceArray<>(parts); }

	/**
	 * @param pool takes work without blocking ({@link LandSamplers}), or null for none
	 * @param own evaluates a part on the calling thread; it may use confined samplers, check cancellation and throw; never null
	 * @param helper evaluates a part on any thread to the same value; a part it fails on is left to the caller
	 */
	static <T> SharedParts<T> evaluate(@Nullable Executor pool, int parts, IntFunction<T> own, IntFunction<T> helper) {
		var shared = new SharedParts<T>(parts);
		try {
			while (true) {
				if (pool != null) shared.offer(pool, helper);
				int part = shared.next.getAndIncrement();
				if (part >= parts) break;
				try {
					shared.values.set(part, own.apply(part));
				} catch (RuntimeException | Error failure) {
					// A plain loop would have met the earlier parts first.
					shared.finish(part, own);
					throw failure;
				}
			}
			shared.finish(parts, own);
			return shared;
		} finally {
			shared.next.set(parts);
		}
	}

	int count() { return this.values.length(); }
	T get(int part) { return this.values.get(part); }

	private void finish(int end, IntFunction<T> own) {
		for (int part = 0; part < end; part++) if (this.values.get(part) == null) this.values.set(part, own.apply(part));
	}

	private void offer(Executor pool, IntFunction<T> helper) {
		int others = this.values.length() - 1 - this.next.get();
		for (int more = Math.min(others, MOST_HELPERS) - this.helpers.get(); more > 0; more--) {
			this.helpers.incrementAndGet();
			try {
				pool.execute(new Helper<>(this, helper));
			} catch (RejectedExecutionException full) {
				// The caller does its next part and then asks again.
				this.helpers.decrementAndGet();
				return;
			}
		}
	}

	private record Helper<T>(SharedParts<T> shared, IntFunction<T> evaluate) implements LandSamplers.Task {
		@Override public void dropped() {}

		@Override
		public void run() {
			try {
				if (Thread.currentThread().isInterrupted()) return;
				int part = this.shared.next.getAndIncrement();
				if (part < this.shared.values.length()) this.shared.values.set(part, this.evaluate.apply(part));
			} catch (RuntimeException failed) {
				// The caller finds the part without a value, evaluates it and meets the failure itself.
			} finally {
				this.shared.helpers.decrementAndGet();
			}
		}
	}
}
