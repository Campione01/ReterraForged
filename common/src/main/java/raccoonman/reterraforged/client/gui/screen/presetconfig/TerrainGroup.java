package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.util.List;

import net.minecraft.client.gui.components.CycleButton;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.client.gui.screen.presetconfig.SettingsHost.Change;
import raccoonman.reterraforged.client.gui.widget.Slider;
import raccoonman.reterraforged.client.gui.widget.ValueButton;
import raccoonman.reterraforged.data.worldgen.preset.settings.TerrainSettings;
import raccoonman.reterraforged.data.worldgen.preset.settings.TerrainSettings.Terrain;

/** What all land has in common, and the nine landforms. */
final class TerrainGroup extends SettingsGroup {
	private static final int WEIGHT_STEPS_TO_ONE = 20;

	private final ValueButton<Integer> terrainSeedOffset;
	private final Slider terrainRegionSize;
	private final Slider globalVerticalScale;
	private final Slider globalHorizontalScale;
	private final CycleButton<Boolean> fancyMountains;
	private final CycleButton<Boolean> legacyMountainScaling;
	private final CycleButton<Boolean> crossFadeRegionBorders;
	private final CycleButton<Boolean> extendedRelief;
	private final Slider regionalMountainVariation;
	private final CycleButton<Boolean> subOctaveDetail;
	private final List<LandformRow> landforms;

	TerrainGroup(SettingsHost editor) {
		super(editor);
		TerrainSettings terrain = editor.preset().terrain();
		TerrainSettings.General general = terrain.general;
		this.terrainSeedOffset = this.seed(general.terrainSeedOffset, RTFTranslationKeys.GUI_BUTTON_TERRAIN_SEED_OFFSET, value -> general.terrainSeedOffset = value);
		this.terrainRegionSize = this.whole(general.terrainRegionSize, 125, 5000, RTFTranslationKeys.GUI_SLIDER_TERRAIN_REGION_SIZE, Change.MAP,
			value -> general.terrainRegionSize = value).covering(general.terrainRegionSize, 1);
		this.globalVerticalScale = this.real(general.globalVerticalScale, 0.01F, 1.0F, RTFTranslationKeys.GUI_SLIDER_GLOBAL_VERTICAL_SCALE, Change.MAP,
			value -> general.globalVerticalScale = value).covering(general.globalVerticalScale, 0);
		this.globalHorizontalScale = this.real(general.globalHorizontalScale, 0.01F, 5.0F, RTFTranslationKeys.GUI_SLIDER_GLOBAL_HORIZONTAL_SCALE, Change.MAP,
			value -> general.globalHorizontalScale = value);
		this.fancyMountains = this.toggle(general.fancyMountains, RTFTranslationKeys.GUI_BUTTON_FANCY_MOUNTAINS, Change.MAP, value -> general.fancyMountains = value);
		this.legacyMountainScaling = this.toggle(general.legacyMountainScaling, RTFTranslationKeys.GUI_BUTTON_LEGACY_MOUNTAIN_SCALING, Change.MAP,
			value -> general.legacyMountainScaling = value);
		this.crossFadeRegionBorders = this.toggle(general.crossFadeRegionBorders, RTFTranslationKeys.GUI_BUTTON_CROSS_FADE_REGION_BORDERS, Change.MAP,
			value -> general.crossFadeRegionBorders = value);
		this.extendedRelief = this.toggle(general.extendedRelief, RTFTranslationKeys.GUI_BUTTON_EXTENDED_RELIEF, Change.MAP, value -> general.extendedRelief = value);
		this.regionalMountainVariation = this.real(general.regionalMountainVariation, 0.0F, 1.0F, RTFTranslationKeys.GUI_SLIDER_REGIONAL_MOUNTAIN_VARIATION, Change.MAP,
			value -> general.regionalMountainVariation = value);
		this.subOctaveDetail = this.toggle(terrain.subOctaveDetail, RTFTranslationKeys.GUI_TERRAIN_SUB_OCTAVE_DETAIL, Change.MAP, value -> terrain.subOctaveDetail = value);
		this.landforms = List.of(
			this.landform(RTFTranslationKeys.GUI_LABEL_STEPPE, terrain.steppe),
			this.landform(RTFTranslationKeys.GUI_LABEL_PLAINS, terrain.plains),
			this.landform(RTFTranslationKeys.GUI_LABEL_HILLS, terrain.hills),
			this.landform(RTFTranslationKeys.GUI_LABEL_DALES, terrain.dales),
			this.landform(RTFTranslationKeys.GUI_LABEL_PLATEAU, terrain.plateau),
			this.landform(RTFTranslationKeys.GUI_LABEL_BADLANDS, terrain.badlands),
			this.landform(RTFTranslationKeys.GUI_LABEL_TORRIDONIAN, terrain.torridonian),
			this.landform(RTFTranslationKeys.GUI_LABEL_MOUNTAINS, terrain.mountains),
			this.landform(RTFTranslationKeys.GUI_LABEL_VOLCANO, terrain.volcano));
	}

	private LandformRow landform(String name, Terrain terrain) {
		return new LandformRow(this.editor, name, () -> terrain.weight, () -> this.openOrClose(name), List.of(
			this.stepped(() -> terrain.weight, 0.0F, 10.0F, WEIGHT_STEPS_TO_ONE, RTFTranslationKeys.GUI_SLIDER_TERRAIN_WEIGHT, Change.MAP, value -> terrain.weight = value),
			this.real(terrain.baseScale, 0.0F, 2.0F, RTFTranslationKeys.GUI_SLIDER_TERRAIN_BASE_SCALE, Change.MAP, value -> terrain.baseScale = value),
			this.real(terrain.verticalScale, 0.0F, 10.0F, RTFTranslationKeys.GUI_SLIDER_TERRAIN_VERTICAL_SCALE, Change.MAP, value -> terrain.verticalScale = value),
			this.real(terrain.horizontalScale, Terrain.MIN_HORIZONTAL_SCALE, 10.0F, RTFTranslationKeys.GUI_SLIDER_TERRAIN_HORIZONTAL_SCALE, Change.MAP,
				value -> terrain.horizontalScale = value)));
	}

	// One landform at most is open.
	private void openOrClose(String name) {
		boolean open = !this.editor.folds().isOpen(name);
		this.landforms.forEach(row -> this.editor.folds().set(row.name(), false));
		this.editor.folds().set(name, open);
		this.editor.showRows();
		this.landforms.stream().filter(LandformRow::isOpen).forEach(this.editor::reveal);
	}

	@Override
	void show(Rows rows) {
		rows.heading(RTFTranslationKeys.GUI_LABEL_GENERAL)
			.add(this.terrainSeedOffset, this.terrainRegionSize, this.globalVerticalScale, this.globalHorizontalScale, this.fancyMountains, this.legacyMountainScaling,
				this.crossFadeRegionBorders, this.extendedRelief, this.regionalMountainVariation, this.subOctaveDetail);
		rows.heading(RTFTranslationKeys.GUI_SECTION_TERRAIN_TYPES);
		for (LandformRow landform : this.landforms) {
			rows.add(List.of(landform));
			if (landform.isOpen()) rows.add(landform.details());
		}
	}
}
