package raccoonman.reterraforged.world.worldgen.hydrology.runtime;

import java.util.ArrayDeque;
import java.util.Arrays;

import org.jetbrains.annotations.Nullable;

import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.LandmassWorldSettings;

/** Tick headroom and aggregate worker CPU accounting for one idle generation lane. */
public final class IdleGenerationGate {
	public static final int REQUIRED_TICKS = 40;
	private static final int P95_INDEX = (REQUIRED_TICKS * 95 + 99) / 100 - 1;
	private static final long SECOND_NANOS = 1_000_000_000L;
	private static final long NORMAL_TICK_NANOS = 50_000_000L;
	private static final int WITHDRAW_MARGIN_MSPT = 10;

	private final long[] samples = new long[REQUIRED_TICKS];
	private final long[] sortedSamples = new long[REQUIRED_TICKS];
	private int sampleCount;
	private int nextSample;
	private boolean hasTick;
	private long lastTickId;
	private long lastTickAt;
	private long lastTickNanos;
	private long pendingPeakNanos = -1;
	private long p95TickNanos = -1;
	private long targetTickNanos = NORMAL_TICK_NANOS;
	private long startThreshold = -1;
	private boolean headroom;

	private final ArrayDeque<CpuCharge> charges = new ArrayDeque<>();
	private long chargedCpuNanos;
	private long totalChargedCpuNanos;

	/** Records the raw duration of one completed tick. Times are from the same monotonic clock as {@link #evaluate}. */
	public synchronized void completedTick(long tickId, long completedAtNanos, long rawTickNanos) {
		long elapsed = completedAtNanos - this.lastTickAt;
		if (rawTickNanos < 0 || (this.hasTick && (tickId <= this.lastTickId || elapsed < 0))) {
			return;
		}
		if (this.hasTick && stale(elapsed, this.targetTickNanos)) {
			this.clearSamples();
		}
		this.hasTick = true;
		this.lastTickId = tickId;
		this.lastTickAt = completedAtNanos;
		this.lastTickNanos = rawTickNanos;
		this.samples[this.nextSample] = rawTickNanos;
		this.nextSample = (this.nextSample + 1) % REQUIRED_TICKS;
		this.sampleCount = Math.min(REQUIRED_TICKS, this.sampleCount + 1);
		this.pendingPeakNanos = Math.max(this.pendingPeakNanos, rawTickNanos);
	}

	public Decision evaluate(long nowNanos, LandmassWorldSettings settings, boolean serverPaused, boolean memoryPressure, boolean urgentWork,
		int workerCap) {
		return this.evaluate(nowNanos, settings, serverPaused, memoryPressure, urgentWork, workerCap, NORMAL_TICK_NANOS);
	}

	/**
	 * Uses current execution inputs and the combined platform and telemetry worker cap. A configured worker count of zero uses the cap.
	 * The tick target is the nominal tick period (50 ms at 20 TPS).
	 */
	public Decision evaluate(long nowNanos, LandmassWorldSettings settings, boolean serverPaused, boolean memoryPressure,
		boolean urgentWork, int workerCap, long targetTickNanos) {
		return this.evaluate(nowNanos, settings, serverPaused, memoryPressure, urgentWork, workerCap, targetTickNanos, null);
	}

	synchronized Decision evaluate(long nowNanos, LandmassWorldSettings settings, boolean serverPaused, boolean memoryPressure,
		boolean urgentWork, int workerCap, long targetTickNanos, @Nullable Reason renderHold) {
		this.expireCharges(nowNanos);
		int workers = Math.max(0, workerCap);
		if (settings.idleWorkers() > 0) {
			workers = Math.min(workers, settings.idleWorkers());
		}
		long allowance = (SECOND_NANOS / 100) * settings.idleCpuDutyPercent() * workers;
		long remaining = Math.max(0, allowance - this.chargedCpuNanos);

		if (settings.paused() || serverPaused || !settings.idleGenerationEnabled()) {
			this.clearSamples();
			Reason reason = settings.paused() ? Reason.MANUAL_PAUSE : serverPaused ? Reason.GAME_PAUSE : Reason.DISABLED;
			return new Decision(0, remaining, reason, this.p95TickNanos);
		}

		Reason tickReason = this.tickHeadroom(nowNanos, settings.idleTargetMspt(), targetTickNanos);
		Reason reason;
		if (urgentWork) {
			reason = Reason.URGENT_WORK;
		} else if (memoryPressure) {
			reason = Reason.MEMORY_PRESSURE;
		} else if (tickReason != Reason.ELIGIBLE) {
			reason = tickReason;
		} else if (renderHold != null) {
			reason = renderHold;
		} else if (workers == 0) {
			reason = Reason.WORKER_CAP;
		} else if (remaining == 0) {
			reason = Reason.CPU_DUTY;
		} else {
			return new Decision(workers, remaining, Reason.ELIGIBLE, this.p95TickNanos);
		}
		return new Decision(0, remaining, reason, this.p95TickNanos);
	}

	/** Charges actual CPU nanoseconds summed across workers for a completed idle slice. */
	public synchronized void chargeCpu(long nowNanos, long cpuNanos) {
		if (cpuNanos <= 0) {
			return;
		}
		CpuCharge latest = this.charges.peekLast();
		if (latest != null && nowNanos - latest.atNanos() < 0) {
			// Two workers can get their timestamps before acquiring this monitor in the opposite order.
			nowNanos = latest.atNanos();
		}
		this.expireCharges(nowNanos);
		this.charges.addLast(new CpuCharge(nowNanos, cpuNanos));
		this.chargedCpuNanos += cpuNanos;
		this.totalChargedCpuNanos += cpuNanos;
	}

	synchronized long totalChargedCpuNanos() {
		return this.totalChargedCpuNanos;
	}

	private Reason tickHeadroom(long nowNanos, int targetMspt, long targetTickNanos) {
		if (targetTickNanos <= 0) {
			this.clearSamples();
			return Reason.STALE_TICK;
		}
		this.targetTickNanos = targetTickNanos;
		if (!this.hasTick) {
			return Reason.INSUFFICIENT_SAMPLES;
		}
		long age = nowNanos - this.lastTickAt;
		if (age < 0) {
			return Reason.STALE_TICK;
		}
		if (stale(age, targetTickNanos)) {
			this.clearSamples();
			return Reason.STALE_TICK;
		}
		if (this.sampleCount < REQUIRED_TICKS) {
			return Reason.INSUFFICIENT_SAMPLES;
		}

		long peak = this.pendingPeakNanos;
		this.pendingPeakNanos = -1;
		if (peak >= 0) {
			System.arraycopy(this.samples, 0, this.sortedSamples, 0, REQUIRED_TICKS);
			Arrays.sort(this.sortedSamples);
			this.p95TickNanos = this.sortedSamples[P95_INDEX];
		}
		long start = Math.round(targetTickNanos * (targetMspt / 50.0));
		long withdraw = Math.round(targetTickNanos * ((targetMspt + (double) WITHDRAW_MARGIN_MSPT) / 50.0));
		boolean thresholdChanged = start != this.startThreshold;
		this.startThreshold = start;
		if (this.headroom && peak >= withdraw) {
			this.headroom = false;
		} else if (!this.headroom || thresholdChanged) {
			this.headroom = (peak >= 0 || thresholdChanged) && this.lastTickNanos < withdraw && this.p95TickNanos <= start;
		}
		return this.headroom ? Reason.ELIGIBLE : Reason.TICK_HEADROOM;
	}

	private void clearSamples() {
		this.sampleCount = 0;
		this.nextSample = 0;
		this.pendingPeakNanos = -1;
		this.p95TickNanos = -1;
		this.headroom = false;
	}

	private static boolean stale(long elapsedNanos, long targetTickNanos) {
		return elapsedNanos >= SECOND_NANOS && elapsedNanos / 4 >= targetTickNanos;
	}

	private void expireCharges(long nowNanos) {
		while (!this.charges.isEmpty() && nowNanos - this.charges.getFirst().atNanos() >= SECOND_NANOS) {
			this.chargedCpuNanos -= this.charges.removeFirst().cpuNanos();
		}
	}

	private record CpuCharge(long atNanos, long cpuNanos) {
	}

	public enum Reason {
		ELIGIBLE, DISABLED, MANUAL_PAUSE, GAME_PAUSE, INSUFFICIENT_SAMPLES, STALE_TICK, TICK_HEADROOM, URGENT_WORK, MEMORY_PRESSURE, WORKER_CAP,
		CPU_DUTY, RENDER_BACKLOG, RENDER_PROBE, RENDER_REGRESSION, RENDER_BACKOFF, RENDER_STUTTER, RENDER_PAUSE, STALE_RENDER
	}

	/** A negative p95 indicates that there is no complete fresh window. */
	public record Decision(int workers, long remainingCpuNanos, Reason reason, long p95TickNanos) {
		public boolean eligible() {
			return this.workers > 0;
		}
	}
}
