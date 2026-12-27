package raccoonman.reterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import net.minecraft.client.gui.components.AbstractButton;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.client.gui.screen.presetconfig.SettingsHost.Change;
import raccoonman.reterraforged.client.gui.widget.Slider;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.world.worldgen.TestContexts;

/** What is folded at first, what unfolds, and the nine landforms with their weights. */
class FoldedSettingsTest {
	private static final List<String> LANDFORMS = List.of(RTFTranslationKeys.GUI_LABEL_STEPPE, RTFTranslationKeys.GUI_LABEL_PLAINS, RTFTranslationKeys.GUI_LABEL_HILLS,
		RTFTranslationKeys.GUI_LABEL_DALES, RTFTranslationKeys.GUI_LABEL_PLATEAU, RTFTranslationKeys.GUI_LABEL_BADLANDS, RTFTranslationKeys.GUI_LABEL_TORRIDONIAN,
		RTFTranslationKeys.GUI_LABEL_MOUNTAINS, RTFTranslationKeys.GUI_LABEL_VOLCANO);
	private static final List<String> LANDFORM_SETTINGS = List.of(RTFTranslationKeys.GUI_SLIDER_TERRAIN_WEIGHT, RTFTranslationKeys.GUI_SLIDER_TERRAIN_BASE_SCALE,
		RTFTranslationKeys.GUI_SLIDER_TERRAIN_VERTICAL_SCALE, RTFTranslationKeys.GUI_SLIDER_TERRAIN_HORIZONTAL_SCALE);

	@BeforeAll
	static void bootstrap() {
		TestContexts.bootstrapMinecraft();
	}

	@Test
	void aFoldShowsItsRowsAndPutsThemAwayAgain() {
		var editor = new EditorStandIn(TestContexts.preset());
		for (SettingsGroup group : List.of(new FilterGroup(editor), new ClimateGroup(editor), new FakeWaterGroup(editor))) {
			var folded = EditorStandIn.rows(group);
			assertEquals(1, folded.size());
			var button = (FoldButton) folded.getFirst();
			assertTrue(button.getMessage().getString().startsWith("\u25B8 "));
			editor.rowsAsked = 0;
			button.onPress();
			assertEquals(1, editor.rowsAsked, "the list shows the rows again");
			var unfolded = EditorStandIn.rows(group);
			assertSame(button, unfolded.getFirst());
			assertTrue(unfolded.size() > 4 && button.getMessage().getString().startsWith("\u25BE "));
			button.onPress();
			assertEquals(1, EditorStandIn.rows(group).size());
		}
		assertTrue(editor.changes.isEmpty());
	}

	@Test
	void anotherPresetKeepsWhatIsUnfolded() {
		var editor = new EditorStandIn(TestContexts.preset());
		((FoldButton) EditorStandIn.rows(new FilterGroup(editor)).getFirst()).onPress();
		assertTrue(EditorStandIn.rows(new FilterGroup(editor)).size() > 1);
	}

	@Test
	void rtfsOwnRiversAreFoldedOnlyBesideComputedOnes() {
		Preset preset = TestContexts.preset();
		var group = new RiverGroup(new EditorStandIn(preset));
		preset.rivers().hydrologyMode = HydrologyMode.FLAT;
		int rows = EditorStandIn.rows(group).size();
		assertFalse(EditorStandIn.rows(group).getFirst() instanceof FoldButton);
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		var folded = EditorStandIn.rows(group);
		assertEquals(1, folded.size());
		((FoldButton) folded.getFirst()).onPress();
		assertEquals(rows, EditorStandIn.rows(group).size(), "the same settings, the button in place of the heading");
	}

	@Test
	void oneLandformAtMostShowsItsSettings() {
		var editor = new EditorStandIn(TestContexts.preset());
		var group = new TerrainGroup(editor);
		assertEquals(LANDFORMS, landformRows(group));
		for (int i = 0; i < LANDFORMS.size(); i++) {
			press(group, LANDFORMS.get(i));
			var expected = new java.util.ArrayList<>(LANDFORMS);
			expected.addAll(i + 1, LANDFORM_SETTINGS);
			assertEquals(expected, landformRows(group));
		}
		press(group, LANDFORMS.getLast());
		assertEquals(LANDFORMS, landformRows(group), "a second click closes it");
	}

	@Test
	void aWeightStopsAtTwentiethsAndZeroAndLeavesAnotherOneAsItWas() {
		Preset preset = TestContexts.preset();
		preset.terrain().plains.weight = 0.123F;
		var editor = new EditorStandIn(preset, RTFTranslationKeys.GUI_LABEL_PLAINS);
		var weight = (Slider) EditorStandIn.row(EditorStandIn.rows(new TerrainGroup(editor)), RTFTranslationKeys.GUI_SLIDER_TERRAIN_WEIGHT);
		assertEquals(0.123F, preset.terrain().plains.weight, "showing it changes nothing");
		assertEquals(0.123D, weight.scaleValue(weight.getValue()), 1.0E-6D);
		for (int step = 0; step <= 200; step++) {
			for (double beside : new double[] { -0.02D, 0.0D, 0.02D }) {
				weight.setValue(Math.clamp((step / 20.0D + beside) / 10.0D, 0.0D, 1.0D));
				weight.applyValue();
				assertEquals(step / 20.0F, preset.terrain().plains.weight);
				assertEquals(step / 20.0D, weight.scaleValue(weight.getValue()), 1.0E-6D, "the slider stands where the setting is");
			}
		}
		assertEquals(201, editor.changes.size(), "within a step nothing is reported");
		assertEquals(Change.MAP, editor.changes.getFirst());
	}

	@Test
	void aRowNamesItsWeightAsShortAsItIs() {
		assertEquals(List.of("0.0", "2.0", "3.55", "0.05", "0.123", "10.0"),
			List.of(0.0D, 2.0D, 3.55D, 0.05D, (double) 0.123F, 10.0D).stream().map(LandformRow::weightText).toList());
	}

	private static List<String> landformRows(TerrainGroup group) {
		List<String> names = EditorStandIn.rows(group).stream().map(EditorStandIn::name).toList();
		return names.subList(names.indexOf(RTFTranslationKeys.GUI_SECTION_TERRAIN_TYPES) + 1, names.size());
	}

	private static void press(TerrainGroup group, String landform) {
		((AbstractButton) EditorStandIn.row(EditorStandIn.rows(group), landform)).onPress();
	}
}
