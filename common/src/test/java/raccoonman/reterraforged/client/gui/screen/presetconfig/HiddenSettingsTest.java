package raccoonman.reterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertEquals;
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
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.client.gui.screen.presetconfig.PresetListPage.PresetEntry;
import raccoonman.reterraforged.client.gui.widget.Label;
import raccoonman.reterraforged.client.gui.widget.WidgetList;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.world.worldgen.TestContexts;

/** The rows a player sees on the pages that lost some to HiddenSettings, read from the pages themselves. */
class HiddenSettingsTest {
	private static final String NO_LABEL = "";

	private final WidgetList<AbstractWidget> rows = new WidgetList<>(null, 200, 300, 30, 25);

	@BeforeAll
	static void bootstrap() {
		TestContexts.bootstrapMinecraft();
	}

	@Test
	void theControlPointsOfTheWorldPageStartAtIslandCoast() {
		new WorldSettingsPage(null, null) {{ this.left = HiddenSettingsTest.this.rows; }}.addSettings(TestContexts.preset());
		assertEquals(List.of(RTFTranslationKeys.GUI_SLIDER_ISLAND_COAST, RTFTranslationKeys.GUI_SLIDER_DEEP_OCEAN, RTFTranslationKeys.GUI_SLIDER_SHALLOW_OCEAN,
			RTFTranslationKeys.GUI_SLIDER_BEACH, RTFTranslationKeys.GUI_SLIDER_COAST, RTFTranslationKeys.GUI_SLIDER_INLAND),
			this.sections().get(RTFTranslationKeys.GUI_LABEL_CONTROL_POINTS));
	}

	@Test
	void everyLandformHasItsFourSliders() {
		new TerrainSettingsPage(null, null) {{ this.left = HiddenSettingsTest.this.rows; }}.addSettings(TestContexts.preset());
		Map<String, List<String>> sections = this.sections();
		List<String> sliders = List.of(RTFTranslationKeys.GUI_SLIDER_TERRAIN_WEIGHT, RTFTranslationKeys.GUI_SLIDER_TERRAIN_BASE_SCALE,
			RTFTranslationKeys.GUI_SLIDER_TERRAIN_VERTICAL_SCALE, RTFTranslationKeys.GUI_SLIDER_TERRAIN_HORIZONTAL_SCALE);
		for (String landform : List.of(RTFTranslationKeys.GUI_LABEL_STEPPE, RTFTranslationKeys.GUI_LABEL_PLAINS, RTFTranslationKeys.GUI_LABEL_HILLS,
			RTFTranslationKeys.GUI_LABEL_DALES, RTFTranslationKeys.GUI_LABEL_PLATEAU, RTFTranslationKeys.GUI_LABEL_BADLANDS,
			RTFTranslationKeys.GUI_LABEL_TORRIDONIAN, RTFTranslationKeys.GUI_LABEL_MOUNTAINS, RTFTranslationKeys.GUI_LABEL_VOLCANO)) {
			assertEquals(sliders, sections.get(landform), landform);
		}
	}

	@Test
	void theMiscellaneousPageHasEveryRowButTheTwoBiomeUsages() {
		new MiscellaneousPage(null, null) {{ this.left = HiddenSettingsTest.this.rows; }}.addSettings(TestContexts.preset());
		assertEquals(Map.of(NO_LABEL, List.of(RTFTranslationKeys.GUI_BUTTON_SMOOTH_LAYER_DECORATOR, RTFTranslationKeys.GUI_SLIDER_STRATA_REGION_SIZE,
			RTFTranslationKeys.GUI_BUTTON_STRATA_DECORATOR, RTFTranslationKeys.GUI_BUTTON_ORE_COMPATIBLE_STONE_ONLY, RTFTranslationKeys.GUI_BUTTON_EROSION_DECORATOR,
			RTFTranslationKeys.GUI_BUTTON_PLAIN_STONE_EROSION, RTFTranslationKeys.GUI_BUTTON_NATURAL_SNOW_DECORATOR, RTFTranslationKeys.GUI_BUTTON_CUSTOM_BIOME_FEATURES,
			RTFTranslationKeys.GUI_BUTTON_VANILLA_SPRINGS, RTFTranslationKeys.GUI_BUTTON_VANILLA_LAVA_LAKES, RTFTranslationKeys.GUI_BUTTON_VANILLA_LAVA_SPRINGS)),
			this.sections());
	}

	@Test
	void theSmoothLayerRowCanBeUsedOnlyWhileTheSnowLayersAreOff() {
		Preset preset = TestContexts.preset();
		for (boolean snowLayers : new boolean[] { false, true }) {
			preset.miscellaneous().snowLayers.enabled = snowLayers;
			this.rows.replaceEntries(List.of());
			new MiscellaneousPage(null, null) {{ this.left = HiddenSettingsTest.this.rows; }}.addSettings(preset);
			assertEquals(!snowLayers, this.rows.children().getFirst().getWidget().active);
		}
	}

	@Test
	void plainStoneAndNaturalSnowCanBeUsedOnlyWhileTheErosionIsOn() {
		Preset preset = TestContexts.preset();
		preset.miscellaneous().erosionDecorator = false;
		new MiscellaneousPage(null, null) {{ this.left = HiddenSettingsTest.this.rows; }}.addSettings(preset);
		var erosion = (CycleButton<?>) this.row(RTFTranslationKeys.GUI_BUTTON_EROSION_DECORATOR);
		for (boolean on : new boolean[] { false, true, false }) {
			assertEquals(on, preset.miscellaneous().erosionDecorator);
			assertEquals(on, this.row(RTFTranslationKeys.GUI_BUTTON_PLAIN_STONE_EROSION).active);
			assertEquals(on, this.row(RTFTranslationKeys.GUI_BUTTON_NATURAL_SNOW_DECORATOR).active);
			erosion.mouseScrolled(0.0D, 0.0D, 0.0D, -1.0D);
		}
	}

	@Test
	void theSurfacePageHasTheTransitionsAndThenTheSnowSection() {
		Preset preset = TestContexts.preset();
		new SurfaceSettingsPage(null, null) {{ this.left = HiddenSettingsTest.this.rows; }}.addSettings(preset);
		Map<String, List<String>> closed = new LinkedHashMap<>();
		closed.put(RTFTranslationKeys.GUI_LABEL_TRANSITIONS, List.of(RTFTranslationKeys.GUI_SLIDER_ROCK_VARIANCE, RTFTranslationKeys.GUI_SLIDER_ROCK_MIN,
			RTFTranslationKeys.GUI_SLIDER_DIRT_VARIANCE, RTFTranslationKeys.GUI_SLIDER_DIRT_MIN, RTFTranslationKeys.GUI_SLIDER_ROCK_STEEPNESS,
			RTFTranslationKeys.GUI_SLIDER_DIRT_STEEPNESS, RTFTranslationKeys.GUI_SLIDER_SCREE_STEEPNESS));
		closed.put(RTFTranslationKeys.GUI_LABEL_SNOW, List.of(RTFTranslationKeys.GUI_BUTTON_SNOW_LAYERS));
		assertEquals(closed, this.sections());

		var toggle = (CycleButton<?>) this.rows.children().getLast().getWidget();
		toggle.mouseScrolled(0.0D, 0.0D, 0.0D, -1.0D);
		assertTrue(preset.miscellaneous().snowLayers.enabled);
		Map<String, List<String>> open = new LinkedHashMap<>(closed);
		open.put(RTFTranslationKeys.GUI_LABEL_SNOW, List.of(RTFTranslationKeys.GUI_BUTTON_SNOW_LAYERS, RTFTranslationKeys.GUI_SLIDER_SNOW_MAX_LAYERS,
			RTFTranslationKeys.GUI_SLIDER_SNOW_WAVE_HEIGHT, RTFTranslationKeys.GUI_SLIDER_SNOW_WAVE_WIDTH, RTFTranslationKeys.GUI_SLIDER_SNOW_MAX_SLOPE));
		assertEquals(open, this.sections());
		toggle.mouseScrolled(0.0D, 0.0D, 0.0D, -1.0D);
		assertEquals(closed, this.sections());
	}

	@Test
	void openingThePagesLeavesTheSavedPresetAsItWas() throws IOException {
		Preset preset = TestContexts.preset();
		String saved = PresetFiles.text(PresetEntry.encode(preset));
		new WorldSettingsPage(null, null) {{ this.left = HiddenSettingsTest.this.rows; }}.addSettings(preset);
		new SurfaceSettingsPage(null, null) {{ this.left = HiddenSettingsTest.this.rows; }}.addSettings(preset);
		new TerrainSettingsPage(null, null) {{ this.left = HiddenSettingsTest.this.rows; }}.addSettings(preset);
		new MiscellaneousPage(null, null) {{ this.left = HiddenSettingsTest.this.rows; }}.addSettings(preset);
		assertEquals(saved, PresetFiles.text(PresetEntry.encode(preset)));
	}

	// The translation keys of the rows under the key of the label above them, in the order of the page.
	private Map<String, List<String>> sections() {
		Map<String, List<String>> sections = new LinkedHashMap<>();
		String section = NO_LABEL;
		for (var row : this.rows.children()) {
			AbstractWidget widget = row.getWidget();
			if (widget instanceof Label) {
				section = key(widget.getMessage());
				sections.put(section, new ArrayList<>());
			} else {
				sections.computeIfAbsent(section, (label) -> new ArrayList<>()).add(setting(widget));
			}
		}
		return sections;
	}

	private AbstractWidget row(String setting) {
		return this.rows.children().stream().map((row) -> (AbstractWidget) row.getWidget())
			.filter((widget) -> !(widget instanceof Label) && setting(widget).equals(setting)).findFirst().orElseThrow();
	}

	// A setting's row reads "name: value".
	private static String setting(AbstractWidget row) {
		return key((Component) ((TranslatableContents) row.getMessage().getContents()).getArgs()[0]);
	}

	private static String key(Component text) {
		return ((TranslatableContents) text.getContents()).getKey();
	}
}
