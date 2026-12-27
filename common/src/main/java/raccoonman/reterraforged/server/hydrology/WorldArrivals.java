package raccoonman.reterraforged.server.hydrology;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;

import org.jetbrains.annotations.Nullable;

import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.TicketType;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.PortalProcessor;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.Portal;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.phys.Vec3;
import raccoonman.reterraforged.network.hydrology.HydrologyLimits;
import raccoonman.reterraforged.network.hydrology.HydrologyTelemetryPayloads.ArrivalReason;
import raccoonman.reterraforged.network.hydrology.HydrologyTelemetryPayloads.ArrivalState;
import raccoonman.reterraforged.network.hydrology.HydrologyTelemetryPayloads.ArrivalStatusV2;
import raccoonman.reterraforged.server.ExplorationHooks;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.LazyFluvialOverlay;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.LazyFluvialOverlay.ArrivalProgress;

/** Coordinates explicit moves on the server thread. Terrain preparation talks only to its overlay and retained pages. */
public final class WorldArrivals implements AutoCloseable {
	private static final long PROGRESS_INTERVAL_NANOS = TimeUnit.SECONDS.toNanos(1);
	private static final int LANDING_MARGIN = 16;
	private static final int LANDING_TICKET_DISTANCE = 1;
	// PortalForcer searches 16 blocks from the projection, then tests the frame and its sides.
	private static final int NETHER_PORTAL_LANDING_DISTANCE = 2;
	private static final TicketType<Long> LANDING_TICKET = TicketType.create("reterraforged_arrival", Long::compare);
	private static final AtomicLong IDS = new AtomicLong();

	private record Target(ServerLevel level, Vec3 position) {
		ChunkPos chunk() {
			return new ChunkPos(BlockPos.containing(this.position));
		}
	}

	private record Footprint(int minX, int minZ, int maxX, int maxZ) {
		Footprint(ChunkPos centre, int margin) {
			this(Math.max(-HydrologyLimits.WORLD_LIMIT, centre.getMinBlockX() - margin),
				Math.max(-HydrologyLimits.WORLD_LIMIT, centre.getMinBlockZ() - margin),
				Math.min(HydrologyLimits.WORLD_LIMIT - 1, centre.getMaxBlockX() + margin),
				Math.min(HydrologyLimits.WORLD_LIMIT - 1, centre.getMaxBlockZ() + margin));
		}

		boolean contains(Vec3 position) {
			BlockPos block = BlockPos.containing(position);
			return block.getX() >= this.minX && block.getX() <= this.maxX && block.getZ() >= this.minZ && block.getZ() <= this.maxZ;
		}
	}

	private static final class Pending {
		final long id = IDS.incrementAndGet();
		final long started = System.nanoTime();
		final ServerPlayer player;
		final ServerLevel source;
		final Target target;
		final @Nullable PortalProcessor portal;
		final Footprint footprint;
		final int landingDistance;
		final Footprint landingFootprint;
		@Nullable BooleanSupplier move;
		boolean requiresControl;
		// The travel command said that it is queued, so it also says that it is done. A plain teleport says so itself.
		boolean announced;
		boolean ticketed;
		boolean portalDeclined;
		long sequence;
		int lastPortalAttempt;
		boolean beforeNativeTransfer;
		ArrivalState state = ArrivalState.ACCEPTED;
		volatile ArrivalProgress progress = ArrivalProgress.UNKNOWN;
		ArrivalProgress sentProgress = ArrivalProgress.UNKNOWN;
		long lastSent;

		Pending(ServerPlayer player, Target target, @Nullable PortalProcessor portal, int margin) {
			this.player = player;
			this.source = player.serverLevel();
			this.target = target;
			this.portal = portal;
			this.footprint = new Footprint(target.chunk(), margin);
			this.landingDistance = portal != null && portal.isSamePortal((Portal) Blocks.NETHER_PORTAL)
				? NETHER_PORTAL_LANDING_DISTANCE : LANDING_TICKET_DISTANCE;
			this.landingFootprint = portal == null ? this.footprint : new Footprint(target.chunk(), this.landingDistance * 16);
		}
	}

	private final MinecraftServer server;
	private final LazyFluvialOverlay overlay;
	private final Predicate<ServerLevel> bound;
	private final ArrivalReadiness<UUID, Target> readiness = new ArrivalReadiness<>();
	private final Map<UUID, Pending> pending = new LinkedHashMap<>();
	private @Nullable Pending replaying;

	public WorldArrivals(MinecraftServer server, LazyFluvialOverlay overlay, Predicate<ServerLevel> bound) {
		this.server = server;
		this.overlay = overlay;
		this.bound = bound;
	}

	public int enqueue(ServerPlayer player, ServerLevel level, Vec3 position) {
		Target target = new Target(level, position);
		if (!this.validTarget(target, true)) {
			player.sendSystemMessage(Component.translatableWithFallback("reterraforged.server.hydrology.travel.unavailable",
				"Hydrology travel: the destination is unavailable."));
			return 0;
		}
		UUID id = player.getUUID();
		Pending previous = this.pending.get(id);
		if (previous != null && previous.portal == null && previous.player == player && previous.target.equals(target)) {
			previous.move = () -> move(player, target);
			previous.requiresControl = true;
			previous.announced = true;
			return 1;
		}
		Pending request = new Pending(player, target, null, LANDING_MARGIN);
		request.move = () -> move(player, target);
		request.requiresControl = true;
		request.announced = true;
		if (!this.admit(request, previous)) {
			player.sendSystemMessage(Component.translatableWithFallback("reterraforged.server.hydrology.travel.queueFull",
				"Hydrology travel: the queue is full. Try again later."));
			return 0;
		}
		player.sendSystemMessage(Component.translatableWithFallback("reterraforged.server.hydrology.travel.queued",
			"Hydrology travel queued. You can keep playing while the destination is prepared."));
		return 1;
	}

	/** Intercepts a native move before its player or connection changes. True means the caller must return. */
	public boolean holdTeleport(ServerPlayer player, ServerLevel level, Vec3 position, boolean replaceWarm, BooleanSupplier move) {
		if (!this.present(player)) return false;
		var target = new Target(level, position);
		UUID id = player.getUUID();
		Pending previous = this.pending.get(id);
		if (this.replaying != null && this.replaying.player == player && this.replaying.target.equals(target)) return false;
		if (previous != null && previous.player == player && previous.portal != null && previous.beforeNativeTransfer
				&& previous.target.level == level && previous.footprint.contains(position)) return false;
		if (!this.validTarget(target, false)) {
			player.sendSystemMessage(Component.translatableWithFallback("reterraforged.server.hydrology.travel.unavailable",
				"Hydrology travel: the destination is unavailable."));
			return true;
		}
		var footprint = new Footprint(target.chunk(), LANDING_MARGIN);
		if (player.serverLevel() == level && sameAnchorChunk(player.position(), position) || chunksReady(level, footprint)) {
			// Connection movement corrections within loaded chunks do not replace an outstanding travel request.
			if (replaceWarm && previous != null) this.cancel(previous, ArrivalReason.SUPERSEDED);
			return false;
		}
		if (previous != null && previous.portal == null && previous.player == player && previous.target.equals(target)) {
			previous.move = move;
			previous.requiresControl = false;
			return true;
		}
		var request = new Pending(player, target, null, LANDING_MARGIN);
		request.move = move;
		if (!this.admit(request, previous)) {
			player.sendSystemMessage(Component.translatableWithFallback("reterraforged.server.hydrology.travel.queueFull",
				"Hydrology travel: the queue is full. Try again later."));
		}
		return true;
	}

	private boolean admit(Pending request, @Nullable Pending previous) {
		UUID id = request.player.getUUID();
		Target target = request.target;
		Footprint bounds = request.footprint;
		if (previous != null && previous.target.equals(target)) this.readiness.cancel(id);
		if (!this.readiness.admit(id, target, 0, () -> this.overlay.prepareArrival(bounds.minX, bounds.minZ, bounds.maxX, bounds.maxZ,
				progress -> request.progress = progress))) {
			return false;
		}
		if (previous != null) {
			this.pending.remove(id, previous);
			releaseTicket(previous);
			this.send(previous, ArrivalState.CANCELLED, ArrivalReason.SUPERSEDED);
		}
		this.pending.put(id, request);
		this.send(request, ArrivalState.ACCEPTED, ArrivalReason.NONE);
		return true;
	}

	/** Called after vanilla's portal timer and eligibility check, before cooldown or destination lookup. */
	public boolean portalReady(ServerPlayer player, ServerLevel from, PortalProcessor portal) {
		ServerLevel level;
		BlockPos exit;
		int margin;
		boolean netherPortal = portal.isSamePortal((Portal) Blocks.NETHER_PORTAL);
		if (netherPortal) {
			level = this.server.getLevel(from.dimension() == Level.NETHER ? Level.OVERWORLD : Level.NETHER);
			if (level == null || !this.bound.test(level)) return true;
			exit = projectedNetherExit(from, level, player.position());
			// PortalForcer's search is 128 blocks in the Overworld, 16 in the Nether. Keep a whole-chunk halo.
			margin = level.dimension() == Level.NETHER ? 32 : 144;
		} else if (portal.isSamePortal((Portal) Blocks.END_PORTAL) && from.dimension() != Level.END) {
			level = this.server.getLevel(Level.END);
			if (level == null || !this.bound.test(level)) return true;
			exit = ServerLevel.END_SPAWN_POINT;
			margin = 32;
		} else {
			return true;
		}

		Target target = new Target(level, Vec3.atBottomCenterOf(exit));
		if (!this.validTarget(target, true)) return true;
		UUID id = player.getUUID();
		Pending request = this.pending.get(id);
		if (request == null || request.player != player || request.source != from || request.portal != portal
			|| request.target.level != level || !sameAnchorChunk(request.target.position, target.position)) {
			Pending next = new Pending(player, target, portal, margin);
			next.lastPortalAttempt = this.server.getTickCount();
			if (!this.admit(next, request)) return false;
			request = next;
		}
		request.lastPortalAttempt = this.server.getTickCount();
		if (request.portalDeclined) return false;
		var snapshot = this.readiness.snapshot(id);
		if (snapshot == null || snapshot.state() == ArrivalReadiness.State.CANCELLED || snapshot.state() == ArrivalReadiness.State.FAILED) {
			// Holding a failed attempt until the player steps out prevents an immediate cold retry through vanilla.
			this.update(request, ArrivalState.FAILED, ArrivalReason.DESTINATION_UNAVAILABLE);
			return false;
		}
		if (snapshot.state() == ArrivalReadiness.State.READY) {
			if (netherPortal && !this.readyForTransfer(request)) {
				this.update(request, ArrivalState.GENERATING, ArrivalReason.NONE);
				return false;
			}
			request.beforeNativeTransfer = true;
			this.update(request, ArrivalState.READY, ArrivalReason.NONE);
			// The ready lease stays alive through vanilla's entire call. The next server tick releases it.
			return true;
		}
		return false;
	}

	private static boolean sameAnchorChunk(Vec3 a, Vec3 b) {
		BlockPos first = BlockPos.containing(a), second = BlockPos.containing(b);
		return (first.getX() >> 4) == (second.getX() >> 4) && (first.getZ() >> 4) == (second.getZ() >> 4);
	}

	public int cancel(ServerPlayer player) {
		var request = this.pending.get(player.getUUID());
		if (request == null || request.player != player) return 0;
		if (request.portal == null) this.cancel(request, ArrivalReason.PLAYER_CANCELLED);
		else if (!request.beforeNativeTransfer && !request.portalDeclined) {
			request.portalDeclined = true;
			this.readiness.cancel(player.getUUID());
			releaseTicket(request);
			this.send(request, ArrivalState.CANCELLED, ArrivalReason.PLAYER_CANCELLED);
		} else return 0;
		return 1;
	}

	public void tick() {
		this.readiness.tick();
		for (Pending request : List.copyOf(this.pending.values())) {
			ServerPlayer player = request.player;
			var id = player.getUUID();
			if (this.pending.get(id) != request) continue;
			if (request.portal != null && request.beforeNativeTransfer) {
				this.pending.remove(id, request);
				this.readiness.cancel(id);
				releaseTicket(request);
				if (player.serverLevel() == request.target.level) this.send(request, ArrivalState.TRANSFERRED, ArrivalReason.NONE);
				else this.send(request, ArrivalState.CANCELLED, ArrivalReason.TRANSFER_REJECTED);
				continue;
			}
			if (!this.stillHere(request) || !this.validTarget(request.target, request.requiresControl || request.portal != null)
				|| request.portal != null && this.server.getTickCount() - request.lastPortalAttempt > 1) {
				this.cancel(request, ArrivalReason.DESTINATION_UNAVAILABLE);
				continue;
			}
			if (request.portalDeclined) continue;
			var snapshot = this.readiness.snapshot(id);
			if (request.portal != null && (snapshot == null
				|| snapshot.state() == ArrivalReadiness.State.CANCELLED || snapshot.state() == ArrivalReadiness.State.FAILED)) continue;
			if (snapshot == null || !snapshot.target().equals(request.target)) {
				this.cancel(request, ArrivalReason.DESTINATION_UNAVAILABLE);
				continue;
			}
			switch (snapshot.state()) {
				case QUEUED -> this.update(request, ArrivalState.QUEUED, ArrivalReason.WAITING_FOR_SLOT);
				case WARMING -> this.update(request, ArrivalState.SOLVING, ArrivalReason.NONE);
				case READY -> {
					if (request.portal == null) {
						if (this.readyForTransfer(request)) this.transfer(request);
						else this.update(request, ArrivalState.GENERATING, ArrivalReason.NONE);
					}
				}
				case FAILED -> {
					this.pending.remove(id, request);
					this.readiness.cancel(id);
					this.send(request, ArrivalState.FAILED, ArrivalReason.DESTINATION_UNAVAILABLE);
					player.sendSystemMessage(Component.translatableWithFallback("reterraforged.server.hydrology.travel.prepareFailed",
						"Hydrology travel: the destination could not be prepared."));
				}
				case CANCELLED -> this.cancel(request, ArrivalReason.DESTINATION_UNAVAILABLE);
			}
		}
	}

	private boolean present(ServerPlayer player) {
		return this.server.getPlayerList().getPlayer(player.getUUID()) == player && player.isAlive() && !player.hasDisconnected();
	}

	private boolean stillHere(Pending request) {
		ServerPlayer player = request.player;
		return this.present(player) && player.serverLevel() == request.source
			&& (!request.requiresControl || HydrologyPermissions.canControl(player.createCommandSourceStack()));
	}

	private boolean validTarget(Target target, boolean respectBorder) {
		return this.server.getLevel(target.level.dimension()) == target.level && this.bound.test(target.level)
			&& (respectBorder ? validPosition(target.level, target.position) : spawnable(target.position));
	}

	/** Vanilla coordinate scale, ordinarily eight when returning from the Nether. */
	public static BlockPos projectedNetherExit(ServerLevel from, ServerLevel to, Vec3 point) {
		double scale = DimensionType.getTeleportationScale(from.dimensionType(), to.dimensionType());
		return to.getWorldBorder().clampToBounds(point.x() * scale, point.y(), point.z() * scale);
	}

	static boolean validPosition(ServerLevel level, Vec3 point) {
		return spawnable(point) && level.getWorldBorder().isWithinBounds(BlockPos.containing(point));
	}

	private static boolean spawnable(Vec3 point) {
		return Double.isFinite(point.x()) && Double.isFinite(point.y()) && Double.isFinite(point.z())
			&& Level.isInSpawnableBounds(BlockPos.containing(point));
	}

	private boolean readyForTransfer(Pending request) {
		if (!request.ticketed) {
			Target target = request.target;
			// Vanilla and replacement schedulers use this public request to load the chunks over subsequent ticks.
			target.level.getChunkSource().addRegionTicket(LANDING_TICKET, target.chunk(), request.landingDistance, request.id);
			request.ticketed = true;
		}
		return chunksReady(request.target.level, request.landingFootprint);
	}

	private static boolean chunksReady(ServerLevel level, Footprint footprint) {
		var cache = level.getChunkSource();
		for (int z = footprint.minZ >> 4; z <= footprint.maxZ >> 4; z++) {
			for (int x = footprint.minX >> 4; x <= footprint.maxX >> 4; x++) {
				if (cache.getChunkNow(x, z) == null) return false;
			}
		}
		return true;
	}

	private static void releaseTicket(Pending request) {
		if (request.ticketed) {
			Target target = request.target;
			target.level.getChunkSource().removeRegionTicket(LANDING_TICKET, target.chunk(), request.landingDistance, request.id);
			request.ticketed = false;
		}
	}

	private void transfer(Pending request) {
		this.update(request, ArrivalState.READY, ArrivalReason.NONE);
		try {
			this.replaying = request;
			if (!this.readiness.tryTransfer(request.player.getUUID(), request.target, () -> {
				if (!request.move.getAsBoolean() || request.player.serverLevel() != request.target.level
						|| request.player.position().distanceToSqr(request.target.position) > 0.01) {
					throw new IllegalStateException("Hydrology travel did not arrive at the prepared target");
				}
				// Some mod teleports reach the connection directly. Give vanilla the same short handoff as /tp.
				Target target = request.target;
				target.level.getChunkSource().addRegionTicket(TicketType.POST_TELEPORT, target.chunk(), LANDING_TICKET_DISTANCE,
					request.player.getId());
			})) return;
			this.pending.remove(request.player.getUUID(), request);
			this.send(request, ArrivalState.TRANSFERRED, ArrivalReason.NONE);
			if (request.announced) {
				request.player.sendSystemMessage(Component.translatableWithFallback("reterraforged.server.hydrology.travel.complete",
					"Hydrology travel complete."));
			}
		} catch (RuntimeException refused) {
			this.pending.remove(request.player.getUUID(), request);
			this.send(request, ArrivalState.FAILED, ArrivalReason.TRANSFER_REJECTED);
			request.player.sendSystemMessage(Component.translatableWithFallback("reterraforged.server.hydrology.travel.rejected",
				"Hydrology travel: the server rejected the prepared transfer."));
		} finally {
			this.replaying = null;
			releaseTicket(request);
		}
	}

	private static boolean move(ServerPlayer player, Target target) {
		var point = target.position;
		return player.teleportTo(target.level, point.x(), point.y(), point.z(), Set.of(), player.getYRot(), player.getXRot());
	}

	private void cancel(Pending request, ArrivalReason reason) {
		UUID id = request.player.getUUID();
		if (!this.pending.remove(id, request)) return;
		this.readiness.cancel(id);
		releaseTicket(request);
		this.send(request, ArrivalState.CANCELLED, reason);
	}

	private void update(Pending request, ArrivalState state, ArrivalReason reason) {
		if (request.state != state || (System.nanoTime() - request.lastSent >= PROGRESS_INTERVAL_NANOS
				&& !request.sentProgress.equals(request.progress))) {
			this.send(request, state, reason);
		}
	}

	private void send(Pending request, ArrivalState state, ArrivalReason reason) {
		request.state = state;
		request.lastSent = System.nanoTime();
		ArrivalProgress progress = request.progress;
		request.sentProgress = progress;
		var player = request.player;
		if (this.server.getPlayerList().getPlayer(player.getUUID()) != player || player.hasDisconnected()) return;
		Vec3 point = request.target.position;
		ExplorationHooks.sendArrivalStatus(player, new ArrivalStatusV2(request.id, ++request.sequence, request.target.level.dimension().location(),
			point.x(), point.y(), point.z(), state, reason, TimeUnit.NANOSECONDS.toMillis(request.lastSent - request.started),
			progress.etaMillis(), progress.landmassesReady(), progress.landmassesNeeded(), !state.terminal()));
	}

	@Override
	public void close() {
		this.readiness.close();
		for (var request : List.copyOf(this.pending.values())) this.cancel(request, ArrivalReason.WORLD_CLOSED);
	}
}
