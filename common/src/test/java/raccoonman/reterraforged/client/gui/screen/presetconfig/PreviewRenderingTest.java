package raccoonman.reterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.*;

import java.util.EnumMap;

import org.junit.jupiter.api.Test;

import net.minecraft.network.chat.Component;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.data.worldgen.preset.settings.SpawnType;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldSettings;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainType;

class PreviewRenderingTest {
	@org.junit.jupiter.api.BeforeAll
	static void bootstrap() {
		raccoonman.reterraforged.world.worldgen.TestContexts.bootstrapMinecraft();
	}
	private static PreviewLevels levels(int height, int depth, int sea) {
		return new PreviewLevels(new WorldSettings.Properties(SpawnType.WORLD_ORIGIN, height, depth, sea, 0));
	}

	@Test
	void elevationAndDepthUseRealBoundsInsteadOfTheTerrainScaler() {
		PreviewLevels levels = levels(1024, 1024, 512);
		assertEquals(0F, levels.elevation(levels.scale(512)));
		assertEquals(0.75F, levels.elevation(levels.scale(768)));
		assertEquals(1F, levels.elevation(levels.scale(1024)));
		assertEquals(0.5F, levels.depth(levels.scale(-256)));
		assertEquals(1F, levels.depth(levels.scale(-1024)));
		for (RenderMode mode : new RenderMode[] { RenderMode.HYPSOMETRIC, RenderMode.TOPOGRAPHIC }) {
			assertNotEquals(color(mode, levels, 650), color(mode, levels, 800));
			assertNotEquals(color(mode, levels, -256), color(mode, levels, -900));
			assertNotEquals(color(mode, levels, 400), color(mode, levels, 600));
		}
		PreviewLevels shallow = levels(128, 0, 64);
		assertEquals(0.75F, shallow.elevation(shallow.scale(96)));
		assertTrue(Float.isFinite(levels(128, 0, 128).elevation(1F)));
		assertTrue(Float.isFinite(levels(128, 0, 0).depth(0F)));
	}

	private static int color(RenderMode mode, PreviewLevels levels, int y) {
		Cell cell = new Cell();
		cell.height = levels.scale(y);
		return PresetEditorPage.pixelColor(mode, cell, levels, null, null, 0, 0, 1);
	}

	@Test
	void bothPanesMarkOnlyOverHeightSamplesAndClampTheirGeometry() {
		var levels = levels(1024, 1024, 64);
		var marks = new RealisticMarks(1, new boolean[] {true}, new boolean[] {false});
		Cell cell = new Cell();
		cell.height = levels.scale(1024);
		assertFalse(levels.clipped(cell));
		assertNotEquals(0xFFFF00FF, color(RenderMode.HYPSOMETRIC, levels, 1024));
		int ceilingLift = levels.lift(cell, false, 20F);
		assertEquals(80, ceilingLift);
		cell.height = levels.scale(1025);
		for (RenderMode mode : RenderMode.values()) {
			assertEquals(0xFFFF00FF, PresetEditorPage.pixelColor(mode, cell, levels, null, marks, 0, 0, 1));
		}
		cell.height = levels.scale(1800);
		assertEquals(ceilingLift, levels.lift(cell, true, 20F));
		assertEquals(1800, levels.scale(cell.height), "display clamping must not mutate the source");
		cell.height = levels.scale(-1500);
		assertEquals(-80, levels.lift(cell, false, 20F));
	}

	@Test
	void hoverDetailsReadTheFieldUsedByEveryLocalLayer() {
		PreviewLevels levels = levels(1024, 1024, 64);
		Cell cell = new Cell();
		cell.terrain = TerrainType.HILLS;
		cell.height = levels.scale(-512);
		cell.regionTemperature = 0.125F;
		cell.regionMoisture = 0.375F;
		cell.biomeRegionId = 0.625F;
		cell.macroBiomeId = 0.875F;
		var expected = new EnumMap<RenderMode, String>(RenderMode.class);
		expected.put(RenderMode.BIOME_TYPE, "grassland");
		expected.put(RenderMode.GAME_BIOME, "minecraft:forest");
		expected.put(RenderMode.TRANSITION_POINTS, "LOWLAND");
		expected.put(RenderMode.TEMPERATURE, "0.1250");
		expected.put(RenderMode.MOISTURE, "0.3750");
		expected.put(RenderMode.BIOME, "0.6250");
		expected.put(RenderMode.MACRO_NOISE, "0.8750");
		expected.put(RenderMode.HYPSOMETRIC, "Y=-512");
		expected.put(RenderMode.TOPOGRAPHIC, "Y=-512");
		expected.put(RenderMode.TERRAIN_REGION, "hills");
		for (RenderMode mode : RenderMode.values()) {
			var detail = PreviewDetails.forCell(mode, cell, levels, "minecraft:forest");
			assertEquals(Component.translatable(RTFTranslationKeys.enumValue(mode)), detail.label());
			assertEquals(expected.get(mode), detail.value(), mode.name());
		}
		assertEquals("grassland", PreviewDetails.forCell(RenderMode.GAME_BIOME, cell, levels, null).value());
	}

	@Test
	void wideAndTallProjectionsUseBothAxesAndRemainPickable() {
		var wide = PreviewScale.projection(2048, 512, 256);
		var tall = PreviewScale.projection(512, 1024, 256);
		assertEquals(4, wide.halfWidth());
		assertEquals(4, tall.halfWidth());
		assertEquals(2, tall.halfHeight());
		assertEquals(1, PreviewScale.projection(176, 176, 256).halfWidth());
		assertEquals(PreviewScale.worldSpan(57), 128 * PreviewScale.isometricSampleScale(57, 512, 1024), 0.01F);
		for (var projection : new FitIslandView.Projection[] {wide, tall}) {
			var raster = new PreviewPicking(projection.width(), projection.height());
			var column = PreviewPicking.column(projection, 6, 3, 10);
			raster.paint(column, 99);
			assertEquals(99, raster.cellAt(projection.width() / 2 + 12, projection.height() / 2 + 8));
		}
	}
}
