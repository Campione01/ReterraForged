package dev.worldgen.lithostitched.impl.worldgen.biomeinjector.region;

import net.minecraft.core.HolderSet;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.dimension.LevelStem;

public record Region(ResourceKey<LevelStem> dimension, HolderSet<Biome> biomes, int weight) {
}
