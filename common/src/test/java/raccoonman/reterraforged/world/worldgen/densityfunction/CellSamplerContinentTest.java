package raccoonman.reterraforged.world.worldgen.densityfunction;

import static org.junit.jupiter.api.Assertions.*;

import java.util.Arrays;
import java.util.List;

import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.biome.MultiNoiseBiomeSourceParameterLists;
import net.minecraft.world.level.levelgen.DensityFunction.SinglePointContext;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.concurrent.SimpleResource;
import raccoonman.reterraforged.data.worldgen.preset.settings.IslandGenerationMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldRules;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldSettings.ControlPoints;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.HydrologySearch;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.WorldFilters;
import raccoonman.reterraforged.world.worldgen.biome.Continentalness;
import raccoonman.reterraforged.world.worldgen.biome.Erosion;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.continent.infinite.InfiniteContinentGenerator;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialMarks;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.WorldLookup;
import raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainCategory;
import raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainType;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.Size;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.Tile;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.TileCache;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.filter.BeachDetect;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.generation.TileGenerator;
import raccoonman.reterraforged.world.worldgen.noise.NoiseUtil;
import raccoonman.reterraforged.world.worldgen.noise.module.Noises;

class CellSamplerContinentTest {
	@BeforeAll
	static void bootstrap() {
		TestContexts.bootstrapMinecraft();
	}

	private static GeneratorContext world(int rules) {
		var preset = TestContexts.withRules(TestContexts.preset(), rules);
		preset.island().enableArchipelago = true;
		preset.island().generationMode = IslandGenerationMode.ENHANCED;
		return GeneratorContext.makeUncached(preset, TestContexts.noise(preset), 42, 1, 1, 1, null);
	}

	private static float read(Cell cell, Heightmap map) {
		return CellSampler.Field.CONTINENT.read(cell, map);
	}

	@Test
	void originalClimateCoastColumnsKeepTheirBits() {
		var world = world(WorldRules.COAST_BY_WATER_LINE - 1);
		try {
			var map = world.generator.getHeightmap();
			for (int run = 0; run < 625; run++) {
				int x0 = (int) (run * 7919L % 60_013) - 30_000, z = (int) (run * 104_729L % 60_017) - 30_000;
				for (int x = x0; x < x0 + 16; x++) {
					var cell = new Cell();
					map.applyTerrainForFilters(cell, x, z);
					map.applyClimate(cell, x, z, true);
					assertEquals(Float.floatToRawIntBits(original(cell, map)), Float.floatToRawIntBits(read(cell, map)));
				}
			}
		} finally {
			world.close();
		}
	}

	@Test
	void locateAndThePackedTileKeepStoneOnlyAtTheCliffFoot() {
		var biomes = VanillaRegistries.createLookup().lookupOrThrow(Registries.MULTI_NOISE_BIOME_SOURCE_PARAMETER_LIST)
			.getOrThrow(MultiNoiseBiomeSourceParameterLists.OVERWORLD).value().parameters();
		var world = world(WorldRules.COASTAL_COLUMNS);
		var original = world.generator;
		try {
			var basis = original.getHeightmap();
			var levels = world.levels;
			// A low bank across the last quart of a chunk. The rock face starts in the next chunk.
			var coast = new Heightmap((cell, x, z) -> {
				cell.terrain = x == 4 ? TerrainType.ISLAND_BEACH : TerrainType.COAST;
				cell.continentEdge = z >= 4 ? Math.nextDown(basis.controlPoints().beach) : basis.controlPoints().coast;
				cell.height = levels.water(x >= 16 ? 9 : x == 8 ? -1 : 1);
				cell.erosion = z >= 8 ? Erosion.LEVEL_4.mid() : -0.27F;
			}, basis.region(), new InfiniteContinentGenerator(world), basis.climate(), levels, basis.controlPoints(),
				1.0F, Noises.constant(0), basis.fakeWaterBiomeResolver());
			var mouth = new FluvialOverlay() {
				@Override public boolean owns(float x, float z) { return true; }
				@Override public void mark(Cell cell, float x, float z) {
					cell.erosionMask = true;
					if (x == 8) {
						FluvialMarks.channel(cell, 6.0F);
						FluvialMarks.mouthWater(cell);
						cell.fluvialFlags |= Cell.MOUTH_WATER;
						cell.fluvialWaterLevel = levels.water;
					}
				}
				@Override public boolean compose(Cell cell, float x, float z) { return false; }
			};
			world.generator = new TileGenerator(coast, new WorldFilters(world), 1, 1, 1, mouth);
			world.cache = new TileCache(1, false, world.generator);
			world.lookup = new WorldLookup(world);
			var continent = new CellSampler(() -> world.lookup, CellSampler.Field.CONTINENT);
			var erosion = new CellSampler(() -> world.lookup, CellSampler.Field.EROSION);
			var points = new float[4];
			var flat = new SinglePointContext(0, levels.waterY + 1, 4);
			var beach = new SinglePointContext(0, levels.waterY + 1, 8);
			double lowBank, sand;
			try (var locate = HydrologySearch.openStructureLocate(null, mouth, () -> false);
					var unfiltered = HydrologySearch.readUnfiltered()) {
				for (int i = 0; i < points.length; i++) {
					points[i] = (float) continent.compute(new SinglePointContext(i * 4, levels.waterY + 1, 0));
				}
				assertSame(TerrainType.BEACH, HydrologySearch.columnCell(world.lookup, 12, 0).terrain);
				lowBank = continent.compute(flat);
				sand = continent.compute(beach);
			}
			assertNull(world.cache.provideAtChunkIfPresent(0, 0));
			var tile = world.cache.provide(0, 0);
			var chunk = tile.getChunkReader(0, 0);
			var fields = new CellSampler.Cache2d();
			var climate = continent.new CacheChunk(chunk, fields, 0, 0);
			var rock = erosion.new CacheChunk(chunk, fields, 0, 0);
			for (int x : new int[] {12, 8, 4, 0}) {
				var at = new SinglePointContext(x, levels.waterY + 1, 0);
				float value = (float) climate.compute(at);
				assertEquals(points[x / 4], value, "point and tile at " + x);
				if (x == 8) {
					assertTrue(value < Continentalness.COAST.min());
				} else if (x == 4) {
					assertEquals(Erosion.LEVEL_4.mid(), rock.compute(at));
					assertTrue(value < Continentalness.NEAR_INLAND.min());
				} else {
					assertSame(TerrainType.COAST, tile.lookup(x, 0).terrain);
					assertEquals(-0.27F, rock.compute(at));
					var target = Climate.target(0.6F, 0.6F, value, (float) rock.compute(at), 0, -0.16F);
					assertEquals(x == 12, biomes.findValue(target).is(Biomes.STONY_SHORE), "rock at " + x);
					if (x == 0) assertEquals(original(tile.lookup(x, 0), coast), value);
				}
			}
			// The same beach tag on both columns. Only the first would otherwise get stony shore.
			assertSame(TerrainType.BEACH, tile.lookup(0, 4).terrain);
			assertSame(TerrainType.BEACH, tile.lookup(0, 8).terrain);
			assertEquals(Continentalness.NEAR_INLAND.mid(), lowBank);
			assertTrue(sand < Continentalness.NEAR_INLAND.min());
			assertEquals(sand, climate.compute(beach));
			assertEquals(lowBank, climate.compute(flat));
		} finally {
			world.close();
			original.close();
		}
	}

	@Test
	void lowCoastsAndBeachesOfEveryPublishedRuleKeepTheirBits() {
		for (int rule = WorldRules.ORIGINAL; rule < WorldRules.COASTAL_COLUMNS; rule++) {
			var world = world(rule);
			try {
				var map = world.generator.getHeightmap();
				var cell = new Cell();
				cell.height = map.levels().water(1);
				cell.continentEdge = map.controlPoints().coast;
				cell.erosion = -0.27F;
				for (var terrain : List.of(TerrainType.COAST, TerrainType.BEACH, TerrainType.ISLAND_BEACH)) {
					cell.terrain = terrain;
					assertEquals(Float.floatToRawIntBits(original(cell, map)), Float.floatToRawIntBits(read(cell, map)));
				}
			} finally {
				world.close();
			}
		}
	}

	@Test
	void aLowPointAndItsDetectedBeachAgreeShortOfTheInlandBoundary() {
		for (int rules : new int[] {WorldRules.COASTAL_COLUMNS - 1, WorldRules.COASTAL_COLUMNS}) {
			var world = world(rules);
			try {
				var map = world.generator.getHeightmap();
				var cell = new Cell();
				cell.height = map.levels().water(1);
				// BeachDetect only considers columns strictly seaward of the beach transition.
				cell.continentEdge = Math.nextDown(map.controlPoints().beach);
				cell.terrain = TerrainType.COAST;
				float point = read(cell, map);
				assertSame(TerrainType.COAST, cell.terrain);
				float oldPoint = original(cell, map);
				cell.terrain = TerrainType.BEACH;
				if (rules == WorldRules.COASTAL_COLUMNS) {
					assertEquals(Climate.quantizeCoord(Continentalness.NEAR_INLAND.min()) - 1, Climate.quantizeCoord(point));
					assertEquals(point, read(cell, map));
				} else {
					assertEquals(oldPoint, point);
					assertEquals(original(cell, map), read(cell, map));
				}
				cell.terrain = TerrainType.COAST;
				cell.fluvialLandform = FluvialLandform.CHANNEL;
				assertEquals(oldPoint, read(cell, map));
				cell.fluvialLandform = FluvialLandform.NONE;
				cell.height = map.levels().water(5);
				assertEquals(oldPoint, read(cell, map));
			} finally {
				world.close();
			}
		}
	}

	@Test
	void aSixBlockChannelCutsThroughTheBeachAfterDetection() {
		for (int rules : new int[] {WorldRules.COASTAL_COLUMNS - 1, WorldRules.COASTAL_COLUMNS}) {
			var blocks = Size.blocks(1, 0);
			var chunks = Size.chunks(1, 0);
			var cells = new Cell[blocks.arraySize()];
			Arrays.setAll(cells, i -> new Cell());
			var world = world(rules);
			try (var tile = new Tile(0, 0, 1, 0, blocks, chunks, new SimpleResource<>(cells, all -> {}),
					new SimpleResource<>(new Tile.Chunk[chunks.arraySize()], all -> {}))) {
				var map = world.generator.getHeightmap();
				map.controlPoints().shallowOcean = 0.25F;
				map.controlPoints().beach = 0.42F;
				var point = new Cell();
				point.terrain = TerrainType.COAST;
				point.height = map.levels().water(1);
				point.continentEdge = 0.40F;
				point.beachNoise = 0.0F;
				FluvialMarks.channel(point, 6.0F);
				for (var cell : cells) cell.height = point.height;
				var detected = tile.getCellRaw(16, 16);
				detected.copyFrom(point);
				new BeachDetect(map.levels(), map.controlPoints()).apply(tile, 0, 0, 1);
				assertSame(TerrainType.COAST, point.terrain);
				assertSame(TerrainType.BEACH, detected.terrain);
				point.height = detected.height = map.levels().water(-1);
				float inland = read(point, map);
				assertEquals(Continentalness.NEAR_INLAND.mid(), inland);
				float oldBeach = original(detected, map);
				assertNotEquals(inland, oldBeach);
				assertEquals(rules == WorldRules.COASTAL_COLUMNS ? inland : oldBeach, read(detected, map));
			} finally {
				world.close();
			}
		}
	}

	@Test
	void drySeabedsAndTheSharedOceanEndpointChangeOnlyWithTheRule() {
		for (int rules : new int[]{WorldRules.COAST_BY_WATER_LINE - 1, WorldRules.COAST_BY_WATER_LINE}) {
			var world = world(rules);
			try {
				var map = world.generator.getHeightmap();
				var cell = new Cell();
				boolean current = rules == WorldRules.COAST_BY_WATER_LINE;
				long border = Climate.quantizeCoord(Continentalness.OCEAN.min());
				for (var terrain : List.of(TerrainType.DEEP_OCEAN, TerrainType.SHALLOW_OCEAN)) {
					cell.terrain = terrain;
					cell.height = map.levels().water;
					cell.continentEdge = map.controlPoints().deepOcean;
					long expected = current ? border + (terrain.isDeepOcean() ? -1 : 1) : Climate.quantizeCoord(original(cell, map));
					assertEquals(expected, Climate.quantizeCoord(read(cell, map)));
					cell.height = Math.nextUp(map.levels().water);
					assertEquals(current ? Continentalness.COAST.mid() : original(cell, map), read(cell, map));
					cell.continentEdge = terrain.isDeepOcean() ? 0 : map.controlPoints().shallowOcean;
					for (byte form : new byte[]{FluvialLandform.CHANNEL, FluvialLandform.LAKE, FluvialLandform.RILL}) {
						cell.fluvialLandform = form;
						assertEquals(original(cell, map), read(cell, map));
					}
					cell.fluvialLandform = FluvialLandform.NONE;
				}
				for (var terrain : List.of(TerrainType.COAST, TerrainType.BEACH, TerrainType.ISLAND_BEACH,
						TerrainType.MUSHROOM_FIELDS, TerrainType.RIVER, TerrainType.LAKE)) {
					cell.terrain = terrain;
					cell.height = map.levels().water - map.levels().unit;
					assertEquals(original(cell, map), read(cell, map));
				}
			} finally {
				world.close();
			}
		}
	}

	@Test
	void collapsedIntervalsUseTheMiddleInBothWorlds() {
		for (int rules : new int[]{WorldRules.COAST_BY_WATER_LINE - 1, WorldRules.COAST_BY_WATER_LINE}) {
			var world = world(rules);
			try {
				var map = world.generator.getHeightmap();
				var points = map.controlPoints();
				var cell = new Cell();
				cell.height = map.levels().water;
				float deep = points.deepOcean, shallow = points.shallowOcean, beach = points.beach;
				points.deepOcean = 0;
				cell.terrain = TerrainType.DEEP_OCEAN;
				assertEquals(Continentalness.DEEP_OCEAN.mid(), read(cell, map));
				points.deepOcean = deep;
				points.shallowOcean = points.deepOcean;
				cell.terrain = TerrainType.SHALLOW_OCEAN;
				assertEquals(Continentalness.OCEAN.mid(), read(cell, map));
				points.shallowOcean = shallow;
				points.beach = points.shallowOcean;
				cell.terrain = TerrainType.BEACH;
				assertEquals(Continentalness.COAST.mid(), read(cell, map));
				cell.terrain = TerrainType.ISLAND_BEACH;
				assertEquals(Continentalness.COAST.mid(), read(cell, map));
				points.beach = beach;
				points.inland = points.beach;
				cell.terrain = TerrainType.COAST;
				assertEquals(Continentalness.NEAR_INLAND.mid(), read(cell, map));
			} finally {
				world.close();
			}
		}
	}

	// Field.CONTINENT from 85da917f6, before the water-line rule.
	private static float original(Cell cell, Heightmap heightmap) {
		Levels levels = heightmap.levels();
		ControlPoints controlPoints = heightmap.controlPoints();
		float deepOcean = controlPoints.deepOcean;
		float shallowOcean = controlPoints.shallowOcean;
		float beach = controlPoints.beach;
		float inland = controlPoints.inland;
		heightmap.fakeWaterBiomeResolver().apply(cell);
		var fakeWaterBiome = cell.fakeWaterBiome;
		if (fakeWaterBiome.isRiver()) {
			return Continentalness.NEAR_INLAND.mid();
		}
		if (fakeWaterBiome.isOcean()) {
			return Continentalness.OCEAN.mid();
		}
		if(cell.terrain == TerrainType.MUSHROOM_FIELDS) {
			return Continentalness.MUSHROOM_FIELDS.mid();
		}
		if(cell.terrain.isDeepOcean()) {
			float alpha = NoiseUtil.clamp(cell.continentEdge, 0.0F, deepOcean);
			alpha = NoiseUtil.lerp(alpha, 0.0F, deepOcean, 0.0F, 1.0F);
			return NoiseUtil.lerp(Continentalness.DEEP_OCEAN.min() + 0.05F, Continentalness.DEEP_OCEAN.max(), alpha);
		}
		if(cell.terrain.isShallowOcean()) {
			float alpha = NoiseUtil.clamp(cell.continentEdge, deepOcean, shallowOcean);
			alpha = NoiseUtil.lerp(alpha, deepOcean, shallowOcean, 0.0F, 0.98F);
			return NoiseUtil.lerp(Continentalness.OCEAN.min(), Continentalness.OCEAN.max(), alpha);
		}
		if(cell.terrain == TerrainType.ISLAND_BEACH) {
			float alpha = NoiseUtil.clamp(cell.continentEdge, shallowOcean, beach);
			alpha = NoiseUtil.lerp(alpha, shallowOcean, beach, 0.0F, 1.0F);
			return NoiseUtil.lerp(Continentalness.COAST.min(), Continentalness.COAST.min() + (Continentalness.COAST.max() - Continentalness.COAST.min()) * 0.3F, alpha);
		}
		if(cell.terrain.getDelegate() == TerrainCategory.BEACH && cell.height + cell.beachNoise < levels.water(5)) {
			float alpha = NoiseUtil.clamp(cell.continentEdge, shallowOcean, beach);
			alpha = NoiseUtil.lerp(alpha, shallowOcean, beach, 0.0F, 1.0F);
			return NoiseUtil.lerp(Continentalness.COAST.min(), Continentalness.COAST.max(), alpha);
		}
		float alpha = NoiseUtil.clamp(cell.continentEdge, beach, inland);
		alpha = NoiseUtil.lerp(alpha, beach, inland, 0.0F, 1.0F);
		return NoiseUtil.lerp(Continentalness.NEAR_INLAND.mid(), Continentalness.FAR_INLAND.max(), alpha);
	}
}
