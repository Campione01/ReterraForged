package raccoonman.reterraforged.world.worldgen.biome.territory;

import org.jetbrains.annotations.Nullable;

import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Climate;

/**
 * A biome that takes the place of another one.
 *
 * @param modId as in {@link BiomeTable}
 * @param share the part of the target's places that it takes in a world of its own mod alone, more than 0 and at most 1
 * @param limits the climate within which it does so, in the numbers of {@link BiomeTable.Row}
 */
record BiomeReplacer(@Nullable String modId, ResourceKey<Biome> target, double share, ResourceKey<Biome> biome, Climate.ParameterPoint limits) {
}
