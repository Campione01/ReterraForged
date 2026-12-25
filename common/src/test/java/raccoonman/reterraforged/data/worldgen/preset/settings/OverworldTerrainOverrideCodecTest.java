package raccoonman.reterraforged.data.worldgen.preset.settings;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashMap;
import java.util.Map;

import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import net.minecraft.resources.ResourceLocation;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import raccoonman.reterraforged.world.worldgen.TestContexts;

class OverworldTerrainOverrideCodecTest {
	@BeforeAll
	static void bootstrap() {
		TestContexts.bootstrapMinecraft();
	}

	@Test
	void missingOverridesKeepDefaultPresetBytes() {
		var encoded = Preset.DIRECT_CODEC.encodeStart(JsonOps.INSTANCE, TestContexts.preset()).getOrThrow().getAsJsonObject();
		assertFalse(encoded.has("overworldTerrainOverrides"));
		var decoded = Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, encoded).getOrThrow();
		assertTrue(decoded.overworldTerrainOverrides().isEmpty());
		assertEquals(encoded, Preset.DIRECT_CODEC.encodeStart(JsonOps.INSTANCE, decoded).getOrThrow());
	}

	@Test
	void explicitKindsAndExclusionsRoundTripAndCopy() {
		var parallel = ResourceLocation.parse("rotp_d4c:parallel_world");
		var otherworld = ResourceLocation.parse("confluence_dimension_patch:otherworld");
		var input = new HashMap<>(Map.of(
			parallel, new OverworldTerrainOverride(OverworldTerrainOverride.Kind.TERRAIN, false),
			otherworld, new OverworldTerrainOverride(OverworldTerrainOverride.Kind.MIRROR, true)));
		var expected = Map.copyOf(input);
		var preset = TestContexts.preset().withOverworldTerrainOverrides(input);
		input.clear();
		var encoded = Preset.DIRECT_CODEC.encodeStart(JsonOps.INSTANCE, preset).getOrThrow();
		assertEquals(expected, Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, encoded).getOrThrow().overworldTerrainOverrides());
		assertEquals(expected, preset.copy().overworldTerrainOverrides());
		assertThrows(UnsupportedOperationException.class, () -> preset.overworldTerrainOverrides().clear());
	}

	@Test
	void unknownKindIsRejected() {
		var invalid = JsonParser.parseString("{\"kind\":\"unknown\",\"exclude\":true}");
		assertTrue(OverworldTerrainOverride.CODEC.parse(JsonOps.INSTANCE, invalid).error().isPresent());
	}
}
