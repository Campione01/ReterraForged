package raccoonman.reterraforged.world.worldgen.feature.placement;

import static org.junit.jupiter.api.Assertions.*;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.Logger;
import org.apache.logging.log4j.core.appender.AbstractAppender;
import org.apache.logging.log4j.core.config.Property;
import org.junit.jupiter.api.Test;

import com.mojang.serialization.Lifecycle;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.RegistrationInfo;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.data.worldgen.placement.OrePlacements;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.repository.KnownPack;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.biome.FixedBiomeSource;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.NoiseSettings;
import net.minecraft.world.level.levelgen.WorldGenerationContext;
import net.minecraft.world.level.levelgen.heightproviders.HeightProvider;
import net.minecraft.world.level.levelgen.heightproviders.HeightProviderType;
import net.minecraft.world.level.levelgen.placement.HeightRangePlacement;
import net.minecraft.world.level.levelgen.placement.PlacedFeature;
import net.minecraft.world.level.levelgen.placement.PlacementContext;
import net.minecraft.world.level.levelgen.placement.PlacementModifier;
import raccoonman.reterraforged.RTFCommon;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldHeight;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldRules;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;

class DynamicFeaturePlacementTest {
	@Test
	void plansFollowTheirContextAndOnlyRegisteredIdentitiesAreAdapted() {
		TestContexts.bootstrapMinecraft();
		var registries = VanillaRegistries.createLookup();
		var coal = registries.lookupOrThrow(Registries.PLACED_FEATURE).getOrThrow(OrePlacements.ORE_COAL_UPPER).value();
		var copy = new PlacedFeature(coal.feature(), coal.placement());
		assertEquals(coal, copy);
		var features = new MappedRegistry<>(Registries.PLACED_FEATURE, Lifecycle.stable());
		features.register(OrePlacements.ORE_COAL_UPPER, coal, new RegistrationInfo(Optional.of(KnownPack.vanilla("core")), Lifecycle.stable()));
		var access = new RegistryAccess.ImmutableRegistryAccess(List.of(features.freeze()));
		var reads = new AtomicInteger();
		var tall = placement(registries, access, reads, coal, 1088);
		var ordinary = placement(registries, access, reads, coal, 384);
		var original = coal.placement();
		assertSame(original, DynamicFeaturePlacement.modifiers(coal, original, tall, null));
		var oldWorld = generator(WorldRules.FEATURE_HEIGHTS - 1);
		try {
			assertSame(original, DynamicFeaturePlacement.modifiers(coal, original, tall, oldWorld));
		} finally {
			oldWorld.close();
		}
		var current = generator(WorldRules.FEATURE_HEIGHTS);
		var standard = generator(WorldRules.FEATURE_HEIGHTS);
		var plans = current.featurePlacements();
		try {
			assertSame(original, DynamicFeaturePlacement.modifiers(coal, original, ordinary, standard));
			assertEquals(0, reads.get());
			assertSame(original, DynamicFeaturePlacement.modifiers(copy, original, tall, current));
			assertSame(original, DynamicFeaturePlacement.modifiers(copy, original, tall, current));
			assertEquals(1, reads.get());
			var changed = DynamicFeaturePlacement.modifiers(coal, original, tall, current);
			assertNotSame(original, changed);
			assertSame(changed, DynamicFeaturePlacement.modifiers(coal, original, tall, current));
			assertEquals(2, reads.get());
			assertNotSame(plans, standard.featurePlacements());
		} finally {
			current.close();
			standard.close();
		}
		assertNotSame(plans, current.featurePlacements());
	}

	@Test
	void upperCoalKeepsVanillaDrawsWhenOnlyAirRaisesTheTop() {
		TestContexts.bootstrapMinecraft();
		var registries = VanillaRegistries.createLookup();
		var coal = registries.lookupOrThrow(Registries.PLACED_FEATURE).getOrThrow(OrePlacements.ORE_COAL_UPPER).value();
		var features = new MappedRegistry<>(Registries.PLACED_FEATURE, Lifecycle.stable());
		features.register(OrePlacements.ORE_COAL_UPPER, coal, new RegistrationInfo(Optional.of(KnownPack.vanilla("core")), Lifecycle.stable()));
		var access = new RegistryAccess.ImmutableRegistryAccess(List.of(features.freeze()));
		var reads = new AtomicInteger();
		var preset = TestContexts.withRules(TestContexts.preset(), WorldRules.EXTRA_AIR);
		var world = preset.world().properties;
		world.worldHeight = 320;
		world.worldDepth = 64;
		world.seaLevel = 63;
		world.airSections = 4;
		var ordinary = placement(registries, access, reads, coal, world.worldDepth + WorldHeight.ground(world));
		var raised = placement(registries, access, reads, coal, WorldHeight.span(world));
		var generator = GeneratorContext.makeUncached(preset, TestContexts.noise(preset), 1, TestContexts.TILE_SIZE, 1, TestContexts.BATCH_COUNT);
		try {
			var adjusted = DynamicFeaturePlacement.modifiers(coal, coal.placement(), raised, generator);
			var vanilla = RandomSource.create(23);
			var withAir = RandomSource.create(23);
			var expected = beforeBiome(coal.placement(), ordinary, vanilla);
			assertFalse(expected.isEmpty());
			assertEquals(expected, beforeBiome(adjusted, raised, withAir));
			assertEquals(vanilla.nextLong(), withAir.nextLong());
		} finally {
			generator.close();
		}
	}

	private static List<BlockPos> beforeBiome(List<PlacementModifier> stages, PlacementContext context, RandomSource random) {
		Stream<BlockPos> positions = Stream.of(BlockPos.ZERO);
		for (var stage : stages.subList(0, stages.size() - 1)) {
			positions = positions.flatMap(pos -> stage.getPositions(context, random, pos));
		}
		return positions.toList();
	}

	@Test
	void failedCodecWarnsOnceAndKeepsTheOriginalList() {
		TestContexts.bootstrapMinecraft();
		var registries = VanillaRegistries.createLookup();
		var coal = registries.lookupOrThrow(Registries.PLACED_FEATURE).getOrThrow(OrePlacements.ORE_COAL_UPPER).value();
		var failure = new UnsupportedOperationException("private height provider");
		var height = HeightRangePlacement.of(new HeightProvider() {
			@Override
			public int sample(RandomSource random, WorldGenerationContext context) {
				throw new AssertionError("Planning must not draw a height");
			}

			@Override
			public HeightProviderType<?> getType() {
				throw failure;
			}
		});
		var feature = new PlacedFeature(coal.feature(), List.of(height));
		var key = ResourceKey.create(Registries.PLACED_FEATURE, ResourceLocation.fromNamespaceAndPath("example", "private_ore"));
		var features = new MappedRegistry<>(Registries.PLACED_FEATURE, Lifecycle.stable());
		features.register(key, feature, RegistrationInfo.BUILT_IN);
		var access = new RegistryAccess.ImmutableRegistryAccess(List.of(features.freeze()));
		var reads = new AtomicInteger();
		var placement = placement(registries, access, reads, feature, 1088);
		var warnings = new ArrayList<LogEvent>();
		var logger = (Logger) RTFCommon.LOGGER;
		var previousLevel = logger.getLevel();
		var capture = new AbstractAppender("PlacementWarnings", null, null, true, Property.EMPTY_ARRAY) {
			@Override
			public void append(LogEvent event) {
				if (event.getMessage().getFormattedMessage().contains(key.location().toString())) warnings.add(event.toImmutable());
			}
		};
		var generator = generator(WorldRules.FEATURE_HEIGHTS);
		capture.start();
		logger.addAppender(capture);
		try {
			logger.setLevel(org.apache.logging.log4j.Level.WARN);
			assertSame(feature.placement(), DynamicFeaturePlacement.modifiers(feature, feature.placement(), placement, generator));
			assertSame(feature.placement(), DynamicFeaturePlacement.modifiers(feature, feature.placement(), placement, generator));
			assertEquals(1, reads.get());
			assertEquals(1, warnings.size());
			assertSame(failure, warnings.getFirst().getThrown());
		} finally {
			logger.setLevel(previousLevel);
			logger.removeAppender(capture);
			capture.stop();
			generator.close();
		}
	}

	private static GeneratorContext generator(int rules) {
		var preset = TestContexts.withRules(TestContexts.preset(), rules);
		return GeneratorContext.makeUncached(preset, TestContexts.noise(preset), 1, TestContexts.TILE_SIZE, 1, TestContexts.BATCH_COUNT);
	}

	private static PlacementContext placement(HolderLookup.Provider registries, RegistryAccess access, AtomicInteger reads,
			PlacedFeature feature, int height) {
		var level = (WorldGenLevel) Proxy.newProxyInstance(WorldGenLevel.class.getClassLoader(),
			new Class<?>[]{WorldGenLevel.class}, (proxy, method, args) -> switch (method.getName()) {
				case "getMinBuildHeight" -> -64;
				case "getHeight" -> height;
				case "getMaxBuildHeight" -> height - 64;
				case "registryAccess" -> {
					reads.incrementAndGet();
					yield access;
				}
				default -> throw new AssertionError(method);
			});
		var base = registries.lookupOrThrow(Registries.NOISE_SETTINGS).getOrThrow(NoiseGeneratorSettings.OVERWORLD).value();
		var settings = new NoiseGeneratorSettings(NoiseSettings.create(-64, height, 1, 2), base.defaultBlock(), base.defaultFluid(),
			base.noiseRouter(), base.surfaceRule(), base.spawnTarget(), 63, base.disableMobGeneration(), base.aquifersEnabled(),
			base.oreVeinsEnabled(), base.useLegacyRandomSource());
		var biomes = new FixedBiomeSource(registries.lookupOrThrow(Registries.BIOME).getOrThrow(Biomes.PLAINS));
		return new PlacementContext(level, new NoiseBasedChunkGenerator(biomes, Holder.direct(settings)), Optional.of(feature));
	}
}
