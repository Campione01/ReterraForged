package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.util.List;

import net.minecraft.client.gui.components.CycleButton;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.client.gui.screen.presetconfig.SettingsHost.Change;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.RiverSettings;

/** Which rivers the world gets: RTF's own ones or computed ones. */
final class HydrologyModeGroup extends SettingsGroup {
	private final RiverSettings rivers;
	private final CycleButton<HydrologyMode> mode;

	/** @param modeChanged called after the mode has been written; the editor has other controls then */
	HydrologyModeGroup(SettingsHost editor, Runnable modeChanged) {
		super(editor);
		this.rivers = editor.preset().rivers();
		this.mode = PresetWidgets.createEnumCycle(List.of(HydrologyMode.values()), this.rivers.hydrologyMode, RTFTranslationKeys.GUI_BUTTON_HYDROLOGY_MODE, (button, value) -> {
			this.rivers.hydrologyMode = value;
			editor.changed(Change.MAP);
			modeChanged.run();
		});
	}

	@Override
	void show(Rows rows) {
		rows.heading(RTFTranslationKeys.GUI_LABEL_REALISTIC).add(this.mode);
	}
}
