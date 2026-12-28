package raccoonman.reterraforged.world.worldgen.hydrology.landscape.world;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

import org.jetbrains.annotations.Nullable;

import com.mojang.serialization.Dynamic;

import io.netty.channel.local.LocalAddress;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.PortalProcessor;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.storage.WorldData;
import net.minecraft.world.phys.Vec3;
import raccoonman.reterraforged.RTFCommon;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialWorldPolicy;
import raccoonman.reterraforged.network.hydrology.HydrologyControlRequest;
import raccoonman.reterraforged.network.hydrology.HydrologyStatusRequest;
import raccoonman.reterraforged.network.hydrology.HydrologySnapshot;
import raccoonman.reterraforged.network.hydrology.HydrologyUpdate;
import raccoonman.reterraforged.network.hydrology.HydrologyTelemetryPayloads.FrameTimingV2;
import raccoonman.reterraforged.network.hydrology.HydrologyTelemetryPayloads.IdleSettingsV2;
import raccoonman.reterraforged.network.hydrology.HydrologyTelemetryPayloads.RuntimeStatusV2;
import raccoonman.reterraforged.server.ExplorationHooks;
import raccoonman.reterraforged.server.hydrology.WorldHydrology;
import raccoonman.reterraforged.server.hydrology.HydrologyService;
import raccoonman.reterraforged.server.hydrology.HydrologyPermissions;
import raccoonman.reterraforged.server.hydrology.MemoryRefusalNotice;
import raccoonman.reterraforged.server.hydrology.WorldArrivals;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.RTFRandomState;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlayRegistry;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.MirrorFluvialOverlay;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.AdmissionCollector;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.ClientFrameTelemetry;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.LazyFluvialOverlay;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.StartAhead;

/**
 * What the game tells the landscapes that follow exploration, one per server: once a second the players in a level that generates
 * with the landscape or a live mirror, with their velocities ({@link StartAhead#players}); the far side of a Nether portal a player
 * stands in, once a second while they stand there; the target of a teleport; and whether a single-player game is paused (the
 * overlay's idle). All of it arrives on the server thread and only moves computations earlier or later; no answer of the overlay
 * depends on it. A dedicated server's watchdog also asks, on its own thread, how long the server thread waited for landmasses in a tick.
 */
final class RealisticExploration implements ExplorationHooks.Listener {
	static final int START_AHEAD_TICKS = 20;
	static final int PORTAL_TICKS = 20;
	static final RealisticExploration INSTANCE = new RealisticExploration();

	// Touched by the server thread only, except the map itself (levels bind and close on the server thread, tests elsewhere).
	static final class Session {
		final ExploredLandscape landscape;
		final @Nullable WorldHydrology hydrology;
		final @Nullable WorldArrivals arrivals;
		final ClientFrameTelemetry frames = new ClientFrameTelemetry();
		private final PlayerMotion motion = new PlayerMotion();
		private final MemoryRefusalNotice memoryNotice = new MemoryRefusalNotice();
		final Map<Object, Long> portalAsked = new HashMap<>();
		long ticks;
		boolean paused;
		private boolean chunksLeftOut;

		Session(ExploredLandscape landscape) {
			this(landscape, null);
		}

		Session(ExploredLandscape landscape, @Nullable WorldHydrology hydrology) {
			this(landscape, hydrology, null);
		}

		Session(ExploredLandscape landscape, @Nullable WorldHydrology hydrology, @Nullable WorldArrivals arrivals) {
			this.landscape = landscape;
			this.hydrology = hydrology;
			this.arrivals = arrivals;
		}

		void close() {
			this.frames.retain(connection -> false, connection -> false);
			if (this.arrivals != null) this.arrivals.close();
			if (this.hydrology != null) this.hydrology.close();
		}

		/** Counts a server tick; true on every {@link #START_AHEAD_TICKS}th, when the players are sampled. */
		boolean tick() {
			return ++this.ticks % START_AHEAD_TICKS == 0;
		}

		void startAhead(List<PlayerMotion.Sample> samples) {
			this.startAhead(samples, null, false);
		}

		void startAhead(List<PlayerMotion.Sample> samples, @Nullable StartAhead.Player emptyWorldAnchor, boolean idleEnabled) {
			List<StartAhead.Player> players = this.motion.sample(samples, this.ticks);
			if (idleEnabled) {
				if (players.isEmpty() && emptyWorldAnchor != null) players = List.of(emptyWorldAnchor);
				this.landscape.startAhead().idlePlayers(players);
			} else {
				this.landscape.startAhead().players(players);
			}
		}

		/** Tells the overlay whether the game is idle, when that changed; true when it did. */
		boolean idle(boolean paused) {
			if (this.paused == paused) {
				return false;
			}
			this.paused = paused;
			this.landscape.overlay().idle(paused);
			return true;
		}

		/** Whether a player in a portal is due to ask again: the first tick, then once every {@link #PORTAL_TICKS}. */
		boolean portalDue(Object player) {
			Long last = this.portalAsked.get(player);
			if (last != null && this.ticks - last < PORTAL_TICKS) {
				return false;
			}
			this.portalAsked.put(player, this.ticks);
			return true;
		}
	}

	private final Map<Object, Session> sessions = new ConcurrentHashMap<>();
	private final Map<MinecraftServer, FixedStatus> fixed = new ConcurrentHashMap<>();

	private static final class FixedStatus {
		private final FluvialWorldSession world;
		private final long id = HydrologyService.nextStatusSessionId();
		private final HydrologySnapshot snapshot;
		private final HydrologySnapshot detailedSnapshot;
		private long sequence;

		FixedStatus(FluvialWorldSession world) {
			this.world = world;
			int ready = world.store().seeded().size();
			var activity = new HydrologySnapshot.Activity(false, false, 0, 0, 0, 0, 0, 0, ready, ready, 0, 0);
			boolean fixedSet = world.policy() == FluvialWorldPolicy.PRECOMPUTED_SET_ONLY;
			this.snapshot = new HydrologySnapshot(activity, null, List.of(), null, true, List.of(), List.of(),
				world.neighborDiscoveryComplete(), List.of(), fixedSet);
			this.detailedSnapshot = new HydrologySnapshot(activity, null, List.of(), null, true, List.of(), List.of(),
				world.neighborDiscoveryComplete(), WorldHydrology.preparationNeighbors(world.preparationDispatch(), ignored -> false), fixedSet);
		}

		void status(HydrologyStatusRequest request, boolean detailed, Consumer<HydrologyUpdate> send) {
			if (request.action() != HydrologyStatusRequest.Action.CLOSE) {
				send.accept(new HydrologyUpdate(this.id, request.viewId(), ++this.sequence, detailed ? this.detailedSnapshot : this.snapshot));
			}
		}
	}

	static void attachFixed(@Nullable Object server, FluvialWorldSession world) {
		if (server instanceof MinecraftServer minecraft) {
			INSTANCE.fixed.put(minecraft, new FixedStatus(world));
			ExplorationHooks.install(INSTANCE);
		}
	}

	static void detachFixed(FluvialWorldSession world) {
		INSTANCE.fixed.forEach((server, status) -> {
			if (status.world == world) INSTANCE.fixed.remove(server, status);
		});
	}

	private RealisticExploration() {
	}

	static void attach(@Nullable Object server, ExploredLandscape landscape) {
		if (server == null) {
			return;
		}
		WorldHydrology hydrology = server instanceof MinecraftServer minecraft ? new WorldHydrology(minecraft, landscape) : null;
		WorldArrivals arrivals = server instanceof MinecraftServer minecraft
			? new WorldArrivals(minecraft, landscape.overlay(), level -> {
				Session session = INSTANCE.sessionOf(level);
				return session != null && session.landscape == landscape;
			}) : null;
		Session next = new Session(landscape, hydrology, arrivals);
		if (server instanceof MinecraftServer minecraft) {
			landscape.overlay().bindIdleFrameTelemetry(next.frames, !minecraft.isDedicatedServer());
		}
		Session previous = INSTANCE.sessions.put(server, next);
		if (previous != null) previous.close();
		ExplorationHooks.install(INSTANCE);
	}

	/** The Overworld is bound and its server goes on starting: the landmass a player will stand on is opened meanwhile. */
	static void entry(MinecraftServer server, ExploredLandscape landscape) {
		WorldData world = server.getWorldData();
		// A world that is being created has no place yet, and nobody has been in it.
		if (!world.overworldData().isInitialized()) return;
		CompoundTag player = server.isDedicatedServer() ? null : world.getLoadedPlayerTag();
		if (player == null) {
			BlockPos spawn = world.overworldData().getSpawnPos();
			landscape.startAhead().entry(spawn.getX(), spawn.getZ());
			return;
		}
		ResourceKey<Level> dimension = DimensionType.parseLegacy(new Dynamic<>(NbtOps.INSTANCE, player.get("Dimension"))).result().orElse(Level.OVERWORLD);
		ListTag place = player.getList("Pos", Tag.TAG_DOUBLE);
		if (dimension == Level.OVERWORLD && place.size() == 3) landscape.startAhead().entry(place.getDouble(0), place.getDouble(2));
	}

	static void detach(ExploredLandscape landscape) {
		INSTANCE.sessions.forEach((server, session) -> {
			if (session.landscape == landscape && INSTANCE.sessions.remove(server, session)) session.close();
		});
	}

	@Nullable
	static Session session(Object server) {
		return INSTANCE.sessions.get(server);
	}

	// The session whose overlay the level generates with, or null.
	@Nullable
	private Session sessionOf(ServerLevel level) {
		MinecraftServer server = level.getServer();
		Session session = this.sessions.get(server);
		if (session == null) {
			return null;
		}
		FluvialOverlay bound = FluvialOverlayRegistry.global().overlayOf(server, level.dimension().location().toString());
		LazyFluvialOverlay owner = session.landscape.overlay();
		return bound == owner || hasLiveMirror(level.getChunkSource().randomState(), owner) ? session : null;
	}

	@Override
	public void serverStopping(MinecraftServer server) {
		Session session = this.sessions.get(server);
		if (session != null) session.landscape.overlay().serverStopping();
	}

	@Override
	public void serverStopPass(MinecraftServer server) {
		Session session = this.sessions.get(server);
		if (session != null) session.landscape.overlay().serverStopPass();
	}

	@Override
	public boolean mayStore(ServerLevel level, ChunkAccess chunk) {
		Session session = this.sessions.get(level.getServer());
		if (session == null || !madeAgain(session.landscape.overlay(), chunk.getPersistedStatus()) || this.sessionOf(level) != session) return true;
		if (!session.chunksLeftOut) {
			session.chunksLeftOut = true;
			RTFCommon.LOGGER.info("The first chunk that is not stored because a REALISTIC landmass was left out while the server stopped: {} in {}",
				chunk.getPos(), level.dimension().location());
		}
		return false;
	}

	/**
	 * Whether a chunk that has reached this status is generated again instead of being stored, because landmasses were left out while the
	 * server stopped. Before CARVERS it holds nothing but what follows from the seed. From then on its neighbours can have written their
	 * features into it, so it is always stored: its own landmasses were decided when its terrain was made.
	 */
	static boolean madeAgain(LazyFluvialOverlay overlay, ChunkStatus reached) {
		return overlay.leftLandmassesOut() && reached.isBefore(ChunkStatus.CARVERS);
	}

	@Override
	public void serverTick(MinecraftServer server) {
		Session session = this.sessions.get(server);
		if (session == null) {
			return;
		}
		AdmissionCollector.shared().serverTicked();
		boolean dedicated = server.isDedicatedServer();
		var players = server.getPlayerList().getPlayers();
		boolean noPlayers = players.isEmpty();
		session.frames.retain(connection -> {
			ServerPlayer player = playerOnConnection(players, connection);
			return player != null && allowsFrameReport(server, player);
		}, connection -> playerOnConnection(players, connection) != null);
		if (dedicated) session.idle(noPlayers);
		int last = server.getTickCount();
		if (last > 0) {
			var overlay = session.landscape.overlay();
			long[] times = server.getTickTimesNanos();
			int cap = dedicated ? (noPlayers ? 8 : 4) : 2;
			overlay.completedIdleTick(last, System.nanoTime(), times[last % times.length], server.tickRateManager().nanosecondsPerTick(), cap);
		}
		if (session.arrivals != null) session.arrivals.tick();
		if (session.hydrology != null) {
			session.hydrology.tick();
		}
		if (!session.tick()) {
			return;
		}
		List<PlayerMotion.Sample> samples = new ArrayList<>();
		ServerLevel overworld = server.overworld();
		boolean warmNetherReturn = session.landscape.store().settings().idleGenerationEnabled() && this.sessionOf(overworld) == session;
		for (ServerPlayer player : players) {
			ServerLevel level = player.serverLevel();
			if (level.getServer() == server && this.sessionOf(level) == session) {
				// A mirror shares the owner's block coordinates. A level change still resets motion.
				int view = needsOwnCourse(player, player.getVehicle())
					? 16 * Math.max(2, Math.min(player.requestedViewDistance(), server.getPlayerList().getViewDistance())) : -1;
				samples.add(new PlayerMotion.Sample(player.getUUID(), level, player.getX(), player.getZ(), view));
				session.memoryNotice.tell(player, session.landscape.overlay());
			} else if (warmNetherReturn && level.dimension() == Level.NETHER) {
				BlockPos projected = WorldArrivals.projectedNetherExit(level, overworld, player.position());
				samples.add(new PlayerMotion.Sample(player.getUUID(), level, projected.getX(), projected.getZ()));
			}
		}
		session.landscape.overlay().requestDeferredLandmasses();
		StartAhead.Player anchor = null;
		if (dedicated && noPlayers) {
			BlockPos spawn = server.overworld().getSharedSpawnPos();
			anchor = new StartAhead.Player(spawn.getX(), spawn.getZ(), 0.0, 0.0);
		}
		session.startAhead(samples, anchor, session.landscape.store().settings().idleGenerationEnabled());
	}

	// Only another player supplies a course for the same ride.
	static boolean needsOwnCourse(ServerPlayer player, @Nullable Entity vehicle) {
		return vehicle == null || !(vehicle.getControllingPassenger() instanceof ServerPlayer driver) || driver == player;
	}

	// A mirror borrows player start-ahead only when the level is actually generating with it.
	static boolean hasLiveMirror(@Nullable Object randomState, FluvialOverlay owner) {
		if (!(randomState instanceof RTFRandomState state)) {
			return false;
		}
		GeneratorContext context = state.generatorContext();
		return context != null && context.fluvialOverlay() instanceof MirrorFluvialOverlay mirror && mirror.isLiveMirrorOf(owner);
	}

	@Override
	public void paused(MinecraftServer server, boolean paused) {
		Session session = this.sessions.get(server);
		if (session != null) {
			AdmissionCollector.shared().serverTicked();
			session.idle(paused);
			session.landscape.overlay().idleGamePaused(paused);
			if (paused && session.hydrology != null) {
				session.hydrology.tick();
			}
		}
	}

	@Override
	public boolean hydrologyStatus(ServerPlayer player, HydrologyStatusRequest request, Consumer<HydrologyUpdate> send) {
		MinecraftServer server = player.serverLevel().getServer();
		WorldHydrology hydrology = this.hydrology(server);
		if (hydrology == null) {
			var status = this.fixed.get(server);
			if (status == null) return false;
			status.status(request, HydrologyPermissions.canControl(player.createCommandSourceStack()), send);
			return true;
		}
		hydrology.status(player, request, send);
		return true;
	}

	@Override
	public boolean hydrologyControl(ServerPlayer player, HydrologyControlRequest request, Consumer<HydrologyUpdate> send) {
		WorldHydrology hydrology = this.hydrology(player.serverLevel().getServer());
		if (hydrology == null) {
			return false;
		}
		hydrology.control(player, request, send);
		return true;
	}

	@Override
	public boolean idleSettings(ServerPlayer player, IdleSettingsV2 request, Consumer<HydrologyUpdate> send) {
		WorldHydrology hydrology = this.hydrology(player.serverLevel().getServer());
		if (hydrology == null) {
			return false;
		}
		hydrology.idleSettings(player, request, send);
		return true;
	}

	@Override
	public int hydrologyCommandStatus(CommandSourceStack source, String after) {
		WorldHydrology hydrology = this.hydrology(source.getServer());
		return hydrology == null ? -1 : hydrology.commandStatus(source, after);
	}

	@Override
	public int hydrologyCommandExport(CommandSourceStack source, boolean allReady, Set<String> ids) {
		MinecraftServer server = source.getServer();
		var live = this.sessions.get(server);
		var fixedStatus = this.fixed.get(server);
		FluvialWorldSession world = live != null ? live.landscape : fixedStatus == null ? null : fixedStatus.world;
		if (world == null) return -1;
		ExportSelection selection;
		try {
			selection = allReady ? ExportSelection.all() : ExportSelection.explored(ids);
		} catch (IllegalArgumentException invalid) {
			source.sendFailure(Component.translatableWithFallback("reterraforged.server.hydrology.export.invalidSelection",
				"Invalid selection of explored hydrology islands."));
			return 0;
		}
		world.exportService().export(selection, server.registryAccess()).whenCompleteAsync((result, failure) -> {
			if (failure != null) {
				RTFCommon.LOGGER.warn("Hydrology export failed", failure);
				source.sendFailure(Component.translatableWithFallback("reterraforged.server.hydrology.export.failed",
					"Hydrology export failed."));
			} else if (result instanceof ExportResult.Published published) {
				source.sendSuccess(() -> Component.translatableWithFallback("reterraforged.server.hydrology.export.published",
					"Exported %s ready landmasses to %s.", published.readyIslands(),
					"exports/reterraforged/" + published.output().getFileName()), false);
			} else if (result instanceof ExportResult.Refused refused) {
				RTFCommon.LOGGER.info("Hydrology export refused ({}): {}", refused.reason(), refused.detail());
				source.sendFailure(exportRefusalMessage(refused));
			}
		}, server::execute);
		return 1;
	}

	private static Component exportRefusalMessage(ExportResult.Refused refused) {
		return switch (refused.reason()) {
			case LIMIT_EXCEEDED -> ExportLimitMessages.refusal(refused.limit().orElseThrow());
			case UNKNOWN_OR_UNREADY_ISLAND -> Component.translatableWithFallback("reterraforged.server.hydrology.export.notReady",
				"A selected island is unknown or its hydrology is not ready.");
			case SNAPSHOT_INVALID -> Component.translatableWithFallback("reterraforged.server.hydrology.export.snapshotInvalid",
				"The hydrology export snapshot could not be verified.");
			case TERRAIN_UNPORTABLE -> Component.translatableWithFallback("reterraforged.server.hydrology.export.terrainUnportable",
				"This world's terrain settings cannot be included in a hydrology datapack.");
			case IN_PROGRESS -> Component.translatableWithFallback("reterraforged.server.hydrology.export.busy",
				"A hydrology export is already in progress.");
			case WORLD_CLOSED -> Component.translatableWithFallback("reterraforged.server.hydrology.export.worldClosed",
				"The world closed before the hydrology export could finish.");
			case IO -> Component.translatableWithFallback("reterraforged.server.hydrology.export.failed",
				"Hydrology export failed.");
			case OLDER_WORLD -> Component.translatableWithFallback("reterraforged.server.hydrology.export.olderWorld",
				"This world was created with an older version, so its hydrology cannot be exported as a datapack.");
		};
	}

	@Override
	public int hydrologyCommandControl(CommandSourceStack source, HydrologyControlRequest.Control control) {
		WorldHydrology hydrology = this.hydrology(source.getServer());
		return hydrology == null ? -1 : hydrology.commandControl(source, control);
	}

	@Override
	public boolean portalArrival(ServerPlayer player, ServerLevel source, PortalProcessor portal) {
		Session session = this.sessions.get(source.getServer());
		return session == null || session.arrivals == null || session.arrivals.portalReady(player, source, portal);
	}

	@Override
	public int queueTravel(ServerPlayer player, ServerLevel destination, Vec3 point) {
		Session session = this.sessionOf(destination);
		return session == null || session.arrivals == null ? -1 : session.arrivals.enqueue(player, destination, point);
	}

	@Override
	public boolean holdTeleport(ServerPlayer player, ServerLevel destination, Vec3 position, boolean replaceWarm, BooleanSupplier move) {
		if (!destination.getServer().isSameThread()) return false;
		Session session = this.sessionOf(destination);
		return session != null && session.arrivals != null && session.arrivals.holdTeleport(player, destination, position, replaceWarm, move);
	}

	@Override
	public int cancelTravel(ServerPlayer player) {
		Session session = this.sessions.get(player.serverLevel().getServer());
		return session == null || session.arrivals == null ? 0 : session.arrivals.cancel(player);
	}

	@Override
	public void frameTiming(ServerPlayer player, FrameTimingV2 timing) {
		MinecraftServer server = player.serverLevel().getServer();
		Session session = this.sessions.get(server);
		if (session != null && player.connection != null) {
			session.landscape.overlay().idleFrameTiming(player.connection, allowsFrameReport(server, player), timing, System.nanoTime());
		}
	}

	private static @Nullable ServerPlayer playerOnConnection(List<ServerPlayer> players, Object connection) {
		for (ServerPlayer player : players) {
			if (player.connection == connection) return player;
		}
		return null;
	}

	private static boolean allowsFrameReport(MinecraftServer server, ServerPlayer player) {
		var players = server.getPlayerList();
		boolean current = player.connection != null && players.getPlayer(player.getUUID()) == player;
		if (!current) return false;
		if (server.isDedicatedServer()) {
			boolean listed = players.getOps().get(player.getGameProfile()) != null;
			return ClientFrameTelemetry.allowsSender(true, true, false, false, listed);
		}
		boolean local = player.connection.getRemoteAddress() instanceof LocalAddress;
		boolean owner = server.isSingleplayerOwner(player.getGameProfile());
		return ClientFrameTelemetry.allowsSender(false, true, local, owner, false);
	}

	@Override
	public @Nullable RuntimeStatusV2 runtimeTelemetry(ServerPlayer player, HydrologyUpdate update) {
		WorldHydrology hydrology = this.hydrology(player.serverLevel().getServer());
		return hydrology == null ? null : hydrology.runtimeTelemetry(update);
	}

	private @Nullable WorldHydrology hydrology(MinecraftServer server) {
		Session session = this.sessions.get(server);
		return session == null ? null : session.hydrology;
	}

	@Override
	public void portal(Entity entity, Level level) {
		if (!(entity instanceof ServerPlayer player) || !(level instanceof ServerLevel from) || !player.canUsePortal(false)) {
			return;
		}
		// The far side as NetherPortalBlock.getPortalDestination finds it: the Overworld from the Nether, the Nether from anywhere else.
		ResourceKey<Level> destination = from.dimension() == Level.NETHER ? Level.OVERWORLD : Level.NETHER;
		ServerLevel target = from.getServer().getLevel(destination);
		if (target == null) {
			return;
		}
		Session session = this.sessionOf(target);
		if (session == null || !session.portalDue(player.getUUID())) {
			return;
		}
		double scale = DimensionType.getTeleportationScale(from.dimensionType(), target.dimensionType());
		BlockPos exit = target.getWorldBorder().clampToBounds(player.getX() * scale, player.getY(), player.getZ() * scale);
		session.landscape.startAhead().target(exit.getX(), exit.getZ(), StartAhead.Reason.PORTAL);
	}

	@Override
	public boolean watchesLandmasses(MinecraftServer server) {
		return this.sessions.containsKey(server);
	}

	@Override
	public long watchdogGrace(MinecraftServer server, long nextTickTime, long now, long maxTickNanos) {
		Session session = this.sessions.get(server);
		return session == null ? 0L : session.landscape.watchdogGrace(nextTickTime, now, maxTickNanos);
	}

	@Override
	public void teleport(Entity entity, @Nullable ServerLevel target, double x, double z) {
		if (!(entity instanceof ServerPlayer player)) {
			return;
		}
		ServerLevel level = target != null ? target : player.serverLevel();
		Session session = this.sessionOf(level);
		if (session != null) {
			session.landscape.startAhead().target(x, z, StartAhead.Reason.TELEPORT);
		}
	}

	@Override
	public void acceptedDimensionTransfer(ServerPlayer player, ServerLevel target, Vec3 position) {
		Session session = this.sessionOf(target);
		if (session == null) return;
		// The first destination travel tick must use support in that level, at the new position.
		if (target != player.serverLevel()) player.mainSupportingBlockPos = Optional.empty();
		session.landscape.startAhead().target(position.x(), position.z(), StartAhead.Reason.TELEPORT);
	}
}
