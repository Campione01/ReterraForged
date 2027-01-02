package raccoonman.reterraforged.world.worldgen.hydrology.rill;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import com.mojang.serialization.JsonOps;

import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Presets;
import raccoonman.reterraforged.data.worldgen.preset.settings.RiverSettings;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.hydrology.FluvialInputFingerprint;

class RillSettingsTest {
	@Test
	void rillsDefaultOnAndOffRoundTripsWithoutChangingTheCoreTerrainIdentity() {
		TestContexts.bootstrapMinecraft();
		var preset = Presets.makeRTFDefault();
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		var defaults = RiverSettings.CODEC.encodeStart(JsonOps.INSTANCE, preset.rivers()).getOrThrow().getAsJsonObject();
		assertFalse(defaults.has("rillsEnabled"), "the default leaves old preset bytes unchanged");
		assertTrue(RiverSettings.CODEC.parse(JsonOps.INSTANCE, defaults).getOrThrow().rillsEnabled);

		var off = preset.copy();
		off.rivers().rillsEnabled = false;
		assertFalse(off.copy().rivers().rillsEnabled);
		assertTrue(preset.rivers().rillsEnabled);
		var encoded = RiverSettings.CODEC.encodeStart(JsonOps.INSTANCE, off.rivers()).getOrThrow().getAsJsonObject();
		assertFalse(encoded.get("rillsEnabled").getAsBoolean());
		assertFalse(RiverSettings.CODEC.parse(JsonOps.INSTANCE, encoded).getOrThrow().rillsEnabled);
		assertEquals(FluvialInputFingerprint.from(preset), FluvialInputFingerprint.from(off));
	}
}
