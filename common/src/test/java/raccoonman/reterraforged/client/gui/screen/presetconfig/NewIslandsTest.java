package raccoonman.reterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.client.gui.screen.presetconfig.SettingsHost.Change;
import raccoonman.reterraforged.client.gui.widget.WidgetList;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialErosionSettings;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialWorldPolicy;
import raccoonman.reterraforged.world.worldgen.TestContexts;

/** The one choice of the Rivers tab for the islands first reached in play, and what it writes into the preset. */
class NewIslandsTest {
	@BeforeAll
	static void bootstrap() {
		TestContexts.bootstrapMinecraft();
	}

	private static EditorTabStandIn rivers() {
		return new EditorTabStandIn(EditorTab.RIVERS, preset -> {
			preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
			preset.fluvialErosion().worldPolicy = FluvialWorldPolicy.FOLLOWS_EXPLORATION;
			preset.fluvialErosion().exploreInFull = false;
		}, EditorLayout.of(640, 400));
	}

	private static CycleButton<?> button(EditorTabStandIn tab, String name) {
		List<AbstractWidget> rows = tab.rows().stream().map(WidgetList.Entry::getWidget).toList();
		return (CycleButton<?>) EditorStandIn.row(rows, name);
	}

	private static void step(CycleButton<?> button) {
		button.mouseScrolled(0.0D, 0.0D, 0.0D, -1.0D);
	}

	private static Component shown(String name, String value) {
		return CommonComponents.optionNameValue(Component.translatable(name), Component.translatable(value));
	}

	@Test
	void eachStepWritesItsTwoSettingsAndOnlyAnotherPolicyTouchesTheComputedIslands() {
		var tab = rivers();
		var settings = tab.preset.fluvialErosion();
		var button = button(tab, RTFTranslationKeys.GUI_BUTTON_NEW_ISLANDS);
		var computed = RealisticPreparation.draft(tab.preset, 42);
		tab.changes.clear();
		assertEquals(shown(RTFTranslationKeys.GUI_BUTTON_NEW_ISLANDS, RTFTranslationKeys.GUI_FLUVIAL_MODE_QUICK), button.getMessage());

		step(button);
		assertEquals(shown(RTFTranslationKeys.GUI_BUTTON_NEW_ISLANDS, RTFTranslationKeys.GUI_FLUVIAL_MODE_FULL), button.getMessage());
		assertEquals(FluvialWorldPolicy.FOLLOWS_EXPLORATION, settings.worldPolicy);
		assertTrue(settings.exploreInFull);
		assertEquals(computed, RealisticPreparation.draft(tab.preset, 42), "a result of before still counts");

		step(button);
		assertEquals(shown(RTFTranslationKeys.GUI_BUTTON_NEW_ISLANDS, RTFTranslationKeys.GUI_FLUVIAL_MODE_NONE), button.getMessage());
		assertEquals(FluvialWorldPolicy.PRECOMPUTED_SET_ONLY, settings.worldPolicy);
		assertFalse(settings.exploreInFull);
		assertNotEquals(computed, RealisticPreparation.draft(tab.preset, 42), "Start prepares by the policy");

		step(button);
		assertEquals(NewIslands.QUICK, NewIslands.of(settings));
		assertEquals(computed, RealisticPreparation.draft(tab.preset, 42));
		assertEquals(List.of(Change.WORLD, Change.MAP, Change.MAP), tab.changes);
	}

	@Test
	void theSwitchForThePrecomputedIslandsNamesItsTwoValues() {
		var tab = rivers();
		var settings = tab.preset.fluvialErosion();
		var button = button(tab, RTFTranslationKeys.GUI_BUTTON_PRECOMPUTED_ISLANDS);
		tab.changes.clear();
		for (int i = 0; i < 2; i++) {
			boolean before = settings.fastMode;
			assertEquals(shown(RTFTranslationKeys.GUI_BUTTON_PRECOMPUTED_ISLANDS, before ? RTFTranslationKeys.GUI_FLUVIAL_MODE_QUICK : RTFTranslationKeys.GUI_FLUVIAL_MODE_FULL),
				button.getMessage());
			step(button);
			assertEquals(!before, settings.fastMode);
		}
		assertEquals(List.of(Change.MAP, Change.MAP), tab.changes);
	}

	// A file may hold the full mode beside a fixed set; no island is computed in play then.
	@Test
	void aFixedSetShowsAsNotComputedWhateverTheModeBesideIt() {
		var settings = FluvialErosionSettings.makeDefault();
		settings.worldPolicy = FluvialWorldPolicy.PRECOMPUTED_SET_ONLY;
		settings.exploreInFull = true;
		assertEquals(NewIslands.NOT_COMPUTED, NewIslands.of(settings));
	}
}
