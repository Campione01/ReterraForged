package raccoonman.reterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.CycleButton;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.client.gui.screen.presetconfig.SettingsHost.Change;
import raccoonman.reterraforged.client.gui.widget.Slider;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.world.worldgen.TestContexts;

/** The glaciers and the large volcanoes: folded, held by their switch, in steps, and where they are to be seen. */
class SwitchedSectionTest {
	@BeforeAll
	static void bootstrap() {
		TestContexts.bootstrapMinecraft();
	}

	@Test
	void theSettingsActOnlyWhileTheirSwitchIsOn() {
		var editor = new EditorStandIn(TestContexts.preset(), RTFTranslationKeys.GUI_SECTION_GLACIERS, RTFTranslationKeys.GUI_SECTION_STRATOVOLCANO);
		for (SettingsGroup group : List.of(new GlacierGroup(editor), new StratovolcanoGroup(editor))) {
			List<AbstractWidget> rows = EditorStandIn.rows(group);
			assertEquals(10, rows.size(), "the button, the switch and eight settings");
			var settings = rows.subList(2, rows.size());
			assertTrue(settings.stream().noneMatch(setting -> setting.active));
			turn(rows.get(1));
			assertTrue(settings.stream().allMatch(setting -> setting.active));
			assertEquals(rows, EditorStandIn.rows(group), "it stays open");
			turn(rows.get(1));
			assertTrue(settings.stream().noneMatch(setting -> setting.active));
		}
		assertEquals(List.of(Change.COMPUTATION, Change.COMPUTATION, Change.MAP, Change.MAP), editor.changes);
	}

	@Test
	void theyStopAtTheirStepsAndShowTwoDecimals() {
		Preset preset = TestContexts.preset();
		preset.terrain().stratovolcano.enabled = true;
		var editor = new EditorStandIn(preset, RTFTranslationKeys.GUI_SECTION_STRATOVOLCANO);
		var rows = EditorStandIn.rows(new StratovolcanoGroup(editor));
		var chance = (Slider) EditorStandIn.row(rows, RTFTranslationKeys.GUI_STRATOVOLCANO_CHANCE);
		assertTrue(chance.getMessage().getString().endsWith("0.11"), chance.getMessage()::getString);
		chance.setValue(0.1234D);
		chance.applyValue();
		assertEquals(0.12F, preset.terrain().stratovolcano.chance);
		var footprint = (Slider) EditorStandIn.row(rows, RTFTranslationKeys.GUI_STRATOVOLCANO_FOOTPRINT_SCALE);
		for (double end : new double[] { 0.0D, 1.0D }) {
			footprint.setValue(end);
			footprint.applyValue();
			assertEquals(end == 0.0D ? 0.25F : 2.5F, preset.terrain().stratovolcano.footprintScale);
		}
	}

	@Test
	void whatNeedsComputedRiversIsThereOnlyWithThem() {
		List<String> water = List.of(RTFTranslationKeys.GUI_SECTION_WATERFALLS_AND_FLOW, RTFTranslationKeys.GUI_RIVERS_WATERFALLS, RTFTranslationKeys.GUI_RIVERS_TALL_FALLS, RTFTranslationKeys.GUI_RIVERS_FLOW_PUSHES_SWIMMERS,
			RTFTranslationKeys.GUI_RIVERS_QUIET_FLOW_PARTICLES, RTFTranslationKeys.GUI_SECTION_GLACIERS);
		for (HydrologyMode mode : HydrologyMode.values()) {
			var rivers = names(EditorTab.RIVERS, mode);
			if (mode == HydrologyMode.REALISTIC) {
				int first = rivers.indexOf(water.getFirst());
				assertEquals(water, rivers.subList(first, first + water.size()));
				assertTrue(first < rivers.indexOf(RTFTranslationKeys.GUI_SECTION_FLUVIAL_ADVANCED));
			} else {
				assertTrue(rivers.stream().noneMatch(water::contains));
			}
			var terrain = names(EditorTab.TERRAIN, mode);
			assertTrue(terrain.contains(RTFTranslationKeys.GUI_TERRAIN_SUB_OCTAVE_DETAIL));
			assertTrue(terrain.indexOf(RTFTranslationKeys.GUI_LABEL_VOLCANO) < terrain.indexOf(RTFTranslationKeys.GUI_SECTION_STRATOVOLCANO)
				&& terrain.indexOf(RTFTranslationKeys.GUI_SECTION_STRATOVOLCANO) < terrain.indexOf(RTFTranslationKeys.GUI_SECTION_FILTERS));
			assertTrue(names(EditorTab.WORLD, mode).contains(RTFTranslationKeys.GUI_STRUCTURES_FIT_VILLAGE_SLOPE));
		}
	}

	// A press asks the game's window for the Shift key.
	private static void turn(AbstractWidget button) {
		((CycleButton<?>) button).mouseScrolled(0.0D, 0.0D, 0.0D, -1.0D);
	}

	private static List<String> names(EditorTab tab, HydrologyMode mode) {
		return new EditorTabStandIn(tab, preset -> preset.rivers().hydrologyMode = mode, EditorLayout.of(640, 400)).rows().stream().map(row -> EditorStandIn.name(row.getWidget())).toList();
	}
}
