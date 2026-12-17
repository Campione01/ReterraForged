package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.io.IOException;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;

/** Which Done a preset gets: REALISTIC presets publish through the transaction, every other preset keeps applyPreset alone. */
final class DoneRouting {
	private DoneRouting() {
	}

	/**
	 * Returns whether the editor closes now. Closing after Done saves the preset, so a legacy apply that fails keeps the editor open
	 * with the edits unsaved and hands the failure to {@code failed}.
	 */
	static boolean done(Preset preset, LegacyDone legacy, Consumer<Exception> failed, BooleanSupplier realistic) {
		if (preset.rivers().hydrologyMode != HydrologyMode.REALISTIC) {
			try {
				legacy.apply();
			} catch (IOException | RuntimeException failure) {
				failed.accept(failure);
				return false;
			}
			return true;
		}
		return realistic.getAsBoolean();
	}

	interface LegacyDone {
		void apply() throws IOException;
	}
}
