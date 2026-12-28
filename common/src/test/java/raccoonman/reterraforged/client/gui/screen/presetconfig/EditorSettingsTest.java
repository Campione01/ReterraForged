package raccoonman.reterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertEquals;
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

import com.google.gson.JsonElement;

import net.minecraft.client.gui.components.AbstractButton;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.CycleButton;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.client.gui.screen.presetconfig.PresetListPage.PresetEntry;
import raccoonman.reterraforged.client.gui.widget.Label;
import raccoonman.reterraforged.client.gui.widget.Slider;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldHeight;
import raccoonman.reterraforged.world.worldgen.TestContexts;

/** Every setting of the list {@code editor-settings.txt} has a control on one of the tabs that changes it in the file, and nothing else. */
class EditorSettingsTest {
	private static final String TIME_BUDGET = "preparation.timeBudgetSeconds";
	private static final String EROSION = "filters.erosion";
	private static final String WORLD = "world.properties.";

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
		assertEquals(221, this.found.size());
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
			// The height its mountains were made for and the air above them go with a dragged height.
			if (changed.contains(WORLD + "worldHeight")) changed.removeAll(Set.of(WORLD + WorldHeight.REFERENCE, WORLD + WorldHeight.AIR_SECTIONS));
			if (used.timeBudgetSeconds != budget) changed.add(TIME_BUDGET);
			if (changed.size() > 1) this.several.add(tab + ", " + EditorStandIn.name(widget) + " changes " + changed);
			this.found.addAll(changed);
		}
	}

	private static void turn(AbstractWidget widget) {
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

	private static Map<String, String> flat(Preset preset) throws IOException {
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
