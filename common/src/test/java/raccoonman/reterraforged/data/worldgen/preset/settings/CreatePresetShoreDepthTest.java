package raccoonman.reterraforged.data.worldgen.preset.settings;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import com.google.gson.JsonElement;
import com.mojang.serialization.JsonOps;

import raccoonman.reterraforged.world.worldgen.TestContexts;

/** The editor's Create button applies the same seabed and shore defaults as built-in presets. */
class CreatePresetShoreDepthTest {

	@BeforeAll
	static void bootstrapMinecraft() {
		TestContexts.bootstrapMinecraft();
	}

	@Test
	void createUsesTheDefaultModesAndNoLegacyDepthOverride() {
		Preset created = Presets.makeNewPreset();
		WorldSettings.Properties properties = created.world().properties;
		assertEquals(SeabedMode.UNCLAMPED, properties.seabedMode);
		assertEquals(ShoreProfileMode.COASTAL, properties.shoreProfile);
		assertEquals(0, properties.shoreDepth);
		assertEquals(encode(Presets.makeLegacyDefault()), encode(created));
	}

	private static JsonElement encode(Preset preset) {
		return Preset.DIRECT_CODEC.encodeStart(JsonOps.INSTANCE, preset).getOrThrow();
	}
}
