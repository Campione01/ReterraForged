package raccoonman.reterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;

import org.junit.jupiter.api.Test;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels;
import raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainType;

/** The elevation modes of the preview and the names the render mode cycles show. */
class RenderModeTest {

	@Test
	void elevationModesFollowTheHeight() {
		Levels levels = new Levels(256, 63);
		Cell low = cell(levels.scale(80));
		Cell high = cell(levels.scale(180));
		assertNotEquals(RenderMode.HYPSOMETRIC.getColor(low, levels), RenderMode.HYPSOMETRIC.getColor(high, levels));
		assertNotEquals(RenderMode.TOPOGRAPHIC.getColor(low, levels), RenderMode.TOPOGRAPHIC.getColor(high, levels));

		Cell water = cell(levels.scale(20));
		assertEquals(RenderMode.HYPSOMETRIC.getColor(water, levels), RenderMode.TOPOGRAPHIC.getColor(water, levels), "both paint water below sea level alike");
		assertEquals(RenderMode.TEMPERATURE.getColor(water, levels), RenderMode.HYPSOMETRIC.getColor(water, levels));
	}

	@Test
	void theTransitionPointsShowEveryWater() {
		Levels levels = new Levels(256, 63);
		Cell river = cell(levels.scale(100)), lake = cell(levels.scale(60));
		river.terrain = TerrainType.RIVER;
		lake.terrain = TerrainType.LAKE;
		assertEquals(RenderMode.TRANSITION_POINTS.getColor(river, levels), RenderMode.TRANSITION_POINTS.getColor(lake, levels));
	}

	@Test
	void everyRenderModeHasAName() throws Exception {
		JsonObject english = lang("en_us");
		JsonObject chinese = lang("zh_cn");
		for (RenderMode mode : RenderMode.values()) {
			String key = RTFTranslationKeys.enumValue(mode);
			assertTrue(english.has(key), "en_us lacks " + key);
			assertTrue(chinese.has(key), "zh_cn lacks " + key);
		}
		assertEquals("reterraforged.enum.renderMode.BIOME_TYPE", RTFTranslationKeys.enumValue(RenderMode.BIOME_TYPE));
		for (String key : new String[] { RTFTranslationKeys.GUI_BUTTON_RENDER_MODE, RTFTranslationKeys.GUI_LABEL_PREVIEW_SPAWN, RTFTranslationKeys.GUI_BUTTON_RENDER_MODE + ".tooltip" }) {
			assertTrue(english.has(key), "en_us lacks " + key);
			assertTrue(chinese.has(key), "zh_cn lacks " + key);
		}
	}

	/** Only a frame of the same view has its biomes, whether it has come or is still being made; every other colour is painted from any frame. */
	@Test
	void aViewOfBiomesNeedsAFrameThatWasMadeForIt() {
		for (RenderMode asked : RenderMode.values()) {
			assertEquals(asked != RenderMode.BIOME_TYPE, RenderMode.BIOME_TYPE.needsFrame(asked), asked.name());
			assertEquals(asked != RenderMode.BIOME_MOD, RenderMode.BIOME_MOD.needsFrame(asked), asked.name());
			assertFalse(RenderMode.TEMPERATURE.needsFrame(asked), asked.name());
		}
	}

	private static Cell cell(float height) {
		Cell cell = new Cell();
		cell.height = height;
		return cell;
	}

	private static JsonObject lang(String name) throws Exception {
		try (InputStream stream = RenderModeTest.class.getResourceAsStream("/assets/reterraforged/lang/" + name + ".json")) {
			assertNotNull(stream, name);
			String text = new String(stream.readAllBytes(), StandardCharsets.UTF_8);
			if (text.startsWith("\uFEFF")) {
				text = text.substring(1);
			}
			return JsonParser.parseString(text).getAsJsonObject();
		}
	}
}
