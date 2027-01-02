package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.util.Arrays;
import java.util.List;

import net.minecraft.client.gui.components.AbstractWidget;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.client.gui.screen.presetconfig.SettingsHost.Change;
import raccoonman.reterraforged.client.gui.widget.Slider;
import raccoonman.reterraforged.client.gui.widget.ValueButton;
import raccoonman.reterraforged.data.worldgen.preset.settings.ClimateSettings;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;

/** Temperature and moisture, and how the biomes of the surface are cut out of them. */
final class ClimateGroup extends SettingsGroup {
	private final Preset preset;
	private final FoldButton fold;
	private final Range temperature;
	private final Range moisture;
	private final Slider biomeSize;
	private final Slider macroNoiseSize;
	private final Slider biomeWarpScale;
	private final Slider biomeWarpStrength;
	private final List<AbstractWidget> edge;

	ClimateGroup(SettingsHost editor) {
		super(editor);
		this.preset = editor.preset();
		this.fold = new FoldButton(editor, RTFTranslationKeys.GUI_SECTION_CLIMATE_AND_EDGE);
		ClimateSettings climate = this.preset.climate();
		this.temperature = new Range(RTFTranslationKeys.GUI_LABEL_TEMPERATURE, climate.temperature, RTFTranslationKeys.GUI_SLIDER_TEMPERATURE_SCALE,
			RTFTranslationKeys.GUI_SLIDER_TEMPERATURE_FALLOFF, RTFTranslationKeys.GUI_SLIDER_TEMPERATURE_MIN, RTFTranslationKeys.GUI_SLIDER_TEMPERATURE_MAX,
			RTFTranslationKeys.GUI_SLIDER_TEMPERATURE_BIAS);
		this.moisture = new Range(RTFTranslationKeys.GUI_LABEL_MOISTURE, climate.moisture, RTFTranslationKeys.GUI_SLIDER_MOISTURE_SCALE,
			RTFTranslationKeys.GUI_SLIDER_MOISTURE_FALLOFF, RTFTranslationKeys.GUI_SLIDER_MOISTURE_MIN, RTFTranslationKeys.GUI_SLIDER_MOISTURE_MAX,
			RTFTranslationKeys.GUI_SLIDER_MOISTURE_BIAS);

		ClimateSettings.BiomeShape shape = climate.biomeShape;
		this.biomeSize = this.whole(shape.biomeSize, 50, 2000, RTFTranslationKeys.GUI_SLIDER_BIOME_SIZE, Change.MAP, value -> shape.biomeSize = value).covering(shape.biomeSize, 1);
		this.macroNoiseSize = this.whole(shape.macroNoiseSize, 1, 20, RTFTranslationKeys.GUI_SLIDER_MACRO_NOISE_SIZE, Change.MAP, value -> shape.macroNoiseSize = value);
		this.biomeWarpScale = this.whole(shape.biomeWarpScale, 1, 500, RTFTranslationKeys.GUI_SLIDER_BIOME_WARP_SCALE, Change.MAP, value -> shape.biomeWarpScale = value);
		this.biomeWarpStrength = this.whole(shape.biomeWarpStrength, 1, 500, RTFTranslationKeys.GUI_SLIDER_BIOME_WARP_STRENGTH, Change.MAP,
			value -> shape.biomeWarpStrength = value).covering(shape.biomeWarpStrength, 0);

		ClimateSettings.BiomeNoise edge = climate.biomeEdgeShape;
		this.edge = List.of(
			this.choice(Arrays.asList(ClimateSettings.BiomeNoise.EdgeType.values()), edge.type, RTFTranslationKeys.GUI_BUTTON_BIOME_EDGE_TYPE, Change.MAP, value -> edge.type = value),
			this.whole(edge.scale, 1, 500, RTFTranslationKeys.GUI_SLIDER_BIOME_EDGE_SCALE, Change.MAP, value -> edge.scale = value),
			this.whole(edge.octaves, 1, 5, RTFTranslationKeys.GUI_SLIDER_BIOME_EDGE_OCTAVES, Change.MAP, value -> edge.octaves = value).covering(edge.octaves, 0),
			this.real(edge.gain, 0.0F, 5.5F, RTFTranslationKeys.GUI_SLIDER_BIOME_EDGE_GAIN, Change.MAP, value -> edge.gain = value),
			this.real(edge.lacunarity, 0.0F, 10.5F, RTFTranslationKeys.GUI_SLIDER_BIOME_EDGE_LACUNARITY, Change.MAP, value -> edge.lacunarity = value),
			this.whole(edge.strength, 1, 500, RTFTranslationKeys.GUI_SLIDER_BIOME_EDGE_STRENGTH, Change.MAP, value -> edge.strength = value).covering(edge.strength, 0));
	}

	@Override
	void show(Rows rows) {
		if (!rows.unfolded(this.fold)) return;
		this.temperature.show(rows);
		this.moisture.show(rows);
		rows.heading(RTFTranslationKeys.GUI_LABEL_BIOME_SHAPE)
			.add(this.biomeSize)
			.addFor(this.preset, this.macroNoiseSize, RTFTranslationKeys.GUI_SLIDER_MACRO_NOISE_SIZE)
			.add(this.biomeWarpScale, this.biomeWarpStrength);
		rows.heading(RTFTranslationKeys.GUI_LABEL_BIOME_EDGE_SHAPE).add(this.edge.toArray(AbstractWidget[]::new));
	}

	private final class Range {
		private final String name;
		private final ValueButton<Integer> seedOffset;
		private final String[] names;
		private final Slider[] sliders;

		private Range(String name, ClimateSettings.RangeValue range, String scale, String falloff, String min, String max, String bias) {
			this.name = name;
			this.seedOffset = ClimateGroup.this.seed(range.seedOffset, RTFTranslationKeys.GUI_BUTTON_CLIMATE_SEED_OFFSET, value -> range.seedOffset = value);
			this.names = new String[] { scale, falloff, min, max, bias };
			this.sliders = new Slider[] {
				ClimateGroup.this.whole(range.scale, 1, 20, scale, Change.MAP, value -> range.scale = value),
				ClimateGroup.this.whole(range.falloff, 1, 10, falloff, Change.MAP, value -> range.falloff = value).covering(range.falloff, 0),
				ClimateGroup.this.real(range.min, 0.0F, 1.0F, min, Change.MAP, value -> range.min = value),
				ClimateGroup.this.real(range.max, 0.0F, 1.0F, max, Change.MAP, value -> range.max = value),
				ClimateGroup.this.real(range.bias, -1.0F, 1.0F, bias, Change.MAP, value -> range.bias = value) };
		}

		private void show(Rows rows) {
			rows.heading(this.name).add(this.seedOffset);
			for (int i = 0; i < this.sliders.length; i++) rows.addFor(ClimateGroup.this.preset, this.sliders[i], this.names[i]);
		}
	}
}
