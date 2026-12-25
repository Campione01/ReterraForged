package raccoonman.reterraforged.mixin;

import static org.junit.jupiter.api.Assertions.assertEquals;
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

// The frame report samples every client frame: the hook sits at the start of Minecraft.runTick, the one method a frame runs once.
class FrameTimingHookShapeTest {

	@Test
	void everyClientFrameReachesTheFrameReport() throws Exception {
		ClassNode minecraft = read("net/minecraft/client/Minecraft");
		assertTrue(minecraft.methods.stream().anyMatch(method -> (method.name + method.desc).equals("runTick(Z)V")), "the frame loop's method");
		ClassNode mixin = read("raccoonman/reterraforged/mixin/MixinMinecraftFrameTiming");
		MethodNode handler = mixin.methods.stream().filter(method -> method.name.equals("reterraforged$frameStarted")).findFirst().orElseThrow();
		AnnotationNode inject = Stream.concat(annotations(handler.visibleAnnotations), annotations(handler.invisibleAnnotations))
			.filter(annotation -> annotation.desc.endsWith("/Inject;")).findFirst().orElseThrow();
		assertEquals(List.of("runTick(Z)V"), value(inject, "method"));
		Object at = value(inject, "at");
		AnnotationNode point = at instanceof List<?> points ? (AnnotationNode) points.getFirst() : (AnnotationNode) at;
		assertEquals("HEAD", value(point, "value"));
		assertEquals(1, value(inject, "require"), "a frame loop that moved must fail the start, not go unmeasured");
		List<MethodInsnNode> calls = Arrays.stream(handler.instructions.toArray()).filter(MethodInsnNode.class::isInstance)
			.map(MethodInsnNode.class::cast).toList();
		assertTrue(calls.stream().anyMatch(call -> call.owner.equals("java/lang/System") && call.name.equals("nanoTime")));
		assertTrue(calls.stream().anyMatch(call -> call.owner.equals("raccoonman/reterraforged/client/gui/screen/hydrology/HydrologyClient")
			&& call.name.equals("frame") && call.desc.equals("(J)V")));

		try (InputStream input = getClass().getResourceAsStream("/reterraforged-common.mixins.json")) {
			assertNotNull(input);
			var specs = JsonParser.parseReader(new InputStreamReader(input, StandardCharsets.UTF_8)).getAsJsonObject();
			var client = specs.getAsJsonArray("client").asList().stream().map(entry -> entry.getAsString()).toList();
			assertTrue(client.contains("MixinMinecraftFrameTiming"), "a client-only mixin: a dedicated server has no frames");
			assertTrue(specs.getAsJsonArray("mixins").asList().stream().noneMatch(entry -> entry.getAsString().equals("MixinMinecraftFrameTiming")));
		}
	}

	private static ClassNode read(String name) throws Exception {
		try (InputStream input = FrameTimingHookShapeTest.class.getResourceAsStream("/" + name + ".class")) {
			assertNotNull(input, name);
			var node = new ClassNode();
			new ClassReader(input).accept(node, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
			return node;
		}
	}

	private static Stream<AnnotationNode> annotations(List<AnnotationNode> all) {
		return all == null ? Stream.empty() : all.stream();
	}

	private static Object value(AnnotationNode node, String key) {
		int index = node.values.indexOf(key);
		return index < 0 ? null : node.values.get(index + 1);
	}
}
