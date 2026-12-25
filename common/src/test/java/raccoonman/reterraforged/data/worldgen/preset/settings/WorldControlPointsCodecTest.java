package raccoonman.reterraforged.data.worldgen.preset.settings;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.mojang.serialization.JsonOps;
import org.junit.jupiter.api.Test;

class WorldControlPointsCodecTest {
	@Test
	void acceptsOrderedFiniteTerrainControlPoints() {
		var result = WorldSettings.ControlPoints.CODEC.encodeStart(JsonOps.INSTANCE,
			new WorldSettings.ControlPoints(0.8F, 0.6F, 0.1F, 0.25F, 0.327F, 0.448F, 0.502F));

		assertTrue(result.result().isPresent());
	}

	@Test
	void rejectsDegenerateAndNonIncreasingTerrainControlPoints() {
		JsonObject allZero = points(0.0F, 0.0F, 0.0F, 0.0F, 0.0F);
		JsonObject inverted = points(0.1F, 0.25F, 0.327F, 0.448F, 0.05F);

		assertTrue(WorldSettings.ControlPoints.CODEC.parse(JsonOps.INSTANCE, allZero).error().isPresent());
		assertTrue(WorldSettings.ControlPoints.CODEC.parse(JsonOps.INSTANCE, inverted).error().isPresent());
		org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
			() -> new WorldSettings.ControlPoints(0.8F, 0.6F, 0, 0, 0, 0, 0).requireValid());
	}

	@Test
	void presetPatchRejectsInvalidEditorStateBeforeBuildingRegistries() {
		Preset preset = Presets.makeRTFDefault();
		preset.world().controlPoints.deepOcean = 0.0F;
		preset.world().controlPoints.inland = 0.0F;

		assertThrows(IllegalArgumentException.class, () -> preset.buildPatch(null));
	}

	private static JsonObject points(float deepOcean, float shallowOcean, float beach, float coast, float inland) {
		JsonObject object = new JsonObject();
		object.addProperty("deepOcean", deepOcean);
		object.addProperty("shallowOcean", shallowOcean);
		object.addProperty("beach", beach);
		object.addProperty("coast", coast);
		object.addProperty("inland", inland);
		return object;
	}
}
