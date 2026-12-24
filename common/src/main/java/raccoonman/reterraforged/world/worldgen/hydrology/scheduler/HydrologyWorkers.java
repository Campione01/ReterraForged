package raccoonman.reterraforged.world.worldgen.hydrology.scheduler;

import java.lang.management.ManagementFactory;
import java.lang.management.ThreadMXBean;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedTransferQueue;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.LongConsumer;

/** Shared CPU leaves. Coordinators own admission and all waits for other hydrology work. */
public final class HydrologyWorkers {
	static final int QUEUE_CAPACITY = 64;
	private static final int CAPACITY = capacity(Runtime.getRuntime().availableProcessors());
	private static final ThreadLocal<LongConsumer> CPU_OBSERVER = new ThreadLocal<>();
	private static final ThreadLocal<LeafCpu> CURRENT_LEAF = new ThreadLocal<>();
	private static final LeafCpu UNOBSERVED = new LeafCpu(null);

	private HydrologyWorkers() {
	}

	public static int capacity() {
		return CAPACITY;
	}

	static int capacity(int processors) {
		return Math.clamp(processors - Math.max(2, Math.ceilDiv(processors, 4)), 1, 16);
	}

	public static boolean isWorker() {
		return CURRENT_LEAF.get() != null;
	}

	/** Captured by submitted work. The observer may be called concurrently on several leaves. */
	public static CpuScope observeCpu(LongConsumer observer) {
		LongConsumer previous = CPU_OBSERVER.get();
		setCpuObserver(observer);
		return () -> setCpuObserver(previous);
	}

	public interface CpuScope extends AutoCloseable {
		@Override void close();
	}

	private static void setCpuObserver(LongConsumer observer) {
		if (observer == null) CPU_OBSERVER.remove();
		else CPU_OBSERVER.set(observer);
	}

	static Runnable carryCpuObserver(Runnable command) {
		LongConsumer observer = CPU_OBSERVER.get();
		return () -> {
			try (var scope = observeCpu(observer)) {
				command.run();
			}
		};
	}

	/** Charge the elapsed leaf CPU before checking live admission at another task boundary. */
	public static void chargeCpu() {
		LeafCpu leaf = CURRENT_LEAF.get();
		if (leaf != null) leaf.charge();
	}

	/** CPU time on its creating thread. A missing or unresolved sub-tick reading charges wall time. */
	public static final class CpuClock {
		private static final ThreadMXBean THREADS = ManagementFactory.getThreadMXBean();
		private long wall = System.nanoTime();
		private long cpu = cpuTime();

		public long takeNanos() {
			long nowWall = System.nanoTime();
			long nowCpu = cpuTime();
			long wallElapsed = nowWall - this.wall;
			long elapsed = this.cpu >= 0 && nowCpu > this.cpu ? Math.min(wallElapsed, nowCpu - this.cpu) : wallElapsed;
			this.wall = nowWall;
			this.cpu = nowCpu;
			return Math.max(0L, elapsed);
		}

		private static long cpuTime() {
			return THREADS.isCurrentThreadCpuTimeSupported() ? THREADS.getCurrentThreadCpuTime() : -1;
		}
	}

	private static final class LeafCpu {
		private final LongConsumer observer;
		private final CpuClock clock;

		private LeafCpu(LongConsumer observer) {
			this.observer = observer;
			this.clock = observer == null ? null : new CpuClock();
		}

		private void charge() {
			if (this.clock != null) this.observer.accept(this.clock.takeNanos());
		}
	}

	private static final class Pool {
		private static final Semaphore QUEUE_SLOTS = new Semaphore(QUEUE_CAPACITY);
		private static final ThreadPoolExecutor EXECUTOR = executor();

		private static ThreadPoolExecutor executor() {
			AtomicInteger ids = new AtomicInteger();
			var executor = new ThreadPoolExecutor(CAPACITY, CAPACITY, 0L, TimeUnit.NANOSECONDS, new LinkedTransferQueue<>(), task -> {
				Thread thread = Thread.ofPlatform().daemon().name("RTF-Hydrology-Leaf-" + ids.incrementAndGet())
					.inheritInheritableThreadLocals(false).unstarted(task);
				thread.setPriority(Thread.NORM_PRIORITY);
				return thread;
			});
			// The permits bound the lock-free handoff queue. With all core workers already started, a handoff
			// does not need the executor's worker-management lock. Optional discovery must never wait on it.
			executor.prestartAllCoreThreads();
			return executor;
		}
	}

	/** The owner limit covers leaves handed to the shared executor, queued or running. */
	public static final class WorkGroup {
		private final int limit;
		private final ThreadPoolExecutor executor;
		private final ReentrantLock lock = new ReentrantLock();
		private final Condition changed = this.lock.newCondition();
		private final Set<Work> work = new LinkedHashSet<>();
		private final OptionalBacklog backlog;
		private volatile boolean closed;
		private volatile Throwable failure;

		public WorkGroup(int limit) {
			this(limit, 0);
		}

		/** Optional leaves can wait for an owner slot while already counting against the shared queue bound. */
		public WorkGroup(int limit, int pendingOptional) {
			if (limit < 1 || pendingOptional < 0) throw new IllegalArgumentException("Invalid hydrology worker allowance");
			this.limit = Math.min(limit, CAPACITY);
			this.backlog = pendingOptional == 0 ? null : new OptionalBacklog(pendingOptional);
			// Warm before optional handoff, which may be called on a chunk or flood thread.
			this.executor = Pool.EXECUTOR;
		}

		public boolean tryExecute(int priority, Runnable body) {
			return this.trySubmit(priority, body) != null;
		}

		Work trySubmit(int priority, Runnable body) {
			this.lock.lock();
			try {
				return this.submit(priority, null, body, null);
			} finally {
				this.lock.unlock();
			}
		}

		/** Optional work never waits for a worker or runs on the submitting thread. */
		public boolean trySubmitOptional(int priority, String name, Runnable body, Runnable dropped) {
			if (this.backlog != null) return this.bufferOptional(priority, name, body, dropped);
			if (!this.lock.tryLock()) return false;
			try {
				return this.submit(priority, name, body, dropped) != null;
			} finally {
				this.lock.unlock();
			}
		}

		private Work submit(int priority, String name, Runnable body, Runnable dropped) {
			if (this.closed || this.work.size() >= this.limit) return null;
			Work task = new Work(this, priority, name, Objects.requireNonNull(body), dropped, CPU_OBSERVER.get());
			if (!Pool.QUEUE_SLOTS.tryAcquire()) return null;
			this.submitReserved(task);
			return task;
		}

		private void submitReserved(Work task) {
			try {
				this.work.add(task);
				this.executor.execute(task);
			} catch (RuntimeException | Error failure) {
				this.work.remove(task);
				Pool.QUEUE_SLOTS.release();
				throw failure;
			}
		}

		private boolean bufferOptional(int priority, String name, Runnable body, Runnable dropped) {
			var backlog = this.backlog;
			Objects.requireNonNull(body);
			if (this.closed || !backlog.slots.tryAcquire()) return false;
			// Reserve a shared queue slot now. A buffered tile can always be handed off when its owner slot opens.
			if (!Pool.QUEUE_SLOTS.tryAcquire()) {
				backlog.slots.release();
				return false;
			}
			Work task = new Work(this, priority, name, body, dropped, CPU_OBSERVER.get());
			backlog.tasks.add(task);
			if (this.closed && backlog.tasks.remove(task)) {
				backlog.slots.release();
				Pool.QUEUE_SLOTS.release();
				return false;
			}
			this.promoteOptional(backlog);
			return true;
		}

		private void promoteOptional(OptionalBacklog backlog) {
			// The producer can publish while a leaf owns the lock. Completion retries, and the owner of this loop
			// checks again after unlocking to cover publication just after an empty poll.
			while (!backlog.tasks.isEmpty() && this.lock.tryLock()) {
				try {
					if (this.closed) return;
					while (this.work.size() < this.limit) {
						Work task = backlog.poll();
						if (task == null) break;
						this.submitReserved(task);
					}
					if (this.work.size() >= this.limit) return;
				} finally {
					this.lock.unlock();
				}
			}
		}

		public int outstanding() {
			this.lock.lock();
			try {
				return this.work.size();
			} finally {
				this.lock.unlock();
			}
		}

		int queuedTasks() {
			this.lock.lock();
			try {
				int queued = 0;
				for (Work task : this.work) if (this.executor.getQueue().contains(task)) queued++;
				return queued;
			} finally {
				this.lock.unlock();
			}
		}

		public void awaitChange(int knownOutstanding, long milliseconds) throws InterruptedException {
			this.lock.lockInterruptibly();
			try {
				if (!this.closed && this.work.size() == knownOutstanding) {
					this.changed.await(milliseconds, TimeUnit.MILLISECONDS);
				}
			} finally {
				this.lock.unlock();
			}
		}

		public void discardQueued() {
			for (Work task : this.snapshot(false)) task.stop(false);
		}

		public void cancel() {
			for (Work task : this.snapshot(true)) task.cancel();
		}

		private List<Work> snapshot(boolean close) {
			this.lock.lock();
			try {
				if (close) {
					this.closed = true;
					this.changed.signalAll();
				}
				if (this.backlog != null) {
					for (Work task; (task = this.backlog.poll()) != null;) {
						Pool.QUEUE_SLOTS.release();
						// Keep dropped callbacks in the existing drain accounting until they return.
						this.work.add(task);
					}
				}
				return List.copyOf(this.work);
			} finally {
				this.lock.unlock();
			}
		}

		private void completed(Work task) {
			this.lock.lock();
			try {
				if (this.failure == null) this.failure = task.failure();
				this.work.remove(task);
				this.changed.signalAll();
			} finally {
				this.lock.unlock();
			}
			if (this.backlog != null) this.promoteOptional(this.backlog);
		}

		public Throwable failure() {
			return this.failure;
		}

		public void awaitDrained() {
			this.lock.lock();
			try {
				while (!this.work.isEmpty()) this.changed.awaitUninterruptibly();
			} finally {
				this.lock.unlock();
			}
		}

		public boolean awaitDrained(long nanos) {
			boolean interrupted = false;
			this.lock.lock();
			try {
				long deadline = System.nanoTime() + nanos;
				while (!this.work.isEmpty() && nanos > 0) {
					try {
						this.changed.awaitNanos(nanos);
					} catch (InterruptedException requested) {
						interrupted = true;
					}
					nanos = deadline - System.nanoTime();
				}
				return this.work.isEmpty();
			} finally {
				this.lock.unlock();
				if (interrupted) Thread.currentThread().interrupt();
			}
		}
	}

	private static final class OptionalBacklog {
		private final Semaphore slots;
		private final ConcurrentLinkedQueue<Work> tasks = new ConcurrentLinkedQueue<>();

		private OptionalBacklog(int capacity) {
			this.slots = new Semaphore(capacity);
		}

		private Work poll() {
			Work task = this.tasks.poll();
			if (task != null) this.slots.release();
			return task;
		}
	}

	static final class Work implements Runnable {
		private final WorkGroup group;
		private final int priority;
		private final String name;
		private final Runnable body;
		private final Runnable dropped;
		private final LongConsumer observer;
		private final CountDownLatch drained = new CountDownLatch(1);
		private Thread runner;
		private boolean stopped;
		private boolean finished;
		private volatile Throwable failure;

		private Work(WorkGroup group, int priority, String name, Runnable body, Runnable dropped, LongConsumer observer) {
			this.group = group;
			this.priority = priority;
			this.name = name;
			this.body = body;
			this.dropped = dropped;
			this.observer = observer;
		}

		@Override
		public void run() {
			Pool.QUEUE_SLOTS.release();
			Thread current = Thread.currentThread();
			synchronized (this) {
				if (this.stopped) return;
				this.runner = current;
			}
			int previousPriority = current.getPriority();
			String previousName = current.getName();
			try (var scope = observeCpu(this.observer)) {
				if (previousPriority != this.priority) current.setPriority(this.priority);
				if (this.name != null) current.setName(this.name + "-" + previousName);
				LeafCpu leaf = this.observer == null ? UNOBSERVED : new LeafCpu(this.observer);
				CURRENT_LEAF.set(leaf);
				try {
					this.body.run();
				} finally {
					leaf.charge();
				}
			} catch (Throwable failure) {
				this.failure = failure;
			} finally {
				CURRENT_LEAF.remove();
				if (current.getPriority() != previousPriority) current.setPriority(previousPriority);
				if (this.name != null) current.setName(previousName);
				synchronized (this) {
					this.finished = true;
					this.runner = null;
				}
				this.complete();
			}
		}

		public void cancel() {
			this.stop(true);
		}

		private void stop(boolean interruptRunning) {
			synchronized (this) {
				if (this.stopped || this.finished) return;
				if (this.runner != null) {
					if (interruptRunning) {
						this.stopped = true;
						this.runner.interrupt();
					}
					return;
				}
				this.stopped = true;
			}
			if (this.group.executor.remove(this)) Pool.QUEUE_SLOTS.release();
			try {
				if (this.dropped != null) this.dropped.run();
			} finally {
				this.complete();
			}
		}

		private void complete() {
			this.group.completed(this);
			this.drained.countDown();
		}

		public Throwable failure() {
			return this.failure;
		}

		public boolean awaitDrained(long milliseconds) throws InterruptedException {
			return this.drained.await(milliseconds, TimeUnit.MILLISECONDS);
		}

		public void awaitDrained() {
			boolean interrupted = false;
			try {
				while (this.drained.getCount() != 0) {
					try {
						this.drained.await();
					} catch (InterruptedException requested) {
						interrupted = true;
					}
				}
			} finally {
				if (interrupted) Thread.currentThread().interrupt();
			}
		}
	}
}
