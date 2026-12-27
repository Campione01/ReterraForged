package raccoonman.reterraforged.data.worldgen.preset.settings;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;

import raccoonman.reterraforged.data.worldgen.preset.settings.ClimateSettings.BiomeShape;

/** The settings of the cave biomes stand beside those of the surface, and only where something was changed. */
class UndergroundBiomeSettingsCodecTest {
	private static final Set<String> SURFACE = Set.of("biomeSize", "macroNoiseSize", "biomeWarpScale", "biomeWarpStrength");

	@Test
	void untouchedSettingsAreNotWrittenAndTheSquaresAreAsLargeAsTheBiomes() {
		// A preset file may have any size of the biomes; that of the squares has its limits.
		for (var sizes : Map.of(225, 225, 402, 402, 20, 50, 9000, 2000).entrySet()) {
			var shape = new BiomeShape(sizes.getKey(), 8, 150, 80);
			JsonObject json = encode(shape);
			assertEquals(SURFACE, json.keySet());
			BiomeShape read = decode(json);
			assertEquals(sizes.getValue(), read.undergroundBiomeSize);
			assertEquals(64, read.undergroundBiomeVerticalSize);
			assertEquals(0.25F, read.undergroundBiomeCoverage);
			assertEquals(0.75F, read.undergroundBiomeClimateInfluence);
			assertTrue(read.undergroundBiomeBanding);
		}
	}

	@Test
	void changedValuesSurviveSavingAndCopying() {
		JsonElement expected = JsonParser.parseString("""
			{"biomeSize":225,"macroNoiseSize":8,"biomeWarpScale":150,"biomeWarpStrength":80,"undergroundBiomeSize":300,"undergroundBiomeVerticalSize":32,
			"undergroundBiomeCoverage":0.5,"undergroundBiomeClimateInfluence":0.0,"undergroundBiomeBanding":false}""");
		BiomeShape read = decode(expected);
		assertEquals(expected, encode(read));
		assertEquals(expected, encode(read.copy()));
	}

	@Test
	void wrongValuesAreRefused() {
		for (String wrong : List.of("\"undergroundBiomeSize\":49", "\"undergroundBiomeSize\":2001", "\"undergroundBiomeVerticalSize\":15", "\"undergroundBiomeVerticalSize\":513",
				"\"undergroundBiomeCoverage\":1.01", "\"undergroundBiomeCoverage\":-0.1", "\"undergroundBiomeClimateInfluence\":2", "\"undergroundBiomeBanding\":1")) {
			JsonElement json = JsonParser.parseString("{\"biomeSize\":225,\"macroNoiseSize\":8,\"biomeWarpScale\":150,\"biomeWarpStrength\":80," + wrong + "}");
			assertTrue(BiomeShape.CODEC.parse(JsonOps.INSTANCE, json).isError(), wrong);
		}
	}

	private static JsonObject encode(BiomeShape shape) {
		return BiomeShape.CODEC.encodeStart(JsonOps.INSTANCE, shape).getOrThrow().getAsJsonObject();
	}

	private static BiomeShape decode(JsonElement json) {
		return BiomeShape.CODEC.parse(JsonOps.INSTANCE, json).getOrThrow();
	}
}
