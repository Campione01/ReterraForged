package raccoonman.reterraforged.mixin;

import org.jetbrains.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import net.minecraft.world.level.biome.BiomeGenerationSettings;
import net.minecraft.world.level.chunk.ChunkAccess;

/** The answer that {@code ChunkAccess.carverBiome} keeps, null until the first carver has asked. */
@Mixin(ChunkAccess.class)
public interface CarverBiomeAccessor {

	@Nullable
	@Accessor("carverBiomeSettings")
	BiomeGenerationSettings reterraforged$getCarverBiome();

	@Accessor("carverBiomeSettings")
	void reterraforged$setCarverBiome(@Nullable BiomeGenerationSettings settings);
}
