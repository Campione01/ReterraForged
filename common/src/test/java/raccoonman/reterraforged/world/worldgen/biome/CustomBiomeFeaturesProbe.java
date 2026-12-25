package raccoonman.reterraforged.world.worldgen.biome;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;

import com.mojang.datafixers.util.Pair;
import com.mojang.serialization.Lifecycle;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderSet;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.RegistrationInfo;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.CachedOutput;
import net.minecraft.data.PackOutput;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.dedicated.DedicatedServer;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.packs.PackLocationInfo;
import net.minecraft.server.packs.PackResources;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.PathPackResources;
import net.minecraft.server.packs.repository.PackSource;
import net.minecraft.server.packs.resources.MultiPackResourceManager;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.TagKey;
import net.minecraft.tags.TagLoader;
import net.minecraft.util.RandomSource;
import net.minecraft.world.flag.FeatureFlagSet;
import net.minecraft.world.flag.FeatureFlags;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeGenerationSettings;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.biome.FeatureSorter;
import net.minecraft.world.level.biome.FixedBiomeSource;
import net.minecraft.world.level.biome.MultiNoiseBiomeSourceParameterLists;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.UpgradeData;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.feature.ConfiguredFeature;
import net.minecraft.world.level.levelgen.placement.PlacedFeature;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.FluidState;
import raccoonman.reterraforged.RTFCommon;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.gate.GateDatapackMain;
import raccoonman.reterraforged.registries.RTFRegistries;
import raccoonman.reterraforged.server.RTFMinecraftServer;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.feature.template.template.FeatureTemplateManager;
import sun.misc.Unsafe;

/** The program of {@link CustomBiomeFeaturesTest}: from the preset's value to the lists of the biomes and the trees in chunks of flat meadow. */
public final class CustomBiomeFeaturesProbe {
	private static final int SEED = 42;
	/** The highest solid block of every chunk, and how deep the soil is. */
	private static final int GROUND_Y = 99, SOIL_BLOCKS = 5;
	/** The rarest feature comes once in 80 chunks. */
	private static final int CHUNKS_WITH_PLANTS = 8, MOST_CHUNKS = 6000, CHUNKS_PER_ROW = 64;

	/** Not static: this class is loaded before the game's bootstrap. */
	private final int step = CustomBiomeFeatures.STEP.ordinal();
	private final RegistryAccess registries;
	private final Registry<Biome> biomes;
	private final TestServer server = allocate(TestServer.class);
	private final RandomState random;

	private CustomBiomeFeaturesProbe(ResourceManager vanilla, RegistryAccess registries, GeneratorContext context) throws Exception {
		this.registries = registries;
		this.biomes = this.registries.registryOrThrow(Registries.BIOME);
		Map<TagKey<Block>, List<Holder<Block>>> tags = new HashMap<>();
		new TagLoader<Holder<Block>>(BuiltInRegistries.BLOCK::getHolder, Registries.tagsDirPath(Registries.BLOCK)).loadAndBuild(vanilla)
			.forEach((name, members) -> tags.put(TagKey.create(Registries.BLOCK, name), List.copyOf(members)));
		BuiltInRegistries.BLOCK.bindTags(tags);
		this.server.templates = new FeatureTemplateManager(templates());
		this.random = RandomState.create(NoiseGeneratorSettings.dummy(), this.registries.lookupOrThrow(Registries.NOISE), SEED);
		var terrain = RandomState.class.getDeclaredField("generatorContext");
		terrain.setAccessible(true);
		terrain.set(this.random, context);
	}

	public static void main(String[] args) throws Exception {
		TestContexts.bootstrapMinecraft();
		GateDatapackMain.bootstrapRtfContent();
		Preset preset = TestContexts.preset();
		var context = GeneratorContext.makeCached(preset, TestContexts.noise(preset), SEED, TestContexts.TILE_SIZE, TestContexts.BATCH_COUNT, false, null);
		try (var vanilla = GateDatapackMain.vanillaData()) {
			var game = GateDatapackMain.registries(vanilla);
			assertNull(CustomBiomeFeatures.of(game), "a world without RTF's preset");
			assertNull(CustomBiomeFeatures.of(preset.buildPatch(game)), "an older world");
			preset.miscellaneous().customBiomeFeatures = false;
			assertNull(CustomBiomeFeatures.of(preset.forNewWorld().buildPatch(game)), "the setting off");
			preset.miscellaneous().customBiomeFeatures = true;
			new CustomBiomeFeaturesProbe(vanilla, newWorld(preset.forNewWorld(), game, vanilla), context).run();
		} finally {
			context.close();
		}
	}

	/** The preset, and the features of the game and of the preset's data pack, read from the pack's files as a new world does. */
	private static RegistryAccess newWorld(Preset preset, RegistryAccess game, ResourceManager vanilla) {
		var patch = preset.buildPatch(game);
		Path folder = Path.of("pack");
		var output = new PackOutput(folder);
		GateDatapackMain.writeRegistry(CachedOutput.NO_CACHE, output, patch, Registries.CONFIGURED_FEATURE, ConfiguredFeature.DIRECT_CODEC).join();
		GateDatapackMain.writeRegistry(CachedOutput.NO_CACHE, output, patch, Registries.PLACED_FEATURE, PlacedFeature.DIRECT_CODEC).join();
		var packs = new ArrayList<>(vanilla.listPacks().toList());
		packs.add(pack(folder));
		var presets = new MappedRegistry<>(RTFRegistries.PRESET, Lifecycle.stable());
		presets.register(Preset.KEY, preset, RegistrationInfo.BUILT_IN);
		// Not closed: it would close the packs of the game too.
		var world = GateDatapackMain.registries(new MultiPackResourceManager(PackType.SERVER_DATA, packs));
		return new RegistryAccess.ImmutableRegistryAccess(Stream.concat(Stream.of(presets.freeze()),
			world.registries().filter(entry -> !entry.key().equals(RTFRegistries.PRESET)).map(RegistryAccess.RegistryEntry::value)).toList());
	}

	private void run() throws Exception {
		var features = CustomBiomeFeatures.of(this.registries);
		assertNotNull(features, "the setting on in a new world");

		var overworld = this.registries.registryOrThrow(Registries.MULTI_NOISE_BIOME_SOURCE_PARAMETER_LIST)
			.getOrThrow(MultiNoiseBiomeSourceParameterLists.OVERWORLD).parameters().values().stream().map(Pair::getSecond).distinct().toList();
		Map<Holder<Biome>, List<Holder<PlacedFeature>>> changed = new HashMap<>();
		for (Holder<Biome> biome : overworld) changed.put(biome, this.changed(features, biome));
		assertEquals(26, overworld.stream().filter(features::changes).count(), "biomes of the overworld that change");
		// Throws where two biomes want the same features in a different order.
		FeatureSorter.buildFeaturesPerStep(overworld, biome -> {
			var steps = new ArrayList<>(biome.value().getGenerationSettings().features());
			if (features.changes(biome)) steps.set(this.step,HolderSet.direct(changed.get(biome)));
			return steps;
		}, true);
		this.remembers(features);

		Set<Holder<PlacedFeature>> grown = new HashSet<>();
		for (Holder<Biome> biome : overworld) {
			for (Holder<PlacedFeature> feature : changed.get(biome)) {
				if (isRtf(feature) && grown.add(feature)) this.grows(feature, biome, changed.get(biome));
			}
		}
	}

	private List<Holder<PlacedFeature>> plants(Holder<Biome> biome) {
		var steps = biome.value().getGenerationSettings().features();
		return this.step < steps.size() ? steps.get(this.step).stream().toList() : List.of();
	}

	private List<Holder<PlacedFeature>> changed(CustomBiomeFeatures features, Holder<Biome> biome) {
		List<Holder<PlacedFeature>> before = this.plants(biome), after = new ArrayList<>(before);
		features.change(biome, after);
		if (!features.changes(biome)) {
			assertEquals(before, after, biome.getRegisteredName());
			return after;
		}
		// The river of the game has trees of its own kind, which RTF leaves alone.
		assertEquals(!biome.is(Biomes.RIVER), after.stream().anyMatch(feature -> isRtf(feature) && name(feature).endsWith("_trees")), biome.getRegisteredName());
		var rest = after.stream().filter(feature -> !isRtf(feature)).toList();
		var gone = before.stream().filter(feature -> !rest.contains(feature)).toList();
		assertEquals(before.stream().filter(feature -> !gone.contains(feature)).toList(), rest, "the rest keeps its order in " + biome.getRegisteredName());
		for (Holder<PlacedFeature> feature : gone) {
			assertTrue(name(feature).startsWith("trees_") || Set.of("birch_tall", "dark_forest_vegetation", "bamboo_vegetation").contains(name(feature)),
				name(feature) + " is gone from " + biome.getRegisteredName());
		}
		var again = new ArrayList<>(after);
		features.change(biome, again);
		assertEquals(after, again, "a second time changes nothing");
		assertEquals(before, CustomBiomeFeatures.former(biome), "what another terrain goes on with in " + biome.getRegisteredName());
		return after;
	}

	/** The plants that other mods have put into a biome's list stay with the terrain of others, and nothing outlives the server. */
	private void remembers(CustomBiomeFeatures features) {
		Holder<Biome> swamp = this.biomes.getHolderOrThrow(Biomes.SWAMP);
		Holder<PlacedFeature> ofAnotherMod = Holder.direct(this.plants(swamp).getFirst().value());
		List<Holder<PlacedFeature>> listed = new ArrayList<>(this.plants(swamp));
		listed.add(ofAnotherMod);
		CustomBiomeFeatures.forgetFormer();
		assertNull(CustomBiomeFeatures.former(swamp), "after the server stopped");
		var before = List.copyOf(listed);
		features.change(swamp, listed);
		assertNotEquals(before, listed);
		assertEquals(before, CustomBiomeFeatures.former(swamp), "with the plant of another mod");
	}

	/** Runs the feature in one chunk after the other, as the generator does, until enough of them have its plants. */
	private void grows(Holder<PlacedFeature> feature, Holder<Biome> original, List<Holder<PlacedFeature>> plants) throws Exception {
		var settings = new BiomeGenerationSettings.PlainBuilder();
		plants.forEach(plant -> settings.addFeature(CustomBiomeFeatures.STEP, plant));
		Biome value = original.value();
		Holder<Biome> biome = Holder.direct(new Biome.BiomeBuilder().hasPrecipitation(value.hasPrecipitation()).temperature(value.getBaseTemperature()).downfall(0.5F)
			.specialEffects(value.getSpecialEffects()).mobSpawnSettings(value.getMobSettings()).generationSettings(settings.build()).build());
		var generator = new NoiseBasedChunkGenerator(new FixedBiomeSource(biome), Holder.direct(NoiseGeneratorSettings.dummy()));
		var level = allocate(TestLevel.class);
		level.world = this;
		level.biome = biome;
		level.chunks = new HashMap<>();
		level.placed = new HashMap<>();
		level.source = allocate(TestChunks.class);
		level.source.random = this.random;

		boolean wood = !name(feature).endsWith("_grass");
		int withPlants = 0, atTheCorner = 0;
		for (int i = 0; i < MOST_CHUNKS && withPlants < CHUNKS_WITH_PLANTS; i++) {
			var chunk = new ChunkPos(i % CHUNKS_PER_ROW, i / CHUNKS_PER_ROW);
			level.placed.clear();
			feature.value().placeWithBiomeCheck(level, generator, RandomSource.create(i), new BlockPos(chunk.getMinBlockX(), level.getMinBuildHeight(), chunk.getMinBlockZ()));
			if (level.placed.values().stream().noneMatch(state -> !wood || isWood(state))) continue;
			withPlants++;
			BlockState corner = level.placed.get(new BlockPos(chunk.getMinBlockX(), GROUND_Y + 1, chunk.getMinBlockZ()));
			if (wood && corner != null && isWood(corner)) atTheCorner++;
		}
		String where = name(feature) + " in " + original.getRegisteredName();
		assertEquals(CHUNKS_WITH_PLANTS, withPlants, where);
		assertTrue(atTheCorner <= CHUNKS_WITH_PLANTS / 2, where + " stands at the corner of " + atTheCorner + " chunks");
	}

	private static boolean isWood(BlockState state) {
		return state.is(BlockTags.LOGS) || state.is(Blocks.MUSHROOM_STEM);
	}

	private static boolean isRtf(Holder<PlacedFeature> feature) {
		return feature.unwrapKey().orElseThrow().location().getNamespace().equals(RTFCommon.MOD_ID);
	}

	private static String name(Holder<PlacedFeature> feature) {
		return feature.unwrapKey().orElseThrow().location().getPath();
	}

	/** The mod's own files; a template that is not among them fails the test. */
	private static ResourceManager templates() throws Exception {
		var folder = CustomBiomeFeatures.class.getResource("/data/" + RTFCommon.MOD_ID + "/structures/trees");
		Path root = Path.of(folder.toURI()).resolve("../../../..").normalize();
		return new MultiPackResourceManager(PackType.SERVER_DATA, List.of(pack(root))) {
			@Override
			public Optional<Resource> getResource(ResourceLocation name) {
				var template = super.getResource(name);
				assertFalse(template.isEmpty(), "no template " + name);
				return template;
			}
		};
	}

	private static PackResources pack(Path root) {
		return new PathPackResources(new PackLocationInfo(RTFCommon.MOD_ID, Component.literal(RTFCommon.MOD_ID), PackSource.BUILT_IN, Optional.empty()), root);
	}

	private static <T> T allocate(Class<T> type) throws Exception {
		var unsafe = Unsafe.class.getDeclaredField("theUnsafe");
		unsafe.setAccessible(true);
		return type.cast(((Unsafe) unsafe.get(null)).allocateInstance(type));
	}

	private static final class TestServer extends DedicatedServer implements RTFMinecraftServer {
		FeatureTemplateManager templates;

		private TestServer() { super(null, null, null, null, null, null, null, null); }
		@Override public FeatureTemplateManager getFeatureTemplateManager() { return this.templates; }
	}

	private static final class TestChunks extends ServerChunkCache {
		RandomState random;

		private TestChunks() { super(null, null, null, null, null, null, 0, 0, false, null, null, null); }
		@Override public RandomState randomState() { return this.random; }
	}

	/** Grass on soil at one height, everywhere in one biome. */
	private static final class TestLevel extends ServerLevel {
		CustomBiomeFeaturesProbe world;
		Holder<Biome> biome;
		TestChunks source;
		Map<ChunkPos, ProtoChunk> chunks;
		Map<BlockPos, BlockState> placed;

		private TestLevel() { super(null, null, null, null, null, null, null, false, 0L, null, false, null); }
		@Override public int getMinBuildHeight() { return -64; }
		@Override public int getHeight() { return 384; }
		@Override public int getSeaLevel() { return 63; }
		@Override public long getSeed() { return SEED; }
		@Override public MinecraftServer getServer() { return this.world.server; }
		@Override public RegistryAccess registryAccess() { return this.world.registries; }
		@Override public FeatureFlagSet enabledFeatures() { return FeatureFlags.DEFAULT_FLAGS; }
		@Override public ServerChunkCache getChunkSource() { return this.source; }
		@Override public Holder<Biome> getBiome(BlockPos pos) { return this.biome; }
		@Override public ChunkAccess getChunk(BlockPos pos) { return this.chunk(pos); }
		@Override public ChunkAccess getChunk(int x, int z, ChunkStatus status, boolean load) { return this.chunk(new ChunkPos(x, z).getWorldPosition()); }
		@Override public BlockState getBlockState(BlockPos pos) { return this.chunk(pos).getBlockState(pos); }
		@Override public FluidState getFluidState(BlockPos pos) { return this.getBlockState(pos).getFluidState(); }
		@Override public void scheduleTick(BlockPos pos, Block block, int ticks) { }
		@Override public void scheduleTick(BlockPos pos, Fluid fluid, int ticks) { }

		@Override
		public int getHeight(Heightmap.Types type, int x, int z) {
			return this.chunk(new BlockPos(x, 0, z)).getHeight(type, x, z) + 1;
		}

		@Override
		public boolean setBlock(BlockPos pos, BlockState state, int flags, int recursion) {
			this.chunk(pos).setBlockState(pos, state, false);
			this.placed.put(pos.immutable(), state);
			return true;
		}

		private ProtoChunk chunk(BlockPos pos) {
			var place = new ChunkPos(pos);
			ProtoChunk known = this.chunks.get(place);
			if (known != null) return known;
			var chunk = new ProtoChunk(place, UpgradeData.EMPTY, this, this.world.biomes, null);
			// From this status on a chunk keeps the heightmaps that the features read.
			chunk.setPersistedStatus(ChunkStatus.CARVERS);
			for (BlockPos soil : BlockPos.betweenClosed(place.getMinBlockX(), GROUND_Y - SOIL_BLOCKS, place.getMinBlockZ(), place.getMaxBlockX(), GROUND_Y, place.getMaxBlockZ())) {
				chunk.setBlockState(soil, (soil.getY() == GROUND_Y ? Blocks.GRASS_BLOCK : Blocks.DIRT).defaultBlockState(), false);
			}
			Heightmap.primeHeightmaps(chunk, ChunkStatus.FINAL_HEIGHTMAPS);
			this.chunks.put(place, chunk);
			return chunk;
		}
	}
}
