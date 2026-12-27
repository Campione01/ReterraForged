package raccoonman.reterraforged.world.worldgen.densityfunction;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;

import net.minecraft.world.level.biome.Climate;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.data.worldgen.preset.settings.IslandGenerationMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldRules;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldSettings.ControlPoints;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.biome.Continentalness;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels;
import raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainCategory;
import raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainType;
import raccoonman.reterraforged.world.worldgen.noise.NoiseUtil;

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
