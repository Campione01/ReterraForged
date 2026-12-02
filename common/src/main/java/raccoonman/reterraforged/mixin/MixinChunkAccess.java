package raccoonman.reterraforged.mixin;

import org.jetbrains.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

import net.minecraft.world.level.chunk.ChunkAccess;
import raccoonman.reterraforged.world.worldgen.surface.FluvialPlanSlot;

@Mixin(ChunkAccess.class)
abstract class MixinChunkAccess implements FluvialPlanSlot {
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
