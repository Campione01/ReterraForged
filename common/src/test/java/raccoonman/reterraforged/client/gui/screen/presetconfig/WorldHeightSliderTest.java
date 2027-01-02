package raccoonman.reterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.function.DoubleSupplier;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.lwjgl.glfw.GLFW;

import com.mojang.serialization.JsonOps;

import net.minecraft.client.gui.components.AbstractWidget;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.client.gui.widget.Slider;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.ShoreProfileMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldHeight;
import raccoonman.reterraforged.world.worldgen.TestContexts;

/** The World tab sets the first unavailable block. Its two sliders use whole sections. */
class WorldHeightSliderTest {
	@BeforeAll
	static void bootstrap() {
		TestContexts.bootstrapMinecraft();
	}

	@Test
	void theSliderMovesOnlyTheTopOfTheWorld() {
		Preset preset = tall();
		var properties = preset.world().properties;
		var group = new WorldGroup(new EditorStandIn(preset));
		Slider slider = slider(group);
		assertEquals(16, slider.getMin());
		assertEquals(2032, slider.getMax());
		assertEquals(1024, slider.scaleValue(slider.getValue()));

		drag(slider, 1.0D);
		assertEquals(2032, properties.worldHeight);
		assertEquals(1.0F, WorldHeight.factor(properties));
		assertEquals(0, properties.heightReference);
		assertEquals(0, properties.airSections);
		assertEquals(WorldHeight.MAX, WorldHeight.get(properties));
		drag(slider, slider.getSliderValue(1024));
		assertEquals(1024, properties.worldHeight);
		assertEquals(1.0F, WorldHeight.factor(properties), "back where the preset began");
		drag(slider, 0.0D);
		assertEquals(WorldHeight.MIN, properties.worldHeight);
	}

	@Test
	void theEndIsIndependentOfTheMountainsOfAnotherTab() {
		Preset preset = tall();
		var group = new WorldGroup(new EditorStandIn(preset));
		double before = slider(group).getMax();
		preset.terrain().mountains.verticalScale *= 0.8F;
		assertEquals(before, slider(group).getMax());
		preset.terrain().mountains.verticalScale *= 10.0F;
		Slider slider = slider(group);
		assertEquals(WorldHeight.MAX, slider.getMax());
		drag(slider, 1.0D);
		assertEquals(WorldHeight.MAX, preset.world().properties.worldHeight);
	}

	@Test
	void theArrowKeysGoOneStepAndTheEndIgnoresSeaLevel() {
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
		assertEquals(before, height.getMax());
		assertEquals(1008, height.scaleValue(height.getValue()));
	}

	@Test
	void bothSlidersStopAtTheLastWholeSection() {
		var preset = tall();
		var world = preset.world().properties;
		var rows = EditorStandIn.rows(new WorldGroup(new EditorStandIn(preset)));
		var height = (Slider) EditorStandIn.row(rows, RTFTranslationKeys.GUI_SLIDER_WORLD_HEIGHT);
		var depth = (Slider) EditorStandIn.row(rows, RTFTranslationKeys.GUI_SLIDER_WORLD_DEPTH);
		assertEquals(0, depth.getMin());
		assertEquals(1024, depth.getMax());
		for (Slider first : new Slider[]{height, depth}) {
			drag(first, 1);
			drag(first == height ? depth : height, 1);
			assertEquals(2032, world.worldHeight);
			assertEquals(1024, world.worldDepth);
			assertEquals(3056, WorldHeight.span(world));
			drag(height, 0);
			drag(depth, 0);
			assertEquals(WorldHeight.MIN, WorldHeight.span(world));
		}
	}

	@Test
	void aLoadedDepthBeyondTheUsualEndGoesOneStepAndComesBack() {
		var preset = tall();
		var world = preset.world().properties;
		world.worldHeight = 2032;
		world.worldDepth = 2032;
		assertTrue(WorldHeight.valid(world.worldHeight, world.worldDepth));
		var rows = EditorStandIn.rows(new WorldGroup(new EditorStandIn(preset)));
		var depth = (Slider) EditorStandIn.row(rows, RTFTranslationKeys.GUI_SLIDER_WORLD_DEPTH);
		var ocean = (Slider) EditorStandIn.row(rows, RTFTranslationKeys.GUI_SLIDER_OCEAN_DEPTH);
		assertEquals(2032, depth.scaleValue(depth.getValue()));
		assertEquals(2032, world.worldDepth);
		depth.setWidth(400);
		depth.keyPressed(GLFW.GLFW_KEY_ENTER, 0, 0);
		depth.keyPressed(GLFW.GLFW_KEY_LEFT, 0, 0);
		assertEquals(2016, world.worldDepth);
		assertEquals(world.maximumOceanDepth(), ocean.getMax());
		depth.keyPressed(GLFW.GLFW_KEY_RIGHT, 0, 0);
		assertEquals(2032, world.worldDepth);
		depth.keyPressed(GLFW.GLFW_KEY_RIGHT, 0, 0);
		assertEquals(2032, world.worldDepth, "and no further");
	}

	@Test
	void aFloorAboveZeroLeavesTheLeastHeightUnderATopThatHasComeDown() {
		var preset = tall();
		var world = preset.world().properties;
		world.worldHeight = 512;
		world.worldDepth = -128;
		assertTrue(WorldHeight.valid(world.worldHeight, world.worldDepth));
		var rows = EditorStandIn.rows(new WorldGroup(new EditorStandIn(preset)));
		var height = (Slider) EditorStandIn.row(rows, RTFTranslationKeys.GUI_SLIDER_WORLD_HEIGHT);
		var depth = (Slider) EditorStandIn.row(rows, RTFTranslationKeys.GUI_SLIDER_WORLD_DEPTH);
		drag(depth, depth.getSliderValue(64));
		drag(height, height.getSliderValue(128));
		assertEquals(64, world.worldDepth);
		assertEquals(128, world.worldHeight);
		drag(depth, 0.0D);
		assertEquals(-112, world.worldDepth);
		assertEquals(-112, depth.scaleValue(depth.getValue()), "the slider stands at the depth it has set");
		assertTrue(WorldHeight.valid(world.worldHeight, world.worldDepth));
	}

	@Test
	void aDepthNoWorldCanHaveKeepsTheUsualEnd() {
		var preset = tall();
		preset.world().properties.worldDepth = WorldGroup.GREATEST_DEPTH + WorldHeight.STEP;
		var rows = EditorStandIn.rows(new WorldGroup(new EditorStandIn(preset)));
		assertEquals(1024, ((Slider) EditorStandIn.row(rows, RTFTranslationKeys.GUI_SLIDER_WORLD_DEPTH)).getMax());
	}

	@Test
	void everyOtherLoadedValueBeyondTheUsualEndsIsShownAndMovesByOneKeyOnly() {
		var preset = tall();
		var properties = preset.world().properties;
		var continent = preset.world().continent;
		properties.shoreProfile = ShoreProfileMode.LEGACY_DEPTH;
		properties.seaLevel = 300;
		properties.shoreDepth = 48;
		continent.continentScale = 20_000;
		continent.continentJitter = 0.25F;
		continent.continentSizeVariance = 0.9F;
		continent.continentNoiseOctaves = 8;
		continent.continentNoiseGain = 0.75F;
		continent.continentNoiseLacunarity = 12.0F;
		var rows = EditorStandIn.rows(new WorldGroup(new EditorStandIn(preset)));
		beyond(rows, RTFTranslationKeys.GUI_SLIDER_SEA_LEVEL, () -> properties.seaLevel);
		beyond(rows, RTFTranslationKeys.GUI_SLIDER_SHORE_DEPTH, () -> properties.shoreDepth);
		beyond(rows, RTFTranslationKeys.GUI_SLIDER_CONTINENT_SCALE, () -> continent.continentScale);
		beyond(rows, RTFTranslationKeys.GUI_SLIDER_CONTINENT_JITTER, () -> continent.continentJitter);
		beyond(rows, RTFTranslationKeys.GUI_SLIDER_CONTINENT_SIZE_VARIANCE, () -> continent.continentSizeVariance);
		beyond(rows, RTFTranslationKeys.GUI_SLIDER_CONTINENT_NOISE_OCTAVES, () -> continent.continentNoiseOctaves);
		beyond(rows, RTFTranslationKeys.GUI_SLIDER_CONTINENT_NOISE_GAIN, () -> continent.continentNoiseGain);
		beyond(rows, RTFTranslationKeys.GUI_SLIDER_CONTINENT_NOISE_LACUNARITY, () -> continent.continentNoiseLacunarity);
	}

	private static void beyond(List<AbstractWidget> rows, String name, DoubleSupplier setting) {
		double loaded = setting.getAsDouble();
		var slider = (Slider) EditorStandIn.row(rows, name);
		assertEquals(loaded, slider.scaleValue(slider.getValue()), 1.0E-6D, name);
		assertTrue(loaded == slider.getMin() || loaded == slider.getMax(), name);
		slider.setWidth(400);
		slider.keyPressed(GLFW.GLFW_KEY_ENTER, 0, 0);
		slider.keyPressed(loaded == slider.getMax() ? GLFW.GLFW_KEY_LEFT : GLFW.GLFW_KEY_RIGHT, 0, 0);
		assertNotEquals(loaded, setting.getAsDouble(), name);
		// A key moves a slider without steps by one pixel, and a whole number goes down to the next one.
		double pixel = (slider.getMax() - slider.getMin()) / (slider.getWidth() - 8);
		assertEquals(loaded, setting.getAsDouble(), pixel + 1.0D, name);
	}

	@Test
	void aPresetNoWorldCanBeMadeOfStaysReadableAndCanBePutRight() {
		Preset preset = tall();
		var properties = preset.world().properties;
		properties.worldHeight = 1000;
		assertEquals(0, properties.airSections);
		Slider slider = slider(new WorldGroup(new EditorStandIn(preset)));
		drag(slider, slider.getSliderValue(1100));
		assertEquals(1088, properties.worldHeight);
		assertEquals(1088, WorldHeight.reference(properties));
		var read = Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, Preset.DIRECT_CODEC.encodeStart(JsonOps.INSTANCE, preset).getOrThrow()).getOrThrow();
		assertEquals(1.0F, WorldHeight.factor(read.world().properties));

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
