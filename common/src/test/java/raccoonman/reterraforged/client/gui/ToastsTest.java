package raccoonman.reterraforged.client.gui;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;

import net.minecraft.network.chat.Component;
import org.junit.jupiter.api.Test;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialPreviewState;

class ToastsTest {

	@Test
	void usesVanillaSingleLineBoundsAndWrapsOnlyBeyondTheViewport() {
		var title = Component.literal("refusal");
		var shortDescription = Component.literal("short");
		var exactDescription = Component.literal("borderline");
		var longDescription = Component.literal("long");
		var widths = Map.of(title, 80, shortDescription, 100, exactDescription, 290, longDescription, 291);

		assertFalse(Toasts.exceedsSingleLineWidth(title, shortDescription, 320, widths::get));
		assertFalse(Toasts.exceedsSingleLineWidth(title, exactDescription, 320, widths::get));
		assertTrue(Toasts.exceedsSingleLineWidth(title, longDescription, 320, widths::get));
		assertTrue(Toasts.exceedsSingleLineWidth(longDescription, shortDescription, 320, widths::get), "title counts too");
		assertFalse(Toasts.exceedsSingleLineWidth(title, null, 160, widths::get));
		assertTrue(Toasts.exceedsSingleLineWidth(title, null, 159, widths::get), "vanilla has a 160 px minimum");
	}

	@Test
	void onlyRealisticRefusalTitlesCanWrap() {
		var title = Component.literal("title");
		var description = Component.literal("detail");
		var widths = Map.of(title, 80, description, 291);
		String failure = RTFTranslationKeys.fluvialStatus(FluvialPreviewState.FAILED);
		assertTrue(Toasts.shouldWrap(failure, title, description, 320, widths::get));
		assertTrue(Toasts.shouldWrap(RTFTranslationKeys.GUI_FLUVIAL_SEED_CHANGED, title, description, 320, widths::get));
		assertTrue(Toasts.shouldWrap(RTFTranslationKeys.GUI_DATAPACK_PUBLICATION_FAILED, title, description, 320, widths::get));
		assertFalse(Toasts.shouldWrap(failure, title, description, 321, widths::get));
		assertFalse(Toasts.shouldWrap(failure, title, null, 100, widths::get));
		assertFalse(Toasts.shouldWrap(RTFTranslationKeys.GUI_BUTTON_EXPORT_SUCCESS, title, description, 320, widths::get));
		assertFalse(Toasts.shouldWrap(Tooltips.failTranslationKey(RTFTranslationKeys.GUI_BUTTON_EXPORT_AS_DATAPACK), title, description, 320, widths::get));
		assertFalse(Toasts.shouldWrap(Tooltips.failTranslationKey(RTFTranslationKeys.GUI_BUTTON_DELETE), title, description, 320, widths::get));
	}
}
