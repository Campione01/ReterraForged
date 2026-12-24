package raccoonman.reterraforged.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.world.level.chunk.status.ChunkStep;

@Mixin(WorldGenRegion.class)
public interface WorldGenRegionAccessor {

	@Accessor("generatingStep")
	ChunkStep reterraforged$getGeneratingStep();
}
