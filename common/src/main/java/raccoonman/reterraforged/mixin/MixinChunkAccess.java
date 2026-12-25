package raccoonman.reterraforged.mixin;

import org.jetbrains.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

import net.minecraft.world.level.chunk.ChunkAccess;
import raccoonman.reterraforged.world.worldgen.surface.FluvialPlanSlot;

import raccoonman.reterraforged.world.worldgen.util.WorldGenTracker;

@Mixin(ChunkAccess.class)
abstract class MixinChunkAccess implements FluvialPlanSlot, WorldGenTracker.Sample {
	@Unique private volatile long reterraforged$noiseStart;

	@Override public void reterraforged$startFill(long nanos) { this.reterraforged$noiseStart = nanos; }
	@Override public long reterraforged$fillStart() { return this.reterraforged$noiseStart; }

	@Unique
	@Nullable
	private Object reterraforged$waterPlan;

	@Override
	public Object reterraforged$waterPlan() {
		return this.reterraforged$waterPlan;
	}

	@Override
	public void reterraforged$setWaterPlan(@Nullable Object plan) {
		this.reterraforged$waterPlan = plan;
	}
}
