package raccoonman.reterraforged.world.worldgen.hydrology.domain;

import java.util.Objects;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;

import raccoonman.reterraforged.world.worldgen.hydrology.scheduler.HydrologyWorkers;

/**
 * Best-effort LAND look-ahead for a flood. A source can queue a full two-ring request while its shared CPU leaves are busy.
 * A flood never waits for look-ahead. A refused handoff leaves the tile available for later prefetch or ordinary sampling.
 */
public final class LandSamplers implements Executor, AutoCloseable {
	static final int PENDING_TILES = 32;
	private final HydrologyWorkers.WorkGroup leaves;
	private final int priority;
	private final String name;

	/** Work that is told when the workers were stopped before any of them ran it. */
	public interface Task extends Runnable {
		void dropped();
	}

	public LandSamplers(int workers, int priority, String name) {
		if (priority < Thread.MIN_PRIORITY || priority > Thread.MAX_PRIORITY) throw new IllegalArgumentException("Invalid sampling priority");
		this.priority = priority;
		this.name = Objects.requireNonNull(name);
		this.leaves = new HydrologyWorkers.WorkGroup(workers, PENDING_TILES);
	}

	/** Never waits for a worker. A refused tile can be sampled by the flood. */
	@Override
	public void execute(Runnable task) {
		Objects.requireNonNull(task);
		Runnable dropped = task instanceof Task waiting ? waiting::dropped : null;
		if (!this.leaves.trySubmitOptional(this.priority, this.name, task, dropped)) {
			throw new RejectedExecutionException("No sampling queue slot is available");
		}
	}

	/** Stops this source's sampling and waits for its leaf bodies to leave. */
	@Override
	public void close() {
		this.leaves.cancel();
		this.leaves.awaitDrained();
	}

	/** @return whether this source's leaf bodies have ended within the wait */
	public boolean close(long nanos) {
		this.leaves.cancel();
		return this.leaves.awaitDrained(nanos);
	}
}
