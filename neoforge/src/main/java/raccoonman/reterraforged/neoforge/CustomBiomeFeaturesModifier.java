package raccoonman.reterraforged.neoforge;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import com.mojang.serialization.MapCodec;

import net.minecraft.core.Holder;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeGenerationSettings;
import net.minecraft.world.level.biome.FeatureSorter;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.placement.PlacedFeature;
import net.neoforged.neoforge.common.util.Lazy;
import net.neoforged.neoforge.common.world.BiomeGenerationSettingsBuilder;
import net.neoforged.neoforge.common.world.BiomeModifier;
import net.neoforged.neoforge.common.world.ModifiableBiomeInfo.BiomeInfo;
import net.neoforged.neoforge.event.level.LevelEvent;
import net.neoforged.neoforge.server.ServerLifecycleHooks;
import raccoonman.reterraforged.RTFCommon;
import raccoonman.reterraforged.world.worldgen.RTFRandomState;
import raccoonman.reterraforged.world.worldgen.biome.CustomBiomeFeatures;

/** Lets {@link CustomBiomeFeatures} change the biomes while a server starts, after the modifiers of every other mod. */
final class CustomBiomeFeaturesModifier implements BiomeModifier {
	static final MapCodec<CustomBiomeFeaturesModifier> CODEC = MapCodec.unit(new CustomBiomeFeaturesModifier());

	private CustomBiomeFeaturesModifier() {
	}

	@Override
	public void modify(Holder<Biome> biome, Phase phase, BiomeInfo.Builder builder) {
		MinecraftServer server = ServerLifecycleHooks.getCurrentServer();
		if (phase != Phase.AFTER_EVERYTHING || server == null) return;
		CustomBiomeFeatures features = CustomBiomeFeatures.of(server.registryAccess());
		if (features != null && features.changes(biome)) {
			features.change(biome, builder.getGenerationSettings().getFeatures(CustomBiomeFeatures.STEP));
		}
	}

	@Override
	public MapCodec<CustomBiomeFeaturesModifier> codec() {
		return CODEC;
	}

	/** The biomes belong to all dimensions, RTF's trees only to its own terrain: other generators go on with the lists they would have without RTF. */
	static void levelLoaded(LevelEvent.Load event) {
		if (!(event.getLevel() instanceof ServerLevel level)) return;
		CustomBiomeFeatures features = CustomBiomeFeatures.of(level.registryAccess());
		if (features == null) return;
		ChunkGenerator generator = level.getChunkSource().getGenerator();
		if (generator.getBiomeSource().possibleBiomes().stream().noneMatch(features::changes)) return;
		if ((Object) level.getChunkSource().randomState() instanceof RTFRandomState state && state.generatorContext() != null) {
			try {
				generator.validate();
				return;
			} catch (IllegalStateException cycle) {
				RTFCommon.LOGGER.error("The features of {} cannot be put in order together with RTF's trees, its biomes keep the trees they had", level.dimension().location(), cycle);
			}
		}
		removeFrom(generator);
	}

	private static void removeFrom(ChunkGenerator generator) {
		var access = (GeneratorFeaturesAccess) generator;
		Function<Holder<Biome>, BiomeGenerationSettings> changed = access.reterraforged$getGenerationSettingsGetter();
		Map<Holder<Biome>, BiomeGenerationSettings> former = new HashMap<>();
		for (Holder<Biome> biome : generator.getBiomeSource().possibleBiomes()) {
			List<Holder<PlacedFeature>> listed = CustomBiomeFeatures.former(biome);
			if (listed == null) continue;
			BiomeGenerationSettings settings = changed.apply(biome);
			// A flat world without decoration lists no plants, whatever the biome has.
			if (!plants(settings).equals(plants(biome.value().getGenerationSettings()))) continue;
			var builder = new BiomeGenerationSettingsBuilder(settings);
			List<Holder<PlacedFeature>> plants = builder.getFeatures(CustomBiomeFeatures.STEP);
			plants.clear();
			plants.addAll(listed);
			former.put(biome, builder.build());
		}
		Function<Holder<Biome>, BiomeGenerationSettings> settings = biome -> {
			BiomeGenerationSettings own = former.get(biome);
			return own != null ? own : changed.apply(biome);
		};
		access.reterraforged$setGenerationSettingsGetter(settings);
		access.reterraforged$setFeaturesPerStep(Lazy.of(() -> FeatureSorter.buildFeaturesPerStep(
			List.copyOf(generator.getBiomeSource().possibleBiomes()), biome -> settings.apply(biome).features(), true)));
	}

	private static List<Holder<PlacedFeature>> plants(BiomeGenerationSettings settings) {
		int step = CustomBiomeFeatures.STEP.ordinal();
		return step < settings.features().size() ? settings.features().get(step).stream().toList() : List.of();
	}
}
