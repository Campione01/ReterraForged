package raccoonman.reterraforged.world.worldgen.cell.heightmap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import raccoonman.reterraforged.data.worldgen.preset.settings.SeabedMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.ShoreProfileMode;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.continent.Continent;
import raccoonman.reterraforged.world.worldgen.cell.rivermap.Rivermap;
import raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainType;
import raccoonman.reterraforged.world.worldgen.cell.terrain.populator.OceanPopulator;
import raccoonman.reterraforged.world.worldgen.noise.module.Noises;

class D208TerrainTest {
	@BeforeAll
	static void bootstrap() {
		TestContexts.bootstrapMinecraft();
	}

	@Test
	void opensASandyFaceAcrossAnUnconnectedRegionBorderSheetWithoutMovingLand() {
		Heightmap map = sheet(0.065F);
		assertEquals(0.0F, depth(map, 0), 0.0F);
		assertTrue(depth(map, -8) < 0.0F);
		assertTrue(depth(map, 5) < 1.0F);
		assertTrue(depth(map, 24) > 1.0F);
		assertTrue(depth(map, 400) > 1.0F);
	}

	@Test
	void aRockFaceReachesOneMetreBeforeAnOpenSandFace() {
		assertTrue(depth(sheet(0.6F), 9) > 1.0F);
		assertTrue(depth(sheet(0.065F), 9) < 1.0F);
	}

	@Test
	void theShallowSandyFaceFollowsTheCrossingBetweenKnots() {
		assertTrue(depth(sheet(0.065F), 6) < 0.60F);
	}
	@Test
	void paddedDeepOceanFinishesTheFloorWithoutEnteringTheCoastalGrid() {
		Heightmap map = sheet(0.065F);
		Cell floor = new Cell();
		floor.terrain = TerrainType.DEEP_OCEAN;
		floor.continentEdge = map.controlPoints().deepOcean - 0.05F;
		floor.seabedHeight = map.levels().scale(-5);
		Cell shallow = new Cell();
		shallow.terrain = TerrainType.SHALLOW_OCEAN;
		shallow.continentEdge = floor.continentEdge;
		shallow.height = map.levels().water(-1);
		Cell[] cells = { floor, shallow };

		assertFalse(map.finishSeabed(cells, 1), "pooled slots beyond the padded tile do not influence the bound");
		assertEquals(floor.seabedHeight, floor.height, 0.0F);
		assertTrue(map.finishSeabed(cells, cells.length), "a shallow cell inside the padded grid can still need the profile");

		Cell shelf = new Cell();
		shelf.terrain = TerrainType.DEEP_OCEAN;
		shelf.continentEdge = floor.continentEdge;
		shelf.continentEdgeBeforeBay = map.controlPoints().deepOcean;
		shelf.height = map.levels().water(-30);
		assertTrue(map.finishSeabed(new Cell[] { shelf }, 1), "a remapped bay can require a deep wet-bed join");
	}

	@Test
	void unclampingWorksWithoutTheShoreProfileAndLegacyClampIsIndependent() {
		var unclamped = TestContexts.preset();
		unclamped.world().properties.worldDepth = 64;
		unclamped.world().properties.oceanDepth = unclamped.world().properties.maximumOceanDepth();
		unclamped.world().properties.shoreProfile = ShoreProfileMode.OFF;
		var legacy = unclamped.copy();
		legacy.world().properties.seabedMode = SeabedMode.LEGACY_ZERO;
		var a = GeneratorContext.makeUncached(unclamped, TestContexts.noise(unclamped), 42, 3, 2, 2, null);
		var b = GeneratorContext.makeUncached(legacy, TestContexts.noise(legacy), 42, 3, 2, 2, null);
		Cell x = new Cell();
		Cell y = new Cell();
		int below = 0;
		try {
			Heightmap open = a.generator.getHeightmap();
			Heightmap old = b.generator.getHeightmap();
			for (int z = -52704; z < -49700; z += 24) {
				for (int i = -35840; i < -32768; i += 24) {
					open.applyTerrain(x.reset(), i, z);
					old.applyTerrain(y.reset(), i, z);
					if (x.height < 0.0F && x.terrain == TerrainType.DEEP_OCEAN) {
						assertEquals(0.0F, y.height);
						assertTrue(x.height >= open.levels().scale(-unclamped.world().properties.worldDepth));
						below++;
					}
				}
			}
			assertTrue(below > 50, "negative deep-ocean witnesses: " + below);
			assertTrue(open.needsTerrainFinish());
			assertTrue(!old.needsTerrainFinish());
		} finally {
			a.close();
			b.close();
		}
	}

	private static Heightmap sheet(float slope) {
		Levels levels = new Levels(256, 63);
		Continent continent = new Continent() {
			@Override
			public float getEdgeValue(float x, float z) { return 0.84F; }

			@Override
			public long getNearestCenter(float x, float z) { return 0; }

			@Override
			public Rivermap getRivermap(int x, int z) { return null; }

			@Override
			public void apply(Cell cell, float x, float z) { cell.continentEdge = 0.84F; }
		};
		return new Heightmap((cell, x, z) -> {
			cell.terrain = TerrainType.FLATS;
			cell.height = levels.water + (x <= 0 ? -x * slope : -0.45F) * levels.unit;
		}, (cell, x, z) -> {}, continent, null, levels, TestContexts.preset().world().controlPoints,
			1.0F, Noises.constant(0), null, false, 0.0F, false,
			new CoastalProfile(new OceanPopulator(TerrainType.DEEP_OCEAN, Noises.constant(0), levels.scale(-5)), 1.0F));
	}

	private static float depth(Heightmap map, int x) {
		Cell cell = new Cell();
		map.applyTerrain(cell, x, 0);
		return (map.levels().water - cell.height) * map.levels().worldHeight;
	}
}
