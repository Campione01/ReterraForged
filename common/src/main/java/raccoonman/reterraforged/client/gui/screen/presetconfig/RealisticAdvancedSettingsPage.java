package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.util.Optional;

import net.minecraft.network.chat.Component;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.client.gui.screen.page.LinkedPageScreen.Page;
import raccoonman.reterraforged.client.gui.screen.presetconfig.PresetListPage.PresetEntry;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialSettingCatalog;

/**
 * The advanced REALISTIC page after the main one: the catalog's Advanced shaping fields, Sediment, Meander Activity, History and
 * Channel Density, then its Preparation section. It keeps the main page's mode switch, footer action and locking while a
 * calculation runs.
 */
final class RealisticAdvancedSettingsPage extends RealisticHydrologySettingsPage {
	RealisticAdvancedSettingsPage(PresetConfigScreen screen, PresetEntry preset) {
		super(screen, preset);
	}

	@Override
	public Component title() {
		return Component.translatable(RTFTranslationKeys.GUI_REALISTIC_ADVANCED_TITLE);
	}

	@Override
	protected void addSettings(Preset preset) {
		this.left.addWidget(PresetWidgets.createLabel(RTFTranslationKeys.GUI_LABEL_FLUVIAL_EVOLUTION));
		this.addRound6(FluvialSettingCatalog.Page.ADVANCED, FluvialSettingCatalog.Section.NONE, preset);
		this.left.addWidget(PresetWidgets.createLabel(RTFTranslationKeys.GUI_LABEL_FLUVIAL_PREPARATION));
		this.addRound6(FluvialSettingCatalog.Page.ADVANCED, FluvialSettingCatalog.Section.PREPARATION, preset);
	}

	@Override
	public Optional<Page> previous() {
		return this.previous(PresetEditorRoute.REALISTIC_ADVANCED);
	}

	@Override
	public Optional<Page> next() {
		return this.next(PresetEditorRoute.REALISTIC_ADVANCED);
	}
}
