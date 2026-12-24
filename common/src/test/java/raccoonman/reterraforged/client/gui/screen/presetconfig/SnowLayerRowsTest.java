package raccoonman.reterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.function.Function;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.data.worldgen.preset.settings.SnowLayerSettings;
import raccoonman.reterraforged.data.worldgen.preset.settings.SnowLayerSettings.Bounds;
import raccoonman.reterraforged.world.worldgen.TestContexts;

/** The snow sliders of the miscellaneous page: each shows and writes every whole value of its own setting, from end to end, and no other's. */
class SnowLayerRowsTest {
	private record Row(Bounds bounds, String text, Function<SnowLayerSettings, Integer> value) {
	}

	private static final List<Row> ROWS = List.of(
		new Row(SnowLayerSettings.MAX_LAYERS, RTFTranslationKeys.GUI_SLIDER_SNOW_MAX_LAYERS, snow -> snow.maxLayers),
		new Row(SnowLayerSettings.WAVE_HEIGHT_LAYERS, RTFTranslationKeys.GUI_SLIDER_SNOW_WAVE_HEIGHT, snow -> snow.waveHeightLayers),
		new Row(SnowLayerSettings.WAVE_WIDTH_BLOCKS, RTFTranslationKeys.GUI_SLIDER_SNOW_WAVE_WIDTH, snow -> snow.waveWidthBlocks),
		new Row(SnowLayerSettings.MAX_SLOPE_DEGREES, RTFTranslationKeys.GUI_SLIDER_SNOW_MAX_SLOPE, snow -> snow.maxSlopeDegrees));

	@BeforeAll
	static void bootstrapMinecraft() {
		TestContexts.bootstrapMinecraft();
	}

	@Test
	void eachSliderShowsAndWritesEveryValueOfItsOwnSetting() {
		for (int row = 0; row < ROWS.size(); row++) {
			Row tested = ROWS.get(row);
			for (int value = tested.bounds().min(); value <= tested.bounds().max(); value++) {
				var snow = new SnowLayerSettings();
				var sliders = MiscellaneousPage.snowSliders(snow);
				assertEquals(ROWS.size(), sliders.size());
				var slider = sliders.get(row);
				slider.setValue(slider.getSliderValue(value));
				assertEquals(CommonComponents.optionNameValue(Component.translatable(tested.text()), Component.literal(String.valueOf(value))), slider.getMessage());
				slider.applyValue();
				for (Row other : ROWS) {
					assertEquals(other == tested ? value : other.bounds().initial(), other.value().apply(snow), other.text());
				}
			}
		}
	}
}
