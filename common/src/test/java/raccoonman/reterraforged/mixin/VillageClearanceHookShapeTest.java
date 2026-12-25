package raccoonman.reterraforged.mixin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;

/**
 * The shape of the structure hooks in MixinStructure, read from class files (Mixin itself only checks them at launch).
 * <ul>
 * <li>#149 is the per-structure hook: a MixinExtras ModifyReturnValue on Structure.findValidGenerationPoint that keeps the
 * vanilla result unless a village is too close to REALISTIC water.</li>
 * <li>#45 is why the legacy scan is gone: the old injector ran at the HEAD of Structure.isValidBiome, which is static and has no
 * structure instance, so it applied every registered rule to every structure, swamp huts included, and threw for a non-RTF
 * random state. It stays as an empty, cancellable HEAD inject so the published injector signature survives.</li>
 * </ul>
 */
class VillageClearanceHookShapeTest {
	static final String CLEARANCE = "raccoonman/reterraforged/world/worldgen/structure/rule/VillageFluvialClearance";
	static final String STRUCTURE = "net/minecraft/world/level/levelgen/structure/Structure";
	static final String FIND_VALID = "findValidGenerationPoint(Lnet/minecraft/world/level/levelgen/structure/Structure$GenerationContext;)Ljava/util/Optional;";
	static final String MODIFY_RETURN_VALUE = "Lcom/llamalad7/mixinextras/injector/ModifyReturnValue;";
	static final String INJECT = "Lorg/spongepowered/asm/mixin/injection/Inject;";
	static final String CALLBACK = "CallbackInfoReturnable";

	@Test
	void villageClearanceHangsOffThePerStructureGenerationPointOnly() throws Exception {
		ClassNode mixin = read("/raccoonman/reterraforged/mixin/MixinStructure.class");
		List<MethodNode> hooks = new ArrayList<>();
		for (MethodNode method : mixin.methods) {
			for (AnnotationNode annotation : annotations(method)) {
				if (annotation.desc.equals(MODIFY_RETURN_VALUE)) {
					hooks.add(method);
				}
			}
		}
		assertEquals(1, hooks.size(), "one structure hook");
		MethodNode hook = hooks.getFirst();
		AnnotationNode annotation = annotations(hook).stream().filter(each -> each.desc.equals(MODIFY_RETURN_VALUE)).findFirst().orElseThrow();

		// ModifyReturnValue passes the original return value first, then findValidGenerationPoint's own parameters.
		MethodNode target = method(read("/" + STRUCTURE + ".class"), "findValidGenerationPoint");
		Type[] arguments = Type.getArgumentTypes(hook.desc);
		Type[] expected = Type.getArgumentTypes(target.desc);
		assertEquals(expected.length + 1, arguments.length, "the returned value plus findValidGenerationPoint's parameters");
		assertEquals(Type.getReturnType(target.desc), arguments[0], "the returned value comes first");
		for (int i = 0; i < expected.length; i++) {
			assertEquals(expected[i], arguments[i + 1], "findValidGenerationPoint's parameter " + i);
		}
		assertEquals(Type.getReturnType(target.desc), Type.getReturnType(hook.desc));
		assertTrue((hook.access & Opcodes.ACC_STATIC) == 0, "the hook needs the structure the rule is checked for");

		assertTrue(declares(annotation, "method", FIND_VALID), "targets findValidGenerationPoint: " + describe(annotation));
		assertEquals("RETURN", named(at(annotation), "value"), "at RETURN: " + describe(annotation));
		assertEquals(1, named(annotation, "require"), "requires exactly one injection point: " + describe(annotation));

		// Order: the vanilla result is checked, its position is read, the clearance is asked, and only then is it refused.
		AbstractInsnNode[] code = hook.instructions.toArray();
		int isEmpty = indexOf(code, "java/util/Optional", "isEmpty");
		int position = indexOf(code, "position");
		int allows = indexOf(code, CLEARANCE, "allows");
		int empty = indexOf(code, "java/util/Optional", "empty");
		assertTrue(isEmpty >= 0 && position > isEmpty, "the vanilla result is checked before its position is read");
		assertTrue(allows > position, "the clearance is asked for the position the game chose");
		assertTrue(empty > allows, "the empty result is the refusal");
		assertTrue(jumpBefore(code, position, Opcodes.IFNULL), "a null result is returned before its position is read");
		assertTrue(jumpBefore(code, position, Opcodes.IFEQ), "an empty result is returned before its position is read");
		assertEquals(1, counts(code, "java/util/Optional", "empty"), "one refusal");
	}

	@Test
	void theBiomeInjectOnlyKeepsItsPublishedSignature() throws Exception {
		ClassNode mixin = read("/raccoonman/reterraforged/mixin/MixinStructure.class");
		List<MethodNode> handlers = new ArrayList<>();
		for (MethodNode method : mixin.methods) {
			for (AnnotationNode annotation : annotations(method)) {
				if (annotation.desc.equals(INJECT)) {
					handlers.add(method);
				}
			}
		}
		assertEquals(1, handlers.size(), "one inject, into isValidBiome");
		MethodNode handler = handlers.getFirst();
		AnnotationNode annotation = annotations(handler).stream().filter(each -> each.desc.equals(INJECT)).findFirst().orElseThrow();
		assertTrue(declares(annotation, "method", "isValidBiome"), "targets isValidBiome");
		assertEquals("HEAD", named(at(annotation), "value"), "at HEAD");
		assertTrue(declares(annotation, "cancellable", Boolean.TRUE), "the published contract keeps cancellable");

		// The game's isValidBiome is private static: the old body scanned every rule for every structure, whoever it was.
		MethodNode game = method(read("/" + STRUCTURE + ".class"), "isValidBiome");
		assertTrue((game.access & Opcodes.ACC_STATIC) != 0, "isValidBiome is static");
		assertTrue((game.access & Opcodes.ACC_PRIVATE) != 0, "isValidBiome is private");

		// The handler keeps isValidBiome's parameters and adds the cancellable callback, so the injector still applies.
		Type[] gameArguments = Type.getArgumentTypes(game.desc);
		Type[] handlerArguments = Type.getArgumentTypes(handler.desc);
		assertEquals(gameArguments.length + 1, handlerArguments.length, "isValidBiome's parameters plus the callback");
		for (int i = 0; i < gameArguments.length; i++) {
			assertEquals(gameArguments[i], handlerArguments[i], "parameter " + i);
		}
		assertTrue(handlerArguments[gameArguments.length].getDescriptor().contains(CALLBACK), handler.desc);
		assertEquals(Type.VOID_TYPE, Type.getReturnType(handler.desc));

		// #45: no rule scan and no forced return, so the hook is the empty HEAD inject the contract expects.
		assertEquals(1, opcodes(handler), "the biome inject only returns");
		assertEquals(Opcodes.RETURN, firstOpcode(handler), "the biome inject only returns");
		for (MethodNode method : mixin.methods) {
			for (AbstractInsnNode node : method.instructions.toArray()) {
				if (node instanceof MethodInsnNode call) {
					assertTrue(!call.name.equals("listElements") && !call.name.equals("setReturnValue"),
						"no rule scan or forced return in " + method.name);
				}
			}
		}
	}

	@Test
	void theGameFiltersEveryStructureStartAndTheConfigListsTheMixin() throws Exception {
		ClassNode game = read("/" + STRUCTURE + ".class");
		MethodNode findValid = method(game, "findValidGenerationPoint");
		assertTrue(counts(findValid.instructions.toArray(), "findGenerationPoint") == 1,
			"findValidGenerationPoint calls findGenerationPoint once, for every structure");
		boolean filters = false;
		for (AbstractInsnNode node : findValid.instructions.toArray()) {
			if (node instanceof MethodInsnNode call && call.name.equals("filter")) {
				filters = true;
			}
		}
		assertTrue(filters, "and filters the result by the biome test");
		// The remapped jar renames the lambda (method_47931 in 1.21.1), so find the biome test by what it calls, not by name.
		MethodNode biomeTest = game.methods.stream()
			.filter(each -> counts(each.instructions.toArray(), "isValidBiome") == 1 && Type.getReturnType(each.desc).equals(Type.BOOLEAN_TYPE))
			.findFirst().orElseThrow(() -> new AssertionError("no method calls isValidBiome and returns a boolean"));
		assertTrue((biomeTest.access & Opcodes.ACC_STATIC) != 0, "the filter is static, like isValidBiome");

		try (InputStream input = VillageClearanceHookShapeTest.class.getResourceAsStream("/reterraforged-common.mixins.json")) {
			assertNotNull(input);
			String config = new String(input.readAllBytes(), StandardCharsets.UTF_8);
			assertTrue(config.contains("\"MixinStructure\""), "the config lists MixinStructure");
		}
	}

	static boolean jumpBefore(AbstractInsnNode[] code, int limit, int opcode) {
		for (int i = 0; i < limit; i++) {
			if (code[i].getOpcode() == opcode) {
				return true;
			}
		}
		return false;
	}

	static int opcodes(MethodNode method) {
		int count = 0;
		for (AbstractInsnNode node : method.instructions.toArray()) {
			if (node.getOpcode() >= 0) {
				count++;
			}
		}
		return count;
	}

	static int firstOpcode(MethodNode method) {
		for (AbstractInsnNode node : method.instructions.toArray()) {
			if (node.getOpcode() >= 0) {
				return node.getOpcode();
			}
		}
		return -1;
	}

	static int indexOf(AbstractInsnNode[] code, String owner, String name) {
		for (int i = 0; i < code.length; i++) {
			if (code[i] instanceof MethodInsnNode call && call.owner.equals(owner) && call.name.equals(name)) {
				return i;
			}
		}
		return -1;
	}

	static int indexOf(AbstractInsnNode[] code, String name) {
		for (int i = 0; i < code.length; i++) {
			if (code[i] instanceof MethodInsnNode call && call.name.equals(name)) {
				return i;
			}
		}
		return -1;
	}

	static int counts(AbstractInsnNode[] code, String name) {
		int count = 0;
		for (AbstractInsnNode node : code) {
			if (node instanceof MethodInsnNode call && call.name.equals(name)) {
				count++;
			}
		}
		return count;
	}

	static int counts(AbstractInsnNode[] code, String owner, String name) {
		int count = 0;
		for (AbstractInsnNode node : code) {
			if (node instanceof MethodInsnNode call && call.owner.equals(owner) && call.name.equals(name)) {
				count++;
			}
		}
		return count;
	}

	static MethodNode method(ClassNode node, String name) {
		return node.methods.stream().filter(each -> each.name.equals(name)).findFirst().orElseThrow();
	}

	static List<AnnotationNode> annotations(MethodNode method) {
		List<AnnotationNode> annotations = new ArrayList<>();
		if (method.visibleAnnotations != null) {
			annotations.addAll(method.visibleAnnotations);
		}
		if (method.invisibleAnnotations != null) {
			annotations.addAll(method.invisibleAnnotations);
		}
		return annotations;
	}

	/** The value of one named annotation element, or null when the annotation leaves it at its default. */
	static Object named(AnnotationNode annotation, String name) {
		if (annotation == null || annotation.values == null) {
			return null;
		}
		for (int i = 0; i + 1 < annotation.values.size(); i += 2) {
			if (name.equals(annotation.values.get(i))) {
				return annotation.values.get(i + 1);
			}
		}
		return null;
	}

	/** The annotation element that is itself an annotation, such as {@code at} on an Inject. */
	static AnnotationNode at(AnnotationNode annotation) {
		Object value = named(annotation, "at");
		if (value instanceof List<?> list && !list.isEmpty() && list.getFirst() instanceof AnnotationNode node) {
			return node;
		}
		return value instanceof AnnotationNode node ? node : null;
	}

	/**
	 * Whether an annotation element holds the expected plain value. Mixin declares {@code method} as a String[] and
	 * {@code cancellable} as a boolean, so a string is matched against every element of an array and a boolean is compared
	 * directly; the compiler stores a one-element array as a bare string.
	 */
	static boolean declares(AnnotationNode annotation, String name, Object expected) {
		Object value = named(annotation, name);
		if (value instanceof List<?> list) {
			return list.stream().anyMatch(each -> expected.equals(each));
		}
		return expected.equals(value);
	}

	static ClassNode read(String resource) throws Exception {
		ClassNode node = new ClassNode();
		try (InputStream input = VillageClearanceHookShapeTest.class.getResourceAsStream(resource)) {
			assertNotNull(input, resource);
			new ClassReader(input.readAllBytes()).accept(node, 0);
		}
		return node;
	}

	static String flatten(Object value) {
		if (value instanceof AnnotationNode node) {
			return node.desc + flatten(node.values);
		}
		if (value instanceof List<?> list) {
			StringBuilder text = new StringBuilder("[");
			for (Object item : list) {
				text.append(flatten(item)).append(' ');
			}
			return text.append(']').toString();
		}
		return String.valueOf(value);
	}

	static String describe(AnnotationNode annotation) {
		return annotation == null ? "null" : annotation.desc + flatten(annotation.values);
	}
}
