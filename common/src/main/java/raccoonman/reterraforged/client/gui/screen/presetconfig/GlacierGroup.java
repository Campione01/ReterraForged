package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.util.List;
import java.util.function.DoubleSupplier;

import it.unimi.dsi.fastutil.floats.FloatConsumer;
import net.minecraft.client.gui.components.CycleButton;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.client.gui.screen.presetconfig.SettingsHost.Change;
import raccoonman.reterraforged.client.gui.widget.Slider;
import raccoonman.reterraforged.data.worldgen.preset.settings.GlacierSettings;

/** The valley glaciers, which only a computation makes. */
final class GlacierGroup extends SettingsGroup {
	private static final int STEPS_TO_ONE = 20;

	private final SwitchedSection section;

	GlacierGroup(SettingsHost editor) {
		super(editor);
		GlacierSettings glaciers = editor.preset().glaciers();
		CycleButton<Boolean> enabled = this.toggle(glaciers.enabled, RTFTranslationKeys.GUI_GLACIERS_ENABLED, Change.COMPUTATION, value -> {
			glaciers.enabled = value;
			this.useWhatActs();
		});
		this.section = new SwitchedSection(editor, RTFTranslationKeys.GUI_SECTION_GLACIERS, enabled, List.of(
			this.whole(glaciers.count, GlacierSettings.MIN_COUNT, GlacierSettings.MAX_COUNT, RTFTranslationKeys.GUI_GLACIERS_COUNT, Change.COMPUTATION, value -> glaciers.count = value),
			this.share(() -> glaciers.reach, RTFTranslationKeys.GUI_GLACIERS_REACH, value -> glaciers.reach = value),
			this.share(() -> glaciers.thickness, RTFTranslationKeys.GUI_GLACIERS_THICKNESS, value -> glaciers.thickness = value),
			this.share(() -> glaciers.cold, RTFTranslationKeys.GUI_GLACIERS_COLD, value -> glaciers.cold = value),
			this.share(() -> glaciers.crevasses, RTFTranslationKeys.GUI_GLACIERS_CREVASSES, value -> glaciers.crevasses = value),
			this.hundredths(() -> glaciers.mountains, GlacierSettings.MIN_MOUNTAINS, GlacierSettings.MAX_MOUNTAINS, STEPS_TO_ONE, RTFTranslationKeys.GUI_GLACIERS_MOUNTAINS,
				Change.COMPUTATION, value -> glaciers.mountains = value),
			this.toggle(glaciers.tunnels, RTFTranslationKeys.GUI_GLACIERS_TUNNELS, Change.COMPUTATION, value -> glaciers.tunnels = value),
			this.toggle(glaciers.meltwater, RTFTranslationKeys.GUI_GLACIERS_MELTWATER, Change.COMPUTATION, value -> glaciers.meltwater = value)));
		this.useWhatActs();
	}

	private Slider share(DoubleSupplier setting, String name, FloatConsumer write) {
		return this.hundredths(setting, 0.0F, 1.0F, STEPS_TO_ONE, name, Change.COMPUTATION, write);
	}

	private void useWhatActs() {
		this.section.use(this.editor.preset().glaciers().enabled);
	}

	@Override
	void show(Rows rows) {
		this.section.show(rows);
	}
}
