package raccoonman.reterraforged.world.worldgen.hydrology.runtime;

import java.util.List;
import java.util.Locale;
import java.util.StringJoiner;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.LongSupplier;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.jetbrains.annotations.Nullable;

import raccoonman.reterraforged.world.worldgen.hydrology.preparation.HeapReservations;

/** One computation attempt. Recall and discovery have no timer. */
public final class LandmassLog implements HeapReservations.RestoreLog {
	private static final Logger LOGGER = LogManager.getLogger("ReTerraForged");

	/** The session that already reports committed files. */
	public interface Sink {
		void computationInfo(String line);
	}

	/** The scheduler assigns this many workers. A zero allowance signals suspension. */
	private record Grant(LandmassPriority priority, int workers) {
		String suffix() { return this.suffix(this.workers, this.workers); }

		String suffix(int least, int most) {
			int low = Math.min(least, this.workers), high = Math.max(most, this.workers);
			return " for=" + this.priority.name().toLowerCase(Locale.ROOT) + " workers=" + low + (low == high ? "" : ".." + high);
		}
	}

	static class Worker extends Thread {
		volatile @Nullable LandmassLog log;
		volatile long held;
		volatile String gaveUp;

		private volatile Grant grant;

		Worker(Runnable body, String name) { super(body, name); }

		// One writer under the scheduler monitor. Only the coordinator formats or emits messages.
		void assigned(LandmassPriority priority, int workers) {
			var previous = this.grant;
			if (workers <= 0) {
				// Who asks can still change while the solve is suspended.
				if (previous == null) return;
				workers = previous.workers;
			}
			if (previous != null && previous.priority == priority && previous.workers == workers) return;
			this.grant = new Grant(priority, workers);
			var active = this.log;
			if (active != null) {
				active.least = Math.min(active.least, workers);
				active.most = Math.max(active.most, workers);
			}
		}
	}

	private final Consumer<String> info;
	private final LongSupplier clock;
	private final String id, location;
	final String shortId;
	private final int attempt;
	private final long started;
	private String mode;
	private String committed;
	private volatile long granted;
	private volatile int least = Integer.MAX_VALUE, most;
	private final boolean announce;
	private Grant initial;
	private long peak, suspended, since, longest;
	private int depth;
	private String cause, longestCause = "none";

	private LandmassLog(LandmassSource.Plan plan, boolean fast, int attempt, long started, LongSupplier clock, LandmassKeeper keeper) {
		this.info = keeper instanceof Sink sink ? sink::computationInfo : LOGGER::info;
		this.clock = clock;
		this.attempt = attempt;
		this.started = started;
		this.mode = fast ? "Quick" : "Full";
		var mask = plan.coarseLand();
		double km2 = (double) mask.size() * mask.spacing() * mask.spacing() / 1_000_000;
		this.shortId = plan.id().substring(0, 8);
		this.id = String.format(Locale.ROOT, "%s (%.4f km²)", this.shortId, km2);
		this.location = this.id + " at " + plan.startBlockX() + ", " + plan.startBlockZ();
		this.announce = km2 >= 1;
	}

	static void begin(LandmassSource.Plan plan, boolean fast, int attempt, long started, LongSupplier clock, LandmassKeeper keeper) {
		var worker = (Worker) Thread.currentThread();
		if (worker.log != null && worker.log.attempt == attempt) {
			if (fast) worker.log.mode = "Full->Quick";
			return;
		}
		// An orphan can need another attempt at a different budget on this same coordinator.
		if (worker.log != null) end("CONFLICT");
		var log = new LandmassLog(plan, fast, attempt, started, clock, keeper);
		worker.log = log;
		log.initial = worker.grant;
		if (log.announce) log.info.accept("REALISTIC landmass " + log.location + " started mode=" + log.mode + " attempt=" + attempt
			+ log.initial.suffix());
	}

	static @Nullable LandmassLog current() {
		return Thread.currentThread() instanceof Worker worker ? worker.log : null;
	}

	@Override
	public void restoreWaiting(long bytes, List<HeapReservations.Blocker> blockers) {
		var priority = ((Worker) Thread.currentThread()).grant.priority;
		var held = new StringJoiner(", ", "[", "]");
		for (var blocker : blockers) {
			String who = blocker.landmassId() == null ? "rank=" + blocker.rank() : blocker.landmassId();
			held.add(who + " heldMiB=" + Math.ceilDiv(blocker.bytes(), 1L << 20));
		}
		this.info.accept("REALISTIC landmass " + this.id + " restore waiting for memory attempt=" + this.attempt
			+ " for=" + priority.name().toLowerCase(Locale.ROOT) + " needMiB=" + Math.ceilDiv(bytes, 1L << 20) + " blockers=" + held);
	}

	@Override
	public void restoreWaitEnded(long nanos, String reason) {
		this.info.accept("REALISTIC landmass " + this.id + " restore wait ended attempt=" + this.attempt
			+ " elapsedMs=" + TimeUnit.NANOSECONDS.toMillis(nanos) + " reason=" + reason);
	}

	/** Keep the exact store message until the writer has given its bytes back. */
	public static void committed(Consumer<String> info, String message) {
		var log = current();
		if (log == null) info.accept(message);
		else log.committed = message;
	}

	// Called under the account monitor, including when a solver worker grows the coordinator's grant.
	void change(long delta) {
		this.granted += delta;
		this.peak = Math.max(this.peak, this.granted);
	}

	/** Recovery can itself release the scheduler slot. Count the enclosing wait only once. */
	public static void memoryWait(boolean entering) {
		var log = current();
		if (log == null) return;
		if (entering) log.suspend("memory", log.clock.getAsLong());
		else log.resume(log.clock.getAsLong());
	}

	/** Time only store lock acquisition on a computation thread, excluding the write and verification. */
	public static long beforeStoreLock() {
		var log = current();
		return log == null ? 0 : log.clock.getAsLong();
	}

	/** Ignore uncontended acquisitions below the log's millisecond resolution. */
	public static void storeLocked(long from) {
		var log = current();
		if (log == null) return;
		long now = log.clock.getAsLong();
		if (now - from >= 1_000_000L) {
			log.suspend("store", from);
			log.resume(now);
		}
	}

	static String idleCause(IdleGenerationGate.Reason reason) {
		return switch (reason) {
			case GAME_PAUSE, MANUAL_PAUSE, DISABLED -> "paused";
			case MEMORY_PRESSURE -> "memory";
			case URGENT_WORK -> "urgent";
			case RENDER_BACKLOG, RENDER_PROBE, RENDER_REGRESSION, RENDER_BACKOFF, RENDER_STUTTER, RENDER_PAUSE, STALE_RENDER -> "frames";
			case CPU_DUTY -> "cpu";
			case WORKER_CAP -> "workers";
			default -> "ticks";
		};
	}

	void suspend(String reason, long now) {
		if (this.depth++ != 0) return;
		this.since = now;
		this.cause = reason;
		if (LOGGER.isDebugEnabled()) LOGGER.debug("REALISTIC landmass {} suspended cause={} heldBytes={}", this.location, reason, this.granted);
	}

	void resume(long now) {
		if (--this.depth != 0) return;
		account(now);
		if (LOGGER.isDebugEnabled()) LOGGER.debug("REALISTIC landmass {} resumed cause={} seconds={}", this.location, this.cause, (now - this.since) / 1e9);
		this.cause = null;
	}

	private void account(long now) {
		long nanos = now - this.since;
		this.suspended += nanos;
		if (nanos > this.longest) {
			this.longest = nanos;
			this.longestCause = this.cause;
		}
	}

	static void end(String result) {
		var log = current();
		if (log == null) return;
		var worker = (Worker) Thread.currentThread();
		worker.log = null;
		long now = log.clock.getAsLong();
		if (log.cause != null) log.account(now);
		String status = switch (result) {
			case "READY", "RECALLED" -> "done";
			case "STORED" -> "stored, not opened";
			case "STOPPED" -> worker.gaveUp == null ? "cancelled" : "given up (" + worker.gaveUp + ")";
			default -> result.startsWith("REFUSED") ? "refused" : "given up";
		};
		String line = log.committed == null ? "REALISTIC landmass " + log.location + " " + status : log.committed + " | " + status + " " + log.id;
		int low = Math.min(log.initial.workers, log.least), high = Math.max(log.initial.workers, log.most);
		log.info.accept(line + String.format(Locale.ROOT,
			" mode=%s attempt=%d active=%.3fs suspended=%.3fs longest=%s/%.3fs peakGrantedBytes=%d endGrantedBytes=%d",
			log.mode, log.attempt, (now - log.started - log.suspended) / 1e9, log.suspended / 1e9,
			log.longestCause, log.longest / 1e9, log.peak, log.granted) + worker.grant.suffix(low, high));
	}
}
