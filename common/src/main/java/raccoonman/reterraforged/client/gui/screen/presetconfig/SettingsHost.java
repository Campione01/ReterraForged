package raccoonman.reterraforged.client.gui.screen.presetconfig;

import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;

/** What a group of settings needs of the editor it stands in. Client thread. */
interface SettingsHost {
	/** What a changed setting changes besides the preset. */
	enum Change {
		/** The land the map shows, and with it what a computation starts from. */
		MAP,
		/** What a computation starts from, and nothing the map shows. */
		COMPUTATION,
		/** Only the world that will be made. */
		WORLD
	}

	/** The preset being edited; the same one as long as its groups are in use. */
	Preset preset();

	/** Called after a setting has been written. */
	void changed(Change what);

	/** The groups show other rows than before. */
	void showRows();

	/** Scrolls so far that the settings of this landform, which has just been opened, are to be seen. */
	default void reveal(LandformRow landform) {
	}

	/** The same for the rows of this button, which have just been shown below it. */
	default void reveal(FoldButton fold) {
	}

	/** What the player has unfolded; it outlives the groups. */
	Folds folds();

	/** The layout the rows stand in; asked whenever they are shown. */
	EditorLayout layout();

	/** Whether {@link SettingsGroup#biomeMods()} has an answer has changed. {@code arrived}: it had none because the mods were not read yet. */
	default void biomeModsChanged(boolean arrived) {
	}

	/** Leaves the settings for the page that looks for every biome in a world of this preset. */
	default void checkBiomes() {
	}
}
