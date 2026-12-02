package raccoonman.reterraforged.mixin;

import org.jetbrains.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

import net.minecraft.world.level.chunk.ChunkAccess;
import raccoonman.reterraforged.world.worldgen.surface.FluvialPlanSlot;
import raccoonman.reterraforged.world.worldgen.surface.fluvial.FluvialFreezeProtection;

@Mixin(ChunkAccess.class)
abstract class MixinChunkAccess implements FluvialPlanSlot, FluvialFreezeProtection.Slot {
	@Unique
	@Nullable
	private Object reterraforged$waterPlan;
	@Unique
	@Nullable
	private FluvialFreezeProtection reterraforged$freezeProtection;

	@Override
	public Object reterraforged$waterPlan() {
		return this.reterraforged$waterPlan;
	}

	@Override
	public void reterraforged$setWaterPlan(@Nullable Object plan) {
		this.reterraforged$waterPlan = plan;
	}

	@Override
	public FluvialFreezeProtection reterraforged$freezeProtection() {
		return this.reterraforged$freezeProtection;
	}

	@Override
	public void reterraforged$setFreezeProtection(@Nullable FluvialFreezeProtection protection) {
		this.reterraforged$freezeProtection = protection;
	}
}
