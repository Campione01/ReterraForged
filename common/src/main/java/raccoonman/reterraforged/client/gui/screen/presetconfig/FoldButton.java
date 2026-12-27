package raccoonman.reterraforged.client.gui.screen.presetconfig;

import net.minecraft.client.gui.components.Button;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;

/** Unfolds the settings that belong to its name, and folds them again. */
final class FoldButton extends Button {
	private final SettingsHost editor;
	private final String name;

	FoldButton(SettingsHost editor, String name) {
		super(-1, -1, -1, -1, CommonComponents.EMPTY, button -> ((FoldButton) button).toggle(), DEFAULT_NARRATION);
		this.editor = editor;
		this.name = name;
		this.update();
	}

	private void toggle() {
		this.editor.folds().set(this.name, !this.isOpen());
		this.editor.showRows();
		if (this.isOpen()) this.editor.reveal(this);
	}

	/** The translation key of the name. */
	String name() {
		return this.name;
	}

	boolean isOpen() {
		return this.editor.folds().isOpen(this.name);
	}

	void update() {
		this.setMessage(Folds.sign(this.isOpen()).append(" ").append(Component.translatable(this.name)));
	}
}
