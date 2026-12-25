package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.io.IOException;
import java.util.function.BooleanSupplier;

import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;

/** Which Done a preset gets: REALISTIC presets publish through the transaction, every other preset keeps applyPreset alone. */
final class DoneRouting {
	private DoneRouting() {
	}

	/** Returns whether the editor closes now. */
	static boolean done(Preset preset, LegacyDone legacy, BooleanSupplier realistic) {
		if (preset.rivers().hydrologyMode != HydrologyMode.REALISTIC) {
			try {
				legacy.apply();
			} catch (IOException e) {
				e.printStackTrace();
			}
			return true;
		}
		return realistic.getAsBoolean();
	}

	interface LegacyDone {
		void apply() throws IOException;
	}
}
