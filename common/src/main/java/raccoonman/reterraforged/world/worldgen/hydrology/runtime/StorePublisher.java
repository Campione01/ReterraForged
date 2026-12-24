package raccoonman.reterraforged.world.worldgen.hydrology.runtime;

import java.io.IOException;
import java.util.Objects;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.LongAdder;
import java.util.concurrent.locks.LockSupport;
import java.util.function.LongSupplier;

import org.jetbrains.annotations.Nullable;

/**
 * The one thread that writes what a source has completed to the world's store, so that no request and no computation does. A
 * caller hands a publication over with {@link #submit(Publication, long)} without waiting for a write. The worker is a below-normal-priority
 * daemon, started by the first publication. It writes in handover order, pausing between writes during normal operation
 * to give chunk I/O a chance to run. At most {@link #MAX_RETAINED} publications are retained, including the write in hand
 * and those set aside for a retry.
 * <p>
 * A write that fails, however it fails, fails nobody. The publication is set aside: its owner hands it back for the next try
 * at a moment of its choosing once {@link #RETRY_DELAY_NANOS} have passed ({@link #retryDue}), or for a last try before it would
 * lose what it publishes ({@link #retryLast}). After {@link #MAX_TRIES} tries in all, or a last try, that fails it is given up,
 * and its owner is told ({@link Publication#over}).
 * <p>
 * {@link #pending} counts the publications that will be tried without anybody doing anything more: those handed over or handed
 * back and not tried yet, the one being written included. When it falls to zero the owner's {@code settled} callback runs on
 * the worker, if one was started, holding no lock of this class.
 * <p>
 * {@link #close} lets the worker take queued publications until the close deadline. {@link #discardUnstarted} drops them
 * immediately, including those set aside. Claiming a publication and discarding are serialized. An already claimed write
 * may finish after either call returns because the worker is never interrupted.
 */
final class StorePublisher {
	/** Tries of one publication in all, the first included. */
	static final int MAX_TRIES = 3;
	/** How long a publication that failed stays set aside before {@link #retryDue} hands it back. */
	static final long RETRY_DELAY_NANOS = TimeUnit.SECONDS.toNanos(10);
	/** Accepted publications across the queue, the worker and the set-aside entries. */
	static final int MAX_RETAINED = 8;
	/** The shared real-time deadline for draining and waiting once admission closes. */
	static final long CLOSE_DRAIN_NANOS = TimeUnit.MILLISECONDS.toNanos(300);
	private static final long WRITE_PAUSE_NANOS = TimeUnit.MILLISECONDS.toNanos(15);

	interface Publication {
		void write() throws IOException;

		/** Before a try that follows a failed one: false counts as one more failed try, without writing. */
		default boolean worthTrying(Throwable last) {
			return true;
		}

		/** No further try: {@code failure} is null when the store holds it, else why it was given up. */
		void over(@Nullable Throwable failure);
	}

	/** @param dropped publications whose next attempt was discarded while closing */
	record Counts(long written, long failedTries, long givenUp, long dropped) {
	}

	private static final class Entry {
		final Publication what;
		final long retainedBytes;
		int tries;
		@Nullable Throwable failure;
		/** When it may be tried again (the publisher's clock), once set aside. */
		long retryAt;
		/** Its next try is its last. */
		boolean last;

		Entry(Publication what, long retainedBytes) {
			this.what = what;
			this.retainedBytes = retainedBytes;
		}
	}

	private final String name;
	private final Runnable settled;
	private final LongSupplier clock;
	private final ConcurrentLinkedQueue<Entry> queue = new ConcurrentLinkedQueue<>(), aside = new ConcurrentLinkedQueue<>();
	private final LongAdder written = new LongAdder(), failedTries = new LongAdder(), givenUp = new LongAdder(), dropped = new LongAdder();
	private volatile @Nullable Thread thread;
	private volatile @Nullable Throwable lastFailure;
	private volatile int pending;
	private volatile long retainedBytes;
	private volatile boolean closing;
	// Guarded by this monitor, as are queue and aside mutations.
	private int retained;
	private boolean settleRequested, settling;
	private long closeDeadline;

	/**
	 * @param settled runs on the publisher's thread whenever nothing is pending any more
	 * @param nanoClock measures {@link #RETRY_DELAY_NANOS}
	 */
	StorePublisher(String name, Runnable settled, LongSupplier nanoClock) {
		this.name = Objects.requireNonNull(name);
		this.settled = Objects.requireNonNull(settled);
		this.clock = Objects.requireNonNull(nanoClock);
	}

	boolean submit(Publication publication) {
		return this.submit(publication, 0L);
	}

	/** Hands the publication and its payload charge over without waiting for a write. False, taking nothing, when full or closing. */
	synchronized boolean submit(Publication publication, long retainedBytes) {
		Objects.requireNonNull(publication);
		if (retainedBytes < 0) throw new IllegalArgumentException("Negative publication payload size");
		if (this.closing) return false;
		if (this.retained >= MAX_RETAINED) {
			if (this.thread == null) this.wake();
			return false;
		}
		long total = Math.addExact(this.retainedBytes, retainedBytes);
		this.queue.offer(new Entry(publication, retainedBytes));
		this.retainedBytes = total;
		this.retained++;
		this.pending++;
		this.wake();
		return true;
	}

	/** Hands the publications set aside at least {@link #RETRY_DELAY_NANOS} ago back to the thread for their next try. True when there was one. */
	boolean retryDue() {
		if (this.closing) return false;
		long now = this.clock.getAsLong();
		synchronized (this) {
			if (this.closing) return false;
			boolean any = false;
			for (Entry entry : this.aside) {
				if (now - entry.retryAt >= 0) {
					this.queue.offer(entry);
					this.aside.remove(entry);
					this.pending++;
					any = true;
				}
			}
			if (any) this.wake();
			return any;
		}
	}

	/** Hands every publication set aside back to the thread for its last try: if that fails too, it is given up. True when there was one. */
	synchronized boolean retryLast() {
		if (this.closing) return false;
		boolean any = false;
		for (Entry entry = this.aside.peek(); entry != null; entry = this.aside.peek()) {
			this.queue.offer(entry);
			this.aside.poll();
			entry.last = true;
			this.pending++;
			any = true;
		}
		if (any) this.wake();
		return any;
	}

	int pending() {
		return this.pending;
	}

	/**
	 * Payload bytes held by queued, claimed and set-aside publications, counted once per accepted entry across retries.
	 * The topology may share those same payloads, so this total cannot be added to its heap usage.
	 */
	long retainedBytes() {
		return this.retainedBytes;
	}

	/** Publications that failed and wait for their next try. */
	synchronized int setAside() {
		return this.aside.size();
	}

	Counts counts() {
		return new Counts(this.written.sum(), this.failedTries.sum(), this.givenUp.sum(), this.dropped.sum());
	}

	/** Why the latest failed try failed, or null. */
	@Nullable Throwable lastFailure() {
		return this.lastFailure;
	}

	/** Waits until nothing is pending and the settled callback has returned. */
	synchronized boolean awaitSettled(long nanos) throws InterruptedException {
		long deadline = System.nanoTime() + nanos;
		while (this.pending != 0 || this.settleRequested || this.settling) {
			long left = deadline - System.nanoTime();
			if (left <= 0) return false;
			TimeUnit.NANOSECONDS.timedWait(this, left);
		}
		return true;
	}

	private void wake() {
		Thread worker = this.thread;
		if (worker == null) worker = this.start();
		LockSupport.unpark(worker);
	}

	private synchronized @Nullable Thread start() {
		Thread worker = this.thread;
		if (worker != null || this.closing) return worker;
		try {
			worker = new Thread(this::work, this.name);
			worker.setDaemon(true);
			worker.setPriority(Thread.NORM_PRIORITY - 1);
			worker.start();
		} catch (Throwable failure) {
			// No thread to be had now: what is queued stays queued, and the next publication tries again.
			return null;
		}
		this.thread = worker;
		return worker;
	}

	private void work() {
		long nextWriteAt = System.nanoTime();
		try {
			for (;;) {
				Entry next;
				boolean notifyOwner;
				long pause;
				synchronized (this) {
					if (this.closing && System.nanoTime() - this.closeDeadline >= 0) this.dropUnstarted();
					notifyOwner = this.settleRequested;
					if (notifyOwner) {
						this.settleRequested = false;
						this.settling = true;
					}
					pause = this.closing || this.queue.isEmpty() ? 0 : nextWriteAt - System.nanoTime();
					// Polling claims the attempt under the same monitor that discards unstarted work.
					next = !notifyOwner && pause <= 0 ? this.queue.poll() : null;
					if (next == null && this.closing && !notifyOwner) return;
				}
				if (notifyOwner) {
					this.runSettled();
				} else if (next == null) {
					Thread.interrupted();
					if (pause > 0) LockSupport.parkNanos(this, pause);
					else LockSupport.park(this);
				} else {
					try {
						this.attempt(next);
					} catch (Throwable failure) {
						// E.g. no heap to set the entry aside. The thread goes on.
						this.lost(next, failure);
						this.complete(next);
					}
					nextWriteAt = System.nanoTime() + WRITE_PAUSE_NANOS;
				}
			}
		} finally {
			synchronized (this) {
				if (this.thread == Thread.currentThread()) this.thread = null;
				this.notifyAll();
			}
		}
	}

	private void attempt(Entry entry) {
		Throwable failure = null;
		try {
			if (entry.failure != null && !entry.what.worthTrying(entry.failure)) failure = entry.failure;
			else entry.what.write();
		} catch (Throwable thrown) {
			failure = thrown;
		}
		entry.tries++;
		if (failure == null) {
			this.written.increment();
			this.over(entry, null);
			this.complete(entry);
		} else {
			this.failedTries.increment();
			this.lastFailure = failure;
			entry.failure = failure;
			if (entry.tries < MAX_TRIES && !entry.last && !this.closing) {
				entry.retryAt = this.clock.getAsLong() + RETRY_DELAY_NANOS;
				synchronized (this) {
					if (!this.closing) {
						this.aside.offer(entry);
						this.finishedAttempt();
						return;
					}
				}
			}
			this.givenUp.increment();
			this.over(entry, failure);
			this.complete(entry);
		}
	}

	private void lost(Entry entry, Throwable failure) {
		try {
			this.givenUp.increment();
			this.lastFailure = failure;
		} catch (Throwable ignored) {
			// Its owner is told all the same.
		}
		this.over(entry, failure);
	}

	private void over(Entry entry, @Nullable Throwable failure) {
		try {
			entry.what.over(failure);
		} catch (Throwable ignored) {
			// The owner only takes note.
		}
	}

	private synchronized void complete(Entry entry) {
		this.release(entry);
		this.finishedAttempt();
	}

	// Under the monitor, only on a terminal attempt or when an unclaimed entry is discarded.
	private void release(Entry entry) {
		this.retainedBytes = Math.subtractExact(this.retainedBytes, entry.retainedBytes);
		this.retained--;
	}

	private void finishedAttempt() {
		if (--this.pending == 0) this.settleRequested = true;
	}

	private void runSettled() {
		try {
			this.settled.run();
		} catch (Throwable ignored) {
			// The owner only takes note.
		} finally {
			synchronized (this) {
				this.settling = false;
				this.notifyAll();
			}
		}
	}

	/** Under the monitor, discard queued and set-aside work without calling any publication or owner code. */
	private void dropUnstarted() {
		int queued = this.drop(this.queue);
		int discarded = queued + this.drop(this.aside);
		if (discarded == 0) return;
		this.dropped.add(discarded);
		this.pending -= queued;
		if (queued != 0 && this.pending == 0 && this.thread != null) this.settleRequested = true;
		this.notifyAll();
	}

	private int drop(ConcurrentLinkedQueue<Entry> entries) {
		int count = 0;
		for (Entry entry; (entry = entries.poll()) != null;) {
			this.release(entry);
			count++;
		}
		return count;
	}

	/** Stop accepting and immediately discard all unclaimed work. The worker may finish its claimed attempt. */
	synchronized void discardUnstarted() {
		if (!this.closing) {
			this.closeDeadline = System.nanoTime() + CLOSE_DRAIN_NANOS;
			this.closing = true;
		}
		this.dropUnstarted();
		LockSupport.unpark(this.thread);
	}

	/**
	 * Hand the set-aside entries back for their last try unless discarded. Wait for the worker within the same real-time
	 * deadline as the drain. An interrupted caller regains the interrupt on return. A claimed attempt may outlive the wait.
	 *
	 * @return whether the worker has finished
	 */
	boolean close() {
		long requestedAt = System.nanoTime();
		boolean interrupted = false;
		try {
			synchronized (this) {
				if (!this.closing) {
					// Publish closing only after the last tries are queued, under the same monitor as admission.
					this.retryLast();
					this.closeDeadline = requestedAt + CLOSE_DRAIN_NANOS;
					this.closing = true;
				}
				if (this.thread == Thread.currentThread()) return false;
				LockSupport.unpark(this.thread);
				while (this.thread != null) {
					long left = this.closeDeadline - System.nanoTime();
					if (left <= 0) break;
					try {
						TimeUnit.NANOSECONDS.timedWait(this, left);
					} catch (InterruptedException stopped) {
						interrupted = true;
					}
				}
				// A timed-out write or failed thread start must not keep unclaimed entries alive.
				this.dropUnstarted();
				return this.thread == null;
			}
		} finally {
			if (interrupted) Thread.currentThread().interrupt();
		}
	}
}
