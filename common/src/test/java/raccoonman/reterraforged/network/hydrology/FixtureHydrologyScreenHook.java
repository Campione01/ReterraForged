package raccoonman.reterraforged.network.hydrology;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.Executor;
import java.util.function.Consumer;

import raccoonman.reterraforged.network.hydrology.HydrologyControlRequest.RequestKey;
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
import raccoonman.reterraforged.network.hydrology.HydrologyUpdate.ControlResult;
import raccoonman.reterraforged.network.hydrology.HydrologyUpdate.Result;

/** Deterministic operator-session data for developing and testing the hydrology screen. */
public final class FixtureHydrologyScreenHook implements HydrologyScreenHook {
	public static final long SESSION_ID = 41;
	public static final HydrologyMapTile.Key MAP_TILE_KEY = new HydrologyMapTile.Key(0, 0);
	public static final String READY_LANDMASS_ID = landmassId(1);
	public static final String UNCOMPUTED_LANDMASS_ID = landmassId(8);
	public static final RequestKey PENDING_REQUEST_KEY = new RequestKey(2048, 2048, 0);

	private static final int PAGE_SIZE = 11;
	private static final long GEOMETRY_REVISION = 1;
	private static final long STARTED_AT = 1_750_000_000_000L;
	private static final int NODE_BUDGET = 12 << 20;

	private static final List<Landmass> LANDMASSES = List.of(
		landmass(1, State.READY, QueueState.NONE, null, Stage.READY, 1000, 0, Reason.NONE, Origin.COMMITTED_METADATA),
		landmass(2, State.COMPUTING, QueueState.NONE, Priority.BLOCKING, Stage.CONDITIONING, 420, 4, Reason.NONE, Origin.LIVE),
		landmass(3, State.QUEUED, QueueState.LOOKUP, Priority.FAR_VIEW, Stage.ANCHOR, -1, 0, Reason.NONE, Origin.LIVE),
		landmass(4, State.QUEUED, QueueState.WAITING_FOR_SLOT, Priority.ARRIVAL, null, -1, 0, Reason.NONE, Origin.LIVE),
		landmass(5, State.COMPUTING, QueueState.SUSPENDING, Priority.START_AHEAD, Stage.NETWORK, 720, 2, Reason.NONE, Origin.LIVE),
		landmass(6, State.QUEUED, QueueState.SUSPENDED, Priority.START_AHEAD, Stage.SAMPLING, 260, 0, Reason.NONE, Origin.LIVE),
		landmass(7, State.QUEUED, QueueState.WAITING_FOR_MEMORY, Priority.PREGENERATION, Stage.DOMAIN, -1, 0, Reason.NOT_ENOUGH_MEMORY, Origin.LIVE),
		landmass(8, State.UNCOMPUTED, QueueState.NONE, null, null, -1, 0, Reason.NONE, Origin.LIVE),
		landmass(9, State.REFUSED, QueueState.NONE, null, Stage.DOMAIN, -1, 0, Reason.OVER_NODE_BUDGET, Origin.COMMITTED_METADATA),
		landmass(10, State.DAMAGED, QueueState.NONE, null, null, -1, 0, Reason.DAMAGED_ENTRY, Origin.COMMITTED_METADATA),
		landmass(11, State.TEMPORARILY_UNAVAILABLE, QueueState.NONE, null, null, -1, 0, Reason.NOT_AVAILABLE, Origin.LIVE),
		landmass(12, State.READY, QueueState.NONE, null, Stage.READY, 1000, 0, Reason.NONE, Origin.COMMITTED_METADATA),
		landmass(13, State.REFUSED, QueueState.NONE, null, Stage.DOMAIN, -1, 0, Reason.OPEN_DOMAIN, Origin.COMMITTED_METADATA)
	);
	private static final List<Pending> PENDING = List.of(
		new Pending(PENDING_REQUEST_KEY, RequestState.QUEUED, Reason.NONE, 0, 0),
		new Pending(new RequestKey(6144, 2048, 512), RequestState.DISCOVERING, Reason.NONE, 0, 0),
		new Pending(new RequestKey(10240, 2048, 1024), RequestState.ACTIVE, Reason.NONE, 3, 1),
		new Pending(new RequestKey(14336, 2048, 2048), RequestState.RETRY_PENDING, Reason.NOT_ENOUGH_MEMORY, 2, 0)
	);
	private static final Activity ACTIVITY = new Activity(false, false, 2, 4, 1, 1, 1, PENDING.size(), LANDMASSES.size(), 2, 2, 1, 0, 1);
	private static final Settings SETTINGS = new Settings(2048, 4, 8, 4, 6, 4, 2, Quality.PRESET, Quality.BALANCED, NODE_BUDGET);
	private static final HydrologyMapTile MAP_TILE = createMapTile();
	private static final HydrologyMapTile.States MAP_STATES = new HydrologyMapTile.States(MAP_TILE_KEY, GEOMETRY_REVISION,
		MAP_TILE.owners().stream().map(HydrologyMapTile.Owner::state).toList());
	private static final HydrologyRiverTile RIVER_TILE = new HydrologyRiverTile(MAP_TILE_KEY, HydrologyRiverTile.Detail.AVAILABLE, List.of(
		new HydrologyRiverTile.Segment(1100, 1900, 1800, 2200, 2, HydrologyRiverTile.RiverKind.ACTIVE),
		new HydrologyRiverTile.Segment(1800, 2200, 2600, 2350, 2, HydrologyRiverTile.RiverKind.ACTIVE),
		new HydrologyRiverTile.Segment(1800, 2200, 2150, 2900, 1, HydrologyRiverTile.RiverKind.OPEN_BRANCH)
	));

	private final Executor gameThread;
	private final List<Subscription> listeners = new ArrayList<>();
	private HydrologyAvailability availability = HydrologyAvailability.AVAILABLE;
	private long activeViewId;
	private long viewGeneration;
	private long lastSequence;

	/** Delivers callbacks synchronously on the calling thread. */
	public FixtureHydrologyScreenHook() {
		this(Runnable::run);
	}

	/** Use a serial executor that dispatches on the same game thread as the screen calls. */
	public FixtureHydrologyScreenHook(Executor gameThread) {
		this.gameThread = Objects.requireNonNull(gameThread, "gameThread");
	}

	@Override
	public HydrologyAvailability availability() {
		return this.availability;
	}

	@Override
	public AutoCloseable subscribeUpdates(Consumer<HydrologyUpdate> listener) {
		Subscription subscription = new Subscription(Objects.requireNonNull(listener, "listener"));
		this.listeners.add(subscription);
		return subscription;
	}

	@Override
	public void requestStatus(HydrologyStatusRequest request) {
		if (request.action() != HydrologyStatusRequest.Action.OPEN && request.viewId() != this.activeViewId) {
			return;
		}
		long generation = ++this.viewGeneration;
		if (request.action() == HydrologyStatusRequest.Action.CLOSE) {
			this.activeViewId = 0;
			return;
		}
		if (this.availability != HydrologyAvailability.AVAILABLE) {
			return;
		}
		this.activeViewId = request.viewId();
		this.gameThread.execute(() -> {
			boolean includeTile = request.tiles().contains(MAP_TILE_KEY);
			emitView(generation, request.viewId(), snapshot(request.afterLandmassId(), includeTile));
			if (includeTile) {
				emitView(generation, request.viewId(), MAP_TILE);
				if (request.riverDetail()) {
					emitView(generation, request.viewId(), RIVER_TILE);
				}
			}
		});
	}

	/** Returns a correlated fixture reply. The displayed settings and pending entries are fixed. */
	@Override
	public void sendControl(HydrologyControlRequest request) {
		ControlResult reply = controlResult(request);
		this.gameThread.execute(() -> deliver(new HydrologyUpdate(SESSION_ID, 0, this.lastSequence + 1, reply)));
	}

	@Override
	public void acceptUpdate(HydrologyUpdate update) {
		this.gameThread.execute(() -> deliver(update));
	}

	private void emitView(long generation, long viewId, HydrologyUpdate.Body body) {
		if (generation == this.viewGeneration) {
			deliver(new HydrologyUpdate(SESSION_ID, viewId, this.lastSequence + 1, body));
		}
	}

	private void deliver(HydrologyUpdate update) {
		boolean availabilityUpdate = update.body() instanceof HydrologyUpdate.Availability;
		boolean connectionWide = availabilityUpdate || update.body() instanceof ControlResult;
		if (update.sessionId() != SESSION_ID && !(availabilityUpdate && update.sessionId() == 0)) {
			return;
		}
		if (update.sequence() <= this.lastSequence || update.viewId() != (connectionWide ? 0 : this.activeViewId)
			|| !connectionWide && (this.activeViewId == 0 || this.availability != HydrologyAvailability.AVAILABLE)) {
			return;
		}
		this.lastSequence = update.sequence();
		if (update.body() instanceof HydrologyUpdate.Availability value) {
			this.availability = value.availability();
			if (this.availability != HydrologyAvailability.AVAILABLE) {
				this.activeViewId = 0;
				++this.viewGeneration;
			}
		}
		long generation = this.viewGeneration;
		for (Subscription subscription : List.copyOf(this.listeners)) {
			if (update.sequence() != this.lastSequence || !connectionWide && generation != this.viewGeneration) {
				break;
			}
			if (this.listeners.contains(subscription)) {
				subscription.listener.accept(update);
			}
		}
	}

	private ControlResult controlResult(HydrologyControlRequest request) {
		if (request.sessionId() != SESSION_ID || this.availability != HydrologyAvailability.AVAILABLE) {
			return new ControlResult(request.requestId(), Result.UNAVAILABLE, null, 0);
		}
		Result result = Result.APPLIED;
		RequestKey key = null;
		int affected = 0;
		switch (request.control()) {
			case HydrologyControlRequest.Cancel cancel -> {
				key = cancel.key();
				result = PENDING.stream().anyMatch(pending -> pending.key().equals(cancel.key())) ? Result.CANCELLED : Result.NOT_FOUND;
				affected = result == Result.CANCELLED ? 1 : 0;
			}
			case HydrologyControlRequest.Pregenerate pregenerate -> {
				key = pregenerate.key();
				if (PENDING.stream().anyMatch(pending -> pending.key().equals(pregenerate.key()))) {
					result = Result.ALREADY_QUEUED;
				} else {
					result = Result.QUEUED;
					affected = 1;
				}
			}
			case HydrologyControlRequest.PregenerateLandmass pregenerate -> {
				result = LANDMASSES.stream().filter(row -> row.id().equals(pregenerate.id())).findFirst()
					.map(row -> switch (row.state()) {
						case READY, QUICK_HYDROLOGY -> Result.ALREADY_COMMITTED;
						case COMPUTING, QUEUED -> Result.ALREADY_QUEUED;
						case UNCOMPUTED -> Result.QUEUED;
						case DAMAGED, REFUSED, TEMPORARILY_UNAVAILABLE, RTF_RIVERS -> Result.UNAVAILABLE;
					})
					.orElse(Result.NOT_FOUND);
				affected = result == Result.QUEUED ? 1 : 0;
			}
			case HydrologyControlRequest.SetPaused ignored -> { }
			case HydrologyControlRequest.SetStartAhead ignored -> { }
			case HydrologyControlRequest.SetWorkers ignored -> { }
			case HydrologyControlRequest.SetQuality ignored -> { }
			case HydrologyControlRequest.SetFastMode ignored -> { }
		}
		return new ControlResult(request.requestId(), result, key, affected);
	}

	private static HydrologySnapshot snapshot(String after, boolean includeTile) {
		List<Landmass> remaining = LANDMASSES.stream().filter(row -> after == null || row.id().compareTo(after) > 0).toList();
		List<Landmass> page = remaining.subList(0, Math.min(PAGE_SIZE, remaining.size()));
		String nextAfter = remaining.size() > PAGE_SIZE ? page.get(PAGE_SIZE - 1).id() : null;
		return new HydrologySnapshot(ACTIVITY, SETTINGS, page, nextAfter, true, PENDING, includeTile ? List.of(MAP_STATES) : List.of());
	}

	private static String landmassId(int number) {
		return "%02x%030x".formatted(number, number);
	}

	private static Landmass landmass(int number, State state, QueueState queueState, Priority priority, Stage stage,
		int progress, int workers, Reason reason, Origin origin) {
		int index = number - 1;
		int x = (8 + index % 4 * 16) * HydrologyLimits.GRID_SPACING;
		int z = (8 + index / 4 * 16) * HydrologyLimits.GRID_SPACING;
		int reach = 5 * HydrologyLimits.GRID_SPACING;
		boolean started = progress >= 0 && origin == Origin.LIVE;
		long elapsed = started ? 9_000L + number * 2_000L : -1;
		long finishedAt = started && state == State.READY ? STARTED_AT + elapsed : -1;
		return new Landmass(landmassId(number), new Point(x, z), new Bounds(x - reach, z - reach, x + reach, z + reach),
			state, queueState, priority, stage, progress, workers, progress >= 0 || state == State.REFUSED ? Quality.BALANCED : null,
			progress >= 0 || state == State.REFUSED ? NODE_BUDGET : 0, started ? STARTED_AT : -1, finishedAt, elapsed, reason, origin);
	}

	private static HydrologyMapTile createMapTile() {
		int side = HydrologyLimits.TILE_SIDE;
		byte[] samples = new byte[side * side];
		Arrays.fill(samples, (byte) HydrologyMapTile.SEA);
		for (int row = 0; row < 3; row++) {
			Arrays.fill(samples, row * side + 55, (row + 1) * side, (byte) HydrologyMapTile.UNKNOWN);
		}
		Arrays.fill(samples, 3 * side + 60, 4 * side, (byte) HydrologyMapTile.LAND_UNKNOWN_OWNER);
		List<HydrologyMapTile.Owner> owners = new ArrayList<>();
		for (Landmass landmass : LANDMASSES) {
			int centerX = landmass.anchor().x() / HydrologyLimits.GRID_SPACING;
			int centerZ = landmass.anchor().z() / HydrologyLimits.GRID_SPACING;
			byte sample = (byte) (HydrologyMapTile.FIRST_OWNER + owners.size());
			owners.add(new HydrologyMapTile.Owner(landmass.id(), landmass.state()));
			for (int dz = -5; dz <= 5; dz++) {
				for (int dx = -5; dx <= 5; dx++) {
					if (dx * dx + dz * dz <= 25) {
						samples[(centerZ + dz) * side + centerX + dx] = sample;
					}
				}
			}
		}
		return new HydrologyMapTile(MAP_TILE_KEY, GEOMETRY_REVISION, false, samples, owners);
	}

	private final class Subscription implements AutoCloseable {
		private final Consumer<HydrologyUpdate> listener;

		private Subscription(Consumer<HydrologyUpdate> listener) {
			this.listener = listener;
		}

		@Override
		public void close() {
			FixtureHydrologyScreenHook.this.listeners.remove(this);
		}
	}
}
