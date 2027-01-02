package raccoonman.reterraforged.client.gui.screen.presetconfig;

import org.jetbrains.annotations.Nullable;

import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.network.chat.Component;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.client.gui.screen.presetconfig.SettingsHost.Change;
import raccoonman.reterraforged.client.gui.widget.Slider;
import raccoonman.reterraforged.data.worldgen.preset.settings.BiomeSettings;
import raccoonman.reterraforged.data.worldgen.preset.settings.MiscellaneousSettings;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.world.worldgen.biome.territory.BiomeOverview;

/** How RTF shares the land out among the biome mods: one switch, the size of everything, the mods, and what becomes of the mountains. */
final class BiomeGroup extends SettingsGroup {
	private final Preset preset;
	private final CycleButton<Boolean> distribution;
	private final Slider overallSize;
	private final Slider mountainBiomeUsage;
	private final Slider volcanoBiomeUsage;
	private final CycleButton<Boolean> customBiomeFeatures;
	private final Button check;
	/** Null until they have been read, and with the game's biomes alone. */
	@Nullable
	private BiomeModRows mods;

	BiomeGroup(SettingsHost editor) {
		super(editor);
		this.preset = editor.preset();
		BiomeSettings settings = this.preset.biomes();
		MiscellaneousSettings miscellaneous = this.preset.miscellaneous();
		this.distribution = PresetWidgets.createToggle(settings.enabled, RTFTranslationKeys.GUI_BUTTON_BIOME_DISTRIBUTION, (button, value) -> {
			settings.enabled = value;
			editor.showRows();
			editor.biomeModsChanged(false);
			editor.changed(Change.MAP);
		});
		this.overallSize = BiomeModRows.percentSlider(BiomeSettings.SIZE_PERCENT, RTFTranslationKeys.GUI_SLIDER_BIOME_OVERALL_SIZE, () -> settings.sizePercent, percent -> {
			settings.sizePercent = percent;
			editor.changed(Change.MAP);
		});
		this.mountainBiomeUsage = this.real(miscellaneous.mountainBiomeUsage, 0.0F, 1.0F, RTFTranslationKeys.GUI_SLIDER_MOUNTAIN_BIOME_USAGE, Change.MAP,
			value -> miscellaneous.mountainBiomeUsage = value);
		this.volcanoBiomeUsage = this.real(miscellaneous.volcanoBiomeUsage, 0.0F, 1.0F, RTFTranslationKeys.GUI_SLIDER_VOLCANO_BIOME_USAGE, Change.MAP,
			value -> miscellaneous.volcanoBiomeUsage = value);
		this.customBiomeFeatures = this.toggle(miscellaneous.customBiomeFeatures, RTFTranslationKeys.GUI_BUTTON_CUSTOM_BIOME_FEATURES, Change.WORLD,
			value -> miscellaneous.customBiomeFeatures = value);
		this.check = Button.builder(Component.translatable(RTFTranslationKeys.GUI_AUDIT_OPEN), button -> editor.checkBiomes()).build();
	}

	/** @param overview null where the biomes of the mods cannot be read, which leaves the switch and the size */
	void readMods(@Nullable BiomeOverview overview, Font font) {
		if (this.mods != null || overview == null || overview.mods().size() <= 1) return;
		this.mods = new BiomeModRows(this.preset, overview, font, this.editor::showRows, () -> this.editor.changed(Change.MAP));
		this.editor.showRows();
		if (this.biomeMods() != null) this.editor.biomeModsChanged(true);
	}

	@Override
	void show(Rows rows) {
		rows.add(this.distribution);
		if (this.preset.biomes().enabled) {
			rows.add(this.overallSize);
			if (this.mods != null) rows.add(this.mods.rows());
		}
		rows.addFor(this.preset, this.mountainBiomeUsage, RTFTranslationKeys.GUI_SLIDER_MOUNTAIN_BIOME_USAGE)
			.addFor(this.preset, this.volcanoBiomeUsage, RTFTranslationKeys.GUI_SLIDER_VOLCANO_BIOME_USAGE)
			.add(this.customBiomeFeatures, this.check);
	}

	@Override
	@Nullable
	BiomeModMap.Source biomeMods() {
		return this.mods != null && this.preset.managesBiomes() ? this.mods.mapSource() : null;
	}

	@Override
	void biomeModsShown(boolean shown) {
		if (this.mods != null) this.mods.showSwatches(shown);
	}
}
