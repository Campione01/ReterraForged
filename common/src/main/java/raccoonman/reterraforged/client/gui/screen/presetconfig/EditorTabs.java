package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.util.function.Consumer;

import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.tabs.Tab;
import net.minecraft.client.gui.components.tabs.TabManager;
import net.minecraft.client.gui.components.tabs.TabNavigationBar;

/** The game's own row of tabs, as wide as {@link EditorLayout} says. */
final class EditorTabs {
	private final TabManager manager;
	private final TabNavigationBar bar;

	/** @param opened told of every other tab the player opens, not of the first one */
	EditorTabs(EditorTab open, EditorLayout layout, Consumer<EditorTab> opened) {
		this.manager = new TabManager(widget -> { }, widget -> { }) {
			@Override
			public void setCurrentTab(Tab tab, boolean sound) {
				Tab before = this.getCurrentTab();
				super.setCurrentTab(tab, sound);
				if (before != null && before != tab) opened.accept((EditorTab) tab);
			}
		};
		this.bar = TabNavigationBar.builder(this.manager, layout.screenWidth()).addTabs(EditorTab.values()).build();
		this.manager.setCurrentTab(open, false);
		this.bar.arrangeElements();
		// The bar never makes itself wider than 400.
		int x = layout.tabX();
		for (var child : this.bar.children()) {
			var button = (AbstractWidget) child;
			button.setX(x);
			button.setWidth(layout.tabWidth());
			x += layout.tabWidth();
		}
	}

	TabNavigationBar bar() {
		return this.bar;
	}

	void setLocked(boolean locked) {
		for (var button : this.bar.children()) ((AbstractWidget) button).active = !locked;
	}
}
