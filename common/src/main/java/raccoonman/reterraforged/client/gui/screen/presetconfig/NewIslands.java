package raccoonman.reterraforged.client.gui.screen.presetconfig;

import net.minecraft.network.chat.Component;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialErosionSettings;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialSettingCatalog;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialWorldPolicy;

/** What becomes of an island that is first reached in play: one choice for the player, two settings in the preset. */
enum NewIslands {
	QUICK(RTFTranslationKeys.GUI_FLUVIAL_MODE_QUICK, FluvialWorldPolicy.FOLLOWS_EXPLORATION, false),
	FULL(RTFTranslationKeys.GUI_FLUVIAL_MODE_FULL, FluvialWorldPolicy.FOLLOWS_EXPLORATION, true),
	/** It keeps RTF's rivers. */
	NOT_COMPUTED(RTFTranslationKeys.GUI_FLUVIAL_MODE_NONE, FluvialWorldPolicy.PRECOMPUTED_SET_ONLY, false);

	private final String key;
	private final FluvialWorldPolicy policy;
	private final boolean exploreInFull;

	NewIslands(String key, FluvialWorldPolicy policy, boolean exploreInFull) {
		this.key = key;
		this.policy = policy;
		this.exploreInFull = exploreInFull;
	}

	static NewIslands of(FluvialErosionSettings settings) {
		if (settings.worldPolicy == FluvialWorldPolicy.PRECOMPUTED_SET_ONLY) return NOT_COMPUTED;
		return settings.exploreInFull ? FULL : QUICK;
	}

	/** Writes both settings. Returns whether the policy is another one now, which a computation reads; the mode only the world does. */
	boolean choose(FluvialErosionSettings settings) {
		boolean another = settings.worldPolicy != this.policy;
		FluvialSettingCatalog.WORLD_POLICY.set(settings, this.policy);
		settings.exploreInFull = this.exploreInFull;
		return another;
	}

	Component label() {
		return Component.translatable(this.key);
	}
}
