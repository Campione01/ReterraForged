package raccoonman.reterraforged.world.worldgen.hydrology.edge;

import java.util.LinkedHashSet;
import java.util.concurrent.atomic.AtomicLong;

import org.jetbrains.annotations.Nullable;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.phys.Vec3;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.RiverWaits;
import raccoonman.reterraforged.world.worldgen.hydrology.edge.EdgePackets.Boundary;
import raccoonman.reterraforged.world.worldgen.hydrology.edge.EdgePackets.Kind;
import raccoonman.reterraforged.world.worldgen.hydrology.edge.EdgePackets.Proposal;

/** Server-thread state for one connection, retained only while a step is held. */
public final class ServerEdge {
	public interface Owner {
		ServerPlayer reterraforged$driver();
		@Nullable Boundary reterraforged$notice();
		void reterraforged$notice(@Nullable Boundary boundary);
		@Nullable ServerEdge reterraforged$edge();
		void reterraforged$edge(@Nullable ServerEdge edge);
		void reterraforged$correctEdge();
	}

	private static final TicketType<Integer> TICKET = TicketType.create("reterraforged_river_edge", Integer::compare);
	private static final AtomicLong SEQUENCE = new AtomicLong();
	private final ServerLevel level;
	private final Entity root;
	private final EdgeHold hold;
	private final Vec3 velocity;
	private final float fall;

	private ServerEdge(ServerPlayer player, Entity root) {
		this.level = player.serverLevel();
		this.root = root;
		this.velocity = root.getDeltaMovement();
		this.fall = root.fallDistance;
		int id = player.getId();
		boolean ticket = canLoad(player);
		this.hold = new EdgeHold(pos -> this.level.getChunkSource().addRegionTicket(TICKET, pos, 0, id),
			pos -> this.level.getChunkSource().removeRegionTicket(TICKET, pos, 0, id),
			ticket ? this::pending : null);
	}

	private boolean pending(ChunkPos pos) {
		if (RiverWaits.pendingFull(this.level, pos)) return true;
		if (RiverWaits.check(this.level, pos.x, pos.z) != RiverWaits.Answer.READY) this.hold.lost();
		return false;
	}

	private static boolean controls(ServerPlayer player, Entity root) {
		return player.isAlive() && !player.isRemoved() && !player.hasDisconnected() && !player.isChangingDimension()
			&& player.getCamera() == player && !player.isSleeping()
			&& (player == root ? !player.isPassenger() : DrivenVehicle.controlled(root, player));
	}

	private static boolean rivers(ServerLevel level, ChunkPos pos) {
		return RiverWaits.check(level, pos.x, pos.z) == RiverWaits.Answer.RIVERS;
	}

	private static boolean needs(@Nullable ServerEdge edge, ServerLevel level, ChunkPos pos) {
		return edge == null ? rivers(level, pos) : edge.hold.needs(pos, p -> rivers(level, p));
	}

	private static boolean canLoad(ServerPlayer player) {
		return !player.isSpectator() || player.serverLevel().getGameRules().getBoolean(GameRules.RULE_SPECTATORSGENERATECHUNKS);
	}

	private boolean poll(Owner owner) {
		return this.hold.poll(canLoad(owner.reterraforged$driver()), pos -> {
			var answer = RiverWaits.check(this.level, pos.x, pos.z);
			if (answer == RiverWaits.Answer.OTHER) this.hold.lost();
			return answer == RiverWaits.Answer.RIVERS;
		}, pos -> tell(owner, this.root, pos, Kind.HOLD));
	}

	private static final class Hits extends LinkedHashSet<ChunkPos> {
		private static final long serialVersionUID = 1L;
		private String landmass;

		boolean needed(@Nullable ServerEdge edge, ServerLevel level, ChunkPos pos) {
			if (edge != null || !isEmpty()) return needs(edge, level, pos);
			var proof = RiverWaits.proof(level, pos.x, pos.z);
			this.landmass = proof.landmass();
			return proof.answer() == RiverWaits.Answer.RIVERS;
		}
	}

	private static Hits entered(@Nullable ServerEdge edge, ServerLevel level, Entity root, double x, double z, float yaw) {
		var hits = new Hits();
		DrivenVehicle.collect(root, x, z, yaw, pos -> hits.needed(edge, level, pos), hits);
		return hits;
	}

	private static void tell(Owner owner, Entity root, ChunkPos pos, Kind kind) {
		var player = owner.reterraforged$driver();
		var old = owner.reterraforged$notice();
		if (old != null && old.kind() == kind && old.chunk().equals(pos) && old.matches(root.level().dimension().location(), root.getId())) return;
		if (!EdgePackets.supported(player)) return;
		var next = new Boundary(root.level().dimension().location(), root.getId(), SEQUENCE.incrementAndGet(), pos, kind);
		owner.reterraforged$notice(next);
		EdgePackets.send(player, next);
	}

	private static void clear(Owner owner) {
		var old = owner.reterraforged$notice();
		if (old == null) return;
		owner.reterraforged$notice(null);
		var player = owner.reterraforged$driver();
		if (!player.hasDisconnected() && player.connection.isAcceptingMessages() && EdgePackets.supported(player)) {
			EdgePackets.send(player, new Boundary(old.dimension(), old.root(), SEQUENCE.incrementAndGet(), old.chunk(), Kind.CLEAR));
		}
	}

	private static void ahead(Owner owner, ServerPlayer player, Entity root, double dx, double dz) {
		if (!RiverWaits.active() || !EdgePackets.supported(player)) return;
		// Include the current step and one more tick for packet delivery at the ends of a round trip.
		double ticks = 2 + Math.ceil(player.connection.latency() / 50.0);
		var next = entered(null, player.serverLevel(), root, dx * ticks, dz * ticks, root.getYRot());
		if (next.isEmpty()) clear(owner);
		else tell(owner, root, next.iterator().next(), Kind.AHEAD);
	}

	public static void propose(ServerPlayer player, Proposal reply) {
		if (!(player.connection instanceof Owner owner)) return;
		var offer = owner.reterraforged$notice();
		if (offer == null || !offer.accepts(reply)) return;
		var root = player.getRootVehicle();
		var hits = new Hits();
		if (!controls(player, root) || !offer.matches(player.level().dimension().location(), root.getId())
				|| !hits.needed(owner.reterraforged$edge(), player.serverLevel(), offer.chunk())) {
			clear(owner);
			return;
		}
		hits.add(offer.chunk());
		hold(owner, player, root, hits);
	}

	public static boolean self(ServerPlayer player, Vec3 delta) {
		if (player.isPassenger() || !(player.connection instanceof Owner owner)) return false;
		return stop(owner, player, player, delta.x, delta.z, player.getYRot(), false);
	}

	public static boolean packet(Owner owner, ServerPlayer player, double x, double z, float yaw, float pitch) {
		if (!stop(owner, player, player, x - player.getX(), z - player.getZ(), player.getYRot(), true)) return false;
		player.setYRot(yaw);
		player.setXRot(pitch);
		var edge = owner.reterraforged$edge();
		if ((x != player.getX() || z != player.getZ()) && edge.hold.correct()) owner.reterraforged$correctEdge();
		return true;
	}

	/** Called only after vanilla has verified the driver, controlled root and speed. */
	public static boolean vehicle(Owner owner, double x, double z, float yaw) {
		var player = owner.reterraforged$driver();
		var root = player.getRootVehicle();
		if (!DrivenVehicle.controlled(root, player)) return false;
		double dx = x - root.getX(), dz = z - root.getZ();
		if (!stop(owner, player, root, dx, dz, yaw, true)) return false;
		if ((dx != 0 || dz != 0 || yaw != root.getYRot()) && owner.reterraforged$edge().hold.correct()) {
			DrivenVehicle.settle(root);
			owner.reterraforged$correctEdge();
		}
		return true;
	}

	public static boolean vehicleTravel(ServerPlayer driver, Entity root, Vec3 delta) {
		return driver.connection instanceof Owner owner && DrivenVehicle.controlled(root, driver)
			&& stop(owner, driver, root, delta.x, delta.z, root.getYRot(), false);
	}

	public boolean mounted() { return !(this.root instanceof ServerPlayer); }

	private static boolean stop(Owner owner, ServerPlayer player, Entity root, double dx, double dz, float yaw, boolean packet) {
		ServerEdge edge = owner.reterraforged$edge();
		if (edge == null && !RiverWaits.active()) return false;
		if (edge != null && (edge.root != root || edge.level != player.serverLevel())) {
			release(owner, edge.level != player.serverLevel() ? HoldLog.End.TELEPORT : HoldLog.End.DISMOUNT);
			edge = null;
		}
		if (!controls(player, root)) {
			release(owner);
			return false;
		}
		if (edge != null && !edge.poll(owner)) {
			release(owner);
			edge = null;
		}
		if (dx == 0 && dz == 0 && yaw == root.getYRot()) return edge != null;
		var hits = entered(edge, player.serverLevel(), root, dx, dz, yaw);
		if (edge != null && (dx != 0 || dz != 0)) edge.hold.keepPressed(root.getBoundingBox(), dx, dz, hits);
		if (hits.isEmpty()) {
			if (edge != null && dx == 0 && dz == 0 && root != player) {
				root.setYRot(yaw);
				DrivenVehicle.settle(root);
				return true;
			}
			// The server's speculative self travel is reset by the connection. Only accepted input retreats.
			if (packet) {
				if (edge != null) release(owner, HoldLog.End.RETREAT);
				ahead(owner, player, root, dx, dz);
			}
			return !packet && edge != null;
		}
		hold(owner, player, root, hits);
		return true;
	}

	private static void hold(Owner owner, ServerPlayer player, Entity root, Hits hits) {
		var edge = owner.reterraforged$edge();
		if (edge == null) {
			edge = new ServerEdge(player, root);
			edge.hold.begin(HoldLog.begin(player, root, hits.getFirst(), hits.landmass));
			owner.reterraforged$edge(edge);
		}
		try {
			edge.hold.replace(hits);
			tell(owner, root, hits.iterator().next(), Kind.HOLD);
			root.horizontalCollision = false;
		} catch (RuntimeException | Error failure) {
			release(owner);
			throw failure;
		}
	}

	public static void tick(Owner owner, ServerPlayer player) {
		var edge = owner.reterraforged$edge();
		if (edge == null) {
			var offer = owner.reterraforged$notice();
			if (offer != null && (!offer.matches(player.level().dimension().location(), player.getRootVehicle().getId())
					|| !controls(player, player.getRootVehicle()) || !rivers(player.serverLevel(), offer.chunk()))) clear(owner);
			return;
		}
		if (edge.level != player.serverLevel()) teleported(owner);
		else if (!controls(player, edge.root) || !edge.poll(owner)) release(owner);
	}

	public void restore() {
		this.root.setDeltaMovement(this.velocity);
		this.root.fallDistance = this.fall;
	}

	public static void leave(ServerPlayer player) {
		if (player.connection instanceof Owner owner) release(owner);
	}

	public static void release(Owner owner) {
		release(owner, HoldLog.End.LOST);
	}

	public static void dismounted(Owner owner) { release(owner, HoldLog.End.DISMOUNT); }

	public static void teleported(Owner owner) { release(owner, HoldLog.End.TELEPORT); }

	private static void release(Owner owner, HoldLog.End reason) {
		var edge = owner.reterraforged$edge();
		if (edge != null) {
			owner.reterraforged$edge(null);
			edge.hold.end(reason);
			edge.hold.close();
		}
		clear(owner);
	}
}
