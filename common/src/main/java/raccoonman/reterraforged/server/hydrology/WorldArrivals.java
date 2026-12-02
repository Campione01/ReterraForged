package raccoonman.reterraforged.server.hydrology;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Predicate;

import org.jetbrains.annotations.Nullable;

import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.PortalProcessor;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.Portal;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.phys.Vec3;
import raccoonman.reterraforged.network.hydrology.HydrologyTelemetryPayloads.ArrivalReason;
import raccoonman.reterraforged.network.hydrology.HydrologyTelemetryPayloads.ArrivalState;
import raccoonman.reterraforged.network.hydrology.HydrologyTelemetryPayloads.ArrivalStatusV2;
import raccoonman.reterraforged.server.ExplorationHooks;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.LazyFluvialOverlay;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.LazyFluvialOverlay.ArrivalProgress;

/** Coordinates explicit moves on the server thread. Terrain preparation talks only to its overlay and retained pages. */
public final class WorldArrivals implements AutoCloseable {
	private static final long TTL_NANOS = TimeUnit.MINUTES.toNanos(15);
	private static final long PROGRESS_INTERVAL_NANOS = TimeUnit.SECONDS.toNanos(1);
	private static final AtomicLong IDS = new AtomicLong();

	private record Target(ServerLevel level, Vec3 position) { }

	private static final class Pending {
		final long id = IDS.incrementAndGet();
		final long started = System.nanoTime();
		final ServerPlayer player;
		final ServerLevel source;
		final Target target;
		final @Nullable PortalProcessor portal;
		long sequence;
		int lastPortalAttempt;
		boolean beforeNativeTransfer;
		ArrivalState state = ArrivalState.ACCEPTED;
		volatile ArrivalProgress progress = ArrivalProgress.UNKNOWN;
		ArrivalProgress sentProgress = ArrivalProgress.UNKNOWN;
		long lastSent;

		Pending(ServerPlayer player, Target target, @Nullable PortalProcessor portal) {
			this.player = player;
			this.source = player.serverLevel();
			this.target = target;
			this.portal = portal;
		}
	}

	private final MinecraftServer server;
	private final LazyFluvialOverlay overlay;
	private final Predicate<ServerLevel> bound;
	private final ArrivalReadiness<UUID, Target> readiness = new ArrivalReadiness<>();
	private final Map<UUID, Pending> pending = new LinkedHashMap<>();

	public WorldArrivals(MinecraftServer server, LazyFluvialOverlay overlay, Predicate<ServerLevel> bound) {
		this.server = server;
		this.overlay = overlay;
		this.bound = bound;
	}

	public int enqueue(ServerPlayer player, ServerLevel level, Vec3 position) {
		Target target = new Target(level, position);
		if (!this.validTarget(target)) {
			player.sendSystemMessage(Component.translatableWithFallback("reterraforged.server.hydrology.travel.unavailable",
				"Hydrology travel: the destination is unavailable."));
			return 0;
		}
		UUID id = player.getUUID();
		Pending previous = this.pending.get(id);
		if (previous != null && previous.portal == null && previous.player == player && previous.target.equals(target)) return 1;
		Pending request = new Pending(player, target, null);
		if (!this.admit(request, previous, 16)) {
			player.sendSystemMessage(Component.translatableWithFallback("reterraforged.server.hydrology.travel.queueFull",
				"Hydrology travel: the queue is full. Try again later."));
			return 0;
		}
		player.sendSystemMessage(Component.translatableWithFallback("reterraforged.server.hydrology.travel.queued",
			"Hydrology travel queued. You can keep playing while the destination is prepared."));
		return 1;
	}

	private boolean admit(Pending request, @Nullable Pending previous, int margin) {
		UUID id = request.player.getUUID();
		Target target = request.target;
		BlockPos block = BlockPos.containing(target.position);
		int minX = (block.getX() & ~15) - margin, minZ = (block.getZ() & ~15) - margin;
		int width = 16 + 2 * margin;
		if (previous != null && previous.target.equals(target)) this.readiness.cancel(id);
		if (!this.readiness.admit(id, target, TTL_NANOS, () -> this.overlay.prepareArrival(minX, minZ, minX + width - 1, minZ + width - 1,
				progress -> request.progress = progress))) {
			return false;
		}
		if (previous != null) {
			this.pending.remove(id, previous);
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
		if (portal.isSamePortal((Portal) Blocks.NETHER_PORTAL)) {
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
		if (!this.validTarget(target)) return true;
		UUID id = player.getUUID();
		Pending request = this.pending.get(id);
		if (request == null || request.player != player || request.source != from || request.portal != portal
			|| request.target.level != level || !sameAnchorChunk(request.target.position, target.position)) {
			Pending next = new Pending(player, target, portal);
			next.lastPortalAttempt = this.server.getTickCount();
			if (!this.admit(next, request, margin)) return true;
			request = next;
		}
		request.lastPortalAttempt = this.server.getTickCount();
		var snapshot = this.readiness.snapshot(id);
		if (snapshot == null || snapshot.state() == ArrivalReadiness.State.CANCELLED || snapshot.state() == ArrivalReadiness.State.FAILED) {
			this.cancel(request, ArrivalReason.DESTINATION_UNAVAILABLE);
			return true;
		}
		if (snapshot.state() == ArrivalReadiness.State.READY) {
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
		this.cancel(request, ArrivalReason.PLAYER_CANCELLED);
		return 1;
	}

	public void tick() {
		this.readiness.tick();
		for (Pending request : List.copyOf(this.pending.values())) {
			ServerPlayer player = request.player;
			var id = player.getUUID();
			if (request.portal != null && request.beforeNativeTransfer) {
				this.pending.remove(id, request);
				this.readiness.cancel(id);
				if (player.serverLevel() == request.target.level) this.send(request, ArrivalState.TRANSFERRED, ArrivalReason.NONE);
				else this.send(request, ArrivalState.CANCELLED, ArrivalReason.TRANSFER_REJECTED);
				continue;
			}
			if (!this.stillHere(request) || !this.validTarget(request.target)
				|| request.portal != null && this.server.getTickCount() - request.lastPortalAttempt > 1) {
				this.cancel(request, ArrivalReason.DESTINATION_UNAVAILABLE);
				continue;
			}
			if (request.portal == null && System.nanoTime() - request.started >= TTL_NANOS) {
				this.cancel(request, ArrivalReason.TIMEOUT);
				continue;
			}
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
					if (request.portal == null) this.transfer(request);
					else this.update(request, ArrivalState.READY, ArrivalReason.NONE);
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

	private boolean stillHere(Pending request) {
		ServerPlayer player = request.player;
		return this.server.getPlayerList().getPlayer(player.getUUID()) == player && player.isAlive()
			&& player.serverLevel() == request.source && (request.portal != null || HydrologyPermissions.canControl(player.createCommandSourceStack()));
	}

	private boolean validTarget(Target target) {
		return this.server.getLevel(target.level.dimension()) == target.level && this.bound.test(target.level)
			&& validPosition(target.level, target.position);
	}

	/** Vanilla coordinate scale, ordinarily eight when returning from the Nether. */
	public static BlockPos projectedNetherExit(ServerLevel from, ServerLevel to, Vec3 point) {
		double scale = DimensionType.getTeleportationScale(from.dimensionType(), to.dimensionType());
		return to.getWorldBorder().clampToBounds(point.x() * scale, point.y(), point.z() * scale);
	}

	static boolean validPosition(ServerLevel level, Vec3 point) {
		if (!Double.isFinite(point.x()) || !Double.isFinite(point.y()) || !Double.isFinite(point.z())) return false;
		BlockPos block = BlockPos.containing(point);
		return Level.isInSpawnableBounds(block) && level.getWorldBorder().isWithinBounds(block);
	}

	private void transfer(Pending request) {
		this.update(request, ArrivalState.READY, ArrivalReason.NONE);
		try {
			if (!this.readiness.tryTransfer(request.player.getUUID(), request.target, () -> move(request.player, request.target))) return;
			this.pending.remove(request.player.getUUID(), request);
			this.send(request, ArrivalState.TRANSFERRED, ArrivalReason.NONE);
			request.player.sendSystemMessage(Component.translatableWithFallback("reterraforged.server.hydrology.travel.complete",
				"Hydrology travel complete."));
		} catch (RuntimeException refused) {
			this.pending.remove(request.player.getUUID(), request);
			this.send(request, ArrivalState.FAILED, ArrivalReason.TRANSFER_REJECTED);
			request.player.sendSystemMessage(Component.translatableWithFallback("reterraforged.server.hydrology.travel.rejected",
				"Hydrology travel: the server rejected the prepared transfer."));
		}
	}

	private static void move(ServerPlayer player, Target target) {
		var point = target.position;
		if (!player.teleportTo(target.level, point.x(), point.y(), point.z(), Set.of(), player.getYRot(), player.getXRot())
			|| player.serverLevel() != target.level || player.position().distanceToSqr(point) > 0.01) {
			throw new IllegalStateException("Hydrology travel did not arrive at the prepared target");
		}
	}

	private void cancel(Pending request, ArrivalReason reason) {
		UUID id = request.player.getUUID();
		if (!this.pending.remove(id, request)) return;
		this.readiness.cancel(id);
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
		if (this.server.getPlayerList().getPlayer(player.getUUID()) != player) return;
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
