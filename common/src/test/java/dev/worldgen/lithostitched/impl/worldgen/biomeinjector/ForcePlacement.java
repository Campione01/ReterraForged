package dev.worldgen.lithostitched.impl.worldgen.biomeinjector;

import java.util.List;

import dev.worldgen.lithostitched.api.worldgen.biomeinjector.BiomeInjector;
import dev.worldgen.lithostitched.impl.worldgen.biomeinjector.internal.ParameterMap;
import net.minecraft.core.Holder;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.dimension.LevelStem;

public record ForcePlacement(ResourceKey<LevelStem> dimension, Holder<Biome> biome, ParameterMap parameters) implements BiomeInjector {
	@Override
	public List<Holder<Biome>> possibleBiomes() {
		return List.of(this.biome);
	}
}
