package raccoonman.reterraforged.world.worldgen.noise.module;

import com.mojang.serialization.MapCodec;

import raccoonman.reterraforged.world.worldgen.noise.NoiseUtil;
import raccoonman.reterraforged.world.worldgen.noise.function.Interpolation;

/** Runtime sampler for a leaf whose lattice can cross the signed integer boundary. */
record WideLattice(Noise source) implements Noise {
	private static final double SKEW = (Math.sqrt(3.0) - 1.0) / 2.0;
	private static final double UNSKEW = (3.0 - Math.sqrt(3.0)) / 6.0;

	@Override
	public float compute(float x, float z, int seed) {
		return switch (this.source) {
			case Sin s -> wave(s, x, z, seed);
			case LegacyTemperature t -> t.temperature(NoiseUtil.wideSin(z, t.frequency()));
			case Worley w -> WideCells.sample(w, x, z, seed, w.frequency(), w.distance(), w.distanceFunction());
			case WorleyEdge w -> WideCells.sample(w, x, z, seed, w.frequency(), w.distance(), w.distanceFunction());
			case White w -> Math.abs(NoiseUtil.valCoord2D(seed, LatticeAxis.round(x * w.frequency()), LatticeAxis.round(z * w.frequency())));
			case Cubic c -> cubic(c, x * c.frequency(), z * c.frequency(), seed);
			case Simplex s -> simplex(x * s.frequency(), z * s.frequency(), seed, s.octaves(), s.lacunarity(),
				s.gain(), Simplex.SCALE, s.min(), s.max());
			case Simplex2 s -> simplex(x * s.frequency(), z * s.frequency(), seed, s.octaves(), s.lacunarity(),
				s.gain(), Simplex2.SCALE, s.min(), s.max());
			case SimplexRidge s -> ridge(x * s.frequency(), z * s.frequency(), seed, s.octaves(), s.lacunarity(),
				s.gain(), s.interpolation(), s.spectralWeights(), s.min(), s.max());
			case Perlin p -> perlin(x * p.frequency(), z * p.frequency(), p.seed(), p.octaves(), p.lacunarity(),
				p.gain(), p.interpolation(), false, p.min(), p.max());
			case Perlin2 p -> perlin(x * p.frequency(), z * p.frequency(), p.seed(), p.octaves(), p.lacunarity(),
				p.gain(), p.interpolation(), true, p.min(), p.max());
			case PerlinRidge p -> ridge(x * p.frequency(), z * p.frequency(), seed, p.octaves(), p.lacunarity(),
				p.gain(), p.interpolation(), p.spectralWeights(), p.min(), p.max());
			case Billow p -> 1.0F - ridge(x * p.frequency(), z * p.frequency(), seed, p.octaves(), p.lacunarity(),
				p.gain(), p.interpolation(), p.spectralWeights(), p.min(), p.max());
			default -> throw new IllegalArgumentException("Unknown lattice " + this.source);
		};
	}

	private static float wave(Sin s, float x, float z, int seed) {
		float a = s.alpha().compute(x, z, seed);
		float value = a == 0 ? NoiseUtil.wideSin(x, s.frequency())
			: a == 1 ? NoiseUtil.wideSin(z, s.frequency())
			: NoiseUtil.lerp(NoiseUtil.wideSin(x, s.frequency()), NoiseUtil.wideSin(z, s.frequency()), a);
		return NoiseUtil.map(value, -1, 1, 2);
	}

	private static float cubic(Cubic c, float x, float z, int seed) {
		float sum = cubic(x, z, seed);
		float amp = 1.0F;
		for (int i = 1; i < c.octaves(); i++) {
			x *= c.lacunarity();
			z *= c.lacunarity();
			amp *= c.gain();
			sum += cubic(x, z, seed + i) * amp;
		}
		return NoiseUtil.map(sum, c.minValue(), c.maxValue(), c.maxValue() - c.minValue());
	}

	static float cubic(float x, float z, int seed) {
		int i = LatticeAxis.index(x), j = LatticeAxis.index(z);
		float dx = LatticeAxis.offset(x, i), dz = LatticeAxis.offset(z, j);
		return NoiseUtil.cubicLerp(row(seed, i, j - 1, dx), row(seed, i, j, dx),
			row(seed, i, j + 1, dx), row(seed, i, j + 2, dx), dz) * 0.44444445F;
	}

	private static float row(int seed, int i, int j, float dx) {
		return NoiseUtil.cubicLerp(NoiseUtil.valCoord2D(seed, i - 1, j), NoiseUtil.valCoord2D(seed, i, j),
			NoiseUtil.valCoord2D(seed, i + 1, j), NoiseUtil.valCoord2D(seed, i + 2, j), dx);
	}

	private static float perlin(float x, float z, int seed, int count, float step, float gain,
			Interpolation curve, boolean rotated, float min, float max) {
		float value = 0.0F, amp = gain;
		for (int i = 0; i < count; i++) {
			value += sample(x, z, seed + i, curve, rotated) * amp;
			x *= step;
			z *= step;
			amp *= gain;
		}
		return NoiseUtil.map(value, min, max, max - min);
	}

	private static float simplex(float x, float z, int seed, int count, float step, float gain,
			float scale, float min, float max) {
		float sum = 0.0F, amp = 1.0F;
		for (int i = 0; i < count; i++) {
			sum += simplex(x, z, seed + i, scale) * amp;
			x *= step;
			z *= step;
			amp *= gain;
		}
		return NoiseUtil.map(sum, min, max, max - min);
	}

	static float simplex(float x, float z, int seed, float scale) {
		// Keep the old rounding whenever both floors and their sum fit.
		float t = (x + z) * Simplex.SKEW;
		if (Math.abs(x + t) < 0x1p31F && Math.abs(z + t) < 0x1p31F) {
			int i = NoiseUtil.floor(x + t), j = NoiseUtil.floor(z + t);
			long sum = (long) i + j;
			if (sum == (int) sum) return Simplex.unskew(x, z, i, j, seed, scale);
		}

		// Unskew the fractional part of the cell. Only the gradient hash is periodic in 32 bits.
		double skew = ((double) x + z) * SKEW;
		double u = x + skew, v = z + skew;
		double i = Math.floor(u), j = Math.floor(v);
		double du = u - i, dv = v - j, shift = (du + dv) * UNSKEW;
		float dx = (float) (du - shift), dz = (float) (dv - shift);
		return Simplex.corners((int) (long) (i % 0x1p32), (int) (long) (j % 0x1p32), dx, dz, seed, scale);
	}

	private float ridge(float x, float z, int seed, int count, float step, float gain,
			Interpolation curve, float[] weights, float min, float max) {
		boolean simplex = this.source instanceof SimplexRidge;
		float value = 0.0F, amp = 2.0F, weight = 1.0F;
		for (int i = 0; i < count; i++) {
			float raw = simplex ? simplex(x, z, seed + i, Simplex2.SCALE) : sample(x, z, seed + i, curve, false);
			float signal = 1.0F - Math.abs(raw);
			signal *= signal;
			signal *= weight;
			weight = NoiseUtil.clamp(signal * amp, 0.0F, 1.0F);
			value += signal * weights[i];
			x *= step;
			z *= step;
			amp *= gain;
		}
		return NoiseUtil.map(value, min, max, Math.abs(max - min));
	}

	static float sample(float x, float z, int seed, Interpolation curve, boolean rotated) {
		int i = LatticeAxis.index(x), j = LatticeAxis.index(z);
		float dx = LatticeAxis.offset(x, i), dz = LatticeAxis.offset(z, j);
		float xs = curve.apply(dx), zs = curve.apply(dz);
		float a = NoiseUtil.lerp(gradient(seed, i, j, dx, dz, rotated), gradient(seed, i + 1, j, dx - 1, dz, rotated), xs);
		float b = NoiseUtil.lerp(gradient(seed, i, j + 1, dx, dz - 1, rotated), gradient(seed, i + 1, j + 1, dx - 1, dz - 1, rotated), xs);
		return NoiseUtil.lerp(a, b, zs);
	}

	private static float gradient(int seed, int i, int j, float dx, float dz, boolean rotated) {
		return rotated ? NoiseUtil.gradCoord2D_24(seed, i, j, dx, dz) : NoiseUtil.gradCoord2D(seed, i, j, dx, dz);
	}

	@Override public float minValue() { return this.source.minValue(); }
	@Override public float maxValue() { return this.source.maxValue(); }
	@Override public Noise mapAll(Visitor visitor) { return visitor.apply(this); }
	@Override public MapCodec<? extends Noise> codec() { return this.source.codec(); }
}
