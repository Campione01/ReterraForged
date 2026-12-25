package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.IntConsumer;

import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.network.chat.Component;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.client.gui.screen.page.LinkedPageScreen.Page;
import raccoonman.reterraforged.client.gui.screen.presetconfig.PresetListPage.PresetEntry;
import raccoonman.reterraforged.client.gui.widget.Slider;
import raccoonman.reterraforged.client.gui.widget.WidgetList;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.SnowLayerSettings;
import raccoonman.reterraforged.data.worldgen.preset.settings.SurfaceSettings;

public class SurfaceSettingsPage extends PresetEditorPage {
	private Slider rockVariance;
	private Slider rockMin;
	private Slider dirtVariance;
	private Slider dirtMin;
	private Slider rockSteepness;
	private Slider dirtSteepness; //TODO ensure is above rockSteepness
	private Slider screeSteepness; //TODO ensure is above dirtSteepness
	
	public SurfaceSettingsPage(PresetConfigScreen screen, PresetEntry preset) {
		super(screen, preset);
	}
	
	@Override
	public Component title() {
		return Component.translatable(RTFTranslationKeys.GUI_SURFACE_SETTINGS_TITLE);
	}

	@Override
	public void init() {
		super.init();
		this.addSettings(this.preset.getPreset());
	}

	// The rows alone, without the previews and the screen of init.
	void addSettings(Preset preset) {
		SurfaceSettings surface = preset.surface();
		SurfaceSettings.Erosion erosion = surface.erosion();
		
		this.rockVariance = PresetWidgets.createIntSlider(erosion.rockVariance, 0, 256, RTFTranslationKeys.GUI_SLIDER_ROCK_VARIANCE, (slider, value) -> {
			erosion.rockVariance = (int) slider.scaleValue(value);
			return value;
		});
		this.rockMin = PresetWidgets.createIntSlider(erosion.rockMin, -1024, 1024, RTFTranslationKeys.GUI_SLIDER_ROCK_MIN, (slider, value) -> {
			erosion.rockMin = (int) slider.scaleValue(value);
			return value;
		});
		this.dirtVariance = PresetWidgets.createIntSlider(erosion.dirtVariance, 0, 256, RTFTranslationKeys.GUI_SLIDER_DIRT_VARIANCE, (slider, value) -> {
			erosion.dirtVariance = (int) slider.scaleValue(value);
			return value;
		});
		this.dirtMin = PresetWidgets.createIntSlider(erosion.dirtMin, -1024, 1024, RTFTranslationKeys.GUI_SLIDER_DIRT_MIN, (slider, value) -> {
			erosion.dirtMin = (int) slider.scaleValue(value);
			return value;
		});
		this.rockSteepness = PresetWidgets.createFloatSlider(erosion.rockSteepness, 0.0F, 3.0F, RTFTranslationKeys.GUI_SLIDER_ROCK_STEEPNESS, (slider, value) -> {
			erosion.rockSteepness = (float) slider.scaleValue(value);
			return value;
		});
		this.dirtSteepness = PresetWidgets.createFloatSlider(erosion.dirtSteepness, 0.0F, 3.0F, RTFTranslationKeys.GUI_SLIDER_DIRT_STEEPNESS, (slider, value) -> {
			erosion.dirtSteepness = (float) slider.scaleValue(value);
			return value;
		});
		this.screeSteepness = PresetWidgets.createFloatSlider(erosion.screeSteepness, 0.0F, 3.0F, RTFTranslationKeys.GUI_SLIDER_SCREE_STEEPNESS, (slider, value) -> {
			erosion.screeSteepness = (float) slider.scaleValue(value);
			return value;
		});
		
		this.left.addWidget(PresetWidgets.createLabel(RTFTranslationKeys.GUI_LABEL_TRANSITIONS));
		this.left.addWidget(this.rockVariance);
		this.left.addWidget(this.rockMin);
		this.left.addWidget(this.dirtVariance);
		this.left.addWidget(this.dirtMin);
		this.left.addWidget(this.rockSteepness);
		this.left.addWidget(this.dirtSteepness);
		this.left.addWidget(this.screeSteepness);

		SnowLayerSettings snow = preset.miscellaneous().snowLayers;
		List<WidgetList.Entry<AbstractWidget>> snowRows = snowSliders(snow).stream().map(WidgetList.Entry<AbstractWidget>::new).toList();
		this.left.addWidget(PresetWidgets.createLabel(RTFTranslationKeys.GUI_LABEL_SNOW));
		this.left.addWidget(PresetWidgets.createToggle(snow.enabled, RTFTranslationKeys.GUI_BUTTON_SNOW_LAYERS, (button, value) -> {
			snow.enabled = value;
			this.showLastRows(snowRows, value);
		}));
		this.showLastRows(snowRows, snow.enabled);
	}

	static List<Slider> snowSliders(SnowLayerSettings snow) {
		return List.of(
			snowSlider(SnowLayerSettings.MAX_LAYERS, snow.maxLayers, RTFTranslationKeys.GUI_SLIDER_SNOW_MAX_LAYERS, (layers) -> snow.maxLayers = layers),
			snowSlider(SnowLayerSettings.WAVE_HEIGHT_LAYERS, snow.waveHeightLayers, RTFTranslationKeys.GUI_SLIDER_SNOW_WAVE_HEIGHT, (layers) -> snow.waveHeightLayers = layers),
			snowSlider(SnowLayerSettings.WAVE_WIDTH_BLOCKS, snow.waveWidthBlocks, RTFTranslationKeys.GUI_SLIDER_SNOW_WAVE_WIDTH, (blocks) -> snow.waveWidthBlocks = blocks),
			snowSlider(SnowLayerSettings.MAX_SLOPE_DEGREES, snow.maxSlopeDegrees, RTFTranslationKeys.GUI_SLIDER_SNOW_MAX_SLOPE, (degrees) -> snow.maxSlopeDegrees = degrees)
		);
	}

	private static Slider snowSlider(SnowLayerSettings.Bounds bounds, int initial, String text, IntConsumer change) {
		return PresetWidgets.createIntSlider(initial, bounds.min(), bounds.max(), text, (slider, value) -> {
			change.accept((int) slider.scaleValue(value));
			return value;
		});
	}

	private void showLastRows(List<WidgetList.Entry<AbstractWidget>> last, boolean show) {
		var rows = new ArrayList<>(this.left.children());
		rows.removeAll(last);
		if (show) {
			rows.addAll(last);
		}
		this.left.replaceEntries(rows);
		this.left.setScrollAmount(this.left.getScrollAmount());
	}

	@Override
	public Optional<Page> previous() {
		return this.previous(PresetEditorRoute.SURFACE);
	}

	@Override
	public Optional<Page> next() {
		return this.next(PresetEditorRoute.SURFACE);
	}
}
