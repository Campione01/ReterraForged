package raccoonman.reterraforged.compat.hooks;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;

import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkGenerator;
import raccoonman.reterraforged.world.worldgen.feature.SnowLayers;
import raccoonman.reterraforged.world.worldgen.surface.fluvial.RiverPlants;

/** The snow layers run once, at the end of applyBiomeDecoration behind its last feature, and only in the game's own region, with its level's terrain. */
class SnowLayersHookShapeTest {
	private static final String ENTRY = Type.getMethodDescriptor(Type.VOID_TYPE, Type.getType(WorldGenLevel.class), Type.getType(ChunkAccess.class));
	private static final String DECORATE = Type.getInternalName(ChunkGenerator.class) + ".applyBiomeDecoration";

	@Test
	void theHookIsTheEndOfTheGamesFeatureStep() throws Exception {
		List<MethodNode> targets = read(Type.getInternalName(ChunkGenerator.class)).methods.stream().filter(m -> m.name.equals("applyBiomeDecoration")).toList();
		assertEquals(1, targets.size());
		var hook = read("raccoonman/reterraforged/mixin/MixinChunkGenerator").methods.stream()
			.filter(m -> m.name.equals("reterraforged$raiseSnowLayers")).findFirst().orElseThrow();
		var inject = values(hook.visibleAnnotations.stream().filter(annotation -> annotation.desc.endsWith("/Inject;")).findFirst().orElseThrow());
		assertEquals(List.of("applyBiomeDecoration"), inject.get("method"));
		assertEquals("TAIL", values((AnnotationNode) ((List<?>) inject.get("at")).getFirst()).get("value"));
		assertEquals(targets.getFirst().desc.replace(")", "Lorg/spongepowered/asm/mixin/injection/callback/CallbackInfo;)"), hook.desc);

		var code = Arrays.asList(targets.getFirst().instructions.toArray());
		int lastFeature = -1;
		int lastReturn = -1;
		for (int i = 0; i < code.size(); i++) {
			lastFeature = code.get(i) instanceof MethodInsnNode call && call.name.equals("placeWithBiomeCheck") ? i : lastFeature;
			lastReturn = code.get(i).getOpcode() == Opcodes.RETURN ? i : lastReturn;
		}
		assertTrue(lastFeature >= 0 && lastReturn > lastFeature, "the last return is behind the features");
		assertEquals(List.of(Type.getInternalName(RiverPlants.class) + ".decorate" + ENTRY,
			Type.getInternalName(SnowLayers.class) + ".raise" + ENTRY),
			calls(hook).stream().map(call -> call.owner + "." + call.name + call.desc).toList(),
			"river plants must finish before snow takes its final depth");
	}

	@Test
	void aLevelThatIsNotTheGamesOwnRegionIsNotAskedAnything() throws Exception {
		var farView = (WorldGenLevel) Proxy.newProxyInstance(WorldGenLevel.class.getClassLoader(), new Class<?>[] { WorldGenLevel.class }, (proxy, method, args) -> {
			throw new UnsupportedOperationException(method.getName());
		});
		assertThrows(UnsupportedOperationException.class, farView::getLevel);
		RiverPlants.decorate(farView, null);
		SnowLayers.raise(farView, null);

		var entry = read(Type.getInternalName(SnowLayers.class)).methods.stream().filter(m -> (m.name + m.desc).equals("raise" + ENTRY)).findFirst().orElseThrow();
		assertEquals(List.of("getLevel", "getChunkSource", "randomState", "generatorContext", "raise"), calls(entry).stream().map(call -> call.name).toList());
		var steps = read("net/minecraft/world/level/chunk/status/ChunkStatusTasks").methods.stream()
			.map(m -> calls(m).stream().map(call -> call.owner + "." + call.name).toList()).filter(calls -> calls.contains(DECORATE)).toList();
		assertEquals(1, steps.size());
		int region = steps.getFirst().indexOf(Type.getInternalName(WorldGenRegion.class) + ".<init>");
		assertTrue(region >= 0 && region < steps.getFirst().indexOf(DECORATE), "the game decorates a region: " + steps);
	}

	private static List<MethodInsnNode> calls(MethodNode method) {
		return Arrays.stream(method.instructions.toArray()).filter(MethodInsnNode.class::isInstance).map(MethodInsnNode.class::cast).toList();
	}

	private static Map<String, Object> values(AnnotationNode annotation) {
		var values = new HashMap<String, Object>();
		for (int i = 0; i < annotation.values.size(); i += 2) {
			values.put((String) annotation.values.get(i), annotation.values.get(i + 1));
		}
		return values;
	}

	private static ClassNode read(String name) throws Exception {
		try (var bytes = SnowLayersHookShapeTest.class.getResourceAsStream("/" + name + ".class")) {
			assertNotNull(bytes, name);
			var node = new ClassNode();
			new ClassReader(bytes).accept(node, 0);
			return node;
		}
	}
}
