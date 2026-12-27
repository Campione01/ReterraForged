package raccoonman.reterraforged.network.hydrology;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;
import java.util.stream.IntStream;

import org.junit.jupiter.api.Test;

import io.netty.buffer.Unpooled;
import io.netty.handler.codec.DecoderException;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.resources.ResourceLocation;
import raccoonman.reterraforged.network.hydrology.HydrologyControlRequest.RequestKey;
import raccoonman.reterraforged.network.hydrology.HydrologyPayloads.HydrologyControlRequestV1;
import raccoonman.reterraforged.network.hydrology.HydrologyPayloads.HydrologyStatusRequestV1;
import raccoonman.reterraforged.network.hydrology.HydrologyPayloads.HydrologyUpdateV1;
import raccoonman.reterraforged.network.hydrology.HydrologyRiverTile.Detail;
import raccoonman.reterraforged.network.hydrology.HydrologyRiverTile.RiverKind;
import raccoonman.reterraforged.network.hydrology.HydrologyRiverTile.Segment;
import raccoonman.reterraforged.network.hydrology.HydrologySnapshot.Activity;
import raccoonman.reterraforged.network.hydrology.HydrologySnapshot.Bounds;
import raccoonman.reterraforged.network.hydrology.HydrologySnapshot.Landmass;
import raccoonman.reterraforged.network.hydrology.HydrologySnapshot.Origin;
import raccoonman.reterraforged.network.hydrology.HydrologySnapshot.Pending;
import raccoonman.reterraforged.network.hydrology.HydrologySnapshot.Point;
import raccoonman.reterraforged.network.hydrology.HydrologySnapshot.Priority;
import raccoonman.reterraforged.network.hydrology.HydrologySnapshot.Quality;
import raccoonman.reterraforged.network.hydrology.HydrologySnapshot.QueueState;
import raccoonman.reterraforged.network.hydrology.HydrologySnapshot.Reason;
import raccoonman.reterraforged.network.hydrology.HydrologySnapshot.RequestState;
import raccoonman.reterraforged.network.hydrology.HydrologySnapshot.Settings;
import raccoonman.reterraforged.network.hydrology.HydrologySnapshot.Stage;
import raccoonman.reterraforged.network.hydrology.HydrologySnapshot.State;
import raccoonman.reterraforged.network.hydrology.HydrologyStatusRequest.Action;
import raccoonman.reterraforged.network.hydrology.HydrologyUpdate.Availability;
import raccoonman.reterraforged.network.hydrology.HydrologyUpdate.ControlResult;
import raccoonman.reterraforged.network.hydrology.HydrologyUpdate.Result;

class HydrologyPayloadCodecTest {
	private static final String LANDMASS_ID = "fedcba9876543210000123456789abcd";
	private static final HydrologyMapTile.Key TILE = new HydrologyMapTile.Key(-1, 2);
	private static final RequestKey POINT = new RequestKey(-HydrologyLimits.WORLD_LIMIT, HydrologyLimits.WORLD_LIMIT, 0);
	private static final RequestKey RADIUS = new RequestKey(20, -40, HydrologyLimits.MAX_RADIUS);
	private static final Activity ACTIVITY = new Activity(true, false, 1, 2, 3, 4, 5, 6, 100, 60, 7, 8, 9, 10);
	private static final Settings SETTINGS = new Settings(10_000, 0, 20, 8, 20, 32, 2, Quality.PRESET, Quality.BALANCED, 1_000_000);

	private static final int STATUS_TAG = Long.BYTES;
	private static final int STATUS_TILE_COUNT = STATUS_TAG + 2 * Byte.BYTES;
	private static final int CONTROL_TAG = 2 * Long.BYTES;
	private static final int CONTROL_BODY = CONTROL_TAG + Byte.BYTES;
	private static final int UPDATE_TAG = 3 * Long.BYTES;
	private static final int UPDATE_BODY = UPDATE_TAG + Byte.BYTES;
	private static final int MAP_PALETTE_COUNT = UPDATE_BODY + 2 * Integer.BYTES + Long.BYTES + Byte.BYTES;
	private static final int RIVER_DETAIL = UPDATE_BODY + 2 * Integer.BYTES;
	private static final int RIVER_COUNT = RIVER_DETAIL + Byte.BYTES;
	private static final int FIRST_RIVER_SEGMENT = RIVER_COUNT + Short.BYTES;
	private static final int STATUS_ROW_COUNT = UPDATE_BODY + 12 * Integer.BYTES + 4 * Byte.BYTES + 8 * Integer.BYTES + 2 * Byte.BYTES;

	@Test
	void payloadIdsAndVersionAreStable() {
		assertEquals("8", HydrologyPayloads.PROTOCOL_VERSION);
		assertEquals("reterraforged:hydrology/status_request_v1", HydrologyStatusRequestV1.TYPE.id().toString());
		assertEquals("reterraforged:hydrology/control_request_v1", HydrologyControlRequestV1.TYPE.id().toString());
		assertEquals("reterraforged:hydrology/update_v1", HydrologyUpdateV1.TYPE.id().toString());
	}

	@Test
	void statusActionsRoundTripWithTheMaximumViewport() {
		List<HydrologyMapTile.Key> tiles = List.of(TILE, new HydrologyMapTile.Key(-2, -2), new HydrologyMapTile.Key(0, 0),
			new HydrologyMapTile.Key(Math.floorDiv(-HydrologyLimits.WORLD_LIMIT, HydrologyLimits.TILE_BLOCKS),
				HydrologyLimits.WORLD_LIMIT / HydrologyLimits.TILE_BLOCKS));
		HydrologyStatusRequestV1 open = status(Action.OPEN, LANDMASS_ID, tiles, true);
		assertEquals(61, roundTrip(HydrologyStatusRequestV1.CODEC, open, STATUS_TAG, 0));
		assertTrue(61 <= HydrologyLimits.MAX_REQUEST_BYTES);
		roundTrip(HydrologyStatusRequestV1.CODEC, status(Action.REFRESH, null, List.of(), false), STATUS_TAG, 1);
		roundTrip(HydrologyStatusRequestV1.CODEC, status(Action.CLOSE, null, List.of(), false), STATUS_TAG, 2);
	}

	@Test
	void everyControlAndQualityRoundTrips() {
		roundTrip(HydrologyControlRequestV1.CODEC, control(new HydrologyControlRequest.SetPaused(false)), CONTROL_TAG, 0);
		roundTrip(HydrologyControlRequestV1.CODEC, control(new HydrologyControlRequest.SetPaused(true)), CONTROL_TAG, 0);
		roundTrip(HydrologyControlRequestV1.CODEC, control(new HydrologyControlRequest.SetStartAhead(0)), CONTROL_TAG, 1);
		roundTrip(HydrologyControlRequestV1.CODEC, control(new HydrologyControlRequest.SetStartAhead(HydrologyLimits.MAX_START_AHEAD)), CONTROL_TAG, 1);
		roundTrip(HydrologyControlRequestV1.CODEC, control(new HydrologyControlRequest.SetWorkers(0, 128)), CONTROL_TAG, 2);
		for (Quality quality : Quality.values()) {
			roundTrip(HydrologyControlRequestV1.CODEC, control(new HydrologyControlRequest.SetQuality(quality)), CONTROL_TAG, 3);
		}
		for (var mode : HydrologySnapshot.FastMode.values()) {
			roundTrip(HydrologyControlRequestV1.CODEC, control(new HydrologyControlRequest.SetFastMode(mode)), CONTROL_TAG, 7);
			roundTrip(HydrologyControlRequestV1.CODEC, control(new HydrologyControlRequest.PregenerateLandmass(LANDMASS_ID, mode)), CONTROL_TAG, 4);
			roundTrip(HydrologyControlRequestV1.CODEC, control(new HydrologyControlRequest.Pregenerate(RADIUS, mode)), CONTROL_TAG, 5);
		}
		int idControlBytes = roundTrip(HydrologyControlRequestV1.CODEC, control(new HydrologyControlRequest.PregenerateLandmass(LANDMASS_ID)), CONTROL_TAG, 4);
		assertEquals(34, idControlBytes);
		assertTrue(idControlBytes <= HydrologyLimits.MAX_REQUEST_BYTES);
		roundTrip(HydrologyControlRequestV1.CODEC, control(new HydrologyControlRequest.Pregenerate(POINT)), CONTROL_TAG, 5);
		roundTrip(HydrologyControlRequestV1.CODEC, control(new HydrologyControlRequest.Pregenerate(RADIUS)), CONTROL_TAG, 5);
		roundTrip(HydrologyControlRequestV1.CODEC, control(new HydrologyControlRequest.Cancel(new RequestKey(20, -40, 5000))), CONTROL_TAG, 6);
	}

	@Test
	void snapshotReasonTagsKeepTheirWireValues() {
		var reasons = List.of(Reason.NONE, Reason.WORLD_REFUSAL, Reason.OVER_NODE_BUDGET, Reason.OPEN_DOMAIN,
			Reason.DAMAGED_ENTRY, Reason.STALE_ENTRY, Reason.NOT_ENOUGH_MEMORY, Reason.IO_ERROR, Reason.NOT_AVAILABLE,
			Reason.NO_OWNED_LAND, Reason.OUTSIDE_BORDER, Reason.CAPACITY, Reason.ADAPTIVE_SUPPORT_UNCERTIFIED, Reason.FULL_MODE_TOO_LARGE,
			Reason.QUICK_HYDROLOGY, Reason.FULL_MODE_MEMORY, Reason.NO_COASTAL_BASIN);
		// Empty rows, absent cursor, pending count, request key and request state precede the first reason.
		int offset = STATUS_ROW_COUNT + 2 * Short.BYTES + 2 * Byte.BYTES + 3 * Integer.BYTES;
		for (int tag = 0; tag < reasons.size(); tag++) {
			var pending = new Pending(POINT, RequestState.QUEUED, reasons.get(tag), 0, 0);
			var snapshot = new HydrologySnapshot(ACTIVITY, SETTINGS, List.of(), null, true, List.of(pending), List.of());
			roundTrip(HydrologyUpdateV1.CODEC, update(snapshot), offset, tag);
		}
		var pending = new Pending(POINT, RequestState.QUEUED, Reason.FULL_MODE_TOO_LARGE, 0, 0);
		var snapshot = new HydrologySnapshot(ACTIVITY, SETTINGS, List.of(), null, true, List.of(pending), List.of());
		malformed(HydrologyUpdateV1.CODEC, update(snapshot), buf -> buf.setByte(offset, reasons.size()));
	}

	@Test
	void recalculatingUsesMainProtocolStageTagFifteen() {
		var row = new Landmass(LANDMASS_ID, null, null, State.COMPUTING, QueueState.NONE, null, Stage.RECALCULATING,
			954, 16, null, 0, 100, -1, 300, Reason.NONE, Origin.LIVE, 370, 60_000);
		var frame = update(new HydrologySnapshot(ACTIVITY, SETTINGS, List.of(row), null, true, List.of(), List.of()));
		int stageTag = STATUS_ROW_COUNT + Short.BYTES + 2 * Long.BYTES + 6 * Byte.BYTES;
		roundTrip(HydrologyUpdateV1.CODEC, frame, stageTag, 15);
	}

	@Test
	void liveRowsKeepTheStageFractionSeparateFromOverallProgressAndCarryTheFullEta() {
		var row = new Landmass(LANDMASS_ID, null, null, State.COMPUTING, QueueState.NONE, null, Stage.CENSUS,
			954, 16, null, 0, 100, -1, 300, Reason.NONE, Origin.LIVE, 50, 3_000_000_001L);
		var frame = update(new HydrologySnapshot(ACTIVITY, SETTINGS, List.of(row), null, true, List.of(), List.of()));
		// Row count, id, four presence flags, state and queue state precede the stage tag.
		int stageTag = STATUS_ROW_COUNT + Short.BYTES + 2 * Long.BYTES + 6 * Byte.BYTES;
		int bytes = roundTrip(HydrologyUpdateV1.CODEC, frame, stageTag, 14);
		// After the row there is just the absent cursor and two empty lists.
		int eta = bytes - Byte.BYTES - 2 * Short.BYTES - Long.BYTES;
		malformed(HydrologyUpdateV1.CODEC, frame, buf -> buf.setByte(stageTag, 16));
		malformed(HydrologyUpdateV1.CODEC, frame, buf -> buf.setShort(eta - Short.BYTES, -2));
		malformed(HydrologyUpdateV1.CODEC, frame, buf -> buf.setShort(eta - Short.BYTES, 1001));
		malformed(HydrologyUpdateV1.CODEC, frame, buf -> buf.setLong(eta, -2));
	}

	@Test
	void snapshotRoundTripsForGuestsAndWithEveryCollectionFull() {
		HydrologySnapshot guest = new HydrologySnapshot(ACTIVITY, null, List.of(), null, false, List.of(), List.of());
		assertEquals(77, roundTrip(HydrologyUpdateV1.CODEC, update(guest), UPDATE_TAG, 0));

		List<Landmass> entries = IntStream.range(0, HydrologyLimits.MAX_STATUS_ROWS)
			.mapToObj(i -> new Landmass(landmassId(i), new Point(-197_001, 899_002), new Bounds(-200_000, 895_000, -190_000, 900_000),
				cycle(State.values(), i), cycle(QueueState.values(), i), cycle(Priority.values(), i), cycle(Stage.values(), i),
				1000 - i, 16, cycle(new Quality[] {Quality.DRAFT, Quality.FAST, Quality.BALANCED, Quality.DETAILED}, i),
				1_000_000, 1_800_000_000_000L, 1_800_000_009_000L, 9000, cycle(Reason.values(), i), cycle(Origin.values(), i)))
			.toList();
		List<Pending> pending = IntStream.range(0, HydrologyLimits.MAX_PENDING_ROWS)
			.mapToObj(i -> new Pending(new RequestKey(i, -i, i * 16), cycle(RequestState.values(), i), cycle(Reason.values(), i), 40, i,
				cycle(HydrologySnapshot.FastMode.values(), i)))
			.toList();
		List<State> ownerStates = IntStream.range(0, HydrologyLimits.MAX_TILE_OWNERS).mapToObj(i -> cycle(State.values(), i)).toList();
		List<HydrologyMapTile.States> tileStates = IntStream.range(0, HydrologyLimits.MAX_TILES)
			.mapToObj(i -> new HydrologyMapTile.States(new HydrologyMapTile.Key(-1, i), 12, ownerStates))
			.toList();
		HydrologySnapshot full = new HydrologySnapshot(ACTIVITY, SETTINGS, entries, LANDMASS_ID, true, pending, tileStates);
		int size = roundTrip(HydrologyUpdateV1.CODEC, update(full), UPDATE_TAG, 0);
		assertEquals(7730, size);
		assertTrue(size <= HydrologyLimits.MAX_UPDATE_BYTES);

		var fast = new Settings(10_000, 0, 20, 8, 20, 32, 2, Quality.PRESET, Quality.BALANCED, 1_000_000,
			HydrologySnapshot.FastMode.PRESET, HydrologySnapshot.FastMode.FAST, HydrologySnapshot.FastMode.FAST);
		var neighbors = IntStream.range(0, HydrologyLimits.MAX_PREPARATION_NEIGHBORS)
			.mapToObj(i -> {
				var reason = cycle(HydrologySnapshot.NeighborReason.values(), i);
				var state = reason == HydrologySnapshot.NeighborReason.EXPLORATION
					? HydrologySnapshot.NeighborState.DEFERRED : HydrologySnapshot.NeighborState.REFUSED;
				return new HydrologySnapshot.PreparationNeighbor(landmassId(1000 + i), new Point(i, -i), state, reason);
			}).toList();
		var extended = new HydrologySnapshot(ACTIVITY, fast, entries, LANDMASS_ID, true, pending, tileStates, false, neighbors);
		assertTrue(roundTrip(HydrologyUpdateV1.CODEC, update(extended), UPDATE_TAG, 0) <= HydrologyLimits.MAX_UPDATE_BYTES);
		var fixed = new HydrologySnapshot(ACTIVITY, null, List.of(), null, true, List.of(), List.of(), true, neighbors, true);
		roundTrip(HydrologyUpdateV1.CODEC, update(fixed), UPDATE_TAG, 0);
		malformed(HydrologyUpdateV1.CODEC, update(extended), buf -> buf.setByte(buf.writerIndex() - 1, 255));

		Landmass restored = new Landmass(LANDMASS_ID, null, null, State.READY, QueueState.NONE, null, null, -1, 0, null, 0,
			-1, -1, -1, Reason.NONE, Origin.COMMITTED_METADATA);
		assertEquals(-1, restored.stageProgressPermille());
		assertEquals(-1, restored.estimatedRemainingMillis());
		HydrologySnapshot restoredPage = new HydrologySnapshot(ACTIVITY, SETTINGS, List.of(restored), null, true, List.of(), List.of());
		roundTrip(HydrologyUpdateV1.CODEC, update(restoredPage), UPDATE_TAG, 0);
	}

	@Test
	void fullMapTileUsesUnsignedSamplesAndFitsItsCap() {
		byte[] samples = new byte[HydrologyLimits.TILE_SIDE * HydrologyLimits.TILE_SIDE];
		for (int i = 0; i < samples.length; i++) {
			samples[i] = (byte) i;
		}
		List<HydrologyMapTile.Owner> owners = IntStream.range(0, HydrologyLimits.MAX_TILE_OWNERS)
			.mapToObj(i -> new HydrologyMapTile.Owner(landmassId(i), cycle(State.values(), i)))
			.toList();
		HydrologyMapTile tile = new HydrologyMapTile(TILE, Long.MAX_VALUE, false, samples, owners);
		int size = roundTrip(HydrologyUpdateV1.CODEC, update(tile), UPDATE_TAG, 1);
		assertEquals(8441, size);
		assertTrue(size <= HydrologyLimits.MAX_MAP_BYTES);
	}

	@Test
	void riverDetailRoundTripsAtTheMaximumSegmentCount() {
		List<Segment> full = IntStream.range(0, HydrologyLimits.MAX_RIVER_SEGMENTS)
			.mapToObj(i -> new Segment(i, 1, HydrologyLimits.TILE_BLOCKS, 10 + i, i % 256, cycle(RiverKind.values(), i)))
			.toList();
		int size = roundTrip(HydrologyUpdateV1.CODEC, update(new HydrologyRiverTile(TILE, Detail.PARTIAL, full)), UPDATE_TAG, 2);
		assertEquals(5156, size);
		assertTrue(size <= HydrologyLimits.MAX_RIVER_BYTES);
		roundTrip(HydrologyUpdateV1.CODEC, update(new HydrologyRiverTile(TILE, Detail.AVAILABLE, full.subList(0, 1))), UPDATE_TAG, 2);
		roundTrip(HydrologyUpdateV1.CODEC, update(new HydrologyRiverTile(TILE, Detail.NOT_RESIDENT, List.of())), UPDATE_TAG, 2);
	}

	@Test
	void connectionWideAndCorrelatedUpdatesRoundTrip() {
		for (HydrologyAvailability state : HydrologyAvailability.values()) {
			HydrologyUpdateV1 availability = new HydrologyUpdateV1(new HydrologyUpdate(0, 0, 7, new Availability(state)));
			roundTrip(HydrologyUpdateV1.CODEC, availability, UPDATE_TAG, 3);
		}
		for (Result result : Result.values()) {
			HydrologyUpdateV1 reply = new HydrologyUpdateV1(new HydrologyUpdate(5, 0, 8, new ControlResult(3, result, RADIUS, 4)));
			roundTrip(HydrologyUpdateV1.CODEC, reply, UPDATE_TAG, 4);
		}
		HydrologyUpdateV1 denied = new HydrologyUpdateV1(new HydrologyUpdate(0, 0, 9, new ControlResult(4, Result.DENIED, null, 0)));
		roundTrip(HydrologyUpdateV1.CODEC, denied, UPDATE_TAG, 4);
	}

	@Test
	void rejectsOversizeEnvelopesBeforeReadingThemAndEnforcesSmallerTileCaps() {
		rejectOversizeEnvelope(HydrologyStatusRequestV1.CODEC, HydrologyLimits.MAX_REQUEST_BYTES);
		rejectOversizeEnvelope(HydrologyControlRequestV1.CODEC, HydrologyLimits.MAX_REQUEST_BYTES);
		rejectOversizeEnvelope(HydrologyUpdateV1.CODEC, HydrologyLimits.MAX_UPDATE_BYTES);
		rejectOversizeTile(update(emptyMapTile()), HydrologyLimits.MAX_MAP_BYTES);
		rejectOversizeTile(update(emptyRiverTile()), HydrologyLimits.MAX_RIVER_BYTES);
	}

	@Test
	void rejectsMalformedStatusActionsIdsViewportCountsAndCoordinates() {
		HydrologyStatusRequestV1 valid = status(Action.OPEN, null, List.of(TILE, new HydrologyMapTile.Key(1, 2)), true);
		malformed(HydrologyStatusRequestV1.CODEC, valid, buf -> buf.setByte(STATUS_TAG, 255));
		malformed(HydrologyStatusRequestV1.CODEC, valid, buf -> buf.setByte(STATUS_TAG + Byte.BYTES, 2));
		malformed(HydrologyStatusRequestV1.CODEC, valid, buf -> buf.setLong(0, 0));
		malformed(HydrologyStatusRequestV1.CODEC, valid, buf -> buf.setShort(STATUS_TILE_COUNT, 65535));
		malformed(HydrologyStatusRequestV1.CODEC, valid, buf -> buf.setShort(STATUS_TILE_COUNT, HydrologyLimits.MAX_TILES));
		malformed(HydrologyStatusRequestV1.CODEC, valid, buf -> buf.setInt(STATUS_TILE_COUNT + Short.BYTES, Integer.MAX_VALUE));
		malformed(HydrologyStatusRequestV1.CODEC, valid, buf -> buf.setInt(STATUS_TILE_COUNT + Short.BYTES + 2 * Integer.BYTES, TILE.x()));
		malformed(HydrologyStatusRequestV1.CODEC, status(Action.CLOSE, null, List.of(), false), buf -> buf.writeByte(0));
	}

	@Test
	void rejectsMalformedControlTagsBoundsAndTruncatedIds() {
		HydrologyControlRequestV1 valid = control(new HydrologyControlRequest.Pregenerate(RADIUS));
		malformed(HydrologyControlRequestV1.CODEC, valid, buf -> buf.setByte(CONTROL_TAG, 255));
		malformed(HydrologyControlRequestV1.CODEC, valid, buf -> buf.setByte(buf.writerIndex() - 1, 255));
		malformed(HydrologyControlRequestV1.CODEC, valid, buf -> buf.setLong(Long.BYTES, 0));
		malformed(HydrologyControlRequestV1.CODEC, valid, buf -> buf.setInt(CONTROL_BODY, HydrologyLimits.WORLD_LIMIT + 1));
		malformed(HydrologyControlRequestV1.CODEC, valid, buf -> buf.setInt(CONTROL_BODY + 2 * Integer.BYTES, HydrologyLimits.MAX_RADIUS + 1));
		malformed(HydrologyControlRequestV1.CODEC, control(new HydrologyControlRequest.SetStartAhead(0)),
			buf -> buf.setInt(CONTROL_BODY, HydrologyLimits.MAX_START_AHEAD + 1));
		malformed(HydrologyControlRequestV1.CODEC, control(new HydrologyControlRequest.SetWorkers(0, 0)),
			buf -> buf.setInt(CONTROL_BODY, -1));
		malformed(HydrologyControlRequestV1.CODEC, control(new HydrologyControlRequest.SetQuality(Quality.FAST)),
			buf -> buf.setByte(CONTROL_BODY, 255));
		malformed(HydrologyControlRequestV1.CODEC, control(new HydrologyControlRequest.PregenerateLandmass(LANDMASS_ID)),
			buf -> buf.writerIndex(buf.writerIndex() - 1));
		malformed(HydrologyControlRequestV1.CODEC, control(new HydrologyControlRequest.SetFastMode(HydrologySnapshot.FastMode.FAST)),
			buf -> buf.setByte(CONTROL_BODY, 255));
	}

	@Test
	void rejectsMalformedUpdateTagsIdentitiesAndCounts() {
		HydrologyUpdateV1 available = update(new Availability(HydrologyAvailability.AVAILABLE));
		malformed(HydrologyUpdateV1.CODEC, available, buf -> buf.setByte(UPDATE_TAG, 255));
		malformed(HydrologyUpdateV1.CODEC, available, buf -> buf.setByte(UPDATE_BODY, 255));
		malformed(HydrologyUpdateV1.CODEC, available, buf -> buf.setLong(2 * Long.BYTES, 0));
		malformed(HydrologyUpdateV1.CODEC, available, buf -> buf.writeByte(0));

		HydrologySnapshot empty = new HydrologySnapshot(ACTIVITY, SETTINGS, List.of(), null, false, List.of(), List.of());
		HydrologyUpdateV1 snapshot = update(empty);
		int pendingCount = STATUS_ROW_COUNT + Short.BYTES + Byte.BYTES;
		int tileCount = pendingCount + Short.BYTES;
		malformed(HydrologyUpdateV1.CODEC, snapshot, buf -> buf.setShort(STATUS_ROW_COUNT, HydrologyLimits.MAX_STATUS_ROWS + 1));
		malformed(HydrologyUpdateV1.CODEC, snapshot, buf -> buf.setShort(pendingCount, HydrologyLimits.MAX_PENDING_ROWS + 1));
		malformed(HydrologyUpdateV1.CODEC, snapshot, buf -> buf.setShort(tileCount, HydrologyLimits.MAX_TILES + 1));

		HydrologyUpdateV1 map = update(emptyMapTile());
		malformed(HydrologyUpdateV1.CODEC, map, buf -> buf.setLong(0, 0));
		malformed(HydrologyUpdateV1.CODEC, map, buf -> buf.setShort(MAP_PALETTE_COUNT, HydrologyLimits.MAX_TILE_OWNERS + 1));
		malformed(HydrologyUpdateV1.CODEC, map, buf -> buf.setShort(MAP_PALETTE_COUNT, 1));
		malformed(HydrologyUpdateV1.CODEC, map, buf -> buf.setByte(buf.writerIndex() - 1, HydrologyMapTile.FIRST_OWNER));
		malformed(HydrologyUpdateV1.CODEC, map, buf -> buf.writerIndex(buf.writerIndex() - 1));

		HydrologyUpdateV1 river = update(new HydrologyRiverTile(TILE, Detail.PARTIAL, List.of(new Segment(1, 2, 3, 4, 7, RiverKind.ACTIVE))));
		malformed(HydrologyUpdateV1.CODEC, river, buf -> buf.setShort(RIVER_COUNT, HydrologyLimits.MAX_RIVER_SEGMENTS + 1));
		malformed(HydrologyUpdateV1.CODEC, river, buf -> buf.setByte(RIVER_DETAIL, 2));
		malformed(HydrologyUpdateV1.CODEC, river, buf -> buf.setShort(FIRST_RIVER_SEGMENT, HydrologyLimits.TILE_BLOCKS + 1));
	}

	@Test
	void sharedServerSendGateRequiresTheCurrentClientboundChannelForEveryDelivery() {
		Set<ResourceLocation> negotiated = new HashSet<>();
		List<ResourceLocation> checked = new ArrayList<>();
		List<HydrologyUpdateV1> sent = new ArrayList<>();
		HydrologyUpdateV1 update = update(new Availability(HydrologyAvailability.AVAILABLE));
		Consumer<HydrologyUpdate> reply = value -> HydrologyPayloads.sendUpdateIfSupported(value, type -> {
			checked.add(type.id());
			return negotiated.contains(type.id());
		}, sent::add);

		reply.accept(update.update());
		negotiated.add(ResourceLocation.parse("reterraforged:hydrology/update_v0"));
		reply.accept(update.update());
		negotiated.add(HydrologyStatusRequestV1.TYPE.id());
		negotiated.add(HydrologyControlRequestV1.TYPE.id());
		reply.accept(update.update());
		assertTrue(sent.isEmpty());

		negotiated.add(HydrologyUpdateV1.TYPE.id());
		reply.accept(update.update());
		assertEquals(List.of(update), sent);

		negotiated.clear();
		reply.accept(update.update());
		assertEquals(List.of(update), sent);
		assertEquals(List.of(update.type().id(), update.type().id(), update.type().id(), update.type().id(), update.type().id()), checked);
	}

	private static HydrologyStatusRequestV1 status(Action action, String cursor, List<HydrologyMapTile.Key> tiles, boolean riverDetail) {
		return new HydrologyStatusRequestV1(new HydrologyStatusRequest(Long.MAX_VALUE, action, cursor, tiles, riverDetail));
	}

	private static HydrologyControlRequestV1 control(HydrologyControlRequest.Control value) {
		return new HydrologyControlRequestV1(new HydrologyControlRequest(Long.MAX_VALUE, 45, value));
	}

	@Test
	void anUncertifiedNeighborRoundTripsWithItsOwnTag() {
		var neighbor = new HydrologySnapshot.PreparationNeighbor(landmassId(7), new Point(64, -64), HydrologySnapshot.NeighborState.REFUSED,
			HydrologySnapshot.NeighborReason.ADAPTIVE_SUPPORT_UNCERTIFIED);
		var snapshot = new HydrologySnapshot(ACTIVITY, null, List.of(), null, true, List.of(), List.of(), true, List.of(neighbor));
		RegistryFriendlyByteBuf buf = buffer();
		try {
			HydrologyUpdateV1.CODEC.encode(buf, update(snapshot));
			assertEquals(3, (int) buf.getUnsignedByte(buf.writerIndex() - 1), "the reason is the last byte, tagged 3");
			assertEquals(update(snapshot), HydrologyUpdateV1.CODEC.decode(buf));
		} finally {
			buf.release();
		}
	}

	private static HydrologyUpdateV1 update(HydrologyUpdate.Body body) {
		return new HydrologyUpdateV1(new HydrologyUpdate(81, 37, 49, body));
	}

	private static HydrologyMapTile emptyMapTile() {
		return new HydrologyMapTile(TILE, 12, true, new byte[HydrologyLimits.TILE_SIDE * HydrologyLimits.TILE_SIDE], List.of());
	}

	private static HydrologyRiverTile emptyRiverTile() {
		return new HydrologyRiverTile(TILE, Detail.NOT_RESIDENT, List.of());
	}

	private static String landmassId(int index) {
		return "0000000000000000" + java.util.HexFormat.of().toHexDigits((long) index);
	}

	private static <E> E cycle(E[] values, int index) {
		return values[index % values.length];
	}

	private static RegistryFriendlyByteBuf buffer() {
		return new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY);
	}

	private static <T> int roundTrip(StreamCodec<RegistryFriendlyByteBuf, T> codec, T value, int tagOffset, int tag) {
		RegistryFriendlyByteBuf buf = buffer();
		try {
			codec.encode(buf, value);
			int size = buf.readableBytes();
			assertEquals(tag, (int) buf.getUnsignedByte(tagOffset));
			assertEquals(value, codec.decode(buf));
			assertFalse(buf.isReadable());
			return size;
		} finally {
			buf.release();
		}
	}

	private static <T> void malformed(StreamCodec<RegistryFriendlyByteBuf, T> codec, T value, Consumer<RegistryFriendlyByteBuf> mutate) {
		RegistryFriendlyByteBuf buf = buffer();
		try {
			codec.encode(buf, value);
			mutate.accept(buf);
			assertThrows(DecoderException.class, () -> codec.decode(buf));
		} finally {
			buf.release();
		}
	}

	private static <T> void rejectOversizeEnvelope(StreamCodec<RegistryFriendlyByteBuf, T> codec, int limit) {
		RegistryFriendlyByteBuf buf = buffer();
		try {
			buf.writeZero(limit + 1);
			DecoderException failure = assertThrows(DecoderException.class, () -> codec.decode(buf));
			assertTrue(failure.getMessage().contains("exceeds " + limit + " bytes"));
			assertEquals(0, buf.readerIndex());
		} finally {
			buf.release();
		}
	}

	private static void rejectOversizeTile(HydrologyUpdateV1 tile, int limit) {
		RegistryFriendlyByteBuf buf = buffer();
		try {
			HydrologyUpdateV1.CODEC.encode(buf, tile);
			buf.writeZero(limit + 1 - buf.readableBytes());
			DecoderException failure = assertThrows(DecoderException.class, () -> HydrologyUpdateV1.CODEC.decode(buf));
			assertTrue(failure.getMessage().contains("exceeds " + limit + " bytes"));
			assertEquals(UPDATE_BODY, buf.readerIndex());
		} finally {
			buf.release();
		}
	}
}
