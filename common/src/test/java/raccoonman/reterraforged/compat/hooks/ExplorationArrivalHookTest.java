package raccoonman.reterraforged.compat.hooks;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;

import com.google.gson.JsonParser;

class ExplorationArrivalHookTest {
	private static final String SERVER_PLAYER = "net/minecraft/server/level/ServerPlayer";
	private static final String END_PORTAL = "net/minecraft/world/level/block/EndPortalBlock";
	private static final String TRANSITION = "net/minecraft/world/level/portal/DimensionTransition";
	private static final String SERVER_LEVEL = "Lnet/minecraft/server/level/ServerLevel;";
	private static final String HOOKS = "raccoonman/reterraforged/server/ExplorationHooks";
	private static final String PACKET = "Lnet/minecraft/server/network/ServerGamePacketListenerImpl;teleport";

	@Test
	void settledTeleportsAndEndPlatformHaveOptionalHooksAtTheirActualDestinationCalls() throws Exception {
		ClassNode player = read(SERVER_PLAYER);
		ClassNode teleport = read("raccoonman/reterraforged/mixin/MixinServerPlayerTeleport");
		assertHook(player, teleport, "reterraforged$exploreTeleport",
			"teleportTo(" + SERVER_LEVEL + "DDDLjava/util/Set;FF)Z", PACKET + "(DDDFFLjava/util/Set;)V");
		assertHook(player, teleport, "reterraforged$exploreTeleportToLevel",
			"teleportTo(" + SERVER_LEVEL + "DDDFF)V", PACKET + "(DDDFF)V");
		String transfer = "changeDimension(L" + TRANSITION + ";)Lnet/minecraft/world/entity/Entity;";
		assertHook(player, teleport, "reterraforged$exploreTransfer", transfer,
			"L" + SERVER_PLAYER + ";serverLevel()" + SERVER_LEVEL);
		var transferCalls = calls(method(player, transfer)).stream().map(call -> call.name).toList();
		int transferStart = transferCalls.indexOf("serverLevel");
		assertTrue(transferCalls.indexOf("isRemoved") >= 0 && transferCalls.indexOf("isRemoved") < transferStart);
		if (transferCalls.contains("onTravelToDimension")) assertTrue(transferCalls.indexOf("onTravelToDimension") < transferStart);
		assertTrue(transferCalls.indexOf("teleport") > transferStart);

		ClassNode portal = read(END_PORTAL);
		ClassNode endEntry = read("raccoonman/reterraforged/mixin/MixinEndPortalBlock");
		String transition = "getPortalDestination(" + SERVER_LEVEL + "Lnet/minecraft/world/entity/Entity;Lnet/minecraft/core/BlockPos;)L" + TRANSITION + ";";
		assertHook(portal, endEntry, "reterraforged$exploreEndEntry", transition,
			"Lnet/minecraft/world/level/levelgen/feature/EndPlatformFeature;createEndPlatform("
				+ "Lnet/minecraft/world/level/ServerLevelAccessor;Lnet/minecraft/core/BlockPos;Z)V");
		var entryCalls = calls(methodNamed(endEntry, "reterraforged$exploreEndEntry")).stream().map(call -> call.name).toList();
		assertTrue(entryCalls.indexOf("teleport") >= 0 && entryCalls.indexOf("teleport") < entryCalls.indexOf("call"));
		assertTrue(calls(method(portal, transition)).stream().anyMatch(call -> call.name.equals("findRespawnPositionAndUseSpawnBlock")),
			"returning from the End must carry the resolved respawn transition");

		try (InputStream input = getClass().getResourceAsStream("/reterraforged-common.mixins.json")) {
			assertNotNull(input);
			var specs = JsonParser.parseReader(new InputStreamReader(input, StandardCharsets.UTF_8)).getAsJsonObject();
			var mixins = specs.getAsJsonArray("mixins").asList().stream().map(entry -> entry.getAsString()).toList();
			assertTrue(mixins.containsAll(List.of("MixinServerPlayerTeleport", "MixinEndPortalBlock")));
		}
	}

	@Test
	void transferHintUsesTheResolvedLevelAndBothCoordinates() throws Exception {
		MethodNode transfer = method(read(HOOKS), "teleport(Lnet/minecraft/world/entity/Entity;L" + TRANSITION + ";)V");
		assertEquals(List.of("pos", "newLevel"), calls(transfer).stream().filter(call -> call.owner.equals(TRANSITION)).map(call -> call.name).toList(),
			"the hint must take the destination level from the transition");
		assertEquals(List.of("x", "z"), calls(transfer).stream().filter(call -> call.owner.equals("net/minecraft/world/phys/Vec3")).map(call -> call.name).toList());
		assertTrue(calls(transfer).stream().anyMatch(call -> call.owner.equals(HOOKS) && call.name.equals("teleport")
			&& call.desc.equals("(Lnet/minecraft/world/entity/Entity;" + SERVER_LEVEL + "DD)V")));
		assertFalse(calls(transfer).stream().anyMatch(call -> call.name.equals("serverLevel")));
	}

	private static void assertHook(ClassNode owner, ClassNode mixin, String hook, String target, String invoke) {
		MethodNode handler = methodNamed(mixin, hook);
		AnnotationNode injection = Stream.concat(annotations(handler.visibleAnnotations), annotations(handler.invisibleAnnotations))
			.filter(annotation -> annotation.desc.endsWith("/Inject;") || annotation.desc.endsWith("/WrapOperation;")).findFirst().orElseThrow();
		assertEquals(0, value(injection, "require"));
		Object method = value(injection, "method");
		assertTrue(method instanceof List<?> methods && (methods.equals(List.of(target)) || methods.equals(List.of(method(owner, target).name))));
		Object points = value(injection, "at");
		AnnotationNode point = points instanceof List<?> array ? (AnnotationNode) array.getFirst() : (AnnotationNode) points;
		assertEquals("INVOKE", value(point, "value"));
		assertEquals(invoke, value(point, "target"));
		assertEquals(1L, calls(method(owner, target)).stream().filter(call -> ("L" + call.owner + ";" + call.name + call.desc).equals(invoke)).count());
	}

	private static ClassNode read(String name) throws Exception {
		try (InputStream input = ExplorationArrivalHookTest.class.getResourceAsStream("/" + name + ".class")) {
			assertNotNull(input, name);
			var node = new ClassNode();
			new ClassReader(input).accept(node, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
			return node;
		}
	}

	private static MethodNode method(ClassNode node, String signature) {
		return node.methods.stream().filter(method -> (method.name + method.desc).equals(signature)).findFirst().orElseThrow();
	}

	private static MethodNode methodNamed(ClassNode node, String name) {
		return node.methods.stream().filter(method -> method.name.equals(name)).findFirst().orElseThrow();
	}

	private static List<MethodInsnNode> calls(MethodNode method) {
		return Arrays.stream(method.instructions.toArray()).filter(MethodInsnNode.class::isInstance).map(MethodInsnNode.class::cast).toList();
	}

	private static Stream<AnnotationNode> annotations(List<AnnotationNode> all) {
		return all == null ? Stream.empty() : all.stream();
	}

	private static Object value(AnnotationNode node, String key) {
		int index = node.values.indexOf(key);
		return index < 0 ? null : node.values.get(index + 1);
	}
}
