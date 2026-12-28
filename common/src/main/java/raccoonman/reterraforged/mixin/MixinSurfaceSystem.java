package raccoonman.reterraforged.mixin;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Implements;
import org.spongepowered.asm.mixin.Interface;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Registry;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.BlockColumn;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.levelgen.NoiseChunk;
import net.minecraft.world.level.levelgen.PositionalRandomFactory;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.SurfaceRules;
import net.minecraft.world.level.levelgen.SurfaceSystem;
import net.minecraft.world.level.levelgen.WorldGenerationContext;
import raccoonman.reterraforged.RTFCommon;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.RTFRandomState;
import raccoonman.reterraforged.world.worldgen.feature.SurfaceErosion;
import raccoonman.reterraforged.world.worldgen.surface.DeepRock;
import raccoonman.reterraforged.world.worldgen.surface.FluvialPlanSlot;
import raccoonman.reterraforged.world.worldgen.surface.RTFSurfaceSystem;
import raccoonman.reterraforged.world.worldgen.surface.fluvial.FluvialFeatureGuard;
import raccoonman.reterraforged.world.worldgen.surface.fluvial.FluvialSurfaceRule;
import raccoonman.reterraforged.world.worldgen.surface.fluvial.FluvialWaterPlacement;
import raccoonman.reterraforged.world.worldgen.surface.fluvial.WaterPlan;
import raccoonman.reterraforged.world.worldgen.surface.rule.StrataRule;

@Mixin(SurfaceSystem.class)
@Implements(@Interface(iface = RTFSurfaceSystem.class, prefix = RTFCommon.MOD_ID + "$RTFSurfaceSystem$"))
class MixinSurfaceSystem {
	private static final ResourceLocation GEOLOGY_RANDOM = RTFCommon.location("geology");
	@Unique private final DeepRock reterraforged$deepRock = new DeepRock();
	private RandomState randomState;
	private Map<ResourceLocation, List<List<StrataRule.Layer>>> strata;
	@Shadow
	@Final
	private BlockState defaultBlock;
	
	@Inject(
		at = @At("TAIL"),
		method = "<init>"
	)
    public void SurfaceSystem(RandomState randomState, BlockState blockState, int i, PositionalRandomFactory positionalRandomFactory, CallbackInfo callback) {
    	this.randomState = randomState;
    	this.strata = new ConcurrentHashMap<>();
	}

	// REALISTIC: the dips the noise stage left in the overlay's dry land filled to the read layer's floor, then the water above sea
	// level placed, before the surface rules run; without a fluvial overlay this is a null check.
	@Inject(
		method = "buildSurface",
		at = @At("HEAD")
	)
	private void reterraforged$placeFluvialWater(RandomState randomState, BiomeManager biomeManager, Registry<Biome> biomes, boolean useLegacyRandom, WorldGenerationContext context, ChunkAccess chunk, NoiseChunk noiseChunk, SurfaceRules.RuleSource ruleSource, CallbackInfo callback) {
		if((Object) randomState instanceof RTFRandomState rtfRandomState) {
			GeneratorContext generatorContext = rtfRandomState.generatorContext();
			if(generatorContext != null && generatorContext.fluvialOverlay() != null) {
				FluvialWaterPlacement.fillToFloors(chunk, generatorContext, this.defaultBlock);
				FluvialWaterPlacement.place(chunk, biomeManager, generatorContext, this.defaultBlock, randomState);
			}
		}
	}

	@WrapOperation(
		method = "buildSurface",
		at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/levelgen/SurfaceRules$RuleSource;apply(Ljava/lang/Object;)Ljava/lang/Object;")
	)
	private Object reterraforged$fluvialFaceMaterials(SurfaceRules.RuleSource rule, Object input, Operation<Object> original) {
		Object base = original.call(rule, input);
		if ((Object) this.randomState instanceof RTFRandomState state) {
			GeneratorContext context = state.generatorContext();
			if (context != null) {
				SurfaceRules.Context surfaceContext = (SurfaceRules.Context) input;
				base = this.reterraforged$deepRock.bind(rule, surfaceContext, (SurfaceRules.SurfaceRule) base);
				if (context.fluvialOverlay() == null) return base;
				return FluvialSurfaceRule.wrap((SurfaceRules.SurfaceRule) base, context, surfaceContext.chunk,
					this.defaultBlock, surfaceContext.biomeGetter);
			}
		}
		return base;
	}

	// REALISTIC: the surface rules may have dressed seals with blocks water passes (powder snow); close them again. Placement leaves
	// its plan on the chunk only when it has seals; without a fluvial overlay this is a type test and a null check. Last comes the erosion,
	// which works on the finished surface; without RTF terrain, in an older world or with the erosion switched off that is a type test and one check.
	@Inject(
		method = "buildSurface",
		at = @At("TAIL")
	)
	private void reterraforged$closeFluvialSeals(RandomState randomState, BiomeManager biomeManager, Registry<Biome> biomes, boolean useLegacyRandom, WorldGenerationContext context, ChunkAccess chunk, NoiseChunk noiseChunk, SurfaceRules.RuleSource ruleSource, CallbackInfo callback) {
		if((Object) chunk instanceof FluvialPlanSlot slot && slot.reterraforged$waterPlan() != null) {
			Object plan = slot.reterraforged$waterPlan();
			slot.reterraforged$setWaterPlan(null);
			FluvialWaterPlacement.closeSeals(chunk, (WaterPlan) plan, this.defaultBlock);
		}
		if((Object) randomState instanceof RTFRandomState rtfRandomState) {
			SurfaceErosion.apply(rtfRandomState.generatorContext(), chunk, biomeManager, this.defaultBlock);
		}
	}

	// The TAIL hook consumes the plan on success. A partial surface pass leaves no plan for the next attempt.
	@WrapMethod(method = "buildSurface")
	private void reterraforged$discardFailedFluvialPlan(RandomState randomState, BiomeManager biomeManager, Registry<Biome> biomes, boolean useLegacyRandom, WorldGenerationContext context, ChunkAccess chunk, NoiseChunk noiseChunk, SurfaceRules.RuleSource ruleSource, Operation<Void> original) {
		boolean completed = false;
		try {
			original.call(randomState, biomeManager, biomes, useLegacyRandom, context, chunk, noiseChunk, ruleSource);
			completed = true;
		} finally {
			if (!completed && (Object) chunk instanceof FluvialPlanSlot slot && slot.reterraforged$waterPlan() != null) {
				slot.reterraforged$setWaterPlan(null);
			}
		}
	}
	
	// REALISTIC: the frozen-ocean iceberg pillar skips the overlay's channel and lake columns (a mouth's band over the sea included),
	// where it would turn the placed water into packed ice; the open sea keeps its icebergs. Without a fluvial overlay this is a
	// type test and a null check. A wrap, not a redirect, so another mod's wrap of the same call chains with it.
	@WrapOperation(
		method = "buildSurface",
		at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/levelgen/SurfaceSystem;frozenOceanExtension(ILnet/minecraft/world/level/biome/Biome;Lnet/minecraft/world/level/chunk/BlockColumn;Lnet/minecraft/core/BlockPos$MutableBlockPos;III)V")
	)
	private void reterraforged$noIcebergPillarInRiverWater(SurfaceSystem system, int minSurfaceLevel, Biome biome, BlockColumn column, BlockPos.MutableBlockPos topWater, int x, int z, int height, Operation<Void> original) {
		if((Object) this.randomState instanceof RTFRandomState rtfRandomState) {
			GeneratorContext generatorContext = rtfRandomState.generatorContext();
			if(generatorContext != null && generatorContext.fluvialOverlay() != null && FluvialFeatureGuard.keepsPillarOut(generatorContext, x, z)) {
				return;
			}
		}
		original.call(system, minSurfaceLevel, biome, column, topWater, x, z, height);
	}

	public List<List<StrataRule.Layer>> reterraforged$RTFSurfaceSystem$getOrCreateStrata(ResourceLocation name, Function<RandomSource, List<List<StrataRule.Layer>>> strata) {
		return this.strata.computeIfAbsent(name, (k) -> {
			PositionalRandomFactory factory = this.randomState.getOrCreateRandomFactory(GEOLOGY_RANDOM);
			return strata.apply(factory.fromHashOf(k));
		});
	}
}
