package raccoonman.reterraforged.mixin;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;

import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructureCheck;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import raccoonman.reterraforged.world.worldgen.structure.FluvialStructureFootprint;

class FluvialStructureHookShapeTest {
	@Test
	void finalPiecesAreCheckedBeforeRegistrationAndTheLocateProbeStaysCheap() throws Exception {
		var mixin = FluvialCarverHookShapeTest.read("/raccoonman/reterraforged/mixin/MixinStructure.class");
		var hook = method(mixin, "reterraforged$clearFluvialFootprint");
		var inject = FluvialCarverHookShapeTest.find(hook.visibleAnnotations, hook.invisibleAnnotations, "Lorg/spongepowered/asm/mixin/injection/Inject;");
		assertEquals(List.of("generate"), FluvialCarverHookShapeTest.value(inject, "method"));
		assertEquals(Boolean.TRUE, FluvialCarverHookShapeTest.value(inject, "cancellable"));
		var at = (AnnotationNode) ((List<?>) FluvialCarverHookShapeTest.value(inject, "at")).getFirst();
		assertEquals("RETURN", FluvialCarverHookShapeTest.value(at, "value"));

		var generate = method(read(Structure.class), "generate");
		Type[] arguments = Type.getArgumentTypes(hook.desc);
		assertEquals("Lorg/spongepowered/asm/mixin/injection/callback/CallbackInfoReturnable;", arguments[arguments.length - 1].getDescriptor());
		assertArrayEquals(Type.getArgumentTypes(generate.desc), Arrays.copyOf(arguments, arguments.length - 1));
		assertEquals(2, Arrays.stream(generate.instructions.toArray()).filter(insn -> insn.getOpcode() == Opcodes.ARETURN).count());
		assertTrue(callIndex(generate, "getPiecesBuilder") < callIndex(generate, "build"));
		assertTrue(callIndex(generate, "build") < callIndex(generate, "isValid"));
		var register = method(read(ChunkGenerator.class), "tryGenerateStructure");
		assertTrue(callIndex(register, "generate") < callIndex(register, "isValid"));
		assertTrue(callIndex(register, "isValid") < callIndex(register, "setStartForStructure"));
		var probe = method(read(StructureCheck.class), "canCreateStructure");
		assertTrue(callIndex(probe, "findValidGenerationPoint") < callIndex(probe, "isPresent"));
		assertTrue(Arrays.stream(probe.instructions.toArray()).noneMatch(insn -> insn instanceof MethodInsnNode call
			&& (call.name.equals("generate") || call.name.equals("getPiecesBuilder"))));

		assertEquals(Type.getInternalName(FluvialStructureFootprint.class),
			((MethodInsnNode) hook.instructions.get(callIndex(hook, "overlapsWater"))).owner);
		assertTrue(callIndex(hook, "covered") < callIndex(hook, "overlapsWater"));
		assertTrue(callIndex(hook, "overlapsWater") < callIndex(hook, "setReturnValue"));
		assertTrue(Arrays.stream(hook.instructions.toArray()).anyMatch(insn -> insn instanceof FieldInsnNode field
			&& field.owner.equals(Type.getInternalName(StructureStart.class)) && field.name.equals("INVALID_START")));
		try (var config = getClass().getResourceAsStream("/reterraforged-common.mixins.json")) {
			assertNotNull(config);
			assertTrue(new String(config.readAllBytes(), StandardCharsets.UTF_8).contains("\"MixinStructure\""));
		}
	}

	private static ClassNode read(Class<?> type) throws Exception {
		return FluvialCarverHookShapeTest.read("/" + Type.getInternalName(type) + ".class");
	}

	private static MethodNode method(ClassNode owner, String name) {
		return owner.methods.stream().filter(method -> method.name.equals(name)).findFirst().orElseThrow();
	}

	private static int callIndex(MethodNode method, String name) {
		for (int i = 0; i < method.instructions.size(); i++) {
			if (method.instructions.get(i) instanceof MethodInsnNode call && call.name.equals(name)) {
				return i;
			}
		}
		throw new AssertionError(method.name + " does not call " + name);
	}
}
