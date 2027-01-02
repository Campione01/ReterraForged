package raccoonman.reterraforged.world.worldgen.noise.module;

import net.minecraft.core.Holder;
import raccoonman.reterraforged.world.worldgen.noise.NoiseUtil;
import raccoonman.reterraforged.world.worldgen.noise.domain.Domains;
import raccoonman.reterraforged.world.worldgen.noise.function.DistanceFunction;
import raccoonman.reterraforged.world.worldgen.noise.function.EdgeFunction;
import raccoonman.reterraforged.world.worldgen.noise.function.Interpolation;

import static raccoonman.reterraforged.world.worldgen.noise.module.NoiseRange.UNIT;
import static raccoonman.reterraforged.world.worldgen.noise.module.NoiseRange.UNKNOWN;
import static raccoonman.reterraforged.world.worldgen.noise.module.NoiseRange.blend;
import static raccoonman.reterraforged.world.worldgen.noise.module.NoiseRange.clamp;
import static raccoonman.reterraforged.world.worldgen.noise.module.NoiseRange.divide;
import static raccoonman.reterraforged.world.worldgen.noise.module.NoiseRange.finite;
import static raccoonman.reterraforged.world.worldgen.noise.module.NoiseRange.hi;
import static raccoonman.reterraforged.world.worldgen.noise.module.NoiseRange.hull;
import static raccoonman.reterraforged.world.worldgen.noise.module.NoiseRange.lo;
import static raccoonman.reterraforged.world.worldgen.noise.module.NoiseRange.minus;
import static raccoonman.reterraforged.world.worldgen.noise.module.NoiseRange.plus;
import static raccoonman.reterraforged.world.worldgen.noise.module.NoiseRange.point;
import static raccoonman.reterraforged.world.worldgen.noise.module.NoiseRange.product;
import static raccoonman.reterraforged.world.worldgen.noise.module.NoiseRange.scale;
import static raccoonman.reterraforged.world.worldgen.noise.module.NoiseRange.square;
import static raccoonman.reterraforged.world.worldgen.noise.module.NoiseRange.within;

/** Interval evaluation of the native land recipes. An unsupported operation has no finite certificate. */
public final class TerrainNoiseBounds {
    private TerrainNoiseBounds() {}

    /** The registry supplies the ground. Its advertised min/max are not a bound on arbitrary datapack code. */
    public static float constantGround(Noise noise) {
        if (noise instanceof Noises.HolderHolder reference && reference.holder().getClass() == Holder.Reference.class
                && reference.holder().isBound()) noise = reference.holder().value();
        return noise instanceof Constant constant ? constant.value() : Float.NaN;
    }

    /** The values of a noise over a box, as a {@link NoiseRange} like the two axes of the box. */
    public static long of(Noise noise, long boxX, long boxZ, int seed, boolean local) {
        if (!finite(boxX) || !finite(boxZ)) return UNKNOWN;
        if (noise instanceof Constant c) return point(c.value());
        if (noise instanceof ShiftSeed n) return of(n.input(), boxX, boxZ, seed + n.shift(), local);
        if (noise instanceof Cache2d n) {
            long value = of(n.noise(), boxX, boxZ, seed, local);
            // The initial key encodes (-0f, +0f).
            return lo(boxX) <= 0 && hi(boxX) >= 0 && lo(boxZ) <= 0 && hi(boxZ) >= 0 ? hull(value, point(0)) : value;
        }
        if (noise instanceof ErosionInputCache n) return of(n.source(), boxX, boxZ, seed, local);
        if (noise instanceof Warp n) return Domains.terrainBounds(n.input(), n.domain(), boxX, boxZ, seed, local);
        if (noise instanceof Add n) return plus(of(n.input1(), boxX, boxZ, seed, local), of(n.input2(), boxX, boxZ, seed, local));
        if (noise instanceof Multiply n) return product(of(n.input1(), boxX, boxZ, seed, local), of(n.input2(), boxX, boxZ, seed, local));
        if (noise instanceof Max n) {
            long a = of(n.input1(), boxX, boxZ, seed, local);
            long b = of(n.input2(), boxX, boxZ, seed, local);
            return finite(a) && finite(b) ? NoiseRange.of(Math.max(lo(a), lo(b)), Math.max(hi(a), hi(b))) : UNKNOWN;
        }
        if (noise instanceof Clamp n && n.min() instanceof Constant low && n.max() instanceof Constant high) {
            long a = of(n.input(), boxX, boxZ, seed, local);
            return finite(a) && low.value() <= high.value() ? clamp(a, low.value(), high.value()) : UNKNOWN;
        }
        if (noise instanceof Map n && n.from() instanceof Constant low && n.to() instanceof Constant high) {
            long a = of(n.alpha(), boxX, boxZ, seed, local);
            if (!finite(a)) return UNKNOWN;
            float min = n.alpha().minValue(), span = n.alpha().maxValue() - min;
            return span > 0 && Float.isFinite(span)
                ? plus(point(low.value()), scale(divide(minus(a, point(min)), span), high.value() - low.value())) : UNKNOWN;
        }
        if (noise instanceof Alpha n && n.alpha() instanceof Constant alpha) {
            return plus(scale(of(n.input(), boxX, boxZ, seed, local), alpha.value()), point(1 - alpha.value()));
        }
        if (noise instanceof Invert n) {
            long a = of(n.input(), boxX, boxZ, seed, local);
            if (!finite(a)) return UNKNOWN;
            float min = n.input().minValue(), max = n.input().maxValue();
            return min <= max ? minus(point(max), clamp(a, min, max)) : UNKNOWN;
        }
        if (noise instanceof Curve n && n.curveFunction() == Interpolation.CURVE3) {
            long t = of(n.input(), boxX, boxZ, seed, local);
            return product(square(t), minus(point(3), scale(t, 2)));
        }
        if (noise instanceof Blend n && n.interpolation() == Interpolation.LINEAR) {
            long t = of(n.alpha(), boxX, boxZ, seed, local);
            if (!finite(t)) return UNKNOWN;
            float min = n.alpha().minValue(), max = n.alpha().maxValue();
            float mid = min + (max - min) * n.mid();
            float low = Math.max(min, mid - n.range() / 2), high = Math.min(max, mid + n.range() / 2);
            if (hi(t) < low) return of(n.lower(), boxX, boxZ, seed, local);
            if (lo(t) > high) return of(n.upper(), boxX, boxZ, seed, local);
            if (!(high > low) || !Float.isFinite(high - low)) return UNKNOWN;
            return blend(of(n.lower(), boxX, boxZ, seed, local), of(n.upper(), boxX, boxZ, seed, local), UNIT);
        }
        if (noise instanceof Power n && n.power() > 0 && Float.isFinite(n.power())) {
            long a = of(n.input(), boxX, boxZ, seed, local);
            return finite(a) && lo(a) >= 0
                ? NoiseRange.of(NoiseUtil.pow(lo(a), n.power()), NoiseUtil.pow(hi(a), n.power())) : UNKNOWN;
        }
        if (noise instanceof PowerCurve n && n.power() > 0 && Float.isFinite(n.power())) {
            long a = of(n.input(), boxX, boxZ, seed, local);
            // The power takes an absolute difference before mapping. Even overflow clamps to an endpoint.
            return finite(a) && Float.isFinite(n.mid()) && validSpan(n.min(), n.max()) ? UNIT : UNKNOWN;
        }
        if (noise instanceof Boost n) {
            long a = of(n.input(), boxX, boxZ, seed, local);
            // v^(1-v) lies in [0,1] for every finite v >= 0, including v = 0 and v = 1.
            return finite(a) && lo(a) >= 0 ? UNIT : UNKNOWN;
        }
        if (noise instanceof AdvancedTerrace n) return terrace(n, boxX, boxZ, seed, local);
        if (noise instanceof Terrace n && finite(of(n.input(), boxX, boxZ, seed, local))
                && unit(of(n.ramp(), boxX, boxZ, seed, local)) && unit(of(n.cliff(), boxX, boxZ, seed, local))
                && unit(of(n.rampHeight(), boxX, boxZ, seed, local))) return n.heightBounds();
        if (noise instanceof Steps n && n.steps() instanceof Constant steps && steps.value() > 0 &&
                n.slopeMin() instanceof Constant min && n.slopeMax() instanceof Constant max &&
                validSpan(min.value(), max.value()) &&
                (n.slopeCurve() == Interpolation.LINEAR || n.slopeCurve() == Interpolation.CURVE3)) {
            long reversed = minus(point(1), of(n.input(), boxX, boxZ, seed, local));
            if (!finite(reversed)) return UNKNOWN;
            long scaled = scale(reversed, steps.value());
            long stepped = divide(NoiseRange.of((int) lo(scaled), (int) hi(scaled)), steps.value());
            // The slope argument is clamped to [0,1]. Hermite is t*t*(3-2*t).
            long alpha = n.slopeCurve() == Interpolation.LINEAR ? UNIT : NoiseRange.of(0, 3);
            return minus(point(1), plus(stepped, product(minus(reversed, stepped), alpha)));
        }
        if (noise instanceof Erosion n && boundedErosion(n)) {
            long a = of(n.input(), boxX, boxZ, seed, local);
            return blend(UNIT, a, point(1 - n.strength()));
        }
        if (noise instanceof WorleyEdge n) return worley(n, boxX, boxZ, seed, local);
        if (noise instanceof Simplex n &&
                octaves(boxX, boxZ, n.frequency(), n.octaves(), n.lacunarity(), n.gain(), n.min(), n.max())) {
            // The bounded coordinates keep the skew, lattice indices and all compact-support
            // products finite. The final NoiseUtil.map clamps the normalized sum.
            return local ? NoiseRange.bound(n, boxX, boxZ, seed) : UNIT;
        }
        if (noise instanceof Perlin n && n.interpolation() == Interpolation.CURVE3 &&
                octaves(boxX, boxZ, n.frequency(), n.octaves(), n.lacunarity(), n.gain(), n.min(), n.max())) {
            return local ? NoiseRange.bound(n, boxX, boxZ, seed) : UNIT;
        }
        if (noise instanceof PerlinRidge n && n.interpolation() == Interpolation.CURVE3 &&
                octaves(boxX, boxZ, n.frequency(), n.octaves(), n.lacunarity(), n.gain(), n.min(), n.max()) &&
                spectral(n.spectralWeights(), n.octaves())) return UNIT;
        if (noise instanceof Billow n && n.interpolation() == Interpolation.CURVE3 &&
                octaves(boxX, boxZ, n.frequency(), n.octaves(), n.lacunarity(), n.gain(), n.min(), n.max()) &&
                spectral(n.spectralWeights(), n.octaves())) return UNIT;
        if (noise instanceof Cubic n &&
                octaves(boxX, boxZ, n.frequency(), n.octaves(), n.lacunarity(), n.gain(), n.minValue(), n.maxValue())) return UNIT;
        return UNKNOWN;
    }

    // Each pass clamps sqrt(minimum squared distance) / grid into [0,1]. NaNs never replace
    // the finite minimum. With nonnegative gains <= 1 the rounded sum cannot exceed the sum
    // of the same gains, which starts with 1. Check the actual rounded grid at every pass.
    static boolean boundedErosion(Erosion n) {
        if (n.blendMode() != Erosion.BlendMode.CONSTANT || n.octaves() < 1
                || !(n.amplitude() >= 0 && n.amplitude() <= 1)) return false;
        float grid = n.gridSize();
        if (!(grid > 0) || !Float.isFinite(grid)) return false;
        for (int i = 1; i < n.octaves(); i++) {
            float next = grid * n.distanceFallOff();
            if (next == grid) break;
            if (!(next > 0) || !Float.isFinite(next)) return false;
            grid = next;
        }
        return true;
    }

    private static boolean unit(long a) {
        return finite(a) && lo(a) >= 0 && hi(a) <= 1;
    }

    private static boolean validSpan(float min, float max) {
        return max > min && Float.isFinite(max - min);
    }

    private static boolean spectral(float[] weights, int count) {
        if (weights == null || weights.length < count) return false;
        for (int i = 0; i < count; i++) if (!(Math.abs(weights[i]) <= 16)) return false;
        return true;
    }

    private static boolean octaves(long boxX, long boxZ, float frequency, int count, float lacunarity, float gain, float min, float max) {
        if (!validSpan(min, max) || count < 1 || count > 16 || !(Math.abs(gain) <= 16)) return false;
        // In this range floor gives a cell-local displacement in [0,1]. The fixed dot products or
        // cubic polynomials and up to sixteen amplitudes of magnitude <= 16^16 stay finite.
        return RangeOctaves.reach(boxX, boxZ, frequency, count, lacunarity, 1 << 22);
    }

    private static long terrace(AdvancedTerrace n, long boxX, long boxZ, int seed, boolean local) {
        long value = of(n.source(), boxX, boxZ, seed, local);
        if (!finite(value) || hi(value) <= n.blendMin()) return value;
        long slope = of(n.slope(), boxX, boxZ, seed, local);
        long modulation = of(n.modulation(), boxX, boxZ, seed, local);
        long mask = of(n.mask(), boxX, boxZ, seed, local);
        if (!unit(slope) || !unit(mask) || !finite(modulation) || !validSpan(n.blendMin(), n.blendMax())
                || n.steps() <= 0 || n.steps() > 1024 || n.octaves() < 0 || n.octaves() > 16) return UNKNOWN;
        long result = value;
        for (int i = 1; i <= n.octaves(); i++) {
            int steps = n.steps() * i;
            long scaled = scale(result, steps);
            long stepped = divide(NoiseRange.of(NoiseUtil.round(lo(scaled)), NoiseUtil.round(hi(scaled))), steps);
            result = blend(stepped, value, slope);
        }
        float divisor = n.source().maxValue() + n.modulation().maxValue();
        return divisor > 0 && Float.isFinite(divisor) ? blend(value, divide(plus(result, modulation), divisor), UNIT) : UNKNOWN;
    }

    private static long worley(WorleyEdge n, long boxX, long boxZ, int seed, boolean local) {
        // WorleyEdge.sample explicitly replaces a non-finite edge value before the clamped map.
        if (!local || n.edgeFunction() != EdgeFunction.DISTANCE_2_ADD || n.distanceFunction() != DistanceFunction.EUCLIDEAN)
            return UNIT;
        long gridX = scale(boxX, n.frequency()), gridZ = scale(boxZ, n.frequency());
        if (!within(gridX, 1 << 20) || !within(gridZ, 1 << 20) || !Float.isFinite(n.distance())) return UNIT;
        int x0 = NoiseUtil.floor(lo(gridX)), x1 = NoiseUtil.floor(hi(gridX));
        int z0 = NoiseUtil.floor(lo(gridZ)), z1 = NoiseUtil.floor(hi(gridZ));
        if (x1 != x0 || z1 != z0) return UNIT;
        float firstLow = Float.MAX_VALUE, secondLow = Float.MAX_VALUE;
        float firstHigh = Float.MAX_VALUE, secondHigh = Float.MAX_VALUE;
        for (int z = z0 - 1; z <= z0 + 1; z++) {
            for (int x = x0 - 1; x <= x0 + 1; x++) {
                var v = NoiseUtil.cell(seed, x, z);
                long dx = minus(point(x + v.x() * n.distance()), gridX);
                long dz = minus(point(z + v.y() * n.distance()), gridZ);
                long distance = plus(square(dx), square(dz));
                if (!finite(distance)) return UNIT;
                secondLow = Math.min(secondLow, Math.max(firstLow, lo(distance)));
                firstLow = Math.min(firstLow, lo(distance));
                secondHigh = Math.min(secondHigh, Math.max(firstHigh, hi(distance)));
                firstHigh = Math.min(firstHigh, hi(distance));
            }
        }
        var edge = n.edgeFunction();
        return NoiseRange.of(NoiseUtil.map(edge.apply(firstLow, secondLow), edge.min(), edge.max(), edge.range()),
            NoiseUtil.map(edge.apply(firstHigh, secondHigh), edge.min(), edge.max(), edge.range()));
    }
}
