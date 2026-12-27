package raccoonman.reterraforged.data.worldgen.preset.settings.fluvial;

import static org.junit.jupiter.api.Assertions.*;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.Presets;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.hydrology.FluvialInputFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.PresetFingerprints;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.PublicSettings;

class FluvialSettingsCodecTest {
	@BeforeAll
	static void bootstrap() {
		TestContexts.bootstrapMinecraft();
	}

	@Test
	void defaultModuleOmittedAndRealisticModeRoundTrips() {
		var preset = Presets.makeRTFDefault();
		JsonObject flat = encode(preset);
		assertFalse(flat.has("fluvialErosion"));
		assertFalse(flat.getAsJsonObject("rivers").has("hydrologyMode"));
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		JsonObject realistic = encode(preset);
		assertFalse(realistic.has("fluvialErosion"));
		Preset decoded = Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, realistic).getOrThrow();
		assertEquals(HydrologyMode.REALISTIC, decoded.rivers().hydrologyMode);
		assertEquals(realistic, encode(decoded));
	}

	@Test
	void fastModeDefaultsOffAndOnlyTheEnabledPreferenceIsWritten() {
		var preset = Presets.makeRTFDefault();
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		JsonObject original = encode(preset);
		var field = FluvialSettingCatalog.descriptor(FluvialSettingCatalog.Key.FAST_MODE);
		assertEquals("fluvialErosion.fastMode", field.path());
		assertEquals(FluvialSettingCatalog.Home.PRESET, field.home());
		assertEquals(FluvialSettingCatalog.Layer.NONE, field.firstLayer());

		assertFalse(Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, original).getOrThrow().fluvialErosion().fastMode);
		var explicitOff = original.deepCopy();
		explicitOff.add("fluvialErosion", JsonParser.parseString("{\"fastMode\":false}"));
		assertEquals(original, encode(Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, explicitOff).getOrThrow()));

		preset.fluvialErosion().quality = FluvialQuality.DETAILED;
		JsonObject customModule = encode(preset).getAsJsonObject("fluvialErosion");
		assertFalse(customModule.has("fastMode"));
		preset.fluvialErosion().fastMode = true;
		JsonObject enabled = encode(preset);
		assertTrue(enabled.getAsJsonObject("fluvialErosion").getAsJsonPrimitive("fastMode").isBoolean());
		Preset decoded = Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, enabled).getOrThrow();
		assertTrue(decoded.fluvialErosion().fastMode);
		assertEquals(enabled, encode(decoded.copy()));
		var disabled = decoded.copy();
		disabled.fluvialErosion().fastMode = false;
		assertEquals(customModule, encode(disabled).getAsJsonObject("fluvialErosion"));
		assertTrue(decoded.fluvialErosion().fastMode);
	}

	@Test
	void explorationChoiceRoundTripsWithoutChangingWorldAdmission() {
		var preset = Presets.makeRTFDefault();
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		var original = encode(preset);
		var explicit = original.deepCopy();
		explicit.add("fluvialErosion", JsonParser.parseString("{\"exploreInFull\":false}"));
		var decoded = Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, explicit).getOrThrow();
		assertFalse(decoded.fluvialErosion().exploreInFull);
		assertEquals(original.toString(), encode(decoded).toString());
		assertEquals(PresetFingerprints.forAdmission(preset), PresetFingerprints.forAdmission(decoded));

		var full = decoded.copy();
		full.fluvialErosion().exploreInFull = true;
		var saved = encode(full.copy());
		assertTrue(saved.getAsJsonObject("fluvialErosion").get("exploreInFull").getAsBoolean());
		assertTrue(Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, saved).getOrThrow().fluvialErosion().exploreInFull);
		assertEquals(PresetFingerprints.forAdmission(decoded), PresetFingerprints.forAdmission(full));
		assertEquals("fluvialErosion.exploreInFull", FluvialSettingCatalog.descriptor(FluvialSettingCatalog.Key.EXPLORE_IN_FULL).path());
	}

	@Test
	void fastModeRejectsNonBooleanJsonAndRoundTripsNbt() {
		for (String value : new String[] {"null", "0", "1", "\"true\"", "[]"}) {
			var malformed = JsonParser.parseString("{\"fastMode\":" + value + "}");
			assertTrue(FluvialErosionSettings.CODEC.parse(JsonOps.INSTANCE, malformed).error().isPresent(), value);
		}
		var settings = FluvialErosionSettings.makeDefault();
		var omitted = assertInstanceOf(CompoundTag.class, FluvialErosionSettings.CODEC.encodeStart(NbtOps.INSTANCE, settings).getOrThrow());
		assertFalse(omitted.contains("fastMode"));
		settings.fastMode = true;
		var enabled = assertInstanceOf(CompoundTag.class, FluvialErosionSettings.CODEC.encodeStart(NbtOps.INSTANCE, settings).getOrThrow());
		assertTrue(enabled.getBoolean("fastMode"));
		assertTrue(FluvialErosionSettings.CODEC.parse(NbtOps.INSTANCE, enabled).getOrThrow().fastMode);
	}

	@Test
	void customModuleKeepsExactBoundsAndCopyIsIndependent() {
		var preset = Presets.makeRTFDefault();
		var settings = preset.fluvialErosion();
		settings.quality = FluvialQuality.DRAFT;
		settings.maximumComputedIslands = 5;
		settings.erosionStrength = 0.5;
		settings.valleyWidth = 2.0 / 3.0;
		settings.lakeAmount = 2.0;
		settings.evolutionSeed = -11;
		JsonObject encoded = encode(preset);
		assertEquals(6, encoded.getAsJsonObject("fluvialErosion").size());
		Preset decoded = Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, encoded).getOrThrow();
		assertEquals(encoded, encode(decoded));
		assertEquals(encoded, encode(decoded.copy()));
		decoded.copy().fluvialErosion().evolutionSeed++;
		assertEquals(-11, decoded.fluvialErosion().evolutionSeed);
	}

	@Test
	void worldPolicyDefaultsToExplorationAndRoundTripsTheFixedChoice() {
		var descriptor = FluvialSettingCatalog.WORLD_POLICY;
		var preset = Presets.makeRTFDefault();
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		assertEquals(FluvialWorldPolicy.FOLLOWS_EXPLORATION, descriptor.defaultValue());
		var defaults = Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, encode(preset)).getOrThrow();
		assertEquals(FluvialWorldPolicy.FOLLOWS_EXPLORATION, descriptor.get(defaults.fluvialErosion()),
			"missing worldPolicy chooses exploration");

		descriptor.set(preset.fluvialErosion(), FluvialWorldPolicy.PRECOMPUTED_SET_ONLY);
		JsonObject fixed = encode(preset);
		assertEquals("precomputed_set_only", fixed.getAsJsonObject("fluvialErosion").get("worldPolicy").getAsString(),
			"the fixed choice is persisted independently of other settings");
		Preset decoded = Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, fixed).getOrThrow();
		assertEquals(FluvialWorldPolicy.PRECOMPUTED_SET_ONLY, decoded.copy().fluvialErosion().worldPolicy);

		fixed.getAsJsonObject("fluvialErosion").addProperty("worldPolicy", "unknown");
		assertTrue(Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, fixed).error().isPresent(),
			"an unknown world policy is rejected");
	}

	@Test
	void invalidValuesAndOldModuleAreErrors() {
		String[] fields = {"erosionStrength", "valleyWidth", "lakeAmount", "maximumComputedIslands"};
		double[] invalid = {1.01, 0.66, Math.nextDown(0.25), 0};
		for (int i = 0; i < fields.length; i++) {
			JsonObject input = encode(Presets.makeRTFDefault());
			JsonObject settings = defaultModule();
			settings.addProperty(fields[i], invalid[i]);
			input.add("fluvialErosion", settings);
			assertTrue(Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, input).error().isPresent(), fields[i]);
		}
		JsonObject input = encode(Presets.makeRTFDefault());
		JsonObject settings = defaultModule();
		settings.addProperty("quality", "unknown");
		input.add("fluvialErosion", settings);
		assertTrue(Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, input).error().isPresent());
		var old = new JsonObject();
		for (String name : new String[] {"basics", "waterAndErosion", "sedimentAndHillslope", "channelAndHistory", "forcing", "solver"}) {
			old.add(name, new JsonObject());
		}
		input.add("fluvialErosion", old);
		String message = Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, input).error().orElseThrow().message();
		assertTrue(message.contains("quality"), message);
	}

	@Test
	void lowerLakeAmountsRoundTrip() {
		for (double amount : new double[] {0.25, 0.5}) {
			var preset = Presets.makeRTFDefault();
			preset.fluvialErosion().lakeAmount = amount;
			JsonObject encoded = encode(preset);
			Preset decoded = Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, encoded).getOrThrow();
			assertEquals(amount, decoded.fluvialErosion().lakeAmount);
			assertEquals(encoded, encode(decoded));
		}
	}

	@Test
	void descriptorsMatchTheFrozenCore() {
		assertEquals(PublicSettings.MAPPING_VERSION, FluvialInputFingerprint.PUBLIC_PARAMETERS_VERSION);
		assertEquals(6, FluvialSettingDescriptor.SETTINGS.size());
		assertRange("erosionStrength", PublicSettings.STRENGTH_MIN, PublicSettings.STRENGTH_MAX, PublicSettings.STRENGTH_DEFAULT);
		assertRange("valleyWidth", PublicSettings.VALLEY_WIDTH_MIN, PublicSettings.VALLEY_WIDTH_MAX, PublicSettings.VALLEY_WIDTH_DEFAULT);
		assertRange("lakeAmount", PublicSettings.LAKE_AMOUNT_MIN, PublicSettings.LAKE_AMOUNT_MAX, PublicSettings.LAKE_AMOUNT_DEFAULT);
		assertArrayEquals(new int[] {3 << 20, 6 << 20, 12 << 20, 24 << 20},
			java.util.Arrays.stream(FluvialQuality.values()).mapToInt(FluvialQuality::nodeBudget).toArray());
	}

	private static void assertRange(String id, double min, double max, double defaultValue) {
		var descriptor = FluvialSettingDescriptor.SETTINGS.stream().filter(entry -> entry.id().equals(id)).findFirst().orElseThrow();
		assertEquals(min, descriptor.minimum());
		assertEquals(max, descriptor.maximum());
		assertEquals(defaultValue, descriptor.defaultValue());
	}

	private static JsonObject defaultModule() {
		return FluvialErosionSettings.CODEC.encodeStart(JsonOps.INSTANCE, FluvialErosionSettings.makeDefault())
			.getOrThrow().getAsJsonObject();
	}

	private static JsonObject encode(Preset preset) {
		return Preset.DIRECT_CODEC.encodeStart(JsonOps.INSTANCE, preset).getOrThrow().getAsJsonObject();
	}
}
