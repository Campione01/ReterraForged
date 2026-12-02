package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;

import org.jetbrains.annotations.Nullable;

/**
 * One process-wide account for the temporary workspaces of canonical region floods and exact solves.
 * A solve keeps its reservation across worker checkpoints, including in-place suspension.
 * <p>
 * <b>What is reserved.</b> An owner's temporary workspace of at least {@link #FLOOR_BYTES}; each requirement carries headroom
 * for smaller allocations. A flood that waits for another flood reports an empty workspace and reserves nothing.
 * <p>
 * <b>Nothing is counted twice.</b> A lookup reads free heap once, when it begins, and takes {@link #snapshot()} then. What
 * another reservation certainly held allocated at that moment is missing from that reading already; only what it holds beyond
 * that counts against the lookup. For the same reason a requirement that exceeds the reading is not refused outright when the
 * reading plus what the others held in it would cover it: it waits for them.
 * <p>
 * <b>Who gives way.</b> Reservations are ordered by the stamp their owner took when it began ({@link #stamp()}), matching the
 * order in which region floods win each other's tiles. A {@link Shortage} names the workspaces that block an allocation that
 * would otherwise fit. Floods unwind, wait for those workspaces to close ({@link #awaitRoom}), and try once with the same stamp
 * ({@link Shortage#seniority}). A senior flood whose next table growth would not fit beside juniors can revoke their leases.
 * A revoked owner sees the shortage at its next cancellation check ({@link Reservation#revoked}).
 * <p>
 * A reservation is closed when its work ends; its peak is reported to the {@link AdmissionCollector}, whose
 * next refusal may then collect once.
 */
public final class HeapReservations {
	/** A workspace smaller than this is not reserved. */
	public static final long FLOOR_BYTES = 1L << 20;
	private static final HeapReservations SHARED = new HeapReservations(AdmissionCollector.shared(), System::nanoTime,
		Runtime.getRuntime().maxMemory(), AdmissionCollector::freeHeap);
	private final AdmissionCollector collector;
	private final LongSupplier clock;
	private final long headroom;
	private final @Nullable LongSupplier measuredFreeHeap;
	private final List<Reservation> open = new ArrayList<>();
	private long total, peakTotal;
	private final java.util.concurrent.atomic.AtomicLong stamps = new java.util.concurrent.atomic.AtomicLong();
	private volatile Snapshot snapshot = Snapshot.EMPTY;

	public HeapReservations(AdmissionCollector collector) { this(collector, System::nanoTime); }

	/** Tests supply the clock {@link #awaitRoom} measures its bound with. */
	public HeapReservations(AdmissionCollector collector, LongSupplier nanoClock) {
		this(collector, nanoClock, 0L, null);
	}

	HeapReservations(AdmissionCollector collector, LongSupplier nanoClock, long maxHeap, @Nullable LongSupplier measuredFreeHeap) {
		this.collector = Objects.requireNonNull(collector);
		this.clock = Objects.requireNonNull(nanoClock);
		this.headroom = Math.ceilDiv(maxHeap, 5L);
		this.measuredFreeHeap = measuredFreeHeap;
	}

	public static HeapReservations shared() { return SHARED; }

	public synchronized long reserved() { return this.total; }
	public synchronized int live() { return this.open.size(); }
	/** The largest sum of live reservations so far. */
	public synchronized long peakReserved() { return this.peakTotal; }

	/** What the live reservations certainly hold allocated now. */
	public synchronized long settled() {
		long sum = 0;
		for (var reservation : this.open) sum += reservation.settled;
		return sum;
	}

	/** Test hook: the stamps of the live reservations, in the order they were opened. */
	public synchronized List<Long> ranks() {
		List<Long> ranks = new ArrayList<>(this.open.size());
		for (var reservation : this.open) ranks.add(reservation.rank);
		return ranks;
	}

	/** What every non-empty reservation certainly held allocated at this moment; taken together with a free-heap reading. */
	public Snapshot snapshot() { return this.snapshot; }

	/** Whether measured heap use and the unallocated part of current reservations have reached the 80% limit. */
	public boolean underPressure() {
		long pending = this.snapshot.pending;
		return this.measuredFreeHeap != null && this.measuredFreeHeap.getAsLong() - this.headroom <= pending;
	}

	/** A place in the order of seniority, taken when a lookup begins the work it may later reserve heap for; earlier is senior. */
	public long stamp() { return this.stamps.incrementAndGet(); }

	public Reservation open() { return open(stamp()); }

	/** @param stamp the owner's {@link #stamp()} */
	public synchronized Reservation open(long stamp) {
		var reservation = new Reservation(stamp);
		this.open.add(reservation);
		return reservation;
	}

	/**
	 * For a lookup that holds no reservation and whose requirement exceeds its free-heap reading: the shortage to refuse it with.
	 * It names the reservations whose workspaces are missing from that reading when the requirement would fit without them.
	 *
	 * @param stamp the lookup's {@link #stamp()}, or 0 when it has taken none
	 */
	public Shortage refusal(long stamp, long required, long available, Snapshot baseline) { return refusal(null, stamp, required, available, baseline); }

	private synchronized Shortage refusal(@Nullable Reservation self, long stamp, long required, long available, Snapshot baseline) {
		var beside = new Beside(self, stamp, available, baseline);
		Shortage shortage = beside.refusal(required);
		return shortage != null ? shortage : new Shortage(stamp, required, available, beside.seniors + beside.juniors, List.of());
	}

	/**
	 * After a {@link Shortage}: waits until every reservation it names has closed, so the retry runs after the floods that held
	 * the heap, not beside them. False when cancelled, interrupted or after {@code timeoutNanos}.
	 */
	public boolean awaitRoom(Shortage shortage, BooleanSupplier cancelled, long timeoutNanos) {
		long deadline = this.clock.getAsLong() + timeoutNanos;
		synchronized (this) {
			while (shortage.blockers.stream().anyMatch(blocker -> !blocker.closed)) {
				if (cancelled.getAsBoolean() || Thread.currentThread().isInterrupted() || this.clock.getAsLong() >= deadline) return false;
				try {
					this.wait(25);
				} catch (InterruptedException interrupted) {
					Thread.currentThread().interrupt();
					return false;
				}
			}
			return true;
		}
	}

	/** Under the monitor: the reservations that hold something, with what each certainly has allocated. */
	private void publish() {
		int count = 0;
		for (var reservation : this.open) if (reservation.bytes > 0) count++;
		if (count == 0) {
			this.snapshot = Snapshot.EMPTY;
			return;
		}
		var who = new Reservation[count];
		long[] settled = new long[count];
		long pending = 0L;
		int at = 0;
		for (var reservation : this.open) {
			if (reservation.bytes == 0) continue;
			who[at] = reservation;
			settled[at++] = reservation.settled;
			pending += reservation.bytes - reservation.settled;
		}
		this.snapshot = new Snapshot(who, settled, pending);
	}

	/** See {@link #snapshot()}. */
	public static final class Snapshot {
		static final Snapshot EMPTY = new Snapshot(new Reservation[0], new long[0], 0L);
		private final Reservation[] who;
		private final long[] settled;
		private final long pending;

		private Snapshot(Reservation[] who, long[] settled, long pending) {
			this.who = who;
			this.settled = settled;
			this.pending = pending;
		}

		private long settledOf(Reservation reservation) {
			for (int i = 0; i < this.who.length; i++) if (this.who[i] == reservation) return this.settled[i];
			return 0;
		}
	}

	/**
	 * Under the monitor: the other reservations as one requester sees them. {@code alone} is the heap it would have with all of
	 * them gone: its reading plus what they held in it. Seniors and juniors are what they hold now.
	 */
	private final class Beside {
		final long stamp, available, alone;
		long seniors, juniors;
		final List<Reservation> senior = new ArrayList<>(), junior = new ArrayList<>();

		Beside(@Nullable Reservation self, long stamp, long available, Snapshot baseline) {
			this.stamp = stamp;
			long inReading = 0;
			for (var other : open) {
				if (other == self || other.bytes == 0) continue;
				inReading += Math.min(other.bytes, baseline.settledOf(other));
				if (self != null && other.rank > self.rank) {
					this.juniors += other.bytes;
					this.junior.add(other);
				} else {
					this.seniors += other.bytes;
					this.senior.add(other);
				}
			}
			this.available = available;
			this.alone = available > Long.MAX_VALUE - inReading ? Long.MAX_VALUE : available + inReading;
		}

		@Nullable Shortage refusal(long required) {
			if (required > this.alone) return new Shortage(this.stamp, required, this.available, this.seniors + this.juniors, List.of());
			if (required > this.alone - this.seniors) return new Shortage(this.stamp, required, this.available, this.seniors, this.senior);
			// Juniors that have not given way in time: the fallback is to give way to them.
			if (required > this.alone - this.seniors - this.juniors) return new Shortage(this.stamp, required, this.available, this.seniors + this.juniors, this.junior);
			return null;
		}
	}

	public final class Reservation implements AutoCloseable {
		/** bytes: reserved now. settled: the part known to be allocated. */
		private long bytes, settled, peak;
		/** The owner's stamp: a lower one is senior. */
		private final long rank;
		private boolean closed;
		private volatile @Nullable Reservation revokedBy;

		private Reservation(long rank) { this.rank = rank; }

		public long bytes() { synchronized (HeapReservations.this) { return this.bytes; } }

		/**
		 * The owner now needs {@code workspace} bytes, {@code required} with its headroom, against the {@code available} free heap
		 * it read when {@code baseline} was the account's snapshot; the reservation becomes {@code workspace}. Shrinking always
		 * succeeds. Throws {@link Shortage}, keeping the old size, when the growth does not fit or the reservation was revoked.
		 */
		public void admit(long required, long workspace, long available, Snapshot baseline) {
			admitFlood(required, workspace, Math.max(0L, required - workspace), available, baseline);
		}

		/** A flood's fresh heap projection includes its own workspace and the supplied allowance for other allocations. */
		public void admitFlood(long required, long workspace, long allowance, long available, Snapshot baseline) {
			// Under the floor a workspace is none: the requirement's headroom covers it.
			if (workspace < FLOOR_BYTES) workspace = 0;
			synchronized (HeapReservations.this) {
				checkOpen();
				long allocated = workspace == this.bytes ? workspace : Math.min(this.bytes, workspace);
				if (workspace <= this.bytes) {
					resize(workspace, allocated);
					return;
				}
				var beside = checkRoom(required, available, baseline);
				checkProjection(workspace + allowance, allocated);
				resize(workspace, allocated);
				// The next steps of this reservation would not fit beside its juniors: they give way now, before it needs the heap.
				if (required > beside.alone - beside.seniors - beside.juniors - 2 * workspace) {
					for (var other : beside.junior) if (other.revokedBy == null) other.revokedBy = this;
				}
			}
		}

		/**
		 * An exact solve budgets its estimated peak workspace and reports only the part known to be already allocated. The
		 * estimate is kept until the next preflight or close. {@code required} also covers the original free-heap preflight.
		 */
		void admitSolve(long required, long workspace, long allocated, long allowance, long available, Snapshot baseline) {
			if (workspace < FLOOR_BYTES) workspace = 0L;
			allocated = Math.min(allocated, workspace);
			synchronized (HeapReservations.this) {
				checkOpen();
				checkRoom(required, available, baseline);
				checkProjection(workspace + allowance, allocated);
				resize(workspace, allocated);
			}
		}

		private void checkOpen() {
			if (this.closed) throw new IllegalStateException("The heap reservation is closed");
		}

		private Beside checkRoom(long required, long available, Snapshot baseline) {
			var beside = new Beside(this, this.rank, available, baseline);
			var revoked = revoked();
			if (revoked != null) throw revoked;
			Shortage shortage = beside.refusal(required);
			if (shortage != null) throw shortage;
			return beside;
		}

		private void checkProjection(long required, long allocated) {
			if (measuredFreeHeap == null) return;
			long available = measuredFreeHeap.getAsLong() - headroom;
			var beside = new Beside(this, this.rank, available, snapshot);
			Shortage shortage = beside.refusal(required - allocated);
			if (shortage != null) throw shortage;
		}

		/** As {@link HeapReservations#refusal}, for the owner of this reservation, which is not in its own way. */
		public Shortage refusal(long required, long available, Snapshot baseline) { return HeapReservations.this.refusal(this, this.rank, required, available, baseline); }

		private void resize(long workspace, long allocated) {
			if (workspace == this.bytes) {
				if (this.settled != allocated) {
					this.settled = allocated;
					publish();
				}
				return;
			}
			total += workspace - this.bytes;
			if (workspace < this.bytes) HeapReservations.this.notifyAll();
			this.settled = allocated;
			this.bytes = workspace;
			this.peak = Math.max(this.peak, workspace);
			peakTotal = Math.max(peakTotal, total);
			// Empty: it has given way.
			if (workspace == 0) this.revokedBy = null;
			publish();
		}

		/**
		 * The shortage to unwind with when a senior reservation needs the heap this one holds, else null. One volatile read: the
		 * owner asks at every cancellation check.
		 */
		public @Nullable Shortage revoked() {
			var revoker = this.revokedBy;
			if (revoker == null) return null;
			synchronized (HeapReservations.this) {
				if (revoker.closed || revoker.bytes == 0 || this.closed || this.bytes == 0) {
					this.revokedBy = null;
					return null;
				}
				return new Shortage(this.rank, this.bytes, this.bytes, revoker.bytes, List.of(revoker));
			}
		}

		@Override
		public void close() {
			long released;
			synchronized (HeapReservations.this) {
				if (this.closed) return;
				this.closed = true;
				released = this.peak;
				total -= this.bytes;
				this.bytes = 0;
				this.settled = 0;
				open.remove(this);
				publish();
				HeapReservations.this.notifyAll();
			}
			HeapReservations.this.collector.noteRelease(released);
		}
	}

	/** A workspace that does not fit; {@link #othersInTheWay()} when it would fit once the reservations it names have ended. */
	public static final class Shortage extends RuntimeException {
		private static final long serialVersionUID = 1L;
		private final long seniority, required, available, heldByOthers;
		private final transient List<Reservation> blockers;

		Shortage(long seniority, long required, long available, long heldByOthers, List<Reservation> blockers) {
			super(required + " heap bytes needed; " + available + " free, " + heldByOthers + " reserved by other workspaces", null, false, false);
			this.seniority = seniority;
			this.required = required;
			this.available = available;
			this.heldByOthers = heldByOthers;
			this.blockers = List.copyOf(blockers);
		}

		/** The stamp of the owner that was refused, for its retry to keep ({@link HeapReservations#open(long)}); 0 when it had taken none. */
		public long seniority() { return this.seniority; }
		public long required() { return this.required; }
		public long available() { return this.available; }
		public long heldByOthers() { return this.heldByOthers; }
		public boolean othersInTheWay() { return !this.blockers.isEmpty(); }
	}
}
