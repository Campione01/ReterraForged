package raccoonman.reterraforged.server.hydrology;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Callable;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.LongSupplier;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.jetbrains.annotations.Nullable;

import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay.ReadLease;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.LazyFluvialOverlay.ArrivalCoordinator;

/** Prepares arrival read leases off-thread and hands them to the owning server tick for a single transfer. */
public final class ArrivalReadiness<A, K> implements AutoCloseable {
	public static final int MAX_COORDINATORS = 2;
	public static final int MAX_PENDING_REQUESTS = 32;
	private static final Logger LOGGER = LogManager.getLogger("ReTerraForged");

	public enum State {
		QUEUED, WARMING, READY, FAILED, CANCELLED
	}

	public record Snapshot<K>(K target, State state) {
	}

	private final LongSupplier nanoTime;
	private final ThreadPoolExecutor coordinators;
	private final Map<A, Request> pending = new LinkedHashMap<>();
	private final LinkedHashMap<A, Snapshot<K>> terminal = new LinkedHashMap<>();
	private boolean closed;

	public ArrivalReadiness() {
		this(System::nanoTime);
	}

	public ArrivalReadiness(LongSupplier nanoTime) {
		this.nanoTime = Objects.requireNonNull(nanoTime);
		var ids = new AtomicInteger();
		this.coordinators = new ThreadPoolExecutor(MAX_COORDINATORS, MAX_COORDINATORS, 30L, TimeUnit.SECONDS,
			new ArrayBlockingQueue<>(MAX_PENDING_REQUESTS), task -> new Coordinator(task, ids.incrementAndGet()));
		this.coordinators.allowCoreThreadTimeOut(true);
	}

	// A cancellation can race discovery or a progress callback. Revoke the active requests before the
	// interrupt, without waiting for the preparer to unwind or interrupting any shared computation.
	private static final class Coordinator extends Thread implements ArrivalCoordinator {
		private final List<Runnable> withdrawals = new ArrayList<>();
		private boolean cancelled;

		Coordinator(Runnable task, int id) {
			super(task, "RTF arrival readiness " + id);
			this.setDaemon(true);
		}

		void beginArrival() {
			synchronized (this.withdrawals) {
				this.cancelled = false;
			}
		}

		@Override
		public ReadLease onArrivalCancellation(Runnable withdraw) {
			synchronized (this.withdrawals) {
				if (this.cancelled) throw new CancellationException("Arrival cancelled");
				this.withdrawals.add(withdraw);
			}
			return () -> {
				synchronized (this.withdrawals) {
					this.withdrawals.remove(withdraw);
				}
			};
		}

		void cancelArrival() {
			synchronized (this.withdrawals) {
				this.cancelled = true;
				this.withdrawals.forEach(Runnable::run);
				this.withdrawals.clear();
			}
		}
	}

	/**
	 * Coalesces an equal live target without extending its deadline. A different target replaces the actor's old request.
	 * The target key must be immutable and include any identity needed to invalidate an old transfer. A successful preparer
	 * returns a lease that already covers the exact target footprint. A null result or an exception leaves the target unready.
	 * A zero lifetime leaves cancellation to the owning session and actor lifecycle.
	 */
	public boolean admit(A actor, K target, long ttlNanos, Callable<ReadLease> prepare) {
		Objects.requireNonNull(actor);
		Objects.requireNonNull(target);
		Objects.requireNonNull(prepare);
		if (ttlNanos < 0) {
			throw new IllegalArgumentException("Arrival readiness requires a nonnegative lifetime");
		}
		List<ReadLease> releases = new ArrayList<>();
		try {
			synchronized (this) {
				if (this.closed) {
					return false;
				}
				long now = this.nanoTime.getAsLong();
				this.expireLocked(now, releases);
				Request previous = this.pending.get(actor);
				if (previous != null && previous.target.equals(target)) {
					return true;
				}
				if (previous != null) {
					this.pending.remove(actor);
					addRelease(releases, this.retireLocked(previous, State.CANCELLED));
				}
				if (this.pending.size() >= MAX_PENDING_REQUESTS) {
					return false;
				}
				Request request = new Request(actor, target, now, ttlNanos, prepare);
				this.terminal.remove(actor);
				this.pending.put(actor, request);
				this.coordinators.execute(request);
				return true;
			}
		} finally {
			releases.forEach(ArrivalReadiness::release);
		}
	}

	/** Returns the current state or a recent failure/cancellation. An unknown or consumed request has no snapshot. */
	public @Nullable Snapshot<K> snapshot(A actor) {
		ReadLease expired;
		Snapshot<K> snapshot;
		synchronized (this) {
			expired = this.expireLocked(actor);
			Request request = this.pending.get(actor);
			snapshot = request == null ? this.terminal.get(actor) : new Snapshot<>(request.target, request.state);
		}
		release(expired);
		return snapshot;
	}

	/** Call on the server thread after revalidating the actor and destination. The callback owns the lease until it returns. */
	public boolean tryTransfer(A actor, K target, Runnable transfer) {
		Objects.requireNonNull(target);
		Objects.requireNonNull(transfer);
		ReadLease expired;
		Request accepted = null;
		synchronized (this) {
			expired = this.expireLocked(actor);
			Request request = this.pending.get(actor);
			if (request != null && request.state == State.READY && request.target.equals(target)) {
				accepted = this.pending.remove(actor);
			}
		}
		release(expired);
		if (accepted == null) {
			return false;
		}
		try (ReadLease lease = accepted.lease) {
			transfer.run();
		}
		return true;
	}

	public boolean cancel(A actor) {
		ReadLease lease;
		synchronized (this) {
			Request request = this.pending.remove(actor);
			if (request == null) {
				return false;
			}
			lease = this.retireLocked(request, State.CANCELLED);
		}
		release(lease);
		return true;
	}

	/** Releases expired leases even if their actors are no longer polling the service. */
	public void tick() {
		List<ReadLease> releases;
		synchronized (this) {
			if (this.pending.isEmpty()) {
				return;
			}
			releases = new ArrayList<>();
			this.expireLocked(this.nanoTime.getAsLong(), releases);
		}
		releases.forEach(ArrivalReadiness::release);
	}

	/** Revokes every unused request immediately. An already claimed transfer retains its lease through its callback. */
	@Override
	public void close() {
		List<ReadLease> releases = new ArrayList<>();
		synchronized (this) {
			if (this.closed) {
				return;
			}
			this.closed = true;
			for (Request request : this.pending.values()) {
				addRelease(releases, this.retireLocked(request, State.CANCELLED));
			}
			this.pending.clear();
			this.coordinators.shutdownNow();
		}
		releases.forEach(ArrivalReadiness::release);
	}

	private void expireLocked(long now, List<ReadLease> releases) {
		var requests = this.pending.values().iterator();
		while (requests.hasNext()) {
			Request request = requests.next();
			if (request.expired(now)) {
				requests.remove();
				addRelease(releases, this.retireLocked(request, State.CANCELLED));
			}
		}
	}

	private @Nullable ReadLease expireLocked(A actor) {
		Request request = this.pending.get(actor);
		if (request != null && request.expired(this.nanoTime.getAsLong())) {
			this.pending.remove(actor);
			return this.retireLocked(request, State.CANCELLED);
		}
		return null;
	}

	private @Nullable ReadLease retireLocked(Request request, State state) {
		this.terminal.put(request.actor, new Snapshot<>(request.target, state));
		if (this.terminal.size() > MAX_PENDING_REQUESTS) {
			this.terminal.pollFirstEntry();
		}
		if (request.runner != null) {
			request.runner.cancelArrival();
			request.runner.interrupt();
		} else if (request.state == State.QUEUED) {
			this.coordinators.remove(request);
		}
		return request.lease;
	}

	private void completed(Request request, @Nullable ReadLease lease) {
		synchronized (this) {
			request.runner = null;
			if (this.pending.get(request.actor) == request) {
				boolean expired = request.expired(this.nanoTime.getAsLong());
				if (!expired && lease != null) {
					request.lease = lease;
					request.state = State.READY;
					return;
				}
				this.pending.remove(request.actor);
				this.retireLocked(request, expired ? State.CANCELLED : State.FAILED);
			}
		}
		release(lease);
	}

	private static void addRelease(List<ReadLease> releases, @Nullable ReadLease lease) {
		if (lease != null) {
			releases.add(lease);
		}
	}

	private static void release(@Nullable ReadLease lease) {
		if (lease != null) {
			try {
				lease.close();
			} catch (RuntimeException failure) {
				LOGGER.warn("Could not release an arrival readiness lease", failure);
			}
		}
	}

	private final class Request implements Runnable {
		private final A actor;
		private final K target;
		private final long started;
		private final long ttlNanos;
		private final Callable<ReadLease> prepare;
		private State state = State.QUEUED;
		private @Nullable Coordinator runner;
		private @Nullable ReadLease lease;

		private Request(A actor, K target, long started, long ttlNanos, Callable<ReadLease> prepare) {
			this.actor = actor;
			this.target = target;
			this.started = started;
			this.ttlNanos = ttlNanos;
			this.prepare = prepare;
		}

		@Override
		public void run() {
			synchronized (ArrivalReadiness.this) {
				if (ArrivalReadiness.this.pending.get(this.actor) != this) {
					return;
				}
				if (this.expired(ArrivalReadiness.this.nanoTime.getAsLong())) {
					ArrivalReadiness.this.pending.remove(this.actor);
					ArrivalReadiness.this.retireLocked(this, State.CANCELLED);
					return;
				}
				this.runner = (Coordinator) Thread.currentThread();
				this.runner.beginArrival();
				this.state = State.WARMING;
			}
			ReadLease result = null;
			try {
				if (!Thread.currentThread().isInterrupted()) {
					result = this.prepare.call();
				}
			} catch (InterruptedException cancelled) {
				Thread.currentThread().interrupt();
			} catch (Exception failure) {
				LOGGER.debug("Could not prepare an arrival readiness lease", failure);
			} finally {
				ArrivalReadiness.this.completed(this, result);
			}
		}

		private boolean expired(long now) {
			return this.ttlNanos != 0 && now - this.started >= this.ttlNanos;
		}
	}
}
