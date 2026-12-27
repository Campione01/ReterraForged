package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.util.HashSet;
import java.util.Set;

import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;

/** Which settings of the editor the player has unfolded, by the translation key of their name. All are folded at first; another preset keeps it. */
final class Folds {
	private final Set<String> open = new HashSet<>();

	boolean isOpen(String name) {
		return this.open.contains(name);
	}

	void set(String name, boolean open) {
		if (open) this.open.add(name);
		else this.open.remove(name);
	}

	/** The sign in front of a name that can be unfolded. */
	static MutableComponent sign(boolean open) {
		return Component.literal(open ? "\u25BE" : "\u25B8");
	}
}
