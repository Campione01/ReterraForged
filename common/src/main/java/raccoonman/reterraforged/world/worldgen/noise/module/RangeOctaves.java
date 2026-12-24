package raccoonman.reterraforged.world.worldgen.noise.module;

import raccoonman.reterraforged.world.worldgen.noise.NoiseUtil;

import static raccoonman.reterraforged.world.worldgen.noise.module.NoiseRange.hi;
import static raccoonman.reterraforged.world.worldgen.noise.module.NoiseRange.lo;
import static raccoonman.reterraforged.world.worldgen.noise.module.NoiseRange.of;
import static raccoonman.reterraforged.world.worldgen.noise.module.NoiseRange.scale;
import static raccoonman.reterraforged.world.worldgen.noise.module.NoiseRange.within;

/**
 * The gradient-noise octaves of {@link NoiseRange}. Every end is the value of the interval operations written out in
 * the comments, so the two forms can differ in nothing but the sign of a zero.
 */
final class RangeOctaves {
    private static final float SKEW = 0.36602542F, UNSKEW = 0.21132487F;
    // t*t*(3-2*t): 2*t is exact. The other three roundings, their propagation and the binary64
    // evaluation at an end contribute less than four ulps at 4 (all intermediates are at most 3).
    static final double HERMITE_ERROR = 4 * Math.ulp(4.0F);

    private RangeOctaves() {}

    /** Whether the coordinates of every octave stay within limit cells of the origin. */
    static boolean reach(long boxX, long boxZ, float frequency, int count, float lacunarity, float limit) {
        long x = scale(boxX, frequency), z = scale(boxZ, frequency);
        for (int i = 0; i < count; i++) {
            if (!within(x, limit) || !within(z, limit)) return false;
            x = scale(x, lacunarity);
            z = scale(z, lacunarity);
        }
        return true;
    }

    /** The arguments are those of a checked node. Forms as in {@link AffineOctaves}: 0 simplex, 1 Perlin, 2 Perlin2, 3 Simplex2. */
    static long sum(long boxX, long boxZ, int seed, float frequency, int count, float lacunarity, float gain,
                    float min, float max, int form) {
        long x = scale(boxX, frequency), z = scale(boxZ, frequency);
        boolean simplex = form == 0 || form == 3;
        float amp = simplex ? 1 : gain, low = 0, high = 0;
        for (int i = 0; i < count; i++) {
            if (!within(x, 1 << 20) || !within(z, 1 << 20)) return NoiseRange.UNKNOWN;
            long sample = scale(cell(lo(x), hi(x), lo(z), hi(z), seed + i, form, simplex), amp);
            low += lo(sample);
            high += hi(sample);
            amp *= gain;
            x = scale(x, lacunarity);
            z = scale(z, lacunarity);
        }
        return of(NoiseUtil.map(low, min, max, max - min), NoiseUtil.map(high, min, max, max - min));
    }

    // Within 2^20 cells the skewed ends stay finite and below 2^22.
    private static long cell(float xl, float xh, float zl, float zh, int seed, int form, boolean simplex) {
        float skewLow = simplex ? (xl + zl) * SKEW : 0, skewHigh = simplex ? (xh + zh) * SKEW : 0;
        int left = NoiseUtil.floor(xl + skewLow), right = NoiseUtil.floor(xh + skewHigh);
        int top = NoiseUtil.floor(zl + skewLow), bottom = NoiseUtil.floor(zh + skewHigh);
        // Corner dot products lie in [-2,2]. The two rounded convex blends fit [-4,4]. A simplex sample over a
        // larger box is still finite: its three compact-support gradient terms have finite inputs here.
        if (right - left > 1 || bottom - top > 1) return simplex ? of(-64, 64) : of(-4, 4);
        float low = Float.POSITIVE_INFINITY, high = Float.NEGATIVE_INFINITY;
        for (int j = top; j <= bottom; j++) {
            for (int i = left; i <= right; i++) {
                long part = simplex ? simplex(xl, xh, zl, zh, seed, i, j, form == 3 ? 99.83685F : 79.869484F)
                    : perlin(xl, xh, zl, zh, seed, i, j, form == 2);
                low = Math.min(low, lo(part));
                high = Math.max(high, hi(part));
            }
        }
        return of(low, high);
    }

    private static long perlin(float xl, float xh, float zl, float zh, int seed, int i, int j, boolean rotated) {
        float x0 = NoiseUtil.clamp(xl - i, 0, 1), x1 = NoiseUtil.clamp(xh - i, 0, 1);
        float z0 = NoiseUtil.clamp(zl - j, 0, 1), z1 = NoiseUtil.clamp(zh - j, 0, 1);
        long tx = hermite(x0, x1), tz = hermite(z0, z1);
        long a = lerp(gradient(seed, i, j, x0, x1, z0, z1, rotated),
            gradient(seed, i + 1, j, x0 - 1, x1 - 1, z0, z1, rotated), tx);
        long b = lerp(gradient(seed, i, j + 1, x0, x1, z0 - 1, z1 - 1, rotated),
            gradient(seed, i + 1, j + 1, x0 - 1, x1 - 1, z0 - 1, z1 - 1, rotated), tx);
        return lerp(a, b, tz);
    }

    // t² * (3 - 2t) on [0,1] intersected with the exact increasing cubic. Both factors are nonnegative.
    private static long hermite(float lo, float hi) {
        float low = (lo <= 0 ? 0 : lo * lo) * (3 - hi * 2), high = hi * hi * (3 - lo * 2);
        if (lo == hi) return of(low, high);
        double l = lo, h = hi;
        return of(Math.max(low, (float) (l * l * (3 - 2 * l) - HERMITE_ERROR)),
            Math.min(high, (float) (h * h * (3 - 2 * h) + HERMITE_ERROR)));
    }

    // x * g.x + z * g.y
    private static long gradient(int seed, int i, int j, float xl, float xh, float zl, float zh, boolean rotated) {
        var g = rotated ? NoiseUtil.coord2D_24(seed, i, j) : NoiseUtil.coord2D(seed, i, j);
        float gx = g.x(), gz = g.y();
        return of((gx >= 0 ? xl : xh) * gx + (gz >= 0 ? zl : zh) * gz, (gx >= 0 ? xh : xl) * gx + (gz >= 0 ? zh : zl) * gz);
    }

    // a + (b - a) * t, intersected with the correlated blend while t stays in [0,1].
    private static long lerp(long a, long b, long t) {
        float al = lo(a), ah = hi(a), bl = lo(b), bh = hi(b), tl = lo(t), th = hi(t);
        long scaled = weighted(bl - ah, bh - al, tl, th);
        float low = al + lo(scaled), high = ah + hi(scaled);
        if (th > 1 || !(al <= ah && bl <= bh)) return of(low, high);
        long blend = th == 0 ? a : blend(al, ah, bl, bh, tl, th);
        return of(Math.max(low, lo(blend)), Math.min(high, hi(blend)));
    }

    /**
     * a * t for ordered finite ends and 0 <= tl. The smallest and the largest of the four rounded products follow
     * from the signs, because rounding is monotone.
     */
    private static long weighted(float al, float ah, float tl, float th) {
        return of(al >= 0 ? al * tl : al * th, ah >= 0 ? ah * th : ah * tl);
    }

    /**
     * Ends of a + t * (b - a) for ordered finite a and b and 0 <= t <= 1, preserving the correlation between the two
     * occurrences of a. The exact convex blend is monotone in a and b and affine in t. Each of the three rounded
     * operations has absolute error at most one ulp at four times the largest input.
     */
    static long blend(float al, float ah, float bl, float bh, float tl, float th) {
        float magnitude = Math.max(Math.max(Math.abs(al), Math.abs(ah)), Math.max(Math.abs(bl), Math.abs(bh)));
        float error = 4 * Math.ulp(4 * magnitude);
        double low = al + (double) (al < bl ? tl : th) * ((double) bl - al);
        double high = ah + (double) (ah < bh ? th : tl) * ((double) bh - ah);
        float lower = (float) (low - error), upper = (float) (high + error);
        // For nonnegative inputs b-a >= -a after rounding, and multiplication by t preserves that inequality.
        return of(al >= 0 && bl >= 0 ? Math.max(0, lower) : lower, upper);
    }

    private static long simplex(float xl, float xh, float zl, float zh, int seed, int i, int j, float scale) {
        float shift = (i + j) * UNSKEW, twice = 0.42264974F, ox = i - shift, oz = j - shift;
        xl -= ox;
        xh -= ox;
        zl -= oz;
        zh -= oz;
        long first = corner(xl, xh, zl, zh, seed, i, j);
        float low = Float.POSITIVE_INFINITY, high = Float.NEGATIVE_INFINITY;
        if (xh > zl) {
            long middle = corner(xl - 1 + UNSKEW, xh - 1 + UNSKEW, zl + UNSKEW, zh + UNSKEW, seed, i + 1, j);
            low = lo(middle);
            high = hi(middle);
        }
        if (xl <= zh) {
            long middle = corner(xl + UNSKEW, xh + UNSKEW, zl - 1 + UNSKEW, zh - 1 + UNSKEW, seed, i, j + 1);
            low = Math.min(low, lo(middle));
            high = Math.max(high, hi(middle));
        }
        long last = corner(xl - 1 + twice, xh - 1 + twice, zl - 1 + twice, zh - 1 + twice, seed, i + 1, j + 1);
        return scale(lo(first) + low + lo(last), hi(first) + high + hi(last), scale);
    }

    // clamp(0.5 - x² - z², 0, 0.5)^4 * (g . (x, z))
    private static long corner(float xl, float xh, float zl, float zh, int seed, int i, int j) {
        float th = NoiseUtil.clamp(0.5F - NoiseRange.squareLow(xl, xh) - NoiseRange.squareLow(zl, zh), 0, 0.5F);
        if (th == 0) return 0;
        float tl = NoiseUtil.clamp(0.5F - NoiseRange.squareHigh(xl, xh) - NoiseRange.squareHigh(zl, zh), 0, 0.5F);
        long g = gradient(seed, i, j, xl, xh, zl, zh, true);
        tl *= tl;
        th *= th;
        return weighted(lo(g), hi(g), tl * tl, th * th);
    }
}
