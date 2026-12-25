package raccoonman.reterraforged.data.worldgen.preset.settings;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Modifier;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;

import raccoonman.reterraforged.data.worldgen.preset.settings.FilterSettings.Erosion;

class FilterSettingsPhacelleTest {
	private static final List<String> EROSION_FIELDS = List.of(
		"scale", "strengthMultiplier", "gullySharpness", "octaves", "lacunarity", "gain", "phacelleScale",
		"phacelleOffset", "phacelleNormalization", "slopeOnset", "slopeOnsetLength", "slopeOnsetPower", "roundingMin", "roundingMax"
	);

	@Test
	void erosionExposesTheRequiredMutableFieldsAndDefaults() throws NoSuchFieldException {
		List<String> fields = java.util.Arrays.stream(Erosion.class.getDeclaredFields())
			.filter(field -> !Modifier.isStatic(field.getModifiers()))
			.map(java.lang.reflect.Field::getName).toList();
		assertEquals(EROSION_FIELDS, fields);
		assertEquals(Erosion.class, FilterSettings.class.getField("erosion").getType());
		for (String name : EROSION_FIELDS) {
			var field = Erosion.class.getField(name);
			assertTrue(Modifier.isPublic(field.getModifiers()), name + " is public");
			assertFalse(Modifier.isFinal(field.getModifiers()), name + " remains mutable");
			assertEquals(name.equals("octaves") ? int.class : float.class, field.getType(), name + " type");
		}

		Erosion erosion = new Erosion();
		assertEquals(0.233F, erosion.scale);
		assertEquals(81.0F, erosion.strengthMultiplier);
		assertEquals(0.2F, erosion.gullySharpness);
		assertEquals(8, erosion.octaves);
		assertEquals(0.636F, erosion.lacunarity);
		assertEquals(0.254F, erosion.gain);
		assertEquals(1.918F, erosion.phacelleScale);
		assertEquals(0.5F, erosion.phacelleOffset);
		assertEquals(0.0F, erosion.phacelleNormalization);
		assertEquals(0.529F, erosion.slopeOnset);
		assertEquals(1.559F, erosion.slopeOnsetLength);
		assertEquals(0.760F, erosion.slopeOnsetPower);
		assertEquals(100.0F, erosion.roundingMin);
		assertEquals(50.0F, erosion.roundingMax);
	}

	@Test
	void allBuiltInPresetsUseThePhacelleDefaultsAndKeepSmoothingIndependent() {
		List<Preset> presets = List.of(Presets.makeRTFDefault(), Presets.makeLegacyDefault(), Presets.makeNewPreset(), Presets.makeLegacyVanillaish(),
			Presets.makeLegacyBeautiful(), Presets.makeLegacyLite(), Presets.makeLegacyHugeBiomes());
		for (Preset preset : presets) {
			JsonObject expected = Erosion.CODEC.encodeStart(JsonOps.INSTANCE, new Erosion()).getOrThrow().getAsJsonObject();
			JsonObject actual = Erosion.CODEC.encodeStart(JsonOps.INSTANCE, preset.filters().erosion).getOrThrow().getAsJsonObject();
			assertEquals(expected, actual, "built-in preset has the requested full erosion defaults");
		}
		assertEquals(1.8F, presets.getFirst().filters().smoothing.smoothingRadius);
		assertEquals(0.9F, presets.getFirst().filters().smoothing.smoothingRate);
	}

	@Test
	void fullFilterCodecRoundTripsExactTopLevelSchemaAndRequiresEverySection() {
		var value = new FilterSettings(new Erosion(), new FilterSettings.Smoothing(2, 1.8F, 0.75F));
		JsonObject encoded = FilterSettings.CODEC.encodeStart(JsonOps.INSTANCE, value).getOrThrow().getAsJsonObject();
		assertEquals(java.util.Set.of("erosion", "smoothing"), encoded.keySet());
		assertEquals(encoded, FilterSettings.CODEC.encodeStart(JsonOps.INSTANCE, FilterSettings.CODEC.parse(JsonOps.INSTANCE, encoded).getOrThrow()).getOrThrow());

		JsonObject missing = encoded.deepCopy();
		missing.remove("smoothing");
		assertFalse(FilterSettings.CODEC.parse(JsonOps.INSTANCE, missing).result().isPresent());
		JsonObject nullSection = encoded.deepCopy();
		nullSection.add("smoothing", com.google.gson.JsonNull.INSTANCE);
		assertFalse(FilterSettings.CODEC.parse(JsonOps.INSTANCE, nullSection).result().isPresent());
	}

	@Test
	void erosionCodecRoundTripsOnlyThePhacelleSchema() {
		Erosion defaults = new Erosion();
		JsonObject encoded = Erosion.CODEC.encodeStart(JsonOps.INSTANCE, defaults).getOrThrow().getAsJsonObject();
		assertEquals(java.util.Set.copyOf(EROSION_FIELDS), encoded.keySet());
		Erosion decoded = Erosion.CODEC.parse(JsonOps.INSTANCE, encoded).getOrThrow();
		assertEquals(encoded, Erosion.CODEC.encodeStart(JsonOps.INSTANCE, decoded).getOrThrow().getAsJsonObject(), "every field survives an exact codec round trip");
		assertEquals(defaults.phacelleScale, decoded.phacelleScale);
		assertEquals(defaults.slopeOnsetLength, decoded.slopeOnsetLength);
		assertEquals(defaults.roundingMax, decoded.roundingMax);
	}

	@Test
	void erosionCodecRejectsOldUnknownAndOutOfRangeValues() {
		JsonObject defaults = Erosion.CODEC.encodeStart(JsonOps.INSTANCE, new Erosion()).getOrThrow().getAsJsonObject();
		JsonObject legacy = defaults.deepCopy();
		legacy.addProperty("dropletsPerChunk", 120);
		assertFalse(Erosion.CODEC.parse(JsonOps.INSTANCE, legacy).result().isPresent());

		JsonObject unknown = defaults.deepCopy();
		unknown.addProperty("unsupported", 1);
		assertFalse(Erosion.CODEC.parse(JsonOps.INSTANCE, unknown).result().isPresent());

		JsonObject outOfRange = defaults.deepCopy();
		outOfRange.addProperty("phacelleOffset", 1.01);
		assertFalse(Erosion.CODEC.parse(JsonOps.INSTANCE, outOfRange).result().isPresent());

		JsonObject fractionalOctaves = defaults.deepCopy();
		fractionalOctaves.addProperty("octaves", 2.5);
		assertFalse(Erosion.CODEC.parse(JsonOps.INSTANCE, fractionalOctaves).result().isPresent());
		JsonObject booleanScale = defaults.deepCopy();
		booleanScale.addProperty("scale", true);
		assertFalse(Erosion.CODEC.parse(JsonOps.INSTANCE, booleanScale).result().isPresent());
		JsonObject nonFinite = defaults.deepCopy();
		nonFinite.add("phacelleScale", new com.google.gson.JsonPrimitive(Double.NaN));
		assertFalse(Erosion.CODEC.parse(JsonOps.INSTANCE, nonFinite).result().isPresent());
		JsonObject missing = defaults.deepCopy();
		missing.remove("slopeOnsetLength");
		assertFalse(Erosion.CODEC.parse(JsonOps.INSTANCE, missing).result().isPresent());
	}

	@Test
	void filterCopyKeepsErosionAndSmoothingMutableButIndependent() {
		FilterSettings original = new FilterSettings(new Erosion(), new FilterSettings.Smoothing(2, 1.8F, 0.75F));
		FilterSettings copy = original.copy();
		assertNotSame(original.erosion, copy.erosion);
		assertNotSame(original.smoothing, copy.smoothing);
		copy.erosion.phacelleScale = 3.0F;
		copy.smoothing.smoothingRate = 0.25F;
		assertEquals(1.918F, original.erosion.phacelleScale);
		assertEquals(0.75F, original.smoothing.smoothingRate);
	}

	@Test
	void smoothingCodecRetainsItsOwnFieldsAndRejectsUnknownKeys() {
		var smoothing = new FilterSettings.Smoothing(2, 1.8F, 0.75F);
		JsonObject encoded = FilterSettings.Smoothing.CODEC.encodeStart(JsonOps.INSTANCE, smoothing).getOrThrow().getAsJsonObject();
		assertEquals(java.util.Set.of("iterations", "smoothingRadius", "smoothingRate"), encoded.keySet());
		JsonObject unknown = encoded.deepCopy();
		unknown.addProperty("dropletLifetime", 10);
		assertFalse(FilterSettings.Smoothing.CODEC.parse(JsonOps.INSTANCE, unknown).result().isPresent());
		assertTrue(FilterSettings.Smoothing.CODEC.parse(JsonOps.INSTANCE, encoded).result().isPresent());
	}

	@Test
	void fullFilterCodecRejectsUnknownTopLevelFields() {
		JsonObject filters = new JsonObject();
		filters.add("erosion", Erosion.CODEC.encodeStart(JsonOps.INSTANCE, new Erosion()).getOrThrow());
		filters.add("smoothing", FilterSettings.Smoothing.CODEC.encodeStart(JsonOps.INSTANCE,
			new FilterSettings.Smoothing(1, 1.8F, 0.9F)).getOrThrow());
		filters.addProperty("legacyDroplets", true);
		assertFalse(FilterSettings.CODEC.parse(JsonOps.INSTANCE, filters).result().isPresent());
	}

	@Test
	void presetFixturesUsePhacelleAndContainNoLegacyErosionKeys() throws Exception {
		for (String resource : List.of("/gates/islands-d240-k3.json", "/fluvial/stale-store-preset.json")) {
			String json;
			try (var stream = getClass().getResourceAsStream(resource)) {
				json = new String(stream.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
			}
			var filters = JsonParser.parseString(json).getAsJsonObject().getAsJsonObject("filters");
			JsonObject erosion = filters.getAsJsonObject("erosion");
			assertEquals(java.util.Set.copyOf(EROSION_FIELDS), erosion.keySet(), resource);
		}
	}
}
