package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.util.ArrayList;
import java.util.List;

import net.minecraft.client.gui.components.AbstractWidget;
import raccoonman.reterraforged.client.gui.widget.WidgetList;

/** A folded part of a tab about one thing in the world: the switch for it, and its settings, which act only while it is on. */
final class SwitchedSection {
	private final FoldButton fold;
	private final List<AbstractWidget> settings;
	private final List<WidgetList.Entry<AbstractWidget>> rows = new ArrayList<>();

	/** @param name the translation key on the button that unfolds it */
	SwitchedSection(SettingsHost editor, String name, AbstractWidget enabled, List<AbstractWidget> settings) {
		this.fold = new FoldButton(editor, name);
		this.settings = settings;
		this.rows.add(new Row(editor, enabled));
		settings.forEach(setting -> this.rows.add(new Row(editor, setting)));
	}

	void show(SettingsGroup.Rows rows) {
		if (rows.unfolded(this.fold)) rows.add(this.rows);
	}

	void use(boolean enabled) {
		this.settings.forEach(setting -> setting.active = enabled);
	}

	private static final class Row extends IndentedRow {
		private final SettingsHost editor;

		private Row(SettingsHost editor, AbstractWidget widget) {
			super(widget);
			this.editor = editor;
		}

		@Override
		protected int indent() {
			return this.editor.layout().foldIndent();
		}

		@Override
		protected int rowHeight(int usual) {
			return this.editor.layout().foldRowPitch();
		}
	}
}
