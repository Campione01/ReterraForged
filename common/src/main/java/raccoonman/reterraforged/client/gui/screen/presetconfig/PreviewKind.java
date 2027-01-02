package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.util.List;

import net.minecraft.network.chat.Component;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;

/** How the editor shows the land, in the order the button beside the preview goes through. */
enum PreviewKind {
	FLAT(RTFTranslationKeys.GUI_BUTTON_VIEW_2D),
	SOLID(RTFTranslationKeys.GUI_BUTTON_VIEW_3D),
	SPLIT(RTFTranslationKeys.GUI_BUTTON_VIEW_SPLIT);

	private static final List<PreviewKind> ALL = List.of(values());
	private static final List<PreviewKind> SINGLE = List.of(FLAT, SOLID);

	private final String key;

	PreviewKind(String key) {
		this.key = key;
	}

	Component label() {
		return Component.translatable(this.key);
	}

	/** @param splits whether the screen has room for two previews */
	static List<PreviewKind> offered(boolean splits) {
		return splits ? ALL : SINGLE;
	}
}
