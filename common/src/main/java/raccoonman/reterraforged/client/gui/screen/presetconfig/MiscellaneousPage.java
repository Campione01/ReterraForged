package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.IntConsumer;

import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.network.chat.Component;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.client.gui.screen.page.LinkedPageScreen.Page;
import raccoonman.reterraforged.client.gui.screen.presetconfig.PresetListPage.PresetEntry;
import raccoonman.reterraforged.client.gui.widget.Slider;
import raccoonman.reterraforged.client.gui.widget.WidgetList;
import raccoonman.reterraforged.data.worldgen.preset.settings.MiscellaneousSettings;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.SnowLayerSettings;

public class MiscellaneousPage extends PresetEditorPage {
	private CycleButton<Boolean> smoothLayerDecorator;
	private Slider strataRegionSize;
	private CycleButton<Boolean> strataDecorator;
	private CycleButton<Boolean> oreCompatibleStoneOnly;
	private CycleButton<Boolean> erosionDecorator;
	private CycleButton<Boolean> plainStoneErosion;
	private CycleButton<Boolean> naturalSnowDecorator;
	private CycleButton<Boolean> customBiomeFeatures;
	private CycleButton<Boolean> vanillaSprings;
	private CycleButton<Boolean> vanillaLavaLakes;
	private CycleButton<Boolean> vanillaLavaSprings;
	private Slider mountainBiomeUsage;
	private Slider volcanoBiomeUsage;
	
	public MiscellaneousPage(PresetConfigScreen screen, PresetEntry preset) {
		super(screen, preset);
	}

	@Override
	public Component title() {
		return Component.translatable(RTFTranslationKeys.GUI_MISCELLANEOUS_SETTINGS_TITLE);
	}

	@Override
	public void init() {
		super.init();
		this.addSettings(this.preset.getPreset());
	}

	// The rows alone, without the previews and the screen of init.
	void addSettings(Preset preset) {
		MiscellaneousSettings miscellaneous = preset.miscellaneous();
		
		this.smoothLayerDecorator = PresetWidgets.createToggle(miscellaneous.smoothLayerDecorator, RTFTranslationKeys.GUI_BUTTON_SMOOTH_LAYER_DECORATOR, (button, value) -> {
			miscellaneous.smoothLayerDecorator = value;
		});
		this.strataRegionSize = PresetWidgets.createIntSlider(miscellaneous.strataRegionSize, 50, 1000, RTFTranslationKeys.GUI_SLIDER_STRATA_REGION_SIZE, (slider, value) -> {
			miscellaneous.strataRegionSize = (int) slider.scaleValue(value);
			return value;
		});
		this.strataDecorator = PresetWidgets.createToggle(miscellaneous.strataDecorator, RTFTranslationKeys.GUI_BUTTON_STRATA_DECORATOR, (button, value) -> {
			miscellaneous.strataDecorator = value;
		});
		this.oreCompatibleStoneOnly = PresetWidgets.createToggle(miscellaneous.oreCompatibleStoneOnly, RTFTranslationKeys.GUI_BUTTON_ORE_COMPATIBLE_STONE_ONLY, (button, value) -> {
			miscellaneous.oreCompatibleStoneOnly = value;
		});
		this.erosionDecorator = PresetWidgets.createToggle(miscellaneous.erosionDecorator, RTFTranslationKeys.GUI_BUTTON_EROSION_DECORATOR, (button, value) -> {
			miscellaneous.erosionDecorator = value;
		});
		this.plainStoneErosion = PresetWidgets.createToggle(miscellaneous.plainStoneErosion, RTFTranslationKeys.GUI_BUTTON_PLAIN_STONE_EROSION, (button, value) -> {
			miscellaneous.plainStoneErosion = value;
		});
		this.naturalSnowDecorator = PresetWidgets.createToggle(miscellaneous.naturalSnowDecorator, RTFTranslationKeys.GUI_BUTTON_NATURAL_SNOW_DECORATOR, (button, value) -> {
			miscellaneous.naturalSnowDecorator = value;
		});
		this.customBiomeFeatures = PresetWidgets.createToggle(miscellaneous.customBiomeFeatures, RTFTranslationKeys.GUI_BUTTON_CUSTOM_BIOME_FEATURES, (button, value) -> {
			miscellaneous.customBiomeFeatures = value;
		});
		this.vanillaSprings = PresetWidgets.createToggle(miscellaneous.vanillaSprings, RTFTranslationKeys.GUI_BUTTON_VANILLA_SPRINGS, (button, value) -> {
			miscellaneous.vanillaSprings = value;
		});
		this.vanillaLavaLakes = PresetWidgets.createToggle(miscellaneous.vanillaLavaLakes, RTFTranslationKeys.GUI_BUTTON_VANILLA_LAVA_LAKES, (button, value) -> {
			miscellaneous.vanillaLavaLakes = value;
		});
		this.vanillaLavaSprings = PresetWidgets.createToggle(miscellaneous.vanillaLavaSprings, RTFTranslationKeys.GUI_BUTTON_VANILLA_LAVA_SPRINGS, (button, value) -> {
			miscellaneous.vanillaLavaSprings = value;
		});
		this.mountainBiomeUsage = PresetWidgets.createFloatSlider(miscellaneous.mountainBiomeUsage, 0.0F, 1.0F, RTFTranslationKeys.GUI_SLIDER_MOUNTAIN_BIOME_USAGE, (slider, value) -> {
			miscellaneous.mountainBiomeUsage = (float) slider.scaleValue(value);
			return value;
		});
		this.volcanoBiomeUsage = PresetWidgets.createFloatSlider(miscellaneous.volcanoBiomeUsage, 0.0F, 1.0F, RTFTranslationKeys.GUI_SLIDER_VOLCANO_BIOME_USAGE, (slider, value) -> {
			miscellaneous.volcanoBiomeUsage = (float) slider.scaleValue(value);
			return value;
		});
		
		this.addRow(this.smoothLayerDecorator, RTFTranslationKeys.GUI_BUTTON_SMOOTH_LAYER_DECORATOR);
		this.left.addWidget(this.strataRegionSize);
		this.left.addWidget(this.strataDecorator);
		this.addRow(this.oreCompatibleStoneOnly, RTFTranslationKeys.GUI_BUTTON_ORE_COMPATIBLE_STONE_ONLY);
		this.addRow(this.erosionDecorator, RTFTranslationKeys.GUI_BUTTON_EROSION_DECORATOR);
		this.addRow(this.plainStoneErosion, RTFTranslationKeys.GUI_BUTTON_PLAIN_STONE_EROSION);
		this.addRow(this.naturalSnowDecorator, RTFTranslationKeys.GUI_BUTTON_NATURAL_SNOW_DECORATOR);
		this.left.addWidget(this.customBiomeFeatures);
		this.left.addWidget(this.vanillaSprings);
		this.left.addWidget(this.vanillaLavaLakes);
		this.left.addWidget(this.vanillaLavaSprings);
		this.addRow(this.mountainBiomeUsage, RTFTranslationKeys.GUI_SLIDER_MOUNTAIN_BIOME_USAGE);
		this.addRow(this.volcanoBiomeUsage, RTFTranslationKeys.GUI_SLIDER_VOLCANO_BIOME_USAGE);

		SnowLayerSettings snow = miscellaneous.snowLayers;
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
		return this.previous(PresetEditorRoute.MISCELLANEOUS);
	}

	@Override
	public Optional<Page> next() {
		return this.next(PresetEditorRoute.MISCELLANEOUS);
	}

}
