package raccoonman.reterraforged.world.worldgen;

import net.minecraft.world.level.biome.BiomeSource;

/** Implemented by every chunk generator (MixinChunkGenerator). */
public interface RTFChunkGenerator {
	/**
	 * The biome source the generator was built with. Another mod may put one of its own around it afterwards, as Lithostitched does
	 * for its biome injectors; then ChunkGenerator.getBiomeSource() answers with that one.
	 */
	BiomeSource reterraforged$builtBiomeSource();
}
