package dev.worldgen.lithostitched.impl.worldgen.biomeinjector.internal;

import java.util.Map;
import java.util.Optional;

import com.mojang.datafixers.util.Either;

import dev.worldgen.lithostitched.api.worldgen.biomeinjector.BiomeInjector;
import dev.worldgen.lithostitched.impl.worldgen.biomeinjector.region.Region;
import net.minecraft.resources.ResourceKey;
import net.minecraft.util.InclusiveRange;
import net.minecraft.world.level.levelgen.DensityFunction;

public final class ParameterMap {
	private Map<Either<BiomeInjector.ClimateParameter, DensityFunction>, InclusiveRange<Double>> parameters;
	private Optional<ResourceKey<Region>> region;

	public ParameterMap(Map<Either<BiomeInjector.ClimateParameter, DensityFunction>, InclusiveRange<Double>> parameters, Optional<ResourceKey<Region>> region) {
		this.parameters = parameters;
		this.region = region;
	}
}
