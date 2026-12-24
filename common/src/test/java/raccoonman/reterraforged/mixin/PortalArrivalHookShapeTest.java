package raccoonman.reterraforged.mixin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static raccoonman.reterraforged.mixin.FluvialBindingHookShapeTest.annotations;
import static raccoonman.reterraforged.mixin.FluvialBindingHookShapeTest.calls;
import static raccoonman.reterraforged.mixin.FluvialBindingHookShapeTest.method;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;

import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;

import com.google.gson.JsonParser;

class PortalArrivalHookShapeTest {
	@Test
	void optionalPortalHoldRunsBeforeVanillaCooldownAndDestinationResolution() throws Exception {
		var mixin = FluvialBindingHookShapeTest.read("MixinPortalProcessor");
		var hook = method(mixin, "reterraforged$holdColdArrival", "(Z");
		String injection = annotations(hook);
		assertTrue(injection.contains("ModifyReturnValue") && injection.contains("require 0") && injection.contains("RETURN"), injection);

		var portal = read("net/minecraft/world/entity/PortalProcessor");
		var target = method(portal, "processPortalTeleportation", "(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/entity/Entity;Z)Z");
		assertTrue(injection.contains(target.name + target.desc));
		assertEquals(1L, calls(hook).stream().filter(call -> call.owner.equals("raccoonman/reterraforged/server/ExplorationHooks")
			&& call.name.equals("portalArrival")).count());

		var entity = read("net/minecraft/world/entity/Entity");
		var names = calls(method(entity, "handlePortal", "()V")).stream().map(call -> call.name).toList();
		int decision = names.indexOf("processPortalTeleportation");
		assertTrue(decision >= 0 && decision < names.indexOf("setPortalCooldown"));
		assertTrue(names.indexOf("setPortalCooldown") < names.indexOf("getPortalDestination"));
		assertTrue(names.indexOf("getPortalDestination") < names.indexOf("changeDimension"));

		try (var resource = getClass().getResourceAsStream("/reterraforged-common.mixins.json")) {
			assertNotNull(resource);
			var choices = JsonParser.parseReader(new InputStreamReader(resource, StandardCharsets.UTF_8)).getAsJsonObject();
			assertTrue(choices.getAsJsonArray("mixins").asList().stream().anyMatch(name -> name.getAsString().equals("MixinPortalProcessor")));
		}
	}

	@Test
	void netherPortalWaitsForFullChunksBeforeReleasingVanilla() throws Exception {
		var arrivals = read("raccoonman/reterraforged/server/hydrology/WorldArrivals");
		var portal = method(arrivals, "portalReady", "(");
		int poll = calls(portal).stream().filter(call -> call.name.equals("readyForTransfer"))
			.mapToInt(portal.instructions::indexOf).findFirst().orElse(-1);
		int permit = -1;
		for (var instruction : portal.instructions) {
			if (instruction instanceof FieldInsnNode field && field.getOpcode() == Opcodes.PUTFIELD
				&& field.name.equals("beforeNativeTransfer")) {
				permit = portal.instructions.indexOf(field);
				break;
			}
		}
		assertTrue(poll >= 0 && poll < permit, "Poll the landing chunks before allowing native portal resolution");
		assertTrue(calls(method(arrivals, "tick", "(")).stream().anyMatch(call -> call.name.equals("releaseTicket")));
		assertTrue(calls(method(arrivals, "cancel", "(Lnet/minecraft/server/level/ServerPlayer;")).stream()
			.anyMatch(call -> call.name.equals("releaseTicket")));
	}

	@Test
	void queuedTravelDefersTheNativeMoveToTheReadyLeaseConsumer() throws Exception {
		var arrivals = read("raccoonman/reterraforged/server/hydrology/WorldArrivals");
		var enqueue = calls(method(arrivals, "enqueue", "(")).stream().map(call -> call.name).toList();
		assertTrue(enqueue.contains("admit") && !enqueue.contains("teleportTo"));
		var transfer = calls(method(arrivals, "transfer", "(")).stream().map(call -> call.name).toList();
		assertTrue(transfer.contains("tryTransfer"));
		var move = calls(method(arrivals, "move", "(")).stream().map(call -> call.name).toList();
		assertTrue(move.contains("teleportTo"));

		var commands = read("raccoonman/reterraforged/server/hydrology/HydrologyCommands");
		var command = calls(method(commands, "travel", "(")).stream().map(call -> call.name).toList();
		assertTrue(command.indexOf("queueTravel") >= 0 && command.indexOf("queueTravel") < command.indexOf("teleportTo"));
	}

	private static ClassNode read(String name) throws Exception {
		try (var bytes = PortalArrivalHookShapeTest.class.getResourceAsStream("/" + name + ".class")) {
			assertNotNull(bytes, name);
			var node = new ClassNode();
			new ClassReader(bytes).accept(node, 0);
			return node;
		}
	}
}
