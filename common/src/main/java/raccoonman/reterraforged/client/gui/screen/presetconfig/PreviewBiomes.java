package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.function.Function;

import org.jetbrains.annotations.Nullable;

import net.minecraft.core.Holder;
import net.minecraft.core.QuartPos;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.util.KeyDispatchDataCodec;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeGenerationSettings;
import net.minecraft.world.level.biome.BiomeResolver;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.biome.BiomeSpecialEffects;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.biome.FixedBiomeSource;
import net.minecraft.world.level.biome.MobSpawnSettings;
import net.minecraft.world.level.levelgen.DensityFunction;
import raccoonman.reterraforged.compat.hooks.OptionalHooks;
import raccoonman.reterraforged.data.worldgen.preset.PresetDimensionTypes;
import raccoonman.reterraforged.data.worldgen.preset.PresetLevelStems;
import raccoonman.reterraforged.data.worldgen.preset.PresetNoiseRouterData;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.platform.ModLoaderUtil;
import raccoonman.reterraforged.world.worldgen.biome.RTFMultiNoiseBiomeSource;
import raccoonman.reterraforged.world.worldgen.biome.territory.BiomeOverview;
import raccoonman.reterraforged.world.worldgen.biome.territory.BiomeGround;
import raccoonman.reterraforged.world.worldgen.biome.territory.ManagedClimate;
import raccoonman.reterraforged.world.worldgen.biome.territory.ManagedLakeLand;
import raccoonman.reterraforged.world.worldgen.biome.territory.SurfaceBiomes;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.LandTemperature;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;
import raccoonman.reterraforged.world.worldgen.densityfunction.CellSampler;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.ReadyPreviewBase;
import raccoonman.reterraforged.world.worldgen.surface.fluvial.FluvialLandTemperature;
import raccoonman.reterraforged.world.worldgen.terrablender.TBBiomeTable;
import raccoonman.reterraforged.world.worldgen.terrablender.TBClimateSampler;
import raccoonman.reterraforged.world.worldgen.terrablender.TBCompat;

/**
 * Which biome the world has at the surface that the Create World screen would make, for the cells of a preview: read once for a screen,
 * asked by any thread. A place is answered by the rule of the world itself ({@link SurfaceBiomes#resolve}), RTF's land and all else from the
 * biome source. Where nobody can say it before there is a server, the answer is null.
 */
final class PreviewBiomes {
	/** What the biome source gives where it cannot be asked. It is in no registry and never leaves this class. */
	private static final Holder<Biome> UNKNOWN = Holder.direct(new Biome.BiomeBuilder().hasPrecipitation(false).temperature(0).downfall(0)
		.specialEffects(new BiomeSpecialEffects.Builder().fogColor(0).waterColor(0).waterFogColor(0).skyColor(0).build())
		.mobSpawnSettings(MobSpawnSettings.EMPTY).generationSettings(BiomeGenerationSettings.EMPTY).build());

	private final BiomeAtlasColors colors;
	/** Null where RTF leaves the land to the biome source. */
	@Nullable
	private final BiomeOverview overview;
	private final BiomeSource built;
	private final BiomeResolver source;
	/** For the lakes of a frame; null for a biome source without a table. */
	@Nullable
	private final LandTemperature table;

	private PreviewBiomes(BiomeAtlasColors colors, @Nullable BiomeOverview overview, BiomeSource built, BiomeResolver source, @Nullable LandTemperature table) {
		this.colors = colors;
		this.overview = overview;
		this.built = built;
		this.source = source;
		this.table = table;
	}

	/**
	 * Not for the render thread, as {@link BiomeOverview#read}.
	 *
	 * @param registries of the Create World screen
	 * @param overview what was read of them
	 */
	static PreviewBiomes read(RegistryAccess registries, @Nullable BiomeOverview overview) {
		BiomeSource source = PresetLevelStems.overworldBiomes(registries);
		return new PreviewBiomes(new BiomeAtlasColors(registries.registryOrThrow(Registries.BIOME)), overview, source, resolver(registries, overview, source),
			FluvialLandTemperature.of(source));
	}

	/**
	 * The source's own table instead of the source: other mods have put their hands on the questions to a source, and expect a server. Without
	 * an overview nobody knows what they do, so only a source that has one biome is known.
	 */
	private static BiomeResolver resolver(RegistryAccess registries, @Nullable BiomeOverview overview, BiomeSource source) {
		if (source instanceof FixedBiomeSource) {
			Holder<Biome> only = source.possibleBiomes().iterator().next();
			return (x, y, z, sampler) -> only;
		}
		if (overview == null || overview.needsAServer() || !(source instanceof RTFMultiNoiseBiomeSource multiNoise)) return (x, y, z, sampler) -> UNKNOWN;
		var table = multiNoise.reterraforged$parameters();
		if (TBCompat.isEnabled()) {
			return TBBiomeTable.of(registries, registries.registryOrThrow(Registries.DIMENSION_TYPE).getHolderOrThrow(PresetDimensionTypes.OVERWORLD), table, UNKNOWN);
		}
		return (x, y, z, sampler) -> table.findValue(sampler.sample(x, y, z));
	}

	BiomeMap.Look colors() {
		return this.colors;
	}

	/** What the lakes of a world with this preset have around them, for the overlay of a frame. Copies what it needs of the preset. */
	@Nullable
	LandTemperature lakeLand(Preset preset) {
		SurfaceBiomes land = this.land(preset);
		return land == null || this.table == null ? this.table : new ManagedLakeLand(land, this.table);
	}

	@Nullable
	private SurfaceBiomes land(Preset preset) {
		return this.overview != null && preset.managesBiomes() ? this.overview.biomes(preset) : null;
	}

	record Audit(@Nullable SurfaceBiomes land, BiomeResolver chain, boolean known) {}

	/** A frame's surface table cannot answer for a cave where the seed selects the region. */
	Audit audit(Preset preset, RegistryAccess registries, long seed) {
		SurfaceBiomes land = this.land(preset);
		if (this.built instanceof FixedBiomeSource) {
			return new Audit(land, this.source, !ModLoaderUtil.isLoaded(OptionalHooks.BIOLITH) && !ModLoaderUtil.isLoaded(OptionalHooks.LITHOSTITCHED));
		}
		if (this.overview == null || this.overview.needsAServer() || !(this.built instanceof RTFMultiNoiseBiomeSource multiNoise)) {
			return new Audit(land, this.source, false);
		}
		BiomeResolver chain = TBCompat.isEnabled() ? AuditBiomeTable.seeded(registries, preset, multiNoise.reterraforged$parameters(), seed) : this.source;
		return new Audit(land, chain, true);
	}

	static Climate.Sampler climate(Preset preset, Function<CellSampler.Field, DensityFunction> field) {
		var sampler = new Climate.Sampler(field.apply(CellSampler.Field.TEMPERATURE), field.apply(CellSampler.Field.MOISTURE), field.apply(CellSampler.Field.CONTINENT),
			field.apply(CellSampler.Field.EROSION), PresetNoiseRouterData.climateDepth(preset, field.apply(CellSampler.Field.HEIGHT)), field.apply(CellSampler.Field.WEIRDNESS),
			List.of());
		if ((Object) sampler instanceof TBClimateSampler regions) regions.setUniqueness(field.apply(CellSampler.Field.BIOME_REGION));
		return sampler;
	}

	/**
	 * For one frame, whose cells one thread asks for one after the other. Copies what it needs of the preset.
	 *
	 * @param heightmap of the context the cells come from, which has to stay open
	 * @param samples where the cells of the frame lie
	 */
	BiomeMap.Places places(Preset preset, Heightmap heightmap, ReadyPreviewBase.Viewport samples) {
		var climate = new CellClimate(preset, heightmap.levels().biomeRules.active());
		SurfaceBiomes land = this.land(preset);
		if (land != null) land.decideFor(climate.sampler, climate.place);
		return new BiomeMap.Places() {
			private BiomeGround.Frame frame;

			@Override
			public void frame(BiomeGround.Frame frame) {
				this.frame = frame;
			}

			@Override
			public ResourceKey<Biome> biome(Cell cell, int x, int z) {
				climate.read(cell, heightmap);
				if (climate.place.sites() != null) {
					climate.ground = this.frame != null ? BiomeGround.preview(cell, heightmap, this.frame, x, z)
						: BiomeGround.read(cell, heightmap, x, z, climate.solved, null);
				}
				int surfaceY = heightmap.levels().scale(Math.max(cell.height, Math.max(heightmap.levels().water, cell.fluvialWaterLevel)));
				Holder<Biome> biome = SurfaceBiomes.resolve(QuartPos.fromBlock(samples.blockX(x)), QuartPos.fromBlock(surfaceY),
					QuartPos.fromBlock(samples.blockZ(z)), climate.sampler, PreviewBiomes.this.source);
				return biome.unwrapKey().orElse(null);
			}
		};
	}

	/** The climate functions of a world with a preset, which read one given cell wherever they are asked instead of the terrain there. */
	private static final class CellClimate implements BiomeGround.Source {
		private final boolean solved;
		private BiomeGround ground;

		@Override
		public BiomeGround at(int x, int z) {
			return this.ground;
		}
		private final Set<CellSampler.Field> fields = EnumSet.noneOf(CellSampler.Field.class);
		private final float[] values = new float[CellSampler.Field.values().length];
		private final Climate.Sampler sampler;
		private final ManagedClimate.Place place;

		private CellClimate(Preset preset, boolean usesGround) {
			this.solved = usesGround && preset.rivers().hydrologyMode == HydrologyMode.REALISTIC;
			this.sampler = climate(preset, this::value);
			this.place = new ManagedClimate.Place(this.value(CellSampler.Field.TERRITORY), this.value(CellSampler.Field.BIOME_REGION), this.value(CellSampler.Field.LAND),
				this.value(CellSampler.Field.FORMATION), this.value(CellSampler.Field.WARMTH), this.value(CellSampler.Field.HEIGHT), usesGround ? this : null);
		}

		private void read(Cell cell, Heightmap heightmap) {
			for (CellSampler.Field field : this.fields) this.values[field.ordinal()] = field.read(cell, heightmap);
		}

		private DensityFunction value(CellSampler.Field field) {
			this.fields.add(field);
			return new Value(this.values, field.ordinal());
		}
	}

	private record Value(float[] values, int index) implements DensityFunction.SimpleFunction {
		@Override
		public double compute(FunctionContext place) {
			return this.values[this.index];
		}

		@Override
		public double minValue() {
			return Double.NEGATIVE_INFINITY;
		}

		@Override
		public double maxValue() {
			return Double.POSITIVE_INFINITY;
		}

		@Override
		public KeyDispatchDataCodec<? extends DensityFunction> codec() {
			throw new UnsupportedOperationException("The climate of a preview's cell is not stored");
		}
	}
}
