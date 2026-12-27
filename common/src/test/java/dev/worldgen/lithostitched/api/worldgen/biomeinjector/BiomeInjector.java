package dev.worldgen.lithostitched.api.worldgen.biomeinjector;

import java.util.List;

import net.minecraft.core.Holder;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.dimension.LevelStem;

public interface BiomeInjector {
	ResourceKey<LevelStem> dimension();

	default List<Holder<Biome>> possibleBiomes() {
		throw new UnsupportedOperationException();
	}

	enum ClimateParameter {
		CONTINENTALNESS, EROSION, WEIRDNESS, HUMIDITY, TEMPERATURE, DEPTH
	}
}
