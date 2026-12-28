package raccoonman.reterraforged.world.worldgen.hydrology.domain;

import java.util.Objects;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.IntSupplier;

import org.jetbrains.annotations.Nullable;

import raccoonman.reterraforged.world.worldgen.hydrology.scheduler.HydrologyWorkers;

/**
 * Best-effort LAND look-ahead for a flood. A source can queue a full two-ring request while its shared CPU leaves are busy.
 * A flood never waits for look-ahead. A refused handoff leaves the tile available for later prefetch or ordinary sampling.
 */
public final class LandSamplers implements Executor, AutoCloseable {
	static final int PENDING_TILES = 32;
	private final HydrologyWorkers.WorkGroup leaves;
	private final ConcurrentLinkedQueue<Pass> idle = new ConcurrentLinkedQueue<>();

	/** A worker returns its scratch only after a complete tile. A new context gets a new reader. */
	static final class Pass {
		final TerrainSurfaceSampler source;
		final LandColumns columns;
		final int[] x = new int[LandColumns.MOST], z = new int[LandColumns.MOST];
		final boolean[] land = new boolean[LandColumns.MOST];
		final long[] asked = new long[LandColumns.MOST / Long.SIZE];

		Pass(TerrainSurfaceSampler source) {
			this.source = source;
			this.columns = LandColumns.of(source);
		}
	}

	Pass borrow(TerrainSurfaceSampler terrain) {
		var pass = this.idle.poll();
		return pass != null && pass.source == terrain ? pass : new Pass(terrain);
	}

	void release(Pass pass) { this.idle.offer(pass); }
	private final int priority;
	private final String name;
	private final @Nullable Counters counters;
	private final int workers;
	private final @Nullable IntSupplier granted;
	/** Accepted tasks that have not ended, counted only where a grant can shrink. */
	private final AtomicInteger held = new AtomicInteger();

	/** Confined to the discovery coordinator: it submits tiles and cancels queued
	 * work (including dropped callbacks). Read after the last group has drained. */
	public static final class Counters {
		private long rejected, rejectedNanos, discarded, discardedNanos;

		public long rejected() { return this.rejected; }
		public long rejectedNanos() { return this.rejectedNanos; }
		public long discarded() { return this.discarded; }
		public long discardedNanos() { return this.discardedNanos; }

		private void discard(Task task) {
			long start = System.nanoTime();
			try {
				task.dropped();
			} finally {
				this.discarded++;
				this.discardedNanos += System.nanoTime() - start;
			}
		}
	}

	/** Work that is told when the workers were stopped before any of them ran it. */
	public interface Task extends Runnable {
		void dropped();
	}

	public LandSamplers(int workers, int priority, String name) {
		this(workers, priority, name, null);
	}

	public LandSamplers(int workers, int priority, String name, @Nullable Counters counters) {
		this(workers, priority, name, counters, null);
	}

	/**
	 * @param granted workers this group may keep busy now, asked on the submitting thread before each task; it must not block and may throw to
	 *     cancel. While it is below {@code workers}, tasks beyond it are refused. Null when the number never changes.
	 */
	public LandSamplers(int workers, int priority, String name, @Nullable Counters counters, @Nullable IntSupplier granted) {
		if (priority < Thread.MIN_PRIORITY || priority > Thread.MAX_PRIORITY) throw new IllegalArgumentException("Invalid sampling priority");
		this.priority = priority;
		this.name = Objects.requireNonNull(name);
		this.counters = counters;
		this.workers = workers;
		this.granted = granted;
		this.leaves = new HydrologyWorkers.WorkGroup(workers, PENDING_TILES);
	}

	/** Never waits for a worker. A refused tile can be sampled by the flood. */
	@Override
	public void execute(Runnable task) {
		Objects.requireNonNull(task);
		Runnable dropped = null;
		if (task instanceof Task waiting) {
			dropped = this.counters == null ? waiting::dropped : () -> this.counters.discard(waiting);
		}
		long start = this.counters == null ? 0 : System.nanoTime();
		if (!this.submit(task, dropped)) {
			if (this.counters != null) {
				this.counters.rejected++;
				this.counters.rejectedNanos += System.nanoTime() - start;
			}
			throw new RejectedExecutionException("No sampling queue slot is available");
		}
	}

	private boolean submit(Runnable task, @Nullable Runnable dropped) {
		if (this.granted == null) return this.leaves.trySubmitOptional(this.priority, this.name, task, dropped);
		int most = this.granted.getAsInt();
		if (most < this.workers && this.held.get() >= most) return false;
		this.held.incrementAndGet();
		// Tasks are dropped only by closing the group, which then accepts no more.
		boolean accepted = this.leaves.trySubmitOptional(this.priority, this.name, () -> {
			try {
				task.run();
			} finally {
				this.held.decrementAndGet();
			}
		}, dropped);
		if (!accepted) this.held.decrementAndGet();
		return accepted;
	}

	/** Stops this source's sampling and waits for its leaf bodies to leave. */
	@Override
	public void close() {
		this.leaves.cancel();
		this.leaves.awaitDrained();
		this.idle.clear();
	}

	/** @return whether this source's leaf bodies have ended within the wait */
	public boolean close(long nanos) {
		this.leaves.cancel();
		if (!this.leaves.awaitDrained(nanos)) return false;
		this.idle.clear();
		return true;
	}
}
