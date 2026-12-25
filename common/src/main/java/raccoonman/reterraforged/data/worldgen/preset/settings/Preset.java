package raccoonman.reterraforged.data.worldgen.preset.settings;

import java.util.Collections;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;

import com.google.gson.JsonElement;
import com.mojang.serialization.Codec;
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
import raccoonman.reterraforged.data.worldgen.preset.PresetBiomeModifierData;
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
import raccoonman.reterraforged.world.worldgen.biome.modifier.BiomeModifier;
import raccoonman.reterraforged.world.worldgen.biome.modifier.BiomeModifiers;
import raccoonman.reterraforged.world.worldgen.noise.module.Noise;
import raccoonman.reterraforged.world.worldgen.structure.rule.StructureRule;

public record Preset(WorldSettings world, SurfaceSettings surface, CaveSettings caves, ClimateSettings climate, TerrainSettings terrain, IslandSettings island, FakeWaterBiomeSettings fakeWaterBiomes, RiverSettings rivers, FilterSettings filters, StructureSettings structures, MiscellaneousSettings miscellaneous, FluvialErosionSettings fluvialErosion, Map<ResourceLocation, OverworldTerrainOverride> overworldTerrainOverrides) {
	// Preserve the original field group and its JSON field order.
	private static final MapCodec<Preset> BASE_CODEC = RecordCodecBuilder.mapCodec(instance -> instance.group(
		WorldSettings.CODEC.fieldOf("world").forGetter(Preset::world),
		SurfaceSettings.CODEC.optionalFieldOf("surface", new SurfaceSettings(new SurfaceSettings.Erosion(30, 140, 40, 95, 0.65F, 0.475F, 0.4F))).forGetter(Preset::surface),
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

	public static final Codec<Preset> DIRECT_CODEC = RecordCodecBuilder.create(instance -> instance.group(
		BASE_CODEC.forGetter(preset -> preset),
		fluvialErosionField().forGetter(Preset::fluvialErosion),
		Codec.unboundedMap(ResourceLocation.CODEC, OverworldTerrainOverride.CODEC)
			.optionalFieldOf("overworldTerrainOverrides", Map.of()).forGetter(Preset::overworldTerrainOverrides)
	).apply(instance, Preset::withExtraSettings));
	
	@Deprecated
	public static final ResourceKey<Preset> KEY = RTFRegistries.createKey(RTFRegistries.PRESET, "preset");

	public Preset(WorldSettings world, SurfaceSettings surface, CaveSettings caves, ClimateSettings climate, TerrainSettings terrain, IslandSettings island, FakeWaterBiomeSettings fakeWaterBiomes, RiverSettings rivers, FilterSettings filters, StructureSettings structures, MiscellaneousSettings miscellaneous) {
		this(world, surface, caves, climate, terrain, island, fakeWaterBiomes, rivers, filters, structures, miscellaneous, FluvialErosionSettings.makeDefault());
	}

	public Preset(WorldSettings world, SurfaceSettings surface, CaveSettings caves, ClimateSettings climate, TerrainSettings terrain, IslandSettings island, FakeWaterBiomeSettings fakeWaterBiomes, RiverSettings rivers, FilterSettings filters, StructureSettings structures, MiscellaneousSettings miscellaneous, FluvialErosionSettings fluvialErosion) {
		this(world, surface, caves, climate, terrain, island, fakeWaterBiomes, rivers, filters, structures, miscellaneous, fluvialErosion, Map.of());
	}

	public Preset {
		overworldTerrainOverrides = Collections.unmodifiableMap(new TreeMap<>(overworldTerrainOverrides));
	}

	public Preset withOverworldTerrainOverrides(Map<ResourceLocation, OverworldTerrainOverride> overrides) {
		return this.withExtraSettings(this.fluvialErosion, overrides);
	}

	private Preset withExtraSettings(FluvialErosionSettings settings, Map<ResourceLocation, OverworldTerrainOverride> overrides) {
		return new Preset(this.world, this.surface, this.caves, this.climate, this.terrain, this.island, this.fakeWaterBiomes, this.rivers, this.filters, this.structures, this.miscellaneous, settings, overrides);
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
		return new Preset(this.world.copy(), this.surface.copy(), this.caves.copy(), this.climate.copy(), this.terrain.copy(), this.island.copy(), this.fakeWaterBiomes.copy(), this.rivers.copy(), this.filters.copy(), this.structures.copy(), this.miscellaneous.copy(), this.fluvialErosion.copy(), this.overworldTerrainOverrides);
	}

	public HolderLookup.Provider buildPatch(RegistryAccess registries) {
		return this.buildPatch(registries, false);
	}

	/** Builds the preset patch for datapack serialization, using holders owned by the patch for the generated overworld stem. */
	public HolderLookup.Provider buildDatapackPatch(RegistryAccess registries) {
		return this.buildPatch(registries, true);
	}

	private HolderLookup.Provider buildPatch(RegistryAccess registries, boolean datapackSerialization) {
		this.world.controlPoints.requireValid();
		RegistrySetBuilder builder = new RegistrySetBuilder();
		this.addPatch(builder, RTFRegistries.PRESET, (preset, ctx) -> ctx.register(KEY, preset));
		this.addPatch(builder, RTFRegistries.NOISE, PresetNoiseData::bootstrap);
		this.addPatch(builder, BiomeModifiers.registryKey(), PresetBiomeModifierData::bootstrap);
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
		builder.add(Registries.LEVEL_STEM, ctx -> PresetLevelStems.bootstrap(ctx, registries, datapackSerialization));

		Cloner.Factory factory = new Cloner.Factory();
		RegistryAccess source = patchSource(PresetLevelStems.withStemRegistry(registries), factory);
		return builder.buildPatch(RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY), source, factory).patches();
	}

	// A registry's namespace says nothing about whether we can clone its values. A by-name
	// codec only resolves references and must not replace the world's direct element codec.
	static RegistryAccess patchSource(RegistryAccess registries, Cloner.Factory factory) {
		var supported = new java.util.HashSet<ResourceKey<? extends Registry<?>>>();
		RegistryDataLoader.WORLDGEN_REGISTRIES.forEach(data -> {
			data.runWithArguments(factory::addCodec);
			supported.add(data.key());
		});
		if (supported.add(Registries.STRUCTURE_SET)) {
			factory.addCodec(Registries.STRUCTURE_SET, net.minecraft.world.level.levelgen.structure.StructureSet.DIRECT_CODEC);
		}
		factory.addCodec(Registries.LEVEL_STEM, LevelStem.CODEC);
		factory.addCodec(RTFRegistries.NOISE, Noise.DIRECT_CODEC);
		factory.addCodec(BiomeModifiers.registryKey(), BiomeModifiers.registryCodec());
		factory.addCodec(RTFRegistries.STRUCTURE_RULE, StructureRule.DIRECT_CODEC);
		factory.addCodec(RTFRegistries.PRESET, Preset.DIRECT_CODEC);
		Collections.addAll(supported, Registries.LEVEL_STEM, RTFRegistries.NOISE, BiomeModifiers.registryKey(),
			RTFRegistries.STRUCTURE_RULE, RTFRegistries.PRESET);
		return new RegistryAccess.ImmutableRegistryAccess(registries.registries().filter(entry -> supported.contains(entry.key())));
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
