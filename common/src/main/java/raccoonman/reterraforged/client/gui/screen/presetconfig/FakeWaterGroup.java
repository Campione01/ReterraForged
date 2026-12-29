package raccoonman.reterraforged.client.gui.screen.presetconfig;

import net.minecraft.client.gui.components.CycleButton;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.client.gui.screen.presetconfig.SettingsHost.Change;
import raccoonman.reterraforged.client.gui.widget.Slider;
import raccoonman.reterraforged.data.worldgen.preset.settings.FakeWaterBiomeSettings;

/** Dry land below the sea that counts as water. */
final class FakeWaterGroup extends SettingsGroup {
	private final FoldButton fold;
	private final CycleButton<Boolean> enableFakeWaterBiomes;
	private final CycleButton<Boolean> steppeRivers;
	private final CycleButton<Boolean> badlandsOceans;
	private final Slider heightOffset;

	FakeWaterGroup(SettingsHost editor) {
		super(editor);
		this.fold = new FoldButton(editor, RTFTranslationKeys.GUI_LABEL_FAKE_WATER_BIOMES);
		FakeWaterBiomeSettings water = editor.preset().fakeWaterBiomes();
		this.enableFakeWaterBiomes = this.toggle(water.enableFakeWaterBiomes, RTFTranslationKeys.GUI_BUTTON_ENABLE_FAKE_WATER_BIOMES, Change.MAP,
			value -> {
				water.enableFakeWaterBiomes = value;
				this.useWhatActs(value);
			});
		this.steppeRivers = this.toggle(water.steppeBelowSeaLevelRiverBiomes, RTFTranslationKeys.GUI_BUTTON_STEPPE_FAKE_RIVERS, Change.MAP,
			value -> water.steppeBelowSeaLevelRiverBiomes = value);
		this.badlandsOceans = this.toggle(water.badlandsBelowSeaLevelOceanBiomes, RTFTranslationKeys.GUI_BUTTON_BADLANDS_FAKE_OCEANS, Change.MAP,
			value -> water.badlandsBelowSeaLevelOceanBiomes = value);
		this.heightOffset = this.real(water.heightOffset, 0.0F, 0.05F, RTFTranslationKeys.GUI_SLIDER_FAKE_WATER_HEIGHT_OFFSET, Change.MAP, value -> water.heightOffset = value);
		this.useWhatActs(water.enableFakeWaterBiomes);
	}

	private void useWhatActs(boolean enabled) {
		this.steppeRivers.active = this.badlandsOceans.active = this.heightOffset.active = enabled;
	}

	@Override
	void show(Rows rows) {
		if (rows.unfolded(this.fold)) rows.add(this.enableFakeWaterBiomes, this.steppeRivers, this.badlandsOceans, this.heightOffset);
	}
}
