package raccoonman.reterraforged.client.telemetry;

import java.util.Arrays;

/**
 * The client's frame times since the last report, on the render thread: one duration per frame, from the start of one frame to the
 * start of the next, so the frame limiter's wait is part of it. A report takes the 95th and 99th percentile (nearest rank) and starts
 * a new window. A window keeps at most {@link #MAX_SAMPLES}; at that many the oldest give way.
 */
public final class FrameSampler {
	/** The most samples one report carries (FrameTimingV2's limit). */
	public static final int MAX_SAMPLES = 4_096;
	private static final int MAX_FRAME_MICROS = 60_000_000;
	private static final int MAX_AGE_MILLIS = 60_000;

	private final long[] durations = new long[MAX_SAMPLES];
	private int count;
	private int next;
	private long lastFrameStart = Long.MIN_VALUE;
	private long lastSample = Long.MIN_VALUE;

	/** A frame starts now; the time since the previous start is one sample. */
	public void frameStarted(long nanos) {
		if (this.lastFrameStart != Long.MIN_VALUE && nanos > this.lastFrameStart) {
			this.durations[this.next] = nanos - this.lastFrameStart;
			this.next = (this.next + 1) % MAX_SAMPLES;
			this.count = Math.min(MAX_SAMPLES, this.count + 1);
			this.lastSample = nanos;
		}
		this.lastFrameStart = nanos;
	}

	/** Forgets everything, as for a new connection: the next frame only starts a duration. */
	public void reset() {
		this.count = 0;
		this.next = 0;
		this.lastFrameStart = Long.MIN_VALUE;
		this.lastSample = Long.MIN_VALUE;
	}

	/** The window's percentiles and how old its newest sample is; the window starts again empty. */
	public Window drain(long nanos) {
		int ageMillis = this.lastSample == Long.MIN_VALUE ? 0
			: (int) Math.min(MAX_AGE_MILLIS, Math.max(0L, (nanos - this.lastSample) / 1_000_000L));
		if (this.count == 0) {
			return new Window(0, 0, 0, ageMillis);
		}
		long[] sorted = Arrays.copyOf(this.durations, this.count);
		Arrays.sort(sorted);
		Window window = new Window(micros(rank(sorted, 95)), micros(rank(sorted, 99)), this.count, ageMillis);
		this.count = 0;
		this.next = 0;
		return window;
	}

	private static long rank(long[] sorted, int percent) {
		int index = (int) Math.ceil(sorted.length * percent / 100.0D) - 1;
		return sorted[Math.max(0, Math.min(sorted.length - 1, index))];
	}

	// A sample of under a microsecond still counts as one: a report with samples has a positive p95.
	private static int micros(long nanos) {
		return (int) Math.max(1L, Math.min(MAX_FRAME_MICROS, (nanos + 999L) / 1_000L));
	}

	/** One report's numbers; with no samples both percentiles are zero. */
	public record Window(int p95Micros, int p99Micros, int sampleCount, int sampleAgeMillis) {
	}
}
