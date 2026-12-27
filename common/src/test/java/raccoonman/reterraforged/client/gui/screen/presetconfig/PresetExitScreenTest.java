package raccoonman.reterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.client.gui.screen.presetconfig.PresetExitGuard.Choice;
import raccoonman.reterraforged.world.worldgen.TestContexts;

/** The dialog's title, its three buttons and Escape. */
class PresetExitScreenTest {

	@BeforeAll
	static void bootstrap() {
		TestContexts.bootstrapMinecraft();
	}

	@Test
	void eachButtonReportsItsChoice() {
		List<Choice> chosen = new ArrayList<>();
		var buttons = PresetExitScreen.buttons(chosen::add);
		assertEquals(RTFTranslationKeys.GUI_UNSAVED_CHANGES_KEEP_EDITING, key(buttons.keepEditing().getMessage()));
		assertEquals(RTFTranslationKeys.GUI_UNSAVED_CHANGES_SAVE, key(buttons.save().getMessage()));
		assertEquals(RTFTranslationKeys.GUI_UNSAVED_CHANGES_DISCARD, key(buttons.discard().getMessage()));
		assertTrue(buttons.save().active);
		buttons.keepEditing().onPress();
		buttons.save().onPress();
		buttons.discard().onPress();
		assertEquals(List.of(Choice.KEEP_EDITING, Choice.SAVE, Choice.DISCARD), chosen);
	}

	@Test
	void escapeKeepsEditingAndTheDialogAnswersOnce() {
		List<Choice> chosen = new ArrayList<>();
		var screen = new PresetExitScreen(new PresetExitScreen.Request(Component.literal("Mine"), chosen::add));
		assertTrue(screen.shouldCloseOnEsc());
		screen.onClose();
		screen.onClose();
		assertEquals(List.of(Choice.KEEP_EDITING), chosen, "Escape keeps editing, and a second key press does nothing more");
	}

	@Test
	void theTitleNamesThePreset() {
		Component title = new PresetExitScreen(new PresetExitScreen.Request(Component.literal("Mine"), (choice) -> {})).getTitle();
		assertEquals(RTFTranslationKeys.GUI_UNSAVED_CHANGES_TITLE, key(title));
		assertEquals("Mine", ((Component) ((TranslatableContents) title.getContents()).getArgs()[0]).getString(), "the title names the preset");
		assertTrue(title.getStyle().isBold(), "a bold title, as vanilla's");
	}

	private static String key(Component component) {
		return ((TranslatableContents) component.getContents()).getKey();
	}
}
