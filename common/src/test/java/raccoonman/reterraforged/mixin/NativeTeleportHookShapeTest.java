package raccoonman.reterraforged.mixin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static raccoonman.reterraforged.mixin.FluvialBindingHookShapeTest.annotations;
import static raccoonman.reterraforged.mixin.FluvialBindingHookShapeTest.calls;
import static raccoonman.reterraforged.mixin.FluvialBindingHookShapeTest.method;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodNode;

class NativeTeleportHookShapeTest {
	@Test
	void vanillaCommandChecksTheAcceptedDestinationBeforeTheNativeMoveAndTail() throws Exception {
		var command = read("net/minecraft/server/commands/TeleportCommand");
		var vanilla = calls(method(command, "performTeleport", "(")).stream().map(call -> call.name).toList();
		assertTrue(vanilla.indexOf("isInSpawnableBounds") < vanilla.indexOf("teleportTo"));
		assertTrue(vanilla.indexOf("teleportTo") < vanilla.indexOf("perform"));
		assertTrue(vanilla.indexOf("perform") < vanilla.indexOf("setOnGround"));

		var mixin = FluvialBindingHookShapeTest.read("MixinTeleportCommand");
		var hook = method(mixin, "reterraforged$holdCommandTeleport", "(");
		assertTrue(annotations(hook).contains("require 0") && annotations(hook).contains("performTeleport"), annotations(hook));
		var calls = names(hook);
		assertTrue(calls.contains("holdTeleport"), "the cold command must be intercepted before native movement");
		assertTrue(calls.indexOf("holdTeleport") < calls.indexOf("call"));
		var replay = names(method(mixin, "reterraforged$finishTeleport", "("));
		assertTrue(replay.indexOf("call") < replay.indexOf("perform"));
		assertTrue(replay.indexOf("perform") < replay.indexOf("setOnGround"));
	}

	@Test
	void optionalPlayerAndConnectionHooksDeferBeforeTheNativeSideEffects() throws Exception {
		var player = FluvialBindingHookShapeTest.read("MixinServerPlayerTeleport");
		assertEarly(method(player, "reterraforged$holdTeleport", "("), "setReturnValue");
		assertEarly(method(player, "reterraforged$holdLevelTeleport", "("), "cancel");
		assertEarly(method(player, "reterraforged$holdDimensionTransfer", "("), "setReturnValue");
		var connection = FluvialBindingHookShapeTest.read("MixinPlayerConnectionTeleport");
		var lowLevel = method(connection, "reterraforged$holdConnectionTeleport", "(");
		assertEarly(lowLevel, "cancel");
		var correction = method(connection, "reterraforged$correctPosition", "(");
		var injection = annotations(correction);
		assertTrue(injection.contains("require 0") && injection.contains("handleMovePlayer")
			&& injection.contains("updateAwaitingTeleport"), injection);
		assertTrue(names(correction).contains("call"));
	}

	@Test
	void tickRequestsChunksThroughPublicReadinessAndTransfersOnlyWithALease() throws Exception {
		var arrivals = read("raccoonman/reterraforged/server/hydrology/WorldArrivals");
		assertEquals(1L, names(method(arrivals, "readyForTransfer", "(")).stream().filter("addRegionTicket"::equals).count());
		var poll = names(method(arrivals, "chunksReady", "("));
		assertTrue(poll.contains("getChunkNow"));
		assertFalse(poll.contains("getChunk") || poll.contains("getChunkFuture") || poll.contains("join"));
		var tick = names(method(arrivals, "tick", "("));
		assertTrue(tick.indexOf("readyForTransfer") >= 0 && tick.indexOf("readyForTransfer") < tick.indexOf("transfer"));
		assertTrue(names(method(arrivals, "transfer", "(")).contains("tryTransfer"));
		assertTrue(names(method(arrivals, "cancel", "(Lraccoonman/")).contains("releaseTicket"));
	}

	private static void assertEarly(MethodNode hook, String cancel) {
		var injection = annotations(hook);
		assertTrue(injection.contains("require 0") && injection.contains("HEAD"), injection);
		var calls = names(hook);
		assertTrue(calls.indexOf("holdTeleport") >= 0 && calls.indexOf("holdTeleport") < calls.indexOf(cancel));
	}

	private static List<String> names(MethodNode method) {
		return calls(method).stream().map(call -> call.name).toList();
	}

	private static ClassNode read(String name) throws Exception {
		try (var stream = NativeTeleportHookShapeTest.class.getResourceAsStream("/" + name + ".class")) {
			assertNotNull(stream, name);
			var cls = new ClassNode();
			new ClassReader(stream).accept(cls, 0);
			return cls;
		}
	}
}
