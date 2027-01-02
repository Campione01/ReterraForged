package raccoonman.reterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.CellLookup;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels;
import raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainType;

class AtlasReliefTest {
	private static final Levels LEVELS = new Levels(256, 63);
	private static final int INK = 0xFF646464;
	private static final int SIZE = 7, CENTER = 3 * SIZE + 3;

	@BeforeAll
	static void bootstrap() {
		TestContexts.bootstrapMinecraft();
	}

	@Test
	void twoScalesContributeIndependentlyInWorldAxes() {
		float elevation = 48.0F / (LEVELS.worldHeight - LEVELS.waterY);
		int fine = render((x, z) -> land(x == 4 ? 52 : x == 2 ? 44 : 48), false)[CENTER];
		int broad = render((x, z) -> land(z == 6 ? 60 : z == 0 ? 36 : 48), false)[CENTER];
		float dx = 4.0F * LEVELS.unit * 0.55F * 140.0F / 2.0F;
		float dz = 4.0F * LEVELS.unit * 0.45F * 50.0F / 2.0F;
		assertEquals(AtlasRelief.land(INK, elevation, direction(dx), 0, false), fine);
		assertEquals(AtlasRelief.land(INK, elevation, direction(dz), 0, false), broad);
		assertTrue((fine & 255) > (broad & 255) && (broad & 255) > (AtlasRelief.land(INK, elevation, 0, 0, false) & 255));
		int solid = render((x, z) -> land(x == 4 ? 52 : x == 2 ? 44 : 48), true)[CENTER];
		assertEquals(AtlasRelief.land(INK, elevation, direction(dx), 0, true), solid);
		assertTrue((solid & 255) < (fine & 255));
	}

	private static float direction(float rise) {
		return 0.707F * rise / (float) Math.sqrt(rise * rise + 1.8F);
	}

	@Test
	void warmLightCoolShadowAndRockUseNativeImageByteOrder() {
		assertEquals(0xFF727576, AtlasRelief.land(INK, 0, 1, 0, false));
		assertEquals(0xFF4D4A49, AtlasRelief.land(INK, 0, -1, 0, false));
		assertEquals(0xFF66696A, AtlasRelief.land(INK, 0, 1, 0, true));
		assertEquals(0xAB5F768C, AtlasRelief.side(0xAB6496C8));
		int summit = AtlasRelief.land(0xFFFFFFFF, 1, 1, 0, false);
		for (int shift = 0; shift < 24; shift += 8) {
			int channel = summit >>> shift & 255;
			assertTrue(channel > 226 && channel < 255);
		}
	}

	@Test
	void contoursFadeOnCliffsAndDoNotFillLevelPlateaus() {
		assertEquals(1, AtlasRelief.contour(32, 1, 0.30F), 0.0001F);
		assertEquals(0.5F, AtlasRelief.contour(64, 1, 0.575F), 0.0001F);
		assertEquals(0, AtlasRelief.contour(64, 1, 0.85F));
		assertEquals(0, AtlasRelief.contour(32, 0, 0));
		assertEquals(0, AtlasRelief.contour(48, 1, 0));
		assertEquals(0xFF606060, AtlasRelief.land(INK, 0, 0, 0, false));
		assertEquals(0xFF6A6A6A, AtlasRelief.land(INK, 1, 0, 0, false));
		assertEquals(0xFF5D5D5D, AtlasRelief.land(INK, 0, 0, 1, false));
	}

	@Test
	void shelfBreaksInterpolateAndClimatePreservesDepthBrightness() {
		assertEquals(AtlasPalette.SHALLOWS.abgr, AtlasRelief.depthInk(0));
		assertEquals(AtlasPalette.SHELF.abgr, AtlasRelief.depthInk(0.20F));
		assertEquals(AtlasPalette.MID_SEA.abgr, AtlasRelief.depthInk(0.55F));
		assertEquals(AtlasPalette.DEEP_SEA.abgr, AtlasRelief.depthInk(1));
		assertEquals(AtlasPalette.SHELF.tint(AtlasPalette.SHALLOWS.abgr, 0.5F), AtlasRelief.depthInk(0.10F));
		for (float d : new float[] { 0, 0.20F, 0.25F, 0.55F, 0.70F, 1 }) {
			int polar = AtlasRelief.sea(d, -1), tropical = AtlasRelief.sea(d, 1);
			assertNotEquals(polar, tropical);
			assertEquals(luminance(AtlasRelief.depthInk(d)), luminance(polar), 0.51);
			assertEquals(luminance(AtlasRelief.depthInk(d)), luminance(tropical), 0.51);
		}
		for (int level : new int[] { 25, 55 }) {
			int contour = render((x, z) -> sea(-level + x - z), false)[CENTER];
			int basin = AtlasRelief.sea(level / 100.0F, 0);
			for (int shift = 0; shift < 24; shift += 8) assertEquals(Math.round((basin >>> shift & 255) * 0.97F), contour >>> shift & 255);
		}
	}

	private static double luminance(int abgr) {
		return 0.2126 * (abgr & 255) + 0.7152 * (abgr >>> 8 & 255) + 0.0722 * (abgr >>> 16 & 255);
	}

	@Test
	void aSingleReefHasFourSurfNeighborsAndNoDiagonalHalo() {
		int[] reef = render((x, z) -> x == 3 && z == 3 ? land(0) : sea(0), false);
		int sea = render((x, z) -> sea(0), false)[CENTER];
		assertEquals(AtlasPalette.COAST.tint(0xFF606060, 0.30F), reef[CENTER]);
		for (int offset : new int[] { -1, 1, -SIZE, SIZE }) assertEquals(AtlasPalette.SURF.tint(sea, 0.12F), reef[CENTER + offset]);
		assertEquals(sea, reef[CENTER + SIZE + 1]);
		int[] edge = render((x, z) -> x == 0 ? sea(0) : land(0), false);
		assertEquals(0xFF606060, edge[SIZE - 1], "opposite map edges are not neighbors");
	}

	@Test
	void lakesHaveOneShoreCellAndColdWaterKeepsItsOwnInk() {
		for (boolean cold : new boolean[] { false, true }) {
			int[] lake = render((x, z) -> {
				Cell cell = land(24);
				if (x > 0 && x < 6 && z > 0 && z < 6) cell.fluvialLandform = FluvialLandform.LAKE;
				cell.temperature = cold ? -0.8F : 0.4F;
				return cell;
			}, false);
			int middle = cold ? AtlasPalette.FROZEN_LAKE.abgr : AtlasPalette.LAKE.abgr;
			int rim = cold ? AtlasPalette.FROZEN_LAKE_EDGE.abgr : AtlasPalette.LAKE_EDGE.abgr;
			assertEquals(middle, lake[CENTER]);
			assertEquals(middle, lake[CENTER - 1]);
			assertEquals(rim, lake[CENTER - 2]);
		}
		Cell cell = land(12);
		cell.fluvialLandform = FluvialLandform.CREEK;
		assertTrue(AtlasRelief.water(cell, 12));
		assertEquals(AtlasPalette.RIVER.abgr, AtlasRelief.ground(cell, 12, INK));
		cell.temperature = -0.30F;
		int mix = AtlasRelief.ground(cell, 12, INK);
		assertTrue((mix & 255) > (AtlasPalette.RIVER.abgr & 255) && (mix & 255) < (AtlasPalette.FROZEN_RIVER.abgr & 255));
		cell.temperature = -0.80F;
		assertEquals(AtlasPalette.FROZEN_RIVER.abgr, AtlasRelief.ground(cell, 12, INK));
		assertEquals(AtlasPalette.FROZEN_RIVER.tint(INK, 0.25F), AtlasRelief.river(INK, cell.temperature, 0.25F));
		cell.terrain = TerrainType.SHALLOW_OCEAN;
		cell.fluvialLandform = FluvialLandform.DELTA;
		cell.fluvialWetland = true;
		assertFalse(AtlasRelief.water(cell, 12));
		assertEquals(AtlasPalette.WETLAND.tint(INK, 0.22F), AtlasRelief.ground(cell, 12, INK));
	}

	private static int[] render(CellLookup cells, boolean solid) {
		var relief = new AtlasRelief(SIZE, LEVELS, 4, solid, 100);
		int[] pixels = new int[SIZE * SIZE];
		for (int z = 0; z < SIZE; z++) {
			for (int x = 0; x < SIZE; x++) {
				int at = z * SIZE + x;
				pixels[at] = relief.sample(at, cells.lookup(x, z), INK);
			}
		}
		relief.light(pixels, () -> true);
		return pixels;
	}

	private static Cell sea(int height) {
		Cell cell = land(height);
		cell.terrain = TerrainType.SHALLOW_OCEAN;
		return cell;
	}

	private static Cell land(int height) {
		Cell cell = new Cell();
		cell.height = LEVELS.water + LEVELS.scale(height);
		cell.terrain = TerrainType.HILLS;
		return cell;
	}
}
