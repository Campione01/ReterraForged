package raccoonman.reterraforged.network.hydrology;

import java.util.List;
import java.util.Objects;

import org.jetbrains.annotations.Nullable;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import raccoonman.reterraforged.RTFCommon;
import raccoonman.reterraforged.network.hydrology.HydrologySnapshot.Stage;

/** Optional hydrology play payloads with independent channel IDs. */
public final class HydrologyTelemetryPayloads {
	public static final String PROTOCOL_VERSION = "4";
	/** The producer has no measurement for this numeric field. Zero remains a measured value. */
	public static final int UNKNOWN = -1;
	public static final int MAX_FLIGHTS = 64;

	private HydrologyTelemetryPayloads() {
	}

	private static <T extends CustomPacketPayload> CustomPacketPayload.Type<T> typeId(String path) {
		return new CustomPacketPayload.Type<>(ResourceLocation.fromNamespaceAndPath(RTFCommon.MOD_ID, "hydrology/" + path));
	}

	/** Detailed status for the same server session and open operator view as the v1 status snapshot. */
	public record RuntimeStatusV2(long sessionId, long viewId, long sequence, IdleSettings settings, IdleAdmission admission,
		HeapMetrics heap, @Nullable RuntimeDetails details) implements CustomPacketPayload {
		public static final Type<RuntimeStatusV2> TYPE = typeId("runtime_status_v2");
		public static final StreamCodec<RegistryFriendlyByteBuf, RuntimeStatusV2> CODEC = HydrologyTelemetryCodecs.RUNTIME;

		public RuntimeStatusV2 {
			requireIdentity(sessionId, viewId, sequence);
			Objects.requireNonNull(settings, "settings");
			Objects.requireNonNull(admission, "admission");
			Objects.requireNonNull(heap, "heap");
		}

		public RuntimeStatusV2(long sessionId, long viewId, long sequence, IdleSettings settings, IdleAdmission admission, HeapMetrics heap) {
			this(sessionId, viewId, sequence, settings, admission, heap, null);
		}

		@Override
		public Type<RuntimeStatusV2> type() {
			return TYPE;
		}
	}

	public record IdleSettings(boolean enabled, boolean paused, int targetMspt, int cpuDutyPercent, int neighbourCount, int requestedWorkers) {
		public IdleSettings {
			if (targetMspt <= 0 || cpuDutyPercent < 0 || cpuDutyPercent > 100 || neighbourCount < 0 || requestedWorkers < 0) {
				throw new IllegalArgumentException("Invalid idle generation settings");
			}
		}
	}

	public record IdleAdmission(IdleReason reason, int admittedWorkers, long remainingCpuNanos, long p95TickNanos, long sampleAgeNanos) {
		public IdleAdmission {
			Objects.requireNonNull(reason, "reason");
			requireMeasured(admittedWorkers, remainingCpuNanos, p95TickNanos, sampleAgeNanos);
		}
	}

	public record HeapMetrics(long reservedBytes, long settledBytes, long peakReservedBytes, int liveReservations,
		long availableBytes, long limitBytes, HeapAdmission admission) {
		public HeapMetrics {
			requireMeasured(reservedBytes, settledBytes, peakReservedBytes, liveReservations, availableBytes, limitBytes);
			Objects.requireNonNull(admission, "admission");
		}

		public HeapMetrics(long reservedBytes, long settledBytes, long peakReservedBytes, int liveReservations) {
			this(reservedBytes, settledBytes, peakReservedBytes, liveReservations, UNKNOWN, UNKNOWN, HeapAdmission.UNKNOWN);
		}
	}

	public record RuntimeDetails(WorkCounts activity, CpuMetrics cpu, RuntimeCounters counters, List<Flight> flights, boolean flightsComplete) {
		public RuntimeDetails {
			Objects.requireNonNull(activity, "activity");
			Objects.requireNonNull(cpu, "cpu");
			Objects.requireNonNull(counters, "counters");
			if (flights.size() > MAX_FLIGHTS) {
				throw new IllegalArgumentException("Too many hydrology flights");
			}
			flights = List.copyOf(flights);
		}
	}

	public record WorkCounts(int queued, int draining, int running, int suspended, int committing) {
		public WorkCounts {
			requireMeasured(queued, draining, running, suspended, committing);
		}
	}

	public record CpuMetrics(int workerCap, int admittedWorkers) {
		public CpuMetrics {
			requireMeasured(workerCap, admittedWorkers);
		}
	}

	/** Cumulative observations for the identified server session. */
	public record RuntimeCounters(long storeHits, long deferrals, long preemptions, long readyBeforeFirstTouch, long sourceRecalls, long newSolves) {
		public RuntimeCounters {
			requireMeasured(storeHits, deferrals, preemptions, readyBeforeFirstTouch, sourceRecalls, newSolves);
		}
	}

	public record Flight(String landmassId, FlightOrigin origin, FlightState state, @Nullable Stage stage, long elapsedMillis,
		long activeMillis, int effectiveWorkers, int runningWorkers, WorkProgress progress, StoreOutcome storeOutcome) {
		public Flight {
			HydrologyLimits.requireLandmassId(landmassId);
			Objects.requireNonNull(origin, "origin");
			Objects.requireNonNull(state, "state");
			Objects.requireNonNull(progress, "progress");
			Objects.requireNonNull(storeOutcome, "storeOutcome");
			requireMeasured(elapsedMillis, activeMillis, effectiveWorkers, runningWorkers);
			requireAtMost(activeMillis, elapsedMillis);
		}
	}

	/** A measured unit count can be sent before the total number of units is known. */
	public record WorkProgress(long completedUnits, long totalUnits) {
		public WorkProgress {
			requireMeasured(completedUnits, totalUnits);
			requireAtMost(completedUnits, totalUnits);
		}
	}

	/** One creation event. The request and generation identities keep events tied to the frozen editor draft. */
	public record CreationStatusV2(long sessionId, long requestId, long generationId, long sequence, CreationEvent event,
		CreationCoverage coverage, int budgetSeconds, CreationStopReason stopReason, @Nullable CreationProgress progress,
		@Nullable String landmassId) implements CustomPacketPayload {
		public static final Type<CreationStatusV2> TYPE = typeId("creation_status_v2");
		public static final StreamCodec<RegistryFriendlyByteBuf, CreationStatusV2> CODEC = HydrologyTelemetryCodecs.CREATION;

		public CreationStatusV2 {
			requireIdentity(sessionId, requestId, generationId, sequence);
			Objects.requireNonNull(event, "event");
			Objects.requireNonNull(coverage, "coverage");
			Objects.requireNonNull(stopReason, "stopReason");
			requireMeasured(budgetSeconds);
			if (landmassId != null) {
				HydrologyLimits.requireLandmassId(landmassId);
			}
			if (event == CreationEvent.PRIMARY_READY && !coverage.primaryVerified()) {
				throw new IllegalArgumentException("Primary READY requires verified primary coverage");
			}
		}

		@Override
		public Type<CreationStatusV2> type() {
			return TYPE;
		}
	}

	/** The request always includes one primary; all additional requested islands are optional. */
	public record CreationCoverage(int requestedIslands, boolean primaryVerified, int optionalVerified, int deferred, int refused) {
		public CreationCoverage {
			if (requestedIslands < 1 || requestedIslands > 5 || optionalVerified < 0 || deferred < 0 || refused < 0
				|| (long) optionalVerified + deferred > requestedIslands - 1
				|| (long) optionalVerified + deferred + refused + (primaryVerified ? 1 : 0) > requestedIslands) {
				throw new IllegalArgumentException("Invalid creation coverage");
			}
		}
	}

	public record CreationProgress(@Nullable Stage stage, WorkProgress work, long elapsedMillis, long activeMillis, long commitMillis, long etaMillis) {
		public CreationProgress {
			Objects.requireNonNull(work, "work");
			requireMeasured(elapsedMillis, activeMillis, commitMillis, etaMillis);
			requireAtMost(activeMillis, elapsedMillis);
			requireAtMost(commitMillis, elapsedMillis);
		}
	}

	/**
	 * This payload is addressed to the affected player on their connection, independently of an open status view.
	 * Either landmass count can be {@link HydrologyTelemetryPayloads#UNKNOWN}.
	 */
	public record ArrivalStatusV2(long eventId, long sequence, ResourceLocation dimension, double x, double y, double z, ArrivalState state,
		ArrivalReason reason, long queuedMillis, long etaMillis, int landmassesReady, int landmassesNeeded, boolean cancellable)
		implements CustomPacketPayload {
		public static final Type<ArrivalStatusV2> TYPE = typeId("arrival_status_v2");
		public static final StreamCodec<RegistryFriendlyByteBuf, ArrivalStatusV2> CODEC = HydrologyTelemetryCodecs.ARRIVAL;

		public ArrivalStatusV2 {
			requireIdentity(eventId, sequence);
			Objects.requireNonNull(dimension, "dimension");
			Objects.requireNonNull(state, "state");
			Objects.requireNonNull(reason, "reason");
			requireMeasured(queuedMillis, etaMillis, landmassesReady, landmassesNeeded);
			requireAtMost(landmassesReady, landmassesNeeded);
			if (dimension.toString().length() > HydrologyTelemetryCodecs.MAX_DIMENSION_LENGTH || !Double.isFinite(y)
				|| !(Math.abs(x) <= HydrologyLimits.WORLD_LIMIT && Math.abs(z) <= HydrologyLimits.WORLD_LIMIT)
				|| (state.terminal() && cancellable)) {
				throw new IllegalArgumentException("Invalid arrival destination or state");
			}
		}

		public ArrivalStatusV2(long eventId, long sequence, ResourceLocation dimension, double x, double y, double z, ArrivalState state,
			ArrivalReason reason, long queuedMillis, long etaMillis, boolean cancellable) {
			this(eventId, sequence, dimension, x, y, z, state, reason, queuedMillis, etaMillis, UNKNOWN, UNKNOWN, cancellable);
		}

		public boolean terminal() {
			return this.state.terminal();
		}

		@Override
		public Type<ArrivalStatusV2> type() {
			return TYPE;
		}
	}

	/** Frame timing and local render backlog reported by one player connection. */
	public record FrameTimingV2(long sequence, int p95Micros, int p99Micros, int sampleCount, int sampleAgeMillis,
		int targetMicros, BacklogKind backlogKind, int backlogValue, boolean paused) implements CustomPacketPayload {
		public static final Type<FrameTimingV2> TYPE = typeId("frame_timing_v2");
		public static final StreamCodec<RegistryFriendlyByteBuf, FrameTimingV2> CODEC = HydrologyTelemetryCodecs.FRAME_TIMING;
		private static final int MAX_SAMPLES = 4_096;
		private static final int MAX_SAMPLE_AGE_MILLIS = 60_000;
		private static final int MAX_FRAME_MICROS = 60_000_000;
		private static final int MIN_TARGET_MICROS = 16_700;
		private static final int MAX_TARGET_MICROS = 33_300;

		public FrameTimingV2 {
			requireIdentity(sequence);
			Objects.requireNonNull(backlogKind, "backlogKind");
			if (sampleCount < 0 || sampleCount > MAX_SAMPLES || sampleAgeMillis < 0 || sampleAgeMillis > MAX_SAMPLE_AGE_MILLIS) {
				throw new IllegalArgumentException("Invalid hydrology frame sample count or age");
			}
			boolean invalidPercentiles = sampleCount == 0 ? p95Micros != 0 || p99Micros != 0
				: p95Micros <= 0 || p95Micros > p99Micros || p99Micros > MAX_FRAME_MICROS;
			if (invalidPercentiles) {
				throw new IllegalArgumentException("Invalid hydrology frame duration percentiles");
			}
			if (targetMicros <= 0) {
				throw new IllegalArgumentException("Invalid hydrology frame target");
			}
			if (backlogValue < 0 || (backlogKind == BacklogKind.NONE && backlogValue != 0)
				|| (backlogKind == BacklogKind.FLAG && backlogValue > 1)) {
				throw new IllegalArgumentException("Invalid hydrology frame backlog");
			}
			targetMicros = Math.clamp(targetMicros, MIN_TARGET_MICROS, MAX_TARGET_MICROS);
		}

		/** Returns 1.5 times the capped frame interval, within the permitted target range. */
		public static int defaultFrameTargetMicros(int frameCapFps) {
			if (frameCapFps <= 0) {
				return MIN_TARGET_MICROS;
			}
			return Math.clamp(Math.round(1_500_000.0 / frameCapFps), MIN_TARGET_MICROS, MAX_TARGET_MICROS);
		}

		@Override
		public Type<FrameTimingV2> type() {
			return TYPE;
		}
	}

	/** Replaces the idle settings together through an existing exploration control session. */
	public record IdleSettingsV2(long requestId, long sessionId, boolean enabled, int targetMspt, int cpuDutyPercent,
		int neighbourCount) implements CustomPacketPayload {
		public static final Type<IdleSettingsV2> TYPE = typeId("idle_settings_v2");
		public static final StreamCodec<RegistryFriendlyByteBuf, IdleSettingsV2> CODEC = HydrologyTelemetryCodecs.IDLE_SETTINGS;
		private static final HydrologyControlRequest.RequestKey RESULT_KEY = new HydrologyControlRequest.RequestKey(0, 0, 0);

		public IdleSettingsV2 {
			requireIdentity(requestId, sessionId);
			if (targetMspt < 1 || targetMspt > 40 || cpuDutyPercent < 0 || cpuDutyPercent > 100 || neighbourCount < 0 || neighbourCount > 4) {
				throw new IllegalArgumentException("Invalid idle generation settings");
			}
		}

		public HydrologyUpdate.ControlResult result(HydrologyUpdate.Result code) {
			return new HydrologyUpdate.ControlResult(this.requestId, code, RESULT_KEY, 0);
		}

		public HydrologyUpdate unavailable() {
			return new HydrologyUpdate(0, 0, 1, this.result(HydrologyUpdate.Result.UNAVAILABLE));
		}

		@Override
		public Type<IdleSettingsV2> type() {
			return TYPE;
		}
	}

	interface WireCode {
		int code();
	}

	public enum BacklogKind implements WireCode {
		NONE(0), FLAG(1), COUNT(2);
		private final int code;
		BacklogKind(int code) { this.code = code; }
		@Override
		public int code() { return this.code; }
	}

	public enum IdleReason implements WireCode {
		UNKNOWN(0), ELIGIBLE(1), DISABLED(2), MANUAL_PAUSE(3), GAME_PAUSE(4), INSUFFICIENT_SAMPLES(5), STALE_TICK(6),
		TICK_HEADROOM(7), URGENT_WORK(8), MEMORY_PRESSURE(9), WORKER_CAP(10), CPU_DUTY(11), RENDER_BACKLOG(12), NO_CANDIDATES(13), FIT(14),
		RENDER_PROBE(15), RENDER_REGRESSION(16), RENDER_BACKOFF(17), RENDER_STUTTER(18), RENDER_PAUSE(19), STALE_RENDER(20);

		private final int code;

		IdleReason(int code) { this.code = code; }

		@Override
		public int code() { return this.code; }
	}

	public enum HeapAdmission implements WireCode {
		UNKNOWN(0), AVAILABLE(1), WAITING(2), NO_FIT(3), PREEMPTING(4);

		private final int code;

		HeapAdmission(int code) { this.code = code; }

		@Override
		public int code() { return this.code; }
	}

	public enum FlightOrigin implements WireCode {
		UNKNOWN(0), BLOCKING(1), ARRIVAL(2), START_AHEAD(3), FAR_VIEW(4), PREGENERATION(5), IDLE(6), DEFERRED_CREATION(7);

		private final int code;

		FlightOrigin(int code) { this.code = code; }

		@Override
		public int code() { return this.code; }
	}

	public enum FlightState implements WireCode {
		UNKNOWN(0), QUEUED(1), DRAINING(2), RUNNING(3), SUSPENDED(4), COMMITTING(5);

		private final int code;

		FlightState(int code) { this.code = code; }

		@Override
		public int code() { return this.code; }
	}

	public enum StoreOutcome implements WireCode {
		UNKNOWN(0), PENDING(1), RECALLED(2), COMMITTED(3), WORLD_REFUSED(4), TRANSIENT_FAILURE(5);

		private final int code;

		StoreOutcome(int code) { this.code = code; }

		@Override
		public int code() { return this.code; }
	}

	public enum CreationEvent implements WireCode {
		REQUESTED(0), PRIMARY_ACCEPTED(1), PHASE_PROGRESS(2), PRIMARY_READY(3), NEIGHBOUR_DEFERRED(4), NEIGHBOUR_VERIFIED(5),
		ARTIFACT_VERIFIED(6), LAUNCH_ADMISSION(7), STOPPED(8);

		private final int code;

		CreationEvent(int code) { this.code = code; }

		@Override
		public int code() { return this.code; }
	}

	public enum CreationStopReason implements WireCode {
		NONE(0), UNKNOWN(1), REQUEST_FULFILLED(2), TIME_BUDGET(3), SPAWN_FIRST_POLICY(4), NO_CANDIDATES(5), REFUSED(6),
		CANCELLED(7), FAILED(8);

		private final int code;

		CreationStopReason(int code) { this.code = code; }

		@Override
		public int code() { return this.code; }
	}

	/** {@code GENERATING}: the hydrology of the destination stands, only its chunks are still missing. */
	public enum ArrivalState implements WireCode {
		ACCEPTED(0), LOCATING(1), QUEUED(2), SOLVING(3), READY(4), TRANSFERRED(5), CANCELLED(6), FAILED(7), GENERATING(8);

		private final int code;

		ArrivalState(int code) { this.code = code; }

		@Override
		public int code() { return this.code; }

		public boolean terminal() {
			return this == TRANSFERRED || this == CANCELLED || this == FAILED;
		}
	}

	public enum ArrivalReason implements WireCode {
		NONE(0), UNKNOWN(1), WAITING_FOR_SLOT(2), NOT_ENOUGH_MEMORY(3), OUTSIDE_BORDER(4), DESTINATION_UNAVAILABLE(5),
		WORLD_CLOSED(6), PLAYER_CANCELLED(7), SUPERSEDED(8), TRANSFER_REJECTED(9), IO_ERROR(10), TIMEOUT(11);

		private final int code;

		ArrivalReason(int code) { this.code = code; }

		@Override
		public int code() { return this.code; }
	}

	private static void requireIdentity(long... values) {
		for (long value : values) {
			if (value <= 0) {
				throw new IllegalArgumentException("Invalid hydrology telemetry identity");
			}
		}
	}

	private static void requireMeasured(long... values) {
		for (long value : values) {
			if (value < UNKNOWN) {
				throw new IllegalArgumentException("Invalid hydrology measurement");
			}
		}
	}

	private static void requireAtMost(long part, long whole) {
		if (whole != UNKNOWN && part > whole) {
			throw new IllegalArgumentException("Hydrology measurement exceeds its total");
		}
	}
}
