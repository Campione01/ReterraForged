package raccoonman.reterraforged.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import net.minecraft.world.level.chunk.CarvingMask;

// The game sets the old-chunk filter without offering a getter; the fluvial carver shield must combine with it, not replace it.
@Mixin(CarvingMask.class)
public interface CarvingMaskAccessor {

	@Accessor("additionalMask")
	CarvingMask.Mask reterraforged$getAdditionalMask();
}
