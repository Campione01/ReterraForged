package raccoonman.reterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.TextColor;
import raccoonman.reterraforged.client.gui.screen.presetconfig.PresetListPage.PresetCategory;
import raccoonman.reterraforged.client.gui.screen.presetconfig.PresetListPage.PresetEntry;
import raccoonman.reterraforged.world.worldgen.TestContexts;

/** The preset palette: RTF's own presets in light grey #AAAAAA (chosen over a darker grey that read too dim), the player's own in Love's User gold. */
class PresetCategoryTest {

	@BeforeAll
	static void bootstrap() {
		TestContexts.bootstrapMinecraft();
	}

	@Test
	void theShippedPresetsShowTheBuiltInColour() {
		List<PresetEntry> builtins = PresetEntry.builtins(null);
		assertEquals(6, builtins.size(), "Default and the five TerraForged presets");
		for (PresetEntry entry : builtins) {
			assertTrue(entry.isBuiltin());
			assertEquals(PresetCategory.BUILT_IN, entry.category());
			assertEquals(0xAAAAAA, entry.getMessage().getStyle().getColor().getValue(), "built-in label colour of " + entry.getName().getString());
			assertEquals(0xAAAAAA, entry.getName().getStyle().getColor().getValue(), "built-in name colour of " + entry.getName().getString());
		}
	}

	@Test
	void thePlayersPresetsShowTheUserColour() {
		PresetEntry mine = new PresetEntry(Component.literal("Mine"), TestContexts.preset(), false, (button) -> {});
		assertFalse(mine.isBuiltin());
		assertEquals(PresetCategory.USER, mine.category());
		assertEquals(TextColor.fromLegacyFormat(ChatFormatting.GOLD), mine.getMessage().getStyle().getColor(), "user label colour");
		assertEquals(0xFFAA00, mine.getMessage().getStyle().getColor().getValue(), "user label colour value");
		assertEquals("Mine", mine.getName().getString(), "the colour leaves the name, and so its file name, alone");
	}

	@Test
	void theTwoKindsAreToldApart() {
		assertEquals(ChatFormatting.GRAY, PresetCategory.BUILT_IN.color());
		assertEquals(0xAAAAAA, PresetCategory.BUILT_IN.color().getColor());
		assertEquals(ChatFormatting.GOLD, PresetCategory.USER.color());
		assertEquals(PresetCategory.BUILT_IN, PresetCategory.of(true));
		assertEquals(PresetCategory.USER, PresetCategory.of(false));
	}
}
