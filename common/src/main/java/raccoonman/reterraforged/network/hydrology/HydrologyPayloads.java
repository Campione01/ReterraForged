package raccoonman.reterraforged.network.hydrology;

import static java.util.Map.entry;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;

import io.netty.handler.codec.DecoderException;
import io.netty.handler.codec.EncoderException;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import raccoonman.reterraforged.RTFCommon;
import raccoonman.reterraforged.network.hydrology.HydrologyControlRequest.RequestKey;
import raccoonman.reterraforged.network.hydrology.HydrologyRiverTile.Detail;
import raccoonman.reterraforged.network.hydrology.HydrologyRiverTile.RiverKind;
import raccoonman.reterraforged.network.hydrology.HydrologySnapshot.Activity;
import raccoonman.reterraforged.network.hydrology.HydrologySnapshot.Bounds;
import raccoonman.reterraforged.network.hydrology.HydrologySnapshot.Landmass;
import raccoonman.reterraforged.network.hydrology.HydrologySnapshot.Origin;
import raccoonman.reterraforged.network.hydrology.HydrologySnapshot.Pending;
import raccoonman.reterraforged.network.hydrology.HydrologySnapshot.Point;
import raccoonman.reterraforged.network.hydrology.HydrologySnapshot.Priority;
import raccoonman.reterraforged.network.hydrology.HydrologySnapshot.Quality;
import raccoonman.reterraforged.network.hydrology.HydrologySnapshot.FastMode;
import raccoonman.reterraforged.network.hydrology.HydrologySnapshot.NeighborReason;
import raccoonman.reterraforged.network.hydrology.HydrologySnapshot.NeighborState;
import raccoonman.reterraforged.network.hydrology.HydrologySnapshot.PreparationNeighbor;
import raccoonman.reterraforged.network.hydrology.HydrologySnapshot.QueueState;
import raccoonman.reterraforged.network.hydrology.HydrologySnapshot.Reason;
import raccoonman.reterraforged.network.hydrology.HydrologySnapshot.RequestState;
import raccoonman.reterraforged.network.hydrology.HydrologySnapshot.Settings;
import raccoonman.reterraforged.network.hydrology.HydrologySnapshot.Stage;
import raccoonman.reterraforged.network.hydrology.HydrologySnapshot.State;
import raccoonman.reterraforged.network.hydrology.HydrologyStatusRequest.Action;
import raccoonman.reterraforged.network.hydrology.HydrologyUpdate.Availability;
import raccoonman.reterraforged.network.hydrology.HydrologyUpdate.ControlResult;
import raccoonman.reterraforged.network.hydrology.HydrologyUpdate.Kind;
import raccoonman.reterraforged.network.hydrology.HydrologyUpdate.Result;

/** The shared v1 play payloads. The game frames one payload per custom payload packet. */
public final class HydrologyPayloads {
	public static final String PROTOCOL_VERSION = "8";

	private static final HexFormat HEX = HexFormat.of();
	private static final int ID_BYTES = 2 * Long.BYTES;
	private static final int UPDATE_HEADER_BYTES = 3 * Long.BYTES + Byte.BYTES;
	private static final int TILE_KEY_BYTES = 2 * Integer.BYTES;
	private static final int MAP_SAMPLE_BYTES = HydrologyLimits.TILE_SIDE * HydrologyLimits.TILE_SIDE;
	private static final int MAP_OWNER_BYTES = ID_BYTES + Byte.BYTES;
	private static final int RIVER_SEGMENT_BYTES = 4 * Short.BYTES + 2 * Byte.BYTES;
	private static final int LANDMASS_MIN_BYTES = ID_BYTES + 9 * Byte.BYTES + 2 * Short.BYTES + 2 * Integer.BYTES + 4 * Long.BYTES;
	private static final int PENDING_BYTES = 5 * Integer.BYTES + 3 * Byte.BYTES;
	private static final int TILE_STATES_MIN_BYTES = TILE_KEY_BYTES + Long.BYTES + Short.BYTES;

	private static final int SET_PAUSED = 0;
	private static final int SET_START_AHEAD = 1;
	private static final int SET_WORKERS = 2;
	private static final int SET_QUALITY = 3;
	private static final int PREGENERATE_LANDMASS = 4;
	private static final int PREGENERATE = 5;
	private static final int CANCEL = 6;
	private static final int SET_FAST_MODE = 7;

	// These assignments are part of the v1 format and independent of the DTO enum order.
	private static final StreamCodec<FriendlyByteBuf, Action> ACTION = tags(Map.of(
		Action.OPEN, 0, Action.REFRESH, 1, Action.CLOSE, 2));
	private static final StreamCodec<FriendlyByteBuf, Kind> KIND = tags(Map.of(
		Kind.SNAPSHOT, 0, Kind.MAP_TILE, 1, Kind.RIVER_TILE, 2, Kind.AVAILABILITY, 3, Kind.CONTROL_RESULT, 4));
	private static final StreamCodec<FriendlyByteBuf, HydrologyAvailability> AVAILABILITY = tags(Map.of(
		HydrologyAvailability.DISCONNECTED, 0, HydrologyAvailability.CONNECTING, 1, HydrologyAvailability.UNSUPPORTED, 2,
		HydrologyAvailability.WORLD_UNAVAILABLE, 3, HydrologyAvailability.AVAILABLE, 4));
	private static final StreamCodec<FriendlyByteBuf, Quality> QUALITY = tags(Map.of(
		Quality.PRESET, 0, Quality.DRAFT, 1, Quality.FAST, 2, Quality.BALANCED, 3, Quality.DETAILED, 4));
	private static final StreamCodec<FriendlyByteBuf, FastMode> FAST_MODE = tags(Map.of(
		FastMode.PRESET, 0, FastMode.STANDARD, 1, FastMode.FAST, 2));
	private static final StreamCodec<FriendlyByteBuf, NeighborState> NEIGHBOR_STATE = tags(Map.of(
		NeighborState.DEFERRED, 0, NeighborState.REFUSED, 1));
	private static final StreamCodec<FriendlyByteBuf, NeighborReason> NEIGHBOR_REASON = tags(Map.of(
		NeighborReason.EXPLORATION, 0, NeighborReason.TIME_BUDGET, 1, NeighborReason.NODE_BUDGET, 2,
		NeighborReason.ADAPTIVE_SUPPORT_UNCERTIFIED, 3));
	private static final StreamCodec<FriendlyByteBuf, State> STATE = tags(Map.of(
		State.UNCOMPUTED, 0, State.QUEUED, 1, State.COMPUTING, 2, State.READY, 3, State.REFUSED, 4,
		State.DAMAGED, 5, State.TEMPORARILY_UNAVAILABLE, 6, State.QUICK_HYDROLOGY, 7, State.RTF_RIVERS, 8));
	private static final StreamCodec<FriendlyByteBuf, QueueState> QUEUE_STATE = tags(Map.of(
		QueueState.NONE, 0, QueueState.LOOKUP, 1, QueueState.WAITING_FOR_SLOT, 2, QueueState.SUSPENDING, 3,
		QueueState.SUSPENDED, 4, QueueState.WAITING_FOR_MEMORY, 5));
	private static final StreamCodec<FriendlyByteBuf, Priority> PRIORITY = tags(Map.of(
		Priority.BLOCKING, 0, Priority.ARRIVAL, 1, Priority.START_AHEAD, 2, Priority.FAR_VIEW, 3, Priority.PREGENERATION, 4));
	private static final StreamCodec<FriendlyByteBuf, Stage> STAGE = tags(Map.ofEntries(
		entry(Stage.ANCHOR, 0), entry(Stage.DOMAIN, 1), entry(Stage.LATTICE, 2), entry(Stage.SAMPLING, 3),
		entry(Stage.EXCLUSION, 4), entry(Stage.CONDITIONING, 5), entry(Stage.EVOLUTION, 6), entry(Stage.NETWORK, 7),
		entry(Stage.STORED_FORM, 8), entry(Stage.SERIALIZING, 9), entry(Stage.VERIFYING, 10), entry(Stage.MANIFEST, 11),
		entry(Stage.COMMITTING, 12), entry(Stage.READY, 13), entry(Stage.CENSUS, 14), entry(Stage.RECALCULATING, 15)));
	private static final StreamCodec<FriendlyByteBuf, Reason> REASON = tags(Map.ofEntries(
		entry(Reason.NONE, 0), entry(Reason.WORLD_REFUSAL, 1), entry(Reason.OVER_NODE_BUDGET, 2),
		entry(Reason.OPEN_DOMAIN, 3), entry(Reason.DAMAGED_ENTRY, 4), entry(Reason.STALE_ENTRY, 5),
		entry(Reason.NOT_ENOUGH_MEMORY, 6), entry(Reason.IO_ERROR, 7), entry(Reason.NOT_AVAILABLE, 8),
		entry(Reason.NO_OWNED_LAND, 9), entry(Reason.OUTSIDE_BORDER, 10), entry(Reason.CAPACITY, 11),
		entry(Reason.ADAPTIVE_SUPPORT_UNCERTIFIED, 12), entry(Reason.FULL_MODE_TOO_LARGE, 13),
		entry(Reason.QUICK_HYDROLOGY, 14), entry(Reason.FULL_MODE_MEMORY, 15), entry(Reason.NO_COASTAL_BASIN, 16)));
	private static final StreamCodec<FriendlyByteBuf, Origin> ORIGIN = tags(Map.of(Origin.LIVE, 0, Origin.COMMITTED_METADATA, 1));
	private static final StreamCodec<FriendlyByteBuf, RequestState> REQUEST_STATE = tags(Map.of(
		RequestState.QUEUED, 0, RequestState.DISCOVERING, 1, RequestState.ACTIVE, 2, RequestState.RETRY_PENDING, 3));
	private static final StreamCodec<FriendlyByteBuf, Detail> RIVER_DETAIL = tags(Map.of(
		Detail.AVAILABLE, 0, Detail.PARTIAL, 1, Detail.NOT_RESIDENT, 2));
	private static final StreamCodec<FriendlyByteBuf, RiverKind> RIVER_KIND = tags(Map.of(
		RiverKind.ACTIVE, 0, RiverKind.OPEN_BRANCH, 1, RiverKind.OXBOW, 2, RiverKind.WETLAND, 3, RiverKind.PALEOCHANNEL, 4));
	private static final StreamCodec<FriendlyByteBuf, Result> RESULT = tags(Map.ofEntries(
		entry(Result.APPLIED, 0), entry(Result.QUEUED, 1), entry(Result.ALREADY_QUEUED, 2), entry(Result.ALREADY_COMMITTED, 3),
		entry(Result.NO_OWNED_LAND, 4), entry(Result.CANCELLED, 5), entry(Result.NOT_FOUND, 6), entry(Result.DENIED, 7),
		entry(Result.UNAVAILABLE, 8), entry(Result.INVALID, 9), entry(Result.CAPACITY, 10),
		entry(Result.PERSISTENCE_FAILED, 11), entry(Result.RETRY_PENDING, 12)));

	private HydrologyPayloads() {
	}

	public record HydrologyStatusRequestV1(HydrologyStatusRequest request) implements CustomPacketPayload {
		public static final Type<HydrologyStatusRequestV1> TYPE = typeId("status_request_v1");
		public static final StreamCodec<RegistryFriendlyByteBuf, HydrologyStatusRequestV1> CODEC = boundedCodec(
			HydrologyLimits.MAX_REQUEST_BYTES, HydrologyPayloads::writeStatusRequest, HydrologyPayloads::readStatusRequest);

		public HydrologyStatusRequestV1 {
			Objects.requireNonNull(request, "request");
		}

		@Override
		public Type<HydrologyStatusRequestV1> type() {
			return TYPE;
		}
	}

	public record HydrologyControlRequestV1(HydrologyControlRequest request) implements CustomPacketPayload {
		public static final Type<HydrologyControlRequestV1> TYPE = typeId("control_request_v1");
		public static final StreamCodec<RegistryFriendlyByteBuf, HydrologyControlRequestV1> CODEC = boundedCodec(
			HydrologyLimits.MAX_REQUEST_BYTES, HydrologyPayloads::writeControlRequest, HydrologyPayloads::readControlRequest);

		public HydrologyControlRequestV1 {
			Objects.requireNonNull(request, "request");
		}

		@Override
		public Type<HydrologyControlRequestV1> type() {
			return TYPE;
		}
	}

	public record HydrologyUpdateV1(HydrologyUpdate update) implements CustomPacketPayload {
		public static final Type<HydrologyUpdateV1> TYPE = typeId("update_v1");
		public static final StreamCodec<RegistryFriendlyByteBuf, HydrologyUpdateV1> CODEC = boundedCodec(
			HydrologyLimits.MAX_UPDATE_BYTES, HydrologyPayloads::writeUpdate, HydrologyPayloads::readUpdate);

		public HydrologyUpdateV1 {
			Objects.requireNonNull(update, "update");
		}

		@Override
		public Type<HydrologyUpdateV1> type() {
			return TYPE;
		}
	}

	/** Shared server send path. The loader supplies the current peer's play-channel check. */
	public static void sendUpdateIfSupported(HydrologyUpdate update, Predicate<CustomPacketPayload.Type<HydrologyUpdateV1>> canSend,
		Consumer<HydrologyUpdateV1> send) {
		if (canSend.test(HydrologyUpdateV1.TYPE)) {
			send.accept(new HydrologyUpdateV1(update));
		}
	}

	private static <T extends CustomPacketPayload> CustomPacketPayload.Type<T> typeId(String path) {
		return new CustomPacketPayload.Type<>(ResourceLocation.fromNamespaceAndPath(RTFCommon.MOD_ID, "hydrology/" + path));
	}

	private static <T> StreamCodec<RegistryFriendlyByteBuf, T> boundedCodec(int maxBytes, BiConsumer<RegistryFriendlyByteBuf, T> write,
		Function<RegistryFriendlyByteBuf, T> read) {
		return StreamCodec.of((buf, value) -> {
			int start = buf.writerIndex();
			write.accept(buf, value);
			checkEncodeSize(buf.writerIndex() - start, maxBytes);
		}, buf -> {
			checkDecodeSize(buf.readableBytes(), maxBytes);
			try {
				T value = read.apply(buf);
				if (buf.isReadable()) {
					throw new DecoderException("Trailing bytes in hydrology payload");
				}
				return value;
			} catch (IllegalArgumentException | IndexOutOfBoundsException malformed) {
				throw new DecoderException("Malformed hydrology payload", malformed);
			}
		});
	}

	private static <E extends Enum<E>> StreamCodec<FriendlyByteBuf, E> tags(Map<E, Integer> byValue) {
		Map<Integer, E> byTag = new HashMap<>();
		byValue.forEach((value, tag) -> {
			if (tag < 0 || tag > 255 || byTag.put(tag, value) != null) {
				throw new IllegalStateException("Invalid hydrology wire tag " + tag);
			}
		});
		return StreamCodec.of((buf, value) -> {
			Integer tag = byValue.get(value);
			if (tag == null) {
				throw new EncoderException("Unknown hydrology wire value " + value);
			}
			buf.writeByte(tag);
		}, buf -> {
			int tag = buf.readUnsignedByte();
			E value = byTag.get(tag);
			if (value == null) {
				throw new DecoderException("Unknown hydrology tag " + tag);
			}
			return value;
		});
	}

	private static void checkEncodeSize(int bytes, int maxBytes) {
		if (bytes > maxBytes) {
			throw new EncoderException("Hydrology payload exceeds " + maxBytes + " bytes");
		}
	}

	private static void checkDecodeSize(int bytes, int maxBytes) {
		if (bytes > maxBytes) {
			throw new DecoderException("Hydrology payload exceeds " + maxBytes + " bytes");
		}
	}

	private static void writeStatusRequest(FriendlyByteBuf buf, HydrologyStatusRequestV1 payload) {
		HydrologyStatusRequest request = payload.request();
		buf.writeLong(request.viewId());
		ACTION.encode(buf, request.action());
		if (request.action() != Action.CLOSE) {
			writeOptional(buf, request.afterLandmassId(), HydrologyPayloads::writeId);
			writeList(buf, request.tiles(), HydrologyPayloads::writeTileKey);
			buf.writeBoolean(request.riverDetail());
		}
	}

	private static HydrologyStatusRequestV1 readStatusRequest(FriendlyByteBuf buf) {
		long viewId = readPositiveId(buf);
		Action action = ACTION.decode(buf);
		if (action == Action.CLOSE) {
			return new HydrologyStatusRequestV1(new HydrologyStatusRequest(viewId, action, null, List.of(), false));
		}
		String after = readOptional(buf, HydrologyPayloads::readId);
		List<HydrologyMapTile.Key> tiles = readList(buf, HydrologyLimits.MAX_TILES, TILE_KEY_BYTES, HydrologyPayloads::readTileKey);
		return new HydrologyStatusRequestV1(new HydrologyStatusRequest(viewId, action, after, tiles, readFlag(buf)));
	}

	private static void writeControlRequest(FriendlyByteBuf buf, HydrologyControlRequestV1 payload) {
		HydrologyControlRequest request = payload.request();
		buf.writeLong(request.requestId());
		buf.writeLong(request.sessionId());
		switch (request.control()) {
			case HydrologyControlRequest.SetPaused paused -> {
				buf.writeByte(SET_PAUSED);
				buf.writeBoolean(paused.paused());
			}
			case HydrologyControlRequest.SetStartAhead startAhead -> {
				buf.writeByte(SET_START_AHEAD);
				buf.writeInt(startAhead.blocks());
			}
			case HydrologyControlRequest.SetWorkers workers -> {
				buf.writeByte(SET_WORKERS);
				buf.writeInt(workers.busy());
				buf.writeInt(workers.idle());
			}
			case HydrologyControlRequest.SetQuality quality -> {
				buf.writeByte(SET_QUALITY);
				QUALITY.encode(buf, quality.quality());
			}
			case HydrologyControlRequest.SetFastMode mode -> {
				buf.writeByte(SET_FAST_MODE);
				FAST_MODE.encode(buf, mode.fastMode());
			}
			case HydrologyControlRequest.PregenerateLandmass landmass -> {
				buf.writeByte(PREGENERATE_LANDMASS);
				writeId(buf, landmass.id());
				FAST_MODE.encode(buf, landmass.mode());
			}
			case HydrologyControlRequest.Pregenerate pregenerate -> {
				buf.writeByte(PREGENERATE);
				writeRequestKey(buf, pregenerate.key());
				FAST_MODE.encode(buf, pregenerate.mode());
			}
			case HydrologyControlRequest.Cancel cancel -> {
				buf.writeByte(CANCEL);
				writeRequestKey(buf, cancel.key());
			}
		}
	}

	private static HydrologyControlRequestV1 readControlRequest(FriendlyByteBuf buf) {
		long requestId = readPositiveId(buf);
		long sessionId = readPositiveId(buf);
		int tag = buf.readUnsignedByte();
		HydrologyControlRequest.Control control = switch (tag) {
			case SET_PAUSED -> new HydrologyControlRequest.SetPaused(readFlag(buf));
			case SET_START_AHEAD -> new HydrologyControlRequest.SetStartAhead(buf.readInt());
			case SET_WORKERS -> new HydrologyControlRequest.SetWorkers(buf.readInt(), buf.readInt());
			case SET_QUALITY -> new HydrologyControlRequest.SetQuality(QUALITY.decode(buf));
			case SET_FAST_MODE -> new HydrologyControlRequest.SetFastMode(FAST_MODE.decode(buf));
			case PREGENERATE_LANDMASS -> new HydrologyControlRequest.PregenerateLandmass(readId(buf), FAST_MODE.decode(buf));
			case PREGENERATE -> new HydrologyControlRequest.Pregenerate(readRequestKey(buf), FAST_MODE.decode(buf));
			case CANCEL -> new HydrologyControlRequest.Cancel(readRequestKey(buf));
			default -> throw new DecoderException("Unknown hydrology control tag " + tag);
		};
		return new HydrologyControlRequestV1(new HydrologyControlRequest(requestId, sessionId, control));
	}

	private static void writeUpdate(FriendlyByteBuf buf, HydrologyUpdateV1 payload) {
		HydrologyUpdate update = payload.update();
		int start = buf.writerIndex();
		buf.writeLong(update.sessionId());
		buf.writeLong(update.viewId());
		buf.writeLong(update.sequence());
		KIND.encode(buf, update.body().kind());
		switch (update.body()) {
			case HydrologySnapshot snapshot -> writeSnapshot(buf, snapshot);
			case HydrologyMapTile tile -> writeMapTile(buf, tile);
			case HydrologyRiverTile tile -> writeRiverTile(buf, tile);
			case Availability availability -> AVAILABILITY.encode(buf, availability.availability());
			case ControlResult result -> writeControlResult(buf, result);
		}
		checkEncodeSize(buf.writerIndex() - start, updateLimit(update.body().kind()));
	}

	private static HydrologyUpdateV1 readUpdate(FriendlyByteBuf buf) {
		long sessionId = buf.readLong();
		long viewId = buf.readLong();
		long sequence = readPositiveId(buf);
		Kind kind = KIND.decode(buf);
		if (sessionId < 0 || viewId < 0 || (sessionId == 0 && kind != Kind.AVAILABILITY && kind != Kind.CONTROL_RESULT)) {
			throw new DecoderException("Invalid hydrology update identity");
		}
		checkDecodeSize(buf.readableBytes() + UPDATE_HEADER_BYTES, updateLimit(kind));
		HydrologyUpdate.Body body = switch (kind) {
			case SNAPSHOT -> readSnapshot(buf);
			case MAP_TILE -> readMapTile(buf);
			case RIVER_TILE -> readRiverTile(buf);
			case AVAILABILITY -> new Availability(AVAILABILITY.decode(buf));
			case CONTROL_RESULT -> readControlResult(buf);
		};
		return new HydrologyUpdateV1(new HydrologyUpdate(sessionId, viewId, sequence, body));
	}

	private static int updateLimit(Kind kind) {
		return switch (kind) {
			case MAP_TILE -> HydrologyLimits.MAX_MAP_BYTES;
			case RIVER_TILE -> HydrologyLimits.MAX_RIVER_BYTES;
			default -> HydrologyLimits.MAX_UPDATE_BYTES;
		};
	}

	private static void writeSnapshot(FriendlyByteBuf buf, HydrologySnapshot snapshot) {
		writeActivity(buf, snapshot.activity());
		var settings = snapshot.settings();
		boolean fastFields = settings != null && (settings.fastMode() != FastMode.PRESET
			|| settings.effectiveFastMode() != FastMode.STANDARD || settings.pendingFastMode() != null);
		boolean neighborRows = !snapshot.preparationNeighbors().isEmpty();
		buf.writeByte((snapshot.indexComplete() ? 1 : 0) | (snapshot.neighborDiscoveryComplete() ? 0 : 2)
			| (fastFields ? 4 : 0) | (neighborRows ? 8 : 0) | (snapshot.fixedSet() ? 16 : 0));
		writeOptional(buf, settings, (out, value) -> writeSettings(out, value, fastFields));
		if (snapshot.settings() != null) {
			writeList(buf, snapshot.entries(), HydrologyPayloads::writeLandmass);
			writeOptional(buf, snapshot.nextAfter(), HydrologyPayloads::writeId);
			writeList(buf, snapshot.pending(), HydrologyPayloads::writePending);
			writeList(buf, snapshot.tileStates(), HydrologyPayloads::writeTileStates);
		}
		if (neighborRows) writeList(buf, snapshot.preparationNeighbors(), HydrologyPayloads::writePreparationNeighbor);
	}

	private static HydrologySnapshot readSnapshot(FriendlyByteBuf buf) {
		Activity activity = readActivity(buf);
		int flags = buf.readUnsignedByte();
		if ((flags & ~31) != 0) throw new IllegalArgumentException("Invalid hydrology coverage flags");
		boolean indexComplete = (flags & 1) != 0;
		boolean neighborDiscoveryComplete = (flags & 2) == 0;
		boolean fastFields = (flags & 4) != 0;
		Settings settings = readOptional(buf, in -> readSettings(in, fastFields));
		if (fastFields && settings == null) throw new IllegalArgumentException("FAST fields require settings");
		List<Landmass> entries = settings == null ? List.of() : readList(buf, HydrologyLimits.MAX_STATUS_ROWS, LANDMASS_MIN_BYTES, HydrologyPayloads::readLandmass);
		String nextAfter = settings == null ? null : readOptional(buf, HydrologyPayloads::readId);
		List<Pending> pending = settings == null ? List.of() : readList(buf, HydrologyLimits.MAX_PENDING_ROWS, PENDING_BYTES, HydrologyPayloads::readPending);
		List<HydrologyMapTile.States> tileStates = settings == null ? List.of()
			: readList(buf, HydrologyLimits.MAX_TILES, TILE_STATES_MIN_BYTES, HydrologyPayloads::readTileStates);
		var neighbors = (flags & 8) == 0 ? List.<PreparationNeighbor>of()
			: readList(buf, HydrologyLimits.MAX_PREPARATION_NEIGHBORS, ID_BYTES + 2 * Integer.BYTES + 2 * Byte.BYTES,
				HydrologyPayloads::readPreparationNeighbor);
		return new HydrologySnapshot(activity, settings, entries, nextAfter, indexComplete, pending, tileStates,
			neighborDiscoveryComplete, neighbors, (flags & 16) != 0);
	}

	private static void writeActivity(FriendlyByteBuf buf, Activity activity) {
		buf.writeBoolean(activity.paused());
		buf.writeBoolean(activity.idle());
		buf.writeInt(activity.running());
		buf.writeInt(activity.queued());
		buf.writeInt(activity.suspended());
		buf.writeInt(activity.waitingForMemory());
		buf.writeInt(activity.locating());
		buf.writeInt(activity.manualPending());
		buf.writeInt(activity.known());
		buf.writeInt(activity.ready());
		buf.writeInt(activity.refused());
		buf.writeInt(activity.damaged());
		buf.writeInt(activity.islets());
		buf.writeInt(activity.unavailable());
	}

	private static Activity readActivity(FriendlyByteBuf buf) {
		return new Activity(readFlag(buf), readFlag(buf), buf.readInt(), buf.readInt(), buf.readInt(), buf.readInt(),
			buf.readInt(), buf.readInt(), buf.readInt(), buf.readInt(), buf.readInt(), buf.readInt(), buf.readInt(), buf.readInt());
	}

	private static void writeSettings(FriendlyByteBuf buf, Settings settings, boolean fastFields) {
		buf.writeInt(settings.startAheadBlocks());
		buf.writeInt(settings.busyWorkers());
		buf.writeInt(settings.idleWorkers());
		buf.writeInt(settings.effectiveBusyWorkers());
		buf.writeInt(settings.effectiveIdleWorkers());
		buf.writeInt(settings.blockingWorkers());
		buf.writeInt(settings.concurrency());
		QUALITY.encode(buf, settings.qualityMode());
		QUALITY.encode(buf, settings.effectiveQuality());
		buf.writeInt(settings.nodeBudget());
		if (fastFields) {
			FAST_MODE.encode(buf, settings.fastMode());
			FAST_MODE.encode(buf, settings.effectiveFastMode());
			writeOptional(buf, settings.pendingFastMode(), FAST_MODE::encode);
		}
	}

	private static Settings readSettings(FriendlyByteBuf buf, boolean fastFields) {
		return new Settings(buf.readInt(), buf.readInt(), buf.readInt(), buf.readInt(), buf.readInt(), buf.readInt(),
			buf.readInt(), QUALITY.decode(buf), QUALITY.decode(buf), buf.readInt(),
			fastFields ? FAST_MODE.decode(buf) : FastMode.PRESET,
			fastFields ? FAST_MODE.decode(buf) : FastMode.STANDARD,
			fastFields ? readOptional(buf, FAST_MODE::decode) : null);
	}

	private static void writePreparationNeighbor(FriendlyByteBuf buf, PreparationNeighbor neighbor) {
		writeId(buf, neighbor.id());
		writePoint(buf, neighbor.anchor());
		NEIGHBOR_STATE.encode(buf, neighbor.state());
		NEIGHBOR_REASON.encode(buf, neighbor.reason());
	}

	private static PreparationNeighbor readPreparationNeighbor(FriendlyByteBuf buf) {
		return new PreparationNeighbor(readId(buf), readPoint(buf), NEIGHBOR_STATE.decode(buf), NEIGHBOR_REASON.decode(buf));
	}

	private static void writeLandmass(FriendlyByteBuf buf, Landmass landmass) {
		writeId(buf, landmass.id());
		writeOptional(buf, landmass.anchor(), HydrologyPayloads::writePoint);
		writeOptional(buf, landmass.bounds(), HydrologyPayloads::writeBounds);
		STATE.encode(buf, landmass.state());
		QUEUE_STATE.encode(buf, landmass.queueState());
		writeOptional(buf, landmass.priority(), PRIORITY::encode);
		writeOptional(buf, landmass.stage(), STAGE::encode);
		buf.writeShort(landmass.progressPermille());
		buf.writeInt(landmass.workers());
		writeOptional(buf, landmass.appliedQuality(), QUALITY::encode);
		buf.writeInt(landmass.nodeBudget());
		buf.writeLong(landmass.startedAtMillis());
		buf.writeLong(landmass.finishedAtMillis());
		buf.writeLong(landmass.elapsedMillis());
		REASON.encode(buf, landmass.reason());
		ORIGIN.encode(buf, landmass.origin());
		buf.writeShort(landmass.stageProgressPermille());
		buf.writeLong(landmass.estimatedRemainingMillis());
	}

	private static Landmass readLandmass(FriendlyByteBuf buf) {
		return new Landmass(readId(buf), readOptional(buf, HydrologyPayloads::readPoint), readOptional(buf, HydrologyPayloads::readBounds),
			STATE.decode(buf), QUEUE_STATE.decode(buf), readOptional(buf, PRIORITY::decode), readOptional(buf, STAGE::decode),
			buf.readShort(), buf.readInt(), readOptional(buf, QUALITY::decode), buf.readInt(),
			buf.readLong(), buf.readLong(), buf.readLong(), REASON.decode(buf), ORIGIN.decode(buf),
			buf.readShort(), buf.readLong());
	}

	private static void writePoint(FriendlyByteBuf buf, Point point) {
		buf.writeInt(point.x());
		buf.writeInt(point.z());
	}

	private static Point readPoint(FriendlyByteBuf buf) {
		return new Point(buf.readInt(), buf.readInt());
	}

	private static void writeBounds(FriendlyByteBuf buf, Bounds bounds) {
		buf.writeInt(bounds.minX());
		buf.writeInt(bounds.minZ());
		buf.writeInt(bounds.maxX());
		buf.writeInt(bounds.maxZ());
	}

	private static Bounds readBounds(FriendlyByteBuf buf) {
		return new Bounds(buf.readInt(), buf.readInt(), buf.readInt(), buf.readInt());
	}

	private static void writePending(FriendlyByteBuf buf, Pending pending) {
		writeRequestKey(buf, pending.key());
		REQUEST_STATE.encode(buf, pending.state());
		REASON.encode(buf, pending.reason());
		buf.writeInt(pending.matched());
		buf.writeInt(pending.settled());
		FAST_MODE.encode(buf, pending.mode());
	}

	private static Pending readPending(FriendlyByteBuf buf) {
		return new Pending(readRequestKey(buf), REQUEST_STATE.decode(buf), REASON.decode(buf), buf.readInt(), buf.readInt(), FAST_MODE.decode(buf));
	}

	private static void writeMapTile(FriendlyByteBuf buf, HydrologyMapTile tile) {
		writeTileKey(buf, tile.key());
		buf.writeLong(tile.geometryRevision());
		buf.writeBoolean(tile.ownershipComplete());
		writeList(buf, tile.owners(), (out, owner) -> {
			writeId(out, owner.id());
			STATE.encode(out, owner.state());
		});
		buf.writeBytes(tile.samples());
	}

	private static HydrologyMapTile readMapTile(FriendlyByteBuf buf) {
		HydrologyMapTile.Key key = readTileKey(buf);
		long revision = readPositiveId(buf);
		boolean ownershipComplete = readFlag(buf);
		int ownerCount = buf.readUnsignedShort();
		if (ownerCount > HydrologyLimits.MAX_TILE_OWNERS || buf.readableBytes() != ownerCount * MAP_OWNER_BYTES + MAP_SAMPLE_BYTES) {
			throw new DecoderException("Invalid hydrology map palette or sample size");
		}
		List<HydrologyMapTile.Owner> owners = new ArrayList<>(ownerCount);
		for (int i = 0; i < ownerCount; i++) {
			owners.add(new HydrologyMapTile.Owner(readId(buf), STATE.decode(buf)));
		}
		byte[] samples = new byte[MAP_SAMPLE_BYTES];
		buf.readBytes(samples);
		return new HydrologyMapTile(key, revision, ownershipComplete, samples, owners);
	}

	private static void writeTileStates(FriendlyByteBuf buf, HydrologyMapTile.States states) {
		writeTileKey(buf, states.key());
		buf.writeLong(states.geometryRevision());
		writeList(buf, states.states(), STATE::encode);
	}

	private static HydrologyMapTile.States readTileStates(FriendlyByteBuf buf) {
		HydrologyMapTile.Key key = readTileKey(buf);
		long revision = readPositiveId(buf);
		return new HydrologyMapTile.States(key, revision, readList(buf, HydrologyLimits.MAX_TILE_OWNERS, Byte.BYTES, STATE::decode));
	}

	private static void writeRiverTile(FriendlyByteBuf buf, HydrologyRiverTile tile) {
		writeTileKey(buf, tile.key());
		RIVER_DETAIL.encode(buf, tile.detail());
		writeList(buf, tile.segments(), HydrologyPayloads::writeRiverSegment);
	}

	private static HydrologyRiverTile readRiverTile(FriendlyByteBuf buf) {
		HydrologyMapTile.Key key = readTileKey(buf);
		Detail detail = RIVER_DETAIL.decode(buf);
		int limit = detail == Detail.NOT_RESIDENT ? 0 : HydrologyLimits.MAX_RIVER_SEGMENTS;
		return new HydrologyRiverTile(key, detail, readList(buf, limit, RIVER_SEGMENT_BYTES, HydrologyPayloads::readRiverSegment));
	}

	private static void writeRiverSegment(FriendlyByteBuf buf, HydrologyRiverTile.Segment segment) {
		buf.writeShort(segment.x0());
		buf.writeShort(segment.z0());
		buf.writeShort(segment.x1());
		buf.writeShort(segment.z1());
		buf.writeByte(segment.order());
		RIVER_KIND.encode(buf, segment.kind());
	}

	private static HydrologyRiverTile.Segment readRiverSegment(FriendlyByteBuf buf) {
		return new HydrologyRiverTile.Segment(buf.readUnsignedShort(), buf.readUnsignedShort(), buf.readUnsignedShort(),
			buf.readUnsignedShort(), buf.readUnsignedByte(), RIVER_KIND.decode(buf));
	}

	private static void writeControlResult(FriendlyByteBuf buf, ControlResult result) {
		buf.writeLong(result.requestId());
		RESULT.encode(buf, result.code());
		writeOptional(buf, result.key(), HydrologyPayloads::writeRequestKey);
		buf.writeInt(result.affected());
	}

	private static ControlResult readControlResult(FriendlyByteBuf buf) {
		return new ControlResult(readPositiveId(buf), RESULT.decode(buf), readOptional(buf, HydrologyPayloads::readRequestKey), buf.readInt());
	}

	private static void writeTileKey(FriendlyByteBuf buf, HydrologyMapTile.Key key) {
		buf.writeInt(key.x());
		buf.writeInt(key.z());
	}

	private static HydrologyMapTile.Key readTileKey(FriendlyByteBuf buf) {
		return new HydrologyMapTile.Key(buf.readInt(), buf.readInt());
	}

	private static void writeRequestKey(FriendlyByteBuf buf, RequestKey key) {
		buf.writeInt(key.x());
		buf.writeInt(key.z());
		buf.writeInt(key.radius());
	}

	private static RequestKey readRequestKey(FriendlyByteBuf buf) {
		return new RequestKey(buf.readInt(), buf.readInt(), buf.readInt());
	}

	private static void writeId(FriendlyByteBuf buf, String id) {
		buf.writeLong(HexFormat.fromHexDigitsToLong(id, 0, 16));
		buf.writeLong(HexFormat.fromHexDigitsToLong(id, 16, 32));
	}

	private static String readId(FriendlyByteBuf buf) {
		return HEX.toHexDigits(buf.readLong()) + HEX.toHexDigits(buf.readLong());
	}

	private static long readPositiveId(FriendlyByteBuf buf) {
		long id = buf.readLong();
		if (id <= 0) {
			throw new DecoderException("Invalid hydrology id");
		}
		return id;
	}

	private static boolean readFlag(FriendlyByteBuf buf) {
		return switch (buf.readUnsignedByte()) {
			case 0 -> false;
			case 1 -> true;
			default -> throw new DecoderException("Invalid hydrology boolean");
		};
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

	private static <T> void writeList(FriendlyByteBuf buf, List<T> values, BiConsumer<FriendlyByteBuf, T> write) {
		buf.writeShort(values.size());
		for (T value : values) {
			write.accept(buf, value);
		}
	}

	private static <T> List<T> readList(FriendlyByteBuf buf, int limit, int minimumItemBytes, Function<FriendlyByteBuf, T> read) {
		int count = buf.readUnsignedShort();
		if (count > limit || count > buf.readableBytes() / minimumItemBytes) {
			throw new DecoderException("Invalid hydrology collection size " + count);
		}
		List<T> values = new ArrayList<>(count);
		for (int i = 0; i < count; i++) {
			values.add(read.apply(buf));
		}
		return values;
	}
}
