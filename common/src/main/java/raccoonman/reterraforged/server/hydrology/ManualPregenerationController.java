package raccoonman.reterraforged.server.hydrology;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

import org.jetbrains.annotations.Nullable;

import raccoonman.reterraforged.network.hydrology.HydrologyControlRequest.RequestKey;
import raccoonman.reterraforged.network.hydrology.HydrologyLimits;
import raccoonman.reterraforged.network.hydrology.HydrologySnapshot;
import raccoonman.reterraforged.network.hydrology.HydrologySnapshot.FastMode;
import raccoonman.reterraforged.network.hydrology.HydrologySnapshot.Landmass;
import raccoonman.reterraforged.network.hydrology.HydrologySnapshot.Reason;
import raccoonman.reterraforged.network.hydrology.HydrologySnapshot.RequestState;
import raccoonman.reterraforged.network.hydrology.HydrologySnapshot.State;
import raccoonman.reterraforged.network.hydrology.HydrologyUpdate.Result;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.PregenerationRequests;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.PregenerationRequests.Request;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.LandmassUnavailableException;

/** A world's durable manual requests. One writer owns controls and ticks; the published pending rows are immutable. */
public final class ManualPregenerationController {

	// The control worker gets one slice per server tick. A maximum-radius scan can visit 513 * 513 fine cells.
	private static final long DISCOVERY_SLICE_NANOS = TimeUnit.MILLISECONDS.toNanos(40);
	private static final int AUTOMATIC_RETRIES = 3;
	private static final long FLIGHT_RETRY_NANOS = TimeUnit.SECONDS.toNanos(30);
	private static final long SAVE_RETRY_NANOS = TimeUnit.SECONDS.toNanos(1);

	public interface Store {
		PregenerationRequests load();
		void save(PregenerationRequests requests) throws IOException;
	}

	public interface Planner {
		Scan scan(RequestKey key);
	}

	public interface Scan {
		/** Returns true when discovery is complete. Check the gate between cells and keep the cursor on failure. */
		boolean advance(int maxCells, BooleanSupplier mayContinue);

		/** The complete list, nearest first with a canonical ID tie-break. */
		List<Target> targets();
	}

	/** The status is passive. An offer joins or starts the same flight used by exploration. */
	public record Target(Supplier<Landmass> status, Runnable offer, BooleanSupplier withdraw) {
		public Target(Supplier<Landmass> status, Runnable offer) {
			this(status, offer, () -> status.get().state() == State.COMPUTING);
		}

		@Deprecated
		public Target(Supplier<Landmass> status, Runnable offer, Runnable cancel) {
			this(status, offer, () -> {
				cancel.run();
				return status.get().state() == State.COMPUTING;
			});
		}

		@Deprecated
		public Runnable cancel() {
			return this.withdraw::getAsBoolean;
		}
	}

	public record Outcome(Result code, @Nullable RequestKey key, int affected) {
	}

	public record Pending(int count, List<HydrologySnapshot.Pending> rows) {
		public Pending {
			rows = List.copyOf(rows);
		}
	}

	private final Store store;
	private final Planner planner;
	private final LongSupplier nanoTime;
	private final Map<RequestKey, Entry> requests = new LinkedHashMap<>();
	private PregenerationRequests saved;
	private int unrepresentable;
	private Entry active;
	private Target draining;
	private volatile Pending pending = new Pending(0, List.of());

	public ManualPregenerationController(Store store, Planner planner, LongSupplier nanoTime) {
		this.store = Objects.requireNonNull(store);
		this.planner = Objects.requireNonNull(planner);
		this.nanoTime = Objects.requireNonNull(nanoTime);
	}

	public Outcome enqueue(RequestKey key, Consumer<Outcome> terminal) {
		return this.enqueue(key, FastMode.PRESET, terminal);
	}

	public Outcome enqueue(RequestKey key, FastMode mode, Consumer<Outcome> terminal) {
		if (key.radius() > HydrologyLimits.MAX_RADIUS) {
			return new Outcome(Result.INVALID, key, 0);
		}
		this.ensureLoaded();
		Entry existing = this.requests.get(key);
		if (existing != null) {
			if (mode != FastMode.PRESET && existing.mode != mode) {
				if (!this.save(this.saved.with(stored(key, mode)))) {
					return new Outcome(Result.PERSISTENCE_FAILED, key, 0);
				}
				existing.mode = mode;
				this.publish();
			} else if (existing.retryReason == Reason.NONE) {
				return new Outcome(Result.ALREADY_QUEUED, key, 0);
			}
			existing.failures = 0;
			existing.retryAt = this.nanoTime.getAsLong();
			existing.reported = null;
			existing.terminal = terminal;
			return new Outcome(Result.QUEUED, key, 1);
		}
		if (this.pending.count() >= HydrologyLimits.MAX_NEW_PENDING
			|| this.saved.requests().size() >= PregenerationRequests.MAXIMUM_REQUESTS) {
			return new Outcome(Result.CAPACITY, key, 0);
		}
		if (!this.save(this.saved.with(stored(key, mode)))) {
			return new Outcome(Result.PERSISTENCE_FAILED, key, 0);
		}
		Entry added = new Entry(key, mode);
		added.terminal = terminal;
		this.requests.put(key, added);
		this.publish();
		return new Outcome(Result.QUEUED, key, 1);
	}

	public Outcome cancel(RequestKey key) {
		this.ensureLoaded();
		Entry entry = this.requests.get(key);
		if (entry == null) {
			return new Outcome(Result.NOT_FOUND, key, 0);
		}
		if (!this.save(this.saved.without(stored(key, entry.mode)))) {
			return new Outcome(Result.PERSISTENCE_FAILED, key, 0);
		}
		int admitted = 0;
		if (this.active == entry) {
			Target target = entry.nextTarget();
			if (hasFlight(target)) {
				if (target.withdraw().getAsBoolean()) admitted = 1;
				this.draining = target;
			}
			this.active = null;
		}
		this.requests.remove(key);
		this.publish();
		Outcome outcome = new Outcome(Result.CANCELLED, key, admitted);
		entry.deliver(outcome);
		return outcome;
	}

	public void tick(boolean paused, BooleanSupplier mayContinue) {
		this.ensureLoaded();
		if (!mayContinue.getAsBoolean()) {
			return;
		}
		if (this.draining != null) {
			if (hasFlight(this.draining)) {
				return;
			}
			this.draining = null;
		}
		Entry next = this.active;
		if (next == null) {
			long now = this.nanoTime.getAsLong();
			for (Entry entry : this.requests.values()) {
				if (entry.eligible(now) && (!paused || entry.finished())) {
					next = entry;
					break;
				}
			}
		}
		if (next != null) {
			Outcome outcome = this.advance(next, paused, mayContinue);
			this.publish();
			if (outcome != null) {
				next.deliver(outcome);
			}
		}
	}

	public Pending pending() {
		return this.pending;
	}

	void ensureLoaded() {
		if (this.saved != null) {
			return;
		}
		PregenerationRequests loaded = this.store.load();
		for (Request request : new LinkedHashSet<>(loaded.requests())) {
			if (withinWorld(request.x()) && withinWorld(request.z())) {
				RequestKey key = new RequestKey(request.x(), request.z(), request.radiusBlocks());
				this.requests.put(key, new Entry(key, request.mode()));
			} else {
				// These legacy rows cannot be represented on the wire. Retain them in the file and in the count.
				this.unrepresentable++;
			}
		}
		this.saved = loaded;
		this.publish();
	}

	private boolean save(PregenerationRequests next) {
		try {
			this.store.save(next);
		} catch (IOException | SecurityException failure) {
			return false;
		}
		this.saved = next;
		return true;
	}

	private @Nullable Outcome advance(Entry entry, boolean paused, BooleanSupplier mayContinue) {
		try {
			if (entry.targets == null) {
				entry.retryReason = Reason.NONE;
				if (entry.scan == null) {
					entry.scan = this.planner.scan(entry.key);
				}
				// Let cheap cells share the slice. A waiting control still takes precedence at every cell boundary.
				long started = this.nanoTime.getAsLong();
				if (!entry.scan.advance(Integer.MAX_VALUE, () -> mayContinue.getAsBoolean()
					&& this.nanoTime.getAsLong() - started < DISCOVERY_SLICE_NANOS)) {
					return null;
				}
				entry.targets = List.copyOf(entry.scan.targets());
				entry.scan = null;
				entry.resetRetry();
			}
			if (!mayContinue.getAsBoolean()) {
				return null;
			}
		} catch (RuntimeException failure) {
			this.active = null;
			return this.defer(entry, failureReason(failure), Result.RETRY_PENDING, FLIGHT_RETRY_NANOS);
		}
		if (!entry.finished()) {
			Outcome stalled;
			try {
				stalled = this.observe(entry, paused, mayContinue);
			} catch (RuntimeException failure) {
				stalled = this.retryTarget(entry, failureReason(failure));
			}
			if (!entry.finished()) {
				return stalled;
			}
		}
		if (!this.save(this.saved.without(stored(entry.key, entry.mode)))) {
			return this.defer(entry, Reason.IO_ERROR, Result.PERSISTENCE_FAILED, SAVE_RETRY_NANOS);
		}
		this.requests.remove(entry.key);
		return entry.completion();
	}

	private @Nullable Outcome observe(Entry entry, boolean paused, BooleanSupplier mayContinue) {
		Target target = entry.nextTarget();
		Landmass row = target.status().get();
		State state = row.state();
		switch (state) {
			case READY, REFUSED -> {
				entry.settle(state == State.REFUSED);
				this.active = null;
			}
			case QUEUED, COMPUTING -> {
				if (this.active != entry) {
					if (paused || !mayContinue.getAsBoolean()) {
						return null;
					}
					// Register manual demand once even when automatic work started the flight.
					target.offer().run();
				}
				this.follow(entry);
			}
			case UNCOMPUTED, DAMAGED, TEMPORARILY_UNAVAILABLE -> {
				// A temporary failure can predate manual demand. Charge it only after we joined or started the flight.
				if (this.active == entry || state == State.DAMAGED && entry.retryReason == Reason.NONE) {
					Reason reason = row.reason() == Reason.NONE ? Reason.NOT_AVAILABLE : row.reason();
					return this.retryTarget(entry, reason);
				}
				if (!paused && mayContinue.getAsBoolean()) {
					target.offer().run();
					this.active = entry;
					entry.retryReason = Reason.NONE;
					Landmass offered = target.status().get();
					// The keeper can verify and recall a committed target synchronously, without a computation attempt.
					if (offered.state() == State.QUEUED || offered.state() == State.COMPUTING
						|| offered.state() == State.READY && offered.startedAtMillis() >= 0) {
						entry.followedFlight = true;
					}
				}
			}
		}
		return null;
	}

	private void follow(Entry entry) {
		this.active = entry;
		entry.followedFlight = true;
		entry.retryReason = Reason.NONE;
	}

	private @Nullable Outcome retryTarget(Entry entry, Reason reason) {
		this.active = null;
		if (entry.failures >= AUTOMATIC_RETRIES) {
			// Exhaustion fails only this target in this request. Exploration may still recover it.
			entry.settle(true);
			return null;
		}
		return this.defer(entry, reason, Result.RETRY_PENDING, FLIGHT_RETRY_NANOS);
	}

	private @Nullable Outcome defer(Entry entry, Reason reason, Result result, long initialDelay) {
		entry.retryReason = reason;
		entry.failures++;
		if (entry.failures <= AUTOMATIC_RETRIES) {
			entry.retryAt = this.nanoTime.getAsLong() + (initialDelay << (entry.failures - 1));
		}
		if (entry.reported == result) {
			return null;
		}
		entry.reported = result;
		return new Outcome(result, entry.key, entry.settled - entry.refused);
	}

	private void publish() {
		List<HydrologySnapshot.Pending> rows = new ArrayList<>(HydrologyLimits.MAX_PENDING_ROWS);
		for (Entry entry : this.requests.values()) {
			if (rows.size() == HydrologyLimits.MAX_PENDING_ROWS) {
				break;
			}
			rows.add(entry.row());
		}
		this.pending = new Pending(this.requests.size() + this.unrepresentable, rows);
	}

	private static boolean withinWorld(int block) {
		return block >= -HydrologyLimits.WORLD_LIMIT && block <= HydrologyLimits.WORLD_LIMIT;
	}

	private static Request stored(RequestKey key, FastMode mode) {
		return new Request(key.x(), key.z(), key.radius(), mode);
	}

	private static boolean hasFlight(Target target) {
		try {
			State state = target.status().get().state();
			return state == State.QUEUED || state == State.COMPUTING;
		} catch (RuntimeException failure) {
			return false;
		}
	}

	private static Reason failureReason(RuntimeException failure) {
		if (failure instanceof LandmassUnavailableException unavailable && unavailable.memoryRefusal()) {
			return Reason.NOT_ENOUGH_MEMORY;
		}
		if (failure.getCause() instanceof IOException) {
			return Reason.IO_ERROR;
		}
		return Reason.NOT_AVAILABLE;
	}

	private static final class Entry {
		final RequestKey key;
		FastMode mode;
		Consumer<Outcome> terminal;
		Scan scan;
		List<Target> targets;
		int settled;
		int refused;
		boolean followedFlight;
		Reason retryReason = Reason.NONE;
		int failures;
		long retryAt;
		Result reported;

		Entry(RequestKey key, FastMode mode) {
			this.key = key;
			this.mode = mode;
		}

		boolean eligible(long now) {
			return this.key.radius() <= HydrologyLimits.MAX_RADIUS && (this.retryReason == Reason.NONE
				|| this.failures <= AUTOMATIC_RETRIES && now - this.retryAt >= 0);
		}

		boolean finished() {
			return this.targets != null && this.settled == this.targets.size();
		}

		Target nextTarget() {
			return this.targets.get(this.settled);
		}

		void settle(boolean unavailable) {
			this.settled++;
			if (unavailable) {
				this.refused++;
			}
			this.resetRetry();
		}

		void resetRetry() {
			this.failures = 0;
			this.retryReason = Reason.NONE;
		}

		Outcome completion() {
			Result result = this.settled == 0 ? Result.NO_OWNED_LAND : this.refused != 0 ? Result.UNAVAILABLE
				: this.followedFlight ? Result.APPLIED : Result.ALREADY_COMMITTED;
			return new Outcome(result, this.key, this.settled - this.refused);
		}

		HydrologySnapshot.Pending row() {
			Reason reason = this.key.radius() > HydrologyLimits.MAX_RADIUS ? Reason.CAPACITY : this.retryReason;
			RequestState state = reason != Reason.NONE ? RequestState.RETRY_PENDING : this.targets != null ? RequestState.ACTIVE
				: this.scan != null ? RequestState.DISCOVERING : RequestState.QUEUED;
			int matched = this.targets == null ? 0 : this.targets.size();
			return new HydrologySnapshot.Pending(this.key, state, reason, matched, this.settled, this.mode);
		}

		void deliver(Outcome outcome) {
			if (this.terminal != null) {
				try {
					this.terminal.accept(outcome);
				} catch (RuntimeException failure) {
					// Feedback cannot change the saved outcome of the request.
				}
			}
		}
	}
}
