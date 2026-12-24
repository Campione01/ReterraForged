package raccoonman.reterraforged.compat.hooks;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;

// A server that stops while a chunk waits for memory relies on the order inside stopServer and on the one way a chunk reaches the disk.
class ServerStopHookShapeTest {
	private static final String SAVE = "save(Lnet/minecraft/world/level/chunk/ChunkAccess;)Z";

	@Test
	void theOnlyWaitOfStopServerIsThatOfItsLoopBeforeTheLevelsAreSaved() throws Exception {
		var stop = calls(method(read("net/minecraft/server/MinecraftServer"), "stopServer")).map(call -> call.name).toList();
		int pass = stop.indexOf("waitUntilNextTick");
		assertTrue(pass > stop.indexOf("removeTicketsOnClosing") && pass < stop.indexOf("saveAllChunks"), stop.toString());
		assertEquals(pass, stop.lastIndexOf("waitUntilNextTick"));

		var hook = method(read("raccoonman/reterraforged/mixin/MixinMinecraftServer"), "reterraforged$passStopLoop");
		assertEquals(List.of("serverStopPass"), calls(hook).map(call -> call.name).toList());
		var inject = inject(hook);
		assertEquals(List.of("stopServer"), inject.get("method"));
		assertEquals("Lnet/minecraft/server/MinecraftServer;waitUntilNextTick()V", at(inject).get("target"));
		assertEquals(0, inject.get("require"), "another mod's stopServer must not keep the game from starting");
	}

	@Test
	void noChunkReachesTheDiskPastTheHookInSave() throws Exception {
		var writers = read("net/minecraft/server/level/ChunkMap").methods.stream()
			.filter(method -> calls(method).anyMatch(call -> call.owner.endsWith("/ChunkSerializer") && call.name.equals("write")))
			.map(method -> method.name + method.desc).toList();
		assertEquals(List.of(SAVE), writers);

		var inject = inject(method(read("raccoonman/reterraforged/mixin/MixinChunkMap"), "reterraforged$leaveChunkOut"));
		assertEquals(List.of(SAVE), inject.get("method"));
		assertEquals("HEAD", at(inject).get("value"));
		assertEquals(true, inject.get("cancellable"));
		assertFalse(inject.containsKey("require"), "without it a chunk made without its landmass would be stored for good");
	}

	private static Stream<MethodInsnNode> calls(MethodNode method) {
		return Arrays.stream(method.instructions.toArray()).filter(MethodInsnNode.class::isInstance).map(MethodInsnNode.class::cast);
	}

	private static MethodNode method(ClassNode owner, String name) {
		return owner.methods.stream().filter(method -> method.name.equals(name)).findFirst().orElseThrow();
	}

	private static Map<String, Object> inject(MethodNode hook) {
		return values(hook.visibleAnnotations.stream().filter(annotation -> annotation.desc.endsWith("/Inject;")).findFirst().orElseThrow());
	}

	private static Map<String, Object> at(Map<String, Object> inject) {
		return values((AnnotationNode) ((List<?>) inject.get("at")).getFirst());
	}

	private static Map<String, Object> values(AnnotationNode annotation) {
		var values = new HashMap<String, Object>();
		for (int i = 0; i < annotation.values.size(); i += 2) values.put((String) annotation.values.get(i), annotation.values.get(i + 1));
		return values;
	}

	private static ClassNode read(String name) throws Exception {
		try (var bytes = ServerStopHookShapeTest.class.getResourceAsStream("/" + name + ".class")) {
			assertNotNull(bytes, name);
			var node = new ClassNode();
			new ClassReader(bytes).accept(node, 0);
			return node;
		}
	}
}
