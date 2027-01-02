package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.util.List;
import java.util.function.DoubleSupplier;

import it.unimi.dsi.fastutil.floats.FloatConsumer;
import net.minecraft.client.gui.components.CycleButton;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.client.gui.screen.presetconfig.SettingsHost.Change;
import raccoonman.reterraforged.client.gui.widget.Slider;
import raccoonman.reterraforged.data.worldgen.preset.settings.StratovolcanoSettings;

/** The large volcanoes, beside those of the volcano landform. */
final class StratovolcanoGroup extends SettingsGroup {
	private static final int STEPS_TO_ONE = 20;

	private final SwitchedSection section;

	StratovolcanoGroup(SettingsHost editor) {
		super(editor);
		StratovolcanoSettings volcano = editor.preset().terrain().stratovolcano;
		CycleButton<Boolean> enabled = this.toggle(volcano.enabled, RTFTranslationKeys.GUI_STRATOVOLCANO_ENABLED, Change.MAP, value -> {
			volcano.enabled = value;
			this.useWhatActs();
		});
		this.section = new SwitchedSection(editor, RTFTranslationKeys.GUI_SECTION_STRATOVOLCANO, enabled, List.of(
			this.share(() -> volcano.chance, 100, RTFTranslationKeys.GUI_STRATOVOLCANO_CHANCE, value -> volcano.chance = value),
			this.share(() -> volcano.oceanicChance, 50, RTFTranslationKeys.GUI_STRATOVOLCANO_OCEANIC_CHANCE, value -> volcano.oceanicChance = value),
			this.share(() -> volcano.activeCraterChance, STEPS_TO_ONE, RTFTranslationKeys.GUI_STRATOVOLCANO_ACTIVE_CRATER_CHANCE, value -> volcano.activeCraterChance = value),
			this.share(() -> volcano.radialErosion, STEPS_TO_ONE, RTFTranslationKeys.GUI_STRATOVOLCANO_RADIAL_EROSION, value -> volcano.radialErosion = value),
			this.share(() -> volcano.parasiticCones, STEPS_TO_ONE, RTFTranslationKeys.GUI_STRATOVOLCANO_PARASITIC_CONES, value -> volcano.parasiticCones = value),
			this.share(() -> volcano.remnantRangeChance, STEPS_TO_ONE, RTFTranslationKeys.GUI_STRATOVOLCANO_REMNANT_RANGE_CHANCE, value -> volcano.remnantRangeChance = value),
			this.hundredths(() -> volcano.footprintScale, StratovolcanoSettings.MIN_FOOTPRINT_SCALE, StratovolcanoSettings.MAX_FOOTPRINT_SCALE, STEPS_TO_ONE,
				RTFTranslationKeys.GUI_STRATOVOLCANO_FOOTPRINT_SCALE, Change.MAP, value -> volcano.footprintScale = value),
			this.hundredths(() -> volcano.heightScale, StratovolcanoSettings.MIN_HEIGHT_SCALE, StratovolcanoSettings.MAX_HEIGHT_SCALE, STEPS_TO_ONE,
				RTFTranslationKeys.GUI_STRATOVOLCANO_HEIGHT_SCALE, Change.MAP, value -> volcano.heightScale = value)));
		this.useWhatActs();
	}

	private Slider share(DoubleSupplier setting, int stepsToOne, String name, FloatConsumer write) {
		return this.hundredths(setting, 0.0F, 1.0F, stepsToOne, name, Change.MAP, write);
	}

	private void useWhatActs() {
		this.section.use(this.editor.preset().terrain().stratovolcano.enabled);
	}

	@Override
	void show(Rows rows) {
		this.section.show(rows);
	}
}
