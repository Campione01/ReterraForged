package raccoonman.reterraforged.client.gui.screen.presetconfig;

import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;

/** Which Done a preset gets: a REALISTIC one is published with its computed result, every other one without. */
final class DoneRouting {
	private DoneRouting() {
	}

	/** Both keep the editor open; the publication closes it once the datapack is loaded. */
	static void done(Preset preset, Runnable plain, Runnable realistic) {
		if (preset.rivers().hydrologyMode == HydrologyMode.REALISTIC) realistic.run();
		else plain.run();
	}
}
