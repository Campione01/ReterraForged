package raccoonman.reterraforged.network.hydrology;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static raccoonman.reterraforged.network.hydrology.HydrologyTelemetryPayloads.MAX_FLIGHTS;
import static raccoonman.reterraforged.network.hydrology.HydrologyTelemetryPayloads.UNKNOWN;

import java.util.List;
import java.util.function.Consumer;
import java.util.stream.IntStream;

import org.junit.jupiter.api.Test;

import io.netty.buffer.Unpooled;
import io.netty.handler.codec.DecoderException;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.resources.ResourceLocation;
import raccoonman.reterraforged.network.hydrology.HydrologySnapshot.Stage;
import raccoonman.reterraforged.network.hydrology.HydrologyTelemetryPayloads.ArrivalReason;
import raccoonman.reterraforged.network.hydrology.HydrologyTelemetryPayloads.ArrivalState;
import raccoonman.reterraforged.network.hydrology.HydrologyTelemetryPayloads.ArrivalStatusV2;
import raccoonman.reterraforged.network.hydrology.HydrologyTelemetryPayloads.CpuMetrics;
import raccoonman.reterraforged.network.hydrology.HydrologyTelemetryPayloads.CreationCoverage;
import raccoonman.reterraforged.network.hydrology.HydrologyTelemetryPayloads.CreationEvent;
import raccoonman.reterraforged.network.hydrology.HydrologyTelemetryPayloads.CreationProgress;
import raccoonman.reterraforged.network.hydrology.HydrologyTelemetryPayloads.CreationStatusV2;
import raccoonman.reterraforged.network.hydrology.HydrologyTelemetryPayloads.CreationStopReason;
import raccoonman.reterraforged.network.hydrology.HydrologyTelemetryPayloads.Flight;
import raccoonman.reterraforged.network.hydrology.HydrologyTelemetryPayloads.FlightOrigin;
import raccoonman.reterraforged.network.hydrology.HydrologyTelemetryPayloads.FlightState;
import raccoonman.reterraforged.network.hydrology.HydrologyTelemetryPayloads.HeapAdmission;
import raccoonman.reterraforged.network.hydrology.HydrologyTelemetryPayloads.HeapMetrics;
import raccoonman.reterraforged.network.hydrology.HydrologyTelemetryPayloads.IdleAdmission;
import raccoonman.reterraforged.network.hydrology.HydrologyTelemetryPayloads.IdleReason;
import raccoonman.reterraforged.network.hydrology.HydrologyTelemetryPayloads.IdleSettings;
import raccoonman.reterraforged.network.hydrology.HydrologyTelemetryPayloads.RuntimeCounters;
import raccoonman.reterraforged.network.hydrology.HydrologyTelemetryPayloads.RuntimeDetails;
import raccoonman.reterraforged.network.hydrology.HydrologyTelemetryPayloads.RuntimeStatusV2;
import raccoonman.reterraforged.network.hydrology.HydrologyTelemetryPayloads.StoreOutcome;
import raccoonman.reterraforged.network.hydrology.HydrologyTelemetryPayloads.WorkCounts;
import raccoonman.reterraforged.network.hydrology.HydrologyTelemetryPayloads.WorkProgress;

class HydrologyTelemetryCodecTest {
	private static final String LANDMASS_ID = "fedcba9876543210000123456789abcd";
	private static final int RUNTIME_REASON_OFFSET = 3 * Long.BYTES + 2 * Byte.BYTES + 4 * Integer.BYTES;
	private static final int RUNTIME_DETAILS_OFFSET = RUNTIME_REASON_OFFSET + 2 * Byte.BYTES + 2 * Integer.BYTES + 8 * Long.BYTES;
	private static final int FLIGHT_COUNT_OFFSET = RUNTIME_DETAILS_OFFSET + 2 * Byte.BYTES + 7 * Integer.BYTES + 6 * Long.BYTES;
	private static final int CREATION_EVENT_OFFSET = 4 * Long.BYTES;
	private static final ResourceLocation DIMENSION = ResourceLocation.parse("minecraft:overworld");
	private static final int ARRIVAL_STATE_OFFSET = 2 * Long.BYTES + Byte.BYTES + DIMENSION.toString().length() + 3 * Double.BYTES;
	private static final int ARRIVAL_COUNTS_OFFSET = ARRIVAL_STATE_OFFSET + 2 * Byte.BYTES + 2 * Long.BYTES;
	private static final IdleSettings SETTINGS = new IdleSettings(true, false, 35, 25, 2, 0);
	private static final IdleAdmission IDLE = new IdleAdmission(IdleReason.INSUFFICIENT_SAMPLES, 0, 250_000_000, UNKNOWN, UNKNOWN);
	private static final HeapMetrics HEAP = new HeapMetrics(2_000_000, 1_000_000, 3_000_000, 1);

	@Test
	void channelsAreIndependentAndVersioned() {
		assertEquals("4", HydrologyTelemetryPayloads.PROTOCOL_VERSION);
		assertEquals("reterraforged:hydrology/runtime_status_v2", RuntimeStatusV2.TYPE.id().toString());
		assertEquals("reterraforged:hydrology/creation_status_v2", CreationStatusV2.TYPE.id().toString());
		assertEquals("reterraforged:hydrology/arrival_status_v2", ArrivalStatusV2.TYPE.id().toString());
		assertEquals("5", HydrologyPayloads.PROTOCOL_VERSION);
	}

	@Test
	void runtimeBaseReportsUnmeasuredValuesWithoutDetails() {
		RuntimeStatusV2 status = new RuntimeStatusV2(1, 2, 3, SETTINGS, IDLE, HEAP);
		roundTrip(RuntimeStatusV2.CODEC, status, buf -> {
			assertEquals(RUNTIME_DETAILS_OFFSET + 1, buf.writerIndex());
			assertEquals(5, (int) buf.getUnsignedByte(RUNTIME_REASON_OFFSET));
			assertEquals(0, (int) buf.getUnsignedByte(RUNTIME_DETAILS_OFFSET));
		});
		assertNull(status.details());
		assertEquals(UNKNOWN, status.heap().availableBytes());
		assertEquals(HeapAdmission.UNKNOWN, status.heap().admission());

		var fast = new HydrologySnapshot.Settings(0, 1, 1, 1, 1, 1, 1, HydrologySnapshot.Quality.PRESET,
			HydrologySnapshot.Quality.BALANCED, 1_000_000, HydrologySnapshot.FastMode.STANDARD,
			HydrologySnapshot.FastMode.STANDARD, HydrologySnapshot.FastMode.STANDARD);
		var neighbor = new HydrologySnapshot.PreparationNeighbor(LANDMASS_ID, new HydrologySnapshot.Point(16, -16),
			HydrologySnapshot.NeighborState.REFUSED, HydrologySnapshot.NeighborReason.TIME_BUDGET);
		var activity = new HydrologySnapshot.Activity(false, false, 1, 1, 0, 0, 0, 0, 1, 0, 0, 0);
		var snapshot = new HydrologySnapshot(activity, fast, List.of(), null, true, List.of(), List.of(), false, List.of(neighbor));
		var update = new HydrologyPayloads.HydrologyUpdateV1(new HydrologyUpdate(status.sessionId(), status.viewId(), status.sequence(), snapshot));
		roundTrip(HydrologyPayloads.HydrologyUpdateV1.CODEC, update, buf -> {});


		for (IdleReason reason : IdleReason.values()) {
			roundTrip(RuntimeStatusV2.CODEC, new RuntimeStatusV2(1, 2, 3, SETTINGS,
				new IdleAdmission(reason, 0, 0, UNKNOWN, 0), HEAP), buf -> {});
		}
	}

	@Test
	void censusFollowsReadyInTheOneBasedTelemetryTags() {
		int stageTag = FLIGHT_COUNT_OFFSET + Byte.BYTES + 2 * Long.BYTES + 2 * Byte.BYTES;
		roundTrip(RuntimeStatusV2.CODEC, runtimeWithFlights(List.of(flight(0, Stage.READY))),
			buf -> assertEquals(14, (int) buf.getUnsignedByte(stageTag)));
		var census = runtimeWithFlights(List.of(flight(0, Stage.CENSUS)));
		roundTrip(RuntimeStatusV2.CODEC, census, buf -> assertEquals(15, (int) buf.getUnsignedByte(stageTag)));
		roundTrip(RuntimeStatusV2.CODEC, runtimeWithFlights(List.of(flight(0, Stage.RECALCULATING))),
			buf -> assertEquals(16, (int) buf.getUnsignedByte(stageTag)));
		assertRejected(RuntimeStatusV2.CODEC, census, buf -> buf.setByte(stageTag, 17));
	}

	@Test
	void runtimeDetailsRoundTripAtTheFlightLimit() {
		List<Flight> flights = IntStream.range(0, MAX_FLIGHTS).mapToObj(i -> flight(i, Stage.values()[i % Stage.values().length])).toList();
		RuntimeStatusV2 status = runtimeWithFlights(flights);
		roundTrip(RuntimeStatusV2.CODEC, status, buf -> {
			assertEquals(MAX_FLIGHTS, (int) buf.getUnsignedByte(FLIGHT_COUNT_OFFSET));
			assertTrue(buf.writerIndex() <= HydrologyTelemetryCodecs.MAX_RUNTIME_BYTES);
		});
		roundTrip(RuntimeStatusV2.CODEC, runtimeWithFlights(List.of(flight(0, null))), buf -> {});
		assertThrows(IllegalArgumentException.class, () -> runtimeWithFlights(
			IntStream.rangeClosed(0, MAX_FLIGHTS).mapToObj(i -> flight(i, Stage.DOMAIN)).toList()));
	}

	@Test
	void creationEventsPreserveCoverageStopReasonAndUnknownEta() {
		CreationCoverage requested = new CreationCoverage(5, false, 0, 0, 0);
		CreationCoverage settled = new CreationCoverage(5, true, 1, 2, 1);
		CreationProgress progress = new CreationProgress(Stage.READY, new WorkProgress(12, UNKNOWN), 1_000, 900, 50, UNKNOWN);
		roundTrip(CreationStatusV2.CODEC, creation(CreationEvent.REQUESTED, requested, 0, CreationStopReason.NONE, null, null), buf -> {
			assertEquals(0, (int) buf.getUnsignedByte(CREATION_EVENT_OFFSET));
		});
		roundTrip(CreationStatusV2.CODEC, creation(CreationEvent.PRIMARY_READY, settled, 30, CreationStopReason.NONE, progress, LANDMASS_ID), buf -> {
			assertEquals(3, (int) buf.getUnsignedByte(CREATION_EVENT_OFFSET));
			assertTrue(buf.writerIndex() <= HydrologyTelemetryCodecs.MAX_CREATION_BYTES);
		});
		roundTrip(CreationStatusV2.CODEC, creation(CreationEvent.NEIGHBOUR_DEFERRED, settled, 30,
			CreationStopReason.SPAWN_FIRST_POLICY, null, LANDMASS_ID), buf -> assertEquals(4, (int) buf.getUnsignedByte(CREATION_EVENT_OFFSET)));
		roundTrip(CreationStatusV2.CODEC, creation(CreationEvent.STOPPED, settled, 30, CreationStopReason.TIME_BUDGET, progress, null),
			buf -> assertEquals(8, (int) buf.getUnsignedByte(CREATION_EVENT_OFFSET)));
		assertThrows(IllegalArgumentException.class,
			() -> creation(CreationEvent.PRIMARY_READY, requested, 0, CreationStopReason.NONE, null, null));
		assertThrows(IllegalArgumentException.class, () -> new CreationCoverage(2, true, 1, 1, 0));
		assertThrows(IllegalArgumentException.class, () -> new WorkProgress(12, 10));
	}

	@Test
	void arrivalsPreserveExactDestinationAndTerminalState() {
		ResourceLocation maxDimension = ResourceLocation.parse("rtf:" + "a".repeat(HydrologyTelemetryCodecs.MAX_DIMENSION_LENGTH - 4));
		for (ArrivalState state : ArrivalState.values()) {
			boolean terminal = state == ArrivalState.TRANSFERRED || state == ArrivalState.CANCELLED || state == ArrivalState.FAILED;
			ArrivalStatusV2 status = new ArrivalStatusV2(7, 9, maxDimension, -29_999_999.25, -56.5, 29_999_999.75, state,
				ArrivalReason.UNKNOWN, 28, UNKNOWN, !terminal);
			assertEquals(terminal, status.terminal());
			roundTrip(ArrivalStatusV2.CODEC, status, buf -> assertEquals(HydrologyTelemetryCodecs.MAX_ARRIVAL_BYTES, buf.writerIndex()));
		}
		ArrivalStatusV2 queued = arrival(ArrivalState.QUEUED, true);
		assertFalse(queued.terminal());
		assertEquals(UNKNOWN, queued.landmassesReady());
		assertEquals(UNKNOWN, queued.landmassesNeeded());
		roundTrip(ArrivalStatusV2.CODEC, queued, buf -> assertEquals(2, (int) buf.getUnsignedByte(ARRIVAL_STATE_OFFSET)));
		assertThrows(IllegalArgumentException.class, () -> arrival(ArrivalState.FAILED, true));
	}

	@Test
	void arrivalCountsAreVarIntsBetweenEtaAndCancellation() {
		ArrivalStatusV2 status = arrivalWithCounts(130, 300);
		roundTrip(ArrivalStatusV2.CODEC, status, buf -> {
			assertEquals(status.etaMillis(), buf.getLong(ARRIVAL_COUNTS_OFFSET - Long.BYTES));
			assertEquals(ARRIVAL_COUNTS_OFFSET + 5, buf.writerIndex());
			assertEquals(0x8201, buf.getUnsignedShort(ARRIVAL_COUNTS_OFFSET));
			assertEquals(0xAC02, buf.getUnsignedShort(ARRIVAL_COUNTS_OFFSET + Short.BYTES));
			assertEquals(1, (int) buf.getUnsignedByte(ARRIVAL_COUNTS_OFFSET + 2 * Short.BYTES));
		});
	}

	@Test
	void arrivalCountsRoundTripWithIndependentUnknownAndMeasuredBounds() {
		for (ArrivalStatusV2 status : List.of(arrivalWithCounts(0, UNKNOWN), arrivalWithCounts(UNKNOWN, 0),
			arrivalWithCounts(0, 0), arrivalWithCounts(Integer.MAX_VALUE, Integer.MAX_VALUE))) {
			roundTrip(ArrivalStatusV2.CODEC, status, buf -> {});
		}
	}

	@Test
	void arrivalCountsRejectOutOfRangeValuesInBothConstructionAndDecoding() {
		ArrivalStatusV2 valid = arrivalWithCounts(2, 3);
		int[][] invalidCounts = {{-2, 3}, {2, -2}, {3, 2}};
		for (int[] counts : invalidCounts) {
			assertThrows(IllegalArgumentException.class, () -> arrivalWithCounts(counts[0], counts[1]));
			assertRejected(ArrivalStatusV2.CODEC, valid, buf -> {
				buf.writerIndex(ARRIVAL_COUNTS_OFFSET);
				buf.writeVarInt(counts[0]);
				buf.writeVarInt(counts[1]);
				buf.writeBoolean(valid.cancellable());
			});
		}
	}

	@Test
	void rejectsMalformedFramesAndConstruction() {
		RuntimeStatusV2 runtime = runtimeWithFlights(List.of(flight(0, Stage.ANCHOR)));
		assertRejected(RuntimeStatusV2.CODEC, runtime, buf -> buf.setByte(RUNTIME_REASON_OFFSET, 255));
		assertRejected(RuntimeStatusV2.CODEC, runtime, buf -> buf.setByte(RUNTIME_DETAILS_OFFSET, 2));
		assertRejected(RuntimeStatusV2.CODEC, runtime, buf -> buf.setByte(FLIGHT_COUNT_OFFSET, MAX_FLIGHTS + 1));
		assertRejected(RuntimeStatusV2.CODEC, runtime, buf -> buf.setByte(FLIGHT_COUNT_OFFSET, 2));
		assertRejected(RuntimeStatusV2.CODEC, runtime, buf -> buf.writeByte(0));
		assertRejected(RuntimeStatusV2.CODEC, runtime, buf -> buf.writeZero(HydrologyTelemetryCodecs.MAX_RUNTIME_BYTES));
		assertRejected(RuntimeStatusV2.CODEC, runtime, buf -> buf.setLong(0, 0));
		assertRejected(RuntimeStatusV2.CODEC, runtime, buf -> buf.writerIndex(buf.writerIndex() - 1));
		assertThrows(IllegalArgumentException.class, () -> new IdleAdmission(IdleReason.UNKNOWN, 0, 0, -2, UNKNOWN));

		CreationStatusV2 creation = creation(CreationEvent.REQUESTED, new CreationCoverage(1, false, 0, 0, 0),
			UNKNOWN, CreationStopReason.NONE, null, null);
		assertRejected(CreationStatusV2.CODEC, creation, buf -> buf.setByte(CREATION_EVENT_OFFSET, 255));
		assertRejected(CreationStatusV2.CODEC, creation, buf -> buf.writeByte(0));

		ArrivalStatusV2 arrival = arrival(ArrivalState.TRANSFERRED, false);
		assertRejected(ArrivalStatusV2.CODEC, arrival, buf -> buf.setByte(buf.writerIndex() - 1, 1));
		assertRejected(ArrivalStatusV2.CODEC, arrival, buf -> buf.setByte(2 * Long.BYTES + 1, '#'));
		assertRejected(ArrivalStatusV2.CODEC, arrival, buf -> buf.writeByte(0));

		var legacy = new HydrologyPayloads.HydrologyStatusRequestV1(new HydrologyStatusRequest(2, HydrologyStatusRequest.Action.CLOSE,
			null, List.of(), false));
		assertRejected(HydrologyPayloads.HydrologyStatusRequestV1.CODEC, legacy, buf -> buf.writeByte(0));
	}

	private static RuntimeStatusV2 runtimeWithFlights(List<Flight> flights) {
		RuntimeDetails details = new RuntimeDetails(new WorkCounts(2, 1, 1, 1, 0), new CpuMetrics(4, 2),
			new RuntimeCounters(100, 20, 30, 4, 60, UNKNOWN), flights, false);
		HeapMetrics heap = new HeapMetrics(2_000_000, 1_000_000, 3_000_000, 1, 4_000_000, 8_000_000, HeapAdmission.AVAILABLE);
		return new RuntimeStatusV2(1, 2, 3, SETTINGS, IDLE, heap, details);
	}

	private static Flight flight(int index, Stage stage) {
		return new Flight("%032x".formatted(index), FlightOrigin.START_AHEAD, FlightState.DRAINING, stage, 200, 100, 0, 1,
			new WorkProgress(42, UNKNOWN), StoreOutcome.PENDING);
	}

	private static CreationStatusV2 creation(CreationEvent event, CreationCoverage coverage, int budgetSeconds,
		CreationStopReason stop, CreationProgress progress, String landmassId) {
		return new CreationStatusV2(4, 5, 6, 7, event, coverage, budgetSeconds, stop, progress, landmassId);
	}

	private static ArrivalStatusV2 arrival(ArrivalState state, boolean cancellable) {
		return new ArrivalStatusV2(8, 9, DIMENSION, 1.25, 60, -2.5, state, ArrivalReason.NONE, 0, UNKNOWN, cancellable);
	}

	private static ArrivalStatusV2 arrivalWithCounts(int ready, int needed) {
		return new ArrivalStatusV2(8, 9, DIMENSION, 1.25, 60, -2.5, ArrivalState.SOLVING, ArrivalReason.NONE, 20, 6_400, ready, needed, true);
	}

	private static <T> void roundTrip(StreamCodec<RegistryFriendlyByteBuf, T> codec, T payload, Consumer<RegistryFriendlyByteBuf> inspect) {
		RegistryFriendlyByteBuf buf = new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY);
		try {
			codec.encode(buf, payload);
			inspect.accept(buf);
			assertEquals(payload, codec.decode(buf));
			assertFalse(buf.isReadable());
		} finally {
			buf.release();
		}
	}

	private static <T> void assertRejected(StreamCodec<RegistryFriendlyByteBuf, T> codec, T payload, Consumer<RegistryFriendlyByteBuf> mutate) {
		RegistryFriendlyByteBuf buf = new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY);
		try {
			codec.encode(buf, payload);
			mutate.accept(buf);
			assertThrows(DecoderException.class, () -> codec.decode(buf));
		} finally {
			buf.release();
		}
	}
}
