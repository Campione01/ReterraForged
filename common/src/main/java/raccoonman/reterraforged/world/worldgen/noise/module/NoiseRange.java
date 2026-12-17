package raccoonman.reterraforged.world.worldgen.noise.module;

import raccoonman.reterraforged.world.worldgen.noise.NoiseUtil;
import raccoonman.reterraforged.world.worldgen.noise.domain.Domains;
import raccoonman.reterraforged.world.worldgen.noise.function.Interpolation;

/** Bounds the binary32 operations used by the original continent and archipelago noise graphs. */
public record NoiseRange(float lo, float hi) {
	public record Box(NoiseRange x, NoiseRange z) {
		public Box scale(float frequency) { return new Box(x.times(frequency), z.times(frequency)); }
		public boolean within(float limit) {
			return x.finite() && z.finite() && x.lo >= -limit && x.hi <= limit && z.lo >= -limit && z.hi <= limit;
		}
	}

	public static final NoiseRange UNKNOWN = new NoiseRange(Float.NEGATIVE_INFINITY, Float.POSITIVE_INFINITY);
	public static final NoiseRange UNIT = new NoiseRange(0, 1);
	public static NoiseRange point(float value) { return new NoiseRange(value, value); }
	public NoiseRange plus(NoiseRange b) { return new NoiseRange(lo + b.lo, hi + b.hi); }
	public NoiseRange minus(NoiseRange b) { return new NoiseRange(lo - b.hi, hi - b.lo); }
	public NoiseRange times(float k) { return k >= 0 ? new NoiseRange(lo * k, hi * k) : new NoiseRange(hi * k, lo * k); }
	public NoiseRange times(NoiseRange b) {
		float a = lo * b.lo, c = lo * b.hi, d = hi * b.lo, e = hi * b.hi;
		return new NoiseRange(Math.min(Math.min(a, c), Math.min(d, e)), Math.max(Math.max(a, c), Math.max(d, e)));
	}
	public NoiseRange square() {
		return new NoiseRange(lo <= 0 && hi >= 0 ? 0 : Math.min(lo * lo, hi * hi), Math.max(lo * lo, hi * hi));
	}
	public NoiseRange divide(float positive) { return new NoiseRange(lo / positive, hi / positive); }
	public boolean finite() { return Float.isFinite(lo) && Float.isFinite(hi) && lo <= hi; }
	public NoiseRange hull(NoiseRange b) { return new NoiseRange(Math.min(lo, b.lo), Math.max(hi, b.hi)); }
	public NoiseRange intersect(NoiseRange b) { return new NoiseRange(Math.max(lo, b.lo), Math.min(hi, b.hi)); }
	public NoiseRange clamp(float min, float max) { return new NoiseRange(NoiseUtil.clamp(lo, min, max), NoiseUtil.clamp(hi, min, max)); }
	private NoiseRange lerp(NoiseRange b, NoiseRange t) {
		var direct = plus(b.minus(this).times(t));
		if (t.lo < 0 || t.hi > 1) return direct;
		return direct.intersect(blend(b, t));
	}

	/** Bound a + t * (b - a), preserving the correlation between the two occurrences of a. */
	public NoiseRange blend(NoiseRange b, NoiseRange t) {
		if (!finite() || !b.finite() || !t.finite() || t.lo < 0 || t.hi > 1) return UNKNOWN;
		if (!Float.isFinite(b.hi - lo) || !Float.isFinite(b.lo - hi)) return UNKNOWN;
		if (t.hi == 0) return this;
		// The exact convex blend is monotone in a and b and affine in t. Each of the three
		// rounded operations has absolute error at most one ulp at four times the largest input.
		float magnitude = Math.max(Math.max(Math.abs(lo), Math.abs(hi)), Math.max(Math.abs(b.lo), Math.abs(b.hi)));
		float error = 4 * Math.ulp(4 * magnitude);
		double low = lo + (double) (lo < b.lo ? t.lo : t.hi) * ((double) b.lo - lo);
		double high = hi + (double) (hi < b.hi ? t.hi : t.lo) * ((double) b.hi - hi);
		float lower = (float) (low - error), upper = (float) (high + error);
		// For nonnegative inputs b-a >= -a after rounding, and multiplication by t preserves that inequality.
		return new NoiseRange(lo >= 0 && b.lo >= 0 ? Math.max(0, lower) : lower, upper);
	}

	public static NoiseRange bound(Noise noise, Box box, int seed) {
		if (noise instanceof Constant c) return point(c.value());
		if (noise instanceof ShiftSeed s) return bound(s.input(), box, seed + s.shift());
		if (noise instanceof Frequency f && f.xFreq() instanceof Constant x && f.zFreq() instanceof Constant z) {
			return bound(f.input(), new Box(box.x.times(x.value()), box.z.times(z.value())), seed);
		}
		if (noise instanceof Clamp c && c.min() instanceof Constant low && c.max() instanceof Constant high) {
			var input = bound(c.input(), box, seed);
			return input.finite() && low.value() <= high.value() ? input.clamp(low.value(), high.value()) : UNKNOWN;
		}
		if (noise instanceof Map m && m.from() instanceof Constant from && m.to() instanceof Constant to) {
			float min = m.alpha().minValue(), span = m.alpha().maxValue() - min;
			if (!(span > 0)) return UNKNOWN;
			return point(from.value()).plus(bound(m.alpha(), box, seed).minus(point(min)).divide(span).times(to.value() - from.value()));
		}
		if (noise instanceof Warp w) {
			Box warped = Domains.warpedBounds(w.domain(), box, seed);
			return warped == null ? UNKNOWN : bound(w.input(), warped, seed);
		}
		if (noise instanceof Perlin2 p && p.interpolation() == Interpolation.CURVE3) {
			return octaves(box, p.seed(), p.frequency(), p.octaves(), p.lacunarity(), p.gain(), p.min(), p.max(), 2);
		}
		if (noise instanceof Perlin p && p.interpolation() == Interpolation.CURVE3) {
			return octaves(box, p.seed(), p.frequency(), p.octaves(), p.lacunarity(), p.gain(), p.min(), p.max(), 1);
		}
		if (noise instanceof Simplex s) {
			return octaves(box, seed, s.frequency(), s.octaves(), s.lacunarity(), s.gain(), s.min(), s.max(), 0);
		}
		if (noise instanceof Simplex2 s) {
			return octaves(box, seed, s.frequency(), s.octaves(), s.lacunarity(), s.gain(), s.min(), s.max(), 3);
		}
		return UNKNOWN;
	}

	private static NoiseRange octaves(Box box, int seed, float frequency, int count, float lacunarity,
		float gain, float min, float max, int form) {
		if (!(max > min) || !Float.isFinite(max - min) || count < 1 || count > 16
			|| !Float.isFinite(gain) || Math.abs(gain) > 16 || !Float.isFinite(lacunarity)) return UNKNOWN;
		box = box.scale(frequency);
		float amp = form == 0 || form == 3 ? 1 : gain;
		NoiseRange sum = point(0);
		for (int i = 0; i < count; i++) {
			if (!box.within(1 << 20)) return UNKNOWN;
			NoiseRange sample = cell(box, seed + i, form);
			// A simplex sample outside the small-cell interval implementation is still finite:
			// its three compact-support gradient terms have finite inputs here.
			if (!sample.finite()) sample = new NoiseRange(-64, 64);
			sum = sum.plus(sample.times(amp));
			amp *= gain;
			box = box.scale(lacunarity);
		}
		return new NoiseRange(NoiseUtil.map(sum.lo, min, max, max - min), NoiseUtil.map(sum.hi, min, max, max - min));
	}

	private static NoiseRange cell(Box box, int seed, int form) {
		NoiseRange x = box.x, z = box.z;
		boolean simplex = form == 0 || form == 3;
		NoiseRange skew = simplex ? x.plus(z).times(0.36602542F) : point(0);
		NoiseRange sx = x.plus(skew), sz = z.plus(skew);
		if (!sx.finite() || !sz.finite() || Math.max(Math.abs(sx.lo), Math.abs(sx.hi)) >= (1 << 22)
			|| Math.max(Math.abs(sz.lo), Math.abs(sz.hi)) >= (1 << 22)) return UNKNOWN;
		int left = NoiseUtil.floor(sx.lo), right = NoiseUtil.floor(sx.hi);
		int top = NoiseUtil.floor(sz.lo), bottom = NoiseUtil.floor(sz.hi);
		// Corner dot products lie in [-2,2]. The two rounded convex blends fit [-4,4].
		if (right - left > 1 || bottom - top > 1) return simplex ? UNKNOWN : new NoiseRange(-4, 4);
		NoiseRange result = null;
		for (int j = top; j <= bottom; j++) {
			for (int i = left; i <= right; i++) {
				NoiseRange part = simplex ? simplex(x, z, seed, i, j, form == 3 ? 99.83685F : 79.869484F)
					: perlin(x, z, seed, i, j, form == 2);
				result = result == null ? part : result.hull(part);
			}
		}
		return result;
	}

	private static NoiseRange perlin(NoiseRange x, NoiseRange z, int seed, int i, int j, boolean rotated) {
		NoiseRange dx = x.minus(point(i)).clamp(0, 1), dz = z.minus(point(j)).clamp(0, 1);
		NoiseRange dx1 = dx.minus(point(1)), dz1 = dz.minus(point(1));
		NoiseRange tx = hermite(dx), tz = hermite(dz);
		NoiseRange a = gradient(seed, i, j, dx, dz, rotated).lerp(gradient(seed, i + 1, j, dx1, dz, rotated), tx);
		NoiseRange b = gradient(seed, i, j + 1, dx, dz1, rotated).lerp(gradient(seed, i + 1, j + 1, dx1, dz1, rotated), tx);
		return a.lerp(b, tz);
	}

	/** t*t*(3-2*t) for a binary32 argument in [0,1]. The exact cubic is increasing there. */
	public static NoiseRange hermite(NoiseRange t) {
		var direct = t.square().times(point(3).minus(t.times(2)));
		if (t.lo < 0 || t.hi > 1 || t.lo == t.hi) return direct;
		// 2*t is exact. The remaining three roundings, their propagation and binary64 endpoint
		// evaluation contribute less than four ulps at 4 (all intermediates are at most 3).
		double error = 4 * Math.ulp(4.0F);
		double low = t.lo, high = t.hi;
		return direct.intersect(new NoiseRange((float) (low * low * (3 - 2 * low) - error),
			(float) (high * high * (3 - 2 * high) + error)));
	}

	private static NoiseRange gradient(int seed, int i, int j, NoiseRange x, NoiseRange z, boolean rotated) {
		var g = rotated ? NoiseUtil.coord2D_24(seed, i, j) : NoiseUtil.coord2D(seed, i, j);
		return x.times(g.x()).plus(z.times(g.y()));
	}

	private static NoiseRange simplex(NoiseRange x, NoiseRange z, int seed, int i, int j, float scale) {
		float unskew = (i + j) * 0.21132487F;
		NoiseRange dx = x.minus(point(i - unskew)), dz = z.minus(point(j - unskew));
		NoiseRange a = corner(dx, dz, seed, i, j);
		NoiseRange b = null;
		if (dx.hi > dz.lo) b = corner(dx.minus(point(1)).plus(point(0.21132487F)), dz.plus(point(0.21132487F)), seed, i + 1, j);
		if (dx.lo <= dz.hi) {
			var other = corner(dx.plus(point(0.21132487F)), dz.minus(point(1)).plus(point(0.21132487F)), seed, i, j + 1);
			b = b == null ? other : b.hull(other);
		}
		var c = corner(dx.minus(point(1)).plus(point(0.42264974F)), dz.minus(point(1)).plus(point(0.42264974F)), seed, i + 1, j + 1);
		return a.plus(b).plus(c).times(scale);
	}

	private static NoiseRange corner(NoiseRange x, NoiseRange z, int seed, int i, int j) {
		var t = point(0.5F).minus(x.square()).minus(z.square()).clamp(0, 0.5F);
		return t.square().square().times(gradient(seed, i, j, x, z, true));
	}
}
