package raccoonman.reterraforged.network.hydrology;

import static raccoonman.reterraforged.network.hydrology.HydrologyTelemetryPayloads.MAX_FLIGHTS;

import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.Function;

import io.netty.handler.codec.DecoderException;
import io.netty.handler.codec.EncoderException;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.resources.ResourceLocation;
import raccoonman.reterraforged.network.hydrology.HydrologySnapshot.Stage;
import raccoonman.reterraforged.network.hydrology.HydrologyTelemetryPayloads.ArrivalReason;
import raccoonman.reterraforged.network.hydrology.HydrologyTelemetryPayloads.ArrivalState;
import raccoonman.reterraforged.network.hydrology.HydrologyTelemetryPayloads.ArrivalStatusV2;
import raccoonman.reterraforged.network.hydrology.HydrologyTelemetryPayloads.BacklogKind;
import raccoonman.reterraforged.network.hydrology.HydrologyTelemetryPayloads.CpuMetrics;
import raccoonman.reterraforged.network.hydrology.HydrologyTelemetryPayloads.CreationCoverage;
import raccoonman.reterraforged.network.hydrology.HydrologyTelemetryPayloads.CreationEvent;
import raccoonman.reterraforged.network.hydrology.HydrologyTelemetryPayloads.CreationProgress;
import raccoonman.reterraforged.network.hydrology.HydrologyTelemetryPayloads.CreationStatusV2;
import raccoonman.reterraforged.network.hydrology.HydrologyTelemetryPayloads.CreationStopReason;
import raccoonman.reterraforged.network.hydrology.HydrologyTelemetryPayloads.Flight;
import raccoonman.reterraforged.network.hydrology.HydrologyTelemetryPayloads.FlightOrigin;
import raccoonman.reterraforged.network.hydrology.HydrologyTelemetryPayloads.FlightState;
import raccoonman.reterraforged.network.hydrology.HydrologyTelemetryPayloads.FrameTimingV2;
import raccoonman.reterraforged.network.hydrology.HydrologyTelemetryPayloads.HeapAdmission;
import raccoonman.reterraforged.network.hydrology.HydrologyTelemetryPayloads.HeapMetrics;
import raccoonman.reterraforged.network.hydrology.HydrologyTelemetryPayloads.IdleAdmission;
import raccoonman.reterraforged.network.hydrology.HydrologyTelemetryPayloads.IdleReason;
import raccoonman.reterraforged.network.hydrology.HydrologyTelemetryPayloads.IdleSettings;
import raccoonman.reterraforged.network.hydrology.HydrologyTelemetryPayloads.IdleSettingsV2;
import raccoonman.reterraforged.network.hydrology.HydrologyTelemetryPayloads.RuntimeCounters;
import raccoonman.reterraforged.network.hydrology.HydrologyTelemetryPayloads.RuntimeDetails;
import raccoonman.reterraforged.network.hydrology.HydrologyTelemetryPayloads.RuntimeStatusV2;
import raccoonman.reterraforged.network.hydrology.HydrologyTelemetryPayloads.StoreOutcome;
import raccoonman.reterraforged.network.hydrology.HydrologyTelemetryPayloads.WireCode;
import raccoonman.reterraforged.network.hydrology.HydrologyTelemetryPayloads.WorkCounts;
import raccoonman.reterraforged.network.hydrology.HydrologyTelemetryPayloads.WorkProgress;

final class HydrologyTelemetryCodecs {
	static final int MAX_RUNTIME_BYTES = 4096;
	static final int MAX_CREATION_BYTES = 128;
	static final int MAX_ARRIVAL_BYTES = 327; // A maximum-length dimension and two five-byte VarInts.
	static final int MAX_DIMENSION_LENGTH = 256;
	private static final int FRAME_TIMING_BYTES = Long.BYTES + 6 * Integer.BYTES + 2 * Byte.BYTES;
	private static final int IDLE_SETTINGS_BYTES = 2 * Long.BYTES + Byte.BYTES + 3 * Integer.BYTES;
	private static final int LANDMASS_ID_BYTES = 16;
	private static final int FLIGHT_BYTES = LANDMASS_ID_BYTES + 4 * Byte.BYTES + 2 * Integer.BYTES + 4 * Long.BYTES;
	private static final HexFormat HEX = HexFormat.of();

	// Stage tags are one-based in this format; zero represents unknown. Their order is fixed on the wire.
	private static final List<Stage> STAGES = List.of(Stage.ANCHOR, Stage.DOMAIN, Stage.LATTICE, Stage.SAMPLING, Stage.EXCLUSION,
		Stage.CONDITIONING, Stage.EVOLUTION, Stage.NETWORK, Stage.STORED_FORM, Stage.SERIALIZING, Stage.VERIFYING, Stage.MANIFEST,
		Stage.COMMITTING, Stage.READY, Stage.CENSUS, Stage.RECALCULATING);

	static final StreamCodec<RegistryFriendlyByteBuf, RuntimeStatusV2> RUNTIME = bounded(MAX_RUNTIME_BYTES,
		HydrologyTelemetryCodecs::writeRuntime, HydrologyTelemetryCodecs::readRuntime);
	static final StreamCodec<RegistryFriendlyByteBuf, CreationStatusV2> CREATION = bounded(MAX_CREATION_BYTES,
		HydrologyTelemetryCodecs::writeCreation, HydrologyTelemetryCodecs::readCreation);
	static final StreamCodec<RegistryFriendlyByteBuf, ArrivalStatusV2> ARRIVAL = bounded(MAX_ARRIVAL_BYTES,
		HydrologyTelemetryCodecs::writeArrival, HydrologyTelemetryCodecs::readArrival);
	static final StreamCodec<RegistryFriendlyByteBuf, FrameTimingV2> FRAME_TIMING = bounded(FRAME_TIMING_BYTES,
		HydrologyTelemetryCodecs::writeFrameTiming, HydrologyTelemetryCodecs::readFrameTiming);

	static final StreamCodec<RegistryFriendlyByteBuf, IdleSettingsV2> IDLE_SETTINGS = bounded(IDLE_SETTINGS_BYTES,
		HydrologyTelemetryCodecs::writeIdleSettings, HydrologyTelemetryCodecs::readIdleSettings);

	private HydrologyTelemetryCodecs() {
	}

	private static <T> StreamCodec<RegistryFriendlyByteBuf, T> bounded(int maxBytes, BiConsumer<FriendlyByteBuf, T> write,
		Function<FriendlyByteBuf, T> read) {
		return StreamCodec.of((buf, value) -> {
			int start = buf.writerIndex();
			write.accept(buf, value);
			if (buf.writerIndex() - start > maxBytes) {
				throw new EncoderException("Hydrology telemetry payload exceeds " + maxBytes + " bytes");
			}
		}, buf -> {
			if (buf.readableBytes() > maxBytes) {
				throw new DecoderException("Hydrology telemetry payload exceeds " + maxBytes + " bytes");
			}
			try {
				T value = read.apply(buf);
				if (buf.isReadable()) {
					throw new DecoderException("Trailing bytes in hydrology telemetry payload");
				}
				return value;
			} catch (IllegalArgumentException | IndexOutOfBoundsException malformed) {
				throw new DecoderException("Malformed hydrology telemetry payload", malformed);
			}
		});
	}

	private static void writeRuntime(FriendlyByteBuf buf, RuntimeStatusV2 payload) {
		buf.writeLong(payload.sessionId());
		buf.writeLong(payload.viewId());
		buf.writeLong(payload.sequence());
		IdleSettings settings = payload.settings();
		buf.writeBoolean(settings.enabled());
		buf.writeBoolean(settings.paused());
		buf.writeInt(settings.targetMspt());
		buf.writeInt(settings.cpuDutyPercent());
		buf.writeInt(settings.neighbourCount());
		buf.writeInt(settings.requestedWorkers());
		IdleAdmission idle = payload.admission();
		buf.writeByte(idle.reason().code());
		buf.writeInt(idle.admittedWorkers());
		buf.writeLong(idle.remainingCpuNanos());
		buf.writeLong(idle.p95TickNanos());
		buf.writeLong(idle.sampleAgeNanos());
		HeapMetrics heap = payload.heap();
		buf.writeLong(heap.reservedBytes());
		buf.writeLong(heap.settledBytes());
		buf.writeLong(heap.peakReservedBytes());
		buf.writeInt(heap.liveReservations());
		buf.writeLong(heap.availableBytes());
		buf.writeLong(heap.limitBytes());
		buf.writeByte(heap.admission().code());
		writeOptional(buf, payload.details(), HydrologyTelemetryCodecs::writeDetails);
	}

	private static RuntimeStatusV2 readRuntime(FriendlyByteBuf buf) {
		long sessionId = buf.readLong();
		long viewId = buf.readLong();
		long sequence = buf.readLong();
		IdleSettings settings = new IdleSettings(readFlag(buf), readFlag(buf), buf.readInt(), buf.readInt(), buf.readInt(), buf.readInt());
		IdleAdmission idle = new IdleAdmission(readCode(buf, IdleReason.values()), buf.readInt(), buf.readLong(), buf.readLong(), buf.readLong());
		HeapMetrics heap = new HeapMetrics(buf.readLong(), buf.readLong(), buf.readLong(), buf.readInt(), buf.readLong(), buf.readLong(),
			readCode(buf, HeapAdmission.values()));
		return new RuntimeStatusV2(sessionId, viewId, sequence, settings, idle, heap, readOptional(buf, HydrologyTelemetryCodecs::readDetails));
	}

	private static void writeDetails(FriendlyByteBuf buf, RuntimeDetails details) {
		WorkCounts activity = details.activity();
		buf.writeInt(activity.queued());
		buf.writeInt(activity.draining());
		buf.writeInt(activity.running());
		buf.writeInt(activity.suspended());
		buf.writeInt(activity.committing());
		buf.writeInt(details.cpu().workerCap());
		buf.writeInt(details.cpu().admittedWorkers());
		RuntimeCounters counters = details.counters();
		buf.writeLong(counters.storeHits());
		buf.writeLong(counters.deferrals());
		buf.writeLong(counters.preemptions());
		buf.writeLong(counters.readyBeforeFirstTouch());
		buf.writeLong(counters.sourceRecalls());
		buf.writeLong(counters.newSolves());
		buf.writeBoolean(details.flightsComplete());
		buf.writeByte(details.flights().size());
		for (Flight flight : details.flights()) {
			writeFlight(buf, flight);
		}
	}

	private static RuntimeDetails readDetails(FriendlyByteBuf buf) {
		WorkCounts activity = new WorkCounts(buf.readInt(), buf.readInt(), buf.readInt(), buf.readInt(), buf.readInt());
		CpuMetrics cpu = new CpuMetrics(buf.readInt(), buf.readInt());
		RuntimeCounters counters = new RuntimeCounters(buf.readLong(), buf.readLong(), buf.readLong(), buf.readLong(), buf.readLong(), buf.readLong());
		boolean complete = readFlag(buf);
		int count = buf.readUnsignedByte();
		if (count > MAX_FLIGHTS || count > buf.readableBytes() / FLIGHT_BYTES) {
			throw new DecoderException("Invalid hydrology flight count " + count);
		}
		List<Flight> flights = new ArrayList<>(count);
		for (int i = 0; i < count; i++) {
			flights.add(readFlight(buf));
		}
		return new RuntimeDetails(activity, cpu, counters, flights, complete);
	}

	private static void writeFlight(FriendlyByteBuf buf, Flight flight) {
		writeLandmassId(buf, flight.landmassId());
		buf.writeByte(flight.origin().code());
		buf.writeByte(flight.state().code());
		writeStage(buf, flight.stage());
		buf.writeLong(flight.elapsedMillis());
		buf.writeLong(flight.activeMillis());
		buf.writeInt(flight.effectiveWorkers());
		buf.writeInt(flight.runningWorkers());
		writeWork(buf, flight.progress());
		buf.writeByte(flight.storeOutcome().code());
	}

	private static Flight readFlight(FriendlyByteBuf buf) {
		return new Flight(readLandmassId(buf), readCode(buf, FlightOrigin.values()), readCode(buf, FlightState.values()), readStage(buf),
			buf.readLong(), buf.readLong(), buf.readInt(), buf.readInt(), readWork(buf), readCode(buf, StoreOutcome.values()));
	}

	private static void writeCreation(FriendlyByteBuf buf, CreationStatusV2 payload) {
		buf.writeLong(payload.sessionId());
		buf.writeLong(payload.requestId());
		buf.writeLong(payload.generationId());
		buf.writeLong(payload.sequence());
		buf.writeByte(payload.event().code());
		CreationCoverage coverage = payload.coverage();
		buf.writeByte(coverage.requestedIslands());
		buf.writeBoolean(coverage.primaryVerified());
		buf.writeByte(coverage.optionalVerified());
		buf.writeByte(coverage.deferred());
		buf.writeByte(coverage.refused());
		buf.writeInt(payload.budgetSeconds());
		buf.writeByte(payload.stopReason().code());
		writeOptional(buf, payload.progress(), HydrologyTelemetryCodecs::writeCreationProgress);
		writeOptional(buf, payload.landmassId(), HydrologyTelemetryCodecs::writeLandmassId);
	}

	private static CreationStatusV2 readCreation(FriendlyByteBuf buf) {
		long sessionId = buf.readLong();
		long requestId = buf.readLong();
		long generationId = buf.readLong();
		long sequence = buf.readLong();
		CreationEvent event = readCode(buf, CreationEvent.values());
		CreationCoverage coverage = new CreationCoverage(buf.readUnsignedByte(), readFlag(buf), buf.readUnsignedByte(),
			buf.readUnsignedByte(), buf.readUnsignedByte());
		int budgetSeconds = buf.readInt();
		CreationStopReason stop = readCode(buf, CreationStopReason.values());
		return new CreationStatusV2(sessionId, requestId, generationId, sequence, event, coverage, budgetSeconds, stop,
			readOptional(buf, HydrologyTelemetryCodecs::readCreationProgress), readOptional(buf, HydrologyTelemetryCodecs::readLandmassId));
	}

	private static void writeCreationProgress(FriendlyByteBuf buf, CreationProgress progress) {
		writeStage(buf, progress.stage());
		writeWork(buf, progress.work());
		buf.writeLong(progress.elapsedMillis());
		buf.writeLong(progress.activeMillis());
		buf.writeLong(progress.commitMillis());
		buf.writeLong(progress.etaMillis());
	}

	private static CreationProgress readCreationProgress(FriendlyByteBuf buf) {
		return new CreationProgress(readStage(buf), readWork(buf), buf.readLong(), buf.readLong(), buf.readLong(), buf.readLong());
	}

	private static void writeArrival(FriendlyByteBuf buf, ArrivalStatusV2 payload) {
		buf.writeLong(payload.eventId());
		buf.writeLong(payload.sequence());
		buf.writeUtf(payload.dimension().toString(), MAX_DIMENSION_LENGTH);
		buf.writeDouble(payload.x());
		buf.writeDouble(payload.y());
		buf.writeDouble(payload.z());
		buf.writeByte(payload.state().code());
		buf.writeByte(payload.reason().code());
		buf.writeLong(payload.queuedMillis());
		buf.writeLong(payload.etaMillis());
		buf.writeVarInt(payload.landmassesReady());
		buf.writeVarInt(payload.landmassesNeeded());
		buf.writeBoolean(payload.cancellable());
	}

	private static ArrivalStatusV2 readArrival(FriendlyByteBuf buf) {
		long eventId = buf.readLong();
		long sequence = buf.readLong();
		String dimensionId = buf.readUtf(MAX_DIMENSION_LENGTH);
		ResourceLocation dimension = ResourceLocation.tryParse(dimensionId);
		if (dimension == null || !dimensionId.equals(dimension.toString())) {
			throw new DecoderException("Invalid hydrology arrival dimension");
		}
		return new ArrivalStatusV2(eventId, sequence, dimension, buf.readDouble(), buf.readDouble(), buf.readDouble(),
			readCode(buf, ArrivalState.values()), readCode(buf, ArrivalReason.values()), buf.readLong(), buf.readLong(),
			buf.readVarInt(), buf.readVarInt(), readFlag(buf));
	}

	private static void writeFrameTiming(FriendlyByteBuf buf, FrameTimingV2 payload) {
		buf.writeLong(payload.sequence());
		buf.writeInt(payload.p95Micros());
		buf.writeInt(payload.p99Micros());
		buf.writeInt(payload.sampleCount());
		buf.writeInt(payload.sampleAgeMillis());
		buf.writeInt(payload.targetMicros());
		buf.writeByte(payload.backlogKind().code());
		buf.writeInt(payload.backlogValue());
		buf.writeBoolean(payload.paused());
	}

	private static FrameTimingV2 readFrameTiming(FriendlyByteBuf buf) {
		return new FrameTimingV2(buf.readLong(), buf.readInt(), buf.readInt(), buf.readInt(), buf.readInt(), buf.readInt(),
			readCode(buf, BacklogKind.values()), buf.readInt(), readFlag(buf));
	}

	private static void writeIdleSettings(FriendlyByteBuf buf, IdleSettingsV2 payload) {
		buf.writeLong(payload.requestId());
		buf.writeLong(payload.sessionId());
		buf.writeBoolean(payload.enabled());
		buf.writeInt(payload.targetMspt());
		buf.writeInt(payload.cpuDutyPercent());
		buf.writeInt(payload.neighbourCount());
	}

	private static IdleSettingsV2 readIdleSettings(FriendlyByteBuf buf) {
		return new IdleSettingsV2(buf.readLong(), buf.readLong(), readFlag(buf), buf.readInt(), buf.readInt(), buf.readInt());
	}

	private static void writeStage(FriendlyByteBuf buf, Stage stage) {
		if (stage == null) {
			buf.writeByte(0);
			return;
		}
		int index = STAGES.indexOf(stage);
		if (index < 0) {
			throw new EncoderException("Unknown hydrology telemetry phase " + stage);
		}
		buf.writeByte(index + 1);
	}

	private static Stage readStage(FriendlyByteBuf buf) {
		int code = buf.readUnsignedByte();
		if (code > STAGES.size()) {
			throw new DecoderException("Unknown hydrology telemetry phase " + code);
		}
		return code == 0 ? null : STAGES.get(code - 1);
	}

	private static void writeWork(FriendlyByteBuf buf, WorkProgress work) {
		buf.writeLong(work.completedUnits());
		buf.writeLong(work.totalUnits());
	}

	private static WorkProgress readWork(FriendlyByteBuf buf) {
		return new WorkProgress(buf.readLong(), buf.readLong());
	}

	private static void writeLandmassId(FriendlyByteBuf buf, String id) {
		buf.writeBytes(HEX.parseHex(id));
	}

	private static String readLandmassId(FriendlyByteBuf buf) {
		byte[] bytes = new byte[LANDMASS_ID_BYTES];
		buf.readBytes(bytes);
		return HEX.formatHex(bytes);
	}

	private static <E extends Enum<E> & WireCode> E readCode(FriendlyByteBuf buf, E[] values) {
		int code = buf.readUnsignedByte();
		for (E value : values) {
			if (value.code() == code) {
				return value;
			}
		}
		throw new DecoderException("Unknown hydrology telemetry tag " + code);
	}

	private static <T> void writeOptional(FriendlyByteBuf buf, T value, BiConsumer<FriendlyByteBuf, T> write) {
		buf.writeBoolean(value != null);
		if (value != null) {
			write.accept(buf, value);
		}
	}

	private static <T> T readOptional(FriendlyByteBuf buf, Function<FriendlyByteBuf, T> read) {
		return readFlag(buf) ? read.apply(buf) : null;
	}

	private static boolean readFlag(FriendlyByteBuf buf) {
		int flag = buf.readUnsignedByte();
		if (flag > 1) {
			throw new DecoderException("Invalid hydrology telemetry flag " + flag);
		}
		return flag == 1;
	}
}
