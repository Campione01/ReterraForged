package raccoonman.reterraforged.world.worldgen.hydrology.runtime;

import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

import org.jetbrains.annotations.Nullable;

import raccoonman.reterraforged.network.hydrology.HydrologyTelemetryPayloads.BacklogKind;
import raccoonman.reterraforged.network.hydrology.HydrologyTelemetryPayloads.FrameTimingV2;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.IdleGenerationGate.Reason;

/** Admits optional client measurements and publishes a connection-free view for workers. */
public final class ClientFrameTelemetry {
	private static final long SECOND_NANOS = 1_000_000_000L;
	private static final long FRESH_NANOS = 3 * SECOND_NANOS;
	private static final long MILLIS_NANOS = 1_000_000L;

	private final Map<Object, Sender> senders = new IdentityHashMap<>();
	private final @Nullable Map<Object, FrameTimingV2> diagnosticFrames;
	private volatile List<Observation> observations = List.of();

	public ClientFrameTelemetry() {
		this(IdleGateLog.ENABLED);
	}

	ClientFrameTelemetry(boolean diagnostics) {
		this.diagnosticFrames = diagnostics ? new IdentityHashMap<>() : null;
	}

	public static boolean allowsSender(boolean dedicated, boolean current, boolean local, boolean owner, boolean operator) {
		return current && (dedicated ? operator : local && owner);
	}

	/** Uses the same monotonic clock as {@link #headroom}. An expired report still holds its sequence. */
	public synchronized boolean accept(Object connection, boolean authorized, FrameTimingV2 report, long nowNanos,
			boolean idleActive, long idleCpuNanos) {
		if (connection == null) {
			return false;
		}
		Sender sender = this.senders.get(connection);
		if (!authorized) {
			if (sender != null && sender.active()) {
				this.senders.put(connection, new Sender(sender.latest(), sender.probe(), false));
				this.publish();
			}
			if (this.diagnosticFrames != null) this.diagnosticFrames.remove(connection);
			return false;
		}

		Observation previous = sender == null ? null : sender.latest();
		if (previous != null && (report.sequence() <= previous.sequence() || nowNanos - previous.receivedAtNanos() < SECOND_NANOS)) {
			return false;
		}

		int backlogCount = report.backlogKind() == BacklogKind.COUNT ? report.backlogValue() : -1;
		boolean backlogGrowing = backlogCount >= 0 && previous != null && sender.active() && previous.fresh(nowNanos)
			&& previous.backlogCount() >= 0 && backlogCount > previous.backlogCount();
		long sampleAge = report.sampleAgeMillis() * MILLIS_NANOS;
		boolean hasFrames = previous != null && sender.active() && previous.hasFrames();
		long newestFrame = hasFrames ? previous.newestFrameAtNanos() : 0L;
		IdleFrameProbe probe = sender == null || !sender.active() || hasFrames && !freshFrame(nowNanos, newestFrame)
			? new IdleFrameProbe() : sender.probe();
		Headroom headroom = hasFrames && freshFrame(nowNanos, newestFrame) ? previous.headroom() : Headroom.UNOBSERVED;
		if (sampleAge <= FRESH_NANOS) {
			if (report.sampleCount() > 0) {
				hasFrames = true;
				newestFrame = nowNanos - sampleAge;
				if (this.diagnosticFrames != null) this.diagnosticFrames.put(connection, report);
			}
			boolean backlogPressure = backlogGrowing || report.backlogKind() == BacklogKind.FLAG && report.backlogValue() == 1;
			if (report.sampleCount() > 0 || hasFrames || report.paused() || backlogPressure) {
				headroom = Headroom.from(probe.observe(nowNanos, nowNanos - sampleAge, report.p95Micros(),
					report.p99Micros(), report.sampleCount(), report.paused(), backlogPressure, idleActive, idleCpuNanos));
			}
		}
		Observation latest = new Observation(report.sequence(), nowNanos, FRESH_NANOS - report.sampleAgeMillis() * MILLIS_NANOS,
			backlogCount, hasFrames, newestFrame, headroom);
		this.senders.put(connection, new Sender(latest, probe, true));
		this.publish();
		return true;
	}

	/** Revokes observations from live connections while preserving their sequence and rate limit. */
	public void retain(Predicate<Object> stillAuthorized) {
		this.retain(stillAuthorized, connection -> true);
	}

	/** Drops disconnected connections and requires a new report after loss of authority. */
	public synchronized void retain(Predicate<Object> stillAuthorized, Predicate<Object> stillConnected) {
		boolean changed = false;
		var entries = this.senders.entrySet().iterator();
		while (entries.hasNext()) {
			var entry = entries.next();
			Sender sender = entry.getValue();
			if (!stillConnected.test(entry.getKey())) {
				if (this.diagnosticFrames != null) this.diagnosticFrames.remove(entry.getKey());
				entries.remove();
				changed = true;
			} else if (sender.active() && !stillAuthorized.test(entry.getKey())) {
				entry.setValue(new Sender(sender.latest(), sender.probe(), false));
				if (this.diagnosticFrames != null) this.diagnosticFrames.remove(entry.getKey());
				changed = true;
			}
		}
		if (changed) {
			this.publish();
		}
	}

	/** Reads the last published observations without accessing the sender state. */
	public Headroom headroom(long nowNanos) {
		Headroom headroom = Headroom.UNOBSERVED;
		for (Observation observation : this.observations) {
			Headroom current = observation.at(nowNanos);
			if (current.workers < headroom.workers || current.workers == headroom.workers && current.ordinal() < headroom.ordinal()) {
				headroom = current;
			}
		}
		return headroom;
	}

	private void publish() {
		this.observations = this.senders.values().stream().filter(Sender::active).map(Sender::latest)
			.toList();
	}

	record FrameDiagnostics(int baselineP95, int baselineP99, int currentP95, int currentP99, Headroom state) {
		static final FrameDiagnostics MISSING = new FrameDiagnostics(-1, -1, -1, -1, Headroom.UNOBSERVED);
	}

	synchronized FrameDiagnostics frameDiagnostics(long nowNanos) {
		if (this.diagnosticFrames == null) return FrameDiagnostics.MISSING;
		Headroom state = Headroom.UNOBSERVED;
		Sender selected = null;
		FrameTimingV2 frames = null;
		for (var entry : this.senders.entrySet()) {
			Sender sender = entry.getValue();
			if (!sender.active()) continue;
			Headroom sample = sender.latest().at(nowNanos);
			if (sample.ordinal() < state.ordinal() || sample == state && sample != Headroom.UNOBSERVED
					&& (selected == null || sender.latest().receivedAtNanos() - selected.latest().receivedAtNanos() > 0)) {
				state = sample;
				selected = sender;
				frames = this.diagnosticFrames.get(entry.getKey());
			}
		}
		if (selected == null) return FrameDiagnostics.MISSING;
		boolean current = frames != null && selected.latest().hasFrames() && freshFrame(nowNanos, selected.latest().newestFrameAtNanos());
		return new FrameDiagnostics(selected.probe().baselineP95(), selected.probe().baselineP99(),
			current ? frames.p95Micros() : -1, current ? frames.p99Micros() : -1, state);
	}

	private static boolean freshFrame(long now, long sampled) {
		long age = now - sampled;
		return age >= 0 && age <= FRESH_NANOS;
	}

	private record Sender(Observation latest, IdleFrameProbe probe, boolean active) {
	}

	private record Observation(long sequence, long receivedAtNanos, long freshForNanos, int backlogCount,
			boolean hasFrames, long newestFrameAtNanos, Headroom headroom) {
		boolean fresh(long nowNanos) {
			long elapsed = nowNanos - this.receivedAtNanos;
			return elapsed >= 0 && elapsed <= this.freshForNanos;
		}

		Headroom at(long nowNanos) {
			if (this.fresh(nowNanos) && (this.headroom == Headroom.PAUSED || this.headroom == Headroom.BACKLOG)) {
				return this.headroom;
			}
			if (!this.hasFrames) return Headroom.UNOBSERVED;
			return freshFrame(nowNanos, this.newestFrameAtNanos) ? this.headroom : Headroom.STALE;
		}
	}

	public enum Headroom {
		PAUSED(0, Reason.RENDER_PAUSE), STUTTER(0, Reason.RENDER_STUTTER), BACKLOG(0, Reason.RENDER_BACKLOG),
		REGRESSION(0, Reason.RENDER_REGRESSION), BACKOFF(0, Reason.RENDER_BACKOFF), STALE(0, Reason.STALE_RENDER),
		PROBING(0, Reason.RENDER_PROBE), ONE(1, null), TWO(2, null), UNOBSERVED(Integer.MAX_VALUE, null);

		final int workers;
		final @Nullable Reason hold;

		Headroom(int workers, @Nullable Reason hold) {
			this.workers = workers;
			this.hold = hold;
		}

		static Headroom from(IdleFrameProbe.Limit limit) {
			return switch (limit) {
				case PAUSED -> PAUSED;
				case STUTTER -> STUTTER;
				case BACKLOG -> BACKLOG;
				case REGRESSION -> REGRESSION;
				case BACKOFF -> BACKOFF;
				case PROBING -> PROBING;
				case ONE -> ONE;
				case TWO -> TWO;
			};
		}
	}
}
