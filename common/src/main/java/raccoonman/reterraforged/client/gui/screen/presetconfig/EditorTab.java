package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.util.function.Consumer;

import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.tabs.Tab;
import net.minecraft.client.gui.navigation.ScreenRectangle;
import net.minecraft.network.chat.Component;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;

/** The tabs of the editor, from left to right. What a tab shows belongs to {@link SettingsPanel}, so the game's tab itself is empty. */
enum EditorTab implements Tab {
	PRESETS(RTFTranslationKeys.GUI_TAB_PRESETS),
	WORLD(RTFTranslationKeys.GUI_TAB_WORLD),
	TERRAIN(RTFTranslationKeys.GUI_TAB_TERRAIN),
	SURFACE(RTFTranslationKeys.GUI_TAB_SURFACE),
	BIOMES(RTFTranslationKeys.GUI_TAB_BIOMES),
	RIVERS(RTFTranslationKeys.GUI_TAB_RIVERS),
	CAVES(RTFTranslationKeys.GUI_TAB_CAVES);

	private final String title;

	EditorTab(String title) {
		this.title = title;
	}

	@Override
	public Component getTabTitle() {
		return Component.translatable(this.title);
	}

	@Override
	public void visitChildren(Consumer<AbstractWidget> visitor) {
	}

	@Override
	public void doLayout(ScreenRectangle area) {
	}
}
