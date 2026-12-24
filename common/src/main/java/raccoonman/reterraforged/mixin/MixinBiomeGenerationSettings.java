package raccoonman.reterraforged.mixin;

import java.util.List;
import java.util.function.Supplier;

import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.Shadow;

import net.minecraft.core.HolderSet;
import net.minecraft.world.level.biome.BiomeGenerationSettings;
import net.minecraft.world.level.levelgen.feature.ConfiguredFeature;
import net.minecraft.world.level.levelgen.placement.PlacedFeature;
import raccoonman.reterraforged.world.worldgen.biome.modifier.BiomeGenerationSettingsAccess;

//TODO do this with access wideners instead
@Deprecated
@Mixin(BiomeGenerationSettings.class)
public abstract class MixinBiomeGenerationSettings implements BiomeGenerationSettingsAccess {
	@Shadow @Final private List<HolderSet<PlacedFeature>> features;
	@Shadow @Final @Mutable private Supplier<List<ConfiguredFeature<?, ?>>> flowerFeatures;

	@Override
	public List<HolderSet<PlacedFeature>> reterraforged$getFeatures() {
		return this.features;
	}

	@Override
	public void reterraforged$setFlowerFeatures(Supplier<List<ConfiguredFeature<?, ?>>> flowerFeatures) {
		this.flowerFeatures = flowerFeatures;
	}
}
