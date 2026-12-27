package raccoonman.reterraforged.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.sugar.Local;

import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseChunk;
import net.minecraft.world.level.levelgen.RandomState;
import raccoonman.reterraforged.world.worldgen.densityfunction.NoiseRows;
import raccoonman.reterraforged.world.worldgen.util.WorldGenTracker;
import raccoonman.reterraforged.world.worldgen.util.WorldGenTracker.Stage;

@Mixin(NoiseBasedChunkGenerator.class)
abstract class MixinNoiseBasedChunkGenerator {
	/** The game's loop runs from this row down. Where another mod brings a loop of its own, that one fills the whole chunk. */
	@ModifyVariable(
		method = "doFill",
		at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/levelgen/NoiseChunk;initializeForFirstCellX()V"),
		argsOnly = true,
		ordinal = 1,
		require = 0
	)
	private int reterraforged$leaveOutAir(int cellCountY, @Local(argsOnly = true) RandomState randomState, @Local(argsOnly = true) ChunkAccess chunk,
			@Local NoiseChunk noiseChunk) {
		WorldGenTracker tracker = WorldGenTracker.of(randomState);
		if (tracker != null) ((WorldGenTracker.Fill) noiseChunk).reterraforged$beginFill(tracker);
		try {
			return chunk.isUpgrading() ? cellCountY : ((NoiseRows.Host) noiseChunk).reterraforged$rowsToFill(randomState, cellCountY);
		} catch (RuntimeException | Error failure) {
			if (tracker != null) ((WorldGenTracker.Fill) noiseChunk).reterraforged$failFill();
			throw failure;
		}
	}

	@WrapMethod(method = "buildSurface(Lnet/minecraft/server/level/WorldGenRegion;Lnet/minecraft/world/level/StructureManager;Lnet/minecraft/world/level/levelgen/RandomState;Lnet/minecraft/world/level/chunk/ChunkAccess;)V", require = 0)
	private void reterraforged$surface(WorldGenRegion region, StructureManager structures, RandomState state,
			ChunkAccess chunk, Operation<Void> original) {
		WorldGenTracker tracker = WorldGenTracker.of(state);
		long start = tracker == null ? 0 : tracker.begin();
		boolean success = false;
		try {
			original.call(region, structures, state, chunk);
			success = true;
		} finally {
			if (tracker != null) {
				if (success) tracker.end(Stage.SURFACE, start, chunk);
				else tracker.failed();
			}
		}
	}
}
