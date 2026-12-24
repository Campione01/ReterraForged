package raccoonman.reterraforged.client.gui.screen.presetconfig;

import net.minecraft.network.chat.Component;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialPreviewState;

/**
 * The REALISTIC footer action's label while no calculation runs: Start Calculation before the first result, Recalculate once there
 * is one. Every hint that tells the player to press it names it as it is shown.
 */
final class FluvialStartLabel {
	static final Component START = Component.translatable(RTFTranslationKeys.GUI_BUTTON_START_FLUVIAL);
	static final Component RECALCULATE = Component.translatable(RTFTranslationKeys.GUI_BUTTON_RECALCULATE_FLUVIAL);

	private FluvialStartLabel() {
	}

	static Component of(FluvialPreviewState state, boolean hasResult) {
		return state == FluvialPreviewState.READY || state == FluvialPreviewState.PUBLISHING || hasResult ? RECALCULATE : START;
	}
}
