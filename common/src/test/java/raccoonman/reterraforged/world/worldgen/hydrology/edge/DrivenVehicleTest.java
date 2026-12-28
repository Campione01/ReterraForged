package raccoonman.reterraforged.world.worldgen.hydrology.edge;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import com.google.common.collect.ImmutableList;
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.animal.Pig;
import net.minecraft.world.entity.vehicle.Boat;
import net.minecraft.world.entity.vehicle.Minecart;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.hydrology.edge.EdgePackets.Boundary;
import raccoonman.reterraforged.world.worldgen.hydrology.edge.EdgePackets.Kind;
import raccoonman.reterraforged.world.worldgen.hydrology.edge.EdgePackets.Proposal;
import sun.misc.Unsafe;

class DrivenVehicleTest {
	@BeforeAll static void bootstrap() { TestContexts.bootstrapMinecraft(); }

	private static final class Mount extends Pig {
		Mount() { super(null, null); }
		@Override public LivingEntity getControllingPassenger() { return (LivingEntity) getFirstPassenger(); }
		@Override public boolean isAlive() { return true; }
	}

	private static final class Seat extends ServerPlayer implements ServerEdge.Owner {
		ServerEdge edge;
		int corrections;
		Seat() { super(null, null, null, null); }
		@Override public Vec3 getVehicleAttachmentPoint(Entity vehicle) { return Vec3.ZERO; }
		@Override public boolean isSpectator() { return false; }
		@Override public boolean isAlive() { return true; }
		@Override public boolean isSleeping() { return false; }
		@Override public ServerPlayer reterraforged$driver() { return this; }
		@Override public Boundary reterraforged$notice() { return null; }
		@Override public void reterraforged$notice(Boundary notice) {}
		@Override public ServerEdge reterraforged$edge() { return this.edge; }
		@Override public void reterraforged$edge(ServerEdge edge) { this.edge = edge; }
		@Override public void reterraforged$correctEdge() { this.corrections++; }
	}

	private static final class TwoSeats extends Boat {
		int positioned;
		TwoSeats() { super(null, 0, 0, 0); }
		@Override public Vec3 getPassengerRidingPosition(Entity rider) { return rider.position(); }
		@Override protected void positionRider(Entity rider, Entity.MoveFunction move) { this.positioned++; }
	}

	@Test void onlyTheCurrentDriverControlsABoatOrMount() throws Exception {
		var driver = shell(Seat.class);
		var rider = shell(Seat.class);
		for (Entity root : List.of(shell(TwoSeats.class), shell(Mount.class), shell(Minecart.class))) {
			set(Entity.class, root, "passengers", ImmutableList.of(driver, rider));
			set(Entity.class, driver, "vehicle", root);
			set(Entity.class, rider, "vehicle", root);
			boolean eligible = !(root instanceof Minecart);
			assertEquals(eligible, DrivenVehicle.controlled(root, driver));
			assertFalse(DrivenVehicle.controlled(root, rider));
			set(Entity.class, root, "passengers", ImmutableList.of(rider, driver));
			assertFalse(DrivenVehicle.controlled(root, driver));
			assertEquals(eligible, DrivenVehicle.controlled(root, rider));
			set(Entity.class, rider, "vehicle", null);
			assertFalse(DrivenVehicle.controlled(root, rider));
		}
	}

	@Test void theRearSeatCanReachTheNextChunkBeforeTheHull() throws Exception {
		var boat = shell(TwoSeats.class);
		var first = shell(Seat.class);
		var second = shell(Seat.class);
		place(boat, 14.1, 5, 0.7);
		place(first, 14.1, 5.2, 0.3);
		place(second, 14.7, 5, 0.25);
		set(Entity.class, boat, "passengers", ImmutableList.of(first, second));
		var hits = new HashSet<ChunkPos>();
		DrivenVehicle.collect(boat, 0.1, 0, 0, c -> false, hits);
		assertTrue(hits.isEmpty());
		EdgeSweep.collect(boat.getBoundingBox(), 0.1, 0, c -> true, hits);
		assertTrue(hits.isEmpty());
		DrivenVehicle.collect(boat, 0.1, 0, 0, c -> true, hits);
		assertEquals(java.util.Set.of(new ChunkPos(1, 0)), hits);
		DrivenVehicle.settle(boat);
		assertEquals(2, boat.positioned);
		assertEquals(List.of(first, second), boat.getPassengers());
		var rotated = DrivenVehicle.seat(boat.position(), 0, 0, new Vec3(0, 0, -0.6), 90);
		assertEquals(14.7, rotated.x, 1.0E-5);
	}

	@Test void proposalIsSentOnceAndReleaseRestoresMomentumWithoutReplayingTheStep() throws Exception {
		var root = shell(TwoSeats.class);
		place(root, 15.2, 3, 0.7);
		var level = shell(ServerLevel.class);
		set(Level.class, level, "dimension", Level.OVERWORLD);
		set(Entity.class, root, "level", level);
		var next = new ChunkPos(1, 0);
		var motion = new Vec3(0.5, -0.2, 0);
		root.setDeltaMovement(motion);
		root.fallDistance = 12;
		List<Proposal> out = new ArrayList<>();
		var edge = new ClientEdge();
		assertFalse(edge.stop(root, motion));
		edge.accept(root, new Boundary(Level.OVERWORLD.location(), root.getId(), 5, next, Kind.AHEAD), out::add);
		assertTrue(edge.stop(root, motion));
		edge.finish(root);
		assertEquals(Vec3.ZERO, root.getDeltaMovement());
		edge.accept(root, new Boundary(Level.OVERWORLD.location(), root.getId(), 6, next, Kind.HOLD), out::add);
		edge.accept(root, new Boundary(Level.OVERWORLD.location(), root.getId(), 4, next, Kind.CLEAR), out::add);
		assertTrue(edge.stop(root, new Vec3(0.01, 0, 0)));
		assertEquals(List.of(new Proposal(root.getId(), 5)), out);
		edge.accept(root, new Boundary(Level.OVERWORLD.location(), root.getId(), 7, next, Kind.CLEAR), out::add);
		assertEquals(motion, root.getDeltaMovement());
		assertEquals(12, root.fallDistance);
		assertEquals(15.2, root.getX());
		assertFalse(edge.stop(root, motion));
	}

	@Test void glidingPacketsDoNotReleaseAndReacquireTheSameEdge() throws Exception {
		var player = shell(Seat.class);
		place(player, -95826.47498700752, 3328.5, 0.3);
		var level = shell(ServerLevel.class);
		set(Level.class, level, "dimension", Level.OVERWORLD);
		set(Entity.class, player, "level", level);
		set(Entity.class, player, "chunkPosition", new ChunkPos(-5990, 208));
		var tickets = new HashSet<ChunkPos>();
		var hold = new EdgeHold(p -> assertTrue(tickets.add(p)), p -> assertTrue(tickets.remove(p)), tickets::contains);
		var diagonal = new ChunkPos(-5989, 207);
		var both = Set.of(diagonal, new ChunkPos(-5989, 208));
		hold.replace(both);
		var original = shell(ServerEdge.class);
		set(ServerEdge.class, original, "root", player);
		set(ServerEdge.class, original, "level", level);
		set(ServerEdge.class, original, "hold", hold);
		player.edge = original;
		var client = new ClientEdge();
		player.setDeltaMovement(new Vec3(1.65, -0.02, 0));
		client.accept(player, new Boundary(Level.OVERWORLD.location(), player.getId(), 1, diagonal, Kind.HOLD), p -> fail());
		for (int i = 0; i < 17; i++) {
			var delta = new Vec3(1.65 - i * 0.1025, -0.02 * (i + 1), 0);
			var packet = new ServerboundMovePlayerPacket.Pos(player.getX() + delta.x, player.getY() + delta.y, player.getZ(), false);
			assertTrue(client.stop(player, delta));
			client.finish(player);
			ServerEdge.tick(player, player);
			assertTrue(ServerEdge.packet(player, player, packet.getX(0), packet.getZ(0), -90, 0));
			assertSame(original, player.edge);
			assertEquals(both, tickets);
		}
		assertEquals(1, player.corrections);
		assertFalse(client.stop(player, new Vec3(-0.01, -0.04, 0)));
		assertFalse(ServerEdge.packet(player, player, player.getX() - 0.01, player.getZ(), 90, 0));
		assertNull(player.edge);
		assertTrue(tickets.isEmpty());
	}

	@ParameterizedTest
	@EnumSource(HoldLog.End.class)
	void oneLineAtTheEndOfTheWholeHold(HoldLog.End end) throws Exception {
		var player = shell(Seat.class);
		var level = shell(ServerLevel.class);
		place(player, 8, 8, 0.3);
		set(Entity.class, player, "level", level);
		var chunk = new ChunkPos(1, 0);
		var pending = new HashSet<>(Set.of(chunk));
		var hold = new EdgeHold(p -> {}, p -> {}, pending::contains);
		long[] clock = { 100 };
		var lines = new ArrayList<String>();
		hold.begin(new HoldLog("flying", chunk, "island", () -> clock[0], (severity, text) -> lines.add(severity + " " + text)));
		hold.replace(pending);
		player.edge = shell(ServerEdge.class);
		set(ServerEdge.class, player.edge, "root", player);
		set(ServerEdge.class, player.edge, "level", level);
		set(ServerEdge.class, player.edge, "hold", hold);
		ServerEdge.tick(player, player);
		assertTrue(lines.isEmpty());
		boolean slow = end == HoldLog.End.READY;
		clock[0] += slow ? 30_125_000_000L : 30_000_000_000L;
		switch (end) {
			case READY -> {
				pending.clear();
				ServerEdge.tick(player, player);
			}
			case RETREAT -> assertFalse(ServerEdge.packet(player, player, 7, 8, 0, 0));
			case DISMOUNT -> ServerEdge.dismounted(player);
			case TELEPORT -> ServerEdge.teleported(player);
			case LOST -> ServerEdge.release(player);
		}
		assertNull(player.edge);
		ServerEdge.release(player);
		assertEquals(List.of((slow ? "INFO" : "DEBUG") + " REALISTIC hold flying chunk=[1,0] landmass=island seconds="
			+ (slow ? "30.125" : "30.000") + " ended=" + end.text), lines);
	}

	@Test void turningAroundBeforeClearDropsOldHeadingAndKeepsAnUpwardImpulse() throws Exception {
		var root = shell(TwoSeats.class);
		place(root, 13, 3, 0.7);
		var level = shell(ServerLevel.class);
		set(Level.class, level, "dimension", Level.OVERWORLD);
		set(Entity.class, root, "level", level);
		var next = new ChunkPos(1, 0);
		var edge = new ClientEdge();
		root.setYRot(-90);
		root.setDeltaMovement(new Vec3(1.65, -0.2, 0));
		edge.accept(root, new Boundary(Level.OVERWORLD.location(), root.getId(), 1, next, Kind.HOLD), p -> fail());
		edge.finish(root);
		root.setYRot(90);
		root.setDeltaMovement(new Vec3(0, 0.42, 0));
		edge.finish(root);
		edge.accept(root, new Boundary(Level.OVERWORLD.location(), root.getId(), 2, next, Kind.CLEAR), p -> fail());
		assertEquals(new Vec3(0, 0.42, 0), root.getDeltaMovement());
	}

	private static void place(Entity entity, double x, double z, double half) throws Exception {
		set(Entity.class, entity, "passengers", ImmutableList.of());
		set(Entity.class, entity, "position", new Vec3(x, 50, z));
		set(Entity.class, entity, "chunkPosition", new ChunkPos(0, 0));
		entity.setBoundingBox(new AABB(x - half, 50, z - half, x + half, 51, z + half));
	}

	private static <T> T shell(Class<T> type) throws Exception {
		var access = Unsafe.class.getDeclaredField("theUnsafe");
		access.setAccessible(true);
		return type.cast(((Unsafe) access.get(null)).allocateInstance(type));
	}

	private static void set(Class<?> type, Object target, String name, Object value) throws Exception {
		var field = type.getDeclaredField(name);
		field.setAccessible(true);
		field.set(target, value);
	}
}
