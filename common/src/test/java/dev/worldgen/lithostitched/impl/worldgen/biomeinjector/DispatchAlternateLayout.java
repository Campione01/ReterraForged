package dev.worldgen.lithostitched.impl.worldgen.biomeinjector;

import dev.worldgen.lithostitched.api.worldgen.biomeinjector.BiomeInjector;
import dev.worldgen.lithostitched.impl.worldgen.biomeinjector.internal.ParameterMap;
import net.minecraft.core.Holder;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.dimension.LevelStem;

public record DispatchAlternateLayout(ResourceKey<LevelStem> dimension, ParameterMap parameters, Climate.ParameterList<Holder<Biome>> points) implements BiomeInjector {
}
