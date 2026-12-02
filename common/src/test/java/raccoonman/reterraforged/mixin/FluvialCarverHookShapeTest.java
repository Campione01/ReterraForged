package raccoonman.reterraforged.mixin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.InputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.JumpInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;

import net.minecraft.world.level.chunk.CarvingMask;

/**
 * The shape of the carver hook in MixinChunkStatusTasks and of its accessor, read from the class files (Mixin itself only checks
 * them at launch), against the game's own ChunkStatusTasks.generateCarvers: a static inject at the one call of
 * ChunkGenerator.applyCarvers, which the game makes after Blender.addAroundOldChunksCarvingMaskFilter, so the shield joins the
 * old-chunk filter already set and is in place before any carver runs. The body reaches FluvialCarverShield only past a null check
 * of the context's fluvial overlay, and sets the mask to the composition of the game's predicate (read through the accessor) and
 * the shield.
 */
class FluvialCarverHookShapeTest {
	static final String SHIELD = "raccoonman/reterraforged/world/worldgen/surface/fluvial/FluvialCarverShield";
	static final String CONTEXT = "raccoonman/reterraforged/world/worldgen/GeneratorContext";
	static final String ACCESSOR = "raccoonman/reterraforged/mixin/CarvingMaskAccessor";
	static final String MASK = "net/minecraft/world/level/chunk/CarvingMask";

	static ClassNode read(String resource) throws Exception {
		ClassNode node = new ClassNode();
		try (InputStream input = FluvialCarverHookShapeTest.class.getResourceAsStream(resource)) {
			assertNotNull(input, resource);
			new ClassReader(input.readAllBytes()).accept(node, 0);
		}
		return node;
	}

	static AnnotationNode find(List<AnnotationNode> visible, List<AnnotationNode> invisible, String desc) {
		List<AnnotationNode> all = new ArrayList<>();
		all.addAll(visible == null ? List.of() : visible);
		all.addAll(invisible == null ? List.of() : invisible);
		return all.stream().filter(a -> a.desc.equals(desc)).findFirst().orElseThrow(() -> new AssertionError("no " + desc));
	}

	static Object value(AnnotationNode annotation, String key) {
		for (int i = 0; i + 1 < annotation.values.size(); i += 2) {
			if (annotation.values.get(i).equals(key)) {
				return annotation.values.get(i + 1);
			}
		}
		return null;
	}

	@Test
	void theInjectSitsAtTheGamesCarverCallAfterItsOldChunkFilter() throws Exception {
		ClassNode mixin = read("/raccoonman/reterraforged/mixin/MixinChunkStatusTasks.class");
		ClassNode game = read("/net/minecraft/world/level/chunk/status/ChunkStatusTasks.class");
		List<MethodNode> hooks = new ArrayList<>();
		AnnotationNode inject = null;
		for (MethodNode method : mixin.methods) {
			for (AnnotationNode annotation : method.visibleAnnotations == null ? List.<AnnotationNode>of() : method.visibleAnnotations) {
				if (annotation.desc.equals("Lorg/spongepowered/asm/mixin/injection/Inject;")) {
					hooks.add(method);
					inject = annotation;
				}
			}
		}
		assertEquals(1, hooks.size(), "one inject");
		MethodNode hook = hooks.get(0);
		assertEquals(List.of("generateCarvers"), value(inject, "method"));
		AnnotationNode at = (AnnotationNode) ((List<?>) value(inject, "at")).get(0);
		assertEquals("INVOKE", value(at, "value"));
		String target = (String) value(at, "target");

		MethodNode generateCarvers = game.methods.stream().filter(m -> m.name.equals("generateCarvers")).findFirst().orElseThrow();
		int filter = -1, carvers = -1, carverCalls = 0;
		AbstractInsnNode[] gameCode = generateCarvers.instructions.toArray();
		for (int i = 0; i < gameCode.length; i++) {
			if (gameCode[i] instanceof MethodInsnNode call) {
				if (call.name.equals("addAroundOldChunksCarvingMaskFilter")) {
					filter = i;
				}
				if (("L" + call.owner + ";" + call.name + call.desc).equals(target)) {
					carvers = i;
					carverCalls++;
				}
			}
		}
		assertEquals(1, carverCalls, "the target names the game's one applyCarvers call: " + target);
		assertTrue(filter >= 0 && filter < carvers, "the game sets its old-chunk filter before the call the inject precedes");

		assertTrue((hook.access & Opcodes.ACC_STATIC) != 0, "a static handler for a static target");
		Type[] arguments = Type.getArgumentTypes(hook.desc);
		Type[] expected = Type.getArgumentTypes(generateCarvers.desc);
		assertEquals(expected.length + 1, arguments.length, "generateCarvers parameters plus CallbackInfoReturnable");
		for (int i = 0; i < expected.length; i++) {
			assertEquals(expected[i], arguments[i], "parameter " + i);
		}
		assertEquals("Lorg/spongepowered/asm/mixin/injection/callback/CallbackInfoReturnable;", arguments[expected.length].getDescriptor());
		assertEquals(Type.VOID_TYPE, Type.getReturnType(hook.desc));

		int overlay = -1, guard = -1, shield = -1, getter = -1, compose = -1, set = -1;
		AbstractInsnNode[] code = hook.instructions.toArray();
		for (int i = 0; i < code.length; i++) {
			if (code[i] instanceof MethodInsnNode call) {
				if (call.owner.equals(CONTEXT) && call.name.equals("fluvialOverlay")) {
					overlay = i;
				} else if (call.owner.equals(SHIELD) && call.name.equals("forChunk")) {
					shield = i;
				} else if (call.owner.equals(ACCESSOR) && call.name.equals("reterraforged$getAdditionalMask")) {
					getter = i;
				} else if (call.owner.equals(SHIELD) && call.name.equals("compose")) {
					compose = i;
				} else if (call.owner.equals(MASK) && call.name.equals("setAdditionalMask")) {
					set = i;
				}
			}
			if (overlay >= 0 && guard < 0 && code[i] instanceof JumpInsnNode jump && jump.getOpcode() == Opcodes.IFNULL) {
				guard = i;
			}
		}
		assertTrue(overlay >= 0 && guard > overlay && shield > guard, "FluvialCarverShield is reached only past the overlay null check");
		assertTrue(shield < getter && getter < compose && compose < set, "the mask is set to the game's predicate composed with the shield");
	}

	@Test
	void theAccessorReadsTheGamesAdditionalMask() throws Exception {
		ClassNode accessor = read("/raccoonman/reterraforged/mixin/CarvingMaskAccessor.class");
		assertTrue((accessor.access & Opcodes.ACC_INTERFACE) != 0, "an accessor mixin is an interface");
		AnnotationNode mixin = find(accessor.visibleAnnotations, accessor.invisibleAnnotations, "Lorg/spongepowered/asm/mixin/Mixin;");
		assertEquals(List.of(Type.getType(CarvingMask.class)), value(mixin, "value"));
		MethodNode getter = accessor.methods.stream().filter(m -> m.name.equals("reterraforged$getAdditionalMask")).findFirst().orElseThrow();
		AnnotationNode annotation = find(getter.visibleAnnotations, getter.invisibleAnnotations, "Lorg/spongepowered/asm/mixin/gen/Accessor;");
		Field field = CarvingMask.class.getDeclaredField((String) value(annotation, "value"));
		assertEquals(Type.getMethodDescriptor(Type.getType(field.getType())), getter.desc, "the getter returns the field's type");
		assertTrue(!Modifier.isStatic(field.getModifiers()));
		assertEquals(CarvingMask.Mask.class, field.getType());
	}

	@Test
	void theMixinConfigListsBoth() throws Exception {
		try (InputStream input = FluvialCarverHookShapeTest.class.getResourceAsStream("/reterraforged-common.mixins.json")) {
			assertNotNull(input);
			String config = new String(input.readAllBytes(), StandardCharsets.UTF_8);
			for (String name : Arrays.asList("\"MixinChunkStatusTasks\"", "\"CarvingMaskAccessor\"")) {
				assertTrue(config.contains(name), name);
			}
		}
	}
}
