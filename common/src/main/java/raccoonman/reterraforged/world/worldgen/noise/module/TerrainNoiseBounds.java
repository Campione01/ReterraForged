package raccoonman.reterraforged.world.worldgen.noise.module;

import net.minecraft.core.Holder;
import raccoonman.reterraforged.world.worldgen.noise.NoiseUtil;
import raccoonman.reterraforged.world.worldgen.noise.domain.Domains;
import raccoonman.reterraforged.world.worldgen.noise.function.DistanceFunction;
import raccoonman.reterraforged.world.worldgen.noise.function.EdgeFunction;
import raccoonman.reterraforged.world.worldgen.noise.function.Interpolation;
import raccoonman.reterraforged.world.worldgen.noise.module.NoiseRange.Box;

import static raccoonman.reterraforged.world.worldgen.noise.module.NoiseRange.UNIT;
import static raccoonman.reterraforged.world.worldgen.noise.module.NoiseRange.UNKNOWN;
import static raccoonman.reterraforged.world.worldgen.noise.module.NoiseRange.point;

/** Interval evaluation of the native land recipes. An unsupported operation has no finite certificate. */
public final class TerrainNoiseBounds {
    private TerrainNoiseBounds() {}

    /** The registry supplies the ground. Its advertised min/max are not a bound on arbitrary datapack code. */
    public static float constantGround(Noise noise) {
        if (noise instanceof Noises.HolderHolder reference && reference.holder().getClass() == Holder.Reference.class
                && reference.holder().isBound()) noise = reference.holder().value();
        return noise instanceof Constant constant ? constant.value() : Float.NaN;
    }

    public static NoiseRange of(Noise noise, Box box, int seed, boolean local) {
        if (box == null || !box.x().finite() || !box.z().finite()) return UNKNOWN;
        if (noise instanceof Constant c) return point(c.value());
        if (noise instanceof ShiftSeed n) return of(n.input(), box, seed + n.shift(), local);
        if (noise instanceof Cache2d n) {
            var value = of(n.noise(), box, seed, local);
            // The initial key encodes (-0f, +0f).
            return box.x().lo() <= 0 && box.x().hi() >= 0 && box.z().lo() <= 0 && box.z().hi() >= 0
                ? value.hull(point(0)) : value;
        }
        if (noise instanceof ErosionInputCache n) return of(n.source(), box, seed, local);
        if (noise instanceof Warp n) return of(n.input(), Domains.terrainBounds(n.domain(), box, seed, local), seed, local);
        if (noise instanceof Add n) return of(n.input1(), box, seed, local).plus(of(n.input2(), box, seed, local));
        if (noise instanceof Multiply n) return of(n.input1(), box, seed, local).times(of(n.input2(), box, seed, local));
        if (noise instanceof Max n) {
            var a = of(n.input1(), box, seed, local);
            var b = of(n.input2(), box, seed, local);
            return a.finite() && b.finite() ? new NoiseRange(Math.max(a.lo(), b.lo()), Math.max(a.hi(), b.hi())) : UNKNOWN;
        }
        if (noise instanceof Clamp n && n.min() instanceof Constant low && n.max() instanceof Constant high) {
            var a = of(n.input(), box, seed, local);
            return a.finite() && low.value() <= high.value() ? a.clamp(low.value(), high.value()) : UNKNOWN;
        }
        if (noise instanceof Map n && n.from() instanceof Constant low && n.to() instanceof Constant high) {
            var a = of(n.alpha(), box, seed, local);
            if (!a.finite()) return UNKNOWN;
            float min = n.alpha().minValue(), span = n.alpha().maxValue() - min;
            return span > 0 && Float.isFinite(span)
                ? point(low.value()).plus(a.minus(point(min)).divide(span).times(high.value() - low.value())) : UNKNOWN;
        }
        if (noise instanceof Alpha n && n.alpha() instanceof Constant alpha) {
            return of(n.input(), box, seed, local).times(alpha.value()).plus(point(1 - alpha.value()));
        }
        if (noise instanceof Invert n) {
            var a = of(n.input(), box, seed, local);
            if (!a.finite()) return UNKNOWN;
            float min = n.input().minValue(), max = n.input().maxValue();
            return min <= max ? point(max).minus(a.clamp(min, max)) : UNKNOWN;
        }
        if (noise instanceof Curve n && n.curveFunction() == Interpolation.CURVE3) {
            var t = of(n.input(), box, seed, local);
            return t.square().times(point(3).minus(t.times(2)));
        }
        if (noise instanceof Blend n && n.interpolation() == Interpolation.LINEAR) {
            var t = of(n.alpha(), box, seed, local);
            if (!t.finite()) return UNKNOWN;
            float min = n.alpha().minValue(), max = n.alpha().maxValue();
            float mid = min + (max - min) * n.mid();
            float low = Math.max(min, mid - n.range() / 2), high = Math.min(max, mid + n.range() / 2);
            if (t.hi() < low) return of(n.lower(), box, seed, local);
            if (t.lo() > high) return of(n.upper(), box, seed, local);
            if (!(high > low) || !Float.isFinite(high - low)) return UNKNOWN;
            return of(n.lower(), box, seed, local).blend(of(n.upper(), box, seed, local), UNIT);
        }
        if (noise instanceof Power n && n.power() > 0 && Float.isFinite(n.power())) {
            var a = of(n.input(), box, seed, local);
            return a.finite() && a.lo() >= 0
                ? new NoiseRange(NoiseUtil.pow(a.lo(), n.power()), NoiseUtil.pow(a.hi(), n.power())) : UNKNOWN;
        }
        if (noise instanceof PowerCurve n && n.power() > 0 && Float.isFinite(n.power())) {
            var a = of(n.input(), box, seed, local);
            // The power takes an absolute difference before mapping. Even overflow clamps to an endpoint.
            return a.finite() && Float.isFinite(n.mid()) && validSpan(n.min(), n.max()) ? UNIT : UNKNOWN;
        }
        if (noise instanceof Boost n) {
            var a = of(n.input(), box, seed, local);
            // v^(1-v) lies in [0,1] for every finite v >= 0, including v = 0 and v = 1.
            return a.finite() && a.lo() >= 0 ? UNIT : UNKNOWN;
        }
        if (noise instanceof AdvancedTerrace n) return terrace(n, box, seed, local);
        if (noise instanceof Terrace n && of(n.input(), box, seed, local).finite()
                && unit(of(n.ramp(), box, seed, local)) && unit(of(n.cliff(), box, seed, local))
                && unit(of(n.rampHeight(), box, seed, local))) return n.heightBounds();
        if (noise instanceof Steps n && n.steps() instanceof Constant steps && steps.value() > 0 &&
                n.slopeMin() instanceof Constant min && n.slopeMax() instanceof Constant max &&
                validSpan(min.value(), max.value()) &&
                (n.slopeCurve() == Interpolation.LINEAR || n.slopeCurve() == Interpolation.CURVE3)) {
            var reversed = point(1).minus(of(n.input(), box, seed, local));
            if (!reversed.finite()) return UNKNOWN;
            var scaled = reversed.times(steps.value());
            var stepped = new NoiseRange((int) scaled.lo(), (int) scaled.hi()).divide(steps.value());
            // The slope argument is clamped to [0,1]. Hermite is t*t*(3-2*t).
            var alpha = n.slopeCurve() == Interpolation.LINEAR ? UNIT : new NoiseRange(0, 3);
            return point(1).minus(stepped.plus(reversed.minus(stepped).times(alpha)));
        }
        if (noise instanceof Erosion n && n.blendMode() == Erosion.BlendMode.CONSTANT && n.octaves() == 2
                && n.amplitude() >= 0 && n.amplitude() <= 1 && n.gridSize() > 0 && Float.isFinite(n.gridSize())
                && n.gridSize() * n.distanceFallOff() > 0 && Float.isFinite(n.gridSize() * n.distanceFallOff())) {
            var a = of(n.input(), box, seed, local);
            // Each octave clamps sqrt(minimum squared distance) / gridSize. NaN distances never replace
            // the finite initial minimum. The positive weighted sum divided by its matching sum is <= 1.
            return UNIT.blend(a, point(1 - n.strength()));
        }
        if (noise instanceof WorleyEdge n) return worley(n, box, seed, local);
        if (noise instanceof Simplex n &&
                octaves(box, n.frequency(), n.octaves(), n.lacunarity(), n.gain(), n.min(), n.max())) {
            // The bounded coordinates keep the skew, lattice indices and all compact-support
            // products finite. The final NoiseUtil.map clamps the normalized sum.
            return local ? NoiseRange.bound(n, box, seed) : UNIT;
        }
        if (noise instanceof Perlin n && n.interpolation() == Interpolation.CURVE3 &&
                octaves(box, n.frequency(), n.octaves(), n.lacunarity(), n.gain(), n.min(), n.max())) {
            return local ? NoiseRange.bound(n, box, seed) : UNIT;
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

    private static boolean unit(NoiseRange a) {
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
        box = box.scale(frequency);
        for (int i = 0; i < count; i++) {
            // In this range floor gives a cell-local displacement in [0,1]. The fixed dot products or
            // cubic polynomials and up to sixteen amplitudes of magnitude <= 16^16 stay finite.
            if (!box.within(1 << 22)) return false;
            box = box.scale(lacunarity);
        }
        return true;
    }

    private static NoiseRange terrace(AdvancedTerrace n, Box box, int seed, boolean local) {
        var value = of(n.source(), box, seed, local);
        if (!value.finite() || value.hi() <= n.blendMin()) return value;
        var slope = of(n.slope(), box, seed, local);
        var modulation = of(n.modulation(), box, seed, local);
        var mask = of(n.mask(), box, seed, local);
        if (!unit(slope) || !unit(mask) || !modulation.finite() || !validSpan(n.blendMin(), n.blendMax())
                || n.steps() <= 0 || n.steps() > 1024 || n.octaves() < 0 || n.octaves() > 16) return UNKNOWN;
        var result = value;
        for (int i = 1; i <= n.octaves(); i++) {
            int steps = n.steps() * i;
            var scaled = result.times(steps);
            var stepped = new NoiseRange(NoiseUtil.round(scaled.lo()), NoiseUtil.round(scaled.hi())).divide(steps);
            result = stepped.blend(value, slope);
        }
        float divisor = n.source().maxValue() + n.modulation().maxValue();
        return divisor > 0 && Float.isFinite(divisor) ? value.blend(result.plus(modulation).divide(divisor), UNIT) : UNKNOWN;
    }

    private static NoiseRange worley(WorleyEdge n, Box box, int seed, boolean local) {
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
        return new NoiseRange(NoiseUtil.map(edge.apply(firstLow, secondLow), edge.min(), edge.max(), edge.range()),
            NoiseUtil.map(edge.apply(firstHigh, secondHigh), edge.min(), edge.max(), edge.range()));
    }
}
