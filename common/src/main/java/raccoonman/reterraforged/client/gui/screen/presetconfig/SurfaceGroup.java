package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.util.List;
import java.util.function.IntConsumer;

import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.CycleButton;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.client.gui.screen.presetconfig.SettingsHost.Change;
import raccoonman.reterraforged.client.gui.widget.Slider;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.MiscellaneousSettings;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.SnowLayerSettings;
import raccoonman.reterraforged.data.worldgen.preset.settings.SurfaceSettings;
import raccoonman.reterraforged.world.worldgen.surface.rule.StrataRule;

/** What the land is covered with: bare rock, earth and scree, the snow, and the rock below. */
final class SurfaceGroup extends SettingsGroup {
	private final MiscellaneousSettings miscellaneous;
	private final Preset preset;
	private final CycleButton<Boolean> erosionDecorator;
	private final CycleButton<Boolean> plainStoneErosion;
	private final List<Slider> transitions;
	private final CycleButton<Boolean> snowLayers;
	private final List<Slider> snowSliders;
	private final CycleButton<Boolean> smoothLayerDecorator;
	private final CycleButton<Boolean> naturalSnowDecorator;
	private final CycleButton<Boolean> strataDecorator;
	private final Slider strataRegionSize;
	private final CycleButton<Boolean> oreCompatibleStoneOnly;

	SurfaceGroup(SettingsHost editor) {
		super(editor);
		MiscellaneousSettings miscellaneous = this.miscellaneous = editor.preset().miscellaneous();
		this.preset = editor.preset();
		SurfaceSettings.Erosion erosion = editor.preset().surface().erosion();
		this.erosionDecorator = this.toggle(miscellaneous.erosionDecorator, RTFTranslationKeys.GUI_BUTTON_EROSION_DECORATOR, Change.WORLD, value -> {
			miscellaneous.erosionDecorator = value;
			this.useWhatActs();
		});
		this.plainStoneErosion = this.toggle(miscellaneous.plainStoneErosion, RTFTranslationKeys.GUI_BUTTON_PLAIN_STONE_EROSION, Change.WORLD,
			value -> miscellaneous.plainStoneErosion = value);
		this.transitions = List.of(
			this.whole(erosion.rockVariance, 0, 256, RTFTranslationKeys.GUI_SLIDER_ROCK_VARIANCE, Change.WORLD, value -> erosion.rockVariance = value),
			this.whole(erosion.rockMin, -1024, 1024, RTFTranslationKeys.GUI_SLIDER_ROCK_MIN, Change.WORLD, value -> erosion.rockMin = value),
			this.whole(erosion.dirtVariance, 0, 256, RTFTranslationKeys.GUI_SLIDER_DIRT_VARIANCE, Change.WORLD, value -> erosion.dirtVariance = value),
			this.whole(erosion.dirtMin, -1024, 1024, RTFTranslationKeys.GUI_SLIDER_DIRT_MIN, Change.WORLD, value -> erosion.dirtMin = value),
			this.real(erosion.rockSteepness, 0.0F, 3.0F, RTFTranslationKeys.GUI_SLIDER_ROCK_STEEPNESS, Change.WORLD, value -> erosion.rockSteepness = value),
			this.real(erosion.dirtSteepness, 0.0F, 3.0F, RTFTranslationKeys.GUI_SLIDER_DIRT_STEEPNESS, Change.WORLD, value -> erosion.dirtSteepness = value),
			this.real(erosion.screeSteepness, 0.0F, 3.0F, RTFTranslationKeys.GUI_SLIDER_SCREE_STEEPNESS, Change.WORLD, value -> erosion.screeSteepness = value));

		SnowLayerSettings snow = miscellaneous.snowLayers;
		this.snowLayers = this.toggle(snow.enabled, RTFTranslationKeys.GUI_BUTTON_SNOW_LAYERS, Change.WORLD, value -> {
			snow.enabled = value;
			this.useWhatActs();
			editor.showRows();
		});
		this.snowSliders = snowSliders(snow);
		this.smoothLayerDecorator = this.toggle(miscellaneous.smoothLayerDecorator, RTFTranslationKeys.GUI_BUTTON_SMOOTH_LAYER_DECORATOR, Change.WORLD,
			value -> miscellaneous.smoothLayerDecorator = value);
		this.naturalSnowDecorator = this.toggle(miscellaneous.naturalSnowDecorator, RTFTranslationKeys.GUI_BUTTON_NATURAL_SNOW_DECORATOR, Change.WORLD,
			value -> miscellaneous.naturalSnowDecorator = value);

		this.strataDecorator = this.toggle(miscellaneous.strataDecorator, RTFTranslationKeys.GUI_BUTTON_STRATA_DECORATOR, Change.WORLD, value -> {
			miscellaneous.strataDecorator = value;
			this.useWhatActs();
		});
		// A computation cuts its valleys into the rock, so it reads how far one kind reaches and which kinds there are.
		this.strataRegionSize = this.whole(miscellaneous.strataRegionSize, 50, 1000, RTFTranslationKeys.GUI_SLIDER_STRATA_REGION_SIZE, Change.COMPUTATION,
			value -> miscellaneous.strataRegionSize = value);
		this.oreCompatibleStoneOnly = this.toggle(miscellaneous.oreCompatibleStoneOnly, RTFTranslationKeys.GUI_BUTTON_ORE_COMPATIBLE_STONE_ONLY, Change.COMPUTATION,
			value -> miscellaneous.oreCompatibleStoneOnly = value);
		this.useWhatActs();
	}

	@Override
	void show(Rows rows) {
		this.useWhatActs();
		rows.heading(RTFTranslationKeys.GUI_LABEL_TRANSITIONS).add(this.erosionDecorator, this.plainStoneErosion).add(this.transitions.toArray(AbstractWidget[]::new));
		rows.heading(RTFTranslationKeys.GUI_LABEL_SNOW).add(this.snowLayers);
		if (this.miscellaneous.snowLayers.enabled) rows.add(this.snowSliders.toArray(AbstractWidget[]::new));
		rows.add(this.smoothLayerDecorator, this.naturalSnowDecorator);
		rows.heading(RTFTranslationKeys.GUI_SECTION_STRATA).add(this.strataDecorator, this.strataRegionSize, this.oreCompatibleStoneOnly);
	}

	private void useWhatActs() {
		// Everything else here only says what the erosion bares and how.
		boolean erodes = this.miscellaneous.erosionDecorator;
		this.plainStoneErosion.active = erodes;
		this.transitions.forEach(slider -> slider.active = erodes);
		this.naturalSnowDecorator.active = erodes;
		// Snow gets one depth, and that of the snow layers option goes first.
		this.smoothLayerDecorator.active = !this.miscellaneous.snowLayers.enabled;
		// The valleys of a computation cut into the same rock, whether the land shows it or not.
		this.strataRegionSize.active = this.oreCompatibleStoneOnly.active = StrataRule.isOn(this.preset) || this.preset.rivers().hydrologyMode == HydrologyMode.REALISTIC;
	}

	static List<Slider> snowSliders(SnowLayerSettings snow) {
		return List.of(
			snowSlider(SnowLayerSettings.MAX_LAYERS, snow.maxLayers, RTFTranslationKeys.GUI_SLIDER_SNOW_MAX_LAYERS, layers -> snow.maxLayers = layers),
			snowSlider(SnowLayerSettings.WAVE_HEIGHT_LAYERS, snow.waveHeightLayers, RTFTranslationKeys.GUI_SLIDER_SNOW_WAVE_HEIGHT, layers -> snow.waveHeightLayers = layers),
			snowSlider(SnowLayerSettings.WAVE_WIDTH_BLOCKS, snow.waveWidthBlocks, RTFTranslationKeys.GUI_SLIDER_SNOW_WAVE_WIDTH, blocks -> snow.waveWidthBlocks = blocks),
			snowSlider(SnowLayerSettings.MAX_SLOPE_DEGREES, snow.maxSlopeDegrees, RTFTranslationKeys.GUI_SLIDER_SNOW_MAX_SLOPE, degrees -> snow.maxSlopeDegrees = degrees)
		);
	}

	private static Slider snowSlider(SnowLayerSettings.Bounds bounds, int initial, String text, IntConsumer change) {
		return PresetWidgets.createIntSlider(initial, bounds.min(), bounds.max(), text, (slider, value) -> {
			change.accept((int) slider.scaleValue(value));
			return value;
		});
	}
}
