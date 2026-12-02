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
		int index = this.ordinal() - 1;
		return index >= 0 ? Optional.of(values()[index]) : Optional.empty();
	}

	public Optional<PresetEditorRoute> next() {
		int index = this.ordinal() + 1;
		PresetEditorRoute[] routes = values();
		return index < routes.length ? Optional.of(routes[index]) : Optional.empty();
	}
}
