package raccoonman.reterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import net.minecraft.client.gui.components.CycleButton;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.world.worldgen.TestContexts;

/** E1: a preset switch shows the game's own On and Off, as vanilla options do, before and after a click; never the raw boolean. */
class ToggleLabelTest {
	@BeforeAll
	static void bootstrap() {
		TestContexts.bootstrapMinecraft();
	}

	@Test
	void aSwitchShowsTheGamesOnAndOff() {
		List<Boolean> changes = new ArrayList<>();
		CycleButton<Boolean> quick = PresetWidgets.createToggle(false, RTFTranslationKeys.GUI_BUTTON_FAST_HYDROLOGY, (button, value) -> changes.add(value));
		var keys = RealisticControlsTest.keys(quick.getMessage());
		assertTrue(keys.contains(RTFTranslationKeys.GUI_BUTTON_FAST_HYDROLOGY), keys::toString);
		assertTrue(keys.contains("options.off"), keys::toString);
		assertFalse(keys.contains(RTFTranslationKeys.GUI_BUTTON_FALSE), "not the raw boolean: " + keys);

		quick.mouseScrolled(0.0D, 0.0D, 0.0D, -1.0D);
		assertEquals(List.of(true), changes);
		keys = RealisticControlsTest.keys(quick.getMessage());
		assertTrue(keys.contains("options.on"), keys::toString);
		assertFalse(keys.contains(RTFTranslationKeys.GUI_BUTTON_TRUE), "not the raw boolean: " + keys);
		assertTrue(RealisticControlsTest.keys(PresetWidgets.createToggle(true, RTFTranslationKeys.GUI_BUTTON_RILLS, (button, value) -> {}).getMessage())
			.contains("options.on"));
	}
}
