package raccoonman.reterraforged.mixin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.InputStream;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.JumpInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TypeInsnNode;

import net.minecraft.world.level.levelgen.feature.ConfiguredFeature;

/**
 * The shape of the feature hook in MixinConfiguredFeature, read from its class file: one cancellable HEAD inject into
 * ConfiguredFeature.place with its parameters and a CallbackInfoReturnable; every feature is first tested against the seven covered
 * classes, then the level against the game's own, before anything else is read; FluvialFeatureGuard is reached only past a null check of the context's fluvial overlay; the
 * shadows name the record's real fields.
 */
class FluvialFeatureHookShapeTest {
	static final String GUARD = "raccoonman/reterraforged/world/worldgen/surface/fluvial/FluvialFeatureGuard";

	@Test
	void theInjectIsACancellableHeadOfPlaceGuardedByTheFeatureTypeAndTheOverlay() throws Exception {
		ClassNode mixin = FluvialCarverHookShapeTest.read("/raccoonman/reterraforged/mixin/MixinConfiguredFeature.class");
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
		assertEquals(List.of("place"), FluvialCarverHookShapeTest.value(inject, "method"));
		assertEquals(Boolean.TRUE, FluvialCarverHookShapeTest.value(inject, "cancellable"));
		AnnotationNode at = (AnnotationNode) ((List<?>) FluvialCarverHookShapeTest.value(inject, "at")).get(0);
		assertEquals("HEAD", FluvialCarverHookShapeTest.value(at, "value"));

		Method place = Arrays.stream(ConfiguredFeature.class.getDeclaredMethods()).filter(m -> m.getName().equals("place")).findFirst().orElseThrow();
		Type[] arguments = Type.getArgumentTypes(hook.desc);
		Type[] expected = Type.getArgumentTypes(Type.getMethodDescriptor(place));
		assertEquals(expected.length + 1, arguments.length, "place parameters plus CallbackInfoReturnable");
		for (int i = 0; i < expected.length; i++) {
			assertEquals(expected[i], arguments[i], "parameter " + i);
		}
		assertEquals("Lorg/spongepowered/asm/mixin/injection/callback/CallbackInfoReturnable;", arguments[expected.length].getDescriptor());

		int firstTypeTest = -1, firstCall = -1, overlay = -1, guard = -1, refuse = -1;
		List<String> typesBeforeAnyCall = new ArrayList<>();
		AbstractInsnNode[] code = hook.instructions.toArray();
		for (int i = 0; i < code.length; i++) {
			if (code[i] instanceof TypeInsnNode type && type.getOpcode() == Opcodes.INSTANCEOF && firstTypeTest < 0) {
				firstTypeTest = i;
			}
			if (firstCall < 0 && code[i] instanceof TypeInsnNode type && type.getOpcode() == Opcodes.INSTANCEOF) {
				typesBeforeAnyCall.add(type.desc);
			}
			if (code[i] instanceof MethodInsnNode call) {
				firstCall = firstCall < 0 ? i : firstCall;
				if (call.name.equals("fluvialOverlay")) {
					overlay = i;
				}
				if (call.owner.equals(GUARD) && call.name.equals("refuses")) {
					refuse = i;
				}
			}
			if (overlay >= 0 && guard < 0 && code[i] instanceof JumpInsnNode jump && jump.getOpcode() == Opcodes.IFNULL) {
				guard = i;
			}
		}
		assertTrue(firstTypeTest >= 0 && firstTypeTest < firstCall, "the feature's type is tested before any call");
		// The seven covered feature classes, each tested before any call (the guard never runs in the game for a class left out), then the game's own levels.
		assertEquals(List.of(Type.getInternalName(net.minecraft.world.level.levelgen.feature.TreeFeature.class),
			Type.getInternalName(net.minecraft.world.level.levelgen.feature.AbstractHugeMushroomFeature.class),
			Type.getInternalName(net.minecraft.world.level.levelgen.feature.BlockBlobFeature.class),
			Type.getInternalName(net.minecraft.world.level.levelgen.feature.UnderwaterMagmaFeature.class),
			Type.getInternalName(net.minecraft.world.level.levelgen.feature.IcebergFeature.class),
			Type.getInternalName(net.minecraft.world.level.levelgen.feature.LakeFeature.class),
			Type.getInternalName(net.minecraft.world.level.levelgen.feature.SpringFeature.class),
			Type.getInternalName(net.minecraft.server.level.WorldGenRegion.class), Type.getInternalName(net.minecraft.server.level.ServerLevel.class)), typesBeforeAnyCall);
		assertTrue(overlay >= 0 && guard > overlay && refuse > guard, "FluvialFeatureGuard is reached only past the overlay null check");
		// The features that are known by identity, before any call as well.
		int first = firstCall;
		assertEquals(List.of("ICE_SPIKE", "DISK", "FEATURE"), java.util.stream.IntStream.range(0, first).mapToObj(i -> code[i])
			.filter(node -> node.getOpcode() == Opcodes.GETSTATIC).map(node -> ((org.objectweb.asm.tree.FieldInsnNode) node).name).toList());
		for (String field : List.of("feature", "config")) {
			assertNotNull(ConfiguredFeature.class.getDeclaredField(field), "the record has the shadowed field " + field);
			assertTrue(mixin.fields.stream().anyMatch(f -> f.name.equals(field)), "shadow " + field);
		}
		try (InputStream input = FluvialFeatureHookShapeTest.class.getResourceAsStream("/reterraforged-common.mixins.json")) {
			assertTrue(new String(input.readAllBytes(), StandardCharsets.UTF_8).contains("\"MixinConfiguredFeature\""));
		}
	}

	@Test
	void aTreeInALevelThatIsNotTheGamesOwnIsPlacedWithoutAskingTheLevel() throws Exception {
		raccoonman.reterraforged.world.worldgen.TestContexts.bootstrapMinecraft();
		var type = net.minecraft.world.level.WorldGenLevel.class;
		var farView = java.lang.reflect.Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] { type }, (proxy, method, args) -> {
			throw new UnsupportedOperationException(method.getName());
		});
		var mixin = new MixinConfiguredFeature();
		var feature = MixinConfiguredFeature.class.getDeclaredField("feature");
		feature.setAccessible(true);
		feature.set(mixin, net.minecraft.world.level.levelgen.feature.Feature.TREE);
		Method hook = Arrays.stream(MixinConfiguredFeature.class.getDeclaredMethods()).filter(m -> m.getName().equals("reterraforged$keepTrunksAndRocksOutOfRivers"))
			.findFirst().orElseThrow();
		hook.setAccessible(true);
		var callback = new org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable<Boolean>("place", true);
		hook.invoke(mixin, farView, null, null, net.minecraft.core.BlockPos.ZERO, callback);
		assertTrue(!callback.isCancelled(), "the tree is placed");
	}

	@Test
	void waterPlantsTakeTheWaterOfALevelThatIsNotTheGamesOwnAsItIs() throws Exception {
		raccoonman.reterraforged.world.worldgen.TestContexts.bootstrapMinecraft();
		var type = net.minecraft.world.level.WorldGenLevel.class;
		var farView = java.lang.reflect.Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] { type }, (proxy, method, args) -> {
			throw new UnsupportedOperationException(method.getName());
		});
		var water = net.minecraft.world.level.block.Blocks.WATER.defaultBlockState();
		com.llamalad7.mixinextras.injector.wrapoperation.Operation<net.minecraft.world.level.block.state.BlockState> original = arguments -> water;
		Method hook = Arrays.stream(MixinWaterPlantFeature.class.getDeclaredMethods()).filter(m -> m.getName().equals("reterraforged$stillWaterOnly"))
			.findFirst().orElseThrow();
		hook.setAccessible(true);
		assertEquals(water, hook.invoke(new MixinWaterPlantFeature(), farView, net.minecraft.core.BlockPos.ZERO, original));
	}

	@Test
	void simpleBlocksAreCheckedAtTheSurvivalCallAfterTheProviderDraw() throws Exception {
		ClassNode mixin = FluvialCarverHookShapeTest.read("/raccoonman/reterraforged/mixin/MixinSimpleBlockFeature.class");
		ClassNode game = FluvialCarverHookShapeTest.read("/net/minecraft/world/level/levelgen/feature/SimpleBlockFeature.class");
		var targets = FluvialCarverHookShapeTest.find(mixin.visibleAnnotations, mixin.invisibleAnnotations, "Lorg/spongepowered/asm/mixin/Mixin;");
		assertEquals(List.of(Type.getObjectType(game.name)), FluvialCarverHookShapeTest.value(targets, "value"));
		var hook = mixin.methods.stream().filter(m -> m.name.equals("reterraforged$keepIceLakesClear")).findFirst().orElseThrow();
		var wrap = FluvialCarverHookShapeTest.find(hook.visibleAnnotations, hook.invisibleAnnotations,
			"Lcom/llamalad7/mixinextras/injector/wrapoperation/WrapOperation;");
		assertEquals(0, FluvialCarverHookShapeTest.value(wrap, "require"));
		assertEquals(0, FluvialCarverHookShapeTest.value(wrap, "expect"));
		assertEquals(List.of("place"), FluvialCarverHookShapeTest.value(wrap, "method"));
		var at = (AnnotationNode) ((List<?>) FluvialCarverHookShapeTest.value(wrap, "at")).get(0);
		assertEquals("INVOKE", FluvialCarverHookShapeTest.value(at, "value"));
		String target = (String) FluvialCarverHookShapeTest.value(at, "target");
		assertEquals("Lnet/minecraft/world/level/block/state/BlockState;canSurvive(Lnet/minecraft/world/level/LevelReader;Lnet/minecraft/core/BlockPos;)Z", target);
		assertEquals("(Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/LevelReader;Lnet/minecraft/core/BlockPos;"
			+ "Lcom/llamalad7/mixinextras/injector/wrapoperation/Operation;)Z", hook.desc);
		var place = game.methods.stream().filter(m -> m.name.equals("place")).findFirst().orElseThrow();
		int draws = 0, checks = 0;
		for (var instruction : place.instructions) {
			if (instruction instanceof MethodInsnNode call) {
				if (call.name.equals("getState")) draws++;
				if (target.equals("L" + call.owner + ";" + call.name + call.desc)) {
					assertEquals(1, draws);
					checks++;
				}
			}
		}
		assertEquals(1, checks);
		var calls = Arrays.stream(hook.instructions.toArray()).filter(MethodInsnNode.class::isInstance).map(MethodInsnNode.class::cast)
			.filter(m -> m.owner.equals(GUARD) || m.name.equals("call") || m.name.equals("getState") || m.name.equals("randomState"))
			.map(m -> m.name).toList();
		assertEquals(List.of("call", "aquaticPlant", "randomState", "iceLake", "refusesPlant"), calls);
		try (var config = getClass().getResourceAsStream("/reterraforged-common.mixins.json")) {
			assertTrue(new String(config.readAllBytes(), StandardCharsets.UTF_8).contains("\"MixinSimpleBlockFeature\""));
		}
	}

	@Test
	void aReplacedSimpleBlockPlacementLoadsAndReportsTheMissingCallOnce() throws Exception {
		var game = FluvialCarverHookShapeTest.read("/net/minecraft/world/level/levelgen/feature/SimpleBlockFeature.class");
		var place = game.methods.stream().filter(m -> m.name.equals("place")).findFirst().orElseThrow();
		place.instructions.clear();
		place.tryCatchBlocks.clear();
		place.localVariables = null;
		place.instructions.add(new org.objectweb.asm.tree.InsnNode(Opcodes.ICONST_0));
		place.instructions.add(new org.objectweb.asm.tree.InsnNode(Opcodes.IRETURN));
		var writer = new org.objectweb.asm.ClassWriter(org.objectweb.asm.ClassWriter.COMPUTE_MAXS);
		game.accept(writer);
		class Replacement extends ClassLoader {
			Replacement() { super(FluvialFeatureHookShapeTest.class.getClassLoader()); }
			Class<?> load(byte[] bytes) {
				var type = defineClass(null, bytes, 0, bytes.length);
				resolveClass(type);
				return type;
			}
		}
		assertEquals(game.name.replace('/', '.'), new Replacement().load(writer.toByteArray()).getName());

		// Exercise the real return handler independently of the game launcher.
		var mixin = FluvialCarverHookShapeTest.read("/raccoonman/reterraforged/mixin/MixinSimpleBlockFeature.class");
		var handler = mixin.methods.stream().filter(m -> m.name.equals("reterraforged$reportMissingSurvival")).findFirst().orElseThrow();
		var report = FluvialCarverHookShapeTest.find(handler.visibleAnnotations, handler.invisibleAnnotations,
			"Lcom/llamalad7/mixinextras/injector/ModifyReturnValue;");
		assertEquals(List.of("place"), FluvialCarverHookShapeTest.value(report, "method"));
		assertEquals(0, FluvialCarverHookShapeTest.value(report, "require"));
		var copy = new org.objectweb.asm.ClassWriter(0);
		mixin.accept(copy);
		var type = new Replacement().load(copy.toByteArray());
		var constructor = type.getDeclaredConstructor();
		constructor.setAccessible(true);
		var instance = constructor.newInstance();
		var returned = type.getDeclaredMethod(handler.name, boolean.class);
		returned.setAccessible(true);
		var warnings = new ArrayList<String>();
		var logger = (org.apache.logging.log4j.core.Logger) org.apache.logging.log4j.LogManager.getLogger(type);
		var previous = logger.getLevel();
		var capture = new org.apache.logging.log4j.core.appender.AbstractAppender("IceLakeHook", null, null, true,
				org.apache.logging.log4j.core.config.Property.EMPTY_ARRAY) {
			@Override public void append(org.apache.logging.log4j.core.LogEvent event) {
				warnings.add(event.getMessage().getFormattedMessage());
			}
		};
		capture.start();
		logger.addAppender(capture);
		try {
			logger.setLevel(org.apache.logging.log4j.Level.WARN);
			assertEquals(false, returned.invoke(instance, false));
			assertEquals(true, returned.invoke(instance, true));
			assertEquals(1, warnings.size());
			assertTrue(warnings.getFirst().contains("hook unavailable: ice lake plants -> SimpleBlockFeature.place"));
		} finally {
			logger.setLevel(previous);
			logger.removeAppender(capture);
			capture.stop();
		}
	}

	// The water plants' hook: one wrap (MixinExtras WrapOperation, which chains with other mods' wraps where a redirect would conflict)
	// of WorldGenLevel.getBlockState in place, on SeagrassFeature and KelpFeature; its handler takes the call's receiver and argument
	// and the Operation, calls the operation first, and reaches the guard only past a block test and a null check of the overlay.
	@Test
	void theWaterPlantWrapIsGuardedByABlockTestAndTheOverlay() throws Exception {
		ClassNode mixin = FluvialCarverHookShapeTest.read("/raccoonman/reterraforged/mixin/MixinWaterPlantFeature.class");
		AnnotationNode targets = mixin.invisibleAnnotations.stream().filter(a -> a.desc.equals("Lorg/spongepowered/asm/mixin/Mixin;")).findFirst().orElseThrow();
		assertEquals(List.of(Type.getType(net.minecraft.world.level.levelgen.feature.SeagrassFeature.class), Type.getType(net.minecraft.world.level.levelgen.feature.KelpFeature.class)),
			FluvialCarverHookShapeTest.value(targets, "value"));
		List<MethodNode> hooks = new ArrayList<>();
		AnnotationNode wrap = null;
		for (MethodNode method : mixin.methods) {
			for (AnnotationNode annotation : method.visibleAnnotations == null ? List.<AnnotationNode>of() : method.visibleAnnotations) {
				assertTrue(!annotation.desc.equals("Lorg/spongepowered/asm/mixin/injection/Redirect;"), "no redirect");
				if (annotation.desc.equals("Lcom/llamalad7/mixinextras/injector/wrapoperation/WrapOperation;")) {
					hooks.add(method);
					wrap = annotation;
				}
			}
		}
		assertEquals(1, hooks.size(), "one wrap");
		assertEquals(List.of("place"), FluvialCarverHookShapeTest.value(wrap, "method"));
		List<?> ats = (List<?>) FluvialCarverHookShapeTest.value(wrap, "at");
		assertEquals(1, ats.size());
		AnnotationNode at = (AnnotationNode) ats.get(0);
		assertEquals("INVOKE", FluvialCarverHookShapeTest.value(at, "value"));
		assertEquals("Lnet/minecraft/world/level/WorldGenLevel;getBlockState(Lnet/minecraft/core/BlockPos;)Lnet/minecraft/world/level/block/state/BlockState;",
			FluvialCarverHookShapeTest.value(at, "target"));
		assertEquals("(Lnet/minecraft/world/level/WorldGenLevel;Lnet/minecraft/core/BlockPos;Lcom/llamalad7/mixinextras/injector/wrapoperation/Operation;)"
			+ "Lnet/minecraft/world/level/block/state/BlockState;", hooks.get(0).desc);
		int overlay = -1, guard = -1, call = -1, firstJump = -1, firstRandomState = -1, original = -1;
		AbstractInsnNode[] code = hooks.get(0).instructions.toArray();
		for (int i = 0; i < code.length; i++) {
			if (code[i] instanceof MethodInsnNode invoke) {
				if (original < 0 && invoke.owner.equals("com/llamalad7/mixinextras/injector/wrapoperation/Operation") && invoke.name.equals("call")) {
					original = i;
				}
				if (invoke.name.equals("randomState") && firstRandomState < 0) {
					firstRandomState = i;
				}
				if (invoke.name.equals("fluvialOverlay")) {
					overlay = i;
				}
				if (invoke.owner.equals(GUARD) && invoke.name.equals("hidesFlowingWater")) {
					call = i;
				}
			}
			if (firstJump < 0 && code[i] instanceof JumpInsnNode) {
				firstJump = i;
			}
			if (overlay >= 0 && guard < 0 && code[i] instanceof JumpInsnNode jump && jump.getOpcode() == Opcodes.IFNULL) {
				guard = i;
			}
		}
		assertTrue(original >= 0 && original < firstJump, "the wrapped call runs first, once, before any test");
		assertEquals(1, Arrays.stream(code).filter(i -> i instanceof MethodInsnNode m && m.name.equals("call")).count(), "the wrapped call runs once");
		assertTrue(firstJump >= 0 && firstJump < firstRandomState, "the block test comes before the chunk source is asked");
		assertTrue(overlay >= 0 && guard > overlay && call > guard, "FluvialFeatureGuard is reached only past the overlay null check");
		try (InputStream input = FluvialFeatureHookShapeTest.class.getResourceAsStream("/reterraforged-common.mixins.json")) {
			String config = new String(input.readAllBytes(), StandardCharsets.UTF_8);
			assertTrue(config.contains("\"MixinWaterPlantFeature\"") && config.contains("\"MixinChunkAccess\""));
		}
	}
}
