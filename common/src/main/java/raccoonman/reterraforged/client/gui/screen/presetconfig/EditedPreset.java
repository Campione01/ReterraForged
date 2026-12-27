package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.util.function.UnaryOperator;

import net.minecraft.network.chat.Component;
import raccoonman.reterraforged.client.gui.screen.presetconfig.PresetListPage.PresetEntry;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;

/**
 * The preset in the editor. A preset RTF ships is never written to: the settings change a copy in memory, which takes the place of the
 * shipped one as soon as it differs from it and gets its file when it is saved.
 */
final class EditedPreset {
	private final PresetEntry chosen;
	private final PresetEntry working;

	/** @param copyName gives the copy of a shipped preset its name, from that of the shipped one */
	EditedPreset(PresetEntry chosen, UnaryOperator<String> copyName) {
		this.chosen = chosen;
		this.working = chosen.isBuiltin()
			? new PresetEntry(Component.literal(copyName.apply(chosen.getName().getString())), chosen.getPreset().copy(), false, (button) -> { }) : chosen;
	}

	/** What the settings read and write. The same object as long as this preset is edited. */
	Preset preset() {
		return this.working.getPreset();
	}

	/** The entry that is there without this editor: a copy counts once it has a file. */
	PresetEntry stored() {
		return this.working.file() == null ? this.chosen : this.working;
	}

	/** The entry the player works on: the chosen one, or the copy that has taken its place. Compares the whole preset for a shipped one. */
	PresetEntry entry() {
		return this.working == this.chosen || this.working.file() == null && !this.working.isDirty() ? this.chosen : this.working;
	}
}
