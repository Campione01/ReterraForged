package raccoonman.reterraforged.world.worldgen.hydrology.scheduler;

import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.IntConsumer;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.LiveSolveControl;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RowParallel;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SolveControl;

/** Routes RTF's row and task batches through the same bounded leaves as sampling and storage. */
public final class SharedRowBatches implements RowParallel.BatchExecutor {
	private static final int BAND_ROWS = 8;
	private static final long COORDINATOR_WAIT_MILLIS = 5L;

	private final int threads;
	private final int priority;
	private final SolveControl control;
	private final LiveSolveControl live;
	private final HydrologyWorkers.WorkGroup workers;
	private boolean closed;

	/** The inherited control also governs rank batches constructed without a control argument. */
	public static ThreadFactory factory(SolveControl inheritedControl, ThreadFactory fallback) {
		return new RowParallel.BatchFactory() {
			@Override
			public RowParallel.BatchExecutor batches(int threads, SolveControl control) {
				return new SharedRowBatches(threads, control == null ? inheritedControl : control);
			}

			@Override
			public Thread newThread(Runnable task) {
				if (fallback != null) return fallback.newThread(task);
				return Thread.ofPlatform().daemon().name("fluvial-worker").unstarted(task);
			}
		};
	}

	public SharedRowBatches(int threads, SolveControl control) {
		if (control != null && threads < 1) throw new IllegalArgumentException("Worker count must be positive");
		this.threads = threads;
		this.control = control;
		this.live = control instanceof LiveSolveControl c ? c : null;
		this.priority = Thread.currentThread().getPriority();
		this.workers = new HydrologyWorkers.WorkGroup(this.live == null ? Math.max(1, threads) : HydrologyWorkers.capacity());
	}

	@Override
	public void forRows(int rows, RowParallel.RowTask task) {
		Objects.requireNonNull(task);
		if (this.control != null) {
			if (rows < 0) throw new IllegalArgumentException("Row count must not be negative");
			this.runTasks(Math.ceilDiv(rows, BAND_ROWS), band -> {
				int from = band * BAND_ROWS;
				task.run(from, from + Math.min(BAND_ROWS, rows - from));
			});
		} else if (this.threads <= 1) {
			this.runTasks(1, ignored -> task.run(0, rows));
		} else {
			if (rows < 0) throw new IllegalArgumentException("Row count must not be negative");
			int bands = (int) Math.min(rows, (long) this.threads * 4);
			this.runTasks(bands, band -> {
				int from = (int) ((long) rows * band / bands);
				int to = (int) ((long) rows * (band + 1) / bands);
				task.run(from, to);
			});
		}
	}

	/** Runs tasks 0..count-1, handed out dynamically; each task must only write its own outputs. */
	@Override
	public void forTasks(int count, IntConsumer task) {
		if (count < 0 && this.control != null) throw new IllegalArgumentException("Task count must not be negative");
		this.runTasks(Math.max(0, count), Objects.requireNonNull(task));
	}

	@Override
	public void forLanes(int lanes, int count, RowParallel.LaneTask task) {
		if (lanes < 1) throw new IllegalArgumentException("Lane count must be positive");
		if (count < 0 && this.control != null) throw new IllegalArgumentException("Task count must not be negative");
		this.runTasks(Math.max(0, count), lanes, Objects.requireNonNull(task));
	}

	private void runTasks(int count, IntConsumer task) {
		this.runTasks(count, Integer.MAX_VALUE, (lane, index) -> task.accept(index));
	}

	private void runTasks(int count, int lanes, RowParallel.LaneTask task) {
		if (this.closed) throw new IllegalStateException("Row parallelism is closed");
		if (HydrologyWorkers.isWorker()) {
			// The enclosing body already owns a leaf slot. It must finish even if its allowance shrinks or pauses.
			// Only a live control can be called here. The enclosing coordinator owns ordinary SolveControl callbacks.
			for (int index = 0; index < count; index++) {
				this.checkInterrupted();
				if (this.live != null) this.checkpoint(false);
				task.run(0, index);
				HydrologyWorkers.chargeCpu();
			}
			return;
		}
		var batch = new Batch(count, task);
		try {
			for (int outstanding = this.workers.outstanding(); batch.hasUnclaimed() || outstanding > 0;
				 outstanding = this.workers.outstanding()) {
				this.checkFailure();
				int allowance = Math.min(Math.min(count, lanes), this.checkpoint(false));
				if (allowance == 0) {
					this.workers.discardQueued();
					outstanding = this.workers.outstanding();
					if (outstanding == 0) {
						if (batch.hasUnclaimed()) this.checkpoint(true);
						continue;
					}
				} else if (outstanding < allowance && batch.hasUnclaimed()
					&& this.workers.tryExecute(this.workerPriority(), batch::runLane)) {
					continue;
				}
				this.workers.awaitChange(outstanding, COORDINATOR_WAIT_MILLIS);
			}
			this.checkFailure();
		} catch (InterruptedException interrupted) {
			Thread.currentThread().interrupt();
			var failure = new CancellationException("Hydrology parallel work was interrupted");
			failure.initCause(interrupted);
			this.close();
			throw failure;
		} catch (RuntimeException | Error failure) {
			this.close();
			throw failure;
		}
	}

	private void checkFailure() {
		Throwable failure = this.workers.failure();
		if (failure instanceof RuntimeException runtime) throw runtime;
		if (failure instanceof Error error) throw error;
		if (failure != null) throw new IllegalStateException(failure);
	}

	private void checkInterrupted() {
		if (Thread.currentThread().isInterrupted()) throw new CancellationException("Hydrology parallel work was interrupted");
	}

	private int checkpoint(boolean await) {
		this.checkInterrupted();
		if (this.live == null) {
			if (this.control != null) this.control.check();
			return Math.clamp(this.threads, 1, HydrologyWorkers.capacity());
		}
		int allowance = this.live.checkpoint(await);
		if (allowance < 0 || (await && allowance == 0)) {
			throw new IllegalStateException("Invalid worker allowance at a solve checkpoint: " + allowance);
		}
		return Math.min(allowance, HydrologyWorkers.capacity());
	}

	private int workerPriority() {
		return this.live == null ? this.priority : this.live.threadPriority();
	}

	private final class Batch {
		private final int count;
		private final RowParallel.LaneTask task;
		private final RowParallel.LaneNumbers numbers = new RowParallel.LaneNumbers();
		private final AtomicInteger next = new AtomicInteger();
		private final AtomicInteger active = new AtomicInteger();

		private Batch(int count, RowParallel.LaneTask task) {
			this.count = count;
			this.task = task;
		}

		private boolean hasUnclaimed() {
			return this.next.get() < this.count;
		}

		private boolean admit() {
			if (live == null) return workers.failure() == null;
			for (;;) {
				int admitted = this.active.get();
				if (workers.failure() != null || admitted >= checkpoint(false)) return false;
				if (this.active.compareAndSet(admitted, admitted + 1)) return true;
			}
		}

		private void runLane() {
			if (!this.admit()) return;
			int lane = this.numbers.take();
			try {
				do {
					int index = this.next.getAndUpdate(i -> i < this.count ? i + 1 : i);
					if (index == this.count) return;
					checkInterrupted();
					if (live != null) {
						Thread thread = Thread.currentThread();
						int priority = workerPriority();
						if (thread.getPriority() != priority) thread.setPriority(priority);
					}
					this.task.run(lane, index);
					HydrologyWorkers.chargeCpu();
				} while (this.hasUnclaimed() && workers.failure() == null
					&& (live == null || checkpoint(false) >= this.active.get()));
			} finally {
				this.numbers.give(lane);
				if (live != null) this.active.decrementAndGet();
			}
		}
	}

	@Override
	public void close() {
		this.closed = true;
		this.workers.cancel();
		this.workers.awaitDrained();
	}
}
