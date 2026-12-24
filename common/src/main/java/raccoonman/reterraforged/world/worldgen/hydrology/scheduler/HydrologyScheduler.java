package raccoonman.reterraforged.world.worldgen.hydrology.scheduler;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CancellationException;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

public final class HydrologyScheduler implements java.util.concurrent.Executor, HydrologyParallelism, AutoCloseable {
	private static final AtomicInteger SCHEDULER_IDS = new AtomicInteger();
	private static final long WAIT_MILLIS = 5L;

	private final ThreadPoolExecutor coordinator;
	private final HydrologyWorkers.WorkGroup workers;
	private final int workerCount;
	private final int priority;
	private final AtomicBoolean closed = new AtomicBoolean();

	public HydrologyScheduler(Config config) {
		if (config == null) throw new IllegalArgumentException("Hydrology scheduler config must not be null");
		int schedulerId = SCHEDULER_IDS.incrementAndGet();
		this.workerCount = Math.min(config.workerThreads(), HydrologyWorkers.capacity());
		this.priority = config.priority();
		this.coordinator = executor(
			config.coordinatorThreads(), config.queueCapacity(),
			threads(config.name() + "-Coordinator-" + schedulerId + "-", config.priority())
		);
		this.workers = new HydrologyWorkers.WorkGroup(this.workerCount);
	}

	public static HydrologyScheduler production() {
		return new HydrologyScheduler(Config.production());
	}

	public static HydrologyScheduler production(int workers) {
		return new HydrologyScheduler(Config.production(workers));
	}

	public static HydrologyScheduler preview() {
		return new HydrologyScheduler(Config.preview());
	}

	@Override
	public void execute(Runnable command) {
		if (command == null) throw new IllegalArgumentException("Hydrology command must not be null");
		if (this.closed.get()) throw new RejectedExecutionException("Hydrology scheduler is closed");
		this.coordinator.execute(HydrologyWorkers.carryCpuObserver(command));
	}

	@Override
	public int workers() {
		return this.workerCount;
	}

	@Override
	public void forEach(int fromInclusive, int toExclusive, BooleanSupplier cancelled, RangeTask task) {
		if (fromInclusive < 0 || toExclusive < fromInclusive || cancelled == null || task == null) {
			throw new IllegalArgumentException("Invalid parallel hydrology range");
		}
		int size = toExclusive - fromInclusive;
		if (size == 0) return;
		checkOpen(cancelled);
		int taskCount = Math.min(this.workerCount, size);
		int chunk = Math.ceilDiv(size, taskCount);
		if (HydrologyWorkers.isWorker()) {
			for (int start = fromInclusive; start < toExclusive;) {
				int end = start + Math.min(chunk, toExclusive - start);
				runRange(start, end, cancelled, task);
				start = end;
			}
			return;
		}
		List<HydrologyWorkers.Work> submitted = new ArrayList<>(taskCount);
		boolean completed = false;
		try {
			for (int start = fromInclusive; start < toExclusive;) {
				checkOpen(cancelled);
				checkFailure(submitted);
				int rangeStart = start;
				int rangeEnd = start + Math.min(chunk, toExclusive - start);
				int outstanding = this.workers.outstanding();
				var work = this.workers.trySubmit(this.priority, () -> runRange(rangeStart, rangeEnd, cancelled, task));
				if (work == null) {
					this.workers.awaitChange(outstanding, WAIT_MILLIS);
					continue;
				}
				submitted.add(work);
				start = rangeEnd;
			}
			for (var work : submitted) {
				while (!work.awaitDrained(WAIT_MILLIS)) {
					checkOpen(cancelled);
					checkFailure(submitted);
				}
			}
			checkOpen(cancelled);
			checkFailure(submitted);
			completed = true;
		} catch (InterruptedException interrupted) {
			Thread.currentThread().interrupt();
			var failure = new CancellationException("Hydrology parallel work was interrupted");
			failure.initCause(interrupted);
			throw failure;
		} finally {
			if (!completed) {
				for (var work : submitted) work.cancel();
				for (var work : submitted) work.awaitDrained();
			}
		}
	}

	@Override
	public boolean tryStart(Runnable leaf) {
		return !this.closed.get() && !HydrologyWorkers.isWorker() && this.workers.tryExecute(this.priority, leaf);
	}

	private void runRange(int from, int to, BooleanSupplier cancelled, RangeTask task) {
		checkOpen(cancelled);
		task.run(from, to);
		checkOpen(cancelled);
	}

	public int queuedTasks() {
		return this.coordinator.getQueue().size();
	}

	public void forBands(int count, int bandSize, BooleanSupplier cancelled, RangeTask task) {
		if (count < 0 || bandSize < 1 || cancelled == null || task == null) {
			throw new IllegalArgumentException("Invalid hydrology bands");
		}
		checkOpen(cancelled);
		int bands = Math.ceilDiv(count, bandSize);
		AtomicInteger next = new AtomicInteger();
		forEach(0, Math.min(this.workerCount, bands), cancelled, (from, to) -> {
			for (int band; (band = next.getAndIncrement()) >= 0 && band < bands;) {
				checkOpen(cancelled);
				int start = band * bandSize;
				task.run(start, start + Math.min(bandSize, count - start));
				HydrologyWorkers.chargeCpu();
			}
		});
	}

	public int queuedWorkerTasks() {
		return this.workers.queuedTasks();
	}

	@Override
	public void close() {
		if (!this.closed.compareAndSet(false, true)) return;
		this.coordinator.shutdownNow();
		this.workers.cancel();
	}

	/** Only an external owner may wait here, after stopping submissions. */
	public void closeAndAwait() {
		close();
		boolean interrupted = Thread.interrupted();
		try {
			this.workers.awaitDrained();
			while (!this.coordinator.isTerminated()) {
				try {
					this.coordinator.awaitTermination(1, TimeUnit.DAYS);
				} catch (InterruptedException requested) {
					interrupted = true;
				}
			}
		} finally {
			if (interrupted) Thread.currentThread().interrupt();
		}
	}

	private void checkOpen(BooleanSupplier cancelled) {
		if (this.closed.get() || Thread.currentThread().isInterrupted() || cancelled.getAsBoolean()) {
			throw new CancellationException("Hydrology computation was cancelled");
		}
	}

	private static ThreadPoolExecutor executor(int threads, int queueCapacity, ThreadFactory factory) {
		ThreadPoolExecutor executor = new ThreadPoolExecutor(
			threads, threads, 30L, TimeUnit.SECONDS, new ArrayBlockingQueue<>(queueCapacity), factory,
			new ThreadPoolExecutor.AbortPolicy()
		);
		executor.allowCoreThreadTimeOut(true);
		return executor;
	}

	private static ThreadFactory threads(String prefix, int priority) {
		AtomicInteger ids = new AtomicInteger();
		return task -> {
			Thread thread = new Thread(task, prefix + ids.incrementAndGet());
			thread.setDaemon(true);
			thread.setPriority(priority);
			return thread;
		};
	}

	private static void checkFailure(List<HydrologyWorkers.Work> submitted) {
		for (var work : submitted) {
			Throwable cause = work.failure();
			if (cause instanceof RuntimeException runtime) throw runtime;
			if (cause != null) throw new IllegalStateException("Hydrology parallel work failed", cause);
		}
	}

	public record Config(String name, int coordinatorThreads, int workerThreads, int queueCapacity, int priority) {
		public Config {
			if (name == null || name.isBlank() || coordinatorThreads < 1 || workerThreads < 1 || queueCapacity < 1
				|| priority < Thread.MIN_PRIORITY || priority > Thread.MAX_PRIORITY) {
				throw new IllegalArgumentException("Invalid hydrology scheduler config");
			}
		}

		public static Config production() {
			return production(HydrologyWorkers.capacity());
		}

		public static Config production(int workers) {
			return new Config("RTF-Hydrology", 1, workers, 4, Thread.NORM_PRIORITY - 1);
		}

		public static Config preview() {
			return new Config("RTF-Preview-Hydrology", 1, HydrologyWorkers.capacity(), 2, Thread.NORM_PRIORITY - 1);
		}
	}
}
