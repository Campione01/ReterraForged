package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.util.List;

import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.CycleButton;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.client.gui.screen.presetconfig.SettingsHost.Change;
import raccoonman.reterraforged.client.gui.widget.Slider;
import raccoonman.reterraforged.data.worldgen.preset.settings.IslandGenerationMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.IslandSettings;

/** The archipelagos. */
final class IslandGroup extends SettingsGroup {
	private final IslandSettings island;
	private final CycleButton<Boolean> enableArchipelago;
	private final CycleButton<IslandGenerationMode> generationMode;
	private final Slider mushroomIslandChance;
	private final List<Slider> sliders;

	IslandGroup(SettingsHost editor) {
		super(editor);
		IslandSettings island = this.island = editor.preset().island();
		this.enableArchipelago = this.toggle(island.enableArchipelago, RTFTranslationKeys.GUI_BUTTON_ENABLE_ARCHIPELAGO, Change.MAP, value -> {
			island.enableArchipelago = value;
			this.useWhatActs();
		});
		this.generationMode = this.choice(List.of(IslandGenerationMode.ENHANCED, IslandGenerationMode.LEGACY), island.generationMode,
			RTFTranslationKeys.GUI_BUTTON_ISLAND_GENERATION_MODE, Change.MAP, value -> {
				island.generationMode = value;
				this.useWhatActs();
			});
		this.mushroomIslandChance = this.real(island.mushroomIslandChance, 0.0F, 1.0F, RTFTranslationKeys.GUI_SLIDER_MUSHROOM_ISLAND_CHANCE, Change.MAP,
			value -> island.mushroomIslandChance = value);
		this.sliders = List.of(
			this.real(island.islandDensity, 0.0F, 1.0F, RTFTranslationKeys.GUI_SLIDER_ISLAND_DENSITY, Change.MAP, value -> island.islandDensity = value),
			this.real(island.islandSize, 50.0F, 500.0F, RTFTranslationKeys.GUI_SLIDER_ISLAND_SIZE, Change.MAP, value -> island.islandSize = value).covering(island.islandSize, 1),
			this.real(island.islandHeight, 0.1F, 1.0F, RTFTranslationKeys.GUI_SLIDER_ISLAND_HEIGHT, Change.MAP, value -> island.islandHeight = value).covering(island.islandHeight, 0),
			this.real(island.islandBaseScale, 0.1F, 2.0F, RTFTranslationKeys.GUI_SLIDER_ISLAND_BASE_SCALE, Change.MAP, value -> island.islandBaseScale = value).covering(island.islandBaseScale, 0),
			this.real(island.islandVerticalScale, 0.1F, 3.0F, RTFTranslationKeys.GUI_SLIDER_ISLAND_VERTICAL_SCALE, Change.MAP, value -> island.islandVerticalScale = value)
				.covering(island.islandVerticalScale, 0),
			this.real(island.islandHorizontalScale, 0.1F, 3.0F, RTFTranslationKeys.GUI_SLIDER_ISLAND_HORIZONTAL_SCALE, Change.MAP, value -> island.islandHorizontalScale = value),
			this.real(island.mountainChance, 0.0F, 1.0F, RTFTranslationKeys.GUI_SLIDER_ISLAND_MOUNTAIN_CHANCE, Change.MAP, value -> island.mountainChance = value),
			this.real(island.volcanoChance, 0.0F, 1.0F, RTFTranslationKeys.GUI_SLIDER_ISLAND_VOLCANO_CHANCE, Change.MAP, value -> island.volcanoChance = value),
			this.real(island.offshoreDepth, 0.1F, 1.0F, RTFTranslationKeys.GUI_SLIDER_ISLAND_OFFSHORE_DEPTH, Change.MAP, value -> island.offshoreDepth = value).covering(island.offshoreDepth, 0),
			this.real(island.beachWidth, 0.05F, 0.45F, RTFTranslationKeys.GUI_SLIDER_ISLAND_BEACH_WIDTH, Change.MAP, value -> island.beachWidth = value),
			this.real(island.beachCoverage, 0.0F, 1.0F, RTFTranslationKeys.GUI_SLIDER_ISLAND_BEACH_COVERAGE, Change.MAP, value -> island.beachCoverage = value));
		this.useWhatActs();
	}

	@Override
	void show(Rows rows) {
		rows.heading(RTFTranslationKeys.GUI_LABEL_ISLAND).add(this.enableArchipelago, this.generationMode, this.mushroomIslandChance).add(this.sliders.toArray(AbstractWidget[]::new));
	}

	private void useWhatActs() {
		boolean on = this.island.enableArchipelago;
		this.generationMode.active = on;
		this.mushroomIslandChance.active = on && this.island.generationMode == IslandGenerationMode.ENHANCED;
		this.sliders.forEach(slider -> slider.active = on);
	}
}
