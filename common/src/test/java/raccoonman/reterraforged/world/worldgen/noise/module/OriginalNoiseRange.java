package raccoonman.reterraforged.world.worldgen.noise.module;

import raccoonman.reterraforged.world.worldgen.noise.NoiseUtil;
import raccoonman.reterraforged.world.worldgen.noise.domain.CensusDomain;
import raccoonman.reterraforged.world.worldgen.noise.domain.Domain;
import raccoonman.reterraforged.world.worldgen.noise.function.DistanceFunction;
import raccoonman.reterraforged.world.worldgen.noise.function.EdgeFunction;
import raccoonman.reterraforged.world.worldgen.noise.function.Interpolation;

/** The operations of NoiseRange and TerrainNoiseBounds as they were with one object per operation. */
public record OriginalNoiseRange(float lo, float hi) {
	public record Box(OriginalNoiseRange x, OriginalNoiseRange z) {
		public Box scale(float frequency) { return new Box(x.times(frequency), z.times(frequency)); }
		public boolean within(float limit) {
			return x.finite() && z.finite() && x.lo >= -limit && x.hi <= limit && z.lo >= -limit && z.hi <= limit;
		}
	}

	public static final OriginalNoiseRange UNKNOWN = new OriginalNoiseRange(Float.NEGATIVE_INFINITY, Float.POSITIVE_INFINITY);
	public static final OriginalNoiseRange UNIT = new OriginalNoiseRange(0, 1);
	public static OriginalNoiseRange point(float value) { return new OriginalNoiseRange(value, value); }
	public OriginalNoiseRange plus(OriginalNoiseRange b) { return new OriginalNoiseRange(lo + b.lo, hi + b.hi); }
	public OriginalNoiseRange minus(OriginalNoiseRange b) { return new OriginalNoiseRange(lo - b.hi, hi - b.lo); }
	public OriginalNoiseRange times(float k) { return k >= 0 ? new OriginalNoiseRange(lo * k, hi * k) : new OriginalNoiseRange(hi * k, lo * k); }
	public OriginalNoiseRange times(OriginalNoiseRange b) {
		float a = lo * b.lo, c = lo * b.hi, d = hi * b.lo, e = hi * b.hi;
		return new OriginalNoiseRange(Math.min(Math.min(a, c), Math.min(d, e)), Math.max(Math.max(a, c), Math.max(d, e)));
	}
	public OriginalNoiseRange square() {
		return new OriginalNoiseRange(squareLow(lo, hi), squareHigh(lo, hi));
	}
	/** The least square over the closed interval [lo, hi]. */
	public static float squareLow(float lo, float hi) { return lo <= 0 && hi >= 0 ? 0 : Math.min(lo * lo, hi * hi); }
	/** The greatest square over the closed interval [lo, hi]. */
	public static float squareHigh(float lo, float hi) { return Math.max(lo * lo, hi * hi); }
	public OriginalNoiseRange divide(float positive) { return new OriginalNoiseRange(lo / positive, hi / positive); }
	public boolean finite() { return Float.isFinite(lo) && Float.isFinite(hi) && lo <= hi; }
	public OriginalNoiseRange hull(OriginalNoiseRange b) { return new OriginalNoiseRange(Math.min(lo, b.lo), Math.max(hi, b.hi)); }
	public OriginalNoiseRange intersect(OriginalNoiseRange b) { return new OriginalNoiseRange(Math.max(lo, b.lo), Math.min(hi, b.hi)); }
	public OriginalNoiseRange clamp(float min, float max) { return new OriginalNoiseRange(NoiseUtil.clamp(lo, min, max), NoiseUtil.clamp(hi, min, max)); }

	/** Bound a + t * (b - a), preserving the correlation between the two occurrences of a. */
	public OriginalNoiseRange blend(OriginalNoiseRange b, OriginalNoiseRange t) {
		if (!finite() || !b.finite() || !t.finite() || t.lo < 0 || t.hi > 1) return UNKNOWN;
		if (!Float.isFinite(b.hi - lo) || !Float.isFinite(b.lo - hi)) return UNKNOWN;
		if (t.hi == 0) return this;
		return OriginalBoundsOracle.Ranges.blend(this, b, t);
	}

	public static OriginalNoiseRange bound(Noise noise, Box box, int seed) {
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
			Box warped = warpedBounds(w.domain(), box, seed);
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

	private static OriginalNoiseRange octaves(Box box, int seed, float frequency, int count, float lacunarity,
		float gain, float min, float max, int form) {
		if (!(max > min) || !Float.isFinite(max - min) || count < 1 || count > 16
			|| !Float.isFinite(gain) || Math.abs(gain) > 16 || !Float.isFinite(lacunarity)) return UNKNOWN;
		return OriginalBoundsOracle.Ranges.range(box, seed, frequency, count, lacunarity, gain, min, max, form);
	}

	/** t*t*(3-2*t) for a binary32 argument in [0,1]. The exact cubic is increasing there. */
	public static OriginalNoiseRange hermite(OriginalNoiseRange t) {
		var direct = t.square().times(point(3).minus(t.times(2)));
		if (t.lo < 0 || t.hi > 1 || t.lo == t.hi) return direct;
		double low = t.lo, high = t.hi;
		return direct.intersect(new OriginalNoiseRange((float) (low * low * (3 - 2 * low) - 4 * Math.ulp(4.0F)),
			(float) (high * high * (3 - 2 * high) + 4 * Math.ulp(4.0F))));
	}

	private static Box warpedBounds(Domain domain, Box box, int seed) {
		if (CensusDomain.mappedX(domain) == null) return null;
		var distance = bound(CensusDomain.distance(domain), box, seed);
		var x = box.x().plus(bound(CensusDomain.mappedX(domain), box, seed).times(distance));
		var z = box.z().plus(bound(CensusDomain.mappedZ(domain), box, seed).times(distance));
		return x.finite() && z.finite() ? new Box(x, z) : null;
	}

	private static Box terrainBounds(Domain domain, Box box, int seed, boolean local) {
		if (CensusDomain.mappedX(domain) != null) {
			var distance = terrain(CensusDomain.distance(domain), box, seed, local);
			var dx = terrain(CensusDomain.mappedX(domain), box, seed, local).times(distance);
			var dz = terrain(CensusDomain.mappedZ(domain), box, seed, local).times(distance);
			return new Box(box.x().plus(dx), box.z().plus(dz));
		}
		if (CensusDomain.direction(domain) != null && terrain(CensusDomain.direction(domain), box, seed, false).finite()) {
			var delta = terrain(CensusDomain.distance(domain), box, seed, false).times(new OriginalNoiseRange(-1, 1));
			return new Box(box.x().plus(delta), box.z().plus(delta));
		}
		return null;
	}

	/** TerrainNoiseBounds.of. */
	public static OriginalNoiseRange terrain(Noise noise, Box box, int seed, boolean local) {
		if (box == null || !box.x().finite() || !box.z().finite()) return UNKNOWN;
		if (noise instanceof Constant c) return point(c.value());
		if (noise instanceof ShiftSeed n) return terrain(n.input(), box, seed + n.shift(), local);
		if (noise instanceof Cache2d n) {
			var value = terrain(n.noise(), box, seed, local);
			// The initial key encodes (-0f, +0f).
			return box.x().lo() <= 0 && box.x().hi() >= 0 && box.z().lo() <= 0 && box.z().hi() >= 0
				? value.hull(point(0)) : value;
		}
		if (noise instanceof ErosionInputCache n) return terrain(n.source(), box, seed, local);
		if (noise instanceof Warp n) return terrain(n.input(), terrainBounds(n.domain(), box, seed, local), seed, local);
		if (noise instanceof Add n) return terrain(n.input1(), box, seed, local).plus(terrain(n.input2(), box, seed, local));
		if (noise instanceof Multiply n) return terrain(n.input1(), box, seed, local).times(terrain(n.input2(), box, seed, local));
		if (noise instanceof Max n) {
			var a = terrain(n.input1(), box, seed, local);
			var b = terrain(n.input2(), box, seed, local);
			return a.finite() && b.finite() ? new OriginalNoiseRange(Math.max(a.lo(), b.lo()), Math.max(a.hi(), b.hi())) : UNKNOWN;
		}
		if (noise instanceof Clamp n && n.min() instanceof Constant low && n.max() instanceof Constant high) {
			var a = terrain(n.input(), box, seed, local);
			return a.finite() && low.value() <= high.value() ? a.clamp(low.value(), high.value()) : UNKNOWN;
		}
		if (noise instanceof Map n && n.from() instanceof Constant low && n.to() instanceof Constant high) {
			var a = terrain(n.alpha(), box, seed, local);
			if (!a.finite()) return UNKNOWN;
			float min = n.alpha().minValue(), span = n.alpha().maxValue() - min;
			return span > 0 && Float.isFinite(span)
				? point(low.value()).plus(a.minus(point(min)).divide(span).times(high.value() - low.value())) : UNKNOWN;
		}
		if (noise instanceof Alpha n && n.alpha() instanceof Constant alpha) {
			return terrain(n.input(), box, seed, local).times(alpha.value()).plus(point(1 - alpha.value()));
		}
		if (noise instanceof Invert n) {
			var a = terrain(n.input(), box, seed, local);
			if (!a.finite()) return UNKNOWN;
			float min = n.input().minValue(), max = n.input().maxValue();
			return min <= max ? point(max).minus(a.clamp(min, max)) : UNKNOWN;
		}
		if (noise instanceof Curve n && n.curveFunction() == Interpolation.CURVE3) {
			var t = terrain(n.input(), box, seed, local);
			return t.square().times(point(3).minus(t.times(2)));
		}
		if (noise instanceof Blend n && n.interpolation() == Interpolation.LINEAR) {
			var t = terrain(n.alpha(), box, seed, local);
			if (!t.finite()) return UNKNOWN;
			float min = n.alpha().minValue(), max = n.alpha().maxValue();
			float mid = min + (max - min) * n.mid();
			float low = Math.max(min, mid - n.range() / 2), high = Math.min(max, mid + n.range() / 2);
			if (t.hi() < low) return terrain(n.lower(), box, seed, local);
			if (t.lo() > high) return terrain(n.upper(), box, seed, local);
			if (!(high > low) || !Float.isFinite(high - low)) return UNKNOWN;
			return terrain(n.lower(), box, seed, local).blend(terrain(n.upper(), box, seed, local), UNIT);
		}
		if (noise instanceof Power n && n.power() > 0 && Float.isFinite(n.power())) {
			var a = terrain(n.input(), box, seed, local);
			return a.finite() && a.lo() >= 0
				? new OriginalNoiseRange(NoiseUtil.pow(a.lo(), n.power()), NoiseUtil.pow(a.hi(), n.power())) : UNKNOWN;
		}
		if (noise instanceof PowerCurve n && n.power() > 0 && Float.isFinite(n.power())) {
			var a = terrain(n.input(), box, seed, local);
			// The power takes an absolute difference before mapping. Even overflow clamps to an endpoint.
			return a.finite() && Float.isFinite(n.mid()) && validSpan(n.min(), n.max()) ? UNIT : UNKNOWN;
		}
		if (noise instanceof Boost n) {
			var a = terrain(n.input(), box, seed, local);
			// v^(1-v) lies in [0,1] for every finite v >= 0, including v = 0 and v = 1.
			return a.finite() && a.lo() >= 0 ? UNIT : UNKNOWN;
		}
		if (noise instanceof AdvancedTerrace n) return terrace(n, box, seed, local);
		if (noise instanceof Terrace n && terrain(n.input(), box, seed, local).finite()
				&& unit(terrain(n.ramp(), box, seed, local)) && unit(terrain(n.cliff(), box, seed, local))
				&& unit(terrain(n.rampHeight(), box, seed, local))) {
			long bounds = n.heightBounds();
			return new OriginalNoiseRange(NoiseRange.lo(bounds), NoiseRange.hi(bounds));
		}
		if (noise instanceof Steps n && n.steps() instanceof Constant steps && steps.value() > 0 &&
				n.slopeMin() instanceof Constant min && n.slopeMax() instanceof Constant max &&
				validSpan(min.value(), max.value()) &&
				(n.slopeCurve() == Interpolation.LINEAR || n.slopeCurve() == Interpolation.CURVE3)) {
			var reversed = point(1).minus(terrain(n.input(), box, seed, local));
			if (!reversed.finite()) return UNKNOWN;
			var scaled = reversed.times(steps.value());
			var stepped = new OriginalNoiseRange((int) scaled.lo(), (int) scaled.hi()).divide(steps.value());
			// The slope argument is clamped to [0,1]. Hermite is t*t*(3-2*t).
			var alpha = n.slopeCurve() == Interpolation.LINEAR ? UNIT : new OriginalNoiseRange(0, 3);
			return point(1).minus(stepped.plus(reversed.minus(stepped).times(alpha)));
		}
		if (noise instanceof Erosion n && n.blendMode() == Erosion.BlendMode.CONSTANT && n.octaves() == 2
				&& n.amplitude() >= 0 && n.amplitude() <= 1 && n.gridSize() > 0 && Float.isFinite(n.gridSize())
				&& n.gridSize() * n.distanceFallOff() > 0 && Float.isFinite(n.gridSize() * n.distanceFallOff())) {
			var a = terrain(n.input(), box, seed, local);
			// Each octave clamps sqrt(minimum squared distance) / gridSize. NaN distances never replace
			// the finite initial minimum. The positive weighted sum divided by its matching sum is <= 1.
			return UNIT.blend(a, point(1 - n.strength()));
		}
		if (noise instanceof WorleyEdge n) return worley(n, box, seed, local);
		if (noise instanceof Simplex n &&
				octaves(box, n.frequency(), n.octaves(), n.lacunarity(), n.gain(), n.min(), n.max())) {
			// The bounded coordinates keep the skew, lattice indices and all compact-support
			// products finite. The final NoiseUtil.map clamps the normalized sum.
			return local ? bound(n, box, seed) : UNIT;
		}
		if (noise instanceof Perlin n && n.interpolation() == Interpolation.CURVE3 &&
				octaves(box, n.frequency(), n.octaves(), n.lacunarity(), n.gain(), n.min(), n.max())) {
			return local ? bound(n, box, seed) : UNIT;
		}
		if (noise instanceof PerlinRidge n && n.interpolation() == Interpolation.CURVE3 &&
				octaves(box, n.frequency(), n.octaves(), n.lacunarity(), n.gain(), n.min(), n.max()) &&
				spectral(n.spectralWeights(), n.octaves())) return UNIT;
		if (noise instanceof Billow n && n.interpolation() == Interpolation.CURVE3 &&
				octaves(box, n.frequency(), n.octaves(), n.lacunarity(), n.gain(), n.min(), n.max()) &&
				spectral(n.spectralWeights(), n.octaves())) return UNIT;
		if (noise instanceof Cubic n &&
				octaves(box, n.frequency(), n.octaves(), n.lacunarity(), n.gain(), n.minValue(), n.maxValue())) return UNIT;
		return UNKNOWN;
	}

	private static boolean unit(OriginalNoiseRange a) {
		return a.finite() && a.lo() >= 0 && a.hi() <= 1;
	}

	private static boolean validSpan(float min, float max) {
		return max > min && Float.isFinite(max - min);
	}

	private static boolean spectral(float[] weights, int count) {
		if (weights == null || weights.length < count) return false;
		for (int i = 0; i < count; i++) if (!(Math.abs(weights[i]) <= 16)) return false;
		return true;
	}

	private static boolean octaves(Box box, float frequency, int count, float lacunarity, float gain, float min, float max) {
		if (!validSpan(min, max) || count < 1 || count > 16 || !(Math.abs(gain) <= 16)) return false;
		// In this range floor gives a cell-local displacement in [0,1]. The fixed dot products or
		// cubic polynomials and up to sixteen amplitudes of magnitude <= 16^16 stay finite.
		box = box.scale(frequency);
		for (int i = 0; i < count; i++) {
			if (!box.within(1 << 22)) return false;
			box = box.scale(lacunarity);
		}
		return true;
	}

	private static OriginalNoiseRange terrace(AdvancedTerrace n, Box box, int seed, boolean local) {
		var value = terrain(n.source(), box, seed, local);
		if (!value.finite() || value.hi() <= n.blendMin()) return value;
		var slope = terrain(n.slope(), box, seed, local);
		var modulation = terrain(n.modulation(), box, seed, local);
		var mask = terrain(n.mask(), box, seed, local);
		if (!unit(slope) || !unit(mask) || !modulation.finite() || !validSpan(n.blendMin(), n.blendMax())
				|| n.steps() <= 0 || n.steps() > 1024 || n.octaves() < 0 || n.octaves() > 16) return UNKNOWN;
		var result = value;
		for (int i = 1; i <= n.octaves(); i++) {
			int steps = n.steps() * i;
			var scaled = result.times(steps);
			var stepped = new OriginalNoiseRange(NoiseUtil.round(scaled.lo()), NoiseUtil.round(scaled.hi())).divide(steps);
			result = stepped.blend(value, slope);
		}
		float divisor = n.source().maxValue() + n.modulation().maxValue();
		return divisor > 0 && Float.isFinite(divisor) ? value.blend(result.plus(modulation).divide(divisor), UNIT) : UNKNOWN;
	}

	private static OriginalNoiseRange worley(WorleyEdge n, Box box, int seed, boolean local) {
		// WorleyEdge.sample explicitly replaces a non-finite edge value before the clamped map.
		if (!local || n.edgeFunction() != EdgeFunction.DISTANCE_2_ADD || n.distanceFunction() != DistanceFunction.EUCLIDEAN)
			return UNIT;
		box = box.scale(n.frequency());
		if (!box.within(1 << 20) || !Float.isFinite(n.distance())) return UNIT;
		int x0 = NoiseUtil.floor(box.x().lo()), x1 = NoiseUtil.floor(box.x().hi());
		int z0 = NoiseUtil.floor(box.z().lo()), z1 = NoiseUtil.floor(box.z().hi());
		if (x1 != x0 || z1 != z0) return UNIT;
		float firstLow = Float.MAX_VALUE, secondLow = Float.MAX_VALUE;
		float firstHigh = Float.MAX_VALUE, secondHigh = Float.MAX_VALUE;
		for (int z = z0 - 1; z <= z0 + 1; z++) {
			for (int x = x0 - 1; x <= x0 + 1; x++) {
				var v = NoiseUtil.cell(seed, x, z);
				var dx = point(x + v.x() * n.distance()).minus(box.x());
				var dz = point(z + v.y() * n.distance()).minus(box.z());
				var distance = dx.square().plus(dz.square());
				if (!distance.finite()) return UNIT;
				secondLow = Math.min(secondLow, Math.max(firstLow, distance.lo()));
				firstLow = Math.min(firstLow, distance.lo());
				secondHigh = Math.min(secondHigh, Math.max(firstHigh, distance.hi()));
				firstHigh = Math.min(firstHigh, distance.hi());
			}
		}
		var edge = n.edgeFunction();
		return new OriginalNoiseRange(NoiseUtil.map(edge.apply(firstLow, secondLow), edge.min(), edge.max(), edge.range()),
			NoiseUtil.map(edge.apply(firstHigh, secondHigh), edge.min(), edge.max(), edge.range()));
	}
}
