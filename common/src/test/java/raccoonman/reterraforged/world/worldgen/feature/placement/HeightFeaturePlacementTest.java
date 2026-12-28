package raccoonman.reterraforged.world.worldgen.feature.placement;

import static net.minecraft.core.registries.BuiltInRegistries.BLOCK;
import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.parallel.Isolated;

import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import com.mojang.serialization.Lifecycle;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.RegistrationInfo;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.data.worldgen.placement.CavePlacements;
import net.minecraft.data.worldgen.placement.OrePlacements;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.packs.repository.KnownPack;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.TagKey;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.biome.FixedBiomeSource;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.UpgradeData;
import net.minecraft.world.level.levelgen.GenerationStep;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.NoiseSettings;
import net.minecraft.world.level.levelgen.WorldgenRandom;
import net.minecraft.world.level.levelgen.XoroshiroRandomSource;
import net.minecraft.world.level.levelgen.placement.HeightRangePlacement;
import net.minecraft.world.level.levelgen.placement.PlacedFeature;
import net.minecraft.world.level.levelgen.placement.PlacementContext;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldHeight;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldRules;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;

@Isolated
class HeightFeaturePlacementTest {
	private static final int SEED = 42, GROUND = 1024, RAISED = 1216, STONE_TOP = 512;
	private static final List<ChunkPos> CHUNKS = List.of(new ChunkPos(-1, -1), new ChunkPos(0, -1), new ChunkPos(-1, 0), new ChunkPos(0, 0));
	private static RegistryAccess access;
	private static NoiseGeneratorSettings base;

	@BeforeAll
	static void bootstrap() {
		TestContexts.bootstrapMinecraft();
		var vanilla = VanillaRegistries.createLookup();
		base = vanilla.lookupOrThrow(Registries.NOISE_SETTINGS).getOrThrow(NoiseGeneratorSettings.OVERWORLD).value();
		var biomes = new MappedRegistry<>(Registries.BIOME, Lifecycle.stable());
		for (var key : List.of(Biomes.PLAINS, Biomes.LUSH_CAVES)) {
			biomes.register(key, vanilla.lookupOrThrow(Registries.BIOME).getOrThrow(key).value(), RegistrationInfo.BUILT_IN);
		}
		var features = new MappedRegistry<>(Registries.PLACED_FEATURE, Lifecycle.stable());
		var info = new RegistrationInfo(Optional.of(KnownPack.vanilla("core")), Lifecycle.stable());
		for (var key : List.of(OrePlacements.ORE_COAL_UPPER, OrePlacements.ORE_GRAVEL, CavePlacements.LUSH_CAVES_VEGETATION)) {
			features.register(key, vanilla.lookupOrThrow(Registries.PLACED_FEATURE).getOrThrow(key).value(), info);
		}
		access = new RegistryAccess.ImmutableRegistryAccess(List.of(BLOCK, biomes.freeze(), features.freeze()));
	}

	@Test
	@EnabledIfEnvironmentVariable(named = "RTF_HEIGHT_PRESET", matches = ".+")
	void extraAirKeepsTheDrawsAndOreBlocksOfX() throws Exception {
		var original = read("RTF_HEIGHT_PRESET");
		compare("X", TestContexts.withRules(original, WorldRules.LARGE_LANDMASSES), rulesFive(original));
	}

	@Test
	@EnabledIfEnvironmentVariable(named = "RTF_HEIGHT_1216", matches = ".+")
	void theTwoOwnerFilesGiveTheSameDrawsAndOreBlocks() throws Exception {
		compare("owner", TestContexts.withRules(read("RTF_OWNER_PRESET"), WorldRules.LARGE_LANDMASSES), rulesFive(read("RTF_HEIGHT_1216")));
	}

	private static Preset rulesFive(Preset original) {
		var preset = TestContexts.withRules(original.copy(), WorldRules.EXTRA_AIR);
		preset.world().properties.airSections = (RAISED - GROUND) / WorldHeight.STEP;
		return preset;
	}

	private static Preset read(String variable) throws IOException {
		var json = JsonParser.parseString(Files.readString(Path.of(System.getenv(variable))));
		return Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, json).getOrThrow();
	}

	private static void compare(String name, Preset original, Preset raised) throws ReflectiveOperationException {
		assertEquals(GROUND, WorldHeight.get(original.world().properties));
		assertEquals(GROUND, WorldHeight.ground(raised.world().properties));
		assertEquals(RAISED, WorldHeight.get(raised.world().properties));
		// JUnit has no data pack reload. Bind only the host rock and restore both tag names and memberships.
		var tags = MappedRegistry.class.getDeclaredField("tags");
		tags.setAccessible(true);
		var sets = tags.get(BLOCK);
		Map<TagKey<Block>, List<Holder<Block>>> saved = new IdentityHashMap<>();
		BLOCK.getTags().forEach(pair -> saved.put(pair.getFirst(), pair.getSecond().stream().toList()));
		var bound = new IdentityHashMap<>(saved);
		bound.put(BlockTags.STONE_ORE_REPLACEABLES, List.of(Blocks.STONE.builtInRegistryHolder()));
		bound.put(BlockTags.BASE_STONE_OVERWORLD, List.of(Blocks.STONE.builtInRegistryHolder()));
		try {
			BLOCK.bindTags(bound);
			var before = decorate(name, original);
			var after = decorate(name, raised);
			for (var key : before.keySet()) {
				var a = before.get(key);
				var b = after.get(key);
				String label = name + " " + key.location();
				assertIterableEquals(a.draws(), b.draws(), label);
				assertIterableEquals(a.veins(), b.veins(), label);
				assertEquals(a.blocks().size(), b.blocks().size(), label);
				assertTrue(a.blocks().equals(b.blocks()), label);
				assertEquals(a.nextRandom(), b.nextRandom(), label);
			}
		} finally {
			tags.set(BLOCK, sets);
			BLOCK.bindTags(saved);
			assertEquals(saved.size(), BLOCK.getTagNames().count());
			BLOCK.getTags().forEach(pair -> assertEquals(saved.get(pair.getFirst()), pair.getSecond().stream().toList()));
		}
	}

	private record Sample(List<BlockPos> draws, List<BlockPos> veins, Set<BlockPos> blocks, List<Long> nextRandom) {}

	private static Map<ResourceKey<PlacedFeature>, Sample> decorate(String name, Preset preset) {
		var context = GeneratorContext.makeUncached(preset, TestContexts.noise(preset), SEED, TestContexts.TILE_SIZE, 1, TestContexts.BATCH_COUNT, null);
		try {
			return Map.of(OrePlacements.ORE_COAL_UPPER, sample(name, context, OrePlacements.ORE_COAL_UPPER, Blocks.COAL_ORE),
				OrePlacements.ORE_GRAVEL, sample(name, context, OrePlacements.ORE_GRAVEL, Blocks.GRAVEL),
				CavePlacements.LUSH_CAVES_VEGETATION, sample(name, context, CavePlacements.LUSH_CAVES_VEGETATION, null));
		} finally {
			context.close();
		}
	}

	private static Sample sample(String name, GeneratorContext context, ResourceKey<PlacedFeature> key, Block ore) {
		boolean cave = key == CavePlacements.LUSH_CAVES_VEGETATION;
		var feature = access.registryOrThrow(Registries.PLACED_FEATURE).getOrThrow(key);
		var biomes = access.registryOrThrow(Registries.BIOME);
		var biome = biomes.getHolderOrThrow(cave ? Biomes.LUSH_CAVES : Biomes.PLAINS);
		int step = (cave ? GenerationStep.Decoration.VEGETAL_DECORATION : GenerationStep.Decoration.UNDERGROUND_ORES).ordinal();
		int index = biome.value().getGenerationSettings().features().get(step).stream().map(Holder::value).toList().indexOf(feature);
		assertTrue(index >= 0, key.toString());
		var world = context.preset.world().properties;
		var height = LevelHeightAccessor.create(-world.worldDepth, WorldHeight.span(world));
		var settings = new NoiseGeneratorSettings(NoiseSettings.create(height.getMinBuildHeight(), height.getHeight(), 1, 2),
			base.defaultBlock(), base.defaultFluid(), base.noiseRouter(), base.surfaceRule(), base.spawnTarget(), world.seaLevel,
			base.disableMobGeneration(), base.aquifersEnabled(), base.oreVeinsEnabled(), base.useLegacyRandomSource());
		var generator = new NoiseBasedChunkGenerator(new FixedBiomeSource(biome), Holder.direct(settings));
		Map<ChunkPos, ProtoChunk> chunks = new HashMap<>();
		var level = (WorldGenLevel) Proxy.newProxyInstance(WorldGenLevel.class.getClassLoader(),
			new Class<?>[]{WorldGenLevel.class}, (proxy, method, args) -> switch (method.getName()) {
				case "registryAccess" -> access;
				case "getSeed" -> context.worldSeed();
				case "getBiome" -> biome;
				case "getMinBuildHeight" -> height.getMinBuildHeight();
				case "getMaxBuildHeight" -> height.getMaxBuildHeight();
				case "getHeight" -> args == null ? height.getHeight() : STONE_TOP;
				case "isOutsideBuildHeight" -> height.isOutsideBuildHeight((int) args[0]);
				case "getSectionIndex" -> height.getSectionIndex((int) args[0]);
				case "getSectionsCount" -> height.getSectionsCount();
				case "ensureCanWrite" -> !height.isOutsideBuildHeight((BlockPos) args[0]);
				case "getChunk" -> chunks.computeIfAbsent(new ChunkPos((int) args[0], (int) args[1]), p -> stone(p, height, biomes));
				default -> throw new AssertionError(method);
			});
		var placement = new PlacementContext(level, generator, Optional.of(feature));
		var draws = new ArrayList<BlockPos>();
		var veins = new ArrayList<BlockPos>();
		var nextRandom = new ArrayList<Long>();
		for (var chunk : CHUNKS) {
			var random = new WorldgenRandom(new XoroshiroRandomSource(SEED));
			long seed = random.setDecorationSeed(context.worldSeed(), chunk.getMinBlockX(), chunk.getMinBlockZ());
			random.setFeatureSeed(seed, index, step);
			var stages = DynamicFeaturePlacement.modifiers(feature, feature.placement(), placement, context);
			assertNotSame(feature.placement(), stages);
			Stream<BlockPos> positions = Stream.of(new BlockPos(chunk.getMinBlockX(), height.getMinBuildHeight(), chunk.getMinBlockZ()));
			for (int i = 0; i < stages.size(); i++) {
				var stage = stages.get(i);
				positions = positions.flatMap(pos -> stage.getPositions(placement, random, pos));
				if (cave && feature.placement().get(i) instanceof HeightRangePlacement) break;
			}
			// As in PlacedFeature, a vein consumes the same stream of randomness before the next position is drawn.
			positions.forEach(pos -> {
				draws.add(pos.immutable());
				if (!cave && feature.feature().value().place(level, generator, random, pos)) veins.add(pos.immutable());
			});
			nextRandom.add(random.nextLong());
		}
		// The last partial cave band spans 899..1023. A mismatch there would survive checks near sea level.
		assertTrue(draws.stream().anyMatch(p -> p.getY() >= 899), key.toString());
		assertTrue(draws.stream().allMatch(p -> p.getY() >= height.getMinBuildHeight() && p.getY() < GROUND), key.toString());
		var blocks = new HashSet<BlockPos>();
		if (!cave) {
			for (var chunk : chunks.values()) chunk.findBlocks(state -> state.is(ore), (pos, state) -> blocks.add(pos.immutable()));
			assertFalse(veins.isEmpty(), key.toString());
			assertFalse(blocks.isEmpty(), key.toString());
		}
		System.out.printf("HEIGHT_FEATURE %s seed=%d top=%d %s chunks=%d draws=%d veins=%d blocks=%d%n",
			name, SEED, height.getMaxBuildHeight(), key.location(), CHUNKS.size(), draws.size(), veins.size(), blocks.size());
		return new Sample(draws, veins, blocks, nextRandom);
	}

	private static ProtoChunk stone(ChunkPos pos, LevelHeightAccessor height, Registry<Biome> biomes) {
		var chunk = new ProtoChunk(pos, UpgradeData.EMPTY, height, biomes, null);
		for (int i = 0; i < height.getSectionIndex(STONE_TOP); i++) {
			var states = new PalettedContainer<>(Block.BLOCK_STATE_REGISTRY, Blocks.STONE.defaultBlockState(), PalettedContainer.Strategy.SECTION_STATES);
			chunk.getSections()[i] = new LevelChunkSection(states, chunk.getSection(i).getBiomes());
		}
		return chunk;
	}
}
