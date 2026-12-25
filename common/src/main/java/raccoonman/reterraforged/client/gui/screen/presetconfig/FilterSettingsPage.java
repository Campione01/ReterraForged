package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.util.List;
import java.util.Optional;

import net.minecraft.network.chat.Component;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.client.gui.screen.page.LinkedPageScreen.Page;
import raccoonman.reterraforged.client.gui.screen.presetconfig.PresetListPage.PresetEntry;
import raccoonman.reterraforged.client.gui.widget.Slider;
import raccoonman.reterraforged.data.worldgen.preset.settings.FilterSettings.Erosion;
import raccoonman.reterraforged.data.worldgen.preset.settings.FilterSettings.Smoothing;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;

class FilterSettingsPage extends PresetEditorPage {
	private List<Slider> erosionControls;
	private List<Slider> smoothingControls;

	public FilterSettingsPage(PresetConfigScreen screen, PresetEntry preset) {
		super(screen, preset);
	}

	@Override
	public void init() {
		super.init();

		Preset preset = this.preset.getPreset();
		this.erosionControls = createErosionControls(preset.filters().erosion);
		this.smoothingControls = createSmoothingControls(preset.filters().smoothing);

		this.left.addWidget(PresetWidgets.createLabel(RTFTranslationKeys.GUI_LABEL_EROSION));
		this.erosionControls.forEach(this.left::addWidget);
		this.left.addWidget(PresetWidgets.createLabel(RTFTranslationKeys.GUI_LABEL_SMOOTHING));
		this.smoothingControls.forEach(this.left::addWidget);
	}

	static List<Slider> createErosionControls(Erosion erosion) {
		return List.of(
			floatSlider(erosion.scale, 0.01F, 4.0F, RTFTranslationKeys.GUI_SLIDER_EROSION_SCALE, value -> erosion.scale = value),
			floatSlider(erosion.strengthMultiplier, 0.001F, 200.0F, RTFTranslationKeys.GUI_SLIDER_EROSION_STRENGTH_MULTIPLIER, value -> erosion.strengthMultiplier = value),
			floatSlider(erosion.gullySharpness, 0.001F, 1.0F, RTFTranslationKeys.GUI_SLIDER_EROSION_GULLY_SHARPNESS, value -> erosion.gullySharpness = value),
			intSlider(erosion.octaves, 1, 8, RTFTranslationKeys.GUI_SLIDER_EROSION_OCTAVES, value -> erosion.octaves = value),
			floatSlider(erosion.lacunarity, 0.01F, 5.0F, RTFTranslationKeys.GUI_SLIDER_EROSION_LACUNARITY, value -> erosion.lacunarity = value),
			floatSlider(erosion.gain, 0.01F, 1.0F, RTFTranslationKeys.GUI_SLIDER_EROSION_GAIN, value -> erosion.gain = value),
			floatSlider(erosion.phacelleScale, 0.01F, 5.0F, RTFTranslationKeys.GUI_SLIDER_EROSION_PHACELLE_SCALE, value -> erosion.phacelleScale = value),
			floatSlider(erosion.phacelleOffset, 0.0F, 1.0F, RTFTranslationKeys.GUI_SLIDER_EROSION_PHACELLE_OFFSET, value -> erosion.phacelleOffset = value),
			floatSlider(erosion.phacelleNormalization, 0.0F, 1.0F, RTFTranslationKeys.GUI_SLIDER_EROSION_PHACELLE_NORMALIZATION, value -> erosion.phacelleNormalization = value),
			floatSlider(erosion.slopeOnset, 0.1F, 5.0F, RTFTranslationKeys.GUI_SLIDER_EROSION_SLOPE_ONSET, value -> erosion.slopeOnset = value),
			floatSlider(erosion.slopeOnsetLength, 0.0F, 5.0F, RTFTranslationKeys.GUI_SLIDER_EROSION_SLOPE_ONSET_LENGTH, value -> erosion.slopeOnsetLength = value),
			floatSlider(erosion.slopeOnsetPower, 0.01F, 5.0F, RTFTranslationKeys.GUI_SLIDER_EROSION_SLOPE_ONSET_POWER, value -> erosion.slopeOnsetPower = value),
			floatSlider(erosion.roundingMin, 0.01F, 200.0F, RTFTranslationKeys.GUI_SLIDER_EROSION_ROUNDING_MIN, value -> erosion.roundingMin = value),
			floatSlider(erosion.roundingMax, 0.01F, 200.0F, RTFTranslationKeys.GUI_SLIDER_EROSION_ROUNDING_MAX, value -> erosion.roundingMax = value)
		);
	}

	static List<Slider> createSmoothingControls(Smoothing smoothing) {
		return List.of(
			intSlider(smoothing.iterations, 0, 5, RTFTranslationKeys.GUI_SLIDER_SMOOTHING_ITERATIONS, value -> smoothing.iterations = value),
			floatSlider(smoothing.smoothingRadius, 0.0F, 5.0F, RTFTranslationKeys.GUI_SLIDER_SMOOTHING_RADIUS, value -> smoothing.smoothingRadius = value),
			floatSlider(smoothing.smoothingRate, 0.0F, 1.0F, RTFTranslationKeys.GUI_SLIDER_SMOOTHING_RATE, value -> smoothing.smoothingRate = value)
		);
	}

	private static Slider floatSlider(float initial, float min, float max, String key, java.util.function.Consumer<Float> update) {
		return PresetWidgets.createFloatSlider(initial, min, max, key, (slider, value) -> {
			update.accept((float) slider.scaleValue(value));
			return value;
		});
	}

	private static Slider intSlider(int initial, int min, int max, String key, java.util.function.IntConsumer update) {
		return PresetWidgets.createIntSlider(initial, min, max, key, (slider, value) -> {
			update.accept((int) slider.scaleValue(value));
			return value;
		});
	}

	@Override
	public Component title() {
		return Component.translatable(RTFTranslationKeys.GUI_FILTER_SETTINGS_TITLE);
	}

	@Override
	public Optional<Page> previous() {
		return this.previous(PresetEditorRoute.FILTER);
	}

	@Override
	public Optional<Page> next() {
		return this.next(PresetEditorRoute.FILTER);
	}
}
