package raccoonman.reterraforged.neoforge;

import java.util.List;
import java.util.function.Function;
import java.util.function.Supplier;

import net.minecraft.core.Holder;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeGenerationSettings;
import net.minecraft.world.level.biome.FeatureSorter;

/** What a chunk generator places in its biomes, and in which order. Every generator has it; change both or neither, before it makes a chunk. */
public interface GeneratorFeaturesAccess {

	Function<Holder<Biome>, BiomeGenerationSettings> reterraforged$getGenerationSettingsGetter();

	void reterraforged$setGenerationSettingsGetter(Function<Holder<Biome>, BiomeGenerationSettings> settings);

	/** @param features a {@code Lazy} of NeoForge, which the generator empties when it refreshes the order */
	void reterraforged$setFeaturesPerStep(Supplier<List<FeatureSorter.StepFeatureData>> features);
}
