package raccoonman.reterraforged.world.worldgen.cell.terrain.populator;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Consumer;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.TerrainSettings.Terrain;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldRules;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.CellPopulator;
import raccoonman.reterraforged.world.worldgen.cell.continent.ContinentLerper2;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.RegionConfig;
import raccoonman.reterraforged.world.worldgen.cell.terrain.Blender;
import raccoonman.reterraforged.world.worldgen.cell.terrain.IslandBlender;
import raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainType;
import raccoonman.reterraforged.world.worldgen.cell.terrain.region.RegionLerper;
import raccoonman.reterraforged.world.worldgen.cell.terrain.region.RegionModule;
import raccoonman.reterraforged.world.worldgen.cell.terrain.region.RegionSelector;
import raccoonman.reterraforged.world.worldgen.noise.module.Noises;
import raccoonman.reterraforged.world.worldgen.util.Seed;

/** The volcanoes from WorldRules.CENTRED_VOLCANOES on: one in the middle of each of their regions. */
class VolcanoPopulatorTest {
	private static final int SEED = 42;
	private static final int REGION_BLOCKS = 1200;
	private static final int WORLD_TOP = 384;
	private static final float BLOCKS_PER_UNIT = 5.0F;
	private static final Levels LEVELS = new Levels(256, 63);
	/** The lowest and the highest summit of the recipe, the rim of its craters as a share of the summit, and the highest low ground. */
	private static final float LOWEST_SUMMIT = 0.45F, HIGHEST_SUMMIT = 0.65F, RIM = 0.94F, LOWLANDS = 0.1F;

	@BeforeAll
	static void bootstrap() {
		TestContexts.bootstrapMinecraft();
	}

	@Test
	void eachRegionHasAWholeConeWithItsCraterInTheMiddle() {
		RegionModule regions = regions();
		VolcanoPopulator volcano = volcano(regions, (settings) -> {}, WORLD_TOP);
		for (Cell site : sites(regions)) {
			float next = REGION_BLOCKS * regions.distanceToNextSite(site.terrainRegionCenterX, site.terrainRegionCenterZ);
			float size = Math.min(1.0F, 1.4F * next / REGION_BLOCKS);
			float rim = 0.0F;
			float floor = Float.MAX_VALUE;
			for (int dz = -100; dz <= 100; dz += 4) {
				for (int dx = -100; dx <= 100; dx += 4) {
					Cell cell = sample(volcano, site, dx, dz);
					rim = Math.max(rim, cell.height);
					if (cell.terrain == TerrainType.VOLCANO_PIPE) {
						floor = Math.min(floor, cell.height);
					}
				}
			}
			assertTrue(floor < rim - 0.1F * LOWEST_SUMMIT * size, "a crater at " + at(site) + ": rim " + rim + ", pipe " + floor);
			float surroundings = around(volcano, site, 0.5F * next);
			assertTrue(rim - surroundings > 0.5F * LOWEST_SUMMIT * size, "a cone at " + at(site) + ": rim " + rim + " over " + surroundings);
			// Where its region ends it has fallen to a tenth, and farther out there is nothing of it.
			assertTrue(surroundings < LEVELS.ground + HIGHEST_SUMMIT * (0.2F + 0.1F * size) + LOWLANDS, at(site));
			assertEquals(0.0F, Math.max(0.0F, around(volcano, site, next + 200.0F) - (LEVELS.ground + HIGHEST_SUMMIT * 0.2F + LOWLANDS)), at(site));
		}
	}

	@Test
	void theRegionalWaterReserveFollowsTheLongAndShortSidesOfTheRim() {
		var regions = regions();
		var settings = TestContexts.preset().terrain().volcano;
		settings.horizontalScale = 1;
		var placement = new VolcanoPopulator.Placement(regions, BLOCKS_PER_UNIT, WORLD_TOP, true);
		var cone = new VolcanoPopulator(new Seed(SEED), config(), LEVELS, settings, placement);
		Cell site = new Cell();
		regions.apply(site, 0, 0);
		float x = site.terrainRegionCenterX, z = site.terrainRegionCenterZ;
		float width = REGION_BLOCKS * Math.min(1F, 1.4F * regions.distanceToNextSite(x, z));
		assertEquals(TerrainType.VOLCANO_PIPE, sample(cone, site, 0, 0).terrain);
		float edge = .15F * width + 2;
		boolean longer = false, shorter = false;
		for (int i = 0; i < 32; i++) {
			float dx = (float) Math.cos(i * Math.PI / 16), dz = (float) Math.sin(i * Math.PI / 16);
			longer |= cone.reserves(x, z, dx * (edge + 1), dz * (edge + 1), width, 0);
			shorter |= !cone.reserves(x, z, dx * (edge - 1), dz * (edge - 1), width, 0);
			assertTrue(cone.reserves(x, z, dx * width * .09F, dz * width * .09F, width, 0));
		}
		assertTrue(longer && shorter);
	}

	@Test
	void theCentredFlankDoesNotGainAnIndependentBandAtTheScaleThreshold() {
		var settings = TestContexts.preset().terrain().volcano;
		settings.horizontalScale = 2.0F;
		var regions = regions();
		// Neither scale adds a lowland octave. Every part of the cone must agree.
		for (float global : new float[] {0.50F, 0.53F}) {
			var placement = new VolcanoPopulator.Placement(regions, global, WORLD_TOP);
			var on = VolcanoPopulator.make(new Seed(SEED), config(), LEVELS, settings, placement, true);
			var off = VolcanoPopulator.make(new Seed(SEED), config(), LEVELS, settings, placement, false);
			for (Cell site : sites(regions)) {
				for (int distance = 0; distance <= REGION_BLOCKS / 2; distance += 8) {
					float x = (site.terrainRegionCenterX + distance) / global;
					float z = site.terrainRegionCenterZ / global;
					off.apply(site, x, z);
					float height = site.height;
					on.apply(site, x, z);
					assertEquals(height, site.height);
				}
			}
		}
	}

	@Test
	void theThreeScalesActOnTheVolcano() {
		RegionModule regions = regions();
		VolcanoPopulator designed = volcano(regions, (settings) -> {}, WORLD_TOP);
		VolcanoPopulator raised = volcano(regions, (settings) -> settings.baseScale = 1.5F, WORLD_TOP);
		VolcanoPopulator taller = volcano(regions, (settings) -> settings.verticalScale = 1.5F, WORLD_TOP);
		VolcanoPopulator narrower = volcano(regions, (settings) -> settings.horizontalScale = 0.4F, WORLD_TOP);
		for (Cell site : sites(regions)) {
			int wide = 0;
			int narrow = 0;
			for (int dz = -400; dz <= 400; dz += 20) {
				for (int dx = -400; dx <= 400; dx += 20) {
					float height = sample(designed, site, dx, dz).height;
					assertEquals(height + 0.5F * LEVELS.ground, sample(raised, site, dx, dz).height, 1.0E-5F);
					assertEquals(LEVELS.ground + 1.5F * (height - LEVELS.ground), sample(taller, site, dx, dz).height, 1.0E-5F);
					float half = LEVELS.ground + 0.25F;
					if (height > half) wide++;
					if (sample(narrower, site, dx, dz).height > half) narrow++;
				}
			}
			assertTrue(narrow < wide || wide == 0, at(site) + ": " + narrow + " of " + wide + " columns above the half");
		}
	}

	/** With the values the owner's preset had before these scales applied. */
	@Test
	void aVolcanoOfNineTimesTheHeightStaysBelowTheEndOfTheWorld() {
		int top = 1024;
		RegionModule regions = regions();
		VolcanoPopulator volcano = volcano(regions, (settings) -> {
			settings.baseScale = 2.0F;
			settings.verticalScale = 9.005155F;
			settings.horizontalScale = 3.1658292F;
		}, top);
		float highest = 0.0F;
		for (Cell site : sites(regions)) {
			for (int dz = -200; dz <= 200; dz += 8) {
				for (int dx = -200; dx <= 200; dx += 8) {
					highest = Math.max(highest, sample(volcano, site, dx, dz).height * LEVELS.worldHeight);
				}
			}
		}
		assertTrue(highest > 0.6F * top && highest < top, "highest y " + highest);
	}

	/** Through the heightmap of whole worlds, which asks for the rule. The shore profile is left out: it forms the sea bed after the land beside it, also across the border of a region. */
	@Test
	void onlyTheVolcanoRegionsOfAWorldWithTheRuleChange() {
		Preset preset = TestContexts.preset();
		GeneratorContext before = context(TestContexts.withRules(preset, WorldRules.CENTRED_VOLCANOES - 1));
		GeneratorContext ruled = context(TestContexts.withRules(preset, WorldRules.CENTRED_VOLCANOES));
		try {
			Cell old = new Cell();
			Cell cell = new Cell();
			RegionSelector recipes = recipes(ruled.generator.getHeightmap().terrain());
			Set<Float> withPipe = new HashSet<>();
			Map<String, Float> elsewhere = new TreeMap<>();
			int changed = 0;
			for (int z = -6000; z < 6000; z += 16) {
				for (int x = -6000; x < 6000; x += 16) {
					before.generator.getHeightmap().applyTerrainAboveWater(old.reset(), x, z);
					ruled.generator.getHeightmap().applyTerrainAboveWater(cell.reset(), x, z);
					// The recipe chosen for the region and not the column's type: mountains, coasts and the sea lie over parts of the volcanoes.
					CellPopulator recipe = recipes.get(cell.terrainRegionId);
					if (cell.terrain == TerrainType.VOLCANO_PIPE) withPipe.add(cell.terrainRegionCenterX);
					if (old.height == cell.height) continue;
					changed++;
					if (!(recipe instanceof VolcanoPopulator)) {
						elsewhere.merge(at(cell) + " " + recipe, Math.abs(cell.height - old.height) * LEVELS.worldHeight, Math::max);
					}
				}
			}
			assertEquals(Map.of(), elsewhere, "regions without a volcano that changed, with the most blocks");
			assertTrue(changed > 1000 && withPipe.size() >= 3, changed + " columns changed, " + withPipe.size() + " regions with a crater");
		} finally {
			ruled.close();
			before.close();
		}
	}

	/** What chooses the recipe of a region in a heightmap without the cross-fade. */
	private static RegionSelector recipes(CellPopulator terrain) {
		CellPopulator mainland = terrain instanceof IslandBlender islands ? islands.censusBaseTerrain() : terrain;
		Blender land = (Blender) ((ContinentLerper2) mainland).censusUpper();
		return (RegionSelector) ((RegionLerper) land.censusLower()).censusUpper();
	}

	private static RegionModule regions() {
		return new RegionModule(config());
	}

	private static RegionConfig config() {
		return new RegionConfig(SEED, REGION_BLOCKS, Noises.simplex(1, 400, 1), Noises.simplex(2, 400, 1), 200);
	}

	private static VolcanoPopulator volcano(RegionModule regions, Consumer<Terrain> change, int topBlockY) {
		Terrain settings = TestContexts.preset().terrain().volcano;
		change.accept(settings);
		return new VolcanoPopulator(new Seed(SEED), config(), LEVELS, settings, new VolcanoPopulator.Placement(regions, BLOCKS_PER_UNIT, topBlockY));
	}

	/** One cell for each of the regions around the origin, as the module writes it. */
	private static List<Cell> sites(RegionModule regions) {
		Set<Float> known = new HashSet<>();
		List<Cell> sites = new ArrayList<>();
		for (int z = -4000; z <= 4000; z += 400) {
			for (int x = -4000; x <= 4000; x += 400) {
				Cell cell = new Cell();
				regions.apply(cell, x, z);
				if (known.add(cell.terrainRegionCenterX)) {
					sites.add(cell);
				}
			}
		}
		assertTrue(sites.size() > 30, sites.size() + " regions");
		return sites;
	}

	private static Cell sample(VolcanoPopulator volcano, Cell site, float dx, float dz) {
		Cell cell = new Cell();
		cell.terrainRegionCenterX = site.terrainRegionCenterX;
		cell.terrainRegionCenterZ = site.terrainRegionCenterZ;
		volcano.apply(cell, (site.terrainRegionCenterX + dx) / BLOCKS_PER_UNIT, (site.terrainRegionCenterZ + dz) / BLOCKS_PER_UNIT);
		return cell;
	}

	/** The mean height on a circle around a site. */
	private static float around(VolcanoPopulator volcano, Cell site, float radius) {
		double sum = 0.0D;
		for (int i = 0; i < 64; i++) {
			double angle = i * Math.PI / 32.0D;
			sum += sample(volcano, site, (float) (radius * Math.cos(angle)), (float) (radius * Math.sin(angle))).height;
		}
		return (float) (sum / 64);
	}

	private static String at(Cell site) {
		return site.terrainRegionCenterX + ", " + site.terrainRegionCenterZ;
	}

	private static GeneratorContext context(Preset preset) {
		return GeneratorContext.makeUncached(preset, TestContexts.noise(preset), SEED, 3, 2, 2, null);
	}
}
