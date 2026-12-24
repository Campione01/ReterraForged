package raccoonman.reterraforged.world.worldgen.structure.locate;

import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.LockSupport;

import com.mojang.logging.LogUtils;

import raccoonman.reterraforged.concurrent.ThreadPools;

/** Dedicated mailboxes keep locate admission and lease release off worker-owned locks. */
final class LocateBackground {
	private static final int DEMAND_CAPACITY = 64;
	private static final int PREFETCH_CAPACITY = 12;
	private static final Mailbox DEMAND = new Mailbox("locate", 2, DEMAND_CAPACITY);
	private static final Mailbox PREFETCH = new Mailbox("prefetch", 1, PREFETCH_CAPACITY);

	private LocateBackground() { }

	static boolean submit(boolean prefetch, Runnable task) {
		return (prefetch ? PREFETCH : DEMAND).offer(task);
	}

	static void release(Runnable task) {
		DEMAND.releases.add(task);
		DEMAND.wake();
	}

	private static final class Mailbox {
		private final ConcurrentLinkedQueue<Runnable> requests = new ConcurrentLinkedQueue<>();
		private final ConcurrentLinkedQueue<Runnable> releases = new ConcurrentLinkedQueue<>();
		private final AtomicInteger queued = new AtomicInteger();
		private final AtomicInteger nextWorker = new AtomicInteger();
		private final Thread[] workers;
		private final int capacity;

		private Mailbox(String name, int parallelism, int capacity) {
			this.capacity = capacity;
			this.workers = new Thread[parallelism];
			for (int index = 0; index < parallelism; index++) {
				Thread worker = new Thread(ThreadPools.RTF_GROUP, this::run, "RTF structure " + name + " " + index);
				worker.setDaemon(true);
				worker.setPriority(Thread.NORM_PRIORITY - 1);
				this.workers[index] = worker;
			}
			for (Thread worker : this.workers) worker.start();
		}

		private boolean offer(Runnable task) {
			if (this.queued.incrementAndGet() > this.capacity) {
				this.queued.decrementAndGet();
				return false;
			}
			this.requests.add(task);
			this.wake();
			return true;
		}

		private void wake() {
			LockSupport.unpark(this.workers[Math.floorMod(this.nextWorker.getAndIncrement(), this.workers.length)]);
		}

		private void run() {
			for (;;) {
				Runnable task = this.releases.poll();
				if (task == null) {
					task = this.requests.poll();
					if (task != null) this.queued.decrementAndGet();
				}
				if (task == null) {
					LockSupport.park(this);
					Thread.interrupted();
					continue;
				}
				try {
					task.run();
				} catch (RuntimeException failure) {
					LogUtils.getLogger().error("Structure locate background work failed", failure);
				}
			}
		}
	}
}
