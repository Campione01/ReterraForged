package raccoonman.reterraforged.world.worldgen.biome.modifier;

import java.util.List;
import java.util.function.Supplier;

import net.minecraft.core.HolderSet;
import net.minecraft.world.level.levelgen.feature.ConfiguredFeature;
import net.minecraft.world.level.levelgen.placement.PlacedFeature;

public interface BiomeGenerationSettingsAccess {
	List<HolderSet<PlacedFeature>> reterraforged$getFeatures();

	void reterraforged$setFlowerFeatures(Supplier<List<ConfiguredFeature<?, ?>>> flowerFeatures);
}
