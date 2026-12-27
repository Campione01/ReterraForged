package raccoonman.reterraforged.mixin;

import org.jetbrains.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;

import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.levelgen.NoiseChunk;
import raccoonman.reterraforged.world.worldgen.surface.FluvialPlanSlot;
import raccoonman.reterraforged.world.worldgen.surface.SurfaceSections;
import raccoonman.reterraforged.world.worldgen.surface.fluvial.FluvialFreezeProtection;
import raccoonman.reterraforged.world.worldgen.util.WorldGenTracker;

@Mixin(ChunkAccess.class)
abstract class MixinChunkAccess implements FluvialPlanSlot, FluvialFreezeProtection.Slot, SurfaceSections.Slot, WorldGenTracker.Chunk {
	@Shadow
	@Nullable
	protected NoiseChunk noiseChunk;

	@Override
	public long reterraforged$noiseStart() {
		return this.noiseChunk instanceof WorldGenTracker.Fill fill ? fill.reterraforged$fillStart() : 0;
	}

	@Unique
	@Nullable
	private Object reterraforged$waterPlan;
	@Unique
	@Nullable
	private FluvialFreezeProtection reterraforged$freezeProtection;
	@Unique
	@Nullable
	private SurfaceSections reterraforged$surfaceSections;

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

	@Override
	public SurfaceSections reterraforged$surfaceSections() {
		return this.reterraforged$surfaceSections;
	}

	@Override
	public void reterraforged$setSurfaceSections(@Nullable SurfaceSections sections) {
		this.reterraforged$surfaceSections = sections;
	}
}
