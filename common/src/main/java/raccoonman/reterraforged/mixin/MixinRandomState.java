package raccoonman.reterraforged.mixin; 

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiFunction;
import java.util.function.Supplier;

import org.jetbrains.annotations.Nullable;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Implements;
import org.spongepowered.asm.mixin.Interface;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

import net.minecraft.core.Holder;
import net.minecraft.core.HolderGetter;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.DensityFunction.NoiseHolder;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.NoiseRouter;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.SurfaceSystem;
import net.minecraft.world.level.levelgen.synth.NormalNoise;
import net.minecraft.world.level.storage.LevelResource;
import raccoonman.reterraforged.RTFCommon;
import raccoonman.reterraforged.concurrent.ThreadPools;
import raccoonman.reterraforged.config.PerformanceConfig;
import raccoonman.reterraforged.data.worldgen.compat.terrablender.TBNoiseRouterData;
import raccoonman.reterraforged.data.worldgen.preset.OverworldTerrainCensus;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.registries.RTFRegistries;
import raccoonman.reterraforged.tags.RTFDensityFunctionTags;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.RTFChunkGenerator;
import raccoonman.reterraforged.world.worldgen.RTFRandomState;
import raccoonman.reterraforged.world.worldgen.biome.territory.ManagedClimate;
import raccoonman.reterraforged.world.worldgen.biome.territory.ManagedLakeLand;
import raccoonman.reterraforged.world.worldgen.biome.territory.SurfaceBiomes;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlayRegistry;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.LandTemperature;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.MirrorFluvialOverlay;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.WorldLookup;
import raccoonman.reterraforged.world.worldgen.densityfunction.AirProof;
import raccoonman.reterraforged.world.worldgen.densityfunction.CellSampler;
import raccoonman.reterraforged.world.worldgen.densityfunction.NoiseFunction;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialOverlayRequest;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialWorldBinding;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.WorldFluvialInitializationPolicy;
import raccoonman.reterraforged.world.worldgen.noise.module.Noise;
import raccoonman.reterraforged.world.worldgen.noise.module.Noises;
import raccoonman.reterraforged.world.worldgen.structure.StrongholdRingLookup;
import raccoonman.reterraforged.world.worldgen.surface.fluvial.FluvialLandTemperature;
import raccoonman.reterraforged.world.worldgen.terrablender.TBClimateSampler;
import raccoonman.reterraforged.world.worldgen.terrablender.TBCompat;
import raccoonman.reterraforged.world.worldgen.util.WorldGenTracker;

@Mixin(RandomState.class)
@Implements(@Interface(iface = RTFRandomState.class, prefix = "reterraforged$RTFRandomState$"))
class MixinRandomState {
	private DensityFunction.Visitor densityFunctionWrapper;
	@Shadow
	@Final
	private Climate.Sampler sampler;
	@Shadow
	@Final
    private SurfaceSystem surfaceSystem;
	
	// Whether the generator's own router has cell markers, assigned before optional density functions are browsed. VSS finds this field, seed, preset and
	// generatorContext by name.
	private boolean hasContext;
	/** Only VSS reads and writes it, by its name. RTF's own preset is that of the context. */
	@Nullable
	private Preset preset;
	/** As the noise settings hold it, before any mod replaces its functions with faster ones. */
	private NoiseRouter settingsRouter;
	@Nullable
	private AirProof airProof;
	@Nullable
	private volatile GeneratorContext generatorContext;
	@Nullable
	private BiomeSource biomeSource;

	private long seed;
	@Nullable
	private FluvialWorldBinding.Result fluvialBinding;

	@Redirect(
		at = @At(
			value = "INVOKE",
			target = "Lnet/minecraft/world/level/levelgen/NoiseRouter;mapAll(Lnet/minecraft/world/level/levelgen/DensityFunction$Visitor;)Lnet/minecraft/world/level/levelgen/NoiseRouter;"
		),
		method = "<init>",
		require = 1
	)
	private NoiseRouter RandomState(NoiseRouter router, DensityFunction.Visitor visitor, NoiseGeneratorSettings noiseGeneratorSettings, HolderGetter<NormalNoise.NoiseParameters> params, final long seed) {
		this.seed = seed;
		this.settingsRouter = router;
		AtomicBoolean markerSeen = new AtomicBoolean();
		// One supplier a world. The game and C2ME's compiler share equal functions, and samplers are equal only with the same supplier.
		Supplier<WorldLookup> lookup = () -> {
			GeneratorContext context = this.generatorContext;
			return context != null ? context.lookup : null;
		};
		this.densityFunctionWrapper = new DensityFunction.Visitor() {
			
			@Override
			public DensityFunction apply(DensityFunction function) {
				if(function instanceof NoiseFunction.Marker marker) {
					return new NoiseFunction(marker.noise(), (int) seed);
				}
				if(function instanceof CellSampler.Marker marker) {
					markerSeen.set(true);
					return new CellSampler(lookup, marker.field());
				}
				return visitor.apply(function);
			}

			@Override
			public NoiseHolder visitNoise(NoiseHolder noiseHolder) {
	            return visitor.visitNoise(noiseHolder);
	        }
		};
		NoiseRouter mapped = router.mapAll(this.densityFunctionWrapper);
		this.hasContext = markerSeen.get();
		return mapped;
	}

	public void reterraforged$RTFRandomState$initialize(ServerLevel level) {
		this.reterraforged$RTFRandomState$initialize(level, null);
	}

	public void reterraforged$RTFRandomState$initialize(ServerLevel level, @Nullable ChunkGenerator generator) {
		if (!this.hasContext) {
			if (level != null) {
				OverworldTerrainCensus.levelLoaded(level, false, null);
			}
			return;
		}
		ChunkGenerator actualGenerator = generator != null ? generator : level.getChunkSource().getGenerator();
		Holder<NoiseGeneratorSettings> settings = actualGenerator instanceof NoiseBasedChunkGenerator noise ? noise.generatorSettings() : null;
		var binding = this.initializeContext(level.dimension(), level.dimensionTypeRegistration(), level.registryAccess(), actualGenerator.getBiomeSource(),
				((RTFChunkGenerator) actualGenerator).reterraforged$builtBiomeSource(),
				(preset, noises) -> this.bindFluvialOverlay(level, noises, preset, settings));
		((WorldGenTracker.Host) level.getServer()).reterraforged$generation().bind(this.generatorContext);
		var fallback = binding.fallbackReason();
		OverworldTerrainCensus.levelLoaded(level, binding.overlay() instanceof MirrorFluvialOverlay, fallback == null ? null : fallback.name());
	}

	private synchronized FluvialWorldBinding.Result initializeContext(ResourceKey<Level> dimension, Holder<DimensionType> type, RegistryAccess registries,
			BiomeSource source, BiomeSource builtSource, BiFunction<Preset, HolderGetter<Noise>, FluvialWorldBinding.Result> openOverlay) {
		this.reterraforged$RTFRandomState$closeGeneratorContext();
		GeneratorContext context = null;
		try {
			Preset worldPreset = registries.lookupOrThrow(RTFRegistries.PRESET).getOrThrow(Preset.KEY).value();
			var noises = registries.lookupOrThrow(RTFRegistries.NOISE);
			var functions = registries.lookupOrThrow(Registries.DENSITY_FUNCTION);
			PerformanceConfig config = PerformanceConfig.read(PerformanceConfig.DEFAULT_FILE_PATH)
					.resultOrPartial(RTFCommon.LOGGER::error)
					.orElseGet(PerformanceConfig::makeDefault);
			var binding = FluvialWorldBinding.Result.NONE;
			if (worldPreset.rivers().hydrologyMode == HydrologyMode.REALISTIC) {
				binding = openOverlay.apply(worldPreset, noises);
				this.fluvialBinding = binding;
			}
			boolean baseTerrainOnly = !dimension.equals(Level.OVERWORLD) && binding.fallbackReason() != null;
			Preset preset = baseTerrainOnly ? worldPreset.copy() : worldPreset;
			if (baseTerrainOnly) {
				preset.rivers().hydrologyMode = HydrologyMode.FLAT;
			}

			// Another mod's dimension keeps its own order of biomes, also with the overworld's noise settings.
			boolean managed = preset.managesBiomes() && dimension.equals(Level.OVERWORLD);
			SurfaceBiomes biomes = managed
					? SurfaceBiomes.read(registries, Registries.levelToLevelStem(dimension), type, source, builtSource, preset) : null;
			FluvialOverlay overlay = binding.overlay();
			if (overlay != null && binding.registration() != null) {
				LandTemperature land = FluvialLandTemperature.of(source, builtSource);
				overlay.bindLandTemperature(biomes == null ? land : new ManagedLakeLand(biomes, land));
			}

			context = GeneratorContext.makeCached(preset, noises, this.seed, config.tileSize(), config.batchCount(),
					ThreadPools.availableProcessors() > 4, overlay);
			if (overlay != null) {
				context.lookup = new StrongholdRingLookup(context);
			}

			functions.get(RTFDensityFunctionTags.ADDITIONAL_NOISE_ROUTER_FUNCTIONS).ifPresent(set ->
					set.forEach(function -> function.value().mapAll(this.densityFunctionWrapper)));
			if ((Object) this.sampler instanceof TBClimateSampler tbClimateSampler && TBCompat.isEnabled()) {
				functions.get(TBNoiseRouterData.UNIQUENESS).ifPresent(uniqueness ->
						tbClimateSampler.setUniqueness(uniqueness.value().mapAll(this.densityFunctionWrapper)));
			}
			if (biomes != null) {
				biomes.bind((RandomState) (Object) this, context.levels.biomeRules);
			} else if (managed) {
				ManagedClimate.bindCaves((RandomState) (Object) this);
			}
			this.biomeSource = source;
			this.airProof = AirProof.of(this.settingsRouter);
			this.generatorContext = context;
			return binding;
		} catch (RuntimeException failure) {
			throw new IllegalStateException("Cannot initialize RTF dimension " + dimension.location() + ": " + failure.getMessage(), failure);
		} finally {
			if (this.generatorContext == null) {
				try {
					this.reterraforged$RTFRandomState$unbindFluvialOverlay();
				} finally {
					GeneratorContext.closeQuietly(context);
				}
			}
		}
	}

	@Nullable
	public Preset reterraforged$RTFRandomState$preset() {
		GeneratorContext context = this.generatorContext;
		return context == null ? null : context.preset;
	}

	@Nullable
	public GeneratorContext reterraforged$RTFRandomState$generatorContext() {
		return this.generatorContext;
	}

	@Nullable
	public BiomeSource reterraforged$RTFRandomState$biomeSource() {
		return this.generatorContext == null ? null : this.biomeSource;
	}

	@Nullable
	public AirProof reterraforged$RTFRandomState$airProof() {
		return this.generatorContext == null ? null : this.airProof;
	}

	public DensityFunction reterraforged$RTFRandomState$wrap(DensityFunction function) {
		return this.hasContext ? function.mapAll(this.densityFunctionWrapper) : function;
	}

	public Noise reterraforged$RTFRandomState$seed(Noise noise) {
		return this.hasContext ? Noises.shiftSeed(noise, (int) this.seed) : noise;
	}

	private FluvialWorldBinding.Result bindFluvialOverlay(ServerLevel level, HolderGetter<Noise> noises, Preset preset,
			@Nullable Holder<NoiseGeneratorSettings> settings) {
		MinecraftServer server = level.getServer();
		String dimension = level.dimension().location().toString();
		FluvialOverlayRequest request = new FluvialOverlayRequest(server.getWorldPath(LevelResource.ROOT), server.getResourceManager(),
				dimension, this.seed, preset, noises);
		return FluvialWorldBinding.standard().bind(level.dimension().equals(Level.OVERWORLD),
				WorldFluvialInitializationPolicy.isPersistentServerLevel(level), server, settings, request);
	}

	public synchronized void reterraforged$RTFRandomState$unbindFluvialOverlay() {
		FluvialWorldBinding.Result binding = this.fluvialBinding;
		this.fluvialBinding = null;
		if (binding != null) {
			try {
				if (binding.registration() != null) {
					FluvialOverlayRegistry.global().unregister(binding.registration());
				}
			} finally {
				FluvialWorldBinding.closeQuietly(binding.session());
			}
		}
	}

	public synchronized void reterraforged$RTFRandomState$closeGeneratorContext() {
		GeneratorContext context = this.generatorContext;
		this.generatorContext = null;
		this.biomeSource = null;
		ManagedClimate.unbind(this.sampler);
		try {
			this.reterraforged$RTFRandomState$unbindFluvialOverlay();
		} finally {
			GeneratorContext.closeQuietly(context);
		}
	}
}
