package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.lang.management.ManagementFactory;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;
import java.util.function.BooleanSupplier;
import java.util.function.LongConsumer;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

import javax.management.JMException;
import javax.management.ListenerNotFoundException;
import javax.management.Notification;
import javax.management.NotificationEmitter;
import javax.management.NotificationListener;
import javax.management.ObjectName;
import javax.management.RuntimeErrorException;
import javax.management.openmbean.CompositeData;

import com.sun.management.GarbageCollectionNotificationInfo;
import org.jetbrains.annotations.Nullable;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.LandmassLog;

/**
 * What a memory refusal on the preparation path may do about garbage before it stands. Every memory preflight (geometry, sampling,
 * growth, compute) handles a refusal the same way: {@link #reread}, then the typed refusal when the fresh figure is still short.
 * <p>
 * <b>While the game runs</b> ({@link #shared()}) this never asks for a collection. It waits a short, bounded time for one of the
 * game's own, without a lock and never on the server thread, and then reads free heap again. The only explicit collection is
 * {@link #collectForPlayer}: a player waits, and nothing else can decide about the landmass.
 * <p>
 * <b>Outside a running world</b> ({@link #outsidePlay()}: the world-creation editor, opening a world, importing a bundle) free heap
 * counts garbage nobody has collected yet and nothing guarantees a natural collection, so a refusal may ask for an explicit one.
 * It runs at most once per {@link #INTERVAL_NANOS} for the whole
 * process, plus one early collection inside the interval, no sooner than {@link #FLOOR_NANOS} after the last one, for a
 * request the free heap read right after the last collection would have covered: that request is short of garbage, not of
 * live data. A large release ({@link #noteRelease}: a computation or flood that ended) makes the reading taken at the last
 * collection stale, so the next refusal after one may also collect once, no sooner than the floor. Any other refusal inside the
 * interval normally only reads free heap again. A mandatory ordinary-frame graph allocation in the editor's full solve
 * or a mandatory in-game projection within 20% of its request may ask once inside the floor.
 * Callers ask only after leaving the canonical source's monitor, the
 * overlay's locate lock and the region build lock: a collection never runs while another thread waits on one of them.
 */
public final class AdmissionCollector {
	public static final long INTERVAL_NANOS = TimeUnit.SECONDS.toNanos(30);
	public static final long FLOOR_NANOS = TimeUnit.SECONDS.toNanos(5);
	/** A release at least this large lets the next refusal collect once inside the interval (the floor still applies). */
	public static final long LARGE_RELEASE_BYTES = 64L << 20;
	/** After an explicit collection of the running game: how long its end may take to be announced. */
	private static final long ANNOUNCED_NANOS = TimeUnit.SECONDS.toNanos(2);
	/** The same for the collection before a class histogram, which has ended when the histogram returns. */
	private static final long HISTOGRAM_ANNOUNCED_NANOS = TimeUnit.MILLISECONDS.toNanos(200);
	/** When it is not announced, the JVM is made to collect in other ways for at most this long, in so many steps. */
	static final long PROVOKED_NANOS = TimeUnit.SECONDS.toNanos(10);
	private static final int PROVOKED_STEPS = 500;
	/** The first of so many steps, which take two seconds or longer, asks for the class histogram. The others allocate short-lived arrays. */
	private static final int HISTOGRAM_STEPS = 100;
	/** Too small for G1 to treat it as a humongous object in any heap. */
	private static final int GARBAGE_BYTES = 128 << 10;
	/** A server that has not ticked for this long stands still. */
	static final long STANDSTILL_NANOS = TimeUnit.SECONDS.toNanos(2);
	/** How long a refused admission of the running game waits for a natural collection. */
	static final long NATURAL_WAIT_NANOS = TimeUnit.SECONDS.toNanos(2);
	/** The same for work that holds neither memory nor a lock while it waits. */
	static final long LONG_NATURAL_WAIT_NANOS = TimeUnit.SECONDS.toNanos(10);
	private static final AdmissionCollector SHARED = new AdmissionCollector(System::nanoTime, System::gc, ExplicitGc::watch,
		LockSupport::parkNanos, ClassHistogram::ask, AdmissionCollector::allocate);
	/** Written only, so that no compiler can leave the short-lived arrays out. */
	private static volatile byte @Nullable [] garbageSink;
	private final LongSupplier clock;
	private final Runnable collection;
	private final Supplier<Completion> watch;
	private boolean collected, earlyTaken, releaseNoted;
	private long intervalStart, lastCollection, afterCollection, collections;
	private volatile long confirmed;
	/** Passes the time of a wait; null outside play. */
	private final @Nullable LongConsumer park;
	/** Asks for the class histogram; false when this JVM does not collect for it. */
	private final BooleanSupplier histogram;
	/** Allocates about this many bytes in short-lived arrays. */
	private final LongConsumer garbage;
	private final AdmissionCollector outsidePlay;
	private volatile @Nullable WeakReference<Thread> serverThread;
	private volatile long lastTick;
	/** Under the monitor: the rounds for players, one at a time in the whole program. */
	private boolean roundRuns, roundMade;
	private long lastRoundEnd;
	/** What has made this JVM collect its whole heap in the last round; {@code NOTHING} when no full collection was seen to complete. */
	private enum Trigger { REQUEST, HISTOGRAM, NOTHING }
	private volatile Trigger lastTrigger = Trigger.REQUEST;

	/** Injected collections are synchronous by default. Production uses {@link #shared()}. */
	public AdmissionCollector(LongSupplier nanoClock, Runnable collection) {
		this(nanoClock, collection, () -> () -> true);
	}

	AdmissionCollector(LongSupplier nanoClock, Runnable collection, Supplier<Completion> watch) {
		this.clock = Objects.requireNonNull(nanoClock);
		this.collection = Objects.requireNonNull(collection);
		this.watch = Objects.requireNonNull(watch);
		this.park = null;
		this.histogram = () -> false;
		this.garbage = AdmissionCollector::allocate;
		this.outsidePlay = this;
	}

	/**
	 * The form of a running game.
	 *
	 * @param park passes at most the given nanoseconds of a wait
	 * @param histogram asks for the class histogram, before which the JVM may collect; returns false when this JVM never does
	 * @param garbage allocates about the given bytes in short-lived arrays, to provoke a collection
	 */
	AdmissionCollector(LongSupplier nanoClock, Runnable collection, Supplier<Completion> watch, LongConsumer park, BooleanSupplier histogram,
			LongConsumer garbage) {
		this.clock = Objects.requireNonNull(nanoClock);
		this.collection = Objects.requireNonNull(collection);
		this.watch = Objects.requireNonNull(watch);
		this.park = Objects.requireNonNull(park);
		this.histogram = Objects.requireNonNull(histogram);
		this.garbage = Objects.requireNonNull(garbage);
		this.outsidePlay = new AdmissionCollector(nanoClock, collection, watch);
	}

	/** The collector of the running game. */
	public static AdmissionCollector shared() { return SHARED; }

	/** The form for work no running world waits beside: the world-creation editor, opening a world, importing a bundle. */
	public AdmissionCollector outsidePlay() { return this.outsidePlay; }

	/** Whether ordinary refusals only wait for the game's own collections. */
	public boolean inPlay() { return this.park != null; }

	/** Tells which thread runs the world's ticks. An admission on it reads free heap again but never waits. */
	public void serverThread(Thread thread) {
		this.serverTicked();
		this.serverThread = new WeakReference<>(thread);
	}

	/** Called on every tick of the server, also while its game is paused. */
	public void serverTicked() { this.lastTick = this.clock.getAsLong(); }

	/** Whether the server stands still: its thread is the one that asks, or has not ticked for two seconds. False without a server. */
	public boolean serverStands() {
		var ticking = this.serverThread;
		Thread server = ticking == null ? null : ticking.get();
		return server != null && (server == Thread.currentThread() || server.isAlive() && this.clock.getAsLong() - this.lastTick > STANDSTILL_NANOS);
	}

	/**
	 * Waits for the game's own collections, without a lock, until free heap covers the request, {@code leave} turns true or the time is
	 * over. Returns the last reading, never a figure that was not read.
	 */
	private long awaitNatural(LongSupplier freeHeap, long requiredBytes, long waitNanos, @Nullable BooleanSupplier cancelled,
		BooleanSupplier leave) {
		long deadline = this.clock.getAsLong() + waitNanos;
		var ticking = this.serverThread;
		boolean waits = ticking == null || ticking.get() != Thread.currentThread();
		boolean waiting = false;
		try {
			for (;;) {
				if (cancelled != null) LatticeSampler.checkCancelled(cancelled);
				long free = Math.max(0L, freeHeap.getAsLong());
				long left = deadline - this.clock.getAsLong();
				if (free >= requiredBytes || !waits || left <= 0L || Thread.currentThread().isInterrupted() || leave.getAsBoolean()) return free;
				if (!waiting) {
					LandmassLog.memoryWait(true);
					waiting = true;
				}
				this.park.accept(Math.min(left, TimeUnit.MILLISECONDS.toNanos(25)));
			}
		} finally {
			if (waiting) LandmassLog.memoryWait(false);
		}
	}

	/**
	 * One round of collections for a waiting player, and the only explicit collection while the game runs. The caller has made sure that
	 * only garbage can be in the way of the landmass. It runs on the caller's thread, outside this collector's lock.
	 * <p>
	 * Common server flags make the JVM ignore the request or serve it without a full collection (-XX:+DisableExplicitGC,
	 * -XX:+ExplicitGCInvokesConcurrent). When its end is not announced, the JVM is asked for its class histogram, before which it collects
	 * the whole heap whatever its flags say ({@link ClassHistogram}). It leaves that collection out while another thread compresses data, so
	 * the question is repeated. In between short-lived arrays provoke the game's own collections. Those free little old garbage under G1, but
	 * they are all there is where the histogram does not collect (ZGC, Shenandoah). This goes on for at most {@link #PROVOKED_NANOS} and with
	 * no more than the maximum heap in arrays. It ends early when a full collection is seen to complete, when {@code neededFreeBytes} are
	 * free, and when nobody waits any more.
	 *
	 * @param neededFreeBytes the free heap the refused step needs; {@link Long#MAX_VALUE} when it named no amount
	 * @param waiter who waits now
	 * @return free heap from the confirmed cycle, otherwise the best reading, and whether a full collection was seen to complete; null when no round was allowed now,
	 *         another one runs, or this one was given up because nobody waits any more
	 */
	@Nullable Reading collectForPlayer(LongSupplier freeHeap, long neededFreeBytes, long maxHeapBytes, Supplier<MemoryWaiter> waiter) {
		var asking = waiter.get();
		synchronized (this) {
			if (this.roundRuns || this.untilRoundNanos(asking, Long.MAX_VALUE, false) > 0L) return null;
			this.roundRuns = true;
			this.collections++;
		}
		BooleanSupplier over = () -> !waiter.get().waits();
		long before = 0L, best = 0L, ended;
		boolean completed = false;
		var provoked = Provoked.NOTHING;
		try (var signal = this.watch.get()) {
			before = Math.max(0L, freeHeap.getAsLong());
			// Where only the histogram works, the request is a waste: with ExplicitGCInvokesConcurrent it lasts for a whole concurrent cycle.
			if (this.lastTrigger != Trigger.HISTOGRAM) {
				request(signal);
				// Concurrent explicit cycles on HotSpot finish inside System.gc(). Only delivery is timed, from its return.
				if (signal != null) {
					boolean announce = this.lastTrigger != Trigger.NOTHING || signal.cycleEnded();
					completed = this.awaitCompletion(signal, announce ? ANNOUNCED_NANOS : 0L, over);
				}
			}
			best = completed ? signal.freeAfter(maxHeapBytes, freeHeap) : Math.max(0L, freeHeap.getAsLong());
			if (!completed) {
				provoked = this.provoke(freeHeap, neededFreeBytes, maxHeapBytes, signal, over);
				best = Math.max(best, provoked.freeBytes);
				completed = signal != null && signal.completed();
				if (completed) {
					long earlier = best;
					best = signal.freeAfter(maxHeapBytes, () -> Math.max(earlier, freeHeap.getAsLong()));
				} else if (over.getAsBoolean()) return null;
			}
			this.lastTrigger = !completed ? Trigger.NOTHING : provoked.histograms > 0 ? Trigger.HISTOGRAM : Trigger.REQUEST;
		} finally {
			synchronized (this) {
				this.roundRuns = false;
				this.roundMade = true;
				ended = this.lastRoundEnd = this.clock.getAsLong();
			}
			org.apache.logging.log4j.LogManager.getLogger("ReTerraForged").info(
				"REALISTIC explicit collection: reason={} requiredFreeBytes={} beforeFreeBytes={} afterFreeBytes={} collectionCompleted={} "
					+ "classHistograms={} cutShortBy={}", asking.reason, neededFreeBytes, before, best, completed, provoked.histograms,
				provoked.full == null ? "nothing" : provoked.full);
		}
		return new Reading(best, true, completed, ended);
	}

	/** The time on the clock of this collector, in nanoseconds. */
	long nanoTime() { return this.clock.getAsLong(); }

	/**
	 * @param freeBytes the most free heap that was read
	 * @param histograms how often the class histogram was asked for
	 * @param full what cut the attempt short: even a few arrays did not fit after the JVM had collected for them. The reading stands
	 */
	private record Provoked(long freeBytes, int histograms, @Nullable OutOfMemoryError full) {
		static final Provoked NOTHING = new Provoked(0L, 0, null);
	}

	private Provoked provoke(LongSupplier freeHeap, long neededFreeBytes, long maxHeapBytes, @Nullable Completion signal, BooleanSupplier over) {
		long begun = this.clock.getAsLong(), best = Math.max(0L, freeHeap.getAsLong());
		boolean histogramCollects = signal != null;
		int histograms = 0;
		OutOfMemoryError full = null;
		try {
			for (int step = 0; step < PROVOKED_STEPS && best < neededFreeBytes && this.clock.getAsLong() - begun < PROVOKED_NANOS; step++) {
				if (over.getAsBoolean() || signal != null && signal.completed()) break;
				if (histogramCollects && step % HISTOGRAM_STEPS == 0 && (histogramCollects = this.histogram.getAsBoolean())) {
					histograms++;
					this.awaitCompletion(signal, HISTOGRAM_ANNOUNCED_NANOS, over);
				} else this.garbage.accept(maxHeapBytes / PROVOKED_STEPS);
				best = Math.max(best, freeHeap.getAsLong());
				this.pause(PROVOKED_NANOS / PROVOKED_STEPS);
				best = Math.max(best, freeHeap.getAsLong());
			}
		} catch (OutOfMemoryError failure) {
			full = failure;
		}
		return new Provoked(best, histograms, full);
	}

	private static void allocate(long bytes) {
		try {
			for (long left = bytes; left > 0L; left -= GARBAGE_BYTES) garbageSink = new byte[GARBAGE_BYTES];
		} finally {
			garbageSink = null;
		}
	}

	private void pause(long nanos) {
		if (this.park != null) this.park.accept(nanos);
		else LockSupport.parkNanos(nanos);
	}

	/**
	 * How much longer a wait that has lasted {@code waitedNanos} has to go on before it may ask for a round ({@link #collectForPlayer}), in
	 * nanoseconds; 0 when it may now, {@link Long#MAX_VALUE} when it never may.
	 *
	 * @param hopeless whether the game's own collections suggest that it is no use to wait for them. A chunk of a running server still does
	 */
	synchronized long untilRoundNanos(MemoryWaiter waiter, long waitedNanos, boolean hopeless) {
		if (!waiter.waits()) return Long.MAX_VALUE;
		long grace = hopeless && waiter != MemoryWaiter.CHUNK ? 0L : waiter.graceNanos - waitedNanos;
		// A round without a full collection shows nothing yet, and a server that stands still anyway does not feel the next one.
		boolean harmless = this.lastTrigger == Trigger.NOTHING && waiter.serverStands();
		long interval = !this.roundMade || harmless ? 0L : waiter.intervalNanos - (this.clock.getAsLong() - this.lastRoundEnd);
		return Math.max(0L, Math.max(grace, interval));
	}

	/**
	 * How much longer a refused step of a running computation waits for the game's own collections, in nanoseconds; 0 or less when that
	 * is over.
	 *
	 * @param alone whether nobody else computes or holds memory, so that a round can settle the shortage after the wait
	 */
	long patienceNanos(MemoryWaiter waiter, boolean alone, long waitedNanos) {
		if (waiter == MemoryWaiter.STOPPED) return 0L;
		return alone && waiter.waits() && this.inPlay() ? this.untilRoundNanos(waiter, waitedNanos, false) : INTERVAL_NANOS - waitedNanos;
	}

	/** Only the scheduled solve coordinator can give up its slot at a drained graph boundary. */
	public interface GraphCoordinator {
		void awaitCollection(Runnable wait);
	}

	/**
	 * A wide solve can retire one epoch's flow and request the next inside the collection floor.
	 * Defer its single reread until an already eligible early collection can run. Never wait
	 * under the collector lock, extend the deadline after a competing collection, or grant bytes.
	 * Native graph admission is synchronous between row batches. SharedRowBatches drains
	 * its leaves before returning. A leaf or an unscheduled caller only polls cancellation.
	 */
	void awaitCoveredFloor(long requiredBytes, BooleanSupplier cancelled) {
		if (this.inPlay()) return;
		long last;
		synchronized (this) {
			if (!this.collected || !eligibleForEarlyCollection(requiredBytes)) return;
			last = this.lastCollection;
		}
		if (Thread.currentThread() instanceof GraphCoordinator coordinator && this.clock.getAsLong() - last < FLOOR_NANOS) {
			coordinator.awaitCollection(() -> waitUntilFloor(last, cancelled));
			LatticeSampler.checkCancelled(cancelled);
		} else {
			waitUntilFloor(last, cancelled);
		}
	}

	private void waitUntilFloor(long last, BooleanSupplier cancelled) {
		long remaining;
		while ((remaining = FLOOR_NANOS - (this.clock.getAsLong() - last)) > 0L) {
			LatticeSampler.checkCancelled(cancelled);
			LockSupport.parkNanos(Math.min(remaining, TimeUnit.MILLISECONDS.toNanos(25)));
		}
		LatticeSampler.checkCancelled(cancelled);
	}

	/** Under the collector lock. A large release grants eligibility independently of prior coverage. */
	private boolean eligibleForEarlyCollection(long requiredBytes) {
		return this.releaseNoted || !this.earlyTaken && this.afterCollection >= requiredBytes;
	}

	/**
	 * After a memory refusal of {@code requiredBytes}: the shared collection when one is due, then a fresh reading of free heap.
	 * Concurrent refusals share one collection: a caller that arrives while it runs waits for it, then only reads again.
	 */
	public long reread(LongSupplier freeHeap, long requiredBytes) {
		return measure(freeHeap, requiredBytes, false).available();
	}

	/** {@link #reread(LongSupplier, long)}, which can be stopped and also tells whether a collection for it was seen to complete. */
	Reading reread(LongSupplier freeHeap, long requiredBytes, BooleanSupplier cancelled) {
		return measure(freeHeap, requiredBytes, false, cancelled);
	}

	/**
	 * @param endNanos when the round of {@link #collectForPlayer} ended, on the clock of {@link #nanoTime}. The interval until the next one
	 *        counts from there too. 0 for every other reading
	 */
	record Reading(long available, boolean collectionRequested, boolean collectionCompleted, long endNanos) {
		Reading(long available, boolean collectionRequested, boolean collectionCompleted) {
			this(available, collectionRequested, collectionCompleted, 0L);
		}

		Reading(long available, boolean collectionRequested) { this(available, collectionRequested, false); }
	}

	/** A final projection still has to pass both reservation checks with the new reading. */
	Reading measure(LongSupplier freeHeap, long requiredBytes, boolean finalGraphProjection) {
		return measure(freeHeap, requiredBytes, finalGraphProjection, null);
	}

	/** One last request. Do not follow this with the ordinary throttled reread for the same shortage. */
	Reading collectNearMiss(LongSupplier freeHeap, long requiredBytes, BooleanSupplier cancelled) {
		return measure(freeHeap, requiredBytes, true, cancelled);
	}

	/** A mandatory admission never spends its retry on a throttled raw reread. Concurrent
	 * callers share a completed collection. Repeated impossible requests with no new garbage
	 * or released workspace can use that same result until the existing collection floor. */
	Reading collectForAdmission(LongSupplier freeHeap, long requiredBytes, BooleanSupplier cancelled) {
		if (this.inPlay()) return measure(freeHeap, requiredBytes, true, cancelled);
		long observed = this.confirmed;
		synchronized (this) {
			LatticeSampler.checkCancelled(cancelled);
			if (observed != this.confirmed || this.confirmed != 0 && this.confirmed == this.collections
					&& !this.releaseNoted && this.clock.getAsLong() - this.lastCollection < FLOOR_NANOS
					&& this.afterCollection < requiredBytes) {
				long now = Math.max(0L, freeHeap.getAsLong());
				// Rendering between two profiles can immediately consume a few more
				// bytes. Share only while that churn is smaller than the confirmed gap.
				long gap = Math.min(LARGE_RELEASE_BYTES, requiredBytes - this.afterCollection);
				if (observed != this.confirmed || this.afterCollection - now < gap) return new Reading(now, false, true);
			}
			return collectNearMiss(freeHeap, requiredBytes, cancelled);
		}
	}

	/** Called only after the failed lookup has released its region locks and heap reservation. */
	public long collectForDiscovery(LongSupplier freeHeap, long requiredBytes, BooleanSupplier cancelled) {
		return collectHoldingNothing(freeHeap, requiredBytes, cancelled, () -> false).available();
	}

	/**
	 * {@link #collectForAdmission} for a caller that holds no memory and no lock: in play it can wait longer.
	 *
	 * @param leave ends the wait in play when the caller's place is needed
	 */
	Reading collectHoldingNothing(LongSupplier freeHeap, long requiredBytes, BooleanSupplier cancelled, BooleanSupplier leave) {
		return this.inPlay() ? new Reading(awaitNatural(freeHeap, requiredBytes, LONG_NATURAL_WAIT_NANOS, cancelled, leave), false)
			: collectForAdmission(freeHeap, requiredBytes, cancelled);
	}

	private Reading measure(LongSupplier freeHeap, long requiredBytes, boolean force, @Nullable BooleanSupplier cancelled) {
		if (this.inPlay()) return new Reading(awaitNatural(freeHeap, requiredBytes, NATURAL_WAIT_NANOS, cancelled, () -> false), false);
		synchronized (this) {
			if (cancelled != null) LatticeSampler.checkCancelled(cancelled);
			long now = this.clock.getAsLong();
			boolean regular = !this.collected || now - this.intervalStart >= INTERVAL_NANOS;
			boolean released = this.releaseNoted;
			boolean early = !regular && now - this.lastCollection >= FLOOR_NANOS && eligibleForEarlyCollection(requiredBytes);
			if (regular || early || force) {
				if (regular) this.intervalStart = now;
				// A collection after a release does not use up the interval's covered early collection.
				this.earlyTaken = !regular && (this.earlyTaken || early && !released);
				this.releaseNoted = false;
				this.collected = true;
				this.lastCollection = now;
				this.collections++;
				try (var signal = cancelled == null ? null : this.watch.get()) {
					request(signal);
					boolean completed = signal != null && awaitCompletion(signal, FLOOR_NANOS, () -> {
						LatticeSampler.checkCancelled(cancelled);
						return false;
					});
					this.afterCollection = completed ? signal.freeAfter(Runtime.getRuntime().maxMemory(), freeHeap) : Math.max(0L, freeHeap.getAsLong());
					if (completed) this.confirmed = this.collections;
					return new Reading(this.afterCollection, true, completed);
				}
			}
		}
		return new Reading(Math.max(0L, freeHeap.getAsLong()), false);
	}

	private void request(@Nullable Completion signal) {
		if (signal != null) signal.beforeRequest();
		this.collection.run();
		if (signal != null) signal.afterRequest();
	}

	interface Completion extends AutoCloseable {
		boolean completed();
		default void beforeRequest() {}
		default void afterRequest() {}
		default boolean cycleEnded() { return false; }
		default long freeAfter(long maxHeapBytes, LongSupplier freeHeap) { return Math.max(0L, freeHeap.getAsLong()); }
		@Override default void close() {}
	}

	// Explicit collection can be ignored or concurrent. Do not hold the process-wide
	// collector indefinitely on a VM that never sends the completion notification.
	private boolean awaitCompletion(Completion signal, long waitNanos, BooleanSupplier over) {
		long deadline = this.clock.getAsLong() + waitNanos;
		while (!signal.completed()) {
			if (over.getAsBoolean()) return false;
			long left = deadline - this.clock.getAsLong();
			if (left <= 0L) return false;
			this.pause(Math.min(left, TimeUnit.MILLISECONDS.toNanos(10)));
		}
		return true;
	}

	/**
	 * The class histogram of the JVM. Before HotSpot counts, it collects the whole heap, whatever its flags say about {@code System.gc()}. Only
	 * while a thread is in native code that holds an array, as during compression, it counts without collecting. The JVM stands still for all
	 * of it: up to two seconds were measured for a heap of 2 GB.
	 */
	private static final class ClassHistogram {
		/** Those that collect the whole heap in one pause. ZGC and Shenandoah would only count. */
		private static final Set<String> FULL_COLLECTORS = Set.of("G1 Old Generation", "PS MarkSweep", "MarkSweepCompact");
		private static volatile boolean unavailable;

		/** Returns after the collection and the count, or false at once when this JVM does not collect for it. */
		static boolean ask() {
			if (unavailable) return false;
			Object reason = "its garbage collector does not collect for it";
			try {
				if (ManagementFactory.getGarbageCollectorMXBeans().stream().anyMatch(collector -> FULL_COLLECTORS.contains(collector.getName()))) {
					ManagementFactory.getPlatformMBeanServer().invoke(new ObjectName("com.sun.management:type=DiagnosticCommand"), "gcClassHistogram",
						new Object[] {new String[0]}, new String[] {String[].class.getName()});
					return true;
				}
			} catch (JMException | RuntimeException | LinkageError failure) {
				// The collection comes first. Only the text of some megabytes, which nobody reads, did not fit into the heap.
				if (failure instanceof RuntimeErrorException thrown && thrown.getTargetError() instanceof OutOfMemoryError) return true;
				reason = failure;
			}
			unavailable = true;
			org.apache.logging.log4j.LogManager.getLogger("ReTerraForged").info(
				"REALISTIC explicit collection: the class histogram of this JVM is not used, only short-lived arrays: {}", reason);
			return false;
		}
	}

	/** A young collection or one of the game's own cannot confirm what this class asks for: {@code System.gc()} and the class histogram. */
	static final class ExplicitGc implements Completion, NotificationListener {
		private static final Set<String> CAUSES = Set.of("System.gc()", "Heap Inspection Initiated GC");
		private final List<NotificationEmitter> emitters = new ArrayList<>();
		private volatile boolean completed;
		private final @Nullable ExplicitCycle cycle;

		ExplicitGc(@Nullable ExplicitCycle cycle) { this.cycle = cycle; }

		static @Nullable Completion watch() {
			ExplicitGc watch = null;
			try {
				var collectors = ManagementFactory.getGarbageCollectorMXBeans();
				watch = new ExplicitGc(ExplicitCycle.forCollectors(collectors));
				for (var collector : collectors) {
					if (collector instanceof NotificationEmitter emitter) {
						watch.emitters.add(emitter);
						emitter.addNotificationListener(watch, null, collector.getName());
					}
				}
				if (!watch.emitters.isEmpty()) return watch;
			} catch (RuntimeException | LinkageError unavailable) {
				if (watch != null) watch.close();
			}
			return null;
		}

		@Override public void handleNotification(Notification event, Object handback) {
			if (!GarbageCollectionNotificationInfo.GARBAGE_COLLECTION_NOTIFICATION.equals(event.getType())
				|| !(event.getUserData() instanceof CompositeData data)) return;
			try {
				var info = GarbageCollectionNotificationInfo.from(data);
				if (this.cycle != null) {
					if (info.getGcName().equals(handback)) this.cycle.accept(info);
				} else if (CAUSES.contains(info.getGcCause()) && "end of major GC".equals(info.getGcAction())) {
					this.completed = true;
				}
			} catch (RuntimeException | LinkageError unavailable) {
				// A malformed notification is not proof of a completed collection.
			}
		}

		@Override public void beforeRequest() { if (this.cycle != null) this.cycle.beforeRequest(); }
		@Override public void afterRequest() { if (this.cycle != null) this.cycle.afterRequest(); }
		@Override public boolean cycleEnded() { return this.cycle != null && this.cycle.cycleEnded(); }
		@Override public boolean completed() { return this.cycle == null ? this.completed : this.cycle.completed(); }
		@Override public long freeAfter(long maxHeapBytes, LongSupplier freeHeap) {
			return this.cycle == null ? Completion.super.freeAfter(maxHeapBytes, freeHeap) : this.cycle.freeAfter(maxHeapBytes);
		}

		@Override public void close() {
			for (var emitter : this.emitters) {
				try {
					emitter.removeNotificationListener(this);
				} catch (ListenerNotFoundException | RuntimeException | LinkageError ignored) {
					// Continue detaching the remaining emitters.
				}
			}
		}
	}

	/** How many explicit collections this collector has asked for. */
	public synchronized long collections() { return this.collections; }

	/**
	 * Review A delta: a finished computation or flood (success, failure or cancel) reports what it held. After a large release the
	 * reading taken at the last collection no longer describes the live data, so the next refusal may collect once more.
	 */
	public void noteRelease(long bytes) {
		if (bytes < LARGE_RELEASE_BYTES) return;
		if (this.inPlay()) {
			this.outsidePlay.noteRelease(bytes);
			return;
		}
		synchronized (this) { this.releaseNoted = true; }
	}

	public static long freeHeap() {
		Runtime vm = Runtime.getRuntime();
		return vm.maxMemory() - (vm.totalMemory() - vm.freeMemory());
	}
}
