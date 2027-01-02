package raccoonman.reterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.SpawnType;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldRules;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldSettings;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainType;

/** The two views of the height span the real world; the other views stay as they are. */
class PreviewHeightsTest {
	private static final List<RenderMode> HEIGHT_VIEWS = List.of(RenderMode.HYPSOMETRIC, RenderMode.TOPOGRAPHIC);

	@BeforeAll
	static void bootstrap() {
		TestContexts.bootstrapMinecraft();
	}

	@ParameterizedTest
	@ValueSource(booleans = {false, true})
	void plainHeightKeepsTheTerrainAndHeightColoursOfRulesFour(boolean extended) {
		var old = TestContexts.withRules(TestContexts.preset(), WorldRules.LARGE_LANDMASSES);
		old.world().properties.worldHeight = 320;
		old.terrain().general.regionalMountainVariation = 1.0F;
		old.terrain().general.extendedRelief = extended;
		old.terrain().volcano.weight = 16.0F;
		old.terrain().volcano.verticalScale = 4.0F;
		var plain = old.copy().forNewWorld();
		assertEquals(WorldRules.CURRENT, plain.rulesVersion());
		var before = PreviewHeights.of(old.world().properties);
		var after = PreviewHeights.of(plain.world().properties);
		assertEquals(before.topY(), after.topY());
		var first = context(old);
		// Keep the promoted height. Rules 9 also reshape regional craters and mountain feet
		// even with stratovolcanoes and sub-octave detail switched off.
		var second = context(TestContexts.withRules(plain, WorldRules.STRATOVOLCANOES - 1));
		try {
			var source = first.generator.getHeightmap();
			var target = second.generator.getHeightmap();
			assertEquals(extended, source.ceiling() != null);
			assertEquals(source.ceiling(), target.ceiling());
			Cell a = new Cell(), b = new Cell();
			boolean volcano = false, mountain = false;
			for (int z = -8192; z < 8192; z += 128) {
				for (int x = -8192; x < 8192; x += 128) {
					source.applyTerrain(a.reset(), x, z);
					target.applyTerrain(b.reset(), x, z);
					volcano |= a.terrain.isVolcano();
					mountain |= a.terrain == TerrainType.MOUNTAIN_CHAIN;
					assertEquals(a.terrain.getId(), b.terrain.getId());
					assertEquals(Float.floatToRawIntBits(a.height), Float.floatToRawIntBits(b.height));
					for (RenderMode mode : HEIGHT_VIEWS) {
						assertEquals(before.color(mode, a), after.color(mode, b));
					}
				}
			}
			assertTrue(volcano, "sample a volcano");
			assertTrue(mountain, "sample a mountain chain");
			for (RenderMode mode : HEIGHT_VIEWS) {
				assertEquals(PreviewHeights.CUT_OFF, color(after, mode, 321));
				assertEquals(color(before, mode, 320), color(after, mode, 320));
			}
		} finally {
			second.close();
			first.close();
		}
	}

	private static GeneratorContext context(Preset preset) {
		return GeneratorContext.makeUncached(preset, TestContexts.noise(preset), 42,
			TestContexts.TILE_SIZE, 1, TestContexts.BATCH_COUNT, null);
	}

	@Test
	void landAndSeaHaveTheirOwnColoursUpToTheTopAndDownToTheFloor() {
		var tall = heights(1024, 1024, 63);
		for (RenderMode view : HEIGHT_VIEWS) {
			int[] ground = { 66, 162, 258, 354, 610, 866, 1018 };
			for (int i = 1; i < ground.length; i++) {
				assertNotEquals(color(tall, view, ground[i - 1]), color(tall, view, ground[i]), view + " at Y " + ground[i]);
			}
			int[] sea = { 61, 0, -64, -256, -600, -1000 };
			for (int i = 1; i < sea.length; i++) {
				assertNotEquals(color(tall, view, sea[i - 1]), color(tall, view, sea[i]), view + " at Y " + sea[i]);
			}
		}
	}

	@Test
	void theContourLinesAreOneSampleWideAndEquallyFarApartAtEveryScale() {
		var world = heights(1024, 64, 63);
		for (int scale : new int[] { 1, 4, 16 }) {
			int lines = 0, before = -1;
			for (int i = 0; i < 50; i++) {
				// Ground that rises by half a block for each block.
				int y = 63 + i * scale / 2, next = 63 + (i + 1) * scale / 2;
				boolean line = world.color(RenderMode.TOPOGRAPHIC, cell(world, y), cell(world, next), cell(world, y), scale) == RenderMode.CONTOUR;
				if (!line) continue;
				assertTrue(before < 0 || i - before > 1, "a line is one sample wide");
				before = i;
				lines++;
			}
			assertEquals(3, lines, "50 samples uphill at scale " + scale);
			assertNotEquals(RenderMode.CONTOUR, world.color(RenderMode.TOPOGRAPHIC, cell(world, 71), cell(world, 71), cell(world, 71), scale), "flat ground at the height of a line");
			assertNotEquals(RenderMode.CONTOUR, world.color(RenderMode.TOPOGRAPHIC, cell(world, 64), cell(world, 40), cell(world, 64), scale), "a shore");
		}
		assertEquals(color(world, RenderMode.HYPSOMETRIC, 100), world.color(RenderMode.HYPSOMETRIC, cell(world, 100), cell(world, 300), cell(world, 100), 1));
	}

	@Test
	void theSeaBeginsWithTheColourOfWater() {
		assertEquals(RenderMode.waterColor(), RenderMode.seaColor(0.0F));
	}

	@Test
	void landAboveTheTopOfTheWorldIsPinkInTheHeightViewsOnly() {
		var world = heights(320, 64, 63);
		for (RenderMode view : RenderMode.values()) {
			boolean heightView = HEIGHT_VIEWS.contains(view);
			assertFalse(world.cutsOff(view, cell(world, 320)), view + " at the top");
			assertNotEquals(PreviewHeights.CUT_OFF, color(world, view, 320), view.name());
			assertEquals(heightView, world.cutsOff(view, cell(world, 321)), view + " above it");
			assertEquals(heightView, color(world, view, 321) == PreviewHeights.CUT_OFF, view.name());
		}
	}

	@Test
	void theCutoffMovesButHeightsBelowItKeepTheirColours() {
		var properties = new WorldSettings.Properties(SpawnType.WORLD_ORIGIN, 1024, 80, 63, -45);
		var lower = PreviewHeights.of(properties);
		properties.airSections = 12;
		var raised = PreviewHeights.of(properties);
		for (var mode : HEIGHT_VIEWS) {
			for (int y : new int[] {-50, 62, 150, 700, 1023}) assertEquals(color(lower, mode, y), color(raised, mode, y));
			assertEquals(PreviewHeights.CUT_OFF, color(lower, mode, 1171));
			assertNotEquals(PreviewHeights.CUT_OFF, color(raised, mode, 1171));
			assertEquals(PreviewHeights.CUT_OFF, color(raised, mode, 1217));
		}
	}

	@Test
	void everyOtherViewKeepsItsColours() {
		var world = heights(1024, 512, 63);
		for (RenderMode view : RenderMode.values()) {
			if (HEIGHT_VIEWS.contains(view)) continue;
			for (int y : new int[] { -300, 20, 80, 200, 700, 1100 }) {
				Cell cell = cell(world, y);
				assertEquals(view.getColor(cell, world.levels()), world.color(view, cell), view + " at Y " + y);
			}
		}
	}

	@Test
	void aWorldWithoutLandOrWithoutSeaHasColours() {
		for (RenderMode view : HEIGHT_VIEWS) {
			assertTrue(color(heights(128, 0, 128), view, 128) != 0, "the sea reaches the top");
			assertTrue(color(heights(128, 0, 0), view, -1) != 0, "the sea lies on the floor");
		}
	}

	private static PreviewHeights heights(int worldHeight, int worldDepth, int seaLevel) {
		return PreviewHeights.of(new WorldSettings.Properties(SpawnType.WORLD_ORIGIN, worldHeight, worldDepth, seaLevel, 0));
	}

	private static int color(PreviewHeights heights, RenderMode view, int y) {
		return heights.color(view, cell(heights, y));
	}

	private static Cell cell(PreviewHeights heights, int y) {
		Cell cell = new Cell();
		cell.terrain = TerrainType.HILLS;
		cell.height = heights.levels().scale(y);
		return cell;
	}
}
