package raccoonman.reterraforged.world.worldgen.noise.module;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import com.mojang.serialization.Codec;
import com.mojang.serialization.JsonOps;

import raccoonman.reterraforged.data.worldgen.preset.settings.ClimateSettings.BiomeNoise;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialTransportTestBootstrap;
import raccoonman.reterraforged.world.worldgen.noise.function.Interpolation;

class OctaveCountTest {
	@BeforeAll
	static void bootstrap() {
		FluvialTransportTestBootstrap.bootstrap();
	}

	@Test
	void biomeEdgesRejectAnInvalidSignalIndexBeforeBuildingTheRegistry() {
		check(BiomeNoise.CODEC, new BiomeNoise(BiomeNoise.EdgeType.SIMPLEX2, 1, 4, 5.5F, 10, 1));
	}

	@Test
	void directFilesRejectAnInvalidCountBeforeAllocatingWeights() {
		check(Noise.DIRECT_CODEC, new PerlinRidge(1, 1, 2, 0.5F, Interpolation.CURVE3));
		check(Noise.DIRECT_CODEC, new Billow(1, 1, 2, 0.5F, Interpolation.CURVE3));
	}

	private static <T> void check(Codec<T> codec, T recipe) {
		var json = codec.encodeStart(JsonOps.INSTANCE, recipe).getOrThrow().getAsJsonObject();
		for (int count : new int[] {json.get("octaves").getAsInt(), 0}) {
			json.addProperty("octaves", count);
			var loaded = codec.parse(JsonOps.INSTANCE, json).getOrThrow();
			assertEquals(json, codec.encodeStart(JsonOps.INSTANCE, loaded).getOrThrow());
		}
		json.addProperty("octaves", -1);
		String error = codec.parse(JsonOps.INSTANCE, json).error().orElseThrow().message();
		assertTrue(error.contains("octaves must not be negative, got -1"), error);
	}
}
