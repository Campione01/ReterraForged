package raccoonman.reterraforged.mixin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.storage.ChunkSerializer;
import raccoonman.reterraforged.world.worldgen.surface.fluvial.FluvialFreezeProtection;

class FluvialFreezeHookShapeTest {
	private static final String BIOME = Type.getInternalName(Biome.class);
	private static final String FREEZE = "(Lnet/minecraft/world/level/LevelReader;Lnet/minecraft/core/BlockPos;Z)Z";
	private static final String FREEZE_EDGE = "(Lnet/minecraft/world/level/LevelReader;Lnet/minecraft/core/BlockPos;)Z";
	private static final String PROTECTION = Type.getInternalName(FluvialFreezeProtection.class);

	@Test
	void generationAndWeatherReachTheSameFreezeHookAndStillApplySnow() throws Exception {
		var biome = FluvialCarverHookShapeTest.read("/" + BIOME + ".class");
		var edge = biome.methods.stream().filter(m -> m.name.equals("shouldFreeze") && m.desc.equals(FREEZE_EDGE)).findFirst().orElseThrow();
		assertTrue(calls(edge, "shouldFreeze", FREEZE));
		var feature = FluvialCarverHookShapeTest.read("/net/minecraft/world/level/levelgen/feature/SnowAndFreezeFeature.class");
		var place = feature.methods.stream().filter(m -> m.name.equals("place")).findFirst().orElseThrow();
		assertTrue(calls(place, "shouldFreeze", FREEZE));
		assertTrue(calls(place, "shouldSnow", FREEZE_EDGE));
		var server = FluvialCarverHookShapeTest.read("/net/minecraft/server/level/ServerLevel.class");
		var tick = server.methods.stream().filter(m -> m.name.equals("tickPrecipitation")).findFirst().orElseThrow();
		assertTrue(calls(tick, "shouldFreeze", FREEZE_EDGE));
		assertTrue(calls(tick, "shouldSnow", FREEZE_EDGE));
		assertTrue(WorldGenLevel.class.isAssignableFrom(ServerLevel.class));

		var mixin = FluvialCarverHookShapeTest.read("/raccoonman/reterraforged/mixin/MixinBiome.class");
		var target = FluvialCarverHookShapeTest.find(mixin.visibleAnnotations, mixin.invisibleAnnotations, "Lorg/spongepowered/asm/mixin/Mixin;");
		assertEquals(List.of(Type.getType(Biome.class)), FluvialCarverHookShapeTest.value(target, "value"));
		var hook = mixin.methods.stream().filter(m -> m.name.equals("reterraforged$keepFluvialWaterLiquid")).findFirst().orElseThrow();
		var annotation = FluvialCarverHookShapeTest.find(hook.visibleAnnotations, hook.invisibleAnnotations,
			"Lcom/llamalad7/mixinextras/injector/ModifyReturnValue;");
		assertEquals(List.of("shouldFreeze" + FREEZE), FluvialCarverHookShapeTest.value(annotation, "method"));
		var at = (AnnotationNode) ((List<?>) FluvialCarverHookShapeTest.value(annotation, "at")).get(0);
		assertEquals("RETURN", FluvialCarverHookShapeTest.value(at, "value"));
		try (var input = FluvialFreezeHookShapeTest.class.getResourceAsStream("/reterraforged-common.mixins.json")) {
			assertTrue(new String(input.readAllBytes(), StandardCharsets.UTF_8).contains("\"MixinBiome\""), "unregistered-hook mutant lets vanilla refreeze");
		}
	}

	@Test
	void freezeProvenanceHooksCoverPromotionSerializationAndActualBlockStorage() throws Exception {
		String mixinPath = "/raccoonman/reterraforged/mixin/";
		var access = FluvialCarverHookShapeTest.read(mixinPath + "MixinChunkAccess.class");
		assertEquals(List.of(Type.getType(ChunkAccess.class)), targets(access));
		assertTrue(access.interfaces.contains(Type.getInternalName(FluvialFreezeProtection.Slot.class)));

		var promotion = FluvialCarverHookShapeTest.read(mixinPath + "MixinFluvialChunkPromotion.class");
		assertEquals(List.of(Type.getType(LevelChunk.class)), targets(promotion));
		var transfer = inject(promotion, "reterraforged$copyFluvialFreezeProtection");
		String constructor = "<init>" + Type.getConstructorDescriptor(
			LevelChunk.class.getDeclaredConstructor(ServerLevel.class, ProtoChunk.class, LevelChunk.PostLoadProcessor.class));
		assertEquals(List.of(constructor), transfer.selectors());
		assertEquals("RETURN", FluvialCarverHookShapeTest.value(transfer.at(), "value"));
		assertTrue(callsProtection(transfer.hook(), "copy"));

		var serializer = FluvialCarverHookShapeTest.read(mixinPath + "MixinChunkSerializer.class");
		assertEquals(List.of(Type.getType(ChunkSerializer.class)), targets(serializer));
		var load = inject(serializer, "reterraforged$loadFluvialFreezeProtection");
		var save = inject(serializer, "reterraforged$saveFluvialFreezeProtection");
		assertEquals(List.of("read"), load.selectors());
		assertEquals(List.of("write"), save.selectors());
		assertEquals("RETURN", FluvialCarverHookShapeTest.value(load.at(), "value"));
		assertEquals("RETURN", FluvialCarverHookShapeTest.value(save.at(), "value"));
		assertTrue(callsProtection(load.hook(), "read") && callsProtection(save.hook(), "write"));

		var mutation = FluvialCarverHookShapeTest.read(mixinPath + "MixinFluvialChunkWater.class");
		assertEquals(List.of(Type.getType(LevelChunk.class), Type.getType(ProtoChunk.class)), targets(mutation));
		var discard = inject(mutation, "reterraforged$forgetReplacedFluvialWater");
		assertEquals(List.of("setBlockState"), discard.selectors());
		assertEquals("INVOKE", FluvialCarverHookShapeTest.value(discard.at(), "value"));
		assertEquals("AFTER", ((String[]) FluvialCarverHookShapeTest.value(discard.at(), "shift"))[1]);
		String sectionWrite = (String) FluvialCarverHookShapeTest.value(discard.at(), "target");
		for (Class<?> target : List.of(LevelChunk.class, ProtoChunk.class)) {
			var bytecode = FluvialCarverHookShapeTest.read("/" + Type.getInternalName(target) + ".class");
			assertEquals(1, bytecode.methods.stream().filter(method -> method.name.equals("setBlockState"))
				.flatMap(method -> Arrays.stream(method.instructions.toArray()))
				.filter(i -> i instanceof MethodInsnNode call && sectionWrite.equals("L" + call.owner + ";" + call.name + call.desc)).count());
		}
		assertTrue(callsProtection(discard.hook(), "discard"));

		try (var input = FluvialFreezeHookShapeTest.class.getResourceAsStream("/reterraforged-common.mixins.json")) {
			String config = new String(input.readAllBytes(), StandardCharsets.UTF_8);
			for (String name : List.of("MixinChunkAccess", "MixinFluvialChunkPromotion", "MixinChunkSerializer", "MixinFluvialChunkWater")) {
				assertTrue(config.contains("\"" + name + "\""), name);
			}
		}
	}

	private static Object targets(org.objectweb.asm.tree.ClassNode mixin) {
		var annotation = FluvialCarverHookShapeTest.find(mixin.visibleAnnotations, mixin.invisibleAnnotations, "Lorg/spongepowered/asm/mixin/Mixin;");
		return FluvialCarverHookShapeTest.value(annotation, "value");
	}

	private static InjectHook inject(org.objectweb.asm.tree.ClassNode mixin, String name) {
		MethodNode hook = mixin.methods.stream().filter(m -> m.name.equals(name)).findFirst().orElseThrow();
		var annotation = FluvialCarverHookShapeTest.find(hook.visibleAnnotations, hook.invisibleAnnotations, "Lorg/spongepowered/asm/mixin/injection/Inject;");
		return new InjectHook(hook, (List<?>) FluvialCarverHookShapeTest.value(annotation, "method"),
			(AnnotationNode) ((List<?>) FluvialCarverHookShapeTest.value(annotation, "at")).get(0));
	}

	private static boolean callsProtection(MethodNode method, String name) {
		return Arrays.stream(method.instructions.toArray()).anyMatch(instruction -> instruction instanceof MethodInsnNode call
			&& call.owner.equals(PROTECTION) && call.name.equals(name));
	}

	private record InjectHook(MethodNode hook, List<?> selectors, AnnotationNode at) {
	}

	private static boolean calls(MethodNode method, String name, String descriptor) {
		return Arrays.stream(method.instructions.toArray()).anyMatch(instruction -> instruction instanceof MethodInsnNode call
			&& call.owner.equals(BIOME) && call.name.equals(name) && call.desc.equals(descriptor));
	}
}
