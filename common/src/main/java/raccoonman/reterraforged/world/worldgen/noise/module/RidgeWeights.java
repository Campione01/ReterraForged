package raccoonman.reterraforged.world.worldgen.noise.module;

/** Prepare octave weights once, before NoiseGraph chooses the lattice for rules 9. */
final class RidgeWeights {
	private static final float FALLBACK_GAIN = 0.01F;

	private RidgeWeights() {}

	static Noise prepare(Noise leaf) {
		// Check the bounds used to normalize the sum. Most leaves advertise 0..1 even if the sum overflowed.
		if (leaf instanceof Perlin p && !usable(p.gain(), p.min(), p.max())) {
			return new Perlin(p.seed(), p.frequency(), p.octaves(), p.lacunarity(), FALLBACK_GAIN, p.interpolation());
		}
		if (leaf instanceof Perlin2 p && !usable(p.gain(), p.min(), p.max())) {
			return new Perlin2(p.seed(), p.frequency(), p.octaves(), p.lacunarity(), FALLBACK_GAIN, p.interpolation());
		}
		if (leaf instanceof Simplex p && !usable(p.gain(), p.min(), p.max())) {
			return new Simplex(p.frequency(), p.octaves(), p.lacunarity(), FALLBACK_GAIN, p.interpolation());
		}
		if (leaf instanceof Simplex2 p && !usable(p.gain(), p.min(), p.max())) {
			return new Simplex2(p.frequency(), p.octaves(), p.lacunarity(), FALLBACK_GAIN, p.interpolation());
		}
		if (leaf instanceof Cubic p && !usable(p.gain(), p.minValue(), p.maxValue())) {
			return new Cubic(p.frequency(), p.octaves(), p.lacunarity(), FALLBACK_GAIN);
		}
		if (leaf instanceof PerlinRidge p && (invalid(p.lacunarity(), p.octaves()) || !usable(p.gain(), p.min(), p.max())
				|| p.spectralWeights().length != p.octaves())) {
			return new PerlinRidge(p.frequency(), count(p.octaves()), spacing(p.lacunarity(), p.spectralWeights(), p.octaves()),
				gain(p.gain(), p.min(), p.max()), p.interpolation());
		}
		if (leaf instanceof Billow p && (invalid(p.lacunarity(), p.octaves()) || !usable(p.gain(), p.min(), p.max())
				|| p.spectralWeights().length != p.octaves())) {
			return new Billow(p.frequency(), count(p.octaves()), spacing(p.lacunarity(), p.spectralWeights(), p.octaves()),
				gain(p.gain(), p.min(), p.max()), p.interpolation());
		}
		if (leaf instanceof SimplexRidge p && (invalid(p.lacunarity(), p.octaves()) || !usable(p.gain(), p.min(), p.max())
				|| !Float.isFinite(p.spectralWeights()[count(p.octaves()) - 1]))) {
			return new SimplexRidge(p.frequency(), count(p.octaves()), spacing(p.lacunarity(), p.spectralWeights(), p.octaves()),
				gain(p.gain(), p.min(), p.max()), p.interpolation());
		}
		return leaf;
	}

	private static int count(int octaves) {
		return Math.clamp(octaves, 1, 30);
	}

	private static boolean invalid(float spacing, int octaves) {
		return !(spacing > 0) || !Float.isFinite(spacing) || octaves != count(octaves);
	}

	private static float spacing(float value, float[] weights, int octaves) {
		return value > 0 && Float.isFinite(value) && (octaves <= 0 || Float.isFinite(weights[count(octaves) - 1])) ? value : 1.0F;
	}

	private static boolean usable(float gain, float min, float max) {
		return Float.isFinite(gain) && Float.isFinite(min) && Float.isFinite(max);
	}

	private static float gain(float value, float min, float max) {
		return usable(value, min, max) ? value : FALLBACK_GAIN;
	}
}
