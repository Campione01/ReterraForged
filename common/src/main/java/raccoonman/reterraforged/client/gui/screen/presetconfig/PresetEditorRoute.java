package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.util.Optional;

public enum PresetEditorRoute {
	WORLD,
	SURFACE,
	CAVE,
	CLIMATE,
	TERRAIN,
	FAKE_WATER,
	ISLAND,
	RIVER,
	REALISTIC,
	REALISTIC_ADVANCED,
	FILTER,
	STRUCTURE,
	MISCELLANEOUS;

	public Optional<PresetEditorRoute> previous() {
		return this.step(-1);
	}

	public Optional<PresetEditorRoute> next() {
		return this.step(1);
	}

	private Optional<PresetEditorRoute> step(int direction) {
		PresetEditorRoute[] routes = values();
		for (int index = this.ordinal() + direction; index >= 0 && index < routes.length; index += direction) {
			if (!HiddenSettings.hides(routes[index])) return Optional.of(routes[index]);
		}
		return Optional.empty();
	}
}
