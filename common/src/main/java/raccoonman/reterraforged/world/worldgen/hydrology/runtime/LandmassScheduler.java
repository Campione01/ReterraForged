package raccoonman.reterraforged.world.worldgen.hydrology.runtime;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.IntSupplier;
import java.util.function.Function;
import java.util.function.LongSupplier;
import java.util.function.Predicate;
import java.util.function.Supplier;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import raccoonman.reterraforged.world.worldgen.hydrology.preparation.AdmissionCollector;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationRefusedException;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.HeapReservations;
import raccoonman.reterraforged.world.worldgen.hydrology.scheduler.HydrologyWorkers;

/**
 * Decides which landmass is computed next, and with how many workers. Every computation of an overlay goes through one of these.
 * <ul>
 * <li>At most {@code concurrency} computations run at a time. With a limit of one, two small exact arrivals can share
 * its waiting worker allowance while the worker and heap limits permit a pair.</li>
 * <li>Of the queued jobs the most urgent {@link LandmassPriority} runs first. Approaches break ties before submission order. A job's
 * priority rises when a waiter joins. An arrival promotion lasts only while its request is live.</li>
 * <li>Legacy jobs stop and restart for waiting work or a pause. Resumable jobs instead yield to any strictly higher priority
 * and suspend their existing body at a drained checkpoint. Only BLOCKING is immune to a pause in that mode.</li>
 * <li>A requested suspension still holds its running slot until the computation's coordinator acknowledges it. Suspended
 * bodies keep their thread and state, and compete with queued jobs by the same priority and submission order.</li>
 * <li>A job someone waits for may use {@code waitingWorkers}; a background job the busy or the idle limit, whichever applies.
 * The allowance of a running job follows a promotion and a change of the limits; whether it takes effect before the job's next
 * start is up to the job.</li>
 * <li>A memory-preflight refusal of a legacy (restartable) job can wait once for a natural GC without holding a computation
 * slot. Only a completed collection can requeue it; the deadline can only deliver the refusal. While a job someone waits for
 * is parked this way, background work neither starts nor keeps the slots it would need. The JVM-wide GC listener is attached
 * by the first refusal and detached when no refusal waits. Resumable jobs never use this wait.</li>
 * <li>A body that ends with {@link Parked} is run again, from its start, once its {@link Room} opens. It has unwound: until then the job
 * holds no thread, slot, lock or memory, and only close or its owner ends the wait. It counts as a parked job above whatever
 * its priority is, because somebody waits for it: a player can ask for a landmass by hand.</li>
 * <li>A background job that holds memory a player waits for can be told to give way ({@link HeapReservations.Holder}). It stops
 * at its next checkpoint, gives its memory back and keeps its place in the queue. A job someone waits for is never stopped this way,
 * and one that is committing always finishes; if a pause holds the first, it runs on until it is done.</li>
 * </ul>
 * Each computation runs on a thread of its own, so nothing here depends on a pool's size. Closing cancels running and
 * suspended bodies, wakes their checkpoints and fails the queued ones; {@link #endWork} before it leaves out those that are nearly done.
 */
final class LandmassScheduler {
	private static final Logger LOGGER = LogManager.getLogger("ReTerraForged");
	private static final AtomicInteger FOREGROUND_SCHEDULERS = new AtomicInteger();
	private static final AtomicReference<Object> SPECULATIVE_OWNER = new AtomicReference<>();
	private static final int MAX_IDLE_JOBS = 64;
	private static final int DEFAULT_THREAD_PRIORITY = Thread.NORM_PRIORITY - 1;

	static final class SpeculationEvicted extends CancellationException {
		SpeculationEvicted() {
			super("Speculative landmass gave its workspace to foreground work");
		}
	}

	/** What a parked job waits for. */
	@FunctionalInterface
	interface Room {
		/** Asked about twice a second on a thread of the scheduler's own, without its lock, until it says to run the body again. */
		boolean open();
	}

	/** Thrown by a body that has unwound and wants to run again once there is room. It never reaches the job's owner. */
	static final class Parked extends RuntimeException {
		private static final long serialVersionUID = 1L;
		private final transient Room room;

		Parked(Room room, Throwable refusal) {
			super("The landmass computation waits for room", refusal, false, false);
			this.room = Objects.requireNonNull(room);
		}
	}

	/**
	 * The work of a job. A legacy body starts over whenever it was stopped. A resumable body is suspended in place instead and only
	 * starts over after it was {@link Parked} or gave its memory to a player's landmass.
	 */
	@FunctionalInterface
	interface Body {
		/**
		 * @throws CancellationException after {@link Run#cancelled} turned true: the run stopped as asked
		 * @throws Exception anything else fails the job
		 */
		void run(Run run) throws Exception;
	}

	/** What a running body may ask and tell. */
	interface Run {
		LandmassPriority priority();

		/** True on close, at the end of all work, or when a legacy run must restart. A resumable pause is not a cancellation. */
		boolean cancelled();

		/** The workers this run may use now. */
		int workers();

		/** Progress clock. Only time spent suspended at a drained checkpoint is excluded. */
		long activeNanos();

		/**
		 * With {@code await == false}, polls without parking: zero asks workers to finish their current task and drain. Only the
		 * body's coordinator may pass true, after all of its worker tasks have drained; it then releases its slot and waits in
		 * place if asked to suspend. A positive result is the current worker allowance. Cancellation throws.
		 */
		int checkpoint(boolean await);

		/** Java thread priority, independent of the landmass's scheduling priority. */
		int threadPriority();

		/** Admits the indivisible durable write after the last cancellable checkpoint. */
		int beginCommit();

		void progress(String stage, double fraction);
	}

	enum State { QUEUED, RUNNING, SUSPENDING, SUSPENDED, WAITING_FOR_GC, DONE }

	private enum Floor { WAITING, DUE }

	final class Job implements Run {
		private final Body body;
		private final Consumer<Throwable> failed;
		private final long sequence;
		private final boolean resumable;
		private final boolean smallArrival;
		private final int threadPriority;
		private volatile LandmassPriority priority;
		private volatile State state = State.QUEUED;
		private volatile boolean stop;
		private volatile int workers;
		private volatile int runs;
		private volatile String stage = "";
		private volatile double fraction;
		private volatile long runningSince;
		private long suspendedSince, pauseSince = Long.MIN_VALUE;
		private volatile long suspendedNanos;
		private volatile LandmassLog.Worker coordinator;
		private AheadBudget ahead;
		private int interruptions;
		private long interruptedBy = -1;
		private long activeStart;
		private boolean yielded;

		boolean approaching() {
			return this.ahead != null && this.ahead.automatic()
				&& (this.priority == LandmassPriority.IDLE || this.priority == LandmassPriority.START_AHEAD);
		}

		boolean canCompete() { return !this.stop && this.floor == null; }
		AheadBudget budget() { return this.ahead; }
		long sequence() { return this.sequence; }

		long held() { return this.coordinator.held; }

		boolean finishing() {
			return this.committing || this.state == State.RUNNING && this.ahead.finishing(wallNanos() - this.suspendedNanos);
		}

		void displace(String reason) {
			// Cross-world starts never take a second scheduler monitor.
			if (!Thread.holdsLock(lock)) {
				var worker = this.coordinator;
				try {
					gcWorker.execute(() -> {
						synchronized (lock) {
							if (worker == this.coordinator && held() > 0 && !finishing()) displace(reason);
						}
					});
				} catch (java.util.concurrent.RejectedExecutionException closed) {
					// Close stops all coordinators.
				}
				return;
			}
			if (this.stop || this.committing || !approaching()) return;
			this.coordinator.gaveUp = reason;
			LandmassScheduler.this.giveWay(this);
		}

		private Thread coordinatorFor(LandmassScheduler scheduler) {
			return scheduler == LandmassScheduler.this && this.priority == LandmassPriority.IDLE ? this.coordinator : null;
		}
		private boolean gcRetryUsed;
		private volatile boolean committing;
		private boolean evicted;
		/** Stopped to give its memory back; it is queued again. */
		private boolean displaced;
		/** A player waits for the memory of this paused job, which another player waits for: the pause does not hold it. */
		private boolean pauseExempt;
		private Floor floor;

		private Job(LandmassPriority priority, int threadPriority, boolean resumable, boolean smallArrival, Body body,
			Consumer<Throwable> failed, long sequence) {
			this.priority = priority;
			this.threadPriority = threadPriority;
			this.resumable = resumable;
			this.smallArrival = smallArrival;
			this.body = body;
			this.failed = failed;
			this.sequence = sequence;
		}

		@Override
		public boolean cancelled() {
			return this.stop;
		}

		@Override
		public int workers() {
			return this.workers;
		}

		@Override
		public long activeNanos() {
			synchronized (LandmassScheduler.this.lock) {
				long now = this.state == State.SUSPENDED ? this.suspendedSince : wallNanos();
				return now - this.suspendedNanos;
			}
		}

		@Override
		public int checkpoint(boolean await) {
			return LandmassScheduler.this.checkpoint(this, await);
		}

		@Override
		public int threadPriority() {
			return this.threadPriority;
		}

		@Override
		public int beginCommit() {
			if (this.priority == LandmassPriority.IDLE) this.checkpoint(true);
			synchronized (LandmassScheduler.this.lock) {
				if (this.stop) throw new CancellationException("The landmass computation was stopped before commit");
				this.committing = true;
				return Math.max(1, this.workers);
			}
		}

		@Override
		public void progress(String stage, double fraction) {
			this.stage = stage;
			this.fraction = Math.clamp(fraction, 0.0, 1.0);
		}

		@Override
		public LandmassPriority priority() {
			return this.priority;
		}

		State state() {
			return this.state;
		}

		boolean running() {
			State current = this.state;
			return !this.stop && (current == State.RUNNING || current == State.SUSPENDING);
		}

		/** How often the body was started; more than once after it was stopped for other work. */
		int runs() {
			return this.runs;
		}

		String stage() {
			return this.stage;
		}

		double fraction() {
			return this.fraction;
		}

		/** Start of the current run on the wall clock, including any later suspension. */
		long runningSince() {
			return this.runningSince;
		}
	}

	private static final long GC_WAIT_MILLIS = 5_000L;
	private static final long ROOM_CHECK_MILLIS = 500L;
	/** Schedulers in which a job someone waits for is parked: no scheduler may give what it waits for to background work. */
	private static final AtomicInteger PARKED_SCHEDULERS = new AtomicInteger();

	private static final class MemoryWait {
		final Job job;
		final Throwable refusal;
		final Map<String, Long> collectionsAtRefusal;
		final long deadlineNanos;
		/** Set for a {@link Parked} job, which has neither a collection to wait for nor a deadline. */
		final Room room;
		ScheduledFuture<?> expiration;

		MemoryWait(Job job, Parked parked) {
			this.job = job;
			this.refusal = parked;
			this.collectionsAtRefusal = Map.of();
			this.deadlineNanos = Long.MAX_VALUE;
			this.room = parked.room;
		}

		MemoryWait(Job job, Throwable refusal, Map<String, Long> collectionsAtRefusal, long waitMillis) {
			this.job = job;
			this.refusal = refusal;
			this.collectionsAtRefusal = collectionsAtRefusal;
			this.deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(waitMillis);
			this.room = null;
		}

		void cancelExpiration() {
			if (this.expiration != null) this.expiration.cancel(false);
		}
	}

	private final Object lock = new Object();
	private final String name;
	private final LongSupplier wallClock;
	private final AtomicInteger threads = new AtomicInteger();
	private final List<Job> queue = new ArrayList<>();
	private final List<Job> running = new ArrayList<>();
	private final List<Job> suspended = new ArrayList<>();
	private volatile List<StartAhead.Player> players = List.of();
	private volatile boolean runningSolves;
	private int startedBodies;
	private final List<MemoryWait> memoryWaits = new ArrayList<>();
	private final Map<String, Long> lastNaturalCollections = new HashMap<>();
	private final ScheduledThreadPoolExecutor gcWorker;
	private final Function<Consumer<NaturalGcNotifications.Completion>, NaturalGcNotifications.Subscription> watch;
	private NaturalGcNotifications.Subscription gcSubscription;
	private int gcRefusals;
	private final long gcWaitMillis;
	private boolean gcWakeQueued, roomCheckQueued;
	private long sequence;
	private int concurrency;
	private int waitingWorkers, busyWorkers, idleWorkers;
	private final int smallArrivalWorkerLimit;
	private boolean sharingSmallArrivalSlot;
	private boolean paused, idle, closed;
	/** Nothing starts any more; true once closed. */
	private boolean ended;
	private boolean countedForeground, countedParked, backgroundHeld;
	private int locatingForeground, admittedIdleWorkers;
	private volatile IntSupplier idleAllowance = () -> 0;
	private IdleGenerationGate.Reason idleReason = IdleGenerationGate.Reason.ELIGIBLE;
	private BooleanSupplier heapPressure = () -> false;

	/**
	 * @param name the prefix of the computation threads' names
	 * @param waitingWorkers workers of a job someone waits for
	 * @param busyWorkers workers of a background job while the game is busy
	 * @param idleWorkers workers of a background job while the game is idle
	 */
	LandmassScheduler(String name, int concurrency, int waitingWorkers, int busyWorkers, int idleWorkers) {
		this(name, concurrency, waitingWorkers, busyWorkers, idleWorkers, System::nanoTime);
	}

	LandmassScheduler(String name, int concurrency, int waitingWorkers, int busyWorkers, int idleWorkers, LongSupplier wallClock) {
		this(name, concurrency, waitingWorkers, busyWorkers, idleWorkers,
			NaturalGcNotifications::watch, GC_WAIT_MILLIS, HydrologyWorkers.capacity(), wallClock);
	}

	LandmassScheduler(String name, int concurrency, int waitingWorkers, int busyWorkers, int idleWorkers, int processWorkerCapacity) {
		this(name, concurrency, waitingWorkers, busyWorkers, idleWorkers,
			NaturalGcNotifications::watch, GC_WAIT_MILLIS, processWorkerCapacity, System::nanoTime);
	}

	LandmassScheduler(String name, int concurrency, int waitingWorkers, int busyWorkers, int idleWorkers,
		Function<Consumer<NaturalGcNotifications.Completion>, NaturalGcNotifications.Subscription> watch, long gcWaitMillis) {
		this(name, concurrency, waitingWorkers, busyWorkers, idleWorkers, watch, gcWaitMillis, HydrologyWorkers.capacity(), System::nanoTime);
	}

	private LandmassScheduler(String name, int concurrency, int waitingWorkers, int busyWorkers, int idleWorkers,
		Function<Consumer<NaturalGcNotifications.Completion>, NaturalGcNotifications.Subscription> watch, long gcWaitMillis,
		int processWorkerCapacity, LongSupplier wallClock) {
		if (concurrency < 1 || waitingWorkers < 1 || busyWorkers < 1 || idleWorkers < 1 || processWorkerCapacity < 1) {
			throw new IllegalArgumentException("At least one landmass is computed at a time, by at least one worker");
		}
		if (gcWaitMillis <= 0L) {
			throw new IllegalArgumentException("A memory retry must have a positive GC deadline");
		}
		this.name = Objects.requireNonNull(name);
		this.wallClock = Objects.requireNonNull(wallClock);
		this.concurrency = concurrency;
		this.waitingWorkers = waitingWorkers;
		this.busyWorkers = busyWorkers;
		this.idleWorkers = idleWorkers;
		this.smallArrivalWorkerLimit = Math.min(waitingWorkers, processWorkerCapacity);
		this.gcWaitMillis = gcWaitMillis;
		this.gcWorker = new ScheduledThreadPoolExecutor(1, task -> {
			Thread thread = new Thread(task, name + "-gc-retry");
			thread.setDaemon(true);
			thread.setPriority(Thread.NORM_PRIORITY - 1);
			return thread;
		});
		this.gcWorker.setRemoveOnCancelPolicy(true);
		this.watch = Objects.requireNonNull(watch);
	}

	/** Monotonic wall time for progress and displayed elapsed time. Deadlines use the system clock directly. */
	long wallNanos() {
		return this.wallClock.getAsLong();
	}

	/**
	 * Queues a job and starts it as soon as its turn comes.
	 *
	 * @param failed told once, on some thread, when the job ends without its body having completed: the body threw, all work was ended,
	 *        or the scheduler was closed
	 */
	Job submit(LandmassPriority priority, Body body, Consumer<Throwable> failed) {
		return this.submit(priority, DEFAULT_THREAD_PRIORITY, body, failed);
	}

	Job submit(LandmassPriority priority, int threadPriority, Body body, Consumer<Throwable> failed) {
		return this.submit(priority, threadPriority, false, false, body, failed);
	}

	/** Opts into in-place suspension; the body must honor the drained-coordinator checkpoint contract. */
	Job submitResumable(LandmassPriority priority, Body body, Consumer<Throwable> failed) {
		return this.submitResumable(priority, DEFAULT_THREAD_PRIORITY, body, failed);
	}

	Job submitResumable(LandmassPriority priority, int threadPriority, Body body, Consumer<Throwable> failed) {
		return this.submit(priority, threadPriority, true, false, body, failed);
	}

	/** Opts a small, exact arrival into sharing the one configured slot with another such arrival. */
	Job submitSmallArrival(boolean resumable, Body body, Consumer<Throwable> failed) {
		return this.submit(LandmassPriority.ARRIVAL, DEFAULT_THREAD_PRIORITY, resumable, true, body, failed);
	}

	private Job submit(LandmassPriority priority, int threadPriority, boolean resumable, boolean smallArrival, Body body,
		Consumer<Throwable> failed) {
		return this.submit(priority, threadPriority, resumable, smallArrival, body, failed, null);
	}

	Job submitAhead(LandmassPriority priority, boolean resumable, AheadBudget ahead, Body body, Consumer<Throwable> failed) {
		if (!this.players.isEmpty()) ahead.sample(this.players);
		return this.submit(priority, DEFAULT_THREAD_PRIORITY, resumable, false, body, failed, ahead);
	}

	private Job submit(LandmassPriority priority, int threadPriority, boolean resumable, boolean smallArrival, Body body,
		Consumer<Throwable> failed, AheadBudget ahead) {
		if (threadPriority < Thread.MIN_PRIORITY || threadPriority > Thread.MAX_PRIORITY) {
			throw new IllegalArgumentException("Not a Java thread priority: " + threadPriority);
		}
		Job job;
		RuntimeException refusal;
		synchronized (this.lock) {
			job = new Job(Objects.requireNonNull(priority), threadPriority, resumable, smallArrival,
				Objects.requireNonNull(body), Objects.requireNonNull(failed), this.sequence++);
			if (!this.ended && (priority != LandmassPriority.IDLE || !this.idleQueueFull())) {
				this.queue.add(job);
				job.ahead = ahead;
				if (ahead != null) this.orderAhead();
				this.dispatch();
				return job;
			}
			job.state = State.DONE;
			refusal = this.ended ? this.endedFailure() : new CancellationException("The idle landmass queue is full");
		}
		failed.accept(refusal);
		return job;
	}

	/** The probe is cheap and never acquires this scheduler's lock. */
	void idleDecisions(Supplier<IdleGenerationGate.Decision> decisions, BooleanSupplier heapPressure) {
		idleAdmission(() -> {
			var decision = decisions.get();
			this.idleReason = decision.reason();
			return decision.workers();
		}, heapPressure);
	}

	void idleAdmission(IntSupplier allowance, BooleanSupplier heapPressure) {
		synchronized (this.lock) {
			this.idleAllowance = Objects.requireNonNull(allowance);
			this.heapPressure = Objects.requireNonNull(heapPressure);
		}
	}

	static boolean foregroundPending() {
		return FOREGROUND_SCHEDULERS.get() > 0;
	}

	// Refresh can run on a tick or a worker thread, not just on the owner itself.
	Thread idleCoordinator() {
		return SPECULATIVE_OWNER.get() instanceof Job job ? job.coordinatorFor(this) : null;
	}

	// Coast walks must not hold the lock a worker needs to drain a batch.
	void approach(Collection<StartAhead.Player> players) {
		this.players = List.copyOf(players);
		List<AheadBudget> samples = new ArrayList<>();
		synchronized (this.lock) {
			for (var jobs : List.of(this.queue, this.running, this.suspended)) {
				for (Job job : jobs) if (job.approaching()) samples.add(job.ahead);
			}
		}
		if (samples.isEmpty()) return;
		for (var sample : samples) sample.sample(players);
		synchronized (this.lock) {
			this.orderAhead();
			this.dispatch();
		}
	}

	private void orderAhead() {
		List<Job> waiting = AheadBudget.order(this.queue, this.suspended, this.running);
		if (waiting.isEmpty()) return;
		if (this.paused || this.ended || foregroundPending()) return;
		for (Job current : this.running) {
			if (this.running.size() >= this.concurrency || current.priority == LandmassPriority.IDLE) this.makeRoom(current, waiting);
		}
		// An idle owner can already be parked between CPU slices.
		if (SPECULATIVE_OWNER.get() instanceof Job owner && this.suspended.contains(owner)) this.makeRoom(owner, waiting);
	}

	private void makeRoom(Job current, List<Job> waiting) {
		if (!current.approaching() || current.committing || current.stop || current.yielded || current.floor != null || current.interruptions >= 2) return;
		Job first = null;
		for (Job job : waiting) {
			if (job == current || job.priority != current.priority) continue;
			if (first == null || job.ahead.rank() < first.ahead.rank()) first = job;
		}
		if (first == null || !current.ahead.shouldYieldTo(first.ahead, current.activeNanos()) || !AutomaticWorkspace.allow(first, false)) return;
		current.interruptions++;
		current.interruptedBy = first.sequence;
		current.yielded = true;
		if (!current.resumable || this.heapPressure.getAsBoolean()) this.restartLater(current);
		else if (current.state == State.SUSPENDED) SPECULATIVE_OWNER.compareAndSet(current, null);
	}

	private void restartLater(Job job) {
		job.displaced = true;
		job.stop = true;
		this.lock.notifyAll();
	}

	static boolean idleWorkRunning() {
		Object owner = SPECULATIVE_OWNER.get();
		// A suspended solve keeps its speculative reservation but runs no batches.
		return owner instanceof Job job ? job.state == State.RUNNING : owner != null;
	}

	static boolean admitIdleLookup(Object lookup) {
		return !foregroundPending() && SPECULATIVE_OWNER.compareAndSet(null, lookup);
	}

	void endIdleLookup(Object lookup) {
		SPECULATIVE_OWNER.compareAndSet(lookup, null);
		this.refreshIdle();
	}

	void foregroundLocation(boolean started) {
		synchronized (this.lock) {
			this.locatingForeground += started ? 1 : -1;
			this.dispatch();
		}
	}

	void refreshIdle() {
		synchronized (this.lock) {
			if (this.closed) return;
			for (Job job : this.suspended) checkPause(job);
			if (this.awaitingWorkspace || this.reclaimSuspendedIdle() || this.currentIdleAllowance() != this.admittedIdleWorkers
				|| this.backgroundHeld != (PARKED_SCHEDULERS.get() > 0)
				|| foregroundPending() && this.idleCoordinator() != null && this.heapPressure.getAsBoolean()
					|| this.admittedIdleWorkers > 0 && SPECULATIVE_OWNER.get() == null && (!this.queue.isEmpty() || !this.suspended.isEmpty())) {
				this.dispatch();
			}
		}
	}

	// Under the lock. A promoted solve can lose its arrival while suspended. Its own
	// reservation may keep every other observer's allowance at zero until it resumes.
	private boolean reclaimSuspendedIdle() {
		if (SPECULATIVE_OWNER.get() != null) return false;
		Job oldest = null;
		for (Job job : this.suspended) {
			if (!job.stop && !job.yielded && job.priority == LandmassPriority.IDLE && (oldest == null || before(job, oldest))) oldest = job;
		}
		return oldest != null && SPECULATIVE_OWNER.compareAndSet(null, oldest);
	}

	private int currentIdleAllowance() {
		return foregroundPending() ? 0 : this.idleAllowance.getAsInt();
	}

	// Under lock. Locators count before they have a canonical plan or a scheduler job.
	private void updateForeground() {
		boolean parked = !this.closed && this.memoryWaits.stream().anyMatch(wait -> wait.room != null || wait.job.priority.waiting());
		boolean present = parked || !this.closed && (this.locatingForeground > 0 || this.queue.stream().anyMatch(job -> job.priority.waiting())
			|| this.running.stream().anyMatch(job -> job.priority.waiting()) || this.suspended.stream().anyMatch(job -> job.priority.waiting()));
		if (present != this.countedForeground) {
			this.countedForeground = present;
			FOREGROUND_SCHEDULERS.addAndGet(present ? 1 : -1);
		}
		if (parked != this.countedParked) {
			this.countedParked = parked;
			PARKED_SCHEDULERS.addAndGet(parked ? 1 : -1);
		}
	}

	private boolean idleQueueFull() {
		return this.queue.stream().filter(job -> job.priority == LandmassPriority.IDLE).count() >= MAX_IDLE_JOBS;
	}

	/** Raises a job's priority; a lower one than it has is ignored. */
	void promote(Job job, LandmassPriority priority) {
		synchronized (this.lock) {
			if (priority.ordinal() >= job.priority.ordinal() || job.state == State.DONE) {
				return;
			}
			boolean wasIdle = job.priority == LandmassPriority.IDLE;
			job.yielded = false;
			job.priority = priority;
			this.updateForeground();
			if (wasIdle) SPECULATIVE_OWNER.compareAndSet(job, null);
			if (job.state == State.RUNNING || job.state == State.SUSPENDING || job.state == State.SUSPENDED) {
				this.assignWorkers(job);
			}
			this.dispatch();
		}
	}

	// Return whether the current body goes on. Eviction prevents another start after preemption or a later GC.
	boolean cancelManual(Job job) {
		NaturalGcNotifications.Subscription idle;
		synchronized (this.lock) {
			if (job.state == State.DONE) return false;
			if (job.committing) return true;
			job.evicted = true;
			if (job.running()) return true;
			job.stop = true;
			if (job.state == State.WAITING_FOR_GC) {
				this.memoryWaits.removeIf(wait -> {
					if (wait.job != job) return false;
					wait.cancelExpiration();
					return true;
				});
			} else if (!this.queue.remove(job)) {
				this.lock.notifyAll();
				return false;
			}
			job.state = State.DONE;
			idle = this.detachIdleGcSubscription();
			this.dispatch();
		}
		if (idle != null) idle.close();
		job.failed.accept(new SpeculationEvicted());
		return false;
	}

	/** How much work a call of {@link #endWork} ended, and how many started jobs go on. */
	record WorkEnd(int ended, int goingOn) {}

	/**
	 * The server stops. A job whose result is being written goes on, and so does a started one that is {@code nearlyDone}; all others end, and
	 * nothing starts afterwards. Called again, it ends those that are no longer nearly done. A job that waited for memory fails with the
	 * refusal it waits with, every other one with {@link LandmassUnavailableException#serverStops}, a started one as soon as its body has returned.
	 *
	 * @param nearlyDone asked under the scheduler's lock
	 */
	WorkEnd endWork(Predicate<Job> nearlyDone) {
		List<Job> dropped;
		List<MemoryWait> waits;
		NaturalGcNotifications.Subscription idle;
		int stopped = 0, goingOn = 0;
		synchronized (this.lock) {
			if (this.closed) return new WorkEnd(0, 0);
			this.ended = true;
			for (var started : List.of(this.running, this.suspended)) {
				for (Job job : started) {
					if (job.stop) continue;
					if (job.committing || nearlyDone.test(job)) {
						goingOn++;
					} else {
						job.stop = true;
						stopped++;
					}
				}
			}
			dropped = new ArrayList<>(this.queue);
			this.queue.clear();
			waits = new ArrayList<>(this.memoryWaits);
			this.memoryWaits.clear();
			for (Job job : dropped) job.state = State.DONE;
			for (MemoryWait waiting : waits) {
				waiting.cancelExpiration();
				waiting.job.state = State.DONE;
			}
			idle = this.detachIdleGcSubscription();
			// A job that goes on may have been asked to make room for one that has ended.
			this.dispatch();
			this.lock.notifyAll();
		}
		if (idle != null) idle.close();
		for (Job job : dropped) job.failed.accept(LandmassUnavailableException.serverStops());
		for (MemoryWait waiting : waits) waiting.job.failed.accept(waiting.room != null ? waiting.refusal.getCause() : waiting.refusal);
		return new WorkEnd(stopped + dropped.size() + waits.size(), goingOn);
	}

	/** Withdraw just the temporary promotion. The flight retains its place and all other requests. */
	void releaseArrival(Job job, LandmassPriority remaining) {
		synchronized (this.lock) {
			if (job.priority != LandmassPriority.ARRIVAL || remaining.waiting() || job.state == State.DONE) return;
			job.priority = remaining;
			if (remaining == LandmassPriority.IDLE && this.running.contains(job)) {
				// Promotion relinquished ownership. If another island took it, drain before competing again.
				SPECULATIVE_OWNER.compareAndSet(null, job);
			}
			this.changed();
		}
	}

	/** Whether background work is held, and the workers it may use while the game is busy and while it is idle. */
	void limits(boolean paused, int busyWorkers, int idleWorkers) {
		if (busyWorkers < 1 || idleWorkers < 1) {
			throw new IllegalArgumentException("A computation has at least one worker");
		}
		synchronized (this.lock) {
			this.paused = paused;
			this.busyWorkers = busyWorkers;
			this.idleWorkers = idleWorkers;
			this.changed();
			if (paused && !this.suspended.isEmpty()) this.lock.notifyAll();
		}
	}

	/** Whether the game is idle: background work then gets the idle workers. */
	void idle(boolean idle) {
		synchronized (this.lock) {
			this.idle = idle;
			this.changed();
		}
	}

	void concurrency(int concurrency) {
		if (concurrency < 1) {
			throw new IllegalArgumentException("At least one landmass is computed at a time");
		}
		synchronized (this.lock) {
			this.concurrency = concurrency;
			this.dispatch();
		}
	}

	int concurrency() {
		synchronized (this.lock) {
			return this.concurrency;
		}
	}

	boolean paused() {
		synchronized (this.lock) {
			return this.paused;
		}
	}

	boolean idle() {
		synchronized (this.lock) {
			return this.idle;
		}
	}

	int running() {
		synchronized (this.lock) {
			return this.running.size();
		}
	}

	int admittedIdleWorkers() {
		synchronized (this.lock) {
			return this.admittedIdleWorkers;
		}
	}

	boolean hasRunningSolves() {
		return this.runningSolves;
	}

	int queued() {
		synchronized (this.lock) {
			return this.queue.size() + this.suspended.size() + this.memoryWaits.size();
		}
	}

	int suspended() {
		synchronized (this.lock) {
			return this.suspended.size();
		}
	}

	LazyFluvialOverlay.ScreenActivity screenActivity(int locating) {
		synchronized (this.lock) {
			int suspended = this.suspended.size(), waiting = this.memoryWaits.size();
			return new LazyFluvialOverlay.ScreenActivity(this.paused, this.idle, this.running.size(), this.queue.size() + suspended + waiting,
				suspended, waiting, locating, this.concurrency, this.busyWorkers, this.idleWorkers, this.waitingWorkers);
		}
	}

	/** Cancels all started bodies, wakes suspended ones and fails queued jobs; nothing starts afterwards. */
	void close() {
		List<Job> dropped;
		NaturalGcNotifications.Subscription detached;
		synchronized (this.lock) {
			if (this.closed) {
				return;
			}
			this.closed = this.ended = true;
			this.updateForeground();
			for (Job job : this.running) {
				job.stop = true;
			}
			for (Job job : this.suspended) {
				job.stop = true;
			}
			dropped = new ArrayList<>(this.queue);
			this.queue.clear();
			for (MemoryWait waiting : this.memoryWaits) {
				waiting.cancelExpiration();
				dropped.add(waiting.job);
			}
			this.memoryWaits.clear();
			for (Job job : dropped) {
				job.state = State.DONE;
			}
			this.lock.notifyAll();
			detached = this.gcSubscription;
			this.gcSubscription = null;
		}
		this.gcWorker.shutdownNow();
		if (detached != null) {
			detached.close();
		}
		for (Job job : dropped) {
			job.failed.accept(closedFailure());
		}
	}

	/** Waits until every started body has returned, including suspended bodies, at most the given time. */
	boolean awaitQuiet(long millis) {
		long deadline = System.nanoTime() + millis * 1_000_000L;
		boolean interrupted = false;
		try {
			synchronized (this.lock) {
				while (this.startedBodies != 0) {
					long left = (deadline - System.nanoTime()) / 1_000_000L;
					if (left <= 0L) {
						return false;
					}
					try {
						this.lock.wait(left);
					} catch (InterruptedException requested) {
						interrupted = true;
					}
				}
				return true;
			}
		} finally {
			if (interrupted) {
				Thread.currentThread().interrupt();
			}
		}
	}

	private static LandmassUnavailableException closedFailure() {
		return new LandmassUnavailableException("The REALISTIC overlay is closed");
	}

	// Under the lock, once ended.
	private LandmassUnavailableException endedFailure() {
		return this.closed ? closedFailure() : LandmassUnavailableException.serverStops();
	}

	private void assignWorkers(Job job) {
		job.workers = this.workersFor(job);
		job.coordinator.assigned(job.priority, job.workers);
	}

	private int workersFor(Job job) {
		LandmassPriority priority = job.priority;
		int allowance = priority == LandmassPriority.IDLE ? this.admittedIdleWorkers
			: priority.waiting() ? this.waitingWorkers : this.idle ? this.idleWorkers : this.busyWorkers;
		if (priority == LandmassPriority.START_AHEAD && job.approaching()) {
			return AheadBudget.workers(AheadBudget.PROCESSORS, Math.min(this.busyWorkers, allowance));
		}
		// Reserve the peer's share from the first arrival until the peer drains, even after both withdraw.
		if (job.smallArrival && this.smallArrivalWorkerLimit >= 2
			&& (priority == LandmassPriority.ARRIVAL || this.sharingSmallArrivalSlot && this.running.contains(job))) {
			return Math.min(allowance, this.smallArrivalWorkerLimit / 2);
		}
		return allowance;
	}

	// A limit changed: running jobs get their new allowance, and the queue is looked at again.
	private void changed() {
		for (Job job : this.running) {
			this.assignWorkers(job);
		}
		for (Job job : this.suspended) {
			this.assignWorkers(job);
		}
		this.dispatch();
	}

	// Whether a job may keep running under the pause.
	private boolean permitted(Job job) {
		if (job.yielded && this.running.contains(job)) return false;
		// A retained reservation can itself close the idle gate. Let its coordinator finish
		// the due collection and admission with zero workers, never grant a terrain batch.
		if (job.priority == LandmassPriority.IDLE) {
			if (this.running.contains(job) && SPECULATIVE_OWNER.get() != job) return false;
			if (this.admittedIdleWorkers == 0 && job.floor != Floor.DUE) return false;
		}
		return !this.paused || job.pauseExempt || (job.resumable ? job.priority == LandmassPriority.BLOCKING : job.priority.waiting());
	}

	// Under the lock. Whether a job may start or resume: background work also waits while a job someone waits for is parked.
	private boolean startable(Job job, boolean backgroundHeld) {
		return !job.stop && job.floor != Floor.WAITING && this.permitted(job) && (!backgroundHeld || job.priority.waiting());
	}

	private boolean canShareSmallArrivalSlot(Job next) {
		if (this.concurrency != 1 || this.running.size() != 1 || this.smallArrivalWorkerLimit < 2
			|| !next.smallArrival || next.priority != LandmassPriority.ARRIVAL) return false;
		Job active = this.running.getFirst();
		return active.smallArrival && active.priority == LandmassPriority.ARRIVAL && !active.stop && this.permitted(active)
			&& !this.heapPressure.getAsBoolean();
	}

	// Under the lock. Parked jobs someone waits for, in serving order: they claim the slots the awaited collection frees.
	private List<Job> parkedWaiting() {
		List<Job> parked = new ArrayList<>();
		for (MemoryWait waiting : this.memoryWaits) {
			if (waiting.job.priority.waiting()) {
				parked.add(waiting.job);
			}
		}
		return parked;
	}

	private static boolean before(Job a, Job b) {
		return a.priority.ordinal() != b.priority.ordinal() ? a.priority.ordinal() < b.priority.ordinal() : a.sequence < b.sequence;
	}

	private static boolean canPreempt(Job next, Job running) {
		return !running.committing && next.priority.ordinal() < running.priority.ordinal()
			&& (running.resumable || next.priority.waiting() && !running.priority.waiting()
				|| next.priority == LandmassPriority.START_AHEAD && running.priority == LandmassPriority.IDLE);
	}

	// Jobs that may take a slot now; a job parked for a GC is never pending.
	private List<Job> pending(boolean backgroundHeld) {
		List<Job> pending = new ArrayList<>(this.queue.size() + this.suspended.size());
		for (Job job : this.queue) {
			if (this.startable(job, backgroundHeld)) {
				pending.add(job);
			}
		}
		for (Job job : this.suspended) {
			if (this.startable(job, backgroundHeld)) {
				pending.add(job);
			}
		}
		pending.sort(Comparator.comparing(Job::priority)
			.thenComparingInt(job -> job.ahead == null ? Integer.MAX_VALUE : job.ahead.rank())
			.thenComparingLong(Job::sequence));
		return pending;
	}

	private boolean awaitingWorkspace;

	// Under the lock, after anything changed.
	private void dispatch() {
		this.updateForeground();
		// Once ended the queue stays empty: only a suspended job that is nearly done can still get a slot.
		if (this.closed) return;
		if (this.concurrency != 1 || this.running.size() < 2) this.sharingSmallArrivalSlot = false;
		this.reclaimSuspendedIdle();
		for (Job job : this.suspended) {
			if (job.yielded && !job.stop && this.heapPressure.getAsBoolean()) this.restartLater(job);
		}
		this.admittedIdleWorkers = this.currentIdleAllowance();
		if (SPECULATIVE_OWNER.get() instanceof Job speculative && !speculative.committing && (this.running.contains(speculative) || this.suspended.contains(speculative))
			&& foregroundPending() && this.heapPressure.getAsBoolean()) {
			speculative.evicted = true;
			speculative.stop = true;
			this.lock.notifyAll();
		}
		for (Job job : this.running) {
			if (!job.committing && (job.priority == LandmassPriority.IDLE || job.smallArrival)) {
				this.assignWorkers(job);
			}
		}
		// Background work started next to a parked job someone waits for would take what the awaited collection frees.
		List<Job> parked = this.parkedWaiting();
		boolean backgroundHeld = this.backgroundHeld = PARKED_SCHEDULERS.get() > 0;
		List<Job> pending = this.pending(backgroundHeld);
		// A job started or resumed by this pass is never asked to yield in the same pass, so a checkpoint's suspension can
		// never be undone and redone inside one hold of the lock.
		List<Job> admitted = new ArrayList<>();
		this.awaitingWorkspace = false;
		for (Job next : pending) {
			if (next.stop) continue;
			boolean extra = this.running.size() >= this.concurrency;
			if (extra && !this.canShareSmallArrivalSlot(next)) break;
			if (!AutomaticWorkspace.allow(next, true)) {
				this.awaitingWorkspace = true;
				continue;
			}
			if (next.priority == LandmassPriority.IDLE && SPECULATIVE_OWNER.get() != next
				&& !SPECULATIVE_OWNER.compareAndSet(null, next)) continue;
			if (extra) this.sharingSmallArrivalSlot = true;
			admitted.add(next);
			next.yielded = false;
			if (this.suspended.remove(next)) {
				next.pauseSince = Long.MIN_VALUE;
				this.assignWorkers(next);
				long now = this.wallNanos();
				next.suspendedNanos += now - next.suspendedSince;
				var log = next.coordinator.log;
				if (log != null) log.resume(now);
				next.state = State.RUNNING;
				this.running.add(next);
				this.runningSolves = true;
				this.lock.notifyAll();
			} else {
				this.queue.remove(next);
				this.start(next);
			}
		}
		// Reserve each future slot once. A request never releases a slot before its body drains or returns. A job parked for
		// a GC claims no slot: what it waits for is memory, and a suspended body keeps its memory.
		List<Job> yielding = new ArrayList<>();
		for (Job job : this.running) {
			if (!job.committing && (job.stop || !this.permitted(job))) {
				yielding.add(job);
			}
		}
		if (this.sharingSmallArrivalSlot) {
			// An existing arrival may be promoted to BLOCKING instead of a new blocking body joining the queue.
			Job first = this.running.getFirst(), second = this.running.getLast();
			if (canPreempt(first, second) && !yielding.contains(second)) yielding.add(second);
			if (canPreempt(second, first) && !yielding.contains(first)) yielding.add(first);
			// Two withdrawals can leave equal background priorities before either body drains.
			if (!first.priority.waiting() && !second.priority.waiting() && yielding.isEmpty()) {
				Job later = before(first, second) ? second : first;
				if (later.committing) later = later == first ? second : first;
				if (!later.committing) yielding.add(later);
			}
		}
		int slots = this.concurrency - this.running.size() + yielding.size();
		for (Job next : this.pending(backgroundHeld)) {
			if (slots <= 0 && !AutomaticWorkspace.allow(next, false)) continue;
			while (slots <= 0) {
				Job victim = null;
				for (Job job : this.running) {
					if (!yielding.contains(job) && !admitted.contains(job) && canPreempt(next, job) && (victim == null || before(victim, job))) {
						victim = job;
					}
				}
				if (victim == null) {
					break;
				}
				yielding.add(victim);
				slots++;
			}
			if (slots > 0) {
				slots--;
			}
		}
		// Even with a free slot, each queued job someone waits for takes one background job's place, and each parked one stops
		// one legacy background job: a stopped legacy body releases its memory for the retry, a suspended one would not.
		int waiting = 0, stopping = yielding.size();
		for (Job job : this.queue) {
			waiting += job.priority.waiting() ? 1 : 0;
		}
		stopping = this.yieldBackground(yielding, admitted, stopping, waiting, false);
		this.yieldBackground(yielding, admitted, stopping, waiting + parked.size(), true);
		for (Job job : this.running) {
			if (job.resumable) {
				job.state = yielding.contains(job) ? State.SUSPENDING : State.RUNNING;
			} else if (yielding.contains(job)) {
				job.stop = true;
			}
		}
	}

	// Under the lock. Adds background victims to yielding until it counts target jobs; returns the new count.
	private int yieldBackground(List<Job> yielding, List<Job> admitted, int stopping, int target, boolean legacyOnly) {
		while (stopping < target) {
			Job victim = null;
			for (Job job : this.running) {
				if (!job.committing && !yielding.contains(job) && !admitted.contains(job) && !job.priority.waiting() && !(legacyOnly && job.resumable)
					&& (victim == null || before(victim, job))) {
					victim = job;
				}
			}
			if (victim == null) {
				break;
			}
			yielding.add(victim);
			stopping++;
		}
		return stopping;
	}

	private int checkpoint(Job job, boolean await) {
		if (job.priority == LandmassPriority.IDLE && job.state == State.RUNNING && this.currentIdleAllowance() != job.workers) {
			this.refreshIdle();
		}
		if (!await || !job.resumable) {
			if (job.stop) {
				throw new CancellationException("The landmass computation was stopped");
			}
			State state = job.state;
			return state == State.SUSPENDING || state == State.SUSPENDED ? 0 : job.workers;
		}
		if (Thread.currentThread() != job.coordinator) {
			throw new IllegalStateException("Only the drained computation coordinator may await a checkpoint");
		}
		synchronized (this.lock) {
			for (;;) {
				if (job.stop) {
					throw new CancellationException("The landmass computation was stopped");
				}
				if (job.state == State.RUNNING) {
					return job.workers;
				}
				if (job.state == State.SUSPENDING) {
					this.suspend(job);
					continue;
				}
				long remaining = checkPause(job);
				if (job.stop) continue;
				try {
					if (remaining == Long.MAX_VALUE) this.lock.wait();
					else TimeUnit.NANOSECONDS.timedWait(this.lock, remaining);
				} catch (InterruptedException interrupted) {
					Thread.currentThread().interrupt();
					throw new CancellationException("The suspended landmass computation was interrupted");
				}
			}
		}
	}

	// Under the lock, after the coordinator has drained the current batch.
	private void suspend(Job job) {
		this.running.remove(job);
		this.runningSolves = !this.running.isEmpty();
		this.suspended.add(job);
		job.suspendedSince = this.wallNanos();
		var log = job.coordinator.log;
		if (log != null) {
			String cause = job.floor == Floor.WAITING ? "memory" : this.paused && !job.pauseExempt ? "paused"
				: job.priority == LandmassPriority.IDLE && !job.yielded && !foregroundPending() && this.admittedIdleWorkers == 0
					? LandmassLog.idleCause(this.idleReason) : "urgent";
			log.suspend(cause, job.suspendedSince);
		}
		job.state = State.SUSPENDED;
		checkPause(job);
		if (job.yielded) SPECULATIVE_OWNER.compareAndSet(job, null);
		this.dispatch();
		this.lock.notifyAll();
	}

	private long checkPause(Job job) {
		if (job.stop || job.floor == Floor.WAITING || job.held() <= (512L << 20)) return Long.MAX_VALUE;
		boolean idle = job.priority == LandmassPriority.IDLE && this.admittedIdleWorkers == 0 && !foregroundPending();
		String cause = idle ? LandmassLog.idleCause(this.idleReason) : "";
		boolean paused = this.paused && !job.pauseExempt || cause.equals("paused") || cause.equals("ticks") || cause.equals("frames");
		if (!paused || !job.approaching() || job.fraction > 2.0 / 3.0) {
			job.pauseSince = Long.MIN_VALUE;
			return Long.MAX_VALUE;
		}
		long now = this.wallNanos();
		if (job.pauseSince == Long.MIN_VALUE) job.pauseSince = now;
		long left = TimeUnit.MINUTES.toNanos(1) - (now - job.pauseSince);
		if (left <= 0) job.displace("long pause");
		return left;
	}

	// Called under the heap account monitor. A chunk may have joined during suspension.
	private static boolean blockingRestore() {
		return Thread.currentThread() instanceof Coordinator coordinator && coordinator.job.priority == LandmassPriority.BLOCKING;
	}

	// A restore holds no workspace after unwinding its lookup. Another solve may
	// need this very slot in order to close a reservation named by the shortage.
	static boolean awaitRestoreRoom(HeapReservations account, HeapReservations.Shortage shortage, long required, LongSupplier freeHeap,
			BooleanSupplier cancelled) {
		var restore = new HeapReservations.Restore(required, freeHeap, LandmassScheduler::blockingRestore, LandmassLog.current());
		return account.awaitRoom(shortage, cancelled, CanonicalLandmassSource.FLOOD_ROOM_WAIT_NANOS, wait -> awaitRestoreRoom(() -> {
			boolean room = wait.getAsBoolean();
			if (cancelled.getAsBoolean()) throw new CancellationException("Landmass computation cancelled");
			return room;
		}), restore);
	}

	private static boolean awaitRestoreRoom(BooleanSupplier wait) {
		return Thread.currentThread() instanceof Coordinator coordinator
			? coordinator.admission.await(wait, false) : wait.getAsBoolean();
	}

	@FunctionalInterface
	private interface AdmissionWait {
		boolean await(BooleanSupplier wait, boolean collection);
	}

	private boolean awaitAdmission(Job job, BooleanSupplier wait, boolean collection) {
		synchronized (this.lock) {
			if (job.stop) throw new CancellationException("The landmass computation was stopped");
			job.floor = Floor.WAITING;
			job.workers = 0;
			this.suspend(job);
		}
		// Keep polling cancellation and revocation on the original clock, outside both locks.
		boolean resume = false;
		try {
			boolean result = wait.getAsBoolean();
			// A timeout can still lead to a fallback solve. Resume it under the normal slot limit.
			resume = true;
			return result;
		} finally {
			synchronized (this.lock) {
				// Only a graph holding its reservation needs the zero-worker collection exception.
				job.floor = resume && collection ? Floor.DUE : null;
				try {
					this.dispatch();
					if (resume) this.checkpoint(job, true);
				} finally {
					job.floor = null;
					if (job.state == State.RUNNING && job.workers == 0) job.state = State.SUSPENDING;
				}
			}
		}
	}

	/**
	 * A player's landmass waits for memory that this job's reservations hold. Every such wait can end: background work is stopped and
	 * queued again, a job someone waits for goes on even through a pause, and a commit never waits for memory of others.
	 */
	private void giveWay(Job job) {
		synchronized (this.lock) {
			if (this.closed || job.stop || job.committing || !this.running.contains(job) && !this.suspended.contains(job)) return;
			if (job.priority.waiting()) {
				if (this.permitted(job)) return;
				job.pauseExempt = true;
				this.dispatch();
				return;
			}
			if (job.priority == LandmassPriority.IDLE && !job.yielded && job.coordinator.gaveUp == null) job.evicted = true;
			else job.displaced = true;
			job.stop = true;
			this.lock.notifyAll();
		}
	}

	/** Whether the job gives its memory back without the slot of another: it has one, it only has to stop, or it can be told to. */
	private static boolean goesOn(Job job, boolean asked) {
		State state = job.state;
		return state == State.RUNNING || state == State.SUSPENDING || job.stop || asked && !job.priority.waiting();
	}

	// The capability belongs to this specific coordinator, never to a worker that
	// borrows the graph callback. Drop the job reference when the thread exits.
	private static final class Coordinator extends LandmassLog.Worker implements AdmissionCollector.GraphCoordinator, HeapReservations.Holder {
		private Job job;
		private AdmissionWait admission;
		private volatile HeapReservations.Holder holder;

		Coordinator(Runnable body, String name, Job job, AdmissionWait admission, HeapReservations.Holder holder) {
			super(body, name);
			this.job = job;
			this.admission = admission;
			this.holder = holder;
		}

		@Override public String landmassId() {
			var active = this.log;
			return active == null ? null : active.shortId;
		}

		@Override public void grantChanged(long delta) {
			this.held += delta;
			var active = this.log;
			if (active != null) active.change(delta);
		}

		@Override public void giveWay() {
			var holder = this.holder;
			if (holder != null) holder.giveWay();
		}

		@Override public boolean goesOn(boolean asked) {
			var holder = this.holder;
			return holder == null || holder.goesOn(asked);
		}

		@Override public void awaitCollection(Runnable wait) {
			if (Thread.currentThread() != this) throw new IllegalStateException("Not the solve coordinator");
			this.admission.await(() -> {
				wait.run();
				return true;
			}, true);
		}

		@Override public void run() {
			try {
				super.run();
			} finally {
				this.job = null;
				this.admission = null;
				this.holder = null;
			}
		}
	}

	private void start(Job job) {
		job.pauseSince = Long.MIN_VALUE;
		job.state = State.RUNNING;
		job.stop = false;
		job.displaced = false;
		job.pauseExempt = false;
		job.workers = this.workersFor(job);
		job.committing = false;
		job.runs++;
		job.stage = "";
		job.fraction = 0.0;
		job.runningSince = this.wallNanos();
		job.activeStart = job.runningSince - job.suspendedNanos;
		this.running.add(job);
		this.runningSolves = true;
		this.startedBodies++;
		String threadName = this.name + "-" + this.threads.incrementAndGet();
		LandmassLog.Worker thread = job.resumable
			? new Coordinator(() -> this.execute(job), threadName, job, (wait, collection) -> this.awaitAdmission(job, wait, collection),
				new HeapReservations.Holder() {
					@Override public void giveWay() { LandmassScheduler.this.giveWay(job); }
					@Override public boolean goesOn(boolean asked) { return LandmassScheduler.goesOn(job, asked); }
				})
			: new LandmassLog.Worker(() -> this.execute(job), threadName);
		job.coordinator = thread;
		thread.assigned(job.priority, job.workers);
		if (job.ahead != null) AutomaticWorkspace.ACTIVE.add(job);
		thread.setDaemon(true);
		thread.setPriority(job.threadPriority);
		thread.start();
	}

	// Count the interrupter's own active time, not time its predecessor spends waiting for an idle gate to reopen.
	private void discountSmallIsland(Job finished) {
		if (finished.ahead == null || finished.activeNanos() - finished.activeStart >= TimeUnit.SECONDS.toNanos(1)) return;
		for (var jobs : List.of(this.suspended, this.queue)) {
			for (Job job : jobs) {
				if (job.interruptedBy == finished.sequence) {
					job.interruptions--;
					job.interruptedBy = -1;
				}
			}
		}
	}

	private void execute(Job job) {
		Throwable failure = null;
		boolean completed = false;
		Map<String, Long> collectionsAtRefusal = Map.of();
		NaturalGcNotifications.Subscription subscription = null;
		try {
			job.body.run(job);
			completed = true;
		} catch (Throwable thrown) {
			failure = thrown;
			// The refusal of a resumable body may come from inside the run. Only the body itself can ask for another run.
			if (!job.resumable && !job.gcRetryUsed && !(thrown instanceof Parked) && memoryRefusal(thrown)) {
				subscription = this.subscribeForRefusal();
				if (subscription != null) {
					// GC-stat times and RuntimeMXBean uptime can use different clock origins.
					// Two bounded limits: the counts are read after the throw, so a collection that completes between the preflight
					// and this read is taken as already seen and the job waits for the next one, at most until the deadline; and
					// any natural collection wakes it, so one that frees little can use up the single retry.
					collectionsAtRefusal = subscription.completedCollections();
				}
			}
		}
		NaturalGcNotifications.Subscription idle;
		synchronized (this.lock) {
			AutomaticWorkspace.ACTIVE.remove(job);
			if (completed) this.discountSmallIsland(job);
			this.running.remove(job);
			this.runningSolves = !this.running.isEmpty();
			this.suspended.remove(job);
			SPECULATIVE_OWNER.compareAndSet(job, null);
			this.startedBodies--;
			if (subscription != null) {
				this.gcRefusals--;
			}
			if (!completed && job.evicted && !this.ended) {
				job.state = State.DONE;
				failure = new SpeculationEvicted();
			} else if (!completed && !this.ended && (!job.resumable || job.displaced) && job.stop && failure instanceof CancellationException) {
				// Stopped for more urgent work or a pause: it keeps its place in the queue and starts over when its turn comes.
				job.state = State.QUEUED;
				job.stop = false;
				this.queue.add(job);
				failure = null;
			} else if (!this.ended && failure instanceof Parked parked) {
				job.state = State.WAITING_FOR_GC;
				job.stop = false;
				job.committing = false;
				this.memoryWaits.add(new MemoryWait(job, parked));
				this.queueRoomCheck();
				failure = null;
			} else if (!this.ended && !collectionsAtRefusal.isEmpty()) {
				this.waitForGc(job, failure, collectionsAtRefusal);
				failure = null;
			} else {
				job.state = State.DONE;
				if (!completed && this.ended && (failure instanceof CancellationException || failure instanceof Parked)) failure = this.endedFailure();
			}
			idle = this.detachIdleGcSubscription();
			this.dispatch();
			this.lock.notifyAll();
		}
		if (idle != null) {
			idle.close();
		}
		if (failure != null) {
			job.failed.accept(failure);
		}
	}

	// Under the lock.
	private void queueRoomCheck() {
		if (this.roomCheckQueued || this.memoryWaits.stream().noneMatch(waiting -> waiting.room != null)) return;
		this.gcWorker.schedule(this::checkRooms, ROOM_CHECK_MILLIS, TimeUnit.MILLISECONDS);
		this.roomCheckQueued = true;
	}

	// The most urgent job is asked first. One whose wait is over goes on at once: the answer for the next can take a round of collections.
	private void checkRooms() {
		try {
			List<MemoryWait> parked = new ArrayList<>();
			synchronized (this.lock) {
				for (MemoryWait waiting : this.memoryWaits) if (waiting.room != null) parked.add(waiting);
				parked.sort((a, b) -> before(a.job, b.job) ? -1 : 1);
			}
			for (MemoryWait waiting : parked) {
				boolean again;
				try {
					again = waiting.room.open();
				} catch (RuntimeException | Error failure) {
					// The body meets the same failure with its own error handling. A job is never lost here.
					LOGGER.warn("Could not check the memory a landmass computation waits for; it is tried again", failure);
					again = true;
				}
				if (again) this.leaveRoom(waiting);
			}
		} catch (RuntimeException | Error failure) {
			LOGGER.warn("Could not check the memory all landmass computations wait for; they are checked again", failure);
		} finally {
			synchronized (this.lock) {
				this.roomCheckQueued = false;
				if (!this.closed) this.queueRoomCheck();
			}
		}
	}

	private void leaveRoom(MemoryWait waiting) {
		synchronized (this.lock) {
			// Cancelled by its owner while its room was asked.
			if (this.closed || !this.memoryWaits.remove(waiting)) return;
			waiting.job.state = State.QUEUED;
			this.queue.add(waiting.job);
			this.dispatch();
		}
	}

	// Attached only while a refusal is being parked or waits: a JVM-wide listener would keep an unclosed scheduler reachable.
	private NaturalGcNotifications.Subscription subscribeForRefusal() {
		synchronized (this.lock) {
			if (this.closed) {
				return null;
			}
			if (this.gcSubscription == null) {
				this.gcSubscription = this.watch.apply(this::naturalGcCompleted);
			}
			if (this.gcSubscription != null) {
				this.gcRefusals++;
			}
			return this.gcSubscription;
		}
	}

	// Under the lock. The caller closes what this returns once it has left the lock.
	private NaturalGcNotifications.Subscription detachIdleGcSubscription() {
		if (this.gcSubscription == null || this.gcRefusals > 0 || !this.memoryWaits.isEmpty()) {
			return null;
		}
		NaturalGcNotifications.Subscription idle = this.gcSubscription;
		this.gcSubscription = null;
		this.lastNaturalCollections.clear();
		return idle;
	}

	private static boolean memoryRefusal(Throwable failure) {
		var refusal = FluvialPreparationRefusedException.find(failure);
		return refusal != null && refusal.kind() == FluvialPreparationRefusedException.Kind.NOT_ENOUGH_MEMORY
			&& failure.getSuppressed().length == 0 && refusal.getSuppressed().length == 0;
	}

	// Under the scheduler lock. A GC completed after the refusal can arrive before this job parks.
	private void waitForGc(Job job, Throwable refusal, Map<String, Long> collectionsAtRefusal) {
		job.gcRetryUsed = true;
		job.stop = false;
		if (this.hasNewNaturalCollection(collectionsAtRefusal)) {
			job.state = State.QUEUED;
			this.queue.add(job);
		} else {
			job.state = State.WAITING_FOR_GC;
			MemoryWait waiting = new MemoryWait(job, refusal, collectionsAtRefusal, this.gcWaitMillis);
			this.memoryWaits.add(waiting);
			waiting.expiration = this.gcWorker.schedule(() -> this.expireMemoryWait(waiting), this.gcWaitMillis, TimeUnit.MILLISECONDS);
		}
	}

	// Under the scheduler lock. A delayed notification for an already-counted collection does not make a retry eligible.
	private boolean hasNewNaturalCollection(Map<String, Long> collectionsAtRefusal) {
		for (var collector : collectionsAtRefusal.entrySet()) {
			if (this.lastNaturalCollections.getOrDefault(collector.getKey(), 0L) > collector.getValue()) {
				return true;
			}
		}
		return false;
	}

	private void naturalGcCompleted(NaturalGcNotifications.Completion completed) {
		synchronized (this.lock) {
			if (this.closed || this.gcSubscription == null
				|| completed.id() <= this.lastNaturalCollections.getOrDefault(completed.collector(), 0L)) {
				return;
			}
			this.lastNaturalCollections.put(completed.collector(), completed.id());
			if (!this.memoryWaits.isEmpty() && !this.gcWakeQueued) {
				this.gcWakeQueued = true;
				// Keep requeueing and dispatch off the JVM notification thread.
				this.gcWorker.execute(this::wakeMemoryWaits);
			}
		}
	}

	private void wakeMemoryWaits() {
		NaturalGcNotifications.Subscription idle;
		synchronized (this.lock) {
			this.gcWakeQueued = false;
			if (this.closed) {
				return;
			}
			long now = System.nanoTime();
			for (var pending = this.memoryWaits.iterator(); pending.hasNext();) {
				MemoryWait waiting = pending.next();
				if (waiting.deadlineNanos - now > 0L && this.hasNewNaturalCollection(waiting.collectionsAtRefusal)) {
					pending.remove();
					waiting.cancelExpiration();
					waiting.job.state = State.QUEUED;
					this.queue.add(waiting.job);
				}
			}
			idle = this.detachIdleGcSubscription();
			this.dispatch();
		}
		if (idle != null) {
			idle.close();
		}
	}

	private void expireMemoryWait(MemoryWait waiting) {
		NaturalGcNotifications.Subscription idle;
		synchronized (this.lock) {
			if (!this.memoryWaits.remove(waiting)) {
				return;
			}
			waiting.job.state = State.DONE;
			idle = this.detachIdleGcSubscription();
			// Background work held for this job may start now.
			this.dispatch();
		}
		if (idle != null) {
			idle.close();
		}
		waiting.job.failed.accept(waiting.refusal);
	}
}
