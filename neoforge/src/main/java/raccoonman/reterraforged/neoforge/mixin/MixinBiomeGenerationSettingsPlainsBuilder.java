package raccoonman.reterraforged.neoforge.mixin;

import java.util.List;

import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

import net.minecraft.core.Holder;
import net.minecraft.world.level.biome.BiomeGenerationSettings;
import net.minecraft.world.level.levelgen.placement.PlacedFeature;
import raccoonman.reterraforged.world.worldgen.biome.modifier.neoforge.PlainBuilderFeaturesAccess;

@Mixin(BiomeGenerationSettings.PlainBuilder.class)
public abstract class MixinBiomeGenerationSettingsPlainsBuilder implements PlainBuilderFeaturesAccess {
	@Shadow
	@Final
	protected List<List<Holder<PlacedFeature>>> features;

	@Override
	public List<List<Holder<PlacedFeature>>> reterraforged$getFeatures() {
		return this.features;
	}
}
