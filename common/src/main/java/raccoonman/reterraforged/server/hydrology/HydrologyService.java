package raccoonman.reterraforged.server.hydrology;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import raccoonman.reterraforged.network.hydrology.HydrologyAvailability;
import raccoonman.reterraforged.network.hydrology.HydrologyControlRequest;
import raccoonman.reterraforged.network.hydrology.HydrologyControlRequest.Control;
import raccoonman.reterraforged.network.hydrology.HydrologyControlRequest.RequestKey;
import raccoonman.reterraforged.network.hydrology.HydrologyLimits;
import raccoonman.reterraforged.network.hydrology.HydrologyMapTile;
import raccoonman.reterraforged.network.hydrology.HydrologyMapTile.Key;
import raccoonman.reterraforged.network.hydrology.HydrologyRiverTile;
import raccoonman.reterraforged.network.hydrology.HydrologySnapshot;
import raccoonman.reterraforged.network.hydrology.HydrologyStatusRequest;
import raccoonman.reterraforged.network.hydrology.HydrologyTelemetryPayloads.IdleSettingsV2;
import raccoonman.reterraforged.network.hydrology.HydrologyUpdate;
import raccoonman.reterraforged.network.hydrology.HydrologyUpdate.Result;
import raccoonman.reterraforged.server.hydrology.ManualPregenerationController.Outcome;

/** Server-thread facade. Each worker owns its own world projection or mutation state. */
public final class HydrologyService implements AutoCloseable {
	private static final Logger LOGGER = LogManager.getLogger("ReTerraForged");
	static final int MAX_VIEWS = 32;
	private static final int MAX_OPERATIONS = 32;
	/** Projections of one view that its own writes may overtake before the next write is answered with a serialised snapshot. */
	private static final int OVERTAKEN_LIMIT = 2;
	private static final int MAX_COMMAND_READS = 8;
	private static final long STATUS_INTERVAL = 1_000_000_000L;
	private static final long TILE_INTERVAL = 5 * STATUS_INTERVAL;
	private static final AtomicLong SESSION_IDS = new AtomicLong();

	public interface World {
		void advanceIndex();

		HydrologySnapshot snapshot(boolean detailed, String after, int limit, List<HydrologyMapTile.States> states);

		HydrologyMapTile tile(Key key);

		HydrologyMapTile.States states(HydrologyMapTile tile);

		HydrologyRiverTile rivers(Key key);

		Outcome apply(Control control, Border border, Consumer<Outcome> terminal) throws IOException;

		boolean hasPregenerationWork();

		void advancePregeneration(BooleanSupplier mayContinue);
	}

	/** All access checks and sends are called on the server thread. Key is the connection identity. */
	public record Peer(Object key, BooleanSupplier connected, BooleanSupplier operator, Supplier<Border> border,
		Consumer<HydrologyUpdate> send) {
	}

	public record Border(double minX, double minZ, double maxX, double maxZ) {
		public boolean contains(RequestKey key) {
			double radius = key.radius();
			return key.x() - radius >= this.minX && key.x() + radius < this.maxX
				&& key.z() - radius >= this.minZ && key.z() + radius < this.maxZ;
		}
	}

	private static final class View {
		final Peer peer;
		final HydrologyStatusRequest request;
		Map<Key, HydrologyMapTile> tiles = Map.of();
		Map<Key, HydrologyRiverTile> rivers = Map.of();
		long statusAt;
		long tilesAt;
		// Settings writes by this view's own peer that have been answered, and the projections in a row that one of them overtook.
		long writes;
		int overtaken;

		View(Peer peer, HydrologyStatusRequest request, long now) {
			this.peer = peer;
			this.request = request;
			this.statusAt = this.tilesAt = now;
		}
	}

	private record Query(View view, boolean detailed, boolean refreshTiles, Map<Key, HydrologyMapTile> priorTiles, long writes) {
	}

	private record Projection(Query query, HydrologySnapshot snapshot, Map<Key, HydrologyMapTile> tiles,
		Map<Key, HydrologyRiverTile> rivers) {
	}

	@FunctionalInterface
	private interface Mutation {
		Outcome apply(Border border, Consumer<Outcome> terminal) throws IOException;
	}

	@FunctionalInterface
	interface IdleSettingsWriter {
		void save(IdleSettingsV2 request) throws IOException;
	}

	private record Operation(Peer peer, Mutation mutation, boolean settings, Consumer<Outcome> reply) {
	}

	private final World world;
	private final Executor server;
	private final Executor viewWorker;
	private final Executor mutationWorker;
	private final LongSupplier nanoTime;
	private final Map<Object, View> views = new LinkedHashMap<>();
	private final ArrayDeque<Operation> operations = new ArrayDeque<>();
	private final long sessionId = nextStatusSessionId();

	public static long nextStatusSessionId() { return SESSION_IDS.incrementAndGet(); }
	private long sequence;
	private boolean projecting, mutating, advancing;
	private int commandReads;
	private volatile boolean mutationWaiting;
	private volatile boolean closed;

	public HydrologyService(World world, Executor server, Executor viewWorker, Executor mutationWorker, LongSupplier nanoTime) {
		this.world = world;
		this.server = server;
		this.viewWorker = viewWorker;
		this.mutationWorker = mutationWorker;
		this.nanoTime = nanoTime;
	}

	public long sessionId() {
		return this.sessionId;
	}

	public void status(Peer peer, HydrologyStatusRequest request) {
		if (this.closed || !peer.connected().getAsBoolean()) {
			return;
		}
		View prior = this.views.get(peer.key());
		switch (request.action()) {
			case CLOSE -> {
				if (prior != null && prior.request.viewId() == request.viewId()) {
					this.views.remove(peer.key());
				}
			}
			case REFRESH -> {
				if (prior != null && prior.request.viewId() == request.viewId()) {
					View changed = new View(peer, request, this.nanoTime.getAsLong());
					// The client drops the tiles the new request does not name, so only those can be taken as already sent. A tile
					// kept for a view that was replaced before its first projection arrived would never be sent again.
					changed.tiles = kept(prior.tiles, request.tiles());
					changed.rivers = kept(prior.rivers, request.tiles());
					changed.tilesAt = prior.tilesAt;
					changed.writes = prior.writes;
					changed.overtaken = prior.overtaken;
					this.views.put(peer.key(), changed);
					this.pumpViews();
				}
			}
			case OPEN -> {
				if (prior == null && this.views.size() >= MAX_VIEWS) {
					this.send(peer, 0, new HydrologyUpdate.Availability(HydrologyAvailability.WORLD_UNAVAILABLE));
				} else {
					this.views.put(peer.key(), new View(peer, request, this.nanoTime.getAsLong()));
					this.send(peer, 0, new HydrologyUpdate.Availability(HydrologyAvailability.AVAILABLE));
					this.pumpViews();
				}
			}
		}
	}

	public void control(Peer peer, HydrologyControlRequest request) {
		this.control(peer, request.sessionId(), this.mutation(request.control()), changesSettings(request.control()), outcome -> this.send(peer, 0,
			new HydrologyUpdate.ControlResult(request.requestId(), outcome.code(), outcome.key(), outcome.affected())));
	}

	void idleSettings(Peer peer, IdleSettingsV2 request, IdleSettingsWriter writer) {
		if (this.closed) {
			if (peer.connected().getAsBoolean()) {
				peer.send().accept(request.unavailable());
			}
			return;
		}
		this.control(peer, request.sessionId(), (border, terminal) -> {
			writer.save(request);
			return outcome(Result.APPLIED);
		}, false, outcome -> this.send(peer, 0, request.result(outcome.code())));
	}

	private void control(Peer peer, long expectedSession, Mutation mutation, boolean settings, Consumer<Outcome> reply) {
		if (expectedSession != this.sessionId) {
			reply.accept(outcome(Result.UNAVAILABLE));
		} else {
			this.control(peer, mutation, settings, reply);
		}
	}

	public boolean control(Peer peer, Control control, Consumer<Outcome> reply) {
		return this.control(peer, this.mutation(control), changesSettings(control), reply);
	}

	/** Pregeneration requests show up in the snapshot through their own serialised admission, not through a settings write. */
	private static boolean changesSettings(Control control) {
		return !(control instanceof HydrologyControlRequest.Pregenerate || control instanceof HydrologyControlRequest.PregenerateLandmass
			|| control instanceof HydrologyControlRequest.Cancel);
	}

	private Mutation mutation(Control control) {
		return (border, terminal) -> this.world.apply(control, border, terminal);
	}

	private boolean control(Peer peer, Mutation mutation, boolean settings, Consumer<Outcome> reply) {
		if (this.closed || !peer.connected().getAsBoolean()) {
			reply.accept(outcome(Result.UNAVAILABLE));
		} else if (!peer.operator().getAsBoolean()) {
			reply.accept(outcome(Result.DENIED));
		} else if (this.operations.size() >= MAX_OPERATIONS) {
			reply.accept(outcome(Result.CAPACITY));
		} else {
			this.operations.addLast(new Operation(peer, mutation, settings, reply));
			this.mutationWaiting = true;
			this.pumpControls();
			return true;
		}
		return false;
	}

	/** The command uses the same projection as a screen view, with a smaller page. */
	public void inspect(Peer peer, String after, Consumer<HydrologySnapshot> reply, Consumer<Result> failed) {
		if (this.closed || !peer.connected().getAsBoolean()) {
			failed.accept(Result.UNAVAILABLE);
			return;
		}
		boolean detailed = peer.operator().getAsBoolean();
		if (after != null && !detailed) {
			failed.accept(Result.DENIED);
			return;
		}
		if (this.commandReads >= MAX_COMMAND_READS) {
			failed.accept(Result.CAPACITY);
			return;
		}
		this.commandReads++;
		this.viewWorker.execute(() -> {
			HydrologySnapshot projected = null;
			try {
				if (!this.closed) {
					this.world.advanceIndex();
					projected = this.world.snapshot(detailed, after, 8, List.of());
				}
			} catch (RuntimeException failure) {
				LOGGER.warn("Could not assemble hydrology command status", failure);
			} finally {
				HydrologySnapshot result = projected;
				this.server.execute(() -> {
					this.commandReads--;
					if (!this.closed && peer.connected().getAsBoolean()) {
						if (result == null) {
							failed.accept(Result.UNAVAILABLE);
						} else if (detailed && !peer.operator().getAsBoolean()) {
							failed.accept(Result.DENIED);
						} else {
							reply.accept(result);
						}
					}
				});
			}
		});
	}

	public void tick() {
		if (this.closed) {
			return;
		}
		this.views.values().removeIf(view -> !view.peer.connected().getAsBoolean());
		this.pumpViews();
		this.pumpControls();
		if (!this.mutating && !this.advancing && this.world.hasPregenerationWork()) {
			this.advancing = true;
			this.mutationWorker.execute(() -> {
				try {
					if (!this.closed) {
						this.world.advancePregeneration(() -> !this.closed && !this.mutationWaiting);
					}
				} catch (RuntimeException failure) {
					LOGGER.warn("Could not advance the hydrology pregeneration queue", failure);
				} finally {
					this.server.execute(() -> {
						this.advancing = false;
						this.pumpControls();
					});
				}
			});
		}
	}

	private void pumpControls() {
		while (!this.closed && !this.mutating && !this.advancing) {
			Operation operation = this.operations.pollFirst();
			if (operation == null) {
				this.mutationWaiting = false;
				return;
			}
			Peer peer = operation.peer();
			if (!peer.connected().getAsBoolean() || !peer.operator().getAsBoolean()) {
				this.reply(operation, outcome(Result.DENIED));
				continue;
			}
			Border border = peer.border().get();
			this.mutating = true;
			this.mutationWorker.execute(() -> {
				Outcome result = outcome(Result.UNAVAILABLE);
				try {
					if (!this.closed && border != null) {
						result = operation.mutation().apply(border, terminal -> this.server.execute(() -> this.reply(operation, terminal)));
					}
				} catch (IOException failure) {
					LOGGER.warn("Could not save a hydrology control", failure);
					result = outcome(Result.PERSISTENCE_FAILED);
				} catch (RuntimeException failure) {
					LOGGER.warn("Could not apply a hydrology control", failure);
				} finally {
					Outcome complete = result;
					this.server.execute(() -> this.completeControl(operation, complete));
				}
			});
		}
	}

	private void completeControl(Operation operation, Outcome outcome) {
		View view = this.views.get(operation.peer().key());
		boolean written = view != null && operation.settings() && outcome.code() == Result.APPLIED;
		if (written) {
			view.writes++;
		}
		try {
			this.reply(operation, outcome);
		} finally {
			// A view whose projections keep being overtaken by its own writes gets a whole projection, with the map data, after the write
			// and before the next write starts.
			boolean projectAgain = written && view.overtaken >= OVERTAKEN_LIMIT;
			if ((outcome.code() == Result.QUEUED || projectAgain) && view != null && this.current(view)
				&& view.peer.operator().getAsBoolean()) {
				if (projectAgain) {
					this.publishProjection(view);
				} else {
					this.publishAdmission(view);
				}
			} else {
				this.finishControl();
			}
		}
	}

	private void publishProjection(View view) {
		Query query = new Query(view, true, this.nanoTime.getAsLong() - view.tilesAt >= 0, view.tiles, view.writes);
		this.viewWorker.execute(() -> {
			Projection projection = null;
			try {
				if (!this.closed) {
					this.world.advanceIndex();
					projection = this.project(query);
				}
			} catch (RuntimeException failure) {
				LOGGER.warn("Could not assemble a hydrology screen update", failure);
			} finally {
				Projection complete = projection;
				this.server.execute(() -> {
					try {
						if (complete != null) {
							this.deliver(complete);
						}
					} finally {
						this.finishControl();
					}
				});
			}
		});
	}

	private void publishAdmission(View view) {
		// The next mutation can remove this row before the periodic view reads it. Send the durable admission first.
		this.viewWorker.execute(() -> {
			HydrologySnapshot snapshot = null;
			try {
				if (!this.closed) {
					snapshot = this.world.snapshot(true, view.request.afterLandmassId(), HydrologyLimits.MAX_STATUS_ROWS, List.of());
				}
			} catch (RuntimeException failure) {
				LOGGER.warn("Could not assemble a hydrology pregeneration update", failure);
			} finally {
				HydrologySnapshot complete = snapshot;
				this.server.execute(() -> {
					try {
						if (complete != null && this.current(view) && view.peer.operator().getAsBoolean()) {
							this.send(view.peer, view.request.viewId(), complete);
							view.overtaken = 0;
						}
					} finally {
						this.finishControl();
					}
				});
			}
		});
	}

	private void finishControl() {
		this.mutating = false;
		this.pumpControls();
	}

	private void reply(Operation operation, Outcome outcome) {
		if (!this.closed && operation.peer().connected().getAsBoolean()) {
			operation.reply().accept(operation.peer().operator().getAsBoolean() ? outcome : outcome(Result.DENIED));
		}
	}

	private void pumpViews() {
		if (this.closed || this.projecting || this.views.isEmpty()) {
			return;
		}
		long now = this.nanoTime.getAsLong();
		List<Query> work = new ArrayList<>();
		for (View view : this.views.values()) {
			if (now - view.statusAt >= 0 && view.peer.connected().getAsBoolean()) {
				boolean detailed = view.peer.operator().getAsBoolean();
				work.add(new Query(view, detailed, now - view.tilesAt >= 0, view.tiles, view.writes));
				view.statusAt = now + STATUS_INTERVAL;
			}
		}
		if (work.isEmpty()) {
			return;
		}
		this.projecting = true;
		this.viewWorker.execute(() -> {
			List<Projection> projected = new ArrayList<>();
			try {
				if (!this.closed) {
					this.world.advanceIndex();
					for (Query query : work) {
						projected.add(this.project(query));
					}
				}
			} catch (RuntimeException failure) {
				LOGGER.warn("Could not assemble a hydrology screen update", failure);
			} finally {
				this.server.execute(() -> {
					this.projecting = false;
					for (Projection projection : projected) {
						this.deliver(projection);
					}
				});
			}
		});
	}

	private Projection project(Query query) {
		HydrologyStatusRequest request = query.view().request;
		Map<Key, HydrologyMapTile> tiles = new LinkedHashMap<>();
		Map<Key, HydrologyRiverTile> rivers = new LinkedHashMap<>();
		List<HydrologyMapTile.States> states = new ArrayList<>();
		if (query.detailed()) {
			for (Key key : request.tiles()) {
				HydrologyMapTile tile = query.priorTiles().get(key);
				HydrologyMapTile sampled = this.world.tile(key);
				if (query.refreshTiles() || tile == null) {
					tile = sampled;
				}
				tiles.put(key, tile);
				states.add(this.world.states(tile));
				if (request.riverDetail()) {
					rivers.put(key, this.world.rivers(key));
				}
			}
		}
		HydrologySnapshot snapshot = this.world.snapshot(query.detailed(), query.detailed() ? request.afterLandmassId() : null,
			HydrologyLimits.MAX_STATUS_ROWS, states);
		return new Projection(query, snapshot, tiles, rivers);
	}

	private void deliver(Projection projection) {
		Query query = projection.query();
		View view = query.view();
		if (!this.current(view)) {
			return;
		}
		if (query.detailed() && !view.peer.operator().getAsBoolean()) {
			view.statusAt = this.nanoTime.getAsLong();
			return;
		}
		if (query.writes() != view.writes) {
			// A client takes the reply to its own control as the point from which snapshots show it: a projection that started before
			// that reply could still show the old settings, so it is dropped and the view is projected again at the next tick.
			// Writes by other peers do not matter here, they are not waiting for a snapshot that shows them.
			view.overtaken++;
			view.statusAt = this.nanoTime.getAsLong();
			return;
		}
		view.overtaken = 0;
		long viewId = view.request.viewId();
		this.send(view.peer, viewId, projection.snapshot());
		projection.tiles().forEach((key, tile) -> {
			HydrologyMapTile prior = view.tiles.get(key);
			if (prior == null || prior.geometryRevision() != tile.geometryRevision()) {
				this.send(view.peer, viewId, tile);
			}
		});
		projection.rivers().forEach((key, river) -> {
			if (!river.equals(view.rivers.get(key))) {
				this.send(view.peer, viewId, river);
			}
		});
		view.tiles = Map.copyOf(projection.tiles());
		view.rivers = Map.copyOf(projection.rivers());
		if (query.refreshTiles()) {
			view.tilesAt = this.nanoTime.getAsLong() + TILE_INTERVAL;
		}
	}

	private static <T> Map<Key, T> kept(Map<Key, T> sent, List<Key> requested) {
		Map<Key, T> kept = new LinkedHashMap<>();
		for (Key key : requested) {
			T value = sent.get(key);
			if (value != null) {
				kept.put(key, value);
			}
		}
		return kept;
	}

	private boolean current(View view) {
		return !this.closed && this.views.get(view.peer.key()) == view && view.peer.connected().getAsBoolean();
	}

	private void send(Peer peer, long viewId, HydrologyUpdate.Body body) {
		if (!this.closed && peer.connected().getAsBoolean()) {
			peer.send().accept(new HydrologyUpdate(this.sessionId, viewId, ++this.sequence, body));
		}
	}

	private static Outcome outcome(Result result) {
		return new Outcome(result, null, 0);
	}

	@Override
	public void close() {
		this.closed = true;
		this.views.clear();
		this.operations.clear();
	}
}
