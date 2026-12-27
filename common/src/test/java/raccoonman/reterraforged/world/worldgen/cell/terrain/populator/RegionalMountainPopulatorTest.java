package raccoonman.reterraforged.world.worldgen.cell.terrain.populator;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import java.util.HashSet;
import java.util.Set;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.TestContexts;

import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.noise.module.Noises;
import raccoonman.reterraforged.world.worldgen.cell.terrain.populator.RegionalMountainPopulator.Region;
import raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainType;

class RegionalMountainPopulatorTest {
	@BeforeAll
	static void bootstrap() {
		TestContexts.bootstrapMinecraft();
	}

	@Test
	void selectsAStableProfileForEachTerrainRegion() {
		var variants = new Region(profile(10.0F), profile(20.0F), profile(30.0F));
		RegionalMountainPopulator populator = new RegionalMountainPopulator(variants, Float.POSITIVE_INFINITY);
		Set<Float> selectedProfiles = new HashSet<>();

		for (int i = 0; i < 256; i++) {
			float regionId = i / 255.0F;
			Cell first = new Cell();
			first.terrainRegionId = regionId;
			first.terrainRegionEdge = 1.0F;
			populator.apply(first, 0.0F, 0.0F);

			Cell second = new Cell();
			second.terrainRegionId = regionId;
			second.terrainRegionEdge = 1.0F;
			populator.apply(second, 0.0F, 0.0F);
			assertEquals(first.height, second.height, "the same region chooses the same profile");
			selectedProfiles.add(first.height);
		}

		assertEquals(Set.of(10.0F, 20.0F, 30.0F), selectedProfiles);
	}

	@Test
	void blendsVariantAttributesToTheStandardProfileAtRegionEdges() {
		RegionalMountainPopulator populator = new RegionalMountainPopulator(
			new Region(profile(30), profile(10), profile(30)), Float.POSITIVE_INFINITY);
		Cell cell = new Cell();
		cell.terrainRegionId = 0.0F;
		cell.terrainRegionEdge = 0.5F;

		populator.apply(cell, 0.0F, 0.0F);

		assertEquals(20.0F, cell.height, 1.0E-6F);
		assertEquals(2.0F, cell.erosion, 1.0E-6F);
		assertEquals(-2.0F, cell.weirdness, 1.0E-6F);
		assertEquals(TerrainType.MOUNTAIN_CHAIN, cell.terrain);
	}

	@Test
	void zeroEdgeUsesTheStandardProfileAndOutOfRangeEdgesAreClamped() {
		RegionalMountainPopulator populator = new RegionalMountainPopulator(
			new Region(profile(30), profile(10), profile(30)), Float.POSITIVE_INFINITY);
		Cell edge = new Cell();
		edge.terrainRegionEdge = 0.0F;
		populator.apply(edge, 0.0F, 0.0F);
		assertEquals(10.0F, edge.height);

		Cell outside = new Cell();
		outside.terrainRegionEdge = 2.0F;
		populator.apply(outside, 0.0F, 0.0F);
		assertEquals(30.0F, outside.height);
		assertNotEquals(edge.height, outside.height);
	}

	@Test
	void clampsRegionalVariantToTheWorldTerrainUpperBound() {
		RegionalMountainPopulator populator = new RegionalMountainPopulator(
			new Region(profile(30), profile(20), profile(30)), 1.25F);
		Cell cell = new Cell();
		cell.terrainRegionEdge = 1.0F;

		populator.apply(cell, 0.0F, 0.0F);

		assertEquals(1.25F, cell.height, 1.0E-6F);
	}

	private static TerrainPopulator profile(float height) {
		return new TerrainPopulator(TerrainType.MOUNTAIN_CHAIN, Noises.zero(), Noises.constant(height),
			Noises.constant(height / 10), Noises.constant(-height / 10), 1);
	}
}
