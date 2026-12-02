package raccoonman.reterraforged.mixin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.InputStream;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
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
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.JumpInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.mojang.serialization.Lifecycle;

import net.minecraft.core.MappedRegistry;
import net.minecraft.core.RegistrationInfo;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.UpgradeData;
import net.minecraft.world.level.levelgen.SurfaceSystem;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.surface.FluvialPlanSlot;

/**
 * The shape of the surface water hook in MixinSurfaceSystem, read from its class file (Mixin itself only checks it at launch): a HEAD
 * inject whose parameters are those of SurfaceSystem.buildSurface, a shadow of the real default block, and a body that reaches
 * FluvialWaterPlacement only past a null check of the context's fluvial overlay. With REALISTIC off the hook is therefore a type
 * test, two reads and that null check; FluvialWaterPlacement itself makes no lookup without an overlay (FluvialWaterPlacementTest).
 */
class FluvialWaterHookShapeTest {
	static final String PLACEMENT = "raccoonman/reterraforged/world/worldgen/surface/fluvial/FluvialWaterPlacement";
	static final String CONTEXT = "raccoonman/reterraforged/world/worldgen/GeneratorContext";
	static final String FAILURE_WRAPPER = "reterraforged$discardFailedFluvialPlan";

	@Test
	void theHeadInjectMatchesBuildSurfaceAndIsGuardedByTheOverlay() throws Exception {
		ClassNode mixin = new ClassNode();
		try (InputStream input = FluvialWaterHookShapeTest.class.getResourceAsStream("/raccoonman/reterraforged/mixin/MixinSurfaceSystem.class")) {
			assertNotNull(input);
			new ClassReader(input.readAllBytes()).accept(mixin, 0);
		}
		Method buildSurface = buildSurface();
		List<MethodNode> hooks = new ArrayList<>();
		for (MethodNode method : mixin.methods) {
			for (AnnotationNode annotation : method.visibleAnnotations == null ? List.<AnnotationNode>of() : method.visibleAnnotations) {
				if (annotation.desc.equals("Lorg/spongepowered/asm/mixin/injection/Inject;") && flatten(annotation).contains("buildSurface")) {
					hooks.add(method);
				}
			}
		}
		assertEquals(2, hooks.size(), "two injects into buildSurface, at HEAD and at TAIL");
		MethodNode hook = hooks.stream().filter(h -> flatten(h.visibleAnnotations.get(0)).contains("HEAD")).findFirst().orElseThrow();
		MethodNode tail = hooks.stream().filter(h -> flatten(h.visibleAnnotations.get(0)).contains("TAIL")).findFirst().orElseThrow();
		Type[] expected = Type.getArgumentTypes(Type.getMethodDescriptor(buildSurface));
		for (MethodNode each : List.of(hook, tail)) {
			Type[] arguments = Type.getArgumentTypes(each.desc);
			assertEquals(expected.length + 1, arguments.length, "buildSurface parameters plus CallbackInfo");
			for (int i = 0; i < expected.length; i++) {
				assertEquals(expected[i], arguments[i], "parameter " + i);
			}
			assertEquals("Lorg/spongepowered/asm/mixin/injection/callback/CallbackInfo;", arguments[expected.length].getDescriptor());
			assertEquals(Type.VOID_TYPE, Type.getReturnType(each.desc));
		}
		MethodNode lifecycle = mixin.methods.stream().filter(m -> m.name.equals(FAILURE_WRAPPER)).findFirst().orElseThrow();
		assertTrue(lifecycle.visibleAnnotations.stream().anyMatch(annotation -> annotation.desc.equals(
			"Lcom/llamalad7/mixinextras/injector/wrapmethod/WrapMethod;") && flatten(annotation).contains("buildSurface")));
		Type[] wrapperArguments = Arrays.copyOf(expected, expected.length + 1);
		wrapperArguments[expected.length] = Type.getType(Operation.class);
		assertEquals(Type.getMethodDescriptor(Type.VOID_TYPE, wrapperArguments), lifecycle.desc);

		// The TAIL inject: a type test of the chunk, a read of its plan slot and a null check before anything of the water classes; the
		// slot is cleared (set to null) before the seals are closed, so no plan outlives the surface step.
		int typeTest = -1, slotRead = -1, slotGuard = -1, close = -1, cleared = -1;
		AbstractInsnNode[] tailCode = tail.instructions.toArray();
		for (int i = 0; i < tailCode.length; i++) {
			if (typeTest < 0 && tailCode[i] instanceof org.objectweb.asm.tree.TypeInsnNode type && type.getOpcode() == Opcodes.INSTANCEOF) {
				typeTest = i;
			}
			if (tailCode[i] instanceof MethodInsnNode call) {
				if (slotRead < 0 && call.name.equals("reterraforged$waterPlan")) {
					slotRead = i;
				}
				if (call.owner.equals(PLACEMENT) && call.name.equals("closeSeals")) {
					close = i;
				}
				if (cleared < 0 && call.name.equals("reterraforged$setWaterPlan") && previous(tailCode, i).getOpcode() == Opcodes.ACONST_NULL) {
					cleared = i;
				}
			}
			if (slotRead >= 0 && slotGuard < 0 && tailCode[i] instanceof JumpInsnNode jump && jump.getOpcode() == Opcodes.IFNULL) {
				slotGuard = i;
			}
		}
		assertTrue(typeTest >= 0 && slotRead > typeTest && slotGuard > slotRead && close > slotGuard, "closeSeals is reached only past the type test and the slot's null check");
		assertTrue(cleared > slotGuard && cleared < close, "the slot is set to null past its null check and before closeSeals");

		FieldNode shadow = mixin.fields.stream().filter(f -> f.name.equals("defaultBlock")).findFirst().orElseThrow();
		Field real = SurfaceSystem.class.getDeclaredField("defaultBlock");
		assertEquals(Type.getDescriptor(real.getType()), shadow.desc, "the shadow has the type of SurfaceSystem.defaultBlock");
		assertTrue(Modifier.isFinal(real.getModifiers()) && (shadow.access & Opcodes.ACC_FINAL) == 0, "@Final shadow of a final field");

		int overlayCall = -1, guard = -1, place = -1;
		AbstractInsnNode[] code = hook.instructions.toArray();
		for (int i = 0; i < code.length; i++) {
			if (code[i] instanceof MethodInsnNode call) {
				if (call.owner.equals(CONTEXT) && call.name.equals("fluvialOverlay")) {
					overlayCall = i;
				}
				if (call.owner.equals(PLACEMENT) && call.name.equals("place")) {
					place = i;
				}
			}
			if (overlayCall >= 0 && guard < 0 && code[i] instanceof JumpInsnNode jump && jump.getOpcode() == Opcodes.IFNULL) {
				guard = i;
			}
		}
		assertTrue(overlayCall >= 0 && guard > overlayCall && place > guard, "FluvialWaterPlacement is reached only past the overlay null check");
		int fill = -1;
		for (int i = 0; i < code.length; i++) {
			if (code[i] instanceof MethodInsnNode call && call.owner.equals(PLACEMENT) && call.name.equals("fillToFloors")) {
				fill = i;
			}
		}
		assertTrue(fill > guard && fill < place, "the dips are filled past the overlay null check, before the water is placed");

		// The frozen-ocean pillar: one wrap (MixinExtras WrapOperation) of its call in buildSurface, whose handler reaches the guard only
		// past the overlay null check and otherwise calls the operation.
		MethodNode wrap = null;
		AnnotationNode wrapAnnotation = null;
		int faceWraps = 0;
		for (MethodNode method : mixin.methods) {
			for (AnnotationNode annotation : method.visibleAnnotations == null ? List.<AnnotationNode>of() : method.visibleAnnotations) {
				assertTrue(!annotation.desc.equals("Lorg/spongepowered/asm/mixin/injection/Redirect;"), "no redirect");
				if (annotation.desc.equals("Lcom/llamalad7/mixinextras/injector/wrapoperation/WrapOperation;")) {
					String operation = flatten(annotation);
					if (operation.contains("frozenOceanExtension(")) {
						assertNull(wrap, "one frozen-ocean pillar wrap");
						wrap = method;
						wrapAnnotation = annotation;
					} else {
						assertTrue(operation.contains("buildSurface") && operation.contains(
							"Lnet/minecraft/world/level/levelgen/SurfaceRules$RuleSource;apply(Ljava/lang/Object;)Ljava/lang/Object;"),
							"unexpected surface wrap: " + operation);
						faceWraps++;
					}
				}
			}
		}
		assertEquals(1, faceWraps, "one face-material wrap");
		assertNotNull(wrap, "the pillar wrap");
		String target = flatten(wrapAnnotation);
		assertTrue(target.contains("buildSurface") && target.contains("Lnet/minecraft/world/level/levelgen/SurfaceSystem;frozenOceanExtension("
			+ "ILnet/minecraft/world/level/biome/Biome;Lnet/minecraft/world/level/chunk/BlockColumn;Lnet/minecraft/core/BlockPos$MutableBlockPos;III)V"), target);
		int wrapOverlay = -1, wrapGuard = -1, wrapCheck = -1, wrapCall = -1;
		AbstractInsnNode[] wrapCode = wrap.instructions.toArray();
		for (int i = 0; i < wrapCode.length; i++) {
			if (wrapCode[i] instanceof MethodInsnNode call) {
				if (call.owner.equals(CONTEXT) && call.name.equals("fluvialOverlay")) {
					wrapOverlay = i;
				}
				if (call.name.equals("keepsPillarOut")) {
					wrapCheck = i;
				}
				if (call.name.equals("call") && call.owner.equals("com/llamalad7/mixinextras/injector/wrapoperation/Operation")) {
					wrapCall = i;
				}
			}
			if (wrapOverlay >= 0 && wrapGuard < 0 && wrapCode[i] instanceof JumpInsnNode jump && jump.getOpcode() == Opcodes.IFNULL) {
				wrapGuard = i;
			}
		}
		assertTrue(wrapOverlay >= 0 && wrapGuard > wrapOverlay && wrapCheck > wrapGuard && wrapCall > wrapCheck, "the guard is asked only past the overlay null check");
		long calls = Arrays.stream(code).filter(MethodInsnNode.class::isInstance).count();
		assertTrue(calls <= 4, "the hook makes only the context, overlay and placement calls, found " + calls);
	}

	@Test
	void aFailedSurfacePassDiscardsItsPlanBeforeRetry() throws Exception {
		TestContexts.bootstrapMinecraft();
		var vanilla = VanillaRegistries.createLookup().lookupOrThrow(Registries.BIOME);
		var biomes = new MappedRegistry<Biome>(Registries.BIOME, Lifecycle.stable());
		biomes.register(Biomes.PLAINS, vanilla.getOrThrow(Biomes.PLAINS).value(), RegistrationInfo.BUILT_IN);
		SlotChunk chunk = new SlotChunk(biomes.freeze());
		Class<?>[] parameters = buildSurface().getParameterTypes();
		Class<?>[] wrapperParameters = Arrays.copyOf(parameters, parameters.length + 1);
		wrapperParameters[parameters.length] = Operation.class;
		Method wrapper = MixinSurfaceSystem.class.getDeclaredMethod(FAILURE_WRAPPER, wrapperParameters);
		wrapper.setAccessible(true);
		MixinSurfaceSystem mixin = new MixinSurfaceSystem();
		IllegalStateException failure = new IllegalStateException("surface rules failed");
		Operation<Void> failing = arguments -> {
			assertSame(chunk, arguments[5]);
			chunk.reterraforged$setWaterPlan(new Object());
			throw failure;
		};
		InvocationTargetException thrown = assertThrows(InvocationTargetException.class, () ->
			wrapper.invoke(mixin, null, null, biomes, false, null, chunk, null, null, failing));
		assertSame(failure, thrown.getCause());
		assertNull(chunk.reterraforged$waterPlan());

		Object retryPlan = new Object();
		Operation<Void> retry = arguments -> {
			assertNull(chunk.reterraforged$waterPlan());
			chunk.reterraforged$setWaterPlan(retryPlan);
			return null;
		};
		wrapper.invoke(mixin, null, null, biomes, false, null, chunk, null, null, retry);
		assertSame(retryPlan, chunk.reterraforged$waterPlan(), "a successful operation owns its plan through the TAIL hook");
	}

	private static Method buildSurface() {
		return Arrays.stream(SurfaceSystem.class.getDeclaredMethods()).filter(m -> m.getName().equals("buildSurface")).findFirst().orElseThrow();
	}

	private static final class SlotChunk extends ProtoChunk implements FluvialPlanSlot {
		private Object plan;

		SlotChunk(Registry<Biome> biomes) {
			super(new ChunkPos(0, 0), UpgradeData.EMPTY, LevelHeightAccessor.create(0, 16), biomes, null);
		}

		@Override
		public Object reterraforged$waterPlan() {
			return this.plan;
		}

		@Override
		public void reterraforged$setWaterPlan(Object plan) {
			this.plan = plan;
		}
	}

	// The instruction before index i, skipping labels, line numbers and frames.
	static AbstractInsnNode previous(AbstractInsnNode[] code, int i) {
		for (int k = i - 1; k >= 0; k--) {
			if (code[k].getOpcode() >= 0) {
				return code[k];
			}
		}
		throw new AssertionError("no instruction before " + i);
	}

	// The values of an annotation and of the annotations nested in it, as text.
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
}
