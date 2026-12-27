package raccoonman.reterraforged.world.worldgen.hydrology.runtime;

import java.util.Comparator;
import java.util.concurrent.PriorityBlockingQueue;
import java.util.concurrent.atomic.AtomicLong;

/**
 * What waits for one of the overlay's background locate threads: the ground around a player and on their way first, all else in the order it was asked for.
 * Takes only {@link Task}s, and no more of them than its bound.
 */
final class LocatorQueue extends PriorityBlockingQueue<Runnable> {
	private static final long serialVersionUID = 1L;
	private static final AtomicLong ORDER = new AtomicLong();
	private static final Comparator<Runnable> FIRST = Comparator.<Runnable, Boolean>comparing(task -> !((Task) task).nearPlayer).thenComparingLong(task -> ((Task) task).order);

	private final int bound;

	LocatorQueue(int bound) {
		super(16, FIRST);
		this.bound = bound;
	}

	/** False when the queue is full, as the executor expects it. */
	@Override
	public synchronized boolean offer(Runnable task) {
		return this.size() < this.bound && super.offer(task);
	}

	/** Its place among its equals is that of its making. */
	abstract static class Task implements Runnable {
		private final boolean nearPlayer;
		private final long order = ORDER.getAndIncrement();

		Task(boolean nearPlayer) { this.nearPlayer = nearPlayer; }

		static Task of(boolean nearPlayer, Runnable work) {
			return new Task(nearPlayer) {
				@Override public void run() { work.run(); }
			};
		}
	}
}
