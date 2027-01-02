package raccoonman.reterraforged.mixin;

import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.feature.AbstractHugeMushroomFeature;
import net.minecraft.world.level.levelgen.feature.BlockBlobFeature;
import net.minecraft.world.level.levelgen.feature.ConfiguredFeature;
import net.minecraft.world.level.levelgen.feature.Feature;
import net.minecraft.world.level.levelgen.feature.IcebergFeature;
import net.minecraft.world.level.levelgen.feature.LakeFeature;
import net.minecraft.world.level.levelgen.feature.SpringFeature;
import net.minecraft.world.level.levelgen.feature.TreeFeature;
import net.minecraft.world.level.levelgen.feature.UnderwaterMagmaFeature;
import net.minecraft.world.level.levelgen.feature.configurations.FeatureConfiguration;
import raccoonman.reterraforged.compat.tsuki.HotSpring;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.RTFRandomState;
import raccoonman.reterraforged.world.worldgen.feature.ConeCover;
import raccoonman.reterraforged.world.worldgen.surface.fluvial.FluvialFeatureGuard;

@Mixin(ConfiguredFeature.class)
class MixinConfiguredFeature {
	@Shadow
	@Final
	private Feature<?> feature;
	@Shadow
	@Final
	private FeatureConfiguration config;

	// REALISTIC: the game's trees, huge mushrooms, forest rocks, underwater magma and icebergs and the hot spring of Tsuki are not placed in river water, its pools and lava springs not in a glacier (FluvialFeatureGuard). Every other
	// feature passes the first type test untouched; without a fluvial overlay the covered ones pass a null check. Far-view mods place features in levels of
	// their own, which may refuse to name a server level, so only the game's own are asked.
	@Inject(
		method = "place",
		at = @At("HEAD"),
		cancellable = true
	)
	private void reterraforged$keepTrunksAndRocksOutOfRivers(WorldGenLevel level, ChunkGenerator generator, RandomSource random, BlockPos origin, CallbackInfoReturnable<Boolean> callback) {
		Feature<?> feature = this.feature;
		if((feature instanceof TreeFeature || feature instanceof AbstractHugeMushroomFeature || feature instanceof BlockBlobFeature || feature instanceof UnderwaterMagmaFeature
			|| feature instanceof IcebergFeature || feature instanceof LakeFeature || feature instanceof SpringFeature ||feature == Feature.ICE_SPIKE || feature == Feature.DISK || feature == HotSpring.FEATURE) && (level instanceof WorldGenRegion || level instanceof ServerLevel)) {
			RandomState randomState = level.getLevel().getChunkSource().randomState();
			if((Object) randomState instanceof RTFRandomState rtfRandomState) {
				GeneratorContext generatorContext = rtfRandomState.generatorContext();
				if(generatorContext != null && feature instanceof TreeFeature && ConeCover.refusesTree(level, generatorContext, origin, this.config)) {
					callback.setReturnValue(false);
					return;
				}
				if(generatorContext != null && generatorContext.fluvialOverlay() != null) {
					if(feature == Feature.DISK) {
						var disk = raccoonman.reterraforged.world.worldgen.feature.FluvialDiskTarget.vanilla(generatorContext, level, (ConfiguredFeature<?, ?>) (Object) this);
						if(disk != null) {
							callback.setReturnValue(Feature.DISK.place(disk, level, generator, random, origin));
						}
					} else if(FluvialFeatureGuard.refuses(level, generatorContext, feature, this.config, origin)) {
						callback.setReturnValue(false);
					}
				}
			}
		}
	}
}
