package raccoonman.reterraforged.world.worldgen.hydrology.runtime;

import java.util.ArrayDeque;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.LongAdder;

/** What a {@link LazyFluvialOverlay} did, for measurements: who waited for which landmass and how long. Never read by the overlay. */
public final class LazyOverlayStats {
	private static final int HISTORY_LIMIT = 4096;

	/**
	 * One thread's wait for one landmass. {@code point} is true when the wait began in a point query (owns, mark, compose,
	 * suppressesLegacyRivers) and false when it began in intersects; {@code started} when this thread's request started the
	 * computation.
	 */
	public record Wait(long landmass, String thread, long nanos, boolean point, boolean started) {
	}

	/**
	 * One step of getting a landmass and how it ended: a start of its computation (the time it had been wanted before this start,
	 * the time of the run; READY, REFUSED kind, DAMAGED kind, STOPPED when the run gave way to more urgent work, UNAVAILABLE), or
	 * a landmass the keeper already had (RECALLED and the others, with the time of the lookup).
	 */
	public record Flight(long landmass, long queuedNanos, long computeNanos, String result) {
	}

	/** One locate call: the thread that paid for it, its duration, and what it named. */
	public record Located(int gridX, int gridZ, String thread, long nanos, int landmasses, int coarseNodes) {
	}

	private static final class History<T> {
		private final ArrayDeque<T> recent = new ArrayDeque<>();
		private long count;

		private synchronized void add(T entry) {
			if (this.recent.size() == HISTORY_LIMIT) this.recent.removeFirst();
			this.recent.addLast(entry);
			this.count++;
		}

		private synchronized List<T> snapshot() {
			return List.copyOf(this.recent);
		}

		private synchronized long count() {
			return this.count;
		}
	}

	private final History<Wait> waits = new History<>();
	private final History<Flight> flights = new History<>();
	private final History<Located> located = new History<>();
	// Keep whole-session totals even after the bounded diagnostic histories roll over.
	private final LongAdder queuedNanos = new LongAdder();
	private final LongAdder waitNanos = new LongAdder();
	private final LongAdder unavailable = new LongAdder();
	private final LongAdder cellsResolved = new LongAdder();
	private final LongAdder cellsResolvedByPoint = new LongAdder();
	private final LongAdder tilePoolResolves = new LongAdder();
	private final LongAdder tilePoolWaits = new LongAdder();
	private final LongAdder contestedBlocks = new LongAdder();
	private final AtomicInteger waiting = new AtomicInteger();
	private final AtomicInteger maxWaiting = new AtomicInteger();
	private final AtomicInteger waitingInIntersects = new AtomicInteger();
	private final AtomicInteger maxWaitingInIntersects = new AtomicInteger();
	private final AtomicInteger computing = new AtomicInteger();
	private final AtomicInteger maxComputing = new AtomicInteger();

	LazyOverlayStats() {
	}

	void waitBegins(boolean point) {
		raise(this.maxWaiting, this.waiting.incrementAndGet());
		if (!point) {
			raise(this.maxWaitingInIntersects, this.waitingInIntersects.incrementAndGet());
		}
	}

	void waitEnds(Wait wait, boolean tilePool) {
		this.waiting.decrementAndGet();
		if (!wait.point()) {
			this.waitingInIntersects.decrementAndGet();
		}
		this.waitNanos.add(wait.nanos());
		this.waits.add(wait);
		if (tilePool) {
			this.tilePoolWaits.increment();
		}
	}

	void flightBegins() {
		raise(this.maxComputing, this.computing.incrementAndGet());
	}

	/** @param ran whether a computation ran, as opposed to a lookup that found the landmass kept */
	void flightEnds(Flight flight, boolean ran) {
		if (ran) {
			this.computing.decrementAndGet();
		}
		this.queuedNanos.add(flight.queuedNanos());
		if ("UNAVAILABLE".equals(flight.result())) this.unavailable.increment();
		this.flights.add(flight);
	}

	public long queuedNanos() { return this.queuedNanos.sum(); }
	public long waitNanos() { return this.waitNanos.sum(); }
	public long unavailable() { return this.unavailable.sum(); }

	void located(Located entry) {
		this.located.add(entry);
	}

	void cellResolved(boolean point, boolean tilePool) {
		this.cellsResolved.increment();
		if (point) {
			this.cellsResolvedByPoint.increment();
		}
		if (tilePool) {
			this.tilePoolResolves.increment();
		}
	}

	void contested() {
		this.contestedBlocks.increment();
	}

	private static void raise(AtomicInteger max, int value) {
		for (int seen = max.get(); value > seen && !max.compareAndSet(seen, value); seen = max.get()) {
		}
	}

	/** Most recent wait records, oldest first. */
	public List<Wait> waits() {
		return this.waits.snapshot();
	}

	/** Most recent flight records, oldest first. */
	public List<Flight> flights() {
		return this.flights.snapshot();
	}

	/** Most recent locate records, oldest first. */
	public List<Located> located() {
		return this.located.snapshot();
	}

	/** Total completed waits for the session. */
	public long waitCount() {
		return this.waits.count();
	}

	/** Total recorded flight results for the session, including recalls. */
	public long flightCount() {
		return this.flights.count();
	}

	/** Total recorded locate calls for the session. */
	public long locatedCount() {
		return this.located.count();
	}

	/** 256-block cells whose landmasses were resolved (each once). */
	public long cellsResolved() {
		return this.cellsResolved.sum();
	}

	/** Of those, cells first resolved by a point query and not by intersects. */
	public long cellsResolvedByPoint() {
		return this.cellsResolvedByPoint.sum();
	}

	/** Cells resolved on a thread of RTF's tile pools: a tile batch reached a cell its intersects had not resolved. */
	public long tilePoolResolves() {
		return this.tilePoolResolves.sum();
	}

	/** Waits for a landmass on a thread of RTF's tile pools. */
	public long tilePoolWaits() {
		return this.tilePoolWaits.sum();
	}

	/** Ownership decisions between two or more computed landmasses (counted per call, not per distinct block). */
	public long contestedBlocks() {
		return this.contestedBlocks.sum();
	}

	/** Most threads waiting for a landmass at one moment. */
	public int maxWaiting() {
		return this.maxWaiting.get();
	}

	/** Most threads waiting at one moment inside intersects: requests for a tile, or a chunk's water plan, guard or shield. */
	public int maxWaitingInIntersects() {
		return this.maxWaitingInIntersects.get();
	}

	/** Most computations running at one moment. */
	public int maxComputing() {
		return this.maxComputing.get();
	}
}
