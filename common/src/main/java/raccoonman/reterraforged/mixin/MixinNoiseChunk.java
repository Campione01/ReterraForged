package raccoonman.reterraforged.mixin;

import java.util.function.Function;

import org.jetbrains.annotations.Nullable;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import net.minecraft.core.SectionPos;
import net.minecraft.world.level.levelgen.Aquifer;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.DensityFunctions;
import net.minecraft.world.level.levelgen.NoiseChunk;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.NoiseRouter;
import net.minecraft.world.level.levelgen.NoiseSettings;
import net.minecraft.world.level.levelgen.RandomState;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldSettings;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.PresetAquiferFluidPicker;
import raccoonman.reterraforged.world.worldgen.RTFRandomState;
import raccoonman.reterraforged.world.worldgen.densityfunction.CellSampler;
import raccoonman.reterraforged.world.worldgen.densityfunction.ClampToNearestUnit;
import raccoonman.reterraforged.world.worldgen.densityfunction.ConditionalFlatCache;
import raccoonman.reterraforged.world.worldgen.densityfunction.LinearSplineFunction;
import raccoonman.reterraforged.world.worldgen.densityfunction.RTFCellFunction;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.Tile;
import raccoonman.reterraforged.world.worldgen.structure.StructureProbe;

@Mixin(NoiseChunk.class)
class MixinNoiseChunk {
	private RandomState randomState;
	private int chunkX, chunkZ;
	@Nullable
	private Tile.Chunk chunk;
	private CellSampler.Cache2d cache2d;
	private static final boolean C2ME_PRESENT = isC2MEPresent();

	// Biome generation uses this sampler instead of RandomState.sampler().
	@Inject(method = "cachedClimateSampler(Lnet/minecraft/world/level/levelgen/NoiseRouter;Ljava/util/List;)Lnet/minecraft/world/level/biome/Climate$Sampler;",
		at = @At("RETURN"), require = 1)
	private void reterraforged$copyUndergroundBiomes(CallbackInfoReturnable<net.minecraft.world.level.biome.Climate.Sampler> cir) {
		if (this.randomState != null) {
			raccoonman.reterraforged.world.worldgen.biome.RTFClimateSampler.copyUndergroundBiomes(this.randomState.sampler(), cir.getReturnValue());
		}
	}

	private static boolean isC2MEPresent() {
		try {
			Class.forName("com.ishland.c2me.base.common.GlobalExecutors");
			return true;
		} catch(ClassNotFoundException e) {
			return false;
		}
	}

	@Shadow
    @Final
	int firstNoiseX;
	@Shadow
    @Final
    int firstNoiseZ;
	@Shadow
    @Final
	private int cellCountXZ;
	
	@Redirect(
		at = @At(
			value = "INVOKE",
			target = "Lnet/minecraft/world/level/levelgen/RandomState;router()Lnet/minecraft/world/level/levelgen/NoiseRouter;"
		),
		method = "<init>"
	)
	private NoiseRouter NoiseChunk(RandomState randomState1, int cellCountXZ, RandomState randomState2, int minBlockX, int minBlockZ) {
		if(StructureProbe.bypass(randomState1, cellCountXZ, minBlockX, minBlockZ)) {
			// Leave wrapNew inactive so the probe can sample through the raw CellSampler.
			return randomState1.router();
		}
		this.randomState = randomState1;
		this.chunkX = SectionPos.blockToSectionCoord(minBlockX);
		this.chunkZ = SectionPos.blockToSectionCoord(minBlockZ);
		GeneratorContext generatorContext;
		// Base-height and base-column queries use a one-cell NoiseChunk but still
		// require the same block-resolution Tile data as full chunk generation.
		if((Object) randomState instanceof RTFRandomState rtfRandomState && (generatorContext = rtfRandomState.generatorContext()) != null) {
			if(C2ME_PRESENT) {
				generatorContext.cache.queueAtChunk(this.chunkX, this.chunkZ);
			}
			this.chunk = generatorContext.cache.provideAtChunk(this.chunkX, this.chunkZ).getChunkReader(this.chunkX, this.chunkZ);
		}
		this.cache2d = new CellSampler.Cache2d();
		return randomState.router();
	}

	@ModifyVariable(
		method = "<init>",
		at = @At("HEAD"),
		name = "fluidPicker",
		index = 7,
		ordinal = 0,
		argsOnly = true
	)
	private static Aquifer.FluidPicker modifyFluidPicker(Aquifer.FluidPicker fluidPicker, int i, RandomState randomState, int j, int k, NoiseSettings noiseSettings, DensityFunctions.BeardifierOrMarker beardifierOrMarker, NoiseGeneratorSettings noiseGeneratorSettings) {
		if((Object) randomState instanceof RTFRandomState rtfRandomState) {
			GeneratorContext context = rtfRandomState.generatorContext();
			if (context != null && context.preset != null) {
				WorldSettings world = context.preset.world();
				if (PresetAquiferFluidPicker.matches(world.properties, noiseSettings, noiseGeneratorSettings.seaLevel())) {
					return PresetAquiferFluidPicker.create(world, noiseGeneratorSettings.defaultFluid(), context.lookup);
				}
			}
		}
		return fluidPicker;
	}

	@Inject(
		at = @At("RETURN"),
		method = "wrapNew",
		cancellable = true
	)
	private void wrapNew(DensityFunction function, CallbackInfoReturnable<DensityFunction> callback) {
		if (!((Object) this.randomState instanceof RTFRandomState randomState)) return;

		CellSampler sampler = findCellSampler(function);
		if (sampler != null) {
			callback.setReturnValue(this.wrapCellSampler(sampler, randomState));
			return;
		}
		if (C2ME_PRESENT) {
			DensityFunction vanillaWrapped = callback.getReturnValue();
			DensityFunction repaired = repairC2MEShallowMapping(vanillaWrapped, (mapped) -> this.wrapCellSampler(mapped, randomState));
			if (repaired != vanillaWrapped) callback.setReturnValue(repaired);
		}
	}

	@Nullable
	private static CellSampler findCellSampler(DensityFunction function) {
		if (function instanceof CellSampler sampler) return sampler;
		return function instanceof RTFCellFunction rtf ? rtf.rtf$unwrap() : null;
	}

	private DensityFunction wrapCellSampler(CellSampler sampler, RTFRandomState randomState) {
		if(randomState.generatorContext() != null) {
			return sampler.new CacheChunk(this.chunk, this.cache2d, this.chunkX, this.chunkZ);
		}
		return DensityFunctions.zero();
	}

	private static DensityFunction repairC2MEShallowMapping(DensityFunction function, Function<CellSampler, DensityFunction> mapper) {
		if(!(function instanceof ClampToNearestUnit)
			&& !(function instanceof ConditionalFlatCache)
			&& !(function instanceof LinearSplineFunction)) {
			return function;
		}
		return function.mapAll((child) -> {
			CellSampler sampler = findCellSampler(child);
			return sampler != null ? mapper.apply(sampler) : child;
		});
	}
}
