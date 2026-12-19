package raccoonman.reterraforged.world.worldgen.noise.module;

import raccoonman.reterraforged.world.worldgen.noise.NoiseUtil;
import raccoonman.reterraforged.world.worldgen.noise.domain.AffineDomain;
import raccoonman.reterraforged.world.worldgen.noise.function.DistanceFunction;
import raccoonman.reterraforged.world.worldgen.noise.function.EdgeFunction;
import raccoonman.reterraforged.world.worldgen.noise.function.Interpolation;
import raccoonman.reterraforged.world.worldgen.noise.module.RAA2D.Box;

import static raccoonman.reterraforged.world.worldgen.noise.module.RAA2D.UNIT;
import static raccoonman.reterraforged.world.worldgen.noise.module.RAA2D.UNKNOWN;
import static raccoonman.reterraforged.world.worldgen.noise.module.RAA2D.point;

/** Native fixed-seed terrain recipes only. An unsupported branch cannot furnish a certificate. */
public final class AffineNoise {
    private static final RAA2D ZERO = point(0);
    private static final RAA2D ONE = point(1);

    private AffineNoise() {}

    public static RAA2D of(Noise noise, Box box, int seed) {
        if (box == null || box.work() == null || !box.x().finite() || !box.z().finite()) return UNKNOWN;
        if (noise instanceof Constant c) return point(c.value());
        if (noise instanceof ShiftSeed n) return of(n.input(), box, seed + n.shift());
        // Perlin uses the seed in the node. Simplex and ridge use the shifted call-site seed.
        if (noise instanceof Perlin n && (n.interpolation() == Interpolation.CURVE3 || n.interpolation() == Interpolation.CURVE4)) {
            return RAA2D.octaves(box, n.seed(), n.frequency(), n.octaves(), n.lacunarity(), n.gain(), n.min(), n.max(),
                n.interpolation() == Interpolation.CURVE4 ? 4 : 1);
        }
        if (noise instanceof Perlin2 n && (n.interpolation() == Interpolation.CURVE3 || n.interpolation() == Interpolation.CURVE4)) {
            return RAA2D.octaves(box, n.seed(), n.frequency(), n.octaves(), n.lacunarity(), n.gain(), n.min(), n.max(),
                n.interpolation() == Interpolation.CURVE4 ? 5 : 2);
        }
        if (noise instanceof Simplex n) {
            return RAA2D.octaves(box, seed, n.frequency(), n.octaves(), n.lacunarity(), n.gain(), n.min(), n.max(), 0);
        }
        if (noise instanceof Simplex2 n) {
            return RAA2D.octaves(box, seed, n.frequency(), n.octaves(), n.lacunarity(), n.gain(), n.min(), n.max(), 3);
        }
        if (noise instanceof Warp n) return of(n.input(), AffineDomain.warp(n.domain(), box, seed), seed);
        if (noise instanceof Frequency n && n.xFreq() instanceof Constant x && n.zFreq() instanceof Constant z) {
            return of(n.input(), new Box(box.x().times(x.value()), box.z().times(z.value()), box.work()), seed);
        }
        if (noise instanceof Cache2d n) {
            var a = of(n.noise(), box, seed);
            // These native cache nodes are always sampled with a fixed seed. Long.MIN_VALUE,
            // the initial key, can return zero without reading its source at (-0f, +0f).
            return a.finite() && containsZero(box.x()) && containsZero(box.z()) ? a.hull(ZERO) : a;
        }
        if (noise instanceof ErosionInputCache n) return of(n.source(), box, seed);
        if (noise instanceof Map n && n.from() instanceof Constant low && n.to() instanceof Constant high) {
            var a = of(n.alpha(), box, seed);
            if (!a.finite()) return UNKNOWN;
            float min = n.alpha().minValue(), span = n.alpha().maxValue() - min;
            if (!(span > 0) || !Float.isFinite(span)) return UNKNOWN;
            // The Map node normalizes without clamping, unlike the four-argument NoiseUtil.map.
            boolean positive = a.lo() >= min && low.value() >= 0 && high.value() >= low.value();
            if (min != 0) a = a.minus(point(min));
            if (span != 1) a = a.divide(span);
            float scale = high.value() - low.value();
            if (scale != 1) a = a.times(scale);
            if (low.value() != 0) a = point(low.value()).plus(a);
            return positive ? nonnegative(a) : a;
        }
        if (noise instanceof Clamp n && n.min() instanceof Constant low && n.max() instanceof Constant high) {
            var a = of(n.input(), box, seed);
            return a.finite() && low.value() <= high.value() ? a.clamp(low.value(), high.value()) : UNKNOWN;
        }
        if (noise instanceof Add n) {
            var a = of(n.input1(), box, seed);
            var b = n.input1() == n.input2() ? a : of(n.input2(), box, seed);
            var sum = a.plus(b);
            return a.lo() >= 0 && b.lo() >= 0 ? nonnegative(sum) : sum;
        }
        if (noise instanceof Multiply n) {
            var a = of(n.input1(), box, seed);
            if (!a.finite()) return UNKNOWN;
            if (a.lo() == 0 && a.hi() == 0) return ZERO; // Same short circuit as Multiply.compute.
            if (n.input1() == n.input2()) return nonnegative(a.square());
            var b = n.input2() instanceof Constant k ? point(k.value()) : of(n.input2(), box, seed);
            var product = a.times(b);
            return a.lo() >= 0 && b.lo() >= 0 ? nonnegative(product) : product;
        }
        if (noise instanceof Max n) {
            var a = of(n.input1(), box, seed);
            var b = of(n.input2(), box, seed);
            return a.finite() && b.finite() ? a.max(b) : UNKNOWN;
        }
        if (noise instanceof Min n) {
            var a = of(n.input1(), box, seed);
            var b = of(n.input2(), box, seed);
            return a.finite() && b.finite() ? a.min(b) : UNKNOWN;
        }
        if (noise instanceof Abs n) return of(n.input(), box, seed).abs();
        if (noise instanceof Alpha n && n.alpha() instanceof Constant alpha) {
            return of(n.input(), box, seed).times(alpha.value()).plus(point(1 - alpha.value()));
        }
        if (noise instanceof Invert n) {
            var a = of(n.input(), box, seed);
            if (!a.finite()) return UNKNOWN;
            float min = n.input().minValue(), max = n.input().maxValue();
            return min <= max ? nonnegative(point(max).minus(a.clamp(min, max))) : UNKNOWN;
        }
        if (noise instanceof Curve n && n.curveFunction() == Interpolation.CURVE3) {
            return RAA2D.hermite(of(n.input(), box, seed));
        }
        if (noise instanceof Blend n) return blend(n, box, seed);
        if (noise instanceof Threshold n) {
            var a = of(n.input(), box, seed);
            var t = of(n.threshold(), box, seed);
            if (!a.finite() || !t.finite()) return UNKNOWN;
            if (a.lo() > t.hi()) return of(n.upper(), box, seed);
            if (a.hi() <= t.lo()) return of(n.lower(), box, seed);
            return of(n.lower(), box, seed).hull(of(n.upper(), box, seed));
        }
        if (noise instanceof Power n) return power(of(n.input(), box, seed), n.power());
        if (noise instanceof PowerCurve n) return curve(n, of(n.input(), box, seed));
        if (noise instanceof Boost n) return boost(of(n.input(), box, seed), n.iterations());
        if (noise instanceof Steps n) return steps(n, box, seed);
        if (noise instanceof AdvancedTerrace n) return terrace(n, box, seed);
        if (noise instanceof Terrace n && of(n.input(), box, seed).finite()
                && unit(of(n.ramp(), box, seed)) && unit(of(n.cliff(), box, seed))
                && unit(of(n.rampHeight(), box, seed))) {
            // The private steps are validated by Terrace itself before the global range is used.
            var h = n.heightBounds();
            return h.finite() ? new RAA2D(h.lo(), h.hi()) : UNKNOWN;
        }
        if (noise instanceof Erosion n && n.blendMode() == Erosion.BlendMode.CONSTANT && n.octaves() == 2
                && n.amplitude() >= 0 && n.amplitude() <= 1 && n.gridSize() > 0 && Float.isFinite(n.gridSize())
                && n.gridSize() * n.distanceFallOff() > 0 && Float.isFinite(n.gridSize() * n.distanceFallOff())
                && n.strength() >= 0 && n.strength() <= 1) {
            // Each stencil's minimum starts finite and nonnegative, ignoring NaNs, and is clamped
            // after sqrt and normalization. The rounded weighted sum is bounded by its own divisor.
            return lerp(UNIT, of(n.input(), box, seed), point(1 - n.strength()));
        }
        if (noise instanceof WorleyEdge n) return worley(n, box.scale(n.frequency()), seed);
        if (noise instanceof PerlinRidge n && (n.interpolation() == Interpolation.CURVE3 || n.interpolation() == Interpolation.CURVE4))
            return ridge(box.scale(n.frequency()), seed, n.octaves(), n.lacunarity(), n.gain(),
                n.spectralWeights(), n.min(), n.max(), n.interpolation() == Interpolation.CURVE4 ? 4 : 1, false);
        if (noise instanceof Billow n && (n.interpolation() == Interpolation.CURVE3 || n.interpolation() == Interpolation.CURVE4))
            return ridge(box.scale(n.frequency()), seed, n.octaves(), n.lacunarity(), n.gain(),
                n.spectralWeights(), n.min(), n.max(), n.interpolation() == Interpolation.CURVE4 ? 4 : 1, true);
        if (noise instanceof SimplexRidge n)
            return ridge(box.scale(n.frequency()), seed, n.octaves(), n.lacunarity(), n.gain(),
                n.spectralWeights(), n.min(), n.max(), 3, false);
        if (noise instanceof Cubic n) return cubic(n, box.scale(n.frequency()), seed);
        return UNKNOWN;
    }

    private static boolean containsZero(RAA2D a) {
        return a.lo() <= 0 && a.hi() >= 0;
    }

    private static boolean unit(RAA2D a) {
        return a.finite() && a.lo() >= 0 && a.hi() <= 1;
    }

    private static boolean validSpan(float min, float max) {
        return max > min && Float.isFinite(max - min);
    }

    private static RAA2D blend(Blend n, Box box, int seed) {
        var t = of(n.alpha(), box, seed);
        if (!t.finite()) return UNKNOWN;
        float min = n.alpha().minValue(), max = n.alpha().maxValue();
        float mid = min + (max - min) * n.mid();
        float low = Math.max(min, mid - n.range() / 2), high = Math.min(max, mid + n.range() / 2);
        if (t.hi() < low) return of(n.lower(), box, seed);
        if (t.lo() > high && t.lo() >= low) return of(n.upper(), box, seed);
        if (!validSpan(low, high)) return UNKNOWN;
        var alpha = t.map(low, high, high - low);
        if (n.interpolation() == Interpolation.CURVE3) alpha = RAA2D.hermite(alpha);
        else if (n.interpolation() != Interpolation.LINEAR) return UNKNOWN;
        var lower = of(n.lower(), box, seed);
        var upper = of(n.upper(), box, seed);
        if (!lower.finite() || !upper.finite()) return UNKNOWN;
        var result = lerp(lower, upper, alpha);
        // Extending the lerp by t=0 returns lower exactly. At t=1 the rounded lerp can differ
        // from the native >high branch, which returns upper directly.
        return t.hi() > high && result.finite() ? result.hull(upper) : result;
    }

    private static RAA2D power(RAA2D a, float p) {
        if (!a.finite() || !(p > 0) || !Float.isFinite(p) || a.lo() < 0) return UNKNOWN;
        if (p == 1) return a;
        if (p == 2) return nonnegative(a.square());
        float lo = a.lo(), hi = a.hi();
        // The fixed positive exponent makes Math.pow semi-monotonic over nonnegative bases.
        var endpoints = new RAA2D(NoiseUtil.pow(lo, p), NoiseUtil.pow(hi, p));
        if (!endpoints.finite()) return UNKNOWN;
        if (lo == hi || lo < 0x1p-24f || hi > 16 || p < 0.125F || p > 4) return endpoints;
        // In this range the derivatives are finite. The maximum of |p(p-1)x^(p-2)| is
        // at one endpoint. Four binary32 ulps cover Math.pow, binary64 and the final cast.
        double radius = Math.abs((double) a.u()) + Math.abs((double) a.v()) + a.r();
        double center = Math.pow(a.c(), p);
        double slope = p * center / a.c();
        double curvature = Math.abs(p * (p - 1.0)) * Math.pow(p < 2 ? lo : hi, p - 2.0);
        double error = slope * a.r() + 0.5 * curvature * radius * radius;
        return RAA2D.fit(center, slope * a.u(), slope * a.v(),
            error * (1 + 0x1p-40) + 4 * Math.ulp(endpoints.hi())).intersect(endpoints);
    }

    private static RAA2D curve(PowerCurve n, RAA2D a) {
        if (!a.finite() || !Float.isFinite(n.mid()) || !validSpan(n.min(), n.max())
                || !(n.power() > 0) || !Float.isFinite(n.power())) return UNKNOWN;
        var mid = point(n.mid());
        if (a.lo() >= n.mid() || a.hi() < n.mid()) {
            boolean above = a.lo() >= n.mid();
            var delta = nonnegative(above ? a.minus(mid) : mid.minus(a));
            var v = power(delta, n.power());
            if (v.finite()) return (above ? mid.plus(v) : mid.minus(v)).map(n.min(), n.max(), n.max() - n.min());
        }
        // The two increasing branches meet at mid. The final map clamps even a power overflow.
        return new RAA2D(curveAt(n, a.lo()), curveAt(n, a.hi()));
    }

    private static float curveAt(PowerCurve n, float x) {
        float v = x >= n.mid() ? n.mid() + NoiseUtil.pow(x - n.mid(), n.power())
            : n.mid() - NoiseUtil.pow(n.mid() - x, n.power());
        return NoiseUtil.map(v, n.min(), n.max(), n.max() - n.min());
    }

    private static RAA2D boost(RAA2D a, int count) {
        if (!a.finite() || a.lo() < 0 || count < 1) return UNKNOWN;
        if (count > 16) return UNIT;
        float lo = a.lo(), hi = a.hi();
        for (int i = 0; i < count; i++) {
            // x^(1-x) increases up to 1 and decreases thereafter, also with the rounded 1-x.
            float x = NoiseUtil.pow(lo, 1 - lo), y = NoiseUtil.pow(hi, 1 - hi);
            float top = lo <= 1 && hi >= 1 ? 1 : Math.max(x, y);
            lo = Math.max(0, Math.nextDown(Math.min(x, y)));
            hi = Math.min(1, Math.nextUp(top));
        }
        return new RAA2D(lo, hi);
    }

    // Only used when a sign follows independently from the native operations. An affine
    // rounding residual can otherwise introduce a spurious negative argument to a power.
    private static RAA2D nonnegative(RAA2D a) {
        return a.finite() && a.lo() < 0 ? new RAA2D(0, a.hi()) : a;
    }

    private static RAA2D steps(Steps n, Box box, int seed) {
        if (!(n.steps() instanceof Constant k) || !(k.value() > 0) || !Float.isFinite(k.value())
                || !(n.slopeMin() instanceof Constant low) || !(n.slopeMax() instanceof Constant high)) return UNKNOWN;
        float min = low.value(), max = high.value(), count = k.value();
        var input = of(n.input(), box, seed);
        if (!input.finite()) return UNKNOWN;
        boolean flat = max - min <= 0;
        var reversed = flat ? input : ONE.minus(input);
        var scaled = reversed.times(count);
        if (!scaled.finite()) return UNKNOWN;
        // Truncation is monotone. In a single bin the stepped term becomes a constant while
        // the fractional slope still uses the original linear coordinates.
        var stepped = new RAA2D((int) scaled.lo(), (int) scaled.hi()).divide(count);
        if (flat) return stepped;
        if (!validSpan(min, max) || !stepped.finite()) return UNKNOWN;
        var alpha = reversed.minus(stepped).times(count).map(min, max, max - min);
        if (n.slopeCurve() == Interpolation.CURVE3) alpha = RAA2D.hermite(alpha);
        else if (n.slopeCurve() != Interpolation.LINEAR) return UNKNOWN;
        return ONE.minus(stepped.blend(reversed, alpha));
    }

    private static RAA2D terrace(AdvancedTerrace n, Box box, int seed) {
        var value = of(n.source(), box, seed);
        if (!value.finite() || value.hi() <= n.blendMin()) return value;
        var mask = of(n.mask(), box, seed);
        if (!mask.finite()) return UNKNOWN;
        if (mask.lo() == 0 && mask.hi() == 0) return value;
        var slope = of(n.slope(), box, seed);
        var modulation = of(n.modulation(), box, seed);
        if (!slope.finite() || !modulation.finite() || !validSpan(n.blendMin(), n.blendMax())
                || n.steps() <= 0 || n.steps() > 1024 || n.octaves() < 0 || n.octaves() > 16) return UNKNOWN;
        var result = value;
        for (int i = 1; i <= n.octaves(); i++) {
            int steps = n.steps() * i;
            var scaled = result.times(steps);
            if (!scaled.finite()) return UNKNOWN;
            var stepped = new RAA2D(NoiseUtil.round(scaled.lo()), NoiseUtil.round(scaled.hi())).divide(steps);
            result = lerp(stepped, value, slope);
        }
        float divisor = n.source().maxValue() + n.modulation().maxValue();
        if (!(divisor > 0) || !Float.isFinite(divisor)) return UNKNOWN;
        var adjusted = result.plus(modulation).divide(divisor);
        if (result.lo() >= 0 && modulation.lo() >= 0) adjusted = nonnegative(adjusted);
        // Extending alpha by zero also covers both early returns without duplicating the graph.
        var alpha = value.map(n.blendMin(), n.blendMax(), n.blendMax() - n.blendMin());
        if (!(mask.lo() == 1 && mask.hi() == 1)) {
            alpha = alpha.times(mask);
            if (unit(mask) && alpha.finite()) alpha = alpha.clamp(0, 1);
        }
        return lerp(value, adjusted, alpha);
    }

    private static RAA2D lerp(RAA2D a, RAA2D b, RAA2D t) {
        var result = a.blend(b, t);
        // For nonnegative a,b, round(b-a) >= -a and multiplication by t in [0,1]
        // preserves this bound. A correctly rounded sum therefore cannot be negative.
        return a.lo() >= 0 && b.lo() >= 0 && unit(t) ? nonnegative(result) : result;
    }

    private static RAA2D ridge(Box box, int seed, int count, float lacunarity, float gain, float[] spectral,
            float min, float max, int form, boolean billow) {
        if (!validSpan(min, max) || count < 1 || count > 16 || spectral == null || spectral.length < count
                || !(Math.abs(gain) <= 16)) return UNKNOWN;
        var value = ZERO;
        var weight = ONE;
        float amp = 2;
        for (int i = 0; i < count; i++) {
            if (!box.within(1 << 20) || !(Math.abs(spectral[i]) <= 16)) return UNKNOWN;
            var sample = RAA2D.cell(box, seed + i, form);
            if (!sample.finite()) return UNKNOWN;
            var signal = nonnegative(ONE.minus(sample.abs()).square().times(weight));
            if (!signal.finite()) return UNKNOWN;
            value = value.plus(signal.times(spectral[i]));
            if (i + 1 < count) {
                weight = signal.times(amp).clamp(0, 1);
                box = box.scale(lacunarity);
                amp *= gain;
            }
        }
        var r = value.map(min, max, max - min);
        return billow && r.finite() ? ONE.minus(r).clamp(0, 1) : r;
    }

    private static RAA2D worley(WorleyEdge n, Box b, int seed) {
        // WorleyEdge explicitly replaces any non-finite sample by edge.min() before the unit map.
        if (!b.within(1 << 20) || !(Math.abs(n.distance()) <= 16)
                || n.distanceFunction() != DistanceFunction.EUCLIDEAN
                || n.edgeFunction() != EdgeFunction.DISTANCE_2 && n.edgeFunction() != EdgeFunction.DISTANCE_2_ADD)
            return UNIT;
        int x0 = NoiseUtil.floor(b.x().lo()), x1 = NoiseUtil.floor(b.x().hi());
        int z0 = NoiseUtil.floor(b.z().lo()), z1 = NoiseUtil.floor(b.z().hi());
        if (x1 - x0 > 1 || z1 - z0 > 1) return UNIT;
        if (x0 == x1 && z0 == z1) return features(n, b.x(), b.z(), x0, z0, seed);
        RAA2D result = null;
        for (int z = z0; z <= z1; z++) {
            var az = b.z().clamp(z, z + 1);
            for (int x = x0; x <= x1; x++) {
                var part = features(n, b.x().clamp(x, x + 1), az, x, z, seed);
                result = result == null ? part : result.hull(part);
            }
        }
        return result;
    }

    private static RAA2D features(WorleyEdge n, RAA2D x, RAA2D z, int cx, int cz, int seed) {
        var edge = n.edgeFunction();
        boolean sum = edge == EdgeFunction.DISTANCE_2_ADD;
        RAA2D first = null, second = null;
        for (int j = cz - 1; j <= cz + 1; j++) {
            for (int i = cx - 1; i <= cx + 1; i++) {
                var v = NoiseUtil.cell(seed, i, j);
                var dx = point(i + v.x() * n.distance()).minus(x);
                var dz = point(j + v.y() * n.distance()).minus(z);
                var d = dx.square().plus(dz.square());
                if (!d.finite()) return UNIT;
                if (first == null) {
                    first = d;
                    continue;
                }
                // Insert the new site by comparing it with the two previous nearest sites.
                var candidate = first.max(d);
                second = second == null ? candidate : second.min(candidate);
                first = first.min(d);
            }
        }
        var value = sum ? second.plus(first) : second;
        return value.minus(ONE).map(edge.min(), edge.max(), edge.range());
    }

    // For t in [0,1] the sum of absolute cubic interpolation weights is
    // 1+2*t*(1-t) <= 1.5. Lattice values are in [-1,1]. In each pass intermediate
    // magnitudes are < 32 and accumulated float rounding is < 0.001 (at most
    // 16 roundings with error <= 2^-19 each, amplified by at most 16 since
    // |p| <= 6.01 and |a-b-p| <= 9.01 in the larger second pass). The two passes
    // and final 0.44444445f scaling therefore stay inside [-1.01,1.01].
    private static final RAA2D CUBIC = new RAA2D(-1.01F, 1.01F);

    private static RAA2D cubic(Cubic n, Box box, int seed) {
        if (!validSpan(n.minValue(), n.maxValue()) || n.octaves() < 1 || n.octaves() > 16
                || !(Math.abs(n.gain()) <= 16)) return UNKNOWN;
        var sum = ZERO;
        float amp = 1;
        for (int i = 0; i < n.octaves(); i++) {
            if (!box.within(1 << 20)) return UNKNOWN;
            var sample = cubicCell(box, seed + i);
            sum = i == 0 ? sample : sum.plus(sample.times(amp));
            if (i + 1 < n.octaves()) box = box.scale(n.lacunarity());
            amp *= n.gain();
        }
        return sum.map(n.minValue(), n.maxValue(), n.maxValue() - n.minValue());
    }

    private static RAA2D cubicCell(Box box, int seed) {
        int x0 = NoiseUtil.floor(box.x().lo()), x1 = NoiseUtil.floor(box.x().hi());
        int z0 = NoiseUtil.floor(box.z().lo()), z1 = NoiseUtil.floor(box.z().hi());
        if (x1 - x0 > 1 || z1 - z0 > 1) return CUBIC;
        RAA2D result = null;
        for (int j = z0; j <= z1; j++) {
            var tz = box.z().minus(point(j)).clamp(0, 1);
            for (int i = x0; i <= x1; i++) {
                var tx = box.x().minus(point(i)).clamp(0, 1);
                var part = polynomial(row(seed, i, j - 1, tx), row(seed, i, j, tx),
                    row(seed, i, j + 1, tx), row(seed, i, j + 2, tx), tz).times(0.44444445F);
                result = result == null ? part : result.hull(part);
            }
        }
        return result.intersect(CUBIC);
    }

    private static RAA2D row(int seed, int x, int z, RAA2D t) {
        return polynomial(point(NoiseUtil.valCoord2D(seed, x - 1, z)), point(NoiseUtil.valCoord2D(seed, x, z)),
            point(NoiseUtil.valCoord2D(seed, x + 1, z)), point(NoiseUtil.valCoord2D(seed, x + 2, z)), t);
    }

    private static RAA2D polynomial(RAA2D a, RAA2D b, RAA2D c, RAA2D d, RAA2D t) {
        // Follow NoiseUtil.cubicLerp's evaluation order including the repeated binary32 t*t.
        var ab = a.minus(b);
        var p = d.minus(c).minus(ab);
        var t2 = t.square();
        return t2.times(t).times(p).plus(t2.times(ab.minus(p))).plus(t.times(c.minus(a))).plus(b);
    }
}
