package raccoonman.reterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import raccoonman.reterraforged.client.gui.screen.presetconfig.PresetListPage.PresetEntry;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.world.worldgen.TestContexts;

class RealisticHydrologySettingsPageTest {
	@Test
	void footerActionExistsOnlyForRealistic() {
		TestContexts.bootstrapMinecraft();
		var preset = TestContexts.preset();
		var page = new RealisticHydrologySettingsPage(null, new PresetEntry(Component.literal("fixture"), preset, true, button -> {}));
		preset.rivers().hydrologyMode = HydrologyMode.FLAT;
		assertTrue(page.footerAction().isEmpty());
		assertTrue(page.footerActionLabels().isEmpty());
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		assertTrue(page.footerAction().isPresent());
		assertFalse(page.footerActionLabels().isEmpty());
	}

	@Test
	void everyFooterLabelHasItsOwnHelpInBothLanguages() throws Exception {
		TestContexts.bootstrapMinecraft();
		var preset = TestContexts.preset();
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		var page = new RealisticHydrologySettingsPage(null, new PresetEntry(Component.literal("fixture"), preset, true, button -> {}));
		var english = TranslationCoverageTest.lang("en_us");
		var chinese = TranslationCoverageTest.lang("zh_cn");
		assertEquals(4, page.footerActionLabels().size(), "Start, Recalculate, Cancel and Cancelling");
		for (Component label : page.footerActionLabels()) {
			Component help = RealisticHydrologySettingsPage.footerHelp(label);
			assertNotNull(help, "help for " + label.getString());
			String key = ((TranslatableContents) help.getContents()).getKey();
			assertEquals(((TranslatableContents) label.getContents()).getKey() + ".tooltip", key, "the help belongs to its own label");
			assertTrue(english.has(key) && chinese.has(key), "help " + key + " in both languages");
		}
	}
}
