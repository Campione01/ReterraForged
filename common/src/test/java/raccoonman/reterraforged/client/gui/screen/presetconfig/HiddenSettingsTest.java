package raccoonman.reterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.CycleButton;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.client.gui.screen.presetconfig.PresetListPage.PresetEntry;
import raccoonman.reterraforged.client.gui.screen.presetconfig.SettingsHost.Change;
import raccoonman.reterraforged.client.gui.widget.Label;
import raccoonman.reterraforged.client.gui.widget.Slider;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldRules;
import raccoonman.reterraforged.world.worldgen.TestContexts;

/** The rows a player sees in the groups that depend on HiddenSettings or on one another, read from the groups themselves. */
class HiddenSettingsTest {
	private static final String NO_LABEL = "";

	@BeforeAll
	static void bootstrap() {
		TestContexts.bootstrapMinecraft();
	}

	@Test
	void theControlPointsStartAtIslandCoast() {
		assertEquals(List.of(RTFTranslationKeys.GUI_SLIDER_ISLAND_COAST, RTFTranslationKeys.GUI_SLIDER_DEEP_OCEAN, RTFTranslationKeys.GUI_SLIDER_SHALLOW_OCEAN,
			RTFTranslationKeys.GUI_SLIDER_BEACH, RTFTranslationKeys.GUI_SLIDER_COAST, RTFTranslationKeys.GUI_SLIDER_INLAND),
			sections(new WorldGroup(new EditorStandIn(TestContexts.preset()))).get(RTFTranslationKeys.GUI_LABEL_CONTROL_POINTS));
	}

	@Test
	void theSettingsWithoutAnEffectOfTheirOwnHaveTheirRows() {
		var rivers = sections(new RiverGroup(new EditorStandIn(TestContexts.preset())));
		List<String> course = List.of(RTFTranslationKeys.GUI_SLIDER_RIVER_BED_DEPTH, RTFTranslationKeys.GUI_SLIDER_RIVER_MIN_BANK_HEIGHT,
			RTFTranslationKeys.GUI_SLIDER_RIVER_MAX_BANK_HEIGHT, RTFTranslationKeys.GUI_SLIDER_RIVER_BED_WIDTH, RTFTranslationKeys.GUI_SLIDER_RIVER_BANK_WIDTH,
			RTFTranslationKeys.GUI_SLIDER_RIVER_FADE);
		assertEquals(course, rivers.get(RTFTranslationKeys.GUI_LABEL_MAIN_RIVERS));
		assertEquals(course, rivers.get(RTFTranslationKeys.GUI_LABEL_BRANCH_RIVERS));
		assertEquals(List.of(RTFTranslationKeys.GUI_SLIDER_LAKE_CHANCE, RTFTranslationKeys.GUI_SLIDER_LAKE_MIN_START_DISTANCE, RTFTranslationKeys.GUI_SLIDER_LAKE_MAX_START_DISTANCE,
			RTFTranslationKeys.GUI_SLIDER_LAKE_DEPTH, RTFTranslationKeys.GUI_SLIDER_LAKE_SIZE_MIN, RTFTranslationKeys.GUI_SLIDER_LAKE_SIZE_MAX,
			RTFTranslationKeys.GUI_SLIDER_LAKE_MIN_BANK_HEIGHT, RTFTranslationKeys.GUI_SLIDER_LAKE_MAX_BANK_HEIGHT), rivers.get(RTFTranslationKeys.GUI_LABEL_LAKES));
	}

	@Test
	void theTwoBiomeUsagesAreThereWhileBiomesAreManaged() {
		Preset preset = TestContexts.withRules(TestContexts.preset(), WorldRules.BIOME_MANAGEMENT);
		var editor = new EditorStandIn(preset);
		assertEquals(Map.of(NO_LABEL, List.of(RTFTranslationKeys.GUI_BUTTON_BIOME_DISTRIBUTION, RTFTranslationKeys.GUI_SLIDER_BIOME_OVERALL_SIZE,
			RTFTranslationKeys.GUI_SLIDER_MOUNTAIN_BIOME_USAGE, RTFTranslationKeys.GUI_SLIDER_VOLCANO_BIOME_USAGE, RTFTranslationKeys.GUI_BUTTON_CUSTOM_BIOME_FEATURES,
			RTFTranslationKeys.GUI_AUDIT_OPEN)), sections(new BiomeGroup(editor)));
		preset.biomes().enabled = false;
		assertEquals(Map.of(NO_LABEL, List.of(RTFTranslationKeys.GUI_BUTTON_BIOME_DISTRIBUTION, RTFTranslationKeys.GUI_BUTTON_CUSTOM_BIOME_FEATURES, RTFTranslationKeys.GUI_AUDIT_OPEN)),
			sections(new BiomeGroup(editor)));
	}

	@Test
	void theSmoothLayerRowCanBeUsedOnlyWhileTheSnowLayersAreOff() {
		var rows = EditorStandIn.rows(new SurfaceGroup(new EditorStandIn(TestContexts.preset())));
		var layers = (CycleButton<?>) EditorStandIn.row(rows, RTFTranslationKeys.GUI_BUTTON_SNOW_LAYERS);
		for (boolean on : new boolean[] { false, true, false }) {
			assertEquals(on, layers.getValue());
			assertEquals(!on, EditorStandIn.row(rows, RTFTranslationKeys.GUI_BUTTON_SMOOTH_LAYER_DECORATOR).active);
			turn(layers);
		}
	}

	@Test
	void whatTheErosionBaresCanBeUsedOnlyWhileItIsOn() {
		Preset preset = TestContexts.preset();
		preset.miscellaneous().erosionDecorator = false;
		var rows = EditorStandIn.rows(new SurfaceGroup(new EditorStandIn(preset)));
		var erosion = (CycleButton<?>) EditorStandIn.row(rows, RTFTranslationKeys.GUI_BUTTON_EROSION_DECORATOR);
		for (boolean on : new boolean[] { false, true, false }) {
			assertEquals(on, preset.miscellaneous().erosionDecorator);
			for (String name : List.of(RTFTranslationKeys.GUI_BUTTON_PLAIN_STONE_EROSION, RTFTranslationKeys.GUI_BUTTON_NATURAL_SNOW_DECORATOR,
				RTFTranslationKeys.GUI_SLIDER_ROCK_VARIANCE, RTFTranslationKeys.GUI_SLIDER_SCREE_STEEPNESS)) {
				assertEquals(on, EditorStandIn.row(rows, name).active, name);
			}
			turn(erosion);
		}
	}

	@Test
	void theShapeOfTheStrataCanBeUsedOnlyWhereSomethingAsksForIt() {
		Preset preset = TestContexts.withRules(TestContexts.preset(), WorldRules.BIOME_MANAGEMENT);
		preset.miscellaneous().strataDecorator = false;
		for (HydrologyMode mode : HydrologyMode.values()) {
			preset.rivers().hydrologyMode = mode;
			var rows = EditorStandIn.rows(new SurfaceGroup(new EditorStandIn(preset)));
			var strata = (CycleButton<?>) EditorStandIn.row(rows, RTFTranslationKeys.GUI_BUTTON_STRATA_DECORATOR);
			for (boolean on : new boolean[] { false, true, false }) {
				assertEquals(on, preset.miscellaneous().strataDecorator);
				for (String name : List.of(RTFTranslationKeys.GUI_SLIDER_STRATA_REGION_SIZE, RTFTranslationKeys.GUI_BUTTON_ORE_COMPATIBLE_STONE_ONLY)) {
					assertEquals(on || mode == HydrologyMode.REALISTIC, EditorStandIn.row(rows, name).active, mode + " " + name);
				}
				turn(strata);
			}
			preset.miscellaneous().strataDecorator = false;
		}
	}

	@Test
	void whatCountsAsWaterCanBeUsedOnlyWhileSomethingDoes() {
		Preset preset = TestContexts.preset();
		preset.fakeWaterBiomes().enableFakeWaterBiomes = false;
		var rows = EditorStandIn.rows(new FakeWaterGroup(new EditorStandIn(preset, RTFTranslationKeys.GUI_LABEL_FAKE_WATER_BIOMES)));
		var enable = (CycleButton<?>) EditorStandIn.row(rows, RTFTranslationKeys.GUI_BUTTON_ENABLE_FAKE_WATER_BIOMES);
		for (boolean on : new boolean[] { false, true, false }) {
			assertEquals(on, preset.fakeWaterBiomes().enableFakeWaterBiomes);
			for (String name : List.of(RTFTranslationKeys.GUI_BUTTON_STEPPE_FAKE_RIVERS, RTFTranslationKeys.GUI_BUTTON_BADLANDS_FAKE_OCEANS,
				RTFTranslationKeys.GUI_SLIDER_FAKE_WATER_HEIGHT_OFFSET)) {
				assertEquals(on, EditorStandIn.row(rows, name).active, name);
			}
			turn(enable);
		}
	}

	@Test
	void theSurfaceTabHasTheTransitionsThenTheSnowThenTheStrata() {
		Preset preset = TestContexts.preset();
		var editor = new EditorStandIn(preset);
		var group = new SurfaceGroup(editor);
		Map<String, List<String>> closed = new LinkedHashMap<>();
		closed.put(RTFTranslationKeys.GUI_LABEL_TRANSITIONS, List.of(RTFTranslationKeys.GUI_BUTTON_EROSION_DECORATOR, RTFTranslationKeys.GUI_BUTTON_PLAIN_STONE_EROSION,
			RTFTranslationKeys.GUI_SLIDER_ROCK_VARIANCE, RTFTranslationKeys.GUI_SLIDER_ROCK_MIN, RTFTranslationKeys.GUI_SLIDER_DIRT_VARIANCE, RTFTranslationKeys.GUI_SLIDER_DIRT_MIN,
			RTFTranslationKeys.GUI_SLIDER_ROCK_STEEPNESS, RTFTranslationKeys.GUI_SLIDER_DIRT_STEEPNESS, RTFTranslationKeys.GUI_SLIDER_SCREE_STEEPNESS));
		closed.put(RTFTranslationKeys.GUI_LABEL_SNOW, List.of(RTFTranslationKeys.GUI_BUTTON_SNOW_LAYERS, RTFTranslationKeys.GUI_BUTTON_SMOOTH_LAYER_DECORATOR,
			RTFTranslationKeys.GUI_BUTTON_NATURAL_SNOW_DECORATOR));
		closed.put(RTFTranslationKeys.GUI_SECTION_STRATA, List.of(RTFTranslationKeys.GUI_BUTTON_STRATA_DECORATOR, RTFTranslationKeys.GUI_SLIDER_STRATA_REGION_SIZE,
			RTFTranslationKeys.GUI_BUTTON_ORE_COMPATIBLE_STONE_ONLY));
		assertEquals(closed, sections(group));
		assertEquals(List.copyOf(closed.keySet()), List.copyOf(sections(group).keySet()));

		var toggle = (CycleButton<?>) EditorStandIn.row(EditorStandIn.rows(group), RTFTranslationKeys.GUI_BUTTON_SNOW_LAYERS);
		turn(toggle);
		assertTrue(preset.miscellaneous().snowLayers.enabled);
		assertEquals(1, editor.rowsAsked, "the list shows the rows again");
		Map<String, List<String>> open = new LinkedHashMap<>(closed);
		open.put(RTFTranslationKeys.GUI_LABEL_SNOW, List.of(RTFTranslationKeys.GUI_BUTTON_SNOW_LAYERS, RTFTranslationKeys.GUI_SLIDER_SNOW_MAX_LAYERS,
			RTFTranslationKeys.GUI_SLIDER_SNOW_WAVE_HEIGHT, RTFTranslationKeys.GUI_SLIDER_SNOW_WAVE_WIDTH, RTFTranslationKeys.GUI_SLIDER_SNOW_MAX_SLOPE,
			RTFTranslationKeys.GUI_BUTTON_SMOOTH_LAYER_DECORATOR, RTFTranslationKeys.GUI_BUTTON_NATURAL_SNOW_DECORATOR));
		assertEquals(open, sections(group));
		turn(toggle);
		assertEquals(closed, sections(group));
	}

	@Test
	void theStrataAComputationReadsRefreshItsRequest() {
		var editor = new EditorStandIn(TestContexts.preset());
		var rows = EditorStandIn.rows(new SurfaceGroup(editor));
		((Slider) EditorStandIn.row(rows, RTFTranslationKeys.GUI_SLIDER_STRATA_REGION_SIZE)).applyValue();
		turn((CycleButton<?>) EditorStandIn.row(rows, RTFTranslationKeys.GUI_BUTTON_ORE_COMPATIBLE_STONE_ONLY));
		turn((CycleButton<?>) EditorStandIn.row(rows, RTFTranslationKeys.GUI_BUTTON_STRATA_DECORATOR));
		assertEquals(List.of(Change.COMPUTATION, Change.COMPUTATION, Change.COMPUTATION), editor.changes, "FluvialInputFingerprint names all three");
	}

	@Test
	void theClimateLeavesOutWhatTheBeltsOfManagedBiomesDecide() {
		List<String> seed = List.of(RTFTranslationKeys.GUI_BUTTON_CLIMATE_SEED_OFFSET);
		Preset preset = TestContexts.withRules(TestContexts.preset(), WorldRules.BIOME_MANAGEMENT);
		var editor = new EditorStandIn(preset, RTFTranslationKeys.GUI_SECTION_CLIMATE_AND_EDGE);
		var climate = new ClimateGroup(editor);
		var underground = new UndergroundGroup(editor);
		Map<String, List<String>> managed = sections(climate);
		assertEquals(seed, managed.get(RTFTranslationKeys.GUI_LABEL_TEMPERATURE));
		assertEquals(seed, managed.get(RTFTranslationKeys.GUI_LABEL_MOISTURE));
		assertEquals(List.of(RTFTranslationKeys.GUI_SLIDER_BIOME_SIZE, RTFTranslationKeys.GUI_SLIDER_BIOME_WARP_SCALE, RTFTranslationKeys.GUI_SLIDER_BIOME_WARP_STRENGTH),
			managed.get(RTFTranslationKeys.GUI_LABEL_BIOME_SHAPE));
		assertEquals(6, managed.get(RTFTranslationKeys.GUI_LABEL_BIOME_EDGE_SHAPE).size());
		assertEquals(List.of(RTFTranslationKeys.GUI_SLIDER_UNDERGROUND_BIOME_SIZE, RTFTranslationKeys.GUI_SLIDER_UNDERGROUND_BIOME_VERTICAL_SIZE,
			RTFTranslationKeys.GUI_SLIDER_UNDERGROUND_BIOME_COVERAGE, RTFTranslationKeys.GUI_SLIDER_UNDERGROUND_BIOME_CLIMATE_INFLUENCE,
			RTFTranslationKeys.GUI_BUTTON_UNDERGROUND_BIOME_BANDING), sections(underground).get(RTFTranslationKeys.GUI_LABEL_UNDERGROUND_BIOMES));

		preset.biomes().enabled = false;
		assertFalse(sections(underground).containsKey(RTFTranslationKeys.GUI_LABEL_UNDERGROUND_BIOMES), "the biome source decides about the caves");
		assertEquals(6, sections(climate).get(RTFTranslationKeys.GUI_LABEL_TEMPERATURE).size());
		assertEquals(6, sections(climate).get(RTFTranslationKeys.GUI_LABEL_MOISTURE).size());
		assertEquals(4, sections(climate).get(RTFTranslationKeys.GUI_LABEL_BIOME_SHAPE).size());
	}

	@Test
	void makingTheGroupsLeavesTheSavedPresetAsItWas() throws IOException {
		Preset preset = TestContexts.preset();
		String saved = PresetFiles.text(PresetEntry.encode(preset));
		var editor = new EditorStandIn(preset);
		assertFalse(EditorStandIn.rows(new WorldGroup(editor), new IslandGroup(editor), new TerrainGroup(editor), new FilterGroup(editor), new SurfaceGroup(editor),
			new BiomeGroup(editor), new ClimateGroup(editor), new FakeWaterGroup(editor), new RiverGroup(editor), new UndergroundGroup(editor)).isEmpty());
		assertEquals(saved, PresetFiles.text(PresetEntry.encode(preset)));
		assertTrue(editor.changes.isEmpty());
	}

	private static void turn(CycleButton<?> button) {
		button.mouseScrolled(0.0D, 0.0D, 0.0D, -1.0D);
	}

	// The translation keys of the rows under the key of the heading above them, in the order of the list.
	private static Map<String, List<String>> sections(SettingsGroup group) {
		Map<String, List<String>> sections = new LinkedHashMap<>();
		String section = NO_LABEL;
		for (AbstractWidget widget : EditorStandIn.rows(group)) {
			if (widget instanceof Label) {
				section = EditorStandIn.name(widget);
				sections.put(section, new ArrayList<>());
			} else {
				sections.computeIfAbsent(section, (label) -> new ArrayList<>()).add(EditorStandIn.name(widget));
			}
		}
		return sections;
	}
}
