package raccoonman.reterraforged.world.worldgen.noise.module;

import raccoonman.reterraforged.world.worldgen.noise.NoiseUtil;
import raccoonman.reterraforged.world.worldgen.noise.domain.Domains;
import raccoonman.reterraforged.world.worldgen.noise.function.Interpolation;

/**
 * Bounds the binary32 operations used by the original continent and archipelago noise graphs. A range is the raw bits
 * of its two binary32 ends in one long, so a proof can evaluate thousands of them and leaves no object behind. The
 * operations here are the only ones for such a long: Java also takes one where a float is expected and then reads its
 * bits as a number. A box is the range of its x followed by that of its z.
 */
public final class NoiseRange {
	public static final long UNKNOWN = of(Float.NEGATIVE_INFINITY, Float.POSITIVE_INFINITY);
	public static final long UNIT = of(0, 1);

	private NoiseRange() {}

	public static long of(float lo, float hi) {
		return ((long) Float.floatToRawIntBits(hi) << 32) | (Float.floatToRawIntBits(lo) & 0xFFFFFFFFL);
	}
	public static float lo(long a) { return Float.intBitsToFloat((int) a); }
	public static float hi(long a) { return Float.intBitsToFloat((int) (a >>> 32)); }

	public static long point(float value) { return of(value, value); }
	public static long plus(long a, long b) { return of(lo(a) + lo(b), hi(a) + hi(b)); }
	public static long minus(long a, long b) { return of(lo(a) - hi(b), hi(a) - lo(b)); }
	public static long scale(long a, float k) { return scale(lo(a), hi(a), k); }
	static long scale(float lo, float hi, float k) { return k >= 0 ? of(lo * k, hi * k) : of(hi * k, lo * k); }
	public static long product(long a, long b) {
		float p = lo(a) * lo(b), q = lo(a) * hi(b), r = hi(a) * lo(b), s = hi(a) * hi(b);
		return of(Math.min(Math.min(p, q), Math.min(r, s)), Math.max(Math.max(p, q), Math.max(r, s)));
	}
	public static long square(long a) { return of(squareLow(lo(a), hi(a)), squareHigh(lo(a), hi(a))); }
	/** The least square over the closed interval [lo, hi]. */
	public static float squareLow(float lo, float hi) { return lo <= 0 && hi >= 0 ? 0 : Math.min(lo * lo, hi * hi); }
	/** The greatest square over the closed interval [lo, hi]. */
	public static float squareHigh(float lo, float hi) { return Math.max(lo * lo, hi * hi); }
	public static long divide(long a, float positive) { return of(lo(a) / positive, hi(a) / positive); }
	public static boolean finite(long a) { return Float.isFinite(lo(a)) && Float.isFinite(hi(a)) && lo(a) <= hi(a); }
	/** Whether a finite range lies within a finite limit of zero. */
	public static boolean within(long a, float limit) { return lo(a) >= -limit && hi(a) <= limit && lo(a) <= hi(a); }
	public static long hull(long a, long b) { return of(Math.min(lo(a), lo(b)), Math.max(hi(a), hi(b))); }
	public static long intersect(long a, long b) { return of(Math.max(lo(a), lo(b)), Math.min(hi(a), hi(b))); }
	public static long clamp(long a, float min, float max) {
		return of(NoiseUtil.clamp(lo(a), min, max), NoiseUtil.clamp(hi(a), min, max));
	}

	/** Bound a + t * (b - a), preserving the correlation between the two occurrences of a. */
	public static long blend(long a, long b, long t) {
		if (!finite(a) || !finite(b) || !finite(t) || lo(t) < 0 || hi(t) > 1) return UNKNOWN;
		if (!Float.isFinite(hi(b) - lo(a)) || !Float.isFinite(lo(b) - hi(a))) return UNKNOWN;
		return hi(t) == 0 ? a : RangeOctaves.blend(lo(a), hi(a), lo(b), hi(b), lo(t), hi(t));
	}

	/** The values of a noise over a box. UNKNOWN for a node without a bound here. */
	public static long bound(Noise noise, long boxX, long boxZ, int seed) {
		if (noise instanceof Constant c) return point(c.value());
		if (noise instanceof ShiftSeed s) return bound(s.input(), boxX, boxZ, seed + s.shift());
		if (noise instanceof Frequency f && f.xFreq() instanceof Constant x && f.zFreq() instanceof Constant z) {
			return bound(f.input(), scale(boxX, x.value()), scale(boxZ, z.value()), seed);
		}
		if (noise instanceof Clamp c && c.min() instanceof Constant low && c.max() instanceof Constant high) {
			long input = bound(c.input(), boxX, boxZ, seed);
			return finite(input) && low.value() <= high.value() ? clamp(input, low.value(), high.value()) : UNKNOWN;
		}
		if (noise instanceof Map m && m.from() instanceof Constant from && m.to() instanceof Constant to) {
			float min = m.alpha().minValue(), span = m.alpha().maxValue() - min;
			if (!(span > 0)) return UNKNOWN;
			long alpha = divide(minus(bound(m.alpha(), boxX, boxZ, seed), point(min)), span);
			return plus(point(from.value()), scale(alpha, to.value() - from.value()));
		}
		if (noise instanceof Warp w) {
			long x = Domains.warpedX(w.domain(), boxX, boxZ, seed), z = Domains.warpedZ(w.domain(), boxX, boxZ, seed);
			return finite(x) && finite(z) ? bound(w.input(), x, z, seed) : UNKNOWN;
		}
		if (noise instanceof Perlin2 p && p.interpolation() == Interpolation.CURVE3) {
			return octaves(boxX, boxZ, p.seed(), p.frequency(), p.octaves(), p.lacunarity(), p.gain(), p.min(), p.max(), 2);
		}
		if (noise instanceof Perlin p && p.interpolation() == Interpolation.CURVE3) {
			return octaves(boxX, boxZ, p.seed(), p.frequency(), p.octaves(), p.lacunarity(), p.gain(), p.min(), p.max(), 1);
		}
		if (noise instanceof Simplex s) {
			return octaves(boxX, boxZ, seed, s.frequency(), s.octaves(), s.lacunarity(), s.gain(), s.min(), s.max(), 0);
		}
		if (noise instanceof Simplex2 s) {
			return octaves(boxX, boxZ, seed, s.frequency(), s.octaves(), s.lacunarity(), s.gain(), s.min(), s.max(), 3);
		}
		return UNKNOWN;
	}

	private static long octaves(long boxX, long boxZ, int seed, float frequency, int count, float lacunarity,
		float gain, float min, float max, int form) {
		if (!(max > min) || !Float.isFinite(max - min) || count < 1 || count > 16
			|| !Float.isFinite(gain) || Math.abs(gain) > 16 || !Float.isFinite(lacunarity)) return UNKNOWN;
		return RangeOctaves.sum(boxX, boxZ, seed, frequency, count, lacunarity, gain, min, max, form);
	}

	/** t*t*(3-2*t) for a binary32 argument in [0,1]. The exact cubic is increasing there. */
	public static long hermite(long t) {
		long direct = product(square(t), minus(point(3), scale(t, 2)));
		if (lo(t) < 0 || hi(t) > 1 || lo(t) == hi(t)) return direct;
		double low = lo(t), high = hi(t);
		return intersect(direct, of((float) (low * low * (3 - 2 * low) - RangeOctaves.HERMITE_ERROR),
			(float) (high * high * (3 - 2 * high) + RangeOctaves.HERMITE_ERROR)));
	}
}
