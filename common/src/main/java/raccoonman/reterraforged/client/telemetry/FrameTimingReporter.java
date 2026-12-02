package raccoonman.reterraforged.client.telemetry;

import java.util.Objects;

import org.jetbrains.annotations.Nullable;

import raccoonman.reterraforged.RTFCommon;
import raccoonman.reterraforged.network.hydrology.HydrologyTelemetryPayloads.BacklogKind;
import raccoonman.reterraforged.network.hydrology.HydrologyTelemetryPayloads.FrameTimingV2;

/**
 * Tells the server how the client's frames keep up, so idle hydrology work only runs while the player's frames have headroom
 * (frame_timing_v2). Every frame is sampled on the render thread; every {@link #INTERVAL_NANOS} the window goes out as one report,
 * while the server takes it. The server drops a report less than a second after the previous one, so the interval keeps a margin
 * over a second. A new connection starts the sequence and the window again. No VSS or Voxy backlog is readable through their
 * public APIs, so the report carries none.
 */
public final class FrameTimingReporter {
	/** 1.1 s: a frame of jitter never brings two reports under the server's one second. */
	public static final long INTERVAL_NANOS = 1_100_000_000L;
	/** Off unless asked for: one log line per report, for measuring frame time with idle work on and off. */
	static final boolean LOG = Boolean.getBoolean("reterraforged.frameTimingLog");

	/** The play connection and the way to the server on it. */
	public interface Link {
		/** The current play connection, compared by identity, or null outside a world. */
		@Nullable
		Object connection();

		/** Whether the server registered frame_timing_v2 on this connection. */
		boolean accepts();

		void send(FrameTimingV2 report);
	}

	/** What the game says about the frames it aims for. */
	public interface Game {
		/** The frame rate the client is held to (limit or vsync), or 0 when nothing holds it. */
		int frameCap();

		boolean paused();
	}

	private final FrameSampler sampler = new FrameSampler();
	private final Link link;
	private final Game game;
	@Nullable
	private Object connection;
	private long sequence;
	private long nextReport;

	public FrameTimingReporter(Link link, Game game) {
		this.link = Objects.requireNonNull(link, "link");
		this.game = Objects.requireNonNull(game, "game");
	}

	/** A frame starts at {@code nanos}; a report goes out when the interval has passed. */
	public void frame(long nanos) {
		Object current = this.link.connection();
		if (current != this.connection) {
			this.connection = current;
			this.sequence = 0;
			this.sampler.reset();
			this.nextReport = nanos + INTERVAL_NANOS;
		}
		if (current == null) {
			return;
		}
		this.sampler.frameStarted(nanos);
		if (nanos - this.nextReport < 0) {
			return;
		}
		this.nextReport = nanos + INTERVAL_NANOS;
		FrameSampler.Window window = this.sampler.drain(nanos);
		if (!this.link.accepts()) {
			return;
		}
		FrameTimingV2 report = new FrameTimingV2(++this.sequence, window.p95Micros(), window.p99Micros(), window.sampleCount(),
			window.sampleAgeMillis(), FrameTimingV2.defaultFrameTargetMicros(this.game.frameCap()), BacklogKind.NONE, 0, this.game.paused());
		this.link.send(report);
		if (LOG) {
			RTFCommon.LOGGER.info("REALISTIC frame timing report {}: p95 {} us, p99 {} us over {} frames, target {} us, paused {}",
				report.sequence(), report.p95Micros(), report.p99Micros(), report.sampleCount(), report.targetMicros(), report.paused());
		}
	}

	/** The frame rate a client is held to: its limit below the unlimited mark of 260, and the display's rate under vsync. */
	public static int frameCap(int framerateLimit, boolean vsync, int refreshRate) {
		int cap = framerateLimit > 0 && framerateLimit < 260 ? framerateLimit : 0;
		if (vsync && refreshRate > 0) {
			cap = cap == 0 ? refreshRate : Math.min(cap, refreshRate);
		}
		return cap;
	}
}
