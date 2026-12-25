package raccoonman.reterraforged.world.worldgen.surface;

import org.jetbrains.annotations.Nullable;

/**
 * Implemented by every chunk (MixinChunkAccess): carries the REALISTIC water plan placed at the start of the chunk's surface step
 * to its end, where the seals are closed again after the surface rules dressed them. Typed as Object so that a chunk never loads
 * the water classes; always null with REALISTIC off.
 */
public interface FluvialPlanSlot {
	@Nullable
	Object reterraforged$waterPlan();

	void reterraforged$setWaterPlan(@Nullable Object plan);
}
