package raccoonman.reterraforged.world.worldgen.surface.fluvial;

import java.util.Arrays;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.jetbrains.annotations.Nullable;

import com.mojang.serialization.Lifecycle;

import net.minecraft.core.Holder;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.QuartPos;
import net.minecraft.core.RegistrationInfo;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.RegistrySetBuilder;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.biome.MultiNoiseBiomeSource;
import net.minecraft.world.level.biome.MultiNoiseBiomeSourceParameterList;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainerRO;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.UpgradeData;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.Aquifer;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.DensityFunctions;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseChunk;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.NoiseSettings;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.SurfaceRules;
import net.minecraft.world.level.levelgen.SurfaceSystem;
import net.minecraft.world.level.levelgen.WorldGenerationContext;
import net.minecraft.world.level.levelgen.blending.Blender;
import raccoonman.reterraforged.data.worldgen.preset.PresetNoiseGeneratorSettings;
import raccoonman.reterraforged.data.worldgen.preset.PresetNoiseRouterData;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldSettings;
import raccoonman.reterraforged.registries.RTFRegistries;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.densityfunction.CellSampler;
import raccoonman.reterraforged.world.worldgen.densityfunction.NoiseFunction;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.Tile;
import raccoonman.reterraforged.world.worldgen.noise.module.Noise;
import raccoonman.reterraforged.world.worldgen.surface.FluvialPlanSlot;

/** Vanilla BIOMES, NOISE and surface passes without structures or blending. JUnit does not install mixins. */
final class StrataTerrainFixture {
	final Registry<Biome> biomes;
	final NoiseGeneratorSettings settings;
	final NoiseBasedChunkGenerator generator;
	final RandomState randomState;
	final SurfaceSystem surfaceSystem;
	final WorldGenerationContext worldContext;
	private final GeneratorContext context;
	private final LevelHeightAccessor height;
	private final Aquifer.FluidPicker fluids;
	private final long zoomSeed;
	private final Map<ChunkPos, List<PalettedContainerRO<Holder<Biome>>>> palettes = new HashMap<>();

	StrataTerrainFixture(GeneratorContext ctx) throws ReflectiveOperationException {
		TestContexts.bootstrapMinecraft();
		context = ctx;
		int seed = ctx.seed.root();
		zoomSeed = BiomeManager.obfuscateSeed(seed);
		var vanilla = VanillaRegistries.createLookup();
		var registry = new MappedRegistry<Biome>(Registries.BIOME, Lifecycle.stable());
		vanilla.lookupOrThrow(Registries.BIOME).listElements().forEach(b -> registry.register(b.key(), b.value(), RegistrationInfo.BUILT_IN));
		biomes = registry.freeze();
		var table = new MultiNoiseBiomeSourceParameterList(MultiNoiseBiomeSourceParameterList.Preset.OVERWORLD, biomes.asLookup());
		var source = MultiNoiseBiomeSource.createFromPreset(Holder.direct(table));
		if (ctx.fluvialOverlay() != null) ctx.fluvialOverlay().bindLandTemperature(FluvialLandTemperature.of(source));
		// TestContexts.noise supplies the same bound noise values as the terrain context.
		settings = bindMarkers(ctx, presetSettings(ctx.preset, (HolderLookup<Noise>) ctx.noiseLookup, vanilla));
		generator = new NoiseBasedChunkGenerator(source, Holder.direct(settings));
		height = LevelHeightAccessor.create(generator.getMinY(), generator.getGenDepth());
		worldContext = new WorldGenerationContext(generator, height);
		randomState = RandomState.create(settings, vanilla.lookupOrThrow(Registries.NOISE), seed);
		surfaceSystem = randomState.surfaceSystem();
		fluids = fluidPicker(ctx.preset.world().properties);
	}

	/** The settings as the preset writes them into its datapack. */
	static NoiseGeneratorSettings presetSettings(Preset preset, HolderLookup<Noise> noises, HolderLookup.Provider vanilla) {
		var registries = new RegistrySetBuilder()
			.add(Registries.NOISE, c -> vanilla.lookupOrThrow(Registries.NOISE).listElements().forEach(n -> c.register(n.key(), n.value())))
			.add(RTFRegistries.NOISE, c -> noises.listElements().forEach(n -> c.register(n.key(), n.value())))
			.add(Registries.DENSITY_FUNCTION, c -> {
				vanilla.lookupOrThrow(Registries.DENSITY_FUNCTION).listElements().forEach(f -> c.register(f.key(), f.value()));
				PresetNoiseRouterData.bootstrap(preset, c);
			})
			.add(Registries.NOISE_SETTINGS, c -> PresetNoiseGeneratorSettings.bootstrap(preset, c))
			.build(RegistryAccess.EMPTY);
		return registries.lookupOrThrow(Registries.NOISE_SETTINGS).getOrThrow(NoiseGeneratorSettings.OVERWORLD).value();
	}

	private static NoiseGeneratorSettings bindMarkers(GeneratorContext ctx, NoiseGeneratorSettings base) {
		// Install MixinRandomState's two marker bindings before vanilla wires the seeded noises.
		var router = base.noiseRouter().mapAll(function -> switch (function) {
			case CellSampler.Marker marker -> new CellSampler(() -> ctx.lookup, marker.field());
			case NoiseFunction.Marker marker -> new NoiseFunction(marker.noise(), ctx.seed.root());
			default -> function;
		});
		return new NoiseGeneratorSettings(base.noiseSettings(), base.defaultBlock(), base.defaultFluid(), router,
			base.surfaceRule(), base.spawnTarget(), base.seaLevel(), base.disableMobGeneration(), base.isAquifersEnabled(),
			base.oreVeinsEnabled(), base.useLegacyRandomSource());
	}

	private Aquifer.FluidPicker fluidPicker(WorldSettings.Properties properties) throws ReflectiveOperationException {
		var vanilla = NoiseBasedChunkGenerator.class.getDeclaredMethod("createFluidPicker", NoiseGeneratorSettings.class);
		vanilla.setAccessible(true);
		var select = Class.forName("raccoonman.reterraforged.mixin.MixinNoiseChunk").getDeclaredMethod("reterraforged$presetFluidPicker",
			Aquifer.FluidPicker.class, NoiseSettings.class, NoiseGeneratorSettings.class, WorldSettings.Properties.class);
		select.setAccessible(true);
		return (Aquifer.FluidPicker) select.invoke(null, vanilla.invoke(null, settings), settings.noiseSettings(), settings, properties);
	}

	private Tile.Chunk reader(ChunkPos pos) {
		return context.cache.provideAtChunk(pos.x, pos.z).getChunkReader(pos.x, pos.z);
	}

	private void installNoise(ProtoChunk chunk, Tile.Chunk local) {
		var pos = chunk.getPos();
		var shape = settings.noiseSettings().clampToHeightAccessor(chunk);
		// Vanilla calls wrap during construction and again for its climate sampler. Capture one
		// owner reader and shared out-of-chunk cache per NoiseChunk, as MixinNoiseChunk does.
		var cells = new CellSampler.Cache2d();
		var samplers = new EnumMap<CellSampler.Field, DensityFunction>(CellSampler.Field.class);
		chunk.getOrCreateNoiseChunk(ignored -> new NoiseChunk(16 / shape.getCellWidth(), randomState,
				pos.getMinBlockX(), pos.getMinBlockZ(), shape, DensityFunctions.BeardifierMarker.INSTANCE, settings, fluids, Blender.empty()) {
			@Override
			public DensityFunction wrap(DensityFunction function) {
				if (function instanceof CellSampler sampler) {
					return samplers.computeIfAbsent(sampler.field(), field -> sampler.new CacheChunk(local, cells, pos.x, pos.z));
				}
				return super.wrap(function);
			}
		});
	}

	private void generateBiomes(ProtoChunk chunk) {
		installNoise(chunk, reader(chunk.getPos()));
		// The existing NoiseChunk bypasses the StructureManager lookup in both generator passes.
		generator.createBiomes(randomState, Blender.empty(), null, chunk).join();
		chunk.setPersistedStatus(ChunkStatus.BIOMES);
	}

	private List<PalettedContainerRO<Holder<Biome>>> neighbourBiomes(ChunkPos pos) {
		var chunk = new ProtoChunk(pos, UpgradeData.EMPTY, height, biomes, null);
		generateBiomes(chunk);
		return Arrays.stream(chunk.getSections()).map(LevelChunkSection::getBiomes).toList();
	}

	/** Run before selecting the cache state. Share only the radius-one BIOMES palettes across arms. */
	ProtoChunk prepare(ChunkPos pos) {
		var neighbours = new HashMap<Long, List<PalettedContainerRO<Holder<Biome>>>>();
		for (int dz = -1; dz <= 1; dz++) {
			for (int dx = -1; dx <= 1; dx++) {
				if (dx == 0 && dz == 0) continue;
				var p = new ChunkPos(pos.x + dx, pos.z + dz);
				neighbours.put(p.toLong(), palettes.computeIfAbsent(p, this::neighbourBiomes));
			}
		}
		return new SurfaceChunk(pos, Map.copyOf(neighbours));
	}

	/** Capture the owner through provideAtChunk now, even on an empty cache. Vanilla samples its own corners. */
	void noise(ProtoChunk chunk) {
		if (chunk.getPersistedStatus() != ChunkStatus.EMPTY) throw new IllegalArgumentException("Expected a fresh center chunk");
		generateBiomes(chunk);
		generator.fillFromNoise(Blender.empty(), randomState, null, chunk).join();
		chunk.setPersistedStatus(ChunkStatus.NOISE);
	}

	BiomeManager biomeManager(ProtoChunk chunk) {
		return ((SurfaceChunk) chunk).manager;
	}

	NoiseChunk noiseChunk(ProtoChunk chunk) {
		return chunk.getOrCreateNoiseChunk(ignored -> { throw new IllegalStateException("Missing terrain NoiseChunk"); });
	}

	void surface(ProtoChunk chunk, SurfaceRules.RuleSource rules) {
		surfaceSystem.buildSurface(randomState, biomeManager(chunk), biomes, settings.useLegacyRandomSource(),
			worldContext, chunk, noiseChunk(chunk), rules);
	}

	private final class SurfaceChunk extends ProtoChunk implements FluvialPlanSlot {
		private final Map<Long, List<PalettedContainerRO<Holder<Biome>>>> neighbours;
		private final BiomeManager manager;
		@Nullable private Object plan;

		SurfaceChunk(ChunkPos pos, Map<Long, List<PalettedContainerRO<Holder<Biome>>>> neighbours) {
			super(pos, UpgradeData.EMPTY, height, biomes, null);
			this.neighbours = neighbours;
			this.manager = new BiomeManager(this::regionBiome, zoomSeed);
		}

		private Holder<Biome> regionBiome(int x, int y, int z) {
			int cx = QuartPos.toSection(x), cz = QuartPos.toSection(z);
			if (cx == getPos().x && cz == getPos().z) return getNoiseBiome(x, y, z);
			var sections = neighbours.get(ChunkPos.asLong(cx, cz));
			// FluvialWaterPlacement gives its wider halo a separate tile-backed source.
			if (sections == null) throw new AssertionError("Outside surface region at quart " + x + "," + z);
			int relativeY = Math.clamp(y - QuartPos.fromBlock(getMinBuildHeight()), 0, sections.size() * 4 - 1);
			return sections.get(relativeY >> 2).get(x & 3, relativeY & 3, z & 3);
		}

		@Override public @Nullable Object reterraforged$waterPlan() { return plan; }
		@Override public void reterraforged$setWaterPlan(@Nullable Object plan) { this.plan = plan; }
	}
}
