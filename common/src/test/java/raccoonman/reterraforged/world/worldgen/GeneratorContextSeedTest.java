package raccoonman.reterraforged.world.worldgen;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.data.worldgen.preset.settings.IslandGenerationMode;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.terrain.populator.IslandGenerationPolicy;
import raccoonman.reterraforged.world.worldgen.hydrology.FluvialInputFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialDriverSampler;
import raccoonman.reterraforged.world.worldgen.util.Seed;

class GeneratorContextSeedTest {
	@BeforeAll
	static void bootstrapMinecraft() {
		TestContexts.bootstrapMinecraft();
	}

	@Test
	void terrainOffsetsAndNextWrapAtTheSignedIntBoundary() {
		for (int root : new int[] {0, 1, -1, Integer.MIN_VALUE, Integer.MAX_VALUE}) {
			var seed = new Seed(root);
			assertEquals(root, seed.next());
			assertEquals(root + 1, seed.next());
			assertEquals(root, seed.split().next());
			assertEquals(root + 789124, seed.offset(789124).next());
		}
	}

	@Test
	void highWordDoesNotMoveRawTerrainOrRiverMasksButStillIdentifiesTheWorld() {
		long world = 0x1234_5678_9ABC_DEF0L;
		int low = 0x9ABC_DEF0;
		var preset = TestContexts.preset();
		preset.island().enableArchipelago = true;
		var noises = TestContexts.noise(preset);
		var full = GeneratorContext.makeUncached(preset, noises, world, 1, 0, 1, null);
		var reference = GeneratorContext.makeUncached(preset, noises, low, 1, 0, 1, null);
		try {
			assertEquals(world, full.worldSeed());
			assertEquals(low, full.seed.root());
			assertEquals(low + 764321, full.seed.offset(764321).root());
			assertNotEquals(FluvialInputFingerprint.solverSeed(world, 0), FluvialInputFingerprint.solverSeed(low, 0));
			assertNotEquals(Seed.toInt(world), Seed.toInt(low));
			// Compare before Phacelle: the filter deliberately mixes the complete seed.
			for (int x : new int[] {-3968, -16, 0, 127, 8129}) {
				for (int z : new int[] {-2208, -1, 16, 509}) {
					var a = rawColumn(reference, x, z);
					var b = rawColumn(full, x, z);
					assertEquals(a.height, b.height);
					assertEquals(a.riverMask, b.riverMask);
					assertEquals(a.temperature, b.temperature);
					assertEquals(a.moisture, b.moisture);
					assertEquals(a.biome, b.biome);
				}
			}
		} finally {
			reference.close();
			full.close();
		}
	}

	@Test
	void mainlandRainfallUsesTheHistoricalBiomeRegionAxes() {
		var preset = TestContexts.preset();
		preset.island().enableArchipelago = false;
		for (long seed : new long[] {0L, 0x1234_5678_9ABC_DEF0L}) {
			var context = GeneratorContext.makeUncached(preset, TestContexts.noise(preset), seed, 1, 0, 1, null);
			try {
				var map = context.generator.getHeightmap();
				var sampler = FluvialDriverSampler.heightmap(map);
				var sample = new FluvialDriverSampler.Sample();
				int dry = 0;
				for (int x : new int[] {-2048, -256, 0, 512, 2048}) {
					for (int z : new int[] {-1536, 0, 1024}) {
						Cell cell = new Cell();
						map.applyTerrainAboveWater(cell, x, z);
						if (cell.height <= map.levels().water) continue;
						map.applyClimate(cell, x, z, true);
						sampler.sample(x, z, sample);
						assertEquals(cell.biome.getTemperature(cell.biomeRegionId), sample.temperature());
						assertEquals(cell.biome.getMoisture(cell.biomeRegionId), sample.moisture());
						dry++;
					}
				}
				assertNotEquals(0, dry, "no land for seed " + seed);
			} finally {
				context.close();
			}
		}
	}

	private static Cell rawColumn(GeneratorContext context, int x, int z) {
		var map = context.generator.getHeightmap();
		Cell cell = new Cell();
		map.applyRawTerrainForFilters(cell, x, z);
		map.applyRivers(cell, x, z, map.continent().getRivermap(cell));
		map.finishTerrain(cell, x, z);
		map.applyClimate(cell, x, z, true);
		return cell;
	}

	@Test
	void enhancedIslandSaltUsesTheTerrainWordOnly() {
		long world = 0x1234_5678_9ABC_DEF0L;
		assertEquals(0x9ABC_DEF0, IslandGenerationPolicy.seedSalt(IslandGenerationMode.ENHANCED, world));
		assertEquals(0, IslandGenerationPolicy.seedSalt(IslandGenerationMode.LEGACY, world));
	}
}
