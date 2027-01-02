package raccoonman.reterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Consumer;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.lwjgl.glfw.GLFW;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.mojang.serialization.JsonOps;

import net.minecraft.client.gui.components.AbstractButton;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.CycleButton;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.client.gui.screen.presetconfig.PresetListPage.PresetEntry;
import raccoonman.reterraforged.client.gui.widget.Label;
import raccoonman.reterraforged.client.gui.widget.Slider;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.world.worldgen.TestContexts;

/** Every setting of the list {@code editor-settings.txt} has a control on one of the tabs that changes it in the file, and nothing else. */
class EditorSettingsTest {
	private static final String TIME_BUDGET = "preparation.timeBudgetSeconds";
	private static final String EROSION = "filters.erosion";

	private final Set<String> found = new TreeSet<>();
	private final List<String> several = new ArrayList<>();

	@BeforeAll
	static void bootstrap() {
		TestContexts.bootstrapMinecraft();
	}

	@Test
	void everySettingCanBeReachedAndChangesItsOwnValue() throws IOException {
		for (Consumer<Preset> state : EditorTabStandIn.STATES) {
			for (EditorTab tab : EditorTab.values()) {
				int rows = tab(tab, state).rows().size();
				for (int row = 0; row < rows; row++) this.use(tab, state, row, "");
			}
		}
		// The rows inside a mod and inside a landform are there while it is open, which one of them can be.
		Consumer<Preset> managed = EditorTabStandIn.STATES.getFirst();
		this.useOpen(EditorTab.BIOMES, managed, SixBiomeMods.NATURES_SPIRIT);
		List<String> landforms = tab(EditorTab.TERRAIN, managed).rows().stream().filter(LandformRow.class::isInstance).map(row -> ((LandformRow) row).name()).toList();
		assertEquals(9, landforms.size());
		for (String landform : landforms) this.useOpen(EditorTab.TERRAIN, managed, landform);
		assertTrue(this.several.isEmpty(), () -> String.join("\n", this.several));
		assertEquals(String.join("\n", expected()), String.join("\n", this.found));
		assertEquals(245, this.found.size());
	}

	/** What a file may hold beyond a slider, and the slider does not show on purpose. */
	private static final Set<String> KEEP_THEIR_END = Set.of(
		// Beyond it no world can be made.
		"world.properties.worldHeight",
		// As deep as the world has room for; the preset keeps the depth of the file.
		"world.properties.oceanDepth",
		// Shares of the way from the deep sea to the land, held by one another on one common range.
		"world.controlPoints.islandCoast", "world.controlPoints.deepOcean", "world.controlPoints.shallowOcean", "world.controlPoints.beach",
		"world.controlPoints.coast", "world.controlPoints.inland");

	@Test
	void everySliderReachesTheValueOfAFileBeyondItsUsualEnd() throws IOException {
		Set<String> seen = new TreeSet<>(), cut = new TreeSet<>();
		for (Consumer<Preset> state : EditorTabStandIn.STATES) {
			for (EditorTab tab : EditorTab.values()) {
				for (int row = 0; row < tab(tab, state).rows().size(); row++) this.reach(tab, state, row, "", seen, cut);
			}
		}
		Consumer<Preset> managed = EditorTabStandIn.STATES.getFirst();
		for (String open : List.of(RTFTranslationKeys.GUI_LABEL_STEPPE, RTFTranslationKeys.GUI_LABEL_VOLCANO)) {
			for (int row = 0; row < tab(EditorTab.TERRAIN, managed).open(open).rows().size(); row++) this.reach(EditorTab.TERRAIN, managed, row, open, seen, cut);
		}
		assertEquals(new TreeSet<>(KEEP_THEIR_END), cut);
		assertEquals(155, seen.size());
	}

	private void reach(EditorTab tab, Consumer<Preset> state, int row, String open, Set<String> seen, Set<String> cut) throws IOException {
		int controls = tab(tab, state).open(open).controls(row).size();
		for (int control = 0; control < controls; control++) {
			var used = tab(tab, state).open(open);
			if (!(used.controls(row).get(control) instanceof Slider slider) || !slider.active) continue;
			double least = slider.getMin(), greatest = slider.getMax();
			JsonElement file = PresetEntry.encode(used.preset);
			Map<String, String> before = flat(used.preset);
			turn(slider);
			Map<String, String> after = flat(used.preset);
			String key = after.keySet().stream().filter(name -> !after.get(name).equals(before.get(name))).findFirst().orElseThrow(() -> new AssertionError(EditorStandIn.name(slider)));
			if (!seen.add(key)) continue;
			boolean whole = !after.get(key).contains(".");
			// One and a half times the way, in whole sections for the measures of the world.
			double beyond = greatest + (greatest - least) / 2.0D;
			if (whole) beyond = Math.ceil(beyond / 16.0D) * 16.0D;
			set(file, key, whole ? new JsonPrimitive((int) beyond) : new JsonPrimitive((float) beyond));
			var loaded = Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, file).result();
			// The file refuses it, so no slider is ever asked to show it.
			if (loaded.isEmpty()) continue;
			var opened = new EditorTabStandIn(tab, loaded.get(), EditorLayout.of(640, 400)).open(open);
			var again = (Slider) opened.controls(row).get(control);
			if (Math.abs(again.scaleValue(again.getValue()) - beyond) > Math.abs(beyond) * 1.0E-6D) {
				cut.add(key);
				continue;
			}
			String held = flat(opened.preset).get(key);
			again.setWidth(450);
			again.keyPressed(GLFW.GLFW_KEY_ENTER, 0, 0);
			again.keyPressed(GLFW.GLFW_KEY_LEFT, 0, 0);
			assertNotEquals(held, flat(opened.preset).get(key), key);
			again.keyPressed(GLFW.GLFW_KEY_RIGHT, 0, 0);
			assertEquals(held, flat(opened.preset).get(key), key + " has its value again at the end");
			again.setValue(0.0D);
			again.applyValue();
			again.setValue(1.0D);
			again.applyValue();
			assertEquals(held, flat(opened.preset).get(key), key + " has its value again after the whole way");
		}
	}

	private static final Set<String> HELD_BY_THE_NEXT_ONE = Set.of(RTFTranslationKeys.GUI_SLIDER_ISLAND_COAST, RTFTranslationKeys.GUI_SLIDER_DEEP_OCEAN,
		RTFTranslationKeys.GUI_SLIDER_SHALLOW_OCEAN, RTFTranslationKeys.GUI_SLIDER_BEACH, RTFTranslationKeys.GUI_SLIDER_COAST);

	@Test
	void anArrowKeyChangesWhatEverySliderShowsAtEveryWidth() {
		for (Consumer<Preset> state : EditorTabStandIn.STATES) {
			for (EditorTab tab : EditorTab.values()) {
				String open = tab == EditorTab.TERRAIN ? RTFTranslationKeys.GUI_LABEL_STEPPE : "";
				var used = tab(tab, state).open(open);
				for (int row = 0; row < used.rows().size(); row++) {
					for (AbstractWidget widget : used.controls(row)) {
						if (!widget.active || !(widget instanceof Slider) && !(widget instanceof Round6Controls.FactorSlider)) continue;
						widget.keyPressed(GLFW.GLFW_KEY_ENTER, 0, 0);
						for (int width : new int[] { 120, 186, 240, 450, 900 }) {
							widget.setWidth(width);
							String shown = widget.getMessage().getString();
							int way = widget instanceof Slider slider && slider.getValue() >= 1.0D ? GLFW.GLFW_KEY_LEFT : GLFW.GLFW_KEY_RIGHT;
							widget.keyPressed(way, 0, 0);
							// A control point can stand against its neighbour, which holds it there; the way back is free.
							if (HELD_BY_THE_NEXT_ONE.contains(EditorStandIn.name(widget)) && shown.equals(widget.getMessage().getString())) widget.keyPressed(GLFW.GLFW_KEY_LEFT, 0, 0);
							assertNotEquals(shown,widget.getMessage().getString(), shown + " at a width of " + width);
						}
					}
				}
			}
		}
	}

	@Test
	void theWeightOfALandformGoesOneStopForAKeyAndBackToAnEndBetweenTwoStops() {
		Preset preset = tab(EditorTab.TERRAIN, EditorTabStandIn.STATES.getFirst()).preset;
		var steppe = preset.terrain().steppe;
		for (int width : new int[] { 120, 450, 900 }) {
			steppe.weight = 1.0F;
			var weight = weight(preset, width);
			for (int stop = 1; stop <= 5; stop++) {
				weight.keyPressed(GLFW.GLFW_KEY_RIGHT, 0, 0);
				assertEquals(1.0F + 0.05F * stop, steppe.weight, 1.0E-6F);
			}
			for (int stop = 4; stop >= -2; stop--) {
				weight.keyPressed(GLFW.GLFW_KEY_LEFT, 0, 0);
				assertEquals(1.0F + 0.05F * stop, steppe.weight, 1.0E-6F);
			}
		}
		steppe.weight = 10.01F;
		var weight = weight(preset, 450);
		weight.keyPressed(GLFW.GLFW_KEY_LEFT, 0, 0);
		assertEquals(10.0F, steppe.weight);
		weight.keyPressed(GLFW.GLFW_KEY_RIGHT, 0, 0);
		assertEquals(10.01F, steppe.weight);
	}

	private static Slider weight(Preset preset, int width) {
		var tab = new EditorTabStandIn(EditorTab.TERRAIN, preset, EditorLayout.of(640, 400)).open(RTFTranslationKeys.GUI_LABEL_STEPPE);
		var weight = (Slider) EditorStandIn.row(tab.rows().stream().map(row -> (AbstractWidget) row.getWidget()).toList(), RTFTranslationKeys.GUI_SLIDER_TERRAIN_WEIGHT);
		weight.setWidth(width);
		weight.keyPressed(GLFW.GLFW_KEY_ENTER, 0, 0);
		return weight;
	}

	private static void set(JsonElement file, String key, JsonElement value) {
		JsonObject at = file.getAsJsonObject();
		String[] path = key.split("\\.");
		for (int i = 0; i < path.length - 1; i++) {
			if (!at.has(path[i])) at.add(path[i], new JsonObject());
			at = at.getAsJsonObject(path[i]);
		}
		at.add(path[path.length - 1], value);
	}

	@Test
	void theSlidersReachDownToWhatStillMeansSomethingBelowTheirUsualStart() {
		Preset preset = tab(EditorTab.WORLD, EditorTabStandIn.STATES.get(2)).preset;
		preset.climate().biomeShape.biomeSize = 20;
		preset.climate().biomeShape.biomeWarpStrength = 0;
		preset.climate().biomeEdgeShape.octaves = 0;
		preset.climate().biomeEdgeShape.strength = 0;
		preset.climate().temperature.falloff = 0;
		preset.terrain().general.terrainRegionSize = 60;
		preset.terrain().general.globalVerticalScale = 0.0F;
		preset.filters().erosion.dropletsPerChunk = 0;
		preset.filters().erosion.dropletLifetime = 0;
		preset.filters().erosion.dropletVelocity = 0.0F;
		preset.filters().smoothing.smoothingRate = -0.5F;
		preset.surface().erosion().rockMin = -2000;
		preset.surface().erosion().dirtMin = -2000;
		preset.surface().erosion().rockSteepness = -0.5F;
		preset.surface().erosion().dirtSteepness = -0.5F;
		preset.surface().erosion().screeSteepness = -0.5F;
		preset.miscellaneous().strataRegionSize = 20;
		preset.world().properties.lavaLevel = -2000;
		preset.caves().cheeseCaveDepthOffset = -1.0F;
		preset.island().islandSize = 20.0F;
		preset.island().islandHeight = 0.0F;
		preset.island().islandBaseScale = 0.0F;
		preset.island().islandVerticalScale = 0.0F;
		preset.island().offshoreDepth = 0.0F;
		preset.rivers().mainRivers.bedDepth = 0;
		preset.rivers().mainRivers.maxBankHeight = 0;
		preset.rivers().lakes.depth = 0;
		preset.rivers().lakes.minBankHeight = 0;
		preset.rivers().lakes.maxBankHeight = 0;
		preset.rivers().wetlands.sizeMin = 20;
		preset.rivers().wetlands.sizeMax = 30;
		Map<String, Double> expected = new TreeMap<>(Map.ofEntries(
			Map.entry(RTFTranslationKeys.GUI_SLIDER_BIOME_SIZE, 20.0D), Map.entry(RTFTranslationKeys.GUI_SLIDER_BIOME_WARP_STRENGTH, 0.0D),
			Map.entry(RTFTranslationKeys.GUI_SLIDER_BIOME_EDGE_OCTAVES, 0.0D), Map.entry(RTFTranslationKeys.GUI_SLIDER_BIOME_EDGE_STRENGTH, 0.0D),
			Map.entry(RTFTranslationKeys.GUI_SLIDER_TEMPERATURE_FALLOFF, 0.0D), Map.entry(RTFTranslationKeys.GUI_SLIDER_TERRAIN_REGION_SIZE, 60.0D),
			Map.entry(RTFTranslationKeys.GUI_SLIDER_GLOBAL_VERTICAL_SCALE, 0.0D), Map.entry(RTFTranslationKeys.GUI_SLIDER_EROSION_DROPLETS_PER_CHUNK, 0.0D),
			Map.entry(RTFTranslationKeys.GUI_SLIDER_EROSION_DROPLET_LIFETIME, 0.0D), Map.entry(RTFTranslationKeys.GUI_SLIDER_EROSION_DROPLET_VELOCITY, 0.0D),
			Map.entry(RTFTranslationKeys.GUI_SLIDER_SMOOTHING_RATE, -0.5D), Map.entry(RTFTranslationKeys.GUI_SLIDER_ROCK_MIN, -2000.0D),
			Map.entry(RTFTranslationKeys.GUI_SLIDER_DIRT_MIN, -2000.0D), Map.entry(RTFTranslationKeys.GUI_SLIDER_ROCK_STEEPNESS, -0.5D),
			Map.entry(RTFTranslationKeys.GUI_SLIDER_DIRT_STEEPNESS, -0.5D), Map.entry(RTFTranslationKeys.GUI_SLIDER_SCREE_STEEPNESS, -0.5D),
			Map.entry(RTFTranslationKeys.GUI_SLIDER_STRATA_REGION_SIZE, 20.0D), Map.entry(RTFTranslationKeys.GUI_SLIDER_LAVA_LEVEL, -2000.0D),
			Map.entry(RTFTranslationKeys.GUI_SLIDER_CHEESE_CAVE_DEPTH_OFFSET, -1.0D), Map.entry(RTFTranslationKeys.GUI_SLIDER_ISLAND_SIZE, 20.0D),
			Map.entry(RTFTranslationKeys.GUI_SLIDER_ISLAND_HEIGHT, 0.0D), Map.entry(RTFTranslationKeys.GUI_SLIDER_ISLAND_BASE_SCALE, 0.0D),
			Map.entry(RTFTranslationKeys.GUI_SLIDER_ISLAND_VERTICAL_SCALE, 0.0D), Map.entry(RTFTranslationKeys.GUI_SLIDER_ISLAND_OFFSHORE_DEPTH, 0.0D),
			Map.entry(RTFTranslationKeys.GUI_SLIDER_RIVER_BED_DEPTH, 0.0D), Map.entry(RTFTranslationKeys.GUI_SLIDER_RIVER_MAX_BANK_HEIGHT, 0.0D),
			Map.entry(RTFTranslationKeys.GUI_SLIDER_LAKE_DEPTH, 0.0D), Map.entry(RTFTranslationKeys.GUI_SLIDER_LAKE_MIN_BANK_HEIGHT, 0.0D),
			Map.entry(RTFTranslationKeys.GUI_SLIDER_LAKE_MAX_BANK_HEIGHT, 0.0D), Map.entry(RTFTranslationKeys.GUI_SLIDER_WETLAND_SIZE_MIN, 20.0D),
			Map.entry(RTFTranslationKeys.GUI_SLIDER_WETLAND_SIZE_MAX, 30.0D)));
		Map<String, Double> shown = new TreeMap<>();
		for (EditorTab tab : EditorTab.values()) {
			for (var row : new EditorTabStandIn(tab, preset, EditorLayout.of(640, 400)).rows()) {
				// The main rivers come before their branches.
				if (row.getWidget() instanceof Slider slider && expected.containsKey(EditorStandIn.name(slider))) {
					shown.putIfAbsent(EditorStandIn.name(slider), slider.scaleValue(slider.getValue()));
				}
			}
		}
		assertEquals(expected, shown);
	}

	private static EditorTabStandIn tab(EditorTab tab, Consumer<Preset> state) {
		return new EditorTabStandIn(tab, state, EditorLayout.of(640, 400));
	}

	private void useOpen(EditorTab tab, Consumer<Preset> state, String open) throws IOException {
		int rows = tab(tab, state).open(open).rows().size();
		for (int row = 0; row < rows; row++) this.use(tab, state, row, open);
	}

	/** Uses each control of a row on a preset of its own. */
	private void use(EditorTab tab, Consumer<Preset> state, int row, String open) throws IOException {
		int controls = tab(tab, state).open(open).controls(row).size();
		for (int control = 0; control < controls; control++) {
			var used = tab(tab, state).open(open);
			AbstractWidget widget = used.controls(row).get(control);
			if (!widget.active || widget instanceof Label) continue;
			Map<String, String> before = flat(used.preset);
			int budget = used.timeBudgetSeconds;
			turn(widget);
			Set<String> changed = new TreeSet<>();
			Map<String, String> after = flat(used.preset);
			for (String key : union(before.keySet(), after.keySet())) {
				if (!java.util.Objects.equals(before.get(key), after.get(key))) changed.add(general(key));
			}
			// The file names the kind of erosion by which values it has, so the button exchanges all of them.
			if (before.containsKey(EROSION + ".scale") != after.containsKey(EROSION + ".scale")) {
				changed.removeIf(key -> key.startsWith(EROSION + "."));
				changed.add(EROSION);
			}
			if (used.timeBudgetSeconds != budget) changed.add(TIME_BUDGET);
			if (changed.size() > 1) this.several.add(tab + ", " + EditorStandIn.name(widget) + " changes " + changed);
			this.found.addAll(changed);
		}
	}

	/** Gives the setting of this control another value. */
	static void turn(AbstractWidget widget) {
		if (widget instanceof CycleButton<?> cycle) {
			cycle.mouseScrolled(0.0D, 0.0D, 0.0D, -1.0D);
		} else if (widget instanceof Slider slider) {
			// To either side, further each time, until it has another value: some have few steps, some are held by the points beside them.
			double value = slider.getValue();
			double setting = slider.scaleValue(value);
			for (int percent = 5; percent <= 100 && slider.scaleValue(slider.getValue()) == setting; percent += 5) {
				for (int side = -1; side <= 1 && slider.scaleValue(slider.getValue()) == setting; side += 2) {
					slider.setValue(Math.clamp(value + side * percent / 100.0D, 0.0D, 1.0D));
					slider.applyValue();
				}
			}
		} else if (widget instanceof Round6Controls.FactorSlider slider) {
			slider.onClick(slider.getX() + slider.getWidth() * 0.9D, 0.0D);
		} else if (widget instanceof Button button && EditorStandIn.name(button).equals(RTFTranslationKeys.GUI_FLUVIAL_CACHE_CLEAR)) {
			return;
		} else if (widget instanceof AbstractButton button) {
			button.onPress();
		}
	}

	private static Set<String> union(Set<String> first, Set<String> second) {
		Set<String> both = new TreeSet<>(first);
		both.addAll(second);
		return both;
	}

	private static List<String> expected() throws IOException {
		try (var file = EditorSettingsTest.class.getResourceAsStream("/editor-settings.txt")) {
			return new String(file.readAllBytes(), StandardCharsets.UTF_8).lines().filter(line -> !line.isBlank() && !line.startsWith("#")).sorted().toList();
		}
	}

	/** The settings of a preset by their keys in the file. */
	static Map<String, String> flat(Preset preset) throws IOException {
		// The file leaves the numbers of the snow out while it is off, and the size of the cave biomes while it is that of the others.
		Preset snowy = preset.copy();
		snowy.miscellaneous().snowLayers.enabled = true;
		Map<String, String> values = new TreeMap<>();
		flatten("", PresetEntry.encode(snowy), values);
		values.put("miscellaneous.snowLayers.enabled", Boolean.toString(preset.miscellaneous().snowLayers.enabled));
		values.put("climate.biomeShape.undergroundBiomeSize", Integer.toString(preset.climate().biomeShape.undergroundBiomeSize));
		return values;
	}

	private static void flatten(String path, JsonElement value, Map<String, String> values) {
		if (value.isJsonObject()) {
			value.getAsJsonObject().entrySet().forEach(entry -> flatten(path.isEmpty() ? entry.getKey() : path + "." + entry.getKey(), entry.getValue(), values));
		} else {
			values.put(path, value.toString());
		}
	}

	/** The key as the list has it: that of any mod, and the climates of a mod as one setting. */
	private static String general(String key) {
		String[] parts = key.split("\\.");
		return key.startsWith("biomes.mods.") ? "biomes.mods.*." + parts[3] : key;
	}
}
