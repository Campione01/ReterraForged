package raccoonman.reterraforged.mixin;

import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.llamalad7.mixinextras.sugar.Share;
import com.llamalad7.mixinextras.sugar.ref.LocalRef;
import com.mojang.datafixers.util.Pair;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderSet;
import net.minecraft.core.RegistryAccess;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelReader;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeGenerationSettings;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.chunk.ChunkGeneratorStructureState;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.levelgen.structure.placement.ConcentricRingsStructurePlacement;
import net.minecraft.world.level.levelgen.structure.placement.StructurePlacement;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplateManager;
import raccoonman.reterraforged.world.worldgen.HydrologySearch;
import raccoonman.reterraforged.world.worldgen.RTFChunkGenerator;
import raccoonman.reterraforged.world.worldgen.feature.SnowLayers;
import raccoonman.reterraforged.world.worldgen.surface.fluvial.RiverPlants;
import raccoonman.reterraforged.world.worldgen.structure.locate.LevelStructureLocateService;
import raccoonman.reterraforged.world.worldgen.structure.locate.WantedStructures;
import raccoonman.reterraforged.world.worldgen.util.WorldGenTracker;
import raccoonman.reterraforged.world.worldgen.util.WorldGenTracker.Stage;

@Mixin(ChunkGenerator.class)
abstract class MixinChunkGenerator implements RTFChunkGenerator {

	@Unique
	private static final ThreadLocal<Pair<HydrologySearch.Token, Map<Pair<BlockPos, Holder<Structure>>, StructureStart>>> reterraforged$structureCandidates = new ThreadLocal<>();

	@Unique
	private BiomeSource reterraforged$builtBiomeSource;

	@Shadow
	private static boolean tryAddReference(StructureManager structures, StructureStart start) {
		throw new AssertionError();
	}

	@Inject(method = "<init>(Lnet/minecraft/world/level/biome/BiomeSource;Ljava/util/function/Function;)V", at = @At("TAIL"))
	private void reterraforged$keepBuiltBiomeSource(BiomeSource source, Function<Holder<Biome>, BiomeGenerationSettings> settings, CallbackInfo callback) {
		this.reterraforged$builtBiomeSource = source;
	}

	@Override
	public BiomeSource reterraforged$builtBiomeSource() {
		return this.reterraforged$builtBiomeSource;
	}

	@WrapMethod(method = "findNearestMapStructure")
	private Pair<BlockPos, Holder<Structure>> reterraforged$boundStructureSearch(ServerLevel level, HolderSet<Structure> structures,
			BlockPos origin, int radius, boolean skipReferenced, Operation<Pair<BlockPos, Holder<Structure>>> original) {
		if (!HydrologySearch.enabled(level) || HydrologySearch.wanted(level) != null
				|| LevelStructureLocateService.capturing(level, origin, radius, skipReferenced)) {
			return original.call(level, structures, origin, radius, skipReferenced);
		}
		var previous = reterraforged$structureCandidates.get();
		Map<Pair<BlockPos, Holder<Structure>>, StructureStart> candidates = new IdentityHashMap<>();
		try (HydrologySearch.Scope ignored = HydrologySearch.openSearch(level)) {
			var owner = HydrologySearch.token();
			reterraforged$structureCandidates.set(Pair.of(owner, candidates));
			HydrologySearch.checkTime();
			Pair<BlockPos, Holder<Structure>> result = original.call(level, structures, origin, radius, skipReferenced);
			HydrologySearch.checkTime();
			if (HydrologySearch.incomplete() && !HydrologySearch.isCommand()) {
				return null;
			}
			StructureStart start = HydrologySearch.owns(owner) ? candidates.get(result) : null;
			return start == null || tryAddReference(level.structureManager(), start) ? result : null;
		} catch (HydrologySearch.Limit | HydrologySearch.Unavailable exception) {
			return null;
		} finally {
			if (previous == null) {
				reterraforged$structureCandidates.remove();
			} else {
				reterraforged$structureCandidates.set(previous);
			}
		}
	}

	@Inject(method = "findNearestMapStructure", at = @At(value = "INVOKE",
		target = "Ljava/util/Map;isEmpty()Z", ordinal = 0), cancellable = true)
	private void reterraforged$captureResolvedPlacements(ServerLevel level, HolderSet<Structure> structures,
			BlockPos origin, int radius, boolean skipReferenced, CallbackInfoReturnable<Pair<BlockPos, Holder<Structure>>> callback,
			@Local Map<StructurePlacement, Set<Holder<Structure>>> placements) {
		long seed = level.getChunkSource().getGeneratorState().getLevelSeed();
		WantedStructures wanted = HydrologySearch.wanted(level);
		if (wanted != null ? wanted.placed(placements, seed, origin, radius)
				: LevelStructureLocateService.capture(level, origin, radius, skipReferenced, placements, seed)) {
			callback.setReturnValue(null);
		}
	}

	@WrapMethod(method = "getNearestGeneratedStructure(Ljava/util/Set;Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/level/StructureManager;Lnet/minecraft/core/BlockPos;ZLnet/minecraft/world/level/levelgen/structure/placement/ConcentricRingsStructurePlacement;)Lcom/mojang/datafixers/util/Pair;")
	private Pair<BlockPos, Holder<Structure>> reterraforged$skipPendingRings(Set<Holder<Structure>> structures, ServerLevel level,
			StructureManager manager, BlockPos origin, boolean skipReferenced, ConcentricRingsStructurePlacement placement,
			Operation<Pair<BlockPos, Holder<Structure>>> original) {
		try {
			return original.call(structures, level, manager, origin, skipReferenced, placement);
		} catch (HydrologySearch.Unavailable exception) {
			return null;
		}
	}

	@WrapMethod(method = "getStructureGeneratingAt")
	private static Pair<BlockPos, Holder<Structure>> reterraforged$skipPendingStart(Set<Holder<Structure>> structures, LevelReader level,
			StructureManager manager, boolean skipReferenced, StructurePlacement placement, ChunkPos chunk,
			Operation<Pair<BlockPos, Holder<Structure>>> original) {
		try {
			return original.call(structures, level, manager, skipReferenced, placement, chunk);
		} catch (HydrologySearch.Unavailable exception) {
			return null;
		}
	}

	// Vanilla checks reference availability while probing. Increment only after the selected result survives the whole search.
	@WrapOperation(method = "getStructureGeneratingAt", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/world/level/chunk/ChunkGenerator;tryAddReference(Lnet/minecraft/world/level/StructureManager;Lnet/minecraft/world/level/levelgen/structure/StructureStart;)Z"))
	private static boolean reterraforged$deferStructureReference(StructureManager structures, StructureStart start, Operation<Boolean> original,
			@Share("structureStart") LocalRef<StructureStart> pending) {
		var candidates = reterraforged$structureCandidates.get();
		if (candidates == null || !HydrologySearch.owns(candidates.getFirst())) {
			return original.call(structures, start);
		}
		if (!start.canBeReferenced()) {
			return false;
		}
		pending.set(start);
		return true;
	}

	@Inject(method = "getStructureGeneratingAt", at = @At("RETURN"))
	private static void reterraforged$rememberStructureReference(CallbackInfoReturnable<Pair<BlockPos, Holder<Structure>>> callback,
			@Share("structureStart") LocalRef<StructureStart> pending) {
		var candidates = reterraforged$structureCandidates.get();
		if (pending.get() != null && candidates != null && HydrologySearch.owns(candidates.getFirst())) {
			candidates.getSecond().put(callback.getReturnValue(), pending.get());
		}
	}

	@WrapMethod(method = "createStructures", require = 0)
	private void reterraforged$structures(RegistryAccess registries, ChunkGeneratorStructureState state,
			StructureManager structures, ChunkAccess chunk, StructureTemplateManager templates, Operation<Void> original) {
		WorldGenTracker tracker = WorldGenTracker.of(state);
		long start = tracker == null ? 0 : tracker.begin();
		boolean success = false;
		try {
			original.call(registries, state, structures, chunk, templates);
			success = true;
		} finally {
			if (tracker != null) {
				if (success) tracker.end(Stage.STRUCTURES, start, chunk);
				else tracker.failed();
			}
		}
	}

	@WrapMethod(method = "applyBiomeDecoration", require = 0)
	private void reterraforged$features(WorldGenLevel level, ChunkAccess chunk, StructureManager structures, Operation<Void> original) {
		WorldGenTracker tracker = WorldGenTracker.of(level);
		long start = tracker == null ? 0 : tracker.begin();
		boolean success = false;
		try {
			original.call(level, chunk, structures);
			success = true;
		} finally {
			if (tracker != null) {
				if (success) tracker.end(Stage.FEATURES, start, chunk);
				else tracker.failed();
			}
		}
	}

	// After every feature of every mod, so the snow is final. The terrain tile is dropped only later in the same chunk step.
	@Inject(method = "applyBiomeDecoration", at = @At("TAIL"))
	private void reterraforged$raiseSnowLayers(WorldGenLevel level, ChunkAccess chunk, StructureManager structures, CallbackInfo callback) {
		RiverPlants.decorate(level, chunk);
		SnowLayers.raise(level, chunk);
	}
}
