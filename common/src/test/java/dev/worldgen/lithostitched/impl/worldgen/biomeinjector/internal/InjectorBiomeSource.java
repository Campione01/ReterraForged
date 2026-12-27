package dev.worldgen.lithostitched.impl.worldgen.biomeinjector.internal;

import java.util.Set;
import java.util.stream.Stream;

import com.mojang.serialization.MapCodec;

import net.minecraft.core.Holder;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeResolver;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.biome.Climate;

/** Stands around the biome source of a generator as that of Lithostitched does. What it makes of the inner one's answers, the test says. */
public class InjectorBiomeSource extends BiomeSource {
	private final Set<Holder<Biome>> possible;
	private final BiomeResolver injected;

	public InjectorBiomeSource(Set<Holder<Biome>> possible, BiomeResolver injected) {
		this.possible = possible;
		this.injected = injected;
	}

	@Override
	public Holder<Biome> getNoiseBiome(int x, int y, int z, Climate.Sampler sampler) {
		return this.injected.getNoiseBiome(x, y, z, sampler);
	}

	@Override
	protected Stream<Holder<Biome>> collectPossibleBiomes() {
		return this.possible.stream();
	}

	@Override
	protected MapCodec<? extends BiomeSource> codec() {
		throw new AssertionError("nothing is saved here");
	}
}
