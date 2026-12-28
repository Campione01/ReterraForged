package raccoonman.reterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.lwjgl.glfw.GLFW;

import com.mojang.serialization.JsonOps;

import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.client.gui.widget.Slider;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldHeight;
import raccoonman.reterraforged.world.worldgen.TestContexts;

/** The slider of the World tab moves the mountains, and ends where their summits still fit into the game. */
class WorldHeightSliderTest {
	@BeforeAll
	static void bootstrap() {
		TestContexts.bootstrapMinecraft();
	}

	@Test
	void theSliderMovesTheMountainsAndEndsWhereTheirSummitsFit() {
		Preset preset = tall();
		var properties = preset.world().properties;
		var group = new WorldGroup(new EditorStandIn(preset));
		Slider slider = slider(group);
		int end = WorldHeight.largest(properties);
		assertTrue(end > 1024 && end < WorldHeight.MAX, "the end is " + end);
		assertEquals(end, slider.getMax());
		assertEquals(1024, slider.scaleValue(slider.getValue()));

		drag(slider, 1.0D);
		assertEquals(end, properties.worldHeight);
		assertEquals(end / 1024.0F, WorldHeight.factor(properties));
		assertEquals(WorldHeight.MAX, WorldHeight.get(properties));
		drag(slider, slider.getSliderValue(1024));
		assertEquals(1024, properties.worldHeight);
		assertEquals(1.0F, WorldHeight.factor(properties), "back where the preset began");
		drag(slider, 0.0D);
		assertEquals(WorldHeight.MIN, properties.worldHeight);
	}

	@Test
	void theEndFollowsTheMountainsOfAnotherTab() {
		Preset preset = tall();
		var group = new WorldGroup(new EditorStandIn(preset));
		double before = slider(group).getMax();
		preset.terrain().mountains.verticalScale *= 0.8F;
		assertTrue(slider(group).getMax() > before, "lower mountains leave more of the slider");
		preset.terrain().mountains.verticalScale *= 10.0F;
		Slider slider = slider(group);
		assertEquals(1024, slider.getMax(), "a preset that stands higher keeps its place");
		drag(slider, 1.0D);
		assertEquals(1024, preset.world().properties.worldHeight);
	}

	@Test
	void theArrowKeysGoOneStepAndTheEndFollowsTheSea() {
		Preset preset = tall();
		var properties = preset.world().properties;
		properties.seaLevel = 63;
		var rows = EditorStandIn.rows(new WorldGroup(new EditorStandIn(preset)));
		Slider height = (Slider) EditorStandIn.row(rows, RTFTranslationKeys.GUI_SLIDER_WORLD_HEIGHT);
		Slider depth = (Slider) EditorStandIn.row(rows, RTFTranslationKeys.GUI_SLIDER_WORLD_DEPTH);
		for (Slider slider : new Slider[] {height, depth}) {
			slider.setWidth(400);
			slider.keyPressed(GLFW.GLFW_KEY_ENTER, 0, 0);
		}
		for (int i = 1; i <= 3; i++) {
			height.keyPressed(GLFW.GLFW_KEY_RIGHT, 0, 0);
			assertEquals(1024 + 16 * i, properties.worldHeight);
			depth.keyPressed(GLFW.GLFW_KEY_RIGHT, 0, 0);
			assertEquals(80 + 16 * i, properties.worldDepth);
		}
		for (int i = 0; i < 4; i++) height.keyPressed(GLFW.GLFW_KEY_LEFT, 0, 0);
		assertEquals(1008, properties.worldHeight);

		double before = height.getMax();
		drag((Slider) EditorStandIn.row(rows, RTFTranslationKeys.GUI_SLIDER_SEA_LEVEL), 0.0D);
		assertTrue(height.getMax() > before, "a lower sea leaves more room for the mountains");
		assertEquals(1008, height.scaleValue(height.getValue()));
	}

	@Test
	void aPresetNoWorldCanBeMadeOfStaysReadableAndCanBePutRight() {
		Preset preset = tall();
		var properties = preset.world().properties;
		properties.worldHeight = 1000;
		WorldHeight.refresh(properties);
		assertEquals(0, properties.airSections);
		Slider slider = slider(new WorldGroup(new EditorStandIn(preset)));
		drag(slider, slider.getSliderValue(1100));
		assertEquals(1088, properties.worldHeight);
		assertEquals(1000, WorldHeight.reference(properties));
		var read = Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, Preset.DIRECT_CODEC.encodeStart(JsonOps.INSTANCE, preset).getOrThrow()).getOrThrow();
		assertEquals(1.088F, WorldHeight.factor(read.world().properties));

		properties.worldDepth = 50;
		drag(slider, 0.5D);
		assertEquals(1088, properties.worldHeight, "nothing fits this depth");
	}

	/** Mountains like those of a world of 1,024 blocks that reach its top. */
	private static Preset tall() {
		Preset preset = TestContexts.preset().forNewWorld();
		var properties = preset.world().properties;
		properties.worldHeight = 1024;
		properties.worldDepth = 80;
		preset.terrain().general.legacyMountainScaling = true;
		preset.terrain().general.globalVerticalScale = 1.0F;
		preset.terrain().general.regionalMountainVariation = 0.0F;
		preset.terrain().mountains.baseScale = 2.0F;
		preset.terrain().mountains.verticalScale = 6.469F;
		return preset;
	}

	private static Slider slider(WorldGroup group) {
		return (Slider) EditorStandIn.row(EditorStandIn.rows(group), RTFTranslationKeys.GUI_SLIDER_WORLD_HEIGHT);
	}

	private static void drag(Slider slider, double value) {
		slider.setValue(value);
		slider.applyValue();
	}
}
