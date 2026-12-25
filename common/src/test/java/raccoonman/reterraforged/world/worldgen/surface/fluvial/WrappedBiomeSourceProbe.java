package raccoonman.reterraforged.world.worldgen.surface.fluvial;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.util.List;
import java.util.stream.Stream;

import com.mojang.datafixers.util.Pair;
import com.mojang.serialization.MapCodec;

import net.minecraft.core.Holder;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.biome.FixedBiomeSource;
import net.minecraft.world.level.biome.MultiNoiseBiomeSource;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import raccoonman.reterraforged.world.worldgen.RTFChunkGenerator;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialMarks;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.LandTemperature;

/** A program of {@link FluvialLandTemperatureTest}: another mod puts its own biome source around that of a finished generator. */
public final class WrappedBiomeSourceProbe {
	private static final float COLD = -1.0F, HOT = 1.0F;

	private WrappedBiomeSourceProbe() {}

	public static void main(String[] args) throws Exception {
		TestContexts.bootstrapMinecraft();
		var biomes = VanillaRegistries.createLookup().lookupOrThrow(Registries.BIOME);
		Holder<Biome> snowy = biomes.getOrThrow(Biomes.SNOWY_PLAINS), desert = biomes.getOrThrow(Biomes.DESERT);
		BiomeSource table = MultiNoiseBiomeSource.createFromList(new Climate.ParameterList<>(List.of(
			Pair.of(Climate.parameters(COLD, 0, 0, 0, 0, 0, 0), snowy), Pair.of(Climate.parameters(HOT, 0, 0, 0, 0, 0, 0), desert))));

		ChunkGenerator generator = generator(table);
		wrap(generator);
		LandTemperature land = land(generator);
		var context = TestContexts.cached(1);
		try {
			var heightmap = context.generator.getHeightmap();
			for (float temperature : new float[] {COLD, HOT}) {
				Cell cell = new Cell();
				FluvialMarks.lake(cell, true, heightmap.levels().scale(100));
				cell.temperature = temperature;
				FluvialMarks.afterClimate(cell, heightmap, land);
				assertSame((temperature == COLD ? snowy : desert).value(), cell.fluvialLakeLandBiome, "the land at temperature " + temperature);
				assertEquals(temperature == HOT, cell.fluvialRiverClimate, "the river climate at temperature " + temperature);
			}
		} finally {
			context.close();
		}

		ChunkGenerator withoutTable = generator(new FixedBiomeSource(desert));
		wrap(withoutTable);
		assertNull(land(withoutTable));
	}

	private static ChunkGenerator generator(BiomeSource source) {
		return new NoiseBasedChunkGenerator(source, Holder.direct(NoiseGeneratorSettings.dummy()));
	}

	private static void wrap(ChunkGenerator generator) throws ReflectiveOperationException {
		var source = ChunkGenerator.class.getDeclaredField("biomeSource");
		source.setAccessible(true);
		source.set(generator, new OtherModsSource(generator.getBiomeSource()));
	}

	private static LandTemperature land(ChunkGenerator generator) {
		return FluvialLandTemperature.of(generator.getBiomeSource(), ((RTFChunkGenerator) generator).reterraforged$builtBiomeSource());
	}

	private static final class OtherModsSource extends BiomeSource {
		private final BiomeSource inner;

		OtherModsSource(BiomeSource inner) {
			this.inner = inner;
		}

		@Override
		protected MapCodec<? extends BiomeSource> codec() {
			throw new AssertionError("nothing is saved here");
		}

		@Override
		protected Stream<Holder<Biome>> collectPossibleBiomes() {
			return this.inner.possibleBiomes().stream();
		}

		@Override
		public Holder<Biome> getNoiseBiome(int x, int y, int z, Climate.Sampler sampler) {
			return this.inner.getNoiseBiome(x, y, z, sampler);
		}
	}
}
