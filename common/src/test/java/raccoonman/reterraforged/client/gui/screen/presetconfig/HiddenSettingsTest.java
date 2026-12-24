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
	void eachLandformKeepsTheSlidersItsTerrainFollows() {
		new TerrainSettingsPage(null, null) {{ this.left = HiddenSettingsTest.this.rows; }}.addSettings(TestContexts.preset());
		Map<String, List<String>> sections = this.sections();
		List<String> sliders = List.of(RTFTranslationKeys.GUI_SLIDER_TERRAIN_WEIGHT, RTFTranslationKeys.GUI_SLIDER_TERRAIN_BASE_SCALE,
			RTFTranslationKeys.GUI_SLIDER_TERRAIN_VERTICAL_SCALE, RTFTranslationKeys.GUI_SLIDER_TERRAIN_HORIZONTAL_SCALE);
		for (String landform : List.of(RTFTranslationKeys.GUI_LABEL_STEPPE, RTFTranslationKeys.GUI_LABEL_PLAINS, RTFTranslationKeys.GUI_LABEL_MOUNTAINS)) {
			assertEquals(sliders, sections.get(landform), landform);
		}
		for (String landform : List.of(RTFTranslationKeys.GUI_LABEL_HILLS, RTFTranslationKeys.GUI_LABEL_DALES, RTFTranslationKeys.GUI_LABEL_PLATEAU,
			RTFTranslationKeys.GUI_LABEL_BADLANDS, RTFTranslationKeys.GUI_LABEL_TORRIDONIAN)) {
			assertEquals(sliders.subList(0, 3), sections.get(landform), landform);
		}
		assertEquals(sliders.subList(0, 1), sections.get(RTFTranslationKeys.GUI_LABEL_VOLCANO));
	}

	@Test
	void theMiscellaneousPageEndsWithTheSnowSection() {
		Preset preset = TestContexts.preset();
		new MiscellaneousPage(null, null) {{ this.left = HiddenSettingsTest.this.rows; }}.addSettings(preset);
		Map<String, List<String>> closed = new LinkedHashMap<>();
		closed.put(NO_LABEL, List.of(RTFTranslationKeys.GUI_SLIDER_STRATA_REGION_SIZE, RTFTranslationKeys.GUI_BUTTON_STRATA_DECORATOR,
			RTFTranslationKeys.GUI_BUTTON_CUSTOM_BIOME_FEATURES, RTFTranslationKeys.GUI_BUTTON_VANILLA_SPRINGS, RTFTranslationKeys.GUI_BUTTON_VANILLA_LAVA_LAKES,
			RTFTranslationKeys.GUI_BUTTON_VANILLA_LAVA_SPRINGS));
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
				// A setting's row reads "name: value".
				Component name = (Component) ((TranslatableContents) widget.getMessage().getContents()).getArgs()[0];
				sections.computeIfAbsent(section, (label) -> new ArrayList<>()).add(key(name));
			}
		}
		return sections;
	}

	private static String key(Component text) {
		return ((TranslatableContents) text.getContents()).getKey();
	}
}
