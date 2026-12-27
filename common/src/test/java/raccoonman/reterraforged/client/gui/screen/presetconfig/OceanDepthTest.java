package raccoonman.reterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import net.minecraft.client.gui.components.AbstractWidget;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.client.gui.widget.Slider;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldRules;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;

/** The sea reaches as deep as the world has room for: on the World tab, and in the sea floor of a new world. */
class OceanDepthTest {
	@BeforeAll
	static void bootstrap() {
		TestContexts.bootstrapMinecraft();
	}

	@Test
	void theSliderEndsTenBlocksAboveTheFloorOfTheWorld() {
		Preset preset = TestContexts.preset();
		var properties = preset.world().properties;
		properties.worldDepth = 64;
		properties.seaLevel = 63;
		properties.oceanDepth = 100;
		var rows = EditorStandIn.rows(new WorldGroup(new EditorStandIn(preset)));
		Slider depth = slider(rows, RTFTranslationKeys.GUI_SLIDER_OCEAN_DEPTH);
		Slider world = slider(rows, RTFTranslationKeys.GUI_SLIDER_WORLD_DEPTH);
		assertEquals(117, depth.getMax());
		assertEquals(100, depth.scaleValue(depth.getValue()));

		drag(world, 0.0D);
		assertEquals(53, depth.getMax());
		assertEquals(53, depth.scaleValue(depth.getValue()));
		assertEquals(100, properties.oceanDepth, "the preset keeps its depth");
		drag(world, 1.0D);
		assertEquals(1024 + 63 - 10, depth.getMax());
		assertEquals(100, depth.scaleValue(depth.getValue()));
		drag(depth, 1.0D);
		assertEquals(1024 + 63 - 10, properties.oceanDepth);

		drag(world, 0.0D);
		drag(slider(rows, RTFTranslationKeys.GUI_SLIDER_SEA_LEVEL), 0.0D);
		assertEquals(0, depth.scaleValue(depth.getValue()), "a world without room for a sea");
	}

	@Test
	void everyWholeNumberIsShownAsItIs() {
		for (int max = 1; max <= 1_300; max++) {
			Slider slider = PresetWidgets.createIntSlider(0, 0, max, RTFTranslationKeys.GUI_SLIDER_OCEAN_DEPTH, (row, value) -> value);
			for (int value = 0; value <= max; value += 7) {
				assertEquals(value, slider.scaleValue(slider.getSliderValue(value)), value + " of " + max);
			}
		}
	}

	@Test
	void aNewWorldKeepsItsSeaFloorAboveTheFloorOfTheWorldAndAnOldOneStays() {
		Preset old = TestContexts.withRules(TestContexts.preset(), WorldRules.OCEAN_DEPTH - 1);
		var properties = old.world().properties;
		properties.worldDepth = 64;
		for (int fits = 0; fits <= 117; fits++) {
			properties.oceanDepth = fits;
			assertEquals(fits, properties.effectiveOceanDepth());
		}
		properties.oceanDepth = 160;
		Preset current = TestContexts.withRules(old, WorldRules.CURRENT);
		Preset fitting = TestContexts.withRules(old.copy(), WorldRules.CURRENT);
		fitting.world().properties.oceanDepth = 117;

		float[] before = deepest(old), now = deepest(current);
		assertEquals(-64.0F, before[0], 0.5F, "the floor of the world");
		assertTrue(now[0] < -30.0F && now[0] >= -54.0F, "deepest sea floor " + now[0]);
		assertEquals(now[1], deepest(fitting)[1], "as with the greatest depth that fits");
	}

	/** The deepest sea floor in blocks, and the sum of all heights. */
	private static float[] deepest(Preset preset) {
		var context = PreviewTerrain.makeContext(preset, TestContexts.noise(preset), 42, 1, Runnable::run, null);
		var heightmap = context.generator.getHeightmap();
		Cell cell = new Cell();
		float deepest = 0.0F, sum = 0.0F;
		for (int z = -60_000; z < 60_000; z += 400) {
			for (int x = -60_000; x < 60_000; x += 400) {
				heightmap.applyTerrain(cell.reset(), x, z);
				deepest = Math.min(deepest, cell.height * heightmap.levels().worldHeight);
				sum += cell.height;
			}
		}
		return new float[] { deepest, sum };
	}

	private static Slider slider(List<AbstractWidget> rows, String name) {
		return (Slider) EditorStandIn.row(rows, name);
	}

	private static void drag(Slider slider, double value) {
		slider.setValue(value);
		slider.applyValue();
	}
}
