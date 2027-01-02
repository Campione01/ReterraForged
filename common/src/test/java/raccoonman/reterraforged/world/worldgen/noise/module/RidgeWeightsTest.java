package raccoonman.reterraforged.world.worldgen.noise.module;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import com.mojang.serialization.JsonOps;

import raccoonman.reterraforged.data.worldgen.preset.settings.ClimateSettings.BiomeNoise;
import raccoonman.reterraforged.data.worldgen.preset.settings.ClimateSettings.BiomeNoise.EdgeType;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialTransportTestBootstrap;
import raccoonman.reterraforged.world.worldgen.noise.function.Interpolation;

class RidgeWeightsTest {
	private static final Interpolation CURVE = Interpolation.CURVE3;

	@BeforeAll
	static void bootstrap() {
		FluvialTransportTestBootstrap.bootstrap();
	}

	@Test
	void zeroSpacingIsPartOfTheOldRegistrySealAndTheOldSample() {
		for (Noise leaf : new Noise[] {new PerlinRidge(0.125F, 2, 0, 0.5F, CURVE), new Billow(0.125F, 2, 0, 0.5F, CURVE)}) {
			var encoded = Noise.DIRECT_CODEC.encodeStart(JsonOps.INSTANCE, leaf).getOrThrow();
			assertEquals(0.0F, encoded.getAsJsonObject().get("lacunarity").getAsFloat());
			Noise loaded = Noise.DIRECT_CODEC.parse(JsonOps.INSTANCE, encoded).getOrThrow();
			for (int version = 0; version <= 8; version++) {
				Noise old = NoiseGraph.bind(loaded, version, 1);
				assertSame(loaded, old);
				assertEquals(leaf instanceof Billow ? 0.0F : 1.0F, old.compute(4, 0, 0));
			}
			Noise current = NoiseGraph.bind(loaded, 9, 1);
			assertEquals(leaf instanceof Billow ? 0.21875F : 0.78125F, current.compute(4, 0, 0));
			assertEquals(encoded, Noise.DIRECT_CODEC.encodeStart(JsonOps.INSTANCE, loaded).getOrThrow());
		}
	}

	@Test
	void normalAndSmallBiomeEdgesKeepTheOriginalSpectraAndBounds() {
		compare(2.0F, 0.975F, new float[] {1, 0.5F, 0.25F}, 1.75F);
		compare(0.5F, 0.001F, new float[] {1, 2, 4}, 3.008F);
		compare(0.5F, 0.0F, new float[] {1, 2, 4}, 3.0F);
	}

	private static void compare(float lacunarity, float gain, float[] weights, float max) {
		same(new PerlinRidge(1, 3, lacunarity, gain, CURVE, weights, 0, max),
			new PerlinRidge(1, 3, lacunarity, gain, CURVE));
		same(new Billow(1, 3, lacunarity, gain, CURVE, weights, 0, max),
			new Billow(1, 3, lacunarity, gain, CURVE));
		same(new SimplexRidge(1, 3, lacunarity, gain, CURVE, weights, 0, Simplex2.max(3, gain)),
			new SimplexRidge(1, 3, lacunarity, gain, CURVE));
	}

	@Test
	void aFiniteFileGainCanOverflowTheSecondPerlinOctaveAtABiomeEdge() {
		for (var type : new EdgeType[] {EdgeType.PERLIN, EdgeType.PERLIN2}) {
			var edge = new BiomeNoise(type, 1, 2, 1e20F, 2, 1);
			var file = BiomeNoise.CODEC.encodeStart(JsonOps.INSTANCE, edge).getOrThrow();
			Noise graph = BiomeNoise.CODEC.parse(JsonOps.INSTANCE, file).getOrThrow().build(17);
			assertSame(graph, NoiseGraph.bind(graph, 8, 1));
			assertTrue(Float.isNaN(graph.compute(1, 1, 0)));

			Noise fixed = NoiseGraph.bind(graph, 9, 1);
			assertEquals(0.0F, fixed.compute(1, 1, 0));
			assertEquals(new BiomeNoise(type, 1, 2, 0.01F, 2, 1).build(17), fixed);
		}
	}

	@Test
	void everyOctaveFamilyKeepsFiniteBoundsAndRebuildsOverflowedBounds() {
		Noise[] overflow = leaves(-1e20F), expected = leaves(0.01F);
		for (int i = 0; i < overflow.length; i++) {
			assertSame(overflow[i], NoiseGraph.bind(overflow[i], 8, 1));
			Noise fixed = NoiseGraph.bind(overflow[i], 9, 1);
			assertEquals(expected[i], fixed);
			assertTrue(Float.isFinite(fixed.compute(1, 1, 0)));
		}
		for (Noise valid : leaves(1e8F)) assertSame(valid, NoiseGraph.bind(valid, 9, 1));
	}

	private static Noise[] leaves(float gain) {
		var curve = Interpolation.CURVE4;
		return new Noise[] {
			new Perlin(17, 0.25F, 4, 2, gain, curve), new Perlin2(17, 0.25F, 4, 2, gain, curve),
			new Simplex(0.25F, 4, 2, gain, curve), new Simplex2(0.25F, 4, 2, gain, curve),
			new Cubic(0.25F, 4, 2, gain), new SimplexRidge(0.25F, 4, 2, gain, curve),
			new PerlinRidge(0.25F, 4, 2, gain, curve), new Billow(0.25F, 4, 2, gain, curve)
		};
	}

	@Test
	void aFiniteGainCanOverflowTheDerivedMaximum() {
		var ridge = new PerlinRidge(1, 4, 2, -1e20F, CURVE);
		var billow = new Billow(1, 4, 2, -1e20F, CURVE);
		assertTrue(Float.isNaN(ridge.max()));
		assertTrue(Float.isNaN(billow.max()));
		assertSame(ridge, NoiseGraph.bind(ridge, 8, 1));
		assertSame(billow, NoiseGraph.bind(billow, 8, 1));

		var fixedRidge = (PerlinRidge) NoiseGraph.bind(ridge, 9, 1);
		var fixedBillow = (Billow) NoiseGraph.bind(billow, 9, 1);
		assertEquals(0.01F, fixedRidge.gain());
		assertEquals(0.01F, fixedBillow.gain());
		assertTrue(Float.isFinite(fixedRidge.max()));
		assertTrue(Float.isFinite(fixedBillow.max()));
		assertEquals(1.0F, fixedRidge.compute(0, 0, 0));
		assertEquals(0.0F, fixedBillow.compute(0, 0, 0));
	}

	@Test
	void unusableSpectraAreReplacedOnlyAtBinding() {
		same(new PerlinRidge(1, 4, 1, 0.01F, CURVE), new PerlinRidge(1, 4, 0, 0, CURVE));
		same(new Billow(1, 4, 1, 0.01F, CURVE), new Billow(1, 4, Float.MIN_VALUE, 0, CURVE));
		same(new SimplexRidge(1, 4, 1, 0.01F, CURVE), new SimplexRidge(1, 4, 0, Float.NaN, CURVE));
		assertEquals(1, ((Billow) NoiseGraph.bind(new Billow(1, 0, 2, 1, CURVE), 9, 1)).octaves());
		var ridge = new PerlinRidge(1, 31, 1, 1, CURVE);
		assertEquals(30, ((PerlinRidge) NoiseGraph.bind(ridge, 9, 1)).spectralWeights().length);
		var wide = (WideLattice) NoiseGraph.bind(new SimplexRidge(1, 31, 2, 1, CURVE), 9, 1);
		assertEquals(30, ((SimplexRidge) wide.source()).octaves());
	}

	private static void same(Noise expected, Noise actual) {
		float value = NoiseGraph.bind(actual, 9, 1).compute(-0.375F, 3.25F, 42);
		assertTrue(Float.isFinite(value));
		assertEquals(Float.floatToRawIntBits(expected.compute(-0.375F, 3.25F, 42)), Float.floatToRawIntBits(value));
	}
}
