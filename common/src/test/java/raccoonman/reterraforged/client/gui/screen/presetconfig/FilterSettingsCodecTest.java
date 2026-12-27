package raccoonman.reterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.StringReader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;

import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;

import raccoonman.reterraforged.client.gui.screen.presetconfig.PresetListPage.PresetEntry;
import raccoonman.reterraforged.data.worldgen.preset.settings.FilterSettings;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.Presets;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldRules;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.hydrology.FluvialInputFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.PresetFingerprints;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;

class FilterSettingsCodecTest {
	@BeforeAll
	static void bootstrap() {
		TestContexts.bootstrapMinecraft();
	}

	@Test
	@EnabledIfEnvironmentVariable(named = "RTF_LOVE_PRESET", matches = ".+")
	void originalPhacelleFileLoadsFromThePlayerFolder(@TempDir Path folder) throws IOException {
		byte[] original = Files.readAllBytes(Path.of(System.getenv("RTF_LOVE_PRESET")));
		assertEquals("409a81fbe9730ac9545ebc89d96d31601a74649151c86027190a40a3cdac5ed8", ArtifactFingerprint.hash(original).value());
		Path file = Files.write(folder.resolve("preset.json"), original);
		JsonObject json = JsonParser.parseString(Files.readString(file)).getAsJsonObject();
		assertFalse(json.has(WorldRules.KEY));
		var read = new PresetFolders(List.of(folder)).read(null);
		assertTrue(read.unreadable().isEmpty());
		assertEquals(1, read.presets().size());
		var entry = read.presets().getFirst();
		Preset preset = entry.getPreset();
		assertEquals(file, entry.file());
		assertEquals(WorldRules.CURRENT, preset.rulesVersion());
		assertTrue(preset.miscellaneous().naturalSnowDecorator);
		assertTrue(preset.miscellaneous().smoothLayerDecorator);
		assertTrue(preset.filters().erosion.isPhacelle());
		assertEquals(json.get("filters"), JsonParser.parseString(filters(preset).toString()));
		var defaults = Presets.makeRTFDefault();
		defaults.filters().erosion.phacelle = new FilterSettings.Phacelle();
		assertEquals(filters(defaults), filters(preset));
		assertFalse(entry.isDirty());
		assertArrayEquals(original, Files.readAllBytes(file));
	}

	@Test
	void onlyOldDropletFilesResetUnusedScalesAndSnow() throws IOException {
		for (boolean phacelle : List.of(false, true)) {
			var preset = Presets.makeRTFDefault();
			if (phacelle) preset.filters().erosion.phacelle = new FilterSettings.Phacelle();
			preset.terrain().volcano.horizontalScale = 1.5F;
			preset.miscellaneous().naturalSnowDecorator = true;
			preset.miscellaneous().smoothLayerDecorator = true;
			JsonObject json = PresetEntry.encode(preset).getAsJsonObject();
			assertFalse(json.has(WorldRules.KEY));
			var world = Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, json).getOrThrow();
			assertEquals(WorldRules.ORIGINAL, world.rulesVersion());
			assertTrue(world.miscellaneous().naturalSnowDecorator);
			assertEquals(1.5F, world.terrain().volcano.horizontalScale);
			var read = PresetListPage.readFile(new StringReader(PresetFiles.text(json))).getOrThrow();
			assertEquals(phacelle, read.miscellaneous().naturalSnowDecorator);
			assertEquals(phacelle, read.miscellaneous().smoothLayerDecorator);
			assertEquals(phacelle ? 1.5F : 1.0F, read.terrain().volcano.horizontalScale);
		}
	}

	@Test
	void newAndShippedPresetsStillWriteTheSixDropletFields() {
		assertDroplets(Presets.makeNewPreset());
		for (var entry : PresetEntry.builtins(null)) assertDroplets(entry.getPreset());
	}

	private static void assertDroplets(Preset preset) {
		assertFalse(preset.filters().erosion.isPhacelle());
		var json = filters(preset);
		assertEquals(Set.of("dropletsPerChunk", "dropletLifetime", "dropletVolume", "dropletVelocity", "erosionRate", "depositeRate"),
			json.getAsJsonObject("erosion").keySet());
		var roundTrip = FilterSettings.CODEC.parse(JsonOps.INSTANCE, json).getOrThrow();
		assertEquals(json.toString(), FilterSettings.CODEC.encodeStart(JsonOps.INSTANCE, roundTrip).getOrThrow().toString());
	}

	@Test
	void onlyTheActiveFilterChangesTheFilteredIdentities() {
		var preset = Presets.makeRTFDefault();
		String droplets = PresetFingerprints.whole(preset);
		var raw = FluvialInputFingerprint.from(preset);
		var e = preset.filters().erosion;
		e.phacelle = new FilterSettings.Phacelle();
		e.phacelle.gain = 0.73F;
		e.phacelle.octaves = 3;
		var copy = preset.copy();
		var json = filters(preset);
		assertEquals(14, json.getAsJsonObject("erosion").size());
		assertEquals(json, filters(copy));
		assertNotEquals(droplets, PresetFingerprints.whole(preset));
		assertEquals(raw, FluvialInputFingerprint.from(preset));
		e.dropletLifetime++;
		assertEquals(PresetFingerprints.whole(copy), PresetFingerprints.whole(preset));
		assertEquals(PresetFingerprints.filters(copy.filters()), PresetFingerprints.filters(preset.filters()));
		e.phacelle.gain = Math.nextUp(e.phacelle.gain);
		assertNotEquals(PresetFingerprints.forAdmission(copy), PresetFingerprints.forAdmission(preset));
		assertNotEquals(PresetFingerprints.filters(copy.filters()), PresetFingerprints.filters(preset.filters()));
		assertEquals(json, filters(copy));
		for (var ops : List.of(JsonOps.INSTANCE, JsonOps.COMPRESSED)) {
			for (var settings : List.of(copy.filters(), Presets.makeNewPreset().filters())) {
				var encoded = FilterSettings.CODEC.encodeStart(ops, settings).getOrThrow();
				var read = FilterSettings.CODEC.parse(ops, encoded).getOrThrow();
				assertEquals(PresetFingerprints.filters(settings), PresetFingerprints.filters(read));
			}
		}
	}

	@Test
	void mixedMissingAndInvalidFieldsAreRefusedBeforeTheyCanBecomeDefaults() {
		var preset = Presets.makeRTFDefault();
		var drops = filters(preset);
		preset.filters().erosion.phacelle = new FilterSettings.Phacelle();
		var slope = filters(preset);
		drops.getAsJsonObject("erosion").add("gain", JsonNull.INSTANCE);
		assertTrue(error(drops).contains("mixes droplet and Phacelle"));
		var mixed = slope.deepCopy();
		mixed.getAsJsonObject("erosion").addProperty("depositeRate", 0.5);
		assertTrue(error(mixed).contains("mixes droplet and Phacelle"));
		for (String key : slope.getAsJsonObject("erosion").keySet()) {
			var incomplete = slope.deepCopy();
			incomplete.getAsJsonObject("erosion").remove(key);
			assertFalse(error(incomplete).isBlank(), key);
		}
		for (String wrong : List.of("0", "9", "1.5", "4294967297", "true", "\"8\"", "null")) {
			var invalid = slope.deepCopy();
			invalid.getAsJsonObject("erosion").add("octaves", JsonParser.parseString(wrong));
			assertFalse(error(invalid).isBlank(), wrong);
		}
		for (String wrong : List.of("0", "1.1", "1e1000", "true", "\"0.5\"")) {
			var invalid = slope.deepCopy();
			invalid.getAsJsonObject("erosion").add("gain", JsonParser.parseString(wrong));
			assertFalse(error(invalid).isBlank(), wrong);
		}
		slope.getAsJsonObject("smoothing").addProperty("iterations", 6);
		assertFalse(error(slope).isBlank());
		preset.filters().erosion.phacelle.scale = Float.NaN;
		assertTrue(FilterSettings.CODEC.encodeStart(JsonOps.INSTANCE, preset.filters()).isError());
	}

	private static String error(JsonElement json) {
		return FilterSettings.CODEC.parse(JsonOps.INSTANCE, json).error().orElseThrow().message();
	}

	private static JsonObject filters(Preset preset) {
		return FilterSettings.CODEC.encodeStart(JsonOps.INSTANCE, preset.filters()).getOrThrow().getAsJsonObject();
	}
}
