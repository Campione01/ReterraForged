package raccoonman.reterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Consumer;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import net.minecraft.client.gui.components.AbstractWidget;
import raccoonman.reterraforged.client.gui.screen.presetconfig.SettingsHost.Change;
import raccoonman.reterraforged.client.gui.widget.Label;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.densityfunction.CellSampler;

/** Every setting says what its edit changes: what it calls the world's alone leaves the map and a computation as they are, what it calls a computation's the map. */
class AnnouncedChangesTest {
	/** What only the choice of a biome reads, which needs the game's registries: these are held by name. */
	private static final Set<String> SHOWN_BY_THE_BIOMES = Set.of("miscellaneous.mountainBiomeUsage", "miscellaneous.volcanoBiomeUsage", "caves.compatibilityMode",
		"climate.biomeShape.undergroundBiomeSize", "climate.biomeShape.undergroundBiomeVerticalSize", "climate.biomeShape.undergroundBiomeCoverage",
		"climate.biomeShape.undergroundBiomeClimateInfluence", "climate.biomeShape.undergroundBiomeBanding");

	private final Map<String, Change> announced = new TreeMap<>();
	private final Map<Map<String, String>, List<Float>> lands = new HashMap<>();
	private final List<String> wrong = new ArrayList<>();

	@BeforeAll
	static void bootstrap() {
		TestContexts.bootstrapMinecraft();
	}

	@Test
	void whatIsAnnouncedAsLessThanTheMapLeavesItAsItIs() throws IOException {
		for (Consumer<Preset> state : EditorTabStandIn.STATES) {
			for (EditorTab tab : EditorTab.values()) {
				int rows = new EditorTabStandIn(tab, state, EditorLayout.of(640, 400)).rows().size();
				for (int row = 0; row < rows; row++) this.use(tab, state, row);
			}
		}
		assertEquals("", String.join("\n", this.wrong));
		for (String key : SHOWN_BY_THE_BIOMES) assertEquals(Change.MAP, this.announced.get(key), key);
		assertTrue(this.announced.values().containsAll(Set.of(Change.values())));
	}

	private void use(EditorTab tab, Consumer<Preset> state, int row) throws IOException {
		int controls = new EditorTabStandIn(tab, state, EditorLayout.of(640, 400)).controls(row).size();
		for (int control = 0; control < controls; control++) {
			var used = new EditorTabStandIn(tab, state, EditorLayout.of(640, 400));
			AbstractWidget widget = used.controls(row).get(control);
			if (!widget.active || widget instanceof Label) continue;
			Preset before = used.preset.copy();
			used.changes.clear();
			EditorSettingsTest.turn(widget);
			var old = EditorSettingsTest.flat(before);
			var now = EditorSettingsTest.flat(used.preset);
			if (old.equals(now)) continue;
			Set<String> keys = new TreeSet<>(old.keySet());
			keys.addAll(now.keySet());
			keys.removeIf(key -> now.getOrDefault(key, "").equals(old.getOrDefault(key, "")));
			String name = keys + " of " + EditorStandIn.name(widget);
			if (used.changes.isEmpty()) {
				this.wrong.add(name + " is not announced");
				continue;
			}
			Change what = used.changes.getLast();
			boolean known = keys.stream().allMatch(key -> this.announced.get(key) == what);
			keys.forEach(key -> this.announced.put(key, what));
			if (what == Change.MAP || known) continue;
			if (!this.land(before).equals(this.land(used.preset))) this.wrong.add(name + " changes the map, announced as " + what);
			if (what == Change.WORLD && !draft(before).equals(draft(used.preset))) this.wrong.add(name + " changes a computation, announced as " + what);
		}
	}

	/** What a computation is asked with once this preset has computed rivers. */
	private static Object draft(Preset preset) {
		Preset realistic = preset.copy();
		realistic.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		return RealisticPreparation.draft(realistic, 42L);
	}

	/** All that the colours, the relief and the choice of a biome take from the cells of a frame. */
	private List<Float> land(Preset preset) throws IOException {
		var key = EditorSettingsTest.flat(preset);
		var known = this.lands.get(key);
		if (known != null) return known;
		var context = PreviewTerrain.makeContext(preset.copy(), TestContexts.noise(preset), 42L, 1, Runnable::run, null);
		List<Float> values = new ArrayList<>();
		try {
			var heightmap = context.lookup.getHeightmap();
			var heights = PreviewHeights.of(preset.world().properties);
			values.addAll(List.of((float) heights.floorY(), (float) heights.colourTop(), (float) heights.topY()));
			var cell = new Cell();
			for (int z = -6_000; z <= 6_000; z += 2_000) {
				for (int x = -6_000; x <= 6_000; x += 2_000) {
					heightmap.apply(cell.reset(), x, z, true);
					values.add((float) cell.terrain.getName().hashCode());
					for (var field : CellSampler.Field.values()) values.add(field.read(cell, heightmap));
				}
			}
		} finally {
			GeneratorContext.closeQuietly(context);
		}
		this.lands.put(key, values);
		return values;
	}
}
