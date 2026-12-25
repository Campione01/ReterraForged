package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.util.Optional;

import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.network.chat.Component;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.client.gui.screen.page.LinkedPageScreen.Page;
import raccoonman.reterraforged.client.gui.screen.presetconfig.PresetListPage.PresetEntry;
import raccoonman.reterraforged.client.gui.widget.Slider;
import raccoonman.reterraforged.data.worldgen.preset.settings.MiscellaneousSettings;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.SurfaceSettings;

public class SurfaceSettingsPage extends PresetEditorPage {
	private CycleButton<Boolean> erosionDecorator;
	private Slider rockVariance;
	private Slider rockMin;
	private Slider dirtVariance;
	private Slider dirtMin;
	private Slider rockSteepness;
	private Slider dirtSteepness; //TODO ensure is above rockSteepness
	private Slider screeSteepness; //TODO ensure is above dirtSteepness
	private Slider screeValue;
	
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
		
		Preset preset = this.preset.getPreset();
		MiscellaneousSettings miscellaneous = preset.miscellaneous();
		SurfaceSettings.Erosion erosion = preset.surface().erosion();
		
		this.erosionDecorator = PresetWidgets.createToggle(miscellaneous.erosionDecorator, RTFTranslationKeys.GUI_BUTTON_EROSION_DECORATOR, (button, value) -> {
			miscellaneous.erosionDecorator = value;
			setMaterialControlsActive(value, this.rockVariance, this.rockMin, this.dirtVariance, this.dirtMin,
				this.rockSteepness, this.dirtSteepness, this.screeSteepness, this.screeValue);
		});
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
		this.screeValue = PresetWidgets.createFloatSlider(erosion.screeValue, 0.0F, 1.0F, RTFTranslationKeys.GUI_SLIDER_SCREE_VALUE, (slider, value) -> {
			erosion.screeValue = (float) slider.scaleValue(value);
			return value;
		});
		
		this.left.addWidget(PresetWidgets.createLabel(RTFTranslationKeys.GUI_LABEL_EROSION_DECORATOR));
		this.left.addWidget(this.erosionDecorator);
		this.left.addWidget(PresetWidgets.createLabel(RTFTranslationKeys.GUI_LABEL_TRANSITIONS));
		this.left.addWidget(this.rockVariance);
		this.left.addWidget(this.rockMin);
		this.left.addWidget(this.dirtVariance);
		this.left.addWidget(this.dirtMin);
		this.left.addWidget(this.rockSteepness);
		this.left.addWidget(this.dirtSteepness);
		this.left.addWidget(PresetWidgets.createLabel(RTFTranslationKeys.GUI_LABEL_SCREE_THRESHOLDS));
		this.left.addWidget(this.screeSteepness);
		this.left.addWidget(this.screeValue);
		setMaterialControlsActive(miscellaneous.erosionDecorator, this.rockVariance, this.rockMin, this.dirtVariance, this.dirtMin,
			this.rockSteepness, this.dirtSteepness, this.screeSteepness, this.screeValue);
	}

	static void setMaterialControlsActive(boolean enabled, Slider rockVariance, Slider rockMin, Slider dirtVariance, Slider dirtMin,
		Slider rockSteepness, Slider dirtSteepness, Slider screeSteepness, Slider screeValue) {
		rockVariance.active = enabled;
		rockMin.active = enabled;
		dirtVariance.active = enabled;
		dirtMin.active = enabled;
		rockSteepness.active = enabled;
		dirtSteepness.active = enabled;
		screeSteepness.active = enabled;
		screeValue.active = enabled;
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
