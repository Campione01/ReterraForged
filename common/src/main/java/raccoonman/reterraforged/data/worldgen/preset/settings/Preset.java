package raccoonman.reterraforged.data.worldgen.preset.settings;

import java.util.Collections;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;

import com.google.gson.JsonElement;
import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.JsonOps;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

import net.minecraft.core.Cloner;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.RegistrySetBuilder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.worldgen.BootstrapContext;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.resources.RegistryDataLoader;
import net.minecraft.world.level.dimension.LevelStem;
import raccoonman.reterraforged.data.worldgen.compat.terrablender.TBNoiseRouterData;
import raccoonman.reterraforged.data.worldgen.preset.PresetBiomeData;
import raccoonman.reterraforged.data.worldgen.preset.PresetConfiguredCarvers;
import raccoonman.reterraforged.data.worldgen.preset.PresetConfiguredFeatures;
import raccoonman.reterraforged.data.worldgen.preset.PresetDimensionTypes;
import raccoonman.reterraforged.data.worldgen.preset.PresetLevelStems;
import raccoonman.reterraforged.data.worldgen.preset.PresetNoiseData;
import raccoonman.reterraforged.data.worldgen.preset.PresetNoiseGeneratorSettings;
import raccoonman.reterraforged.data.worldgen.preset.PresetNoiseRouterData;
import raccoonman.reterraforged.data.worldgen.preset.PresetPlacedFeatures;
import raccoonman.reterraforged.data.worldgen.preset.PresetStructureRuleData;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialErosionSettings;
import raccoonman.reterraforged.registries.RTFRegistries;
import raccoonman.reterraforged.world.worldgen.noise.module.Noise;
import raccoonman.reterraforged.world.worldgen.structure.rule.StructureRule;

/**
 * {@code rulesVersion} says which rules the world of this preset follows; {@link WorldRules} has the numbers and how a rule asks.
 */
public record Preset(WorldSettings world, SurfaceSettings surface, CaveSettings caves, ClimateSettings climate, TerrainSettings terrain, IslandSettings island,
		FakeWaterBiomeSettings fakeWaterBiomes, RiverSettings rivers, FilterSettings filters, StructureSettings structures, MiscellaneousSettings miscellaneous,
		FluvialErosionSettings fluvialErosion, Map<ResourceLocation, OverworldTerrainOverride> overworldTerrainOverrides, int rulesVersion, BiomeSettings biomes,
		GlacierSettings glaciers) {
	// Preserve the original field group and its JSON field order.
	private static final MapCodec<Preset> BASE_CODEC = RecordCodecBuilder.mapCodec(instance -> instance.group(
		WorldSettings.CODEC.fieldOf("world").forGetter(Preset::world),
		SurfaceSettings.presetField(new SurfaceSettings(new SurfaceSettings.Erosion(30, 140, 40, 95, 0.65F, 0.475F, 0.4F)))
			.forGetter(preset -> preset.surface.active(preset.filters)),
		CaveSettings.CODEC.optionalFieldOf("caves", new CaveSettings(0.0F, 1.5625F, 1.0F, 1.0F, 1.0F, 0.14285715F, 0.07F, 0.02F, true, false)).forGetter(Preset::caves),
		ClimateSettings.CODEC.fieldOf("climate").forGetter(Preset::climate),
		TerrainSettings.CODEC.fieldOf("terrain").forGetter(Preset::terrain),
		IslandSettings.CODEC.optionalFieldOf("island", IslandSettings.makeDefault()).forGetter(Preset::island),
		FakeWaterBiomeSettings.CODEC.optionalFieldOf("fakeWaterBiomes", FakeWaterBiomeSettings.makeDefault()).forGetter(Preset::fakeWaterBiomes),
		RiverSettings.CODEC.fieldOf("rivers").forGetter(Preset::rivers),
		FilterSettings.CODEC.fieldOf("filters").forGetter(Preset::filters),
		StructureSettings.CODEC.fieldOf("structures").forGetter(Preset::structures),
		MiscellaneousSettings.CODEC.fieldOf("miscellaneous").forGetter(Preset::miscellaneous)
	).apply(instance, Preset::new));

	public static final Codec<Preset> DIRECT_CODEC = RecordCodecBuilder.<Preset>create(instance -> instance.group(
		BASE_CODEC.forGetter(preset -> preset),
		fluvialErosionField().forGetter(Preset::fluvialErosion),
		Codec.unboundedMap(ResourceLocation.CODEC, OverworldTerrainOverride.CODEC)
			.optionalFieldOf("overworldTerrainOverrides", Map.of()).forGetter(Preset::overworldTerrainOverrides),
		PresetCodecs.omittedAtDefault(WorldRules.CODEC, WorldRules.KEY, WorldRules.ORIGINAL).forGetter(Preset::rulesVersion),
		BiomeSettings.FIELD.forGetter(Preset::biomes),
		GlacierSettings.FIELD.forGetter(Preset::glaciers)
	).apply(instance, Preset::withExtraSettings)).validate(preset ->
		preset.rulesVersion != WorldRules.EXTRA_AIR && (preset.world.properties.airSections != 0 || preset.world.properties.heightReference != 0)
			? DataResult.error(() -> "Height options require world rules " + WorldRules.EXTRA_AIR)
			: DataResult.success(preset));
	
	@Deprecated
	public static final ResourceKey<Preset> KEY = RTFRegistries.createKey(RTFRegistries.PRESET, "preset");

	public Preset(WorldSettings world, SurfaceSettings surface, CaveSettings caves, ClimateSettings climate, TerrainSettings terrain, IslandSettings island, FakeWaterBiomeSettings fakeWaterBiomes, RiverSettings rivers, FilterSettings filters, StructureSettings structures, MiscellaneousSettings miscellaneous) {
		this(world, surface, caves, climate, terrain, island, fakeWaterBiomes, rivers, filters, structures, miscellaneous, FluvialErosionSettings.makeDefault());
	}

	public Preset(WorldSettings world, SurfaceSettings surface, CaveSettings caves, ClimateSettings climate, TerrainSettings terrain, IslandSettings island, FakeWaterBiomeSettings fakeWaterBiomes, RiverSettings rivers, FilterSettings filters, StructureSettings structures, MiscellaneousSettings miscellaneous, FluvialErosionSettings fluvialErosion) {
		this(world, surface, caves, climate, terrain, island, fakeWaterBiomes, rivers, filters, structures, miscellaneous, fluvialErosion, Map.of(), WorldRules.ORIGINAL, new BiomeSettings());
	}

	/** Constructor used by add-ons compiled before the glacier group. */
	@Deprecated
	public Preset(WorldSettings world, SurfaceSettings surface, CaveSettings caves, ClimateSettings climate, TerrainSettings terrain, IslandSettings island,
			FakeWaterBiomeSettings fakeWaterBiomes, RiverSettings rivers, FilterSettings filters, StructureSettings structures, MiscellaneousSettings miscellaneous,
			FluvialErosionSettings fluvialErosion, Map<ResourceLocation, OverworldTerrainOverride> overrides, int rulesVersion, BiomeSettings biomes) {
		this(world, surface, caves, climate, terrain, island, fakeWaterBiomes, rivers, filters, structures, miscellaneous, fluvialErosion, overrides, rulesVersion, biomes, new GlacierSettings());
	}

	public Preset {
		overworldTerrainOverrides = Collections.unmodifiableMap(new TreeMap<>(overworldTerrainOverrides));
	}

	public Preset withOverworldTerrainOverrides(Map<ResourceLocation, OverworldTerrainOverride> overrides) {
		return this.withExtraSettings(this.fluvialErosion, overrides, this.rulesVersion, this.biomes, this.glaciers);
	}

	public Preset withFluvialErosion(FluvialErosionSettings settings) {
		return this.withExtraSettings(settings, this.overworldTerrainOverrides, this.rulesVersion, this.biomes, this.glaciers);
	}

	public Preset withBiomes(BiomeSettings settings) {
		return this.withExtraSettings(this.fluvialErosion, this.overworldTerrainOverrides, this.rulesVersion, settings, this.glaciers);
	}

	public boolean waterfallsEnabled() {
		return this.rulesVersion >= WorldRules.WATERFALLS && this.rivers.hydrologyMode == HydrologyMode.REALISTIC && this.rivers.waterfalls.enabled;
	}

	public boolean tallFallsEnabled() {
		return this.waterfallsEnabled() && this.rivers.waterfalls.tallFalls;
	}

	public boolean glaciersEnabled() {
		return this.rulesVersion >= WorldRules.GLACIERS && this.rivers.hydrologyMode == HydrologyMode.REALISTIC && this.glaciers.enabled;
	}

	public boolean flowPushesSwimmers() {
		return this.rulesVersion >= WorldRules.FLOW_PUSHES_SWIMMERS && this.rivers.hydrologyMode == HydrologyMode.REALISTIC && this.rivers.flowPushesSwimmers;
	}

	public boolean quietFlowParticles() {
		return this.rulesVersion >= WorldRules.QUIET_FLOW_PARTICLES && this.rivers.hydrologyMode == HydrologyMode.REALISTIC && this.rivers.quietFlowParticles;
	}

	public boolean stratovolcanoEnabled() {
		return this.rulesVersion >= WorldRules.STRATOVOLCANOES && this.terrain.stratovolcano.enabled;
	}

	public boolean subOctaveDetailEnabled() {
		return this.rulesVersion >= WorldRules.SUB_OCTAVE_DETAIL && this.terrain.subOctaveDetail;
	}

	public boolean fitVillageSlope() {
		return this.rulesVersion >= WorldRules.FIT_VILLAGE_SLOPE && this.structures.fitVillageSlope;
	}

	/** Whether RTF shares the land of this world out among the biome mods, by {@link #biomes()} and in a climate sized to its continents. */
	public boolean managesBiomes() {
		return this.rulesVersion >= WorldRules.BIOME_MANAGEMENT && this.biomes.enabled;
	}

	/** The depth of the sea in blocks that the land of this world is made with: from {@link WorldRules#OCEAN_DEPTH} on as far as the world has room for it. */
	public int oceanDepth() {
		WorldSettings.Properties properties = this.world.properties;
		return this.rulesVersion >= WorldRules.OCEAN_DEPTH ? properties.effectiveOceanDepth() : properties.oceanDepth;
	}

	/** A copy of {@link #terrain()} as the landforms of this world follow it: from {@link WorldRules#TERRAIN_SCALES} on within its limits, before it with those scales at 1.0. */
	public TerrainSettings landforms() {
		TerrainSettings settings = this.terrain.copy();
		if (this.rulesVersion >= WorldRules.TERRAIN_SCALES) {
			settings.limitHorizontalScales();
		} else {
			settings.resetAddedScales();
		}
		return settings;
	}

	/**
	 * This preset as a world that does not exist yet gets it, with the present rules; never for the preset of an existing world. The
	 * new world owns its height choice independently of the source preset.
	 */
	public Preset forNewWorld() {
		var world = this.world.copy();
		world.properties.worldHeight = WorldHeight.get(world.properties);
		world.properties.airSections = 0;
		world.properties.heightReference = 0;
		var made = new Preset(world, this.surface, this.caves, this.climate, this.terrain.copy(), this.island, this.fakeWaterBiomes, this.rivers.copy(),
			this.filters, this.structures.copy(), this.miscellaneous, this.fluvialErosion, this.overworldTerrainOverrides, WorldRules.CURRENT, this.biomes, this.glaciers.copy());
		// Only the first promotion sets defaults. A saved current preset owns its choices, including omitted switches.
		if (this.rulesVersion < WorldRules.STRATOVOLCANOES && made.terrain.stratovolcano.absent()) {
			made.terrain.stratovolcano.enabled = true;
		}
		if (this.rulesVersion < WorldRules.WATERFALLS) {
			made.rivers.waterfalls.enabled = true;
			made.rivers.waterfalls.tallFalls = true;
			made.rivers.flowPushesSwimmers = true;
			made.rivers.quietFlowParticles = true;
			made.glaciers.enabled = true;
			made.glaciers.tunnels = true;
			made.glaciers.meltwater = true;
			made.terrain.subOctaveDetail = true;
			made.structures.fitVillageSlope = true;
		}
		return made;
	}

	private Preset withExtraSettings(FluvialErosionSettings settings, Map<ResourceLocation, OverworldTerrainOverride> overrides, int rulesVersion, BiomeSettings biomes, GlacierSettings glaciers) {
		return new Preset(this.world, this.surface, this.caves, this.climate, this.terrain, this.island, this.fakeWaterBiomes, this.rivers, this.filters, this.structures, this.miscellaneous, settings, overrides, rulesVersion, biomes, glaciers);
	}

	private static MapCodec<FluvialErosionSettings> fluvialErosionField() {
		String name = "fluvialErosion";
		Codec<FluvialErosionSettings> codec = FluvialErosionSettings.CODEC;
		JsonElement defaults = codec.encodeStart(JsonOps.INSTANCE, FluvialErosionSettings.makeDefault()).getOrThrow();
		return MapCodec.of(
			codec.optionalFieldOf(name).comap(settings -> {
				boolean isDefault = codec.encodeStart(JsonOps.INSTANCE, settings).result().filter(defaults::equals).isPresent();
				return isDefault ? Optional.empty() : Optional.of(settings);
			}),
			PresetCodecs.strictOptionalFieldFrom(codec, name, FluvialErosionSettings::makeDefault)
		);
	}
	
	public Preset copy() {
		return new Preset(this.world.copy(), this.surface.copy(), this.caves.copy(), this.climate.copy(), this.terrain.copy(), this.island.copy(), this.fakeWaterBiomes.copy(), this.rivers.copy(), this.filters.copy(), this.structures.copy(), this.miscellaneous.copy(), this.fluvialErosion.copy(), this.overworldTerrainOverrides, this.rulesVersion, this.biomes.copy(), this.glaciers.copy());
	}

	@SuppressWarnings("unchecked")
	public HolderLookup.Provider buildPatch(RegistryAccess registries) {
		RegistrySetBuilder builder = new RegistrySetBuilder();
		this.addPatch(builder, RTFRegistries.PRESET, (preset, ctx) -> ctx.register(KEY, preset));
		this.addPatch(builder, RTFRegistries.NOISE, PresetNoiseData::bootstrap);
		this.addPatch(builder, RTFRegistries.STRUCTURE_RULE, PresetStructureRuleData::bootstrap);
		this.addPatch(builder, Registries.CONFIGURED_FEATURE, (preset, ctx) -> {
			PresetConfiguredFeatures.bootstrap(preset, ctx);
		});
		this.addPatch(builder, Registries.CONFIGURED_CARVER, (preset, ctx) -> {
			PresetConfiguredCarvers.bootstrap(preset, ctx);
		});
		this.addPatch(builder, Registries.PLACED_FEATURE, PresetPlacedFeatures::bootstrap);
		this.addPatch(builder, Registries.BIOME, PresetBiomeData::bootstrap);
		this.addPatch(builder, Registries.DIMENSION_TYPE, PresetDimensionTypes::bootstrap);
		this.addPatch(builder, Registries.DENSITY_FUNCTION, (preset, ctx) -> {
			PresetNoiseRouterData.bootstrap(preset, ctx);
			TBNoiseRouterData.bootstrap(ctx);
		});
		this.addPatch(builder, Registries.NOISE_SETTINGS, PresetNoiseGeneratorSettings::bootstrap);
		builder.add(Registries.LEVEL_STEM, ctx -> PresetLevelStems.bootstrap(ctx, registries));

		Cloner.Factory factory = new Cloner.Factory();
		RegistryDataLoader.WORLDGEN_REGISTRIES.forEach(registryData -> registryData.runWithArguments(factory::addCodec));
		// 添加其他已加载的注册表，确保所有注册表都有克隆器
		registries.registries().forEach(entry -> {
			ResourceKey<? extends Registry<?>> key = entry.key();
			Registry<?> registry = entry.value();
			try {
				Codec<?> codec = registry.byNameCodec();
				// 未经检查的转换，但这是安全的，因为编解码器与注册表类型匹配
				factory.addCodec((ResourceKey) key, (Codec) codec);
			} catch (UnsupportedOperationException e) {
				// 某些注册表可能没有byNameCodec，忽略
			}
		});
		factory.addCodec(Registries.LEVEL_STEM, LevelStem.CODEC);
		factory.addCodec(RTFRegistries.NOISE, Noise.DIRECT_CODEC);
		factory.addCodec(RTFRegistries.STRUCTURE_RULE, StructureRule.DIRECT_CODEC);
		factory.addCodec(RTFRegistries.PRESET, Preset.DIRECT_CODEC);
		return builder.buildPatch(RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY),
			PresetLevelStems.withStemRegistry(registries), factory).patches();
	}
	
	private <T> void addPatch(RegistrySetBuilder builder, ResourceKey<? extends Registry<T>> key, Patch<T> patch) {
    	builder.add(key, (ctx) -> {
    		patch.apply(this, ctx);
    	});
    }
    
	private interface Patch<T> {
        void apply(Preset preset, BootstrapContext<T> ctx);
	}
}
