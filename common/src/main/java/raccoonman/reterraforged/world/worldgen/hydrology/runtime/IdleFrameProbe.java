package raccoonman.reterraforged.world.worldgen.hydrology.runtime;

import java.util.Arrays;
import java.util.concurrent.TimeUnit;

/** Compares one sender's frame timing with its own measurements taken while idle generation is off. */
final class IdleFrameProbe {
	private static final int BASELINE_WINDOWS = 3;
	private static final int HEALTHY_INTERVALS = 2;
	private static final int HARD_STUTTER_MICROS = 100_000;
	private static final long MIN_WINDOW_GAP_NANOS = TimeUnit.SECONDS.toNanos(1);
	private static final long REPROBE_NANOS = TimeUnit.SECONDS.toNanos(45);
	private static final long BACKOFF_NANOS = TimeUnit.SECONDS.toNanos(5);

	enum Limit {
		/** Idle is off while the sender establishes or refreshes its baseline. */
		PROBING,
		/** One worker may run for the initial trial or a retry. */
		ONE,
		/** Two workers may run after two healthy intervals with observed idle CPU. */
		TWO,
		/** Render or far-view backlog requires idle to yield. */
		BACKLOG,
		/** The client is paused. */
		PAUSED,
		/** The latest measured p99 exceeds 100 milliseconds. */
		STUTTER,
		/** The latest trial report exceeds the margin above the idle-off baseline. */
		REGRESSION,
		/** Idle is off until the cooldown ends and the earlier work drains. */
		BACKOFF
	}

	private enum Phase { BASELINE, TRIAL, COOLDOWN }

	private final int[] p95History = new int[BASELINE_WINDOWS];
	private final int[] p99History = new int[BASELINE_WINDOWS];
	private int baselineCount, nextBaseline, baselineP95, baselineP99;
	private volatile Limit limit = Limit.PROBING;
	private Phase phase = Phase.BASELINE;
	private boolean sawReport, sawDrain, skippedWindow, retryCapped;
	private long previousIdleCpu, drainAt, skippedWindowAt, lastTrialWindowAt, reprobeAt, backoffUntil;
	private int healthyIntervals;

	Limit limit() {
		return this.limit;
	}

	int baselineP95() {
		return this.baselineCount == 0 ? -1 : this.baselineP95;
	}

	int baselineP99() {
		return this.baselineCount == 0 ? -1 : this.baselineP99;
	}

	/**
	 * The caller serializes fresh, disjoint client reports and gives both timestamps in the same monotonic clock domain.
	 * {@code idleActive} covers running or committing idle work. {@code idleCpuNanos} is a cumulative counter.
	 */
	Limit observe(long nowNanos, long newestFrameAtNanos, int p95Micros, int p99Micros, int sampleCount,
		boolean paused, boolean backlogPressure, boolean idleActive, long idleCpuNanos) {
		long idleCpuDelta = this.sawReport ? idleCpuNanos - this.previousIdleCpu : 0;
		this.sawReport = true;
		this.previousIdleCpu = idleCpuNanos;
		boolean sampled = sampleCount > 0;
		Limit next;
		if (sampled && p99Micros > HARD_STUTTER_MICROS) {
			next = this.backOff(nowNanos, Limit.STUTTER);
		} else if (paused || backlogPressure) {
			if (this.phase != Phase.COOLDOWN) this.startProbe();
			next = paused ? Limit.PAUSED : Limit.BACKLOG;
		} else {
			next = this.assess(nowNanos, newestFrameAtNanos, p95Micros, p99Micros, sampled, idleActive, idleCpuDelta);
		}
		this.limit = next;
		return next;
	}

	private Limit assess(long nowNanos, long newestFrameAtNanos, int p95Micros, int p99Micros, boolean sampled,
		boolean idleActive, long idleCpuDelta) {
		if (this.phase == Phase.COOLDOWN) {
			if (nowNanos - this.backoffUntil < 0 || !sampled || idleActive || idleCpuDelta != 0) return Limit.BACKOFF;
			if (this.baselineCount != 0 && nowNanos - this.reprobeAt < 0) return this.startTrial(newestFrameAtNanos);
			this.startProbe();
		}
		if (this.phase == Phase.BASELINE) {
			return this.calibrate(nowNanos, newestFrameAtNanos, p95Micros, p99Micros, sampled, idleActive, idleCpuDelta);
		}
		if (nowNanos - this.reprobeAt >= 0) {
			// The report that requests this probe was collected before idle admission closed.
			this.startProbe();
			return Limit.PROBING;
		}
		if (!sampled) {
			if (this.healthyIntervals < HEALTHY_INTERVALS) this.healthyIntervals = 0;
			return this.limit;
		}
		if (p95Micros > this.baselineP95 + Math.max(1_000, this.baselineP95 / 20)
			|| p99Micros > this.baselineP99 + Math.max(2_000, this.baselineP99 / 10)) {
			return this.backOff(nowNanos, Limit.REGRESSION);
		}
		if (!this.retryCapped && this.healthyIntervals < HEALTHY_INTERVALS
			&& newestFrameAtNanos - this.lastTrialWindowAt >= MIN_WINDOW_GAP_NANOS) {
			this.lastTrialWindowAt = newestFrameAtNanos;
			this.healthyIntervals = idleCpuDelta > 0 ? this.healthyIntervals + 1 : 0;
		}
		return this.healthyIntervals == HEALTHY_INTERVALS ? Limit.TWO : Limit.ONE;
	}

	private Limit calibrate(long nowNanos, long newestFrameAtNanos, int p95Micros, int p99Micros, boolean sampled,
		boolean idleActive, long idleCpuDelta) {
		if (idleActive) {
			this.sawDrain = false;
		} else if (!this.sawDrain || idleCpuDelta != 0) {
			this.sawDrain = true;
			this.drainAt = nowNanos;
			this.skippedWindow = false;
		}
		if (!sampled) return this.limit;
		if (!this.sawDrain || newestFrameAtNanos - this.drainAt < 0) return Limit.PROBING;
		if (!this.skippedWindow) {
			// The first client's window ending after the drain can contain frames rendered before it.
			this.skippedWindow = true;
			this.skippedWindowAt = newestFrameAtNanos;
			return Limit.PROBING;
		}
		if (newestFrameAtNanos - this.skippedWindowAt < MIN_WINDOW_GAP_NANOS) return Limit.PROBING;
		this.addBaseline(p95Micros, p99Micros);
		this.retryCapped = false;
		this.reprobeAt = nowNanos + REPROBE_NANOS;
		return this.startTrial(newestFrameAtNanos);
	}

	private void startProbe() {
		this.phase = Phase.BASELINE;
		this.sawDrain = false;
	}

	private Limit startTrial(long newestFrameAtNanos) {
		this.phase = Phase.TRIAL;
		this.lastTrialWindowAt = newestFrameAtNanos;
		this.healthyIntervals = 0;
		return Limit.ONE;
	}

	private Limit backOff(long nowNanos, Limit reason) {
		this.phase = Phase.COOLDOWN;
		this.backoffUntil = nowNanos + BACKOFF_NANOS;
		this.retryCapped = true;
		return reason;
	}

	private void addBaseline(int p95Micros, int p99Micros) {
		this.p95History[this.nextBaseline] = p95Micros;
		this.p99History[this.nextBaseline] = p99Micros;
		this.nextBaseline = (this.nextBaseline + 1) % BASELINE_WINDOWS;
		this.baselineCount = Math.min(this.baselineCount + 1, BASELINE_WINDOWS);
		this.baselineP95 = this.median(this.p95History);
		this.baselineP99 = this.median(this.p99History);
	}

	private int median(int[] history) {
		int[] samples = Arrays.copyOf(history, this.baselineCount);
		Arrays.sort(samples);
		return (samples[(samples.length - 1) / 2] + samples[samples.length / 2]) / 2;
	}
}
