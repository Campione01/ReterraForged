package raccoonman.reterraforged.data.worldgen.preset.settings.fluvial;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Set;
import java.util.Map;

import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import com.mojang.serialization.JsonOps;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.DoubleTag;
import net.minecraft.nbt.IntTag;
import net.minecraft.nbt.NbtOps;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.Presets;
import raccoonman.reterraforged.world.worldgen.TestContexts;

class Round6SettingsCodecTest {
	@BeforeAll
	static void bootstrap() {
		TestContexts.bootstrapMinecraft();
	}

	@Test
	void absentAndExplicitDefaultsEncodeIdentically() {
		var absent = decode("{}");
		var explicit = decode("""
			{"quality":"BALANCED","maximumComputedIslands":1,"erosionStrength":1.0,"valleyWidth":1.0,"lakeAmount":1.0,
			 "evolutionSeed":0,"landscapeAge":30,"sedimentTicks":100,"meanderTicks":100,"historyTicks":100,"densityTicks":100}
			""");
		assertEquals(FluvialQuality.BALANCED, absent.quality);
		assertEquals(1, absent.maximumComputedIslands);
		assertEquals(1.0, absent.erosionStrength);
		assertEquals(1.0, absent.valleyWidth);
		assertEquals(1.0, absent.lakeAmount);
		assertEquals(0, absent.evolutionSeed);
		assertEquals(FluvialRunoffProfile.CLIMATE_REDISTRIBUTED_V1, absent.runoffProfile);
		assertArrayEquals(new int[] {30, 100, 100, 100, 100}, shaping(absent));
		assertEquals(Set.of("quality", "maximumComputedIslands", "erosionStrength", "valleyWidth", "lakeAmount", "evolutionSeed"),
			encode(absent).getAsJsonObject().keySet());
		assertEquals(encode(absent), encode(explicit));
	}

	@Test
	void constructorsUseTheCodecRunoffDefaultUnlessExplicitlyOverridden() {
		var quality = FluvialQuality.BALANCED;
		var policy = FluvialWorldPolicy.FOLLOWS_EXPLORATION;
		var defaults = encode(decode("{}"));
		for (var settings : new FluvialErosionSettings[] {
			new FluvialErosionSettings(quality, 1, 1, 1, 1, 0),
			new FluvialErosionSettings(quality, 1, 1, 1, 1, 0, policy),
			new FluvialErosionSettings(quality, 1, 1, 1, 1, 0, 30, 100, 100, 100, 100),
			new FluvialErosionSettings(quality, 1, 1, 1, 1, 0, 30, 100, 100, 100, 100, policy)
		}) {
			assertEquals(FluvialErosionSettings.DEFAULT_RUNOFF_PROFILE, settings.runoffProfile);
			assertEquals(defaults, encode(settings));
		}
		var legacy = new FluvialErosionSettings(quality, 1, 1, 1, 1, 0, 30, 100, 100, 100, 100, policy, FluvialRunoffProfile.LEGACY);
		assertEquals("legacy", encode(legacy.copy()).getAsJsonObject().get("runoffProfile").getAsString());
	}

	@Test
	void presetReadsMissingModuleAndPreservesPartialLegacyValues() {
		var preset = Presets.makeRTFDefault();
		JsonObject input = Preset.DIRECT_CODEC.encodeStart(JsonOps.INSTANCE, preset).getOrThrow().getAsJsonObject();
		assertFalse(input.has("fluvialErosion"));
		var absent = Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, input).getOrThrow().fluvialErosion();
		assertEquals(encode(FluvialErosionSettings.makeDefault()), encode(absent));
		assertEquals(FluvialRunoffProfile.CLIMATE_REDISTRIBUTED_V1, absent.runoffProfile);

		input.add("fluvialErosion", JsonParser.parseString("{\"quality\":\"FAST\",\"valleyWidth\":0.6666666666666666}"));
		var legacy = Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, input).getOrThrow().fluvialErosion();
		assertEquals(FluvialQuality.FAST, legacy.quality);
		assertEquals(2.0 / 3.0, legacy.valleyWidth);
		assertEquals(1, legacy.maximumComputedIslands);
		assertEquals(FluvialRunoffProfile.CLIMATE_REDISTRIBUTED_V1, legacy.runoffProfile);
		assertArrayEquals(new int[] {30, 100, 100, 100, 100}, shaping(legacy));

		input.add("fluvialErosion", JsonParser.parseString("{\"runoffProfile\":\"legacy\"}"));
		var explicitLegacy = Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, input).getOrThrow();
		assertEquals(FluvialRunoffProfile.LEGACY, explicitLegacy.fluvialErosion().runoffProfile);
		var written = Preset.DIRECT_CODEC.encodeStart(JsonOps.INSTANCE, explicitLegacy).getOrThrow().getAsJsonObject();
		assertEquals("legacy", written.getAsJsonObject("fluvialErosion").get("runoffProfile").getAsString());

		input.add("fluvialErosion", JsonNull.INSTANCE);
		assertTrue(Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, input).error().isPresent());
	}

	@Test
	void discreteChoicesAndExactIntegralSpellingsDecode() {
		for (int age : new int[] {15, 30, 45, 60}) {
			assertEquals(age, decode("{\"landscapeAge\":" + age + ".0}").landscapeAge);
		}
		assertEquals(100, decode("{\"sedimentTicks\":1e2}").sedimentTicks);
		assertEquals(Integer.MIN_VALUE, decode("{\"evolutionSeed\":-2147483648}").evolutionSeed);
		assertEquals(Integer.MAX_VALUE, decode("{\"evolutionSeed\":2147483647}").evolutionSeed);
		assertArrayEquals(new int[] {15, 50, 50, 50, 50}, shaping(decode("""
			{"landscapeAge":15,"sedimentTicks":50,"meanderTicks":50,"historyTicks":50,"densityTicks":50}
			""")));
		assertArrayEquals(new int[] {60, 200, 150, 150, 200}, shaping(decode("""
			{"landscapeAge":60,"sedimentTicks":200,"meanderTicks":150,"historyTicks":150,"densityTicks":200}
			""")));
		assertRejected("landscapeAge", new JsonPrimitive(31));
		assertRejected("landscapeAge", new JsonPrimitive(75));
		assertRejected("maximumComputedIslands", new JsonPrimitive(6));
		assertRejected("sedimentTicks", new JsonPrimitive(49));
		assertRejected("meanderTicks", new JsonPrimitive(151));
		assertRejected("historyTicks", new JsonPrimitive(49));
		assertRejected("densityTicks", new JsonPrimitive(201));
	}

	@Test
	void integerFieldsRejectTypesFractionsAndOverflowBeforeCoercion() {
		Map.of("maximumComputedIslands", 2, "evolutionSeed", 11, "landscapeAge", 30, "sedimentTicks", 100,
			"meanderTicks", 100, "historyTicks", 100, "densityTicks", 100).forEach((field, valid) -> {
				assertRejected(field, new JsonPrimitive(valid.toString()));
				assertRejected(field, new JsonPrimitive(true));
				assertRejected(field, JsonNull.INSTANCE);
				assertRejected(field, JsonParser.parseString(valid + ".0000000000000000001"));
				assertRejected(field, new JsonPrimitive(4_294_967_296L + valid));
			});
	}

	@Test
	void doublesAndQualityRejectInvalidPresentValues() {
		for (String field : new String[] {"erosionStrength", "valleyWidth", "lakeAmount"}) {
			assertRejected(field, new JsonPrimitive("1.0"));
			assertRejected(field, new JsonPrimitive(true));
			assertRejected(field, new JsonPrimitive(Double.NaN));
			assertRejected(field, new JsonPrimitive(Double.POSITIVE_INFINITY));
			assertRejected(field, JsonNull.INSTANCE);
		}
		assertRejected("erosionStrength", JsonParser.parseString("0.49999999999999999999"));
		assertRejected("valleyWidth", new JsonPrimitive(Math.nextDown(2.0 / 3.0)));
		assertRejected("lakeAmount", new JsonPrimitive(Math.nextUp(2.0)));
		assertRejected("quality", new JsonPrimitive("UNKNOWN"));
		assertRejected("quality", new JsonPrimitive(1));
		assertRejected("quality", JsonNull.INSTANCE);
		assertRejected("timeBudgetSeconds", new JsonPrimitive(12));
	}

	@Test
	void fullConstructionCopyAndNbtPreserveAllFields() {
		var settings = new FluvialErosionSettings(FluvialQuality.DETAILED, 5, 0.5, 2.0 / 3.0, 2.0, -11, 45, 125, 75, 150, 200);
		var copy = settings.copy();
		assertEquals(encode(settings), encode(copy));
		copy.landscapeAge = 15;
		assertEquals(45, settings.landscapeAge);

		CompoundTag tag = assertInstanceOf(CompoundTag.class, FluvialErosionSettings.CODEC.encodeStart(NbtOps.INSTANCE, settings).getOrThrow());
		assertInstanceOf(IntTag.class, tag.get("landscapeAge"));
		assertInstanceOf(DoubleTag.class, tag.get("valleyWidth"));
		assertEquals(encode(settings), encode(FluvialErosionSettings.CODEC.parse(NbtOps.INSTANCE, tag).getOrThrow()));
		tag.putDouble("landscapeAge", 45.25);
		assertTrue(FluvialErosionSettings.CODEC.parse(NbtOps.INSTANCE, tag).error().isPresent());
	}

	@Test
	void preparationBudgetHasItsOwnStrictRequestCodec() {
		var codec = FluvialPreparationOptions.CODEC;
		assertEquals(FluvialPreparationOptions.DEFAULT, codec.parse(JsonOps.INSTANCE, new JsonObject()).getOrThrow());
		JsonElement explicitDefault = JsonParser.parseString("{\"timeBudgetSeconds\":0}");
		assertEquals(FluvialPreparationOptions.DEFAULT, codec.parse(JsonOps.INSTANCE, explicitDefault).getOrThrow());
		var max = new FluvialPreparationOptions(Integer.MAX_VALUE);
		JsonElement request = JsonParser.parseString("{\"timeBudgetSeconds\":2147483647}");
		assertEquals(max, codec.parse(JsonOps.INSTANCE, request).getOrThrow());
		assertEquals(request, codec.encodeStart(JsonOps.INSTANCE, max).getOrThrow());
		for (String invalid : new String[] {"-1", "2147483648", "4294967297", "0.5", "\"1\"", "null", "false"}) {
			JsonElement input = JsonParser.parseString("{\"timeBudgetSeconds\":" + invalid + "}");
			assertTrue(codec.parse(JsonOps.INSTANCE, input).error().isPresent(), invalid);
		}
		assertTrue(codec.parse(JsonOps.INSTANCE, JsonParser.parseString("{\"densityTicks\":100}")).error().isPresent());
	}

	private static void assertRejected(String field, JsonElement value) {
		var input = new JsonObject();
		input.add(field, value);
		assertTrue(FluvialErosionSettings.CODEC.parse(JsonOps.INSTANCE, input).error().isPresent(), () -> field + " = " + value);
	}

	private static FluvialErosionSettings decode(String json) {
		return FluvialErosionSettings.CODEC.parse(JsonOps.INSTANCE, JsonParser.parseString(json)).getOrThrow();
	}

	private static JsonElement encode(FluvialErosionSettings settings) {
		return FluvialErosionSettings.CODEC.encodeStart(JsonOps.INSTANCE, settings).getOrThrow();
	}

	private static int[] shaping(FluvialErosionSettings settings) {
		return new int[] {settings.landscapeAge, settings.sedimentTicks, settings.meanderTicks, settings.historyTicks, settings.densityTicks};
	}
}
