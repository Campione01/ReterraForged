package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;

import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.network.chat.Component;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.client.gui.Tooltips;
import raccoonman.reterraforged.client.gui.screen.presetconfig.SettingsHost.Change;
import raccoonman.reterraforged.client.gui.widget.Slider;
import raccoonman.reterraforged.data.worldgen.preset.settings.CaveSettings;
import raccoonman.reterraforged.data.worldgen.preset.settings.ClimateSettings;
import raccoonman.reterraforged.data.worldgen.preset.settings.MiscellaneousSettings;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldSettings;

/** Everything below the ground, which the map does not show: lava and springs, the caves, and their biomes. */
final class UndergroundGroup extends SettingsGroup {
	private final Preset preset;
	private final List<AbstractWidget> fluids;
	private final List<AbstractWidget> noiseCaves;
	private final List<AbstractWidget> carvers;
	private final Slider biomeSize;
	private final Slider biomeVerticalSize;
	private final Slider biomeCoverage;
	private final Slider biomeClimateInfluence;
	private final CycleButton<Boolean> biomeBanding;

	UndergroundGroup(SettingsHost editor) {
		super(editor);
		this.preset = editor.preset();
		WorldSettings.Properties properties = this.preset.world().properties;
		MiscellaneousSettings miscellaneous = this.preset.miscellaneous();
		this.fluids = List.of(
			this.whole(properties.lavaLevel, -1024, 128, RTFTranslationKeys.GUI_SLIDER_LAVA_LEVEL, Change.WORLD, value -> properties.lavaLevel = value).covering(properties.lavaLevel, Slider.ANY),
			this.toggle(miscellaneous.vanillaSprings, RTFTranslationKeys.GUI_BUTTON_VANILLA_SPRINGS, Change.WORLD, value -> miscellaneous.vanillaSprings = value),
			this.toggle(miscellaneous.vanillaLavaLakes, RTFTranslationKeys.GUI_BUTTON_VANILLA_LAVA_LAKES, Change.WORLD, value -> miscellaneous.vanillaLavaLakes = value),
			this.toggle(miscellaneous.vanillaLavaSprings, RTFTranslationKeys.GUI_BUTTON_VANILLA_LAVA_SPRINGS, Change.WORLD, value -> miscellaneous.vanillaLavaSprings = value));

		CaveSettings caves = this.preset.caves();
		this.noiseCaves = List.of(
			this.real(caves.entranceCaveProbability, 0.0F, 1.0F, RTFTranslationKeys.GUI_SLIDER_ENTRANCE_CAVE_PROBABILITY, Change.WORLD, value -> caves.entranceCaveProbability = value),
			this.real(caves.cheeseCaveDepthOffset, 1.5625F, 10.0F, RTFTranslationKeys.GUI_SLIDER_CHEESE_CAVE_DEPTH_OFFSET, Change.WORLD, value -> caves.cheeseCaveDepthOffset = value)
				.covering(caves.cheeseCaveDepthOffset, Slider.ANY),
			this.real(caves.cheeseCaveProbability, 0.0F, 1.0F, RTFTranslationKeys.GUI_SLIDER_CHEESE_CAVE_PROBABILITY, Change.WORLD, value -> caves.cheeseCaveProbability = value),
			this.real(caves.spaghettiCaveProbability, 0.0F, 1.0F, RTFTranslationKeys.GUI_SLIDER_SPAGHETTI_CAVE_PROBABILITY, Change.WORLD, value -> caves.spaghettiCaveProbability = value),
			this.real(caves.noodleCaveProbability, 0.0F, 1.0F, RTFTranslationKeys.GUI_SLIDER_NOODLE_CAVE_PROBABILITY, Change.WORLD, value -> caves.noodleCaveProbability = value));
		this.carvers = List.of(
			this.real(caves.caveCarverProbability, 0.0F, 1.0F, RTFTranslationKeys.GUI_SLIDER_CAVE_CARVER_PROBABILITY, Change.WORLD, value -> caves.caveCarverProbability = value),
			this.real(caves.deepCaveCarverProbability, 0.0F, 1.0F, RTFTranslationKeys.GUI_SLIDER_DEEP_CAVE_CARVER_PROBABILITY, Change.WORLD,
				value -> caves.deepCaveCarverProbability = value),
			this.real(caves.ravineCarverProbability, 0.0F, 1.0F, RTFTranslationKeys.GUI_SLIDER_RAVINE_CARVER_PROBABILITY, Change.WORLD, value -> caves.ravineCarverProbability = value),
			this.toggle(caves.largeOreVeins, RTFTranslationKeys.GUI_BUTTON_LARGE_ORE_VEINS, Change.WORLD, value -> caves.largeOreVeins = value),
			this.toggle(caves.legacyCarverDistribution, RTFTranslationKeys.GUI_BUTTON_LEGACY_CARVER_DISTRIBUTION, Change.WORLD, value -> caves.legacyCarverDistribution = value),
			this.compatibility(caves));

		// Where mods with cave biomes get room below a height, low land counts as below the surface, so all of these can show on the map.
		ClimateSettings.BiomeShape biomes = this.preset.climate().biomeShape;
		this.biomeSize = this.whole(biomes.undergroundBiomeSize, ClimateSettings.BiomeShape.MIN_UNDERGROUND_SIZE, ClimateSettings.BiomeShape.MAX_UNDERGROUND_SIZE,
			RTFTranslationKeys.GUI_SLIDER_UNDERGROUND_BIOME_SIZE, Change.MAP, value -> biomes.undergroundBiomeSize = value);
		this.biomeVerticalSize = this.whole(biomes.undergroundBiomeVerticalSize, ClimateSettings.BiomeShape.UNDERGROUND_VERTICAL_SIZE.min(),
			ClimateSettings.BiomeShape.UNDERGROUND_VERTICAL_SIZE.max(), RTFTranslationKeys.GUI_SLIDER_UNDERGROUND_BIOME_VERTICAL_SIZE, Change.MAP,
			value -> biomes.undergroundBiomeVerticalSize = value);
		this.biomeCoverage = this.real(biomes.undergroundBiomeCoverage, 0.0F, 1.0F, RTFTranslationKeys.GUI_SLIDER_UNDERGROUND_BIOME_COVERAGE, Change.MAP,
			value -> biomes.undergroundBiomeCoverage = value);
		this.biomeClimateInfluence = this.real(biomes.undergroundBiomeClimateInfluence, 0.0F, 1.0F, RTFTranslationKeys.GUI_SLIDER_UNDERGROUND_BIOME_CLIMATE_INFLUENCE, Change.MAP,
			value -> biomes.undergroundBiomeClimateInfluence = value);
		this.biomeBanding = this.toggle(biomes.undergroundBiomeBanding, RTFTranslationKeys.GUI_BUTTON_UNDERGROUND_BIOME_BANDING, Change.MAP,
			value -> biomes.undergroundBiomeBanding = value);
	}

	@Override
	void show(Rows rows) {
		rows.heading(RTFTranslationKeys.GUI_SECTION_FLUIDS).add(this.fluids.toArray(AbstractWidget[]::new));
		rows.heading(RTFTranslationKeys.GUI_LABEL_NOISE_CAVES).add(this.noiseCaves.toArray(AbstractWidget[]::new));
		rows.heading(RTFTranslationKeys.GUI_LABEL_CARVERS).add(this.carvers.toArray(AbstractWidget[]::new));
		if (!HiddenSettings.hides(this.preset, RTFTranslationKeys.GUI_LABEL_UNDERGROUND_BIOMES)) rows.heading(RTFTranslationKeys.GUI_LABEL_UNDERGROUND_BIOMES);
		rows.addFor(this.preset, this.biomeSize, RTFTranslationKeys.GUI_SLIDER_UNDERGROUND_BIOME_SIZE)
			.addFor(this.preset, this.biomeVerticalSize, RTFTranslationKeys.GUI_SLIDER_UNDERGROUND_BIOME_VERTICAL_SIZE)
			.addFor(this.preset, this.biomeCoverage, RTFTranslationKeys.GUI_SLIDER_UNDERGROUND_BIOME_COVERAGE)
			.addFor(this.preset, this.biomeClimateInfluence, RTFTranslationKeys.GUI_SLIDER_UNDERGROUND_BIOME_CLIMATE_INFLUENCE)
			.addFor(this.preset, this.biomeBanding, RTFTranslationKeys.GUI_BUTTON_UNDERGROUND_BIOME_BANDING);
	}

	private CycleButton<CaveSettings.CompatibilityMode> compatibility(CaveSettings caves) {
		CycleButton<CaveSettings.CompatibilityMode> button = CycleButton.<CaveSettings.CompatibilityMode>builder(UndergroundGroup::name)
			.withInitialValue(caves.compatibilityMode)
			.withValues(Arrays.asList(CaveSettings.CompatibilityMode.values()))
			.create(-1, -1, -1, -1, Component.translatable(RTFTranslationKeys.GUI_BUTTON_CAVE_COMPATIBILITY_MODE), (changed, value) -> {
				caves.compatibilityMode = value;
				// Bounds the depth in the climate that the biome source is asked with.
				this.editor.changed(Change.MAP);
			});
		button.setTooltip(Tooltips.create(Tooltips.translationKey(RTFTranslationKeys.GUI_BUTTON_CAVE_COMPATIBILITY_MODE)));
		return button;
	}

	private static Component name(CaveSettings.CompatibilityMode mode) {
		return Component.translatable(RTFTranslationKeys.GUI_VALUE_CAVE_COMPATIBILITY_MODE + "." + mode.getSerializedName().toLowerCase(Locale.ROOT));
	}
}
