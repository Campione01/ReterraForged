package raccoonman.reterraforged.data.worldgen.preset.settings;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;

import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.hydrology.FluvialInputFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.IslandDomainFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.StoredFormFiles;

/**
 * terrain.general.crossFadeRegionBorders: absent means false, false is never written, so older presets save unchanged and keep
 * their REALISTIC identities; true round-trips and, being part of the encoded terrain, gives the preset identities of its own.
 */
class CrossFadeRegionBordersCodecTest {
	private static final String FLAG = "crossFadeRegionBorders";
	/** a7f24b2's REALISTIC input fingerprint of the RTF default (FluvialInputFingerprintTest). */
	private static final String DEFAULT_INPUT = "3dd43cd5e64942d822a2e797725fc8b42491428840d7acb45fb65251f8ecf874";

	@BeforeAll
	static void bootstrapMinecraft() {
		TestContexts.bootstrapMinecraft();
	}

	@Test
	void absentMeansFalseAndNoBuiltInPresetWritesIt() {
		for (Preset preset : List.of(Presets.makeRTFDefault(), Presets.makeLegacyDefault(), Presets.makeLegacyVanillaish(), Presets.makeLegacyBeautiful(), Presets.makeLegacyLite(), Presets.makeLegacyHugeBiomes())) {
			assertFalse(preset.terrain().general.crossFadeRegionBorders);
			JsonObject json = encode(preset);
			assertFalse(general(json).has(FLAG), "the field is written while false");
			assertFalse(decode(json).terrain().general.crossFadeRegionBorders);
		}
		TerrainSettings.General old = new TerrainSettings.General(0, 1200, 0.98F, 1.0F, true, true);
		assertFalse(old.crossFadeRegionBorders);
		assertFalse(old.copy().crossFadeRegionBorders);
		JsonObject encoded = TerrainSettings.General.CODEC.encodeStart(JsonOps.INSTANCE, old).getOrThrow().getAsJsonObject();
		assertFalse(encoded.has(FLAG));
		assertFalse(TerrainSettings.General.CODEC.parse(JsonOps.INSTANCE, encoded).getOrThrow().crossFadeRegionBorders);
	}

	@Test
	void trueRoundTripsThroughBothCodecsAndCopies() {
		Preset preset = Presets.makeRTFDefault();
		preset.terrain().general.crossFadeRegionBorders = true;
		for (Preset model : List.of(preset, preset.copy())) {
			assertTrue(model.terrain().general.crossFadeRegionBorders);
			JsonObject json = encode(model);
			assertTrue(general(json).get(FLAG).getAsJsonPrimitive().isBoolean() && general(json).get(FLAG).getAsBoolean());
			Preset decoded = decode(json);
			assertTrue(decoded.terrain().general.crossFadeRegionBorders);
			assertEquals(json.toString(), encode(decoded).toString());
			JsonElement general = TerrainSettings.General.CODEC.encodeStart(JsonOps.INSTANCE, model.terrain().general).getOrThrow();
			assertTrue(general.getAsJsonObject().get(FLAG).getAsBoolean());
			assertTrue(TerrainSettings.General.CODEC.parse(JsonOps.INSTANCE, general).getOrThrow().crossFadeRegionBorders);
		}
	}

	@Test
	void falseAndAbsentPresetsSaveUnchanged() {
		JsonObject json = encode(Presets.makeRTFDefault());
		assertSavedUnchanged(json);
	}

	@Test
	void theOwnerPresetSavesUnchanged() throws Exception {
		String file = System.getenv("RTF_OWNER_PRESET");
		assumeTrue(file != null && !file.isBlank(), "RTF_OWNER_PRESET is not set");
		JsonObject owner = JsonParser.parseString(Files.readString(Path.of(file), StandardCharsets.UTF_8)).getAsJsonObject();
		assertFalse(general(owner).has(FLAG));
		assertSavedUnchanged(encode(decode(owner)));
	}

	@Test
	void onlyTrueChangesTheRealisticIdentities() {
		Preset absent = Presets.makeRTFDefault();
		Preset historical = TestContexts.legacyTerrain(absent.copy(), 16);
		// Producer 28 sealed this terrain without the rock inputs that producer 29 needs for river kinds.
		var strata = FluvialInputFingerprint.strata(historical, 0L, ignored -> {});
		var compact = FluvialInputFingerprint.forProducer(historical, strata, StoredFormFiles.COMPACT_FILES_PROD_ALGORITHM_VERSION);
		assertEquals(DEFAULT_INPUT, compact.value());
		assertNotEquals(compact, FluvialInputFingerprint.from(historical));
		JsonObject explicitFalse = encode(absent);
		general(explicitFalse).addProperty(FLAG, false);
		Preset off = decode(explicitFalse);
		Preset on = absent.copy();
		on.terrain().general.crossFadeRegionBorders = true;
		for (HydrologyMode mode : HydrologyMode.values()) {
			absent.rivers().hydrologyMode = mode;
			off.rivers().hydrologyMode = mode;
			on.rivers().hydrologyMode = mode;
			assertEquals(FluvialInputFingerprint.from(absent), FluvialInputFingerprint.from(off));
			assertEquals(IslandDomainFingerprint.from(absent), IslandDomainFingerprint.from(off));
			assertNotEquals(FluvialInputFingerprint.from(absent), FluvialInputFingerprint.from(on));
			assertNotEquals(IslandDomainFingerprint.from(absent), IslandDomainFingerprint.from(on));
		}
	}

	private static void assertSavedUnchanged(JsonObject json) {
		assertFalse(general(json).has(FLAG));
		JsonObject explicitFalse = json.deepCopy();
		general(explicitFalse).addProperty(FLAG, false);
		assertEquals(json.toString(), encode(decode(json)).toString(), "an absent field is written on save");
		assertEquals(json.toString(), encode(decode(explicitFalse)).toString(), "an explicit false is kept on save");
		// Preset.copy() may reorder the structure map, so only the copied terrain settings are compared.
		assertEquals(general(json).toString(), general(encode(decode(json).copy())).toString(), "a copy writes the field");
	}

	private static JsonObject general(JsonObject preset) {
		return preset.getAsJsonObject("terrain").getAsJsonObject("general");
	}

	private static JsonObject encode(Preset preset) {
		return Preset.DIRECT_CODEC.encodeStart(JsonOps.INSTANCE, preset).getOrThrow().getAsJsonObject();
	}

	private static Preset decode(JsonElement json) {
		return Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, json).getOrThrow();
	}
}
