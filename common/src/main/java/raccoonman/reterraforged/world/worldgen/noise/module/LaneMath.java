package raccoonman.reterraforged.world.worldgen.noise.module;

import raccoonman.reterraforged.world.worldgen.noise.NoiseUtil;
import raccoonman.reterraforged.world.worldgen.noise.function.Interpolation;

/**
 * Arithmetic over lanes 0 to n - 1. Every lane gets the same float operations in the same order as in the point samplers.
 * The compiler evaluates several lanes of a loop at once only while the loop stays small. A sampler is therefore split over
 * loops that hand an intermediate value on in an array, which rounds like the float it replaces.
 */
public final class LaneMath {
    /** From this many lanes on the split loops are faster than one loop over everything. */
    private static final int SPLIT = 40;

    private LaneMath() {}

    /** The lowest value, or NaN when a lane is NaN. */
    public static float low(float[] v, int n) {
        float low = v[0];
        for (int i = 1; i < n; i++) low = Math.min(low, v[i]);
        return low;
    }

    /** The highest value, or NaN when a lane is NaN. */
    public static float high(float[] v, int n) {
        float high = v[0];
        for (int i = 1; i < n; i++) high = Math.max(high, v[i]);
        return high;
    }

    /** The largest absolute coordinate, or NaN when a lane is NaN. */
    public static float reach(float[] x, float[] z, int n) {
        float reach = 0.0F;
        for (int i = 0; i < n; i++) reach = Math.max(reach, Math.max(Math.abs(x[i]), Math.abs(z[i])));
        return reach;
    }

    public static void scale(float[] v, int n, float factor, float[] out) {
        for (int i = 0; i < n; i++) out[i] = v[i] * factor;
    }

    static void minus(float[] v, int n, float offset, float[] out) {
        minus(v, 0, n, offset, out);
    }

    static void minus(float[] v, int from, int to, float offset, float[] out) {
        for (int i = from; i < to; i++) out[i] = v[i] - offset;
    }

    private static void add(float[] v, int n, float first, float second, float[] out) {
        for (int i = 0; i < n; i++) out[i] = v[i] + first + second;
    }

    static void times(float[] v, float[] factor, int n) {
        for (int i = 0; i < n; i++) v[i] *= factor[i];
    }

    static void plus(float[] v, float[] other, int n) {
        for (int i = 0; i < n; i++) v[i] += other[i];
    }

    static void plus(float[] v, int n, float offset) {
        for (int i = 0; i < n; i++) v[i] += offset;
    }

    /** origin + offset * reach, written over the offset. */
    static void move(float[] origin, float[] offset, int n, float reach) {
        for (int i = 0; i < n; i++) offset[i] = origin[i] + offset[i] * reach;
    }

    static void move(float[] origin, float[] offset, int n) {
        for (int i = 0; i < n; i++) offset[i] = origin[i] + offset[i];
    }

    static void map(float[] v, int n, float min, float span, float offset, float scale) {
        for (int i = 0; i < n; i++) v[i] = offset + (v[i] - min) / span * scale;
    }

    static void alpha(float[] v, int n, float alpha) {
        for (int i = 0; i < n; i++) v[i] = v[i] * alpha + (1.0F - alpha);
    }

    /** v != 0 ? v * factor : 0 for factor > 0. Adding +0 turns -0 into +0 and keeps every other value. */
    static void timesPositive(float[] v, int n, float factor) {
        for (int i = 0; i < n; i++) v[i] = (v[i] + 0.0F) * factor;
    }

    /** NoiseUtil.floor(v) - first for values from low to high. */
    static void cells(float[] v, int n, float low, float high, int first, int[] out) {
        if (low >= 0.0F) {
            for (int i = 0; i < n; i++) out[i] = (int) v[i] - first;
        } else if (high < 0.0F) {
            for (int i = 0; i < n; i++) out[i] = (int) v[i] - 1 - first;
        } else {
            for (int i = 0; i < n; i++) out[i] = NoiseUtil.floor(v[i]) - first;
        }
    }

    /** The position inside the cell first + cell[i]. */
    static void fractions(float[] v, int n, int[] cell, int first, float[] out) {
        for (int i = 0; i < n; i++) out[i] = v[i] - (cell[i] + first);
    }

    static void index(int[] x, int[] z, int n, int width, int[] out) {
        for (int i = 0; i < n; i++) out[i] = z[i] * width + x[i];
    }

    static void weights(float[] t, int n, Interpolation curve, float[] out) {
        switch (curve) {
            case CURVE3 -> {
                for (int i = 0; i < n; i++) out[i] = NoiseUtil.interpHermite(t[i]);
            }
            case CURVE4 -> {
                for (int i = 0; i < n; i++) out[i] = NoiseUtil.interpQuintic(t[i]);
            }
            case LINEAR -> System.arraycopy(t, 0, out, 0, n);
        }
    }

    /** NoiseUtil.map(v, min, max, range) for range > 0 and sums that began at +0, which never are -0. */
    static void normalize(float[] v, int n, float min, float max, float range) {
        for (int i = 0; i < n; i++) v[i] = Math.min(1.0F, (Math.max(min, Math.min(v[i], max)) - min) / range);
    }

    static void addScaled(float[] v, int n, float factor, float[] out) {
        for (int i = 0; i < n; i++) out[i] += v[i] * factor;
    }

    /**
     * Gradient noise of lanes in one cell, whose corners have the gradients a (0, 0), b (1, 0), c (0, 1) and d (1, 1).
     * The scratch array low may not be one of the others.
     */
    static void gradients(float[] x, float[] z, float[] tx, float[] tz, int n, float ax, float az, float bx, float bz,
                          float cx, float cz, float dx, float dz, float[] low, float[] out) {
        if (n < SPLIT) {
            bothRows(x, z, tx, tz, n, ax, az, bx, bz, cx, cz, dx, dz, out);
        } else {
            firstRow(x, z, tx, n, ax, az, bx, bz, low);
            secondRow(low, x, z, tx, tz, n, cx, cz, dx, dz, out);
        }
    }

    private static void bothRows(float[] x, float[] z, float[] tx, float[] tz, int n, float ax, float az, float bx, float bz,
                                 float cx, float cz, float dx, float dz, float[] out) {
        for (int i = 0; i < n; i++) {
            float x0 = x[i], z0 = z[i], x1 = x0 - 1.0F, z1 = z0 - 1.0F, t = tx[i];
            float low = NoiseUtil.lerp(x0 * ax + z0 * az, x1 * bx + z0 * bz, t);
            float high = NoiseUtil.lerp(x0 * cx + z1 * cz, x1 * dx + z1 * dz, t);
            out[i] = NoiseUtil.lerp(low, high, tz[i]);
        }
    }

    private static void firstRow(float[] x, float[] z, float[] tx, int n, float ax, float az, float bx, float bz, float[] out) {
        for (int i = 0; i < n; i++) {
            float x0 = x[i], z0 = z[i];
            out[i] = NoiseUtil.lerp(x0 * ax + z0 * az, (x0 - 1.0F) * bx + z0 * bz, tx[i]);
        }
    }

    private static void secondRow(float[] low, float[] x, float[] z, float[] tx, float[] tz, int n, float cx, float cz, float dx,
                                  float dz, float[] out) {
        for (int i = 0; i < n; i++) {
            float x0 = x[i], z1 = z[i] - 1.0F;
            float high = NoiseUtil.lerp(x0 * cx + z1 * cz, (x0 - 1.0F) * dx + z1 * dz, tx[i]);
            out[i] = NoiseUtil.lerp(low[i], high, tz[i]);
        }
    }

    /** Gradient noise of lanes in several cells. The first corner of a lane is at cell[i] in the table, a row has width corners. */
    static void gradients(float[] x, float[] z, float[] tx, float[] tz, int[] cell, int n, float[] gx, float[] gz, int width,
                          float[] out) {
        for (int i = 0; i < n; i++) {
            float x0 = x[i], z0 = z[i], x1 = x0 - 1.0F, z1 = z0 - 1.0F, t = tx[i];
            int a = cell[i], c = a + width;
            float low = NoiseUtil.lerp(x0 * gx[a] + z0 * gz[a], x1 * gx[a + 1] + z0 * gz[a + 1], t);
            float high = NoiseUtil.lerp(x0 * gx[c] + z1 * gz[c], x1 * gx[c + 1] + z1 * gz[c + 1], t);
            out[i] = NoiseUtil.lerp(low, high, tz[i]);
        }
    }

    /** One ridged octave. The next weight is NoiseUtil.clamp(signal * amp, 0, 1) for amp > 0, as a signal never is -0. */
    static void addRidge(float[] noise, float[] weight, int n, float amp, float factor, float[] out) {
        for (int i = 0; i < n; i++) {
            float signal = 1.0F - Math.abs(noise[i]);
            signal *= signal;
            signal *= weight[i];
            weight[i] = Math.max(0.0F, Math.min(signal * amp, 1.0F));
            out[i] += signal * factor;
        }
    }

    /** Updates the lowest and second lowest squared distance with one site. */
    static void nearest(float[] x, float[] z, int from, int to, float siteX, float siteZ, float[] first, float[] second) {
        for (int i = from; i < to; i++) {
            float dx = siteX - x[i], dz = siteZ - z[i], distance = dx * dx + dz * dz, best = first[i];
            second[i] = Math.min(second[i], Math.max(best, distance));
            first[i] = Math.min(best, distance);
        }
    }

    /** The same for DistanceFunction.NATURAL, whose squares do not see the sign. */
    public static void nearestNatural(float[] x, float[] z, int from, int to, float siteX, float siteZ, float[] first,
                                      float[] second) {
        for (int i = from; i < to; i++) {
            float dx = Math.abs(siteX - x[i]), dz = Math.abs(siteZ - z[i]), distance = dx + dz + (dx * dx + dz * dz);
            float best = first[i];
            second[i] = Math.min(second[i], Math.max(best, distance));
            first[i] = Math.min(best, distance);
        }
    }

    static void skew(float[] x, float[] z, int n, float factor, float[] outX, float[] outZ) {
        for (int i = 0; i < n; i++) {
            float t = (x[i] + z[i]) * factor;
            outX[i] = x[i] + t;
            outZ[i] = z[i] + t;
        }
    }

    static void unskew(float[] x, float[] z, int[] column, int[] row, int n, int west, int north, float factor, float[] outX,
                       float[] outZ) {
        for (int i = 0; i < n; i++) {
            int a = column[i] + west, b = row[i] + north;
            float t = (a + b) * factor;
            outX[i] = x[i] - (a - t);
            outZ[i] = z[i] - (b - t);
        }
    }

    /** 1 where x > z, else 0. The two factors lift even the smallest positive float above 1. */
    static void eastOfDiagonal(float[] x, float[] z, int n, float[] out) {
        for (int i = 0; i < n; i++) out[i] = Math.min(1.0F, Math.max(0.0F, (x[i] - z[i]) * 1.0E38F * 1.0E38F));
    }

    // Outside its radius a corner adds a zero. Its sign cannot reach a sum that began at +0.
    private static float simplexCorner(float x, float z, float gx, float gz) {
        float t = Math.max(0.0F, 0.5F - x * x - z * z);
        t *= t;
        return t * t * (x * gx + z * gz);
    }

    /**
     * Simplex noise of lanes in one cell with the gradients a (0, 0), b (1, 0), c (0, 1) and d (1, 1). The other arrays are
     * scratch. The middle corner is b east of the diagonal and c elsewhere, so the other of them is added as a zero.
     */
    static void simplex(float[] x, float[] z, int n, float ax, float az, float bx, float bz, float cx, float cz, float dx, float dz,
                        float factor, float[] px, float[] pz, float[] inside, float[] east, float[] west, float[] out) {
        if (n < SPLIT) {
            for (int i = 0; i < n; i++) {
                float x0 = x[i], z0 = z[i];
                float middle = x0 > z0 ? simplexCorner(x0 - 1.0F + 0.21132487F, z0 + 0.21132487F, bx, bz)
                    : simplexCorner(x0 + 0.21132487F, z0 - 1.0F + 0.21132487F, cx, cz);
                out[i] = factor * (simplexCorner(x0, z0, ax, az) + middle
                    + simplexCorner(x0 - 1.0F + 0.42264974F, z0 - 1.0F + 0.42264974F, dx, dz));
            }
            return;
        }
        eastOfDiagonal(x, z, n, east);
        for (int i = 0; i < n; i++) west[i] = 1.0F - east[i];
        inside(x, z, n, inside);
        corner(inside, x, z, n, ax, az, out);
        add(x, n, -1.0F, 0.21132487F, px);
        for (int i = 0; i < n; i++) pz[i] = z[i] + 0.21132487F;
        inside(px, pz, n, inside);
        addCorner(inside, px, pz, east, n, bx, bz, out);
        for (int i = 0; i < n; i++) px[i] = x[i] + 0.21132487F;
        add(z, n, -1.0F, 0.21132487F, pz);
        inside(px, pz, n, inside);
        addCorner(inside, px, pz, west, n, cx, cz, out);
        add(x, n, -1.0F, 0.42264974F, px);
        add(z, n, -1.0F, 0.42264974F, pz);
        inside(px, pz, n, inside);
        corner(inside, px, pz, n, dx, dz, inside);
        for (int i = 0; i < n; i++) out[i] = factor * (out[i] + inside[i]);
    }

    private static void inside(float[] x, float[] z, int n, float[] out) {
        for (int i = 0; i < n; i++) out[i] = 0.5F - x[i] * x[i] - z[i] * z[i];
    }

    private static void corner(float[] inside, float[] x, float[] z, int n, float gx, float gz, float[] out) {
        for (int i = 0; i < n; i++) {
            float t = Math.max(0.0F, inside[i]);
            t *= t;
            out[i] = t * t * (x[i] * gx + z[i] * gz);
        }
    }

    private static void addCorner(float[] inside, float[] x, float[] z, float[] share, int n, float gx, float gz, float[] sum) {
        for (int i = 0; i < n; i++) {
            float t = Math.max(0.0F, inside[i]);
            t *= t;
            sum[i] += share[i] * (t * t * (x[i] * gx + z[i] * gz));
        }
    }

    static void simplex(float[] x, float[] z, int[] cell, int n, float[] gx, float[] gz, int width, float factor, float[] out) {
        for (int i = 0; i < n; i++) {
            float x0 = x[i], z0 = z[i];
            int a = cell[i], d = a + width + 1, east = x0 > z0 ? 1 : 0, middle = east == 1 ? a + 1 : a + width;
            out[i] = factor * (simplexCorner(x0, z0, gx[a], gz[a])
                + simplexCorner(x0 - east + 0.21132487F, z0 - (1 - east) + 0.21132487F, gx[middle], gz[middle])
                + simplexCorner(x0 - 1.0F + 0.42264974F, z0 - 1.0F + 0.42264974F, gx[d], gz[d]));
        }
    }

    /** NoiseUtil.cubicLerp of four fixed values, starting at v[at], along x in the cell. */
    static void cubicRow(float[] x, int from, int to, int cell, float[] v, int at, float[] out) {
        float a = v[at], b = v[at + 1], c = v[at + 2], p = v[at + 3] - c - (a - b), q = a - b - p, r = c - a;
        for (int i = from; i < to; i++) {
            float t = x[i] - cell;
            out[i] = t * t * t * p + t * t * q + t * r + b;
        }
    }

    static void cubicColumn(float[] z, int from, int to, int cell, float[] a, float[] b, float[] c, float[] d, float[] out) {
        for (int i = from; i < to; i++) out[i] = NoiseUtil.cubicLerp(a[i], b[i], c[i], d[i], z[i] - cell) * 0.44444445F;
    }

    static void divide(float[] v, int n, float divisor, float[] out) {
        for (int i = 0; i < n; i++) out[i] = v[i] / divisor;
    }

    /** Updates the lowest squared distance with the segment from a to b, whose ends differ. px, pz and along are scratch. */
    static void segment(float[] x, float[] z, int from, int to, float ax, float az, float bx, float bz, float[] px, float[] pz,
                        float[] along, float[] best) {
        float sx = bx - ax, sz = bz - az, length = sx * sx + sz * sz;
        minus(x, from, to, ax, px);
        minus(z, from, to, az, pz);
        along(px, pz, from, to, sx, sz, length, along);
        offSegment(px, pz, along, from, to, sx, sz, best);
    }

    private static void along(float[] px, float[] pz, int from, int to, float sx, float sz, float length, float[] out) {
        for (int i = from; i < to; i++) out[i] = Math.max(0.0F, Math.min((px[i] * sx + pz[i] * sz) / length, 1.0F));
    }

    private static void offSegment(float[] px, float[] pz, float[] along, int from, int to, float sx, float sz, float[] best) {
        for (int i = from; i < to; i++) {
            float dx = sx * along[i] - px[i], dz = sz * along[i] - pz[i];
            best[i] = Math.min(best[i], dx * dx + dz * dz);
        }
    }

    /** Updates the lowest squared distance with a point. */
    static void point(float[] x, float[] z, int from, int to, float ax, float az, float[] best) {
        for (int i = from; i < to; i++) {
            float px = x[i] - ax, pz = z[i] - az;
            best[i] = Math.min(best[i], px * px + pz * pz);
        }
    }

    /** Updates the lowest squared distance with the line through (ax, az) along (dx, dz), whose squared length is given. */
    public static void nearestLine(float[] x, float[] z, int from, int to, float ax, float az, float dx, float dz, float length,
                                   float[] along, float[] best) {
        for (int i = from; i < to; i++) along[i] = ((x[i] - ax) * dx + (z[i] - az) * dz) / length;
        offLine(x, z, along, from, to, ax, az, dx, dz, best);
    }

    private static void offLine(float[] x, float[] z, float[] along, int from, int to, float ax, float az, float dx, float dz,
                                float[] best) {
        for (int i = from; i < to; i++) {
            float px = x[i] - (ax + dx * along[i]), pz = z[i] - (az + dz * along[i]);
            best[i] = Math.min(best[i], px * px + pz * pz);
        }
    }

    /** NoiseUtil.map of the root of squared * factor for min > 0 and range > 0. */
    public static void shares(float[] squared, int from, int to, float factor, float min, float max, float range, float[] out) {
        for (int i = from; i < to; i++) {
            float root = (float) Math.sqrt(squared[i] * factor);
            out[i] = Math.min(1.0F, (Math.max(min, Math.min(root, max)) - min) / range);
        }
    }

    /** The share of size that the root of a squared distance covers, at most 1. */
    static void shares(float[] squared, int n, float size) {
        for (int i = 0; i < n; i++) squared[i] = Math.min((float) Math.sqrt(squared[i]) / size, 1.0F);
    }
}
