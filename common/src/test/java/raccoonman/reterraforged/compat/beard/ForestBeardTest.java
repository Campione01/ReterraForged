package raccoonman.reterraforged.compat.beard;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static raccoonman.reterraforged.compat.beard.ForestCode.BEARD;
import static raccoonman.reterraforged.compat.beard.ForestCode.HOOKS;
import static raccoonman.reterraforged.compat.beard.ForestCode.HOOK_DESC;
import static raccoonman.reterraforged.compat.beard.ForestCode.ITERATOR;
import static raccoonman.reterraforged.compat.beard.ForestCode.LIST;
import static raccoonman.reterraforged.compat.beard.ForestCode.compute;
import static raccoonman.reterraforged.compat.beard.ForestCode.insert;
import static raccoonman.reterraforged.compat.beard.ForestCode.instructions;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.VarInsnNode;
import org.spongepowered.asm.service.IClassBytecodeProvider;

import raccoonman.reterraforged.compat.hooks.ClassFiles;
import raccoonman.reterraforged.compat.hooks.TransformedClass;

/** Which code counts as that of The Twilight Forest: its four instructions before each return of compute, and nothing else in the class. */
class ForestBeardTest {
	private static final String OTHER_CODE = "other code in " + BEARD + ".";
	private static final String COMPUTE = OTHER_CODE + "compute(Lnet/minecraft/world/level/levelgen/DensityFunction$FunctionContext;)D";

	private static String change(Consumer<ClassNode> transformer) {
		return TransformedClass.change(BEARD, new IClassBytecodeProvider() {
			@Override
			public ClassNode getClassNode(String name) throws IOException {
				return this.getClassNode(name, true);
			}

			@Override
			public ClassNode getClassNode(String name, boolean runTransformers) throws IOException {
				var node = ClassFiles.read(name);
				transformer.accept(node);
				return node;
			}

			@Override
			public ClassNode getClassNode(String name, boolean runTransformers, int readerFlags) throws IOException {
				return this.getClassNode(name, runTransformers);
			}
		}, ForestBeard::takeOut);
	}

	@Test
	void theFourInstructionsAreKnown() {
		assertNull(change(ForestCode::addTo));
		assertNull(change(beard -> {}));
	}

	@TestFactory
	List<DynamicTest> anythingElseIsAChange() {
		Map<String, List<AbstractInsnNode>> others = new LinkedHashMap<>();
		others.put("one more in front", with(0, new InsnNode(Opcodes.NOP), false));
		others.put("one more between", with(2, new InsnNode(Opcodes.NOP), false));
		others.put("one more behind", with(4, new InsnNode(Opcodes.NOP), false));
		others.put("one more that changes the sum", with(4, new InsnNode(Opcodes.DNEG), false));
		for (int i = 0; i < 4; i++) {
			var fewer = new ArrayList<>(instructions());
			fewer.remove(i);
			others.put("without number " + (i + 1), fewer);
		}
		var twice = new ArrayList<>(instructions());
		twice.addAll(instructions());
		others.put("twice", twice);
		var swapped = new ArrayList<>(instructions());
		swapped.add(0, swapped.remove(1));
		others.put("another order", swapped);
		others.put("another variable for the place", with(0, new VarInsnNode(Opcodes.ALOAD, 2), true));
		others.put("another variable for the beard", with(1, new VarInsnNode(Opcodes.ALOAD, 1), true));
		others.put("the field of another class", with(2, new FieldInsnNode(Opcodes.GETFIELD, HOOKS, LIST, ITERATOR), true));
		others.put("another field", with(2, new FieldInsnNode(Opcodes.GETFIELD, BEARD, "pieceIterator", ITERATOR), true));
		others.put("a field of another type", with(2, new FieldInsnNode(Opcodes.GETFIELD, BEARD, LIST, "Ljava/util/Iterator;"), true));
		others.put("a static field", with(2, new FieldInsnNode(Opcodes.GETSTATIC, BEARD, LIST, ITERATOR), true));
		others.put("the method of another class", with(3, new MethodInsnNode(Opcodes.INVOKESTATIC, BEARD, "getCustomDensity", HOOK_DESC, false), true));
		others.put("another method", with(3, new MethodInsnNode(Opcodes.INVOKESTATIC, HOOKS, "getOtherDensity", HOOK_DESC, false), true));
		others.put("a method with other arguments", with(3, new MethodInsnNode(Opcodes.INVOKESTATIC, HOOKS, "getCustomDensity", "(D)D", false), true));
		others.put("a method of an interface", with(3, new MethodInsnNode(Opcodes.INVOKESTATIC, HOOKS, "getCustomDensity", HOOK_DESC, true), true));

		List<DynamicTest> tests = new ArrayList<>();
		others.forEach((name, code) -> tests.add(DynamicTest.dynamicTest(name, () -> assertEquals(COMPUTE, change(beard -> insert(compute(beard), code))))));
		tests.add(DynamicTest.dynamicTest("one return without them", () -> assertEquals(COMPUTE, change(beard -> {
			ForestCode.addTo(beard);
			compute(beard).instructions.insert(new InsnNode(Opcodes.DRETURN));
		}))));
		tests.add(DynamicTest.dynamicTest("one return with them that the game does not have", () -> assertEquals(COMPUTE, change(beard -> {
			compute(beard).instructions.insert(new InsnNode(Opcodes.DRETURN));
			ForestCode.addTo(beard);
		}))));
		tests.add(DynamicTest.dynamicTest("other code in front of them", () -> assertEquals(COMPUTE, change(beard -> {
			ForestCode.addTo(beard);
			compute(beard).instructions.insert(new InsnNode(Opcodes.NOP));
		}))));
		for (boolean both : new boolean[] {false, true}) {
			tests.add(DynamicTest.dynamicTest("in another method" + (both ? " too" : ""), () -> assertEquals(OTHER_CODE + "getBeardContribution(IIII)D", change(beard -> {
				if (both) ForestCode.addTo(beard);
				insert(beard.methods.stream().filter(method -> method.name.equals("getBeardContribution")).findFirst().orElseThrow(), instructions());
			}))));
		}
		return tests;
	}

	private static List<AbstractInsnNode> with(int place, AbstractInsnNode other, boolean instead) {
		var code = new ArrayList<>(instructions());
		if (instead) code.set(place, other);
		else code.add(place, other);
		return code;
	}
}
