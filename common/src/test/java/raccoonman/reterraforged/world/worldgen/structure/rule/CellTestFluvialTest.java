package raccoonman.reterraforged.world.worldgen.structure.rule;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.WaterFixtureOverlay;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels;
import raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainType;
import raccoonman.reterraforged.world.worldgen.util.PosUtil;

/**
 * The structure cell rule on nodes a fluvial overlay owns (W8), on the water fixture: starts on or within 8 blocks of a channel or
 * lake are refused, starts on floodplains and walls clear of them are accepted, through the uncached path (no tile is loaded) and
 * through cached tiles alike; starts the overlay does not own get the legacy verdict.
 */
class CellTestFluvialTest {
	static final int SEED = 0;
	static final int TILE_BLOCKS = 16 << TestContexts.TILE_SIZE;
	static Preset preset;
	static WaterFixtureOverlay fixture;
	static CellTest rule;
	static final List<GeneratorContext> CONTEXTS = new ArrayList<>();

	@BeforeAll
	static void setUp() {
		TestContexts.bootstrapMinecraft();
		preset = TestContexts.preset();
		GeneratorContext probe = GeneratorContext.makeUncached(preset, TestContexts.noise(preset), SEED, TestContexts.TILE_SIZE, 1, TestContexts.BATCH_COUNT);
		Levels levels = probe.levels;
		Heightmap heightmap = probe.generator.getHeightmap();
		long centre = heightmap.continent().getNearestCenter(0, 0);
		int[] site = WaterFixtureOverlay.findSite(heightmap, levels, TILE_BLOCKS, PosUtil.unpackLeft(centre), PosUtil.unpackRight(centre));
		fixture = new WaterFixtureOverlay(heightmap, levels, site[0], site[1]);
		// The rule the presets register (PresetStructureRuleData).
		rule = StructureRules.cellTest(0.225F, TerrainType.MOUNTAIN_CHAIN, TerrainType.MOUNTAINS_1, TerrainType.MOUNTAINS_2, TerrainType.MOUNTAINS_3);
	}

	@AfterEach
	void closeContexts() {
		CONTEXTS.forEach(GeneratorContext::close);
		CONTEXTS.clear();
	}

	static GeneratorContext context(FluvialOverlay overlay) {
		GeneratorContext context = GeneratorContext.makeCached(preset, TestContexts.noise(preset), SEED, TestContexts.TILE_SIZE, TestContexts.BATCH_COUNT, false, overlay);
		CONTEXTS.add(context);
		return context;
	}

	static boolean test(GeneratorContext context, float dx, float dz) {
		return rule.test(context, fixture.originX() + Math.round(dx), fixture.originZ() + Math.round(dz));
	}

	@Test
	void startsOnOrNearWaterAreRefusedAndFloodplainsAndWallsAccepted() {
		GeneratorContext uncached = context(fixture);
		float trunkZ = WaterFixtureOverlay.trunkCentreZ(-30);
		assertEquals(FluvialLandform.CHANNEL, fixture.landform(-30, Math.round(trunkZ)));
		assertFalse(test(uncached, -30, trunkZ), "a start on the wide channel");
		assertEquals(FluvialLandform.CHANNEL, fixture.landform(WaterFixtureOverlay.TRIB_X, 40));
		assertFalse(test(uncached, WaterFixtureOverlay.TRIB_X, 40), "a start on the narrow tributary");
		assertEquals(FluvialLandform.LAKE, fixture.landform(WaterFixtureOverlay.LAKE_X, WaterFixtureOverlay.LAKE_Z));
		assertFalse(test(uncached, WaterFixtureOverlay.LAKE_X, WaterFixtureOverlay.LAKE_Z), "a start on the lake");
		assertEquals(FluvialLandform.FLOODPLAIN, fixture.landform(-30, Math.round(trunkZ - 9)));
		assertFalse(test(uncached, -30, trunkZ - 9), "a start on the floodplain 4 blocks from the channel");
		assertFalse(test(uncached, -30, trunkZ - 12), "a start on the floodplain 7 blocks from the channel");
		assertEquals(FluvialLandform.FLOODPLAIN, fixture.landform(-30, Math.round(trunkZ - 18)));
		assertTrue(test(uncached, -30, trunkZ - 18), "a start on the floodplain clear of the channel");
		assertEquals(FluvialLandform.WALL, fixture.landform(-30, Math.round(trunkZ - 27)));
		assertTrue(test(uncached, -30, trunkZ - 27), "a start on a wall");
		for (int tz = Math.floorDiv(fixture.originZ() - 60, TILE_BLOCKS); tz <= Math.floorDiv(fixture.originZ() + 80, TILE_BLOCKS); tz++) {
			for (int tx = Math.floorDiv(fixture.originX() - 90, TILE_BLOCKS); tx <= Math.floorDiv(fixture.originX() + 90, TILE_BLOCKS); tx++) {
				assertNull(uncached.cache.provideIfPresent(tx, tz), "the rule loaded tile " + tx + "," + tz);
			}
		}
	}

	// Every start on a grid over the fixture: the verdict is the same through cached tiles and through the uncached path, it is the
	// legacy verdict where the overlay does not own the start, and on owned starts it refuses exactly those whose 5 x 5 clearance
	// grid meets a channel or lake.
	@Test
	void theVerdictFollowsTheClearanceGridOnEveryPath() {
		GeneratorContext uncached = context(fixture);
		GeneratorContext cached = context(fixture);
		GeneratorContext legacy = context(null);
		int ox = fixture.originX(), oz = fixture.originZ();
		for (int tz = Math.floorDiv(oz - 60, TILE_BLOCKS); tz <= Math.floorDiv(oz + 90, TILE_BLOCKS); tz++) {
			for (int tx = Math.floorDiv(ox - 150, TILE_BLOCKS); tx <= Math.floorDiv(ox + 150, TILE_BLOCKS); tx++) {
				cached.cache.provide(tx, tz);
			}
		}
		int[] counts = new int[4];
		for (int dz = -50; dz <= 80; dz += 3) {
			for (int dx = -140; dx <= 140; dx += 3) {
				int x = ox + dx, z = oz + dz;
				boolean verdict = rule.test(uncached, x, z);
				String where = " at " + x + "," + z;
				assertEquals(verdict, rule.test(cached, x, z), "cached and uncached paths disagree" + where);
				if (!fixture.owns(x, z)) {
					assertEquals(rule.test(legacy, x, z), verdict, "a start the overlay does not own lost its legacy verdict" + where);
					counts[3]++;
					continue;
				}
				boolean nearWater = false;
				for (int sz = -FluvialStructureClearance.RADIUS; sz <= FluvialStructureClearance.RADIUS; sz += FluvialStructureClearance.STEP) {
					for (int sx = -FluvialStructureClearance.RADIUS; sx <= FluvialStructureClearance.RADIUS; sx += FluvialStructureClearance.STEP) {
						nearWater |= fixture.owns(x + sx, z + sz) && FluvialLandform.holdsWater(fixture.landform(dx + sx, dz + sz));
					}
				}
				assertEquals(!nearWater, verdict, "owned start, water within the clearance grid: " + nearWater + where);
				counts[verdict ? 0 : FluvialLandform.holdsWater(fixture.landform(dx, dz)) ? 1 : 2]++;
			}
		}
		System.out.printf("[structures] owned starts accepted %d, refused on water %d, refused near water %d; starts outside the overlay %d%n",
			counts[0], counts[1], counts[2], counts[3]);
		for (int count : counts) {
			assertTrue(count > 0);
		}
	}
}
