package raccoonman.reterraforged.world.worldgen.cell.climate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Consumer;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.data.worldgen.preset.settings.WorldRules;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.biome.Temperature;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.CellPopulator;
import raccoonman.reterraforged.world.worldgen.cell.climate.Climate.Centre;
import raccoonman.reterraforged.world.worldgen.cell.climate.Climate.Centres;
import raccoonman.reterraforged.world.worldgen.cell.continent.Continent;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels;
import raccoonman.reterraforged.world.worldgen.cell.rivermap.Rivermap;
import raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainCategory;
import raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainType;
import raccoonman.reterraforged.world.worldgen.noise.NoiseUtil;
import raccoonman.reterraforged.world.worldgen.noise.module.Noises;
import raccoonman.reterraforged.world.worldgen.util.Seed;

class GroundCentresTest {
	private static final int SEED = 42, SIZE = 256;

	@BeforeAll
	static void bootstrap() {
		TestContexts.bootstrapMinecraft();
	}

	private record Query(int x, int z, float edge, Centres expected) {
		Centres read(Heightmap map) {
			return map.climate().centres(map, this.x, this.z, this.edge);
		}
	}

	@Test
	void warpedWinnerAndBothHeightsAgreeInReverseOrderOnEightThreadsWithoutChangingTheClimate() throws Exception {
		var preset = TestContexts.withRules(TestContexts.preset(), WorldRules.BIOME_MANAGEMENT);
		var context = GeneratorContext.makeUncached(preset, TestContexts.noise(preset), SEED, 1, 1, 1, null);
		try {
			Heightmap map = context.generator.getHeightmap();
			List<Query> queries = new ArrayList<>();
			int changedWinner = 0, positive = 0, negative = 0, snowy = 0;
			Cell column = new Cell(), original = new Cell(), raw = new Cell();
			for (int z = -12000; z < 12000; z += 257) {
				for (int x = -12000; x < 12000; x += 263) {
					map.applyLand(column.reset(), x, z, true);
					if (column.biomeRegionEdge >= 0.4F || column.height <= map.levels().water || column.terrain.getCategory() == TerrainCategory.ISLAND) continue;
					Centres pair = map.climate().centres(map, x, z, column.biomeRegionEdge);
					queries.add(new Query(x, z, column.biomeRegionEdge, pair));
					if (column.temperature < Temperature.LEVEL_0.max()) {
						assertNull(pair);
						snowy++;
					}
					if (pair == null) continue;
					assertClimate(column, pair.nearest());
					for (Centre centre : List.of(pair.nearest(), pair.second())) {
						map.applyTerrain(raw.reset(), centre.x(), centre.z());
						assertEquals(raw.height * map.levels().worldHeight, centre.heightBlocks());
						assertTrue(centre.temperature() >= Temperature.LEVEL_0.max());
					}
					map.climate().biomeNoise().apply(original.reset(), x, z, x, z, false);
					if (original.regionTemperature != column.regionTemperature) changedWinner++;
					map.applyLand(original.reset(), x, z, true);
					assertClimate(original, pair.nearest());
					assertEquals(column.biomeRegionEdge, original.biomeRegionEdge);
					assertEquals(column.height, original.height);
					assertSame(column.biome, original.biome);
					assertSame(column.terrain, original.terrain);
					if (pair.signedEdge() > 0) positive++;
					if (pair.signedEdge() < 0) negative++;
				}
			}
			assertTrue(changedWinner > 0 && positive > 0 && negative > 0 && snowy > 0,
				"displaced winners " + changedWinner + ", positive " + positive + ", negative " + negative + ", snowy " + snowy);
			try (var threads = Executors.newFixedThreadPool(8)) {
				List<Future<?>> checks = new ArrayList<>();
				for (int worker = 0; worker < 8; worker++) {
					int start = queries.size() - 1 - worker;
					checks.add(threads.submit(() -> {
						for (int i = start; i >= 0; i -= 8) {
							Query query = queries.get(i);
							assertEquals(query.expected, query.read(map));
						}
					}));
				}
				for (var check : checks) check.get();
			}
		} finally {
			context.close();
		}
	}

	private static void assertClimate(Cell cell, Centre centre) {
		assertEquals(cell.temperature, centre.temperature());
		assertEquals(cell.moisture, centre.moisture());
		assertEquals(cell.regionMoisture, centre.rain());
		assertEquals(cell.regionTemperature, centre.warmth());
		assertEquals(Climate.placeInBelt(cell), Climate.placeInBelt(centre.warmth()));
		assertEquals(cell.macroBiomeId, centre.territory());
		assertEquals(cell.biomeRegionId, centre.area());
	}

	@Test
	void aTieKeepsTheFirstCentreInScanOrderAndCrossingItReversesTheSign() {
		Heightmap map = plain(true);
		var module = map.climate().biomeNoise();
		Cell cell = new Cell();
		// A power-of-two cell size preserves exact midpoints when they exist in float coordinates.
		for (int z = -8; z < 8; z++) {
			for (int x = -8; x < 8; x++) {
				var left = NoiseUtil.cell(SEED, x, z);
				var right = NoiseUtil.cell(SEED, x + 1, z);
				float lx = (x + left.x()) * SIZE, lz = (z + left.y()) * SIZE;
				float rx = (x + 1 + right.x()) * SIZE, rz = (z + right.y()) * SIZE;
				float mx = (lx + rx) * 0.5F, mz = (lz + rz) * 0.5F;
				module.apply(cell.reset(), mx, mz, mx, mz);
				if (cell.biomeRegionEdge != 0.0F) continue;
				Centres tie = module.centres(map, mx, mz);
				if (tie == null) continue;
				assertEquals(NoiseUtil.floor(lx), tie.nearest().x());
				assertEquals(NoiseUtil.floor(lz), tie.nearest().z());
				assertEquals(NoiseUtil.floor(rx), tie.second().x());
				assertEquals(NoiseUtil.floor(rz), tie.second().z());
				assertClimate(cell, tie.nearest());
				assertEquals(0.0F, tie.signedEdge());
				Centres before = module.centres(map, mx - 0.125F, mz), after = module.centres(map, mx + 0.125F, mz);
				assertNotNull(before);
				assertNotNull(after);
				assertTrue(before.signedEdge() > 0 && after.signedEdge() < 0);
				assertEquals(tie.nearest(), before.nearest());
				assertEquals(tie.second(), after.nearest());
				assertEquals(tie.nearest(), after.second());
				return;
			}
		}
		throw new AssertionError("No exact mainland tie");
	}

	@Test
	void samplesOnlyOnDemandAndRejectsExcludedTerrainAtEitherCentre() {
		Heightmap map = plain(true), unmanaged = plain(false);
		Query query = edge(map);
		int[] probes = {0};
		Heightmap counted = withTerrain(map, (cell, x, z) -> {
			probes[0]++;
			map.terrain().apply(cell, x, z);
		});
		assertNull(query.read(unmanaged));
		assertNull(map.climate().centres(counted, query.x, query.z, 0.4F));
		assertNull(map.climate().centres(counted, query.x, query.z, Float.NaN));
		assertEquals(0, probes[0]);
		assertEquals(query.expected, query.read(counted));
		assertEquals(2, probes[0]);
		assertEquals(query.expected, query.read(counted));
		assertEquals(2, probes[0]);
		List<Consumer<Cell>> excluded = List.of(cell -> cell.height = map.levels().water, cell -> cell.terrain = TerrainType.SHALLOW_OCEAN,
			cell -> cell.terrain = TerrainType.COAST, cell -> cell.terrain = TerrainType.BEACH, cell -> cell.terrain = TerrainType.RIVER,
			cell -> cell.terrain = TerrainType.LAKE, cell -> cell.fluvialLandform = FluvialLandform.DELTA, cell -> cell.terrain = TerrainType.ISLAND,
			cell -> cell.terrain = TerrainType.MOUNTAIN_CHAIN, cell -> cell.terrain = TerrainType.VOLCANO, cell -> cell.erosion = -0.5F);
		for (Centre centre : List.of(query.expected.nearest(), query.expected.second())) {
			for (var change : excluded) {
				Heightmap masked = withTerrain(map, (cell, x, z) -> {
					map.terrain().apply(cell, x, z);
					if (x == centre.x() && z == centre.z()) change.accept(cell);
				});
				assertNull(query.read(masked));
			}
		}
		assertEquals(query.expected, query.read(map));
	}

	private static Query edge(Heightmap map) {
		Cell cell = new Cell();
		for (int x = -4096; x < 4096; x += 4) {
			map.climate().biomeNoise().apply(cell.reset(), x, 0, x, 0);
			Centres pair = map.climate().centres(map, x, 0, cell.biomeRegionEdge);
			if (pair != null) return new Query(x, 0, cell.biomeRegionEdge, pair);
		}
		throw new AssertionError("No mainland edge");
	}

	private static Heightmap withTerrain(Heightmap map, CellPopulator terrain) {
		return new Heightmap(terrain, map.region(), map.continent(), map.climate(), map.levels(), map.controlPoints(), map.terrainFrequency(),
			map.beachNoise(), map.fakeWaterBiomeResolver());
	}

	private static Heightmap plain(boolean managed) {
		var preset = TestContexts.withRules(TestContexts.preset(), WorldRules.BIOME_MANAGEMENT);
		preset.climate().biomeShape.biomeSize = SIZE;
		preset.climate().biomeShape.biomeWarpStrength = 0;
		Levels levels = new Levels(preset);
		Continent land = new Continent() {
			@Override public void apply(Cell cell, float x, float z) { cell.continentEdge = 1.0F; }
			@Override public float getEdgeValue(float x, float z) { return 1.0F; }
			@Override public long getNearestCenter(float x, float z) { throw new AssertionError(); }
			@Override public Rivermap getRivermap(int x, int z) { throw new AssertionError("Unexpected river query"); }
		};
		var points = preset.world().controlPoints;
		var module = new ClimateModule(new Seed(SEED), land, points, preset.climate(), levels, managed ? new ContinentalClimate(SEED, land, preset) : null);
		var zero = Noises.constant(0.0F);
		var climate = new Climate(SEED, zero, zero, 0, levels, module);
		return new Heightmap((cell, x, z) -> cell.height = 0.5F, (cell, x, z) -> {}, land, climate, levels, points, 1.0F, zero, null);
	}
}
