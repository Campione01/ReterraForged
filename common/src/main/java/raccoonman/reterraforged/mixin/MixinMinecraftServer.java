package raccoonman.reterraforged.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.storage.ServerLevelData;
import raccoonman.reterraforged.RTFCommon;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.RTFRandomState;
import raccoonman.reterraforged.world.worldgen.biome.RTFClimateSampler;
import raccoonman.reterraforged.world.worldgen.cell.biome.spawn.SpawnFinderFix;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.SpawnIsland;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.structure.StrongholdRingLookup;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import net.minecraft.server.level.progress.ChunkProgressListener;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import raccoonman.reterraforged.world.worldgen.util.WorldGenTracker;

@Mixin(MinecraftServer.class)
class MixinMinecraftServer implements WorldGenTracker.Host {
	@Unique private final WorldGenTracker reterraforged$tracker = new WorldGenTracker();

	@Override
	public WorldGenTracker reterraforged$metrics() { return this.reterraforged$tracker; }

	@WrapMethod(method = "prepareLevels", require = 1)
	private void reterraforged$measureSpawn(ChunkProgressListener listener, Operation<Void> original) {
		long start = System.nanoTime();
		original.call(listener);
		this.reterraforged$tracker.preparedSpawn(System.nanoTime() - start);
	}

	@Inject(method = "stopServer", at = @At("RETURN"), require = 1)
	private void reterraforged$report(CallbackInfo ci) {
		String report = this.reterraforged$tracker.finish();
		if (report != null) RTFCommon.LOGGER.info("{}", report);
	}

	@WrapOperation(method = "setInitialSpawn", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/world/level/biome/Climate$Sampler;findSpawnPosition()Lnet/minecraft/core/BlockPos;"), require = 1)
	private static BlockPos reterraforged$findSpawnPosition(Climate.Sampler sampler, Operation<BlockPos> original,
			ServerLevel level, ServerLevelData data, boolean bonusChest, boolean debug) {
		RandomState state = level.getChunkSource().randomState();
		if (!level.dimension().equals(Level.OVERWORLD) || !((Object) state instanceof RTFRandomState rtf)
				|| !((Object) sampler instanceof RTFClimateSampler spawnSampler)) {
			return original.call(sampler);
		}
		GeneratorContext context = rtf.generatorContext();
		if (context == null) {
			return original.call(sampler);
		}
		var preset = context.preset;
		BlockPos center = preset.world().properties.spawnType.getSearchCenter(context);
		spawnSampler.setSpawnSearchCenter(center);
		spawnSampler.setSpawnPenaltyOrigin(SpawnFinderFix.penaltyOrigin(preset, center));
		if (!(context.lookup instanceof StrongholdRingLookup)) {
			return original.call(sampler);
		}
		// Scope the actual invocation, including a sampler replaced by another mod. A manually selected spawn still
		// uses the terrain-only search, but it is never moved to a prepared island by RTF.
		long totalStarted = System.nanoTime();
		long searchStarted = totalStarted;
		BlockPos spawn = StrongholdRingLookup.fromTerrain(context.lookup, () -> original.call(sampler));
		long searchNanos = System.nanoTime() - searchStarted;
		long settleStarted = System.nanoTime();
		if (!sampler.spawnTarget().isEmpty() && SpawnFinderFix.settlesOnLandscape(preset)) {
			spawn = SpawnIsland.of(context, level.getSeed(), center).settle(spawn);
		}
		long settleNanos = System.nanoTime() - settleStarted;
		// Start only the area vanilla can inspect immediately; chunk generation still waits for complete hydrology.
		int x = spawn.getX() & ~15, z = spawn.getZ() & ~15;
		long areaRequestStarted = System.nanoTime();
		FluvialOverlay.request(context.generator.getFluvialOverlay(), x - 80, z - 80, x + 95, z + 95, FluvialOverlay.Priority.ARRIVAL);
		long areaRequestNanos = System.nanoTime() - areaRequestStarted;
		RTFCommon.LOGGER.info("Selected REALISTIC spawn search position {}, {}: spawnSearchMs={} spawnSettleMs={} "
			+ "spawnAreaRequestMs={} totalMs={} before spawn chunk generation",
			spawn.getX(), spawn.getZ(), millis(searchNanos), millis(settleNanos), millis(areaRequestNanos), millis(System.nanoTime() - totalStarted));
		return spawn;
	}

	private static long millis(long nanos) {
		return nanos / 1_000_000L;
	}
}
