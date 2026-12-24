package raccoonman.reterraforged.mixin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.MethodInsnNode;

import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.server.Bootstrap;
import net.minecraft.util.RandomSource;
import net.minecraft.util.valueproviders.ConstantFloat;
import net.minecraft.util.valueproviders.ConstantInt;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.status.ChunkPyramid;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.feature.Feature;
import net.minecraft.world.level.levelgen.feature.FeaturePlaceContext;
import net.minecraft.world.level.levelgen.feature.configurations.LargeDripstoneConfiguration;

class LargeDripstonePlacementTest {

	private static final String MIXIN = "/raccoonman/reterraforged/mixin/MixinLargeDripstone.class";
	private static final String NATIVE_LOOP = "net/minecraft/world/level/levelgen/feature/LargeDripstoneFeature$LargeDripstone";
	private static final String SET_BLOCK = "(Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;I)Z";
	private static final ChunkPos CENTER = new ChunkPos(1366, 1111);
	private static final BlockPos ORIGIN = new BlockPos(CENTER.getBlockX(3), -8, CENTER.getBlockZ(6));
	private static final int FLOOR = -35;
	private static final int CEILING = 19;
	private static Method outsideWriteRadius;

	@BeforeAll
	static void bootstrap() throws ReflectiveOperationException {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
		outsideWriteRadius = MixinLargeDripstone.class.getDeclaredMethod("reterraforged$isOutsideWriteRadius",
			ChunkPos.class, int.class, BlockPos.class);
		assertTrue(Modifier.isPrivate(outsideWriteRadius.getModifiers()), "Mixin application requires this static helper to be private");
		outsideWriteRadius.setAccessible(true);
	}

	@Test
	void realLoopClipsWindBentTargetsAtGeneratingChunkBoundary() {
		Cave unguardedMutant = place(false, false, 0.3F);
		assertFalse(unguardedMutant.rejected.isEmpty(), "removing the pre-write clip calls setBlock in a far chunk");
		assertTrue(unguardedMutant.rejected.stream().allMatch(pos -> new ChunkPos(pos).x == 1364 && pos.getY() > FLOOR && pos.getY() < ORIGIN.getY()),
			"the upward stalagmite reaches the same outer chunk and depth band as the reported spill");
		assertTrue(unguardedMutant.written.stream().anyMatch(pos -> new ChunkPos(pos).x == 1365), "legal neighboring chunks still receive dripstone");
		assertFalse(unguardedMutant.written.isEmpty());

		Cave guarded = place(true, false, 0.3F);
		assertTrue(guarded.rejected.isEmpty());
		assertEquals(unguardedMutant.rejected, guarded.clipped, "only targets refused by the region are removed from the footprint");
		assertEquals(unguardedMutant.written, guarded.written, "the accepted block writes and their order stay identical");

		Cave straight = place(false, false, 0.0F);
		assertTrue(straight.rejected.isEmpty(), "the same radius on a straight column stays inside the write radius");
		assertFalse(straight.written.isEmpty());
	}

	@Test
	void solidFarTargetsSuppressTheWitnessWithoutChangingTheStage() {
		Cave cave = place(false, true, 0.3F);
		assertTrue(cave.rejected.isEmpty(), "the native replaceability check rejects solid targets with the same origin, stage and wind");
		assertFalse(cave.written.isEmpty());
	}

	@Test
	void clipsTheNativePostWindWriteAndIsRegistered() throws Exception {
		var nativeClass = FluvialCarverHookShapeTest.read('/' + NATIVE_LOOP + ".class");
		var nativeLoop = nativeClass.methods.stream().filter(method -> method.name.equals("placeBlocks")).findFirst().orElseThrow();
		List<MethodInsnNode> calls = new ArrayList<>();
		for (var instruction : nativeLoop.instructions) {
			if (instruction instanceof MethodInsnNode call) {
				calls.add(call);
			}
		}
		var writes = calls.stream().filter(call -> call.owner.equals("net/minecraft/world/level/WorldGenLevel") && call.name.equals("setBlock") && call.desc.equals(SET_BLOCK)).toList();
		assertEquals(1, writes.size());
		var wind = calls.stream().filter(call -> call.owner.endsWith("$WindOffsetter") && call.name.equals("offset")).findFirst().orElseThrow();
		assertTrue(calls.indexOf(wind) < calls.indexOf(writes.getFirst()));

		var mixin = FluvialCarverHookShapeTest.read(MIXIN);
		var target = FluvialCarverHookShapeTest.find(mixin.visibleAnnotations, mixin.invisibleAnnotations, "Lorg/spongepowered/asm/mixin/Mixin;");
		assertEquals(List.of(NATIVE_LOOP.replace('/', '.')), FluvialCarverHookShapeTest.value(target, "targets"));
		var handler = mixin.methods.stream().filter(method -> method.name.equals("reterraforged$clipLargeDripstone")).findFirst().orElseThrow();
		var wrap = FluvialCarverHookShapeTest.find(handler.visibleAnnotations, handler.invisibleAnnotations,
			"Lcom/llamalad7/mixinextras/injector/wrapoperation/WrapOperation;");
		assertEquals(List.of(nativeLoop.name), FluvialCarverHookShapeTest.value(wrap, "method"));
		var at = (AnnotationNode) ((List<?>) FluvialCarverHookShapeTest.value(wrap, "at")).getFirst();
		assertEquals("INVOKE", FluvialCarverHookShapeTest.value(at, "value"));
		assertEquals("L" + writes.getFirst().owner + ";setBlock" + SET_BLOCK, FluvialCarverHookShapeTest.value(at, "target"));
		List<String> handlerCalls = new ArrayList<>();
		for (var instruction : handler.instructions) {
			if (instruction instanceof MethodInsnNode call) {
				handlerCalls.add(call.name);
			}
		}
		assertEquals(List.of("reterraforged$getGeneratingStep", "blockStateWriteRadius", "getCenter", "reterraforged$isOutsideWriteRadius", "getLevel",
			"getChunkSource", "randomState", "generatorContext", "fluvialOverlay", "valueOf", "call", "booleanValue"), handlerCalls);
		try (var config = LargeDripstonePlacementTest.class.getResourceAsStream("/reterraforged-common.mixins.json")) {
			assertNotNull(config);
			String json = new String(config.readAllBytes(), StandardCharsets.UTF_8);
			assertTrue(json.contains("\"MixinLargeDripstone\""));
			assertTrue(json.contains("\"WorldGenRegionAccessor\""));
		}
	}

	private static Cave place(boolean clip, boolean solidFarTargets, float wind) {
		int radius = ChunkPyramid.GENERATION_PYRAMID.getStepTo(ChunkStatus.FEATURES).blockStateWriteRadius();
		assertEquals(1, radius);
		Cave cave = new Cave(radius, clip, solidFarTargets);
		// Wind bends the base of this stalagmite west of its origin, as in the logged footprint.
		var config = new LargeDripstoneConfiguration(30, ConstantInt.of(16), ConstantFloat.of(2.0F), 0.33F,
			ConstantFloat.of(0.7F), ConstantFloat.of(0.7F), ConstantFloat.of(wind), 4, 0.6F);
		assertTrue(Feature.LARGE_DRIPSTONE.place(new FeaturePlaceContext<>(Optional.empty(), cave.reader(), null, RandomSource.create(34), ORIGIN, config)));
		return cave;
	}

	/** The native feature runs against readable cave blocks and the write radius of its actual FEATURES step. */
	private static final class Cave {
		private final int radius;
		private final boolean clip;
		private final boolean solidFarTargets;
		private final Set<BlockPos> placed = new HashSet<>();
		private final List<BlockPos> written = new ArrayList<>();
		private final List<BlockPos> rejected = new ArrayList<>();
		private final List<BlockPos> clipped = new ArrayList<>();

		Cave(int radius, boolean clip, boolean solidFarTargets) {
			this.radius = radius;
			this.clip = clip;
			this.solidFarTargets = solidFarTargets;
		}

		@SuppressWarnings("unchecked")
		WorldGenLevel reader() {
			return (WorldGenLevel) Proxy.newProxyInstance(WorldGenLevel.class.getClassLoader(), new Class<?>[] { WorldGenLevel.class },
				(proxy, method, args) -> switch (method.getName()) {
					case "isStateAtPosition" -> ((Predicate<BlockState>) args[1]).test(this.state((BlockPos) args[0]));
					case "getBlockState" -> this.state((BlockPos) args[0]);
					case "getHeight" -> 64;
					case "setBlock" -> this.attempt((BlockPos) args[0], (BlockState) args[1]);
					default -> throw new AssertionError(method);
				});
		}

		private BlockState state(BlockPos pos) {
			if (pos.getY() <= FLOOR || pos.getY() >= CEILING || this.placed.contains(pos) || this.solidFarTargets && this.nativeRejects(pos)) {
				return Blocks.DRIPSTONE_BLOCK.defaultBlockState();
			}
			return Blocks.CAVE_AIR.defaultBlockState();
		}

		private boolean attempt(BlockPos target, BlockState state) throws ReflectiveOperationException {
			BlockPos pos = target.immutable();
			if (this.clip && (boolean) outsideWriteRadius.invoke(null, CENTER, this.radius, pos)) {
				this.clipped.add(pos);
				return false;
			}
			if (this.nativeRejects(pos)) {
				this.rejected.add(pos);
				return false;
			}
			assertTrue(state.is(Blocks.DRIPSTONE_BLOCK));
			this.placed.add(pos);
			this.written.add(pos);
			return true;
		}

		private boolean nativeRejects(BlockPos pos) {
			ChunkPos chunk = new ChunkPos(pos);
			return Math.abs(chunk.x - CENTER.x) > this.radius || Math.abs(chunk.z - CENTER.z) > this.radius;
		}
	}
}
