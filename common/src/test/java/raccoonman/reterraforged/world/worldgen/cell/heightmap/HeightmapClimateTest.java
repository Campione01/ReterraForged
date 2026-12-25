package raccoonman.reterraforged.world.worldgen.cell.heightmap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.biome.Erosion;
import raccoonman.reterraforged.world.worldgen.biome.Weirdness;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.climate.Climate;
import raccoonman.reterraforged.world.worldgen.cell.climate.ClimateModule;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialMarks;
import raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainType;
import raccoonman.reterraforged.world.worldgen.cell.terrain.fakewater.FakeWaterBiomeResolver;
import raccoonman.reterraforged.world.worldgen.densityfunction.CellSampler;
import raccoonman.reterraforged.world.worldgen.util.Seed;

class HeightmapClimateTest {
	private static final float THRESHOLD = 0.675F;
	private static final float LAND_EROSION = -0.62F;
	private static final float LAND_WEIRDNESS = 0.71F;
	private static Heightmap map;

	@BeforeAll
	static void setUp() {
		TestContexts.bootstrapMinecraft();
		var preset = TestContexts.preset();
		var points = preset.world().controlPoints;
		var levels = new Levels(320, 63);
		// Keep the test cell's chosen macro biome instead of sampling a seed-dependent region.
		var module = new ClimateModule(new Seed(0), null, points, preset.climate(), levels) {
			@Override
			public void apply(Cell cell, float x, float z, float originalX, float originalZ, boolean mask) {
				cell.biomeRegionEdge = 1.0F;
			}
		};
		var climate = new Climate(0, null, null, 0, levels, module);
		map = new Heightmap(null, null, null, climate, levels, points, 1.0F, null,
			new FakeWaterBiomeResolver(preset.fakeWaterBiomes(), levels));
	}

	@Test
	void dryValleyUsesHistoricalClimateThroughBiomeSampling() {
		Cell cell = land(0.25F);
		map.applyClimate(cell, 0, 0, true);
		assertSame(TerrainType.FLATS, cell.terrain);
		assertEquals(FluvialLandform.NONE, cell.fluvialLandform);
		assertFalse(cell.erosionMask);
		assertEquals(0.25F, cell.riverMask);
		assertClimate(cell, 0.445F, 0.34F);
		for (var terrain : java.util.List.of(TerrainType.ISLAND, TerrainType.ISLAND_BEACH, TerrainType.ISLAND_MOUNTAINS)) {
			Cell island = land(0.25F);
			island.terrain = terrain;
			map.applyClimate(island, 0, 0, true);
			assertEquals(LAND_EROSION, island.erosion);
			assertEquals(LAND_WEIRDNESS, island.weirdness);
		}
	}

	@Test
	void macroBiomeFlipStartsAtRiverMaskThreshold() {
		for (float mask : new float[] { Math.nextDown(THRESHOLD), THRESHOLD, Math.nextUp(THRESHOLD) }) {
			Cell cell = land(mask);
			map.applyClimate(cell, 0, 0, true);
			assertClimate(cell, mask < THRESHOLD ? 0.445F : LAND_EROSION, mask < THRESHOLD ? 0.34F : -LAND_WEIRDNESS);
		}
		Cell boundary = land(THRESHOLD);
		boundary.macroBiomeId = 0.5F;
		map.applyClimate(boundary, 0, 0, true);
		assertClimate(boundary, LAND_EROSION, LAND_WEIRDNESS);
	}

	@Test
	void realisticChannelAndLakeKeepMasksAndRiverClimate() {
		Cell channel = land(1.0F);
		FluvialMarks.channel(channel, FluvialMarks.RIVER_BIOME_MIN_WIDTH);
		map.applyClimate(channel, 0, 0, true);
		assertClimate(channel, -0.05F, 0.03F); // The high macro biome flips the river value before afterClimate.
		Cell lake = land(1.0F);
		FluvialMarks.lake(lake, true, map.levels().water(12));
		map.applyClimate(lake, 0, 0, true);
		assertClimate(lake, LAND_EROSION, -LAND_WEIRDNESS);
		for (Cell cell : new Cell[] { channel, lake }) {
			FluvialMarks.afterClimate(cell, map, null);
			assertTrue(cell.erosionMask);
			assertEquals(1.0F, cell.riverMask);
			assertClimate(cell, -0.05F, -0.03F);
		}
		assertSame(TerrainType.RIVER, channel.terrain);
		assertEquals(FluvialLandform.CHANNEL, channel.fluvialLandform);
		assertSame(TerrainType.LAKE, lake.terrain);
		assertEquals(FluvialLandform.LAKE, lake.fluvialLandform);
		assertTrue(lake.fluvialRiverClimate);
		assertEquals(map.levels().water(12), lake.fluvialWaterLevel);
	}

	@Test
	void lowMaskStillHonorsRiverSubmergedLakeAndWetlandTerrain() {
		Cell river = land(0.0F);
		river.terrain = TerrainType.RIVER;
		map.applyClimate(river, 0, 0, true);
		assertClimate(river, -0.05F, -0.03F);
		Cell lake = land(0.0F);
		lake.terrain = TerrainType.LAKE;
		lake.height = Math.nextDown(map.levels().water);
		map.applyClimate(lake, 0, 0, true);
		assertClimate(lake, Erosion.LEVEL_4.mid(), -0.03F);
		Cell wetland = land(0.0F);
		wetland.terrain = TerrainType.WETLAND;
		map.applyClimate(wetland, 0, 0, true);
		assertClimate(wetland, Erosion.LEVEL_6.mid(), Weirdness.VALLEY.mid());
	}

	private static Cell land(float mask) {
		Cell cell = new Cell();
		cell.terrain = TerrainType.FLATS;
		cell.height = map.levels().water(10);
		cell.erosion = LAND_EROSION;
		cell.weirdness = LAND_WEIRDNESS;
		cell.riverMask = mask;
		cell.macroBiomeId = Math.nextUp(0.5F);
		return cell;
	}

	private static void assertClimate(Cell cell, float erosion, float weirdness) {
		assertEquals(erosion, cell.erosion);
		assertEquals(weirdness, cell.weirdness);
		assertEquals(erosion, CellSampler.Field.EROSION.read(cell, map));
		assertEquals(weirdness, CellSampler.Field.WEIRDNESS.read(cell, map));
	}
}
