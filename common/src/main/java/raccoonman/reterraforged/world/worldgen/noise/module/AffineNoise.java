package raccoonman.reterraforged.world.worldgen.noise.module;

import raccoonman.reterraforged.world.worldgen.noise.NoiseUtil;
import raccoonman.reterraforged.world.worldgen.noise.domain.AffineDomain;
import raccoonman.reterraforged.world.worldgen.noise.function.DistanceFunction;
import raccoonman.reterraforged.world.worldgen.noise.function.EdgeFunction;
import raccoonman.reterraforged.world.worldgen.noise.function.Interpolation;

/**
 * Native fixed-seed terrain recipes only. An unsupported branch cannot furnish a certificate.
 *
 * <p>Every method here fills the form it is given last, or the only one it is given, and returns it. That form is never
 * one of the box.
 */
public final class AffineNoise {
    private AffineNoise() {}

    /** Encloses the noise over the box. Unknown where there is no finite bound. The box stays as it is. */
    public static AffineForm of(Noise noise, AffineBox box, int seed, AffineForm out) {
        if (!box.finite()) return out.unknown();
        long mark = box.work.mark();
        bound(noise, box, seed, out);
        box.work.release(mark);
        return out;
    }

    // Leaves what it takes from the stacks to of().
    private static AffineForm bound(Noise noise, AffineBox box, int seed, AffineForm out) {
        var work = box.work;
        if (noise instanceof Constant c) return out.point(c.value());
        if (noise instanceof ShiftSeed n) return of(n.input(), box, seed + n.shift(), out);
        // Perlin uses the seed in the node. Simplex and ridge use the shifted call-site seed.
        if (noise instanceof Perlin n && (n.interpolation() == Interpolation.CURVE3 || n.interpolation() == Interpolation.CURVE4)) {
            return work.octaves.sum(box, n.seed(), n.frequency(), n.octaves(), n.lacunarity(), n.gain(), n.min(), n.max(),
                n.interpolation() == Interpolation.CURVE4 ? 4 : 1, out);
        }
        if (noise instanceof Perlin2 n && (n.interpolation() == Interpolation.CURVE3 || n.interpolation() == Interpolation.CURVE4)) {
            return work.octaves.sum(box, n.seed(), n.frequency(), n.octaves(), n.lacunarity(), n.gain(), n.min(), n.max(),
                n.interpolation() == Interpolation.CURVE4 ? 5 : 2, out);
        }
        if (noise instanceof Simplex n) {
            return work.octaves.sum(box, seed, n.frequency(), n.octaves(), n.lacunarity(), n.gain(), n.min(), n.max(), 0, out);
        }
        if (noise instanceof Simplex2 n) {
            return work.octaves.sum(box, seed, n.frequency(), n.octaves(), n.lacunarity(), n.gain(), n.min(), n.max(), 3, out);
        }
        if (noise instanceof Warp n) {
            return work.memo.get(n, box, seed, out) ? out
                : work.memo.put(n, box, seed, of(n.input(), AffineDomain.warp(n.domain(), box, seed), seed, out));
        }
        if (noise instanceof Frequency n && n.xFreq() instanceof Constant x && n.zFreq() instanceof Constant z) {
            return of(n.input(), work.box().set(box).scale(x.value(), z.value()), seed, out);
        }
        if (noise instanceof Cache2d n) {
            of(n.noise(), box, seed, out);
            // These native cache nodes are always sampled with a fixed seed. Long.MIN_VALUE,
            // the initial key, can return zero without reading its source at (-0f, +0f).
            return out.finite() && containsZero(box.x()) && containsZero(box.z()) ? out.hull(0, 0) : out;
        }
        if (noise instanceof ErosionInputCache n) return of(n.source(), box, seed, out);
        if (noise instanceof Map n && n.from() instanceof Constant && n.to() instanceof Constant)
            return mapped(n, of(n.alpha(), box, seed, out));
        if (noise instanceof Clamp n && n.min() instanceof Constant low && n.max() instanceof Constant high) {
            of(n.input(), box, seed, out);
            return out.finite() && low.value() <= high.value() ? out.clamp(low.value(), high.value()) : out.unknown();
        }
        if (noise instanceof Add n) {
            of(n.input1(), box, seed, out);
            var b = n.input1() == n.input2() ? out : of(n.input2(), box, seed, work.form());
            boolean positive = out.lo() >= 0 && b.lo() >= 0;
            out.plus(b);
            return positive ? out.nonnegative() : out;
        }
        if (noise instanceof Multiply n) {
            if (n.input2() instanceof Constant) return multiply(n, box, seed, out);
            return work.memo.get(n, box, seed, out) ? out : work.memo.put(n, box, seed, multiply(n, box, seed, out));
        }
        if (noise instanceof Max n) {
            of(n.input1(), box, seed, out);
            var b = of(n.input2(), box, seed, work.form());
            return out.finite() && b.finite() ? out.max(b) : out.unknown();
        }
        if (noise instanceof Min n) {
            of(n.input1(), box, seed, out);
            var b = of(n.input2(), box, seed, work.form());
            return out.finite() && b.finite() ? out.min(b) : out.unknown();
        }
        if (noise instanceof Abs n) return of(n.input(), box, seed, out).abs();
        if (noise instanceof Alpha n && n.alpha() instanceof Constant alpha) {
            return of(n.input(), box, seed, out).times(alpha.value()).plus(1 - alpha.value());
        }
        if (noise instanceof Invert n) {
            if (!of(n.input(), box, seed, out).finite()) return out.unknown();
            float min = n.input().minValue(), max = n.input().maxValue();
            return min <= max ? out.clamp(min, max).subtractFrom(max).nonnegative() : out.unknown();
        }
        if (noise instanceof Curve n && n.curveFunction() == Interpolation.CURVE3) {
            return of(n.input(), box, seed, out).hermite(work);
        }
        if (noise instanceof Blend n) return blend(n, box, seed, out);
        if (noise instanceof Threshold n) {
            var a = of(n.input(), box, seed, work.form());
            var t = of(n.threshold(), box, seed, work.form());
            if (!a.finite() || !t.finite()) return out.unknown();
            if (a.lo() > t.hi()) return of(n.upper(), box, seed, out);
            if (a.hi() <= t.lo()) return of(n.lower(), box, seed, out);
            of(n.lower(), box, seed, out);
            return out.hull(of(n.upper(), box, seed, work.form()));
        }
        if (noise instanceof Power n) return power(of(n.input(), box, seed, out), n.power());
        if (noise instanceof PowerCurve n) return curve(n, of(n.input(), box, seed, out));
        if (noise instanceof Boost n) return boost(of(n.input(), box, seed, out), n.iterations());
        if (noise instanceof Steps n) return steps(n, box, seed, out);
        if (noise instanceof AdvancedTerrace n) return terrace(n, box, seed, out);
        if (noise instanceof Terrace n && of(n.input(), box, seed, out).finite()
                && unit(of(n.ramp(), box, seed, out)) && unit(of(n.cliff(), box, seed, out))
                && unit(of(n.rampHeight(), box, seed, out))) {
            // The private steps are validated by Terrace itself before the global range is used.
            long h = n.heightBounds();
            return NoiseRange.finite(h) ? out.range(NoiseRange.lo(h), NoiseRange.hi(h)) : out.unknown();
        }
        if (noise instanceof Erosion n && n.blendMode() == Erosion.BlendMode.CONSTANT && n.octaves() == 2
                && n.amplitude() >= 0 && n.amplitude() <= 1 && n.gridSize() > 0 && Float.isFinite(n.gridSize())
                && n.gridSize() * n.distanceFallOff() > 0 && Float.isFinite(n.gridSize() * n.distanceFallOff())
                && n.strength() >= 0 && n.strength() <= 1) {
            // Each stencil's minimum starts finite and nonnegative, ignoring NaNs, and is clamped
            // after sqrt and normalization. The rounded weighted sum is bounded by its own divisor.
            var input = of(n.input(), box, seed, work.form());
            return lerp(unitRange(out), input, work.form().point(1 - n.strength()), work);
        }
        if (noise instanceof WorleyEdge n) return worley(n, work.box().set(box).scale(n.frequency()), seed, out);
        if (noise instanceof PerlinRidge n && (n.interpolation() == Interpolation.CURVE3 || n.interpolation() == Interpolation.CURVE4))
            return ridge(box, seed, n.frequency(), n.octaves(), n.lacunarity(), n.gain(),
                n.spectralWeights(), n.min(), n.max(), n.interpolation() == Interpolation.CURVE4 ? 4 : 1, false, out);
        if (noise instanceof Billow n && (n.interpolation() == Interpolation.CURVE3 || n.interpolation() == Interpolation.CURVE4))
            return ridge(box, seed, n.frequency(), n.octaves(), n.lacunarity(), n.gain(),
                n.spectralWeights(), n.min(), n.max(), n.interpolation() == Interpolation.CURVE4 ? 4 : 1, true, out);
        if (noise instanceof SimplexRidge n)
            return ridge(box, seed, n.frequency(), n.octaves(), n.lacunarity(), n.gain(),
                n.spectralWeights(), n.min(), n.max(), 3, false, out);
        if (noise instanceof Cubic n) return cubic(n, work.box().set(box).scale(n.frequency()), seed, out);
        return out.unknown();
    }

    /**
     * The two axes of a domain warp. A Perlin pair shares its coordinates, amplitudes and basis tables. Where outX has no
     * finite bound, outZ has none either.
     */
    public static void axes(Noise x, Noise z, AffineBox box, int seed, AffineForm outX, AffineForm outZ) {
        if (x instanceof Map a && z instanceof Map b && a.alpha() instanceof Perlin p && b.alpha() instanceof Perlin q
                && p.interpolation() == Interpolation.CURVE3 && q.interpolation() == Interpolation.CURVE3
                && p.frequency() == q.frequency() && p.octaves() == q.octaves() && p.lacunarity() == q.lacunarity()
                && p.gain() == q.gain() && p.min() == q.min() && p.max() == q.max()
                && AffineOctaves.summable(p.octaves(), p.gain(), p.min(), p.max())) {
            box.work.octaves.axes(box, p.seed(), q.seed(), p.frequency(), p.octaves(), p.lacunarity(), p.gain(),
                p.min(), p.max(), 1, outX, outZ);
            mapped(a, outX);
            mapped(b, outZ);
            return;
        }
        of(x, box, seed, outX);
        if (x == z || !outX.finite()) outZ.set(outX);
        else of(z, box, seed, outZ);
    }

    private static AffineForm mapped(Map n, AffineForm a) {
        if (!(n.from() instanceof Constant low) || !(n.to() instanceof Constant high) || !a.finite()) return a.unknown();
        float min = n.alpha().minValue(), span = n.alpha().maxValue() - min;
        if (!(span > 0) || !Float.isFinite(span)) return a.unknown();
        // The Map node normalizes without clamping, unlike the four-argument NoiseUtil.map.
        boolean positive = a.lo() >= min && low.value() >= 0 && high.value() >= low.value();
        if (min != 0) a.minus(min);
        if (span != 1) a.divide(span);
        float scale = high.value() - low.value();
        if (scale != 1) a.times(scale);
        if (low.value() != 0) a.plus(low.value());
        return positive ? a.nonnegative() : a;
    }

    private static AffineForm multiply(Multiply n, AffineBox box, int seed, AffineForm out) {
        if (!of(n.input1(), box, seed, out).finite()) return out.unknown();
        if (out.lo() == 0 && out.hi() == 0) return out.point(0); // Same short circuit as Multiply.compute.
        if (n.input1() == n.input2()) return out.square().nonnegative();
        var b = box.work.form();
        if (n.input2() instanceof Constant k) b.point(k.value());
        else of(n.input2(), box, seed, b);
        boolean positive = out.lo() >= 0 && b.lo() >= 0;
        out.times(b);
        return positive ? out.nonnegative() : out;
    }

    private static boolean containsZero(AffineForm a) {
        return a.lo() <= 0 && a.hi() >= 0;
    }

    private static boolean unit(AffineForm a) {
        return a.finite() && a.lo() >= 0 && a.hi() <= 1;
    }

    private static AffineForm unitRange(AffineForm out) {
        return out.range(0, 1);
    }

    private static boolean validSpan(float min, float max) {
        return max > min && Float.isFinite(max - min);
    }

    private static AffineForm blend(Blend n, AffineBox box, int seed, AffineForm out) {
        var work = box.work;
        var alpha = of(n.alpha(), box, seed, work.form());
        if (!alpha.finite()) return out.unknown();
        float min = n.alpha().minValue(), max = n.alpha().maxValue();
        float mid = min + (max - min) * n.mid();
        float low = Math.max(min, mid - n.range() / 2), high = Math.min(max, mid + n.range() / 2);
        float first = alpha.lo(), last = alpha.hi();
        if (last < low) return of(n.lower(), box, seed, out);
        if (first > high && first >= low) return of(n.upper(), box, seed, out);
        if (!validSpan(low, high)) return out.unknown();
        alpha.map(low, high, high - low);
        if (n.interpolation() == Interpolation.CURVE3) alpha.hermite(work);
        else if (n.interpolation() != Interpolation.LINEAR) return out.unknown();
        of(n.lower(), box, seed, out);
        var upper = of(n.upper(), box, seed, work.form());
        if (!out.finite() || !upper.finite()) return out.unknown();
        lerp(out, upper, alpha, work);
        // Extending the lerp by t=0 returns lower exactly. At t=1 the rounded lerp can differ
        // from the native >high branch, which returns upper directly.
        return last > high && out.finite() ? out.hull(upper) : out;
    }

    private static AffineForm power(AffineForm a, float p) {
        if (!a.finite() || !(p > 0) || !Float.isFinite(p) || a.lo() < 0) return a.unknown();
        if (p == 1) return a;
        if (p == 2) return a.square().nonnegative();
        float lo = a.lo(), hi = a.hi(), c = a.c, u = a.u, v = a.v, r = a.r;
        // The fixed positive exponent makes Math.pow semi-monotonic over nonnegative bases.
        float least = NoiseUtil.pow(lo, p), most = NoiseUtil.pow(hi, p);
        if (!a.range(least, most).finite()) return a.unknown();
        if (lo == hi || lo < 0x1p-24f || hi > 16 || p < 0.125F || p > 4) return a;
        // In this range the derivatives are finite. The maximum of |p(p-1)x^(p-2)| is
        // at one endpoint. Four binary32 ulps cover Math.pow, binary64 and the final cast.
        double radius = Math.abs((double) u) + Math.abs((double) v) + r;
        double center = Math.pow(c, p);
        double slope = p * center / c;
        double curvature = Math.abs(p * (p - 1.0)) * Math.pow(p < 2 ? lo : hi, p - 2.0);
        double error = slope * r + 0.5 * curvature * radius * radius;
        return a.fit(center, slope * u, slope * v, error * (1 + 0x1p-40) + 4 * Math.ulp(a.hi())).intersect(least, most);
    }

    private static AffineForm curve(PowerCurve n, AffineForm a) {
        if (!a.finite() || !Float.isFinite(n.mid()) || !validSpan(n.min(), n.max())
                || !(n.power() > 0) || !Float.isFinite(n.power())) return a.unknown();
        float lo = a.lo(), hi = a.hi(), mid = n.mid();
        if (lo >= mid || hi < mid) {
            boolean above = lo >= mid;
            power((above ? a.minus(mid) : a.subtractFrom(mid)).nonnegative(), n.power());
            if (a.finite()) return (above ? a.plus(mid) : a.subtractFrom(mid)).map(n.min(), n.max(), n.max() - n.min());
        }
        // The two increasing branches meet at mid. The final map clamps even a power overflow.
        return a.range(curveAt(n, lo), curveAt(n, hi));
    }

    private static float curveAt(PowerCurve n, float x) {
        float v = x >= n.mid() ? n.mid() + NoiseUtil.pow(x - n.mid(), n.power())
            : n.mid() - NoiseUtil.pow(n.mid() - x, n.power());
        return NoiseUtil.map(v, n.min(), n.max(), n.max() - n.min());
    }

    private static AffineForm boost(AffineForm a, int count) {
        if (!a.finite() || a.lo() < 0 || count < 1) return a.unknown();
        if (count > 16) return unitRange(a);
        float lo = a.lo(), hi = a.hi();
        for (int i = 0; i < count; i++) {
            // x^(1-x) increases up to 1 and decreases thereafter, also with the rounded 1-x.
            float x = NoiseUtil.pow(lo, 1 - lo), y = NoiseUtil.pow(hi, 1 - hi);
            float top = lo <= 1 && hi >= 1 ? 1 : Math.max(x, y);
            lo = Math.max(0, Math.nextDown(Math.min(x, y)));
            hi = Math.min(1, Math.nextUp(top));
        }
        return a.range(lo, hi);
    }

    private static AffineForm steps(Steps n, AffineBox box, int seed, AffineForm out) {
        if (!(n.steps() instanceof Constant k) || !(k.value() > 0) || !Float.isFinite(k.value())
                || !(n.slopeMin() instanceof Constant low) || !(n.slopeMax() instanceof Constant high)) return out.unknown();
        float min = low.value(), max = high.value(), count = k.value();
        if (!of(n.input(), box, seed, out).finite()) return out.unknown();
        var work = box.work;
        boolean flat = max - min <= 0;
        var reversed = flat ? out : out.subtractFrom(1);
        var stepped = work.form().set(reversed).times(count);
        if (!stepped.finite()) return out.unknown();
        // Truncation is monotone. In a single bin the stepped term becomes a constant while
        // the fractional slope still uses the original linear coordinates.
        stepped.range((int) stepped.lo(), (int) stepped.hi()).divide(count);
        if (flat) return out.set(stepped);
        if (!validSpan(min, max) || !stepped.finite()) return out.unknown();
        var alpha = work.form().set(reversed).minus(stepped).times(count).map(min, max, max - min);
        if (n.slopeCurve() == Interpolation.CURVE3) alpha.hermite(work);
        else if (n.slopeCurve() != Interpolation.LINEAR) return out.unknown();
        return out.set(stepped.blend(reversed, alpha, work)).subtractFrom(1);
    }

    private static AffineForm terrace(AdvancedTerrace n, AffineBox box, int seed, AffineForm out) {
        var value = of(n.source(), box, seed, out);
        if (!value.finite() || value.hi() <= n.blendMin()) return value;
        var work = box.work;
        var mask = of(n.mask(), box, seed, work.form());
        if (!mask.finite()) return out.unknown();
        if (mask.lo() == 0 && mask.hi() == 0) return value;
        var slope = of(n.slope(), box, seed, work.form());
        var modulation = of(n.modulation(), box, seed, work.form());
        if (!slope.finite() || !modulation.finite() || !validSpan(n.blendMin(), n.blendMax())
                || n.steps() <= 0 || n.steps() > 1024 || n.octaves() < 0 || n.octaves() > 16) return out.unknown();
        AffineForm result = work.form().set(value), stepped = work.form();
        for (int i = 1; i <= n.octaves(); i++) {
            int steps = n.steps() * i;
            stepped.set(result).times(steps);
            if (!stepped.finite()) return out.unknown();
            stepped.range(NoiseUtil.round(stepped.lo()), NoiseUtil.round(stepped.hi())).divide(steps);
            lerp(stepped, value, slope, work);
            var last = result;
            result = stepped;
            stepped = last;
        }
        float divisor = n.source().maxValue() + n.modulation().maxValue();
        if (!(divisor > 0) || !Float.isFinite(divisor)) return out.unknown();
        boolean positive = result.lo() >= 0 && modulation.lo() >= 0;
        var adjusted = result.plus(modulation).divide(divisor);
        if (positive) adjusted.nonnegative();
        // Extending alpha by zero also covers both early returns without duplicating the graph.
        var alpha = work.form().set(value).map(n.blendMin(), n.blendMax(), n.blendMax() - n.blendMin());
        if (!(mask.lo() == 1 && mask.hi() == 1)) {
            alpha.times(mask);
            if (unit(mask) && alpha.finite()) alpha.clamp(0, 1);
        }
        return lerp(value, adjusted, alpha, work);
    }

    /** Overwrites a. */
    private static AffineForm lerp(AffineForm a, AffineForm b, AffineForm t, AffineWork work) {
        // For nonnegative a,b, round(b-a) >= -a and multiplication by t in [0,1]
        // preserves this bound. A correctly rounded sum therefore cannot be negative.
        boolean positive = a.lo() >= 0 && b.lo() >= 0 && unit(t);
        a.blend(b, t, work);
        return positive ? a.nonnegative() : a;
    }

    private static AffineForm ridge(AffineBox box, int seed, float frequency, int count, float lacunarity, float gain,
            float[] spectral, float min, float max, int form, boolean billow, AffineForm out) {
        if (!validSpan(min, max) || count < 1 || count > 16 || spectral == null || spectral.length < count
                || !(Math.abs(gain) <= 16)) return out.unknown();
        box.work.octaves.ridge(box, seed, frequency, count, lacunarity, gain, spectral, min, max, form, out);
        return billow && out.finite() ? out.subtractFrom(1).clamp(0, 1) : out;
    }

    private static AffineForm worley(WorleyEdge n, AffineBox b, int seed, AffineForm out) {
        // WorleyEdge explicitly replaces any non-finite sample by edge.min() before the unit map.
        if (!b.within(1 << 20) || !(Math.abs(n.distance()) <= 16)
                || n.distanceFunction() != DistanceFunction.EUCLIDEAN
                || n.edgeFunction() != EdgeFunction.DISTANCE_2 && n.edgeFunction() != EdgeFunction.DISTANCE_2_ADD)
            return unitRange(out);
        int x0 = NoiseUtil.floor(b.x().lo()), x1 = NoiseUtil.floor(b.x().hi());
        int z0 = NoiseUtil.floor(b.z().lo()), z1 = NoiseUtil.floor(b.z().hi());
        if (x1 - x0 > 1 || z1 - z0 > 1) return unitRange(out);
        var work = b.work;
        if (x0 == x1 && z0 == z1) return features(n, b.x(), b.z(), x0, z0, seed, work, out);
        AffineForm ax = work.form(), az = work.form(), part = work.form();
        for (int z = z0; z <= z1; z++) {
            az.set(b.z()).clamp(z, z + 1);
            for (int x = x0; x <= x1; x++) {
                features(n, ax.set(b.x()).clamp(x, x + 1), az, x, z, seed, work, part);
                if (x == x0 && z == z0) out.set(part);
                else out.hull(part);
            }
        }
        return out;
    }

    private static AffineForm features(WorleyEdge n, AffineForm x, AffineForm z, int cx, int cz, int seed, AffineWork work,
                                       AffineForm out) {
        var edge = n.edgeFunction();
        boolean sum = edge == EdgeFunction.DISTANCE_2_ADD;
        long mark = work.mark();
        AffineForm first = work.form(), second = out, d = work.form(), dz = work.form(), candidate = work.form();
        int sites = 0;
        for (int j = cz - 1; j <= cz + 1; j++) {
            for (int i = cx - 1; i <= cx + 1; i++) {
                var v = NoiseUtil.cell(seed, i, j);
                d.set(x).subtractFrom(i + v.x() * n.distance());
                dz.set(z).subtractFrom(j + v.y() * n.distance());
                d.square().plus(dz.square());
                if (!d.finite()) {
                    work.release(mark);
                    return unitRange(out);
                }
                if (sites++ == 0) {
                    first.set(d);
                    continue;
                }
                // Insert the new site by comparing it with the two previous nearest sites.
                candidate.set(first).max(d);
                if (sites == 2) second.set(candidate);
                else second.min(candidate);
                first.min(d);
            }
        }
        if (sum) second.plus(first);
        work.release(mark);
        return second.minus(1).map(edge.min(), edge.max(), edge.range());
    }

    // For t in [0,1] the sum of absolute cubic interpolation weights is
    // 1+2*t*(1-t) <= 1.5. Lattice values are in [-1,1]. In each pass intermediate
    // magnitudes are < 32 and accumulated float rounding is < 0.001 (at most
    // 16 roundings with error <= 2^-19 each, amplified by at most 16 since
    // |p| <= 6.01 and |a-b-p| <= 9.01 in the larger second pass). The two passes
    // and final 0.44444445f scaling therefore stay inside [-1.01,1.01].
    private static final float CUBIC = 1.01F;

    private static AffineForm cubic(Cubic n, AffineBox box, int seed, AffineForm out) {
        if (!validSpan(n.minValue(), n.maxValue()) || n.octaves() < 1 || n.octaves() > 16
                || !(Math.abs(n.gain()) <= 16)) return out.unknown();
        var sample = box.work.form();
        float amp = 1;
        for (int i = 0; i < n.octaves(); i++) {
            if (!box.within(1 << 20)) return out.unknown();
            cubicCell(box, seed + i, sample);
            if (i == 0) out.set(sample);
            else out.plus(sample.times(amp));
            if (i + 1 < n.octaves()) box.scale(n.lacunarity());
            amp *= n.gain();
        }
        return out.map(n.minValue(), n.maxValue(), n.maxValue() - n.minValue());
    }

    private static AffineForm cubicCell(AffineBox box, int seed, AffineForm out) {
        int x0 = NoiseUtil.floor(box.x().lo()), x1 = NoiseUtil.floor(box.x().hi());
        int z0 = NoiseUtil.floor(box.z().lo()), z1 = NoiseUtil.floor(box.z().hi());
        if (x1 - x0 > 1 || z1 - z0 > 1) return out.range(-CUBIC, CUBIC);
        var work = box.work;
        long mark = work.mark();
        AffineForm tx = work.form(), tz = work.form(), part = work.form();
        AffineForm a = work.form(), b = work.form(), c = work.form(), d = work.form();
        for (int j = z0; j <= z1; j++) {
            tz.set(box.z()).minus(j).clamp(0, 1);
            for (int i = x0; i <= x1; i++) {
                tx.set(box.x()).minus(i).clamp(0, 1);
                row(seed, i, j - 1, tx, work, a);
                row(seed, i, j, tx, work, b);
                row(seed, i, j + 1, tx, work, c);
                row(seed, i, j + 2, tx, work, d);
                polynomial(a, b, c, d, tz, work, part).times(0.44444445F);
                if (i == x0 && j == z0) out.set(part);
                else out.hull(part);
            }
        }
        work.release(mark);
        return out.intersect(-CUBIC, CUBIC);
    }

    private static AffineForm row(int seed, int x, int z, AffineForm t, AffineWork work, AffineForm out) {
        long mark = work.mark();
        polynomial(work.form().point(NoiseUtil.valCoord2D(seed, x - 1, z)), work.form().point(NoiseUtil.valCoord2D(seed, x, z)),
            work.form().point(NoiseUtil.valCoord2D(seed, x + 1, z)), work.form().point(NoiseUtil.valCoord2D(seed, x + 2, z)),
            t, work, out);
        work.release(mark);
        return out;
    }

    private static AffineForm polynomial(AffineForm a, AffineForm b, AffineForm c, AffineForm d, AffineForm t,
                                         AffineWork work, AffineForm out) {
        // Follow NoiseUtil.cubicLerp's evaluation order including the repeated binary32 t*t.
        long mark = work.mark();
        var ab = work.form().set(a).minus(b);
        var p = work.form().set(d).minus(c).minus(ab);
        var t2 = work.form().set(t).square();
        out.set(t2).times(t).times(p).plus(t2.times(ab.minus(p)));
        out.plus(p.set(t).times(ab.set(c).minus(a))).plus(b);
        work.release(mark);
        return out;
    }
}
