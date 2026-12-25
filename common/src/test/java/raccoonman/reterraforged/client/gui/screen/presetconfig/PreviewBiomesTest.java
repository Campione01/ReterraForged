package raccoonman.reterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import com.mojang.datafixers.util.Pair;
import com.mojang.serialization.MapCodec;

import net.minecraft.core.Holder;
import net.minecraft.core.QuartPos;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.biome.FixedBiomeSource;
import net.minecraft.world.level.biome.MultiNoiseBiomeSource;
import net.minecraft.world.level.biome.MultiNoiseBiomeSourceParameterLists;
import net.minecraft.world.level.levelgen.DensityFunction.SinglePointContext;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels;
import raccoonman.reterraforged.world.worldgen.densityfunction.CellSampler;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.Tile;
import raccoonman.reterraforged.world.worldgen.terrablender.TBClimateSampler;
import raccoonman.reterraforged.world.worldgen.util.PosUtil;

/**
 * The final-biome layer: the preview asks the world's own biome source through a climate sampler carrying each cell's climate, so
 * the layer names and colours the biome generation would place there rather than the intermediate {@code BiomeType}. A source
 * without a climate table leaves cells unknown instead of inventing a biome.
 */
class PreviewBiomesTest {
	private static Holder<Biome> plains;
	private static Holder<Biome> desert;
	private static Holder<Biome> snowyPlains;
	private static MultiNoiseBiomeSource overworld;
	private static Set<String> overworldIds;

	@BeforeAll
	static void bootstrapMinecraft() {
		TestContexts.bootstrapMinecraft();
		var registries = VanillaRegistries.createLookup();
		var biomes = registries.lookupOrThrow(Registries.BIOME);
		plains = biomes.getOrThrow(Biomes.PLAINS);
		desert = biomes.getOrThrow(Biomes.DESERT);
		snowyPlains = biomes.getOrThrow(Biomes.SNOWY_PLAINS);
		overworld = MultiNoiseBiomeSource.createFromPreset(registries.lookupOrThrow(Registries.MULTI_NOISE_BIOME_SOURCE_PARAMETER_LIST)
			.getOrThrow(MultiNoiseBiomeSourceParameterLists.OVERWORLD));
		overworldIds = overworld.possibleBiomes().stream()
			.map(holder -> holder.unwrapKey().orElseThrow().location().toString())
			.collect(Collectors.toCollection(HashSet::new));
	}

	@Test
	void aFrameResolvesEveryCellToABiomeTheWorldCanPlace() {
		GeneratorContext context = context();
		try {
			Tile tile = frame(context);
			try {
				PreviewBiomes biomes = PreviewBiomes.of(overworld, context.generator.getHeightmap(), tile);
				int size = tile.getBlockSize().size();
				assertTrue(biomes.count() >= 1, "the frame resolves at least one biome");
				Set<String> seen = new HashSet<>();
				for (int z = 0; z < size; z++) {
					for (int x = 0; x < size; x++) {
						String id = biomes.idAt(z * size + x);
						assertTrue(id != null, x + "," + z + " resolves a biome through a readable source");
						assertTrue(overworldIds.contains(id), x + "," + z + " resolved " + id + ", which the overworld cannot place");
						seen.add(id);
					}
				}
				assertEquals(biomes.count(), seen.size(), "the ids of the frame are exactly the biomes it reaches");
			} finally {
				tile.close();
			}
		} finally {
			context.close();
		}
	}

	@Test
	void aFrameNamedABiomeIsTheOneTheSameSamplerSelectsForThatColumn() {
		GeneratorContext context = context();
		try {
			Heightmap heightmap = context.generator.getHeightmap();
			Tile tile = frame(context);
			try {
				PreviewBiomes biomes = PreviewBiomes.of(overworld, heightmap, tile);
				int size = tile.getBlockSize().size();
				for (int z = 0; z < size; z += 7) {
					for (int x = 0; x < size; x += 7) {
						Cell cell = new Cell();
						cell.copyFrom(tile.lookup(x, z));
						// The public sampler path built from one cell must answer what the frame resolved for it.
						Climate.Sampler sampler = PreviewBiomes.sampler(cell, heightmap);
						int quartY = PreviewBiomes.surfaceQuartY(cell, heightmap.levels());
						String expected = overworld.getNoiseBiome(QuartPos.fromBlock(x), quartY, QuartPos.fromBlock(z), sampler)
							.unwrapKey().orElseThrow().location().toString();
						assertEquals(expected, biomes.idAt(z * size + x), x + "," + z + " keeps the selection semantics of the world");
					}
				}
			} finally {
				tile.close();
			}
		} finally {
			context.close();
		}
	}

	@Test
	void aFrameReadsTheClimateOfEveryCellInsteadOfOneConstant() {
		GeneratorContext context = context();
		try {
			Heightmap heightmap = context.generator.getHeightmap();
			Tile tile = frame(context);
			try {
				int size = tile.getBlockSize().size();
				float minTemperature = Float.POSITIVE_INFINITY;
				float maxTemperature = Float.NEGATIVE_INFINITY;
				for (int z = 0; z < size; z++) {
					for (int x = 0; x < size; x++) {
						Cell cell = new Cell();
						cell.copyFrom(tile.lookup(x, z));
						float temperature = CellSampler.Field.TEMPERATURE.read(cell, heightmap);
						minTemperature = Math.min(minTemperature, temperature);
						maxTemperature = Math.max(maxTemperature, temperature);
					}
				}
				assertTrue(maxTemperature > minTemperature, "the generated frame has distinct cell temperatures");
				float splitTemperature = minTemperature + (maxTemperature - minTemperature) * 0.5F;
				// The table is split at this frame's midpoint, rather than assuming its temperatures cross zero.
				MultiNoiseBiomeSource split = MultiNoiseBiomeSource.createFromList(new Climate.ParameterList<>(List.of(
					Pair.of(point(Climate.Parameter.span(splitTemperature, 1.0F)), desert),
					Pair.of(point(Climate.Parameter.span(-1.0F, splitTemperature)), snowyPlains))));
				PreviewBiomes biomes = PreviewBiomes.of(split, heightmap, tile);
				int warmCells = 0;
				int coldCells = 0;
				for (int z = 0; z < size; z++) {
					for (int x = 0; x < size; x++) {
						Cell cell = new Cell();
						cell.copyFrom(tile.lookup(x, z));
						float temperature = CellSampler.Field.TEMPERATURE.read(cell, heightmap);
						String id = biomes.idAt(z * size + x);
						if (temperature > splitTemperature) {
							assertEquals(Biomes.DESERT.location().toString(), id, x + "," + z + " reads its own temperature");
							warmCells++;
						} else if (temperature < splitTemperature) {
							assertEquals(Biomes.SNOWY_PLAINS.location().toString(), id, x + "," + z + " reads its own temperature");
							coldCells++;
						}
					}
				}
				assertTrue(warmCells > 0 && coldCells > 0, "the frame spans both halves of the split table");
			} finally {
				tile.close();
			}
		} finally {
			context.close();
		}
	}

	@Test
	void aFrameSamplesEachColumnAtItsOwnSurfaceHeight() {
		GeneratorContext context = context();
		try {
			Levels levels = context.levels;
			Cell land = new Cell();
			land.height = levels.water + 0.2F;
			Cell sea = new Cell();
			sea.height = levels.water - 0.2F;
			int landQuartY = PreviewBiomes.surfaceQuartY(land, levels);
			int seaQuartY = PreviewBiomes.surfaceQuartY(sea, levels);
			assertEquals(QuartPos.fromBlock(levels.scale(land.height)), landQuartY, "a column is sampled at its own surface block");
			assertTrue(landQuartY > seaQuartY, "an offshore column is sampled below a shore column");
			assertTrue(seaQuartY >= 0, "the sample height stays inside the dimension");
			// Heights outside the world are clamped rather than sampled off the end of the dimension.
			Cell high = new Cell();
			high.height = 8.0F;
			assertEquals(QuartPos.fromBlock(levels.worldHeight - 1), PreviewBiomes.surfaceQuartY(high, levels));
			Cell low = new Cell();
			low.height = -8.0F;
			assertEquals(0, PreviewBiomes.surfaceQuartY(low, levels));
		} finally {
			context.close();
		}
	}

	@Test
	void aFrameSamplerHoldsOneCellsClimateAndNoRegionWithoutTerraBlender() {
		GeneratorContext context = context();
		try {
			Heightmap heightmap = context.generator.getHeightmap();
			Cell cell = new Cell();
			cell.temperature = 0.4F;
			cell.moisture = 0.6F;
			cell.weirdness = -0.3F;
			Climate.Sampler sampler = PreviewBiomes.sampler(cell, heightmap);
			SinglePointContext ctx = new SinglePointContext(0, 0, 0);
			assertEquals(CellSampler.Field.TEMPERATURE.read(cell, heightmap), (float) sampler.temperature().compute(ctx), 1.0E-6F);
			assertEquals(CellSampler.Field.MOISTURE.read(cell, heightmap), (float) sampler.humidity().compute(ctx), 1.0E-6F);
			assertEquals(CellSampler.Field.WEIRDNESS.read(cell, heightmap), (float) sampler.weirdness().compute(ctx), 1.0E-6F);
			assertEquals(0.0D, sampler.depth().compute(ctx), 1.0E-9D, "a flat map shows the surface slice");
			// The TerraBlender region function only exists on a sampler the mod's mixin turned into a TBClimateSampler.
			if ((Object) sampler instanceof TBClimateSampler region) {
				assertTrue(region.getUniqueness() != null, "a TerraBlender sampler carries the cell's region function");
				assertEquals(cell.biomeRegionId, (float) region.getUniqueness().compute(ctx), 1.0E-6F);
			}
		} finally {
			context.close();
		}
	}

	@Test
	void aFixedSourceNamesItsOneBiomeOnEveryCell() {
		GeneratorContext context = context();
		try {
			Tile tile = frame(context);
			try {
				PreviewBiomes biomes = PreviewBiomes.of(new FixedBiomeSource(plains), context.generator.getHeightmap(), tile);
				assertEquals(1, biomes.count(), "a fixed source places its single biome");
				assertEquals("minecraft:plains", biomes.idAt(0));
				assertEquals("minecraft:plains", biomes.idAt(tile.getBlockSize().size() * tile.getBlockSize().size() - 1));
			} finally {
				tile.close();
			}
		} finally {
			context.close();
		}
	}

	@Test
	void aSourceWithoutAClimateTableLeavesEveryCellUnknown() {
		GeneratorContext context = context();
		try {
			Tile tile = frame(context);
			try {
				PreviewBiomes biomes = PreviewBiomes.of(new OpaqueSource(plains), context.generator.getHeightmap(), tile);
				assertEquals(0, biomes.count(), "a wrapped source answers no climate point, so nothing is guessed");
				assertNull(biomes.idAt(0), "the cell stays unknown");
				assertNull(PreviewBiomes.of(null, context.generator.getHeightmap(), tile).idAt(0), "a preset without an overworld stem resolves nothing");
			} finally {
				tile.close();
			}
		} finally {
			context.close();
		}
	}

	@Test
	void aSupersededFrameStopsResolvingBiomes() {
		GeneratorContext context = context();
		try {
			Tile tile = frame(context);
			try {
				assertThrows(CancellationException.class,
					() -> PreviewBiomes.of(overworld, context.generator.getHeightmap(), tile, () -> false));
			} finally {
				tile.close();
			}
		} finally {
			context.close();
		}
	}

	@Test
	void waterKeepsTheWaterColourAndLandTakesTheBiomeColour() {
		GeneratorContext context = context();
		try {
			Levels levels = context.levels;
			Cell water = new Cell();
			water.height = levels.water - 0.01F;
			Cell land = new Cell();
			land.height = levels.water + 0.01F;
			Tile tile = frame(context);
			try {
				PreviewBiomes biomes = PreviewBiomes.of(new FixedBiomeSource(plains), context.generator.getHeightmap(), tile);
				int landColour = PreviewBiomes.color(biomes, land, levels, 0);
				assertEquals(RenderMode.waterColor(), PreviewBiomes.color(biomes, water, levels, 0), "a body of water reads as water");
				assertNotEquals(RenderMode.waterColor(), landColour, "land reads as its biome");
				assertEquals(grassColour(plains.value()), landColour, "the land colour is the biome's own grass colour");
				// A cell the frame did not resolve keeps the layer's intermediate BiomeType colour.
				assertEquals(RenderMode.GAME_BIOME.getColor(land, levels), PreviewBiomes.color(null, land, levels, 0));
				assertEquals(RenderMode.GAME_BIOME.getColor(land, levels), PreviewBiomes.color(biomes, land, levels, -1));
			} finally {
				tile.close();
			}
		} finally {
			context.close();
		}
	}

	@Test
	void aPresetWithoutAnOverworldStemHasNoBiomeSource() {
		assertNull(PreviewBiomeSource.of(null), "no patch, no source");
		// The built-in registries carry no overworld level stem, so nothing can be read from them.
		assertNull(PreviewBiomeSource.of(RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY)),
			"a lookup without a level stem resolves no source");
	}

	// A surface point of a table that only discriminates by temperature.
	private static Climate.ParameterPoint point(Climate.Parameter temperature) {
		return new Climate.ParameterPoint(temperature, Climate.Parameter.span(-1.0F, 1.0F), Climate.Parameter.span(-1.0F, 1.0F),
			Climate.Parameter.span(-1.0F, 1.0F), Climate.Parameter.span(-1.0F, 1.0F), Climate.Parameter.span(-1.0F, 1.0F), 0L);
	}

	private static GeneratorContext context() {
		Preset preset = TestContexts.preset();
		preset.rivers().hydrologyMode = HydrologyMode.FLAT;
		return PresetEditorPage.makePreviewContext(preset, TestContexts.noise(preset), 42L, 2, 2, Runnable::run, null);
	}

	// A frame wide enough to cross region boundaries, generated exactly as the editor generates one.
	private static Tile frame(GeneratorContext context) {
		long center = context.generator.getHeightmap().continent().getNearestCenter(0.0F, 0.0F);
		int centerX = PosUtil.unpackLeft(center);
		int centerZ = PosUtil.unpackRight(center);
		return PreviewTerrainGenerator.generateRaw(context, 2, 0, centerX, centerZ, 8.0F, Runnable::run, () -> true).join();
	}

	// The same ABGR packing PreviewBiomes uses for a biome's grass colour.
	private static int grassColour(Biome biome) {
		int argb = biome.getGrassColor(0.0D, 0.0D);
		return ((argb >> 16) & 0xFF) + (((argb >> 8) & 0xFF) << 8) + ((argb & 0xFF) << 16) + (255 << 24);
	}

	/** A biome source shape the preview does not understand: no climate table, so no biome can be asked for. */
	private static final class OpaqueSource extends BiomeSource {
		private final Holder<Biome> biome;

		OpaqueSource(Holder<Biome> biome) {
			this.biome = biome;
		}

		@Override
		protected MapCodec<? extends BiomeSource> codec() {
			throw new UnsupportedOperationException();
		}

		@Override
		protected Stream<Holder<Biome>> collectPossibleBiomes() {
			return Stream.of(this.biome);
		}

		@Override
		public Holder<Biome> getNoiseBiome(int x, int y, int z, Climate.Sampler sampler) {
			return this.biome;
		}
	}
}
