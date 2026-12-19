package raccoonman.reterraforged.world.worldgen.noise.module;

import raccoonman.reterraforged.world.worldgen.noise.NoiseUtil;
import raccoonman.reterraforged.world.worldgen.noise.domain.AffineDomain;
import raccoonman.reterraforged.world.worldgen.noise.domain.Domain;
import raccoonman.reterraforged.world.worldgen.noise.function.Interpolation;

import static java.lang.Math.nextDown;
import static java.lang.Math.nextUp;

/**
 * Encloses the native value by c + u*X + v*Z with absolute residual at most r.
 * All forms in a tile share the same normalized block coordinates X,Z in [-1,1].
 * Residuals are independent, even at two uses of one operand.
 */
public record RAA2D(float c, float u, float v, float r) {
    public static final RAA2D UNKNOWN = new RAA2D(0, 0, 0, Float.POSITIVE_INFINITY);
    public static final RAA2D UNIT = new RAA2D(0.5F, 0, 0, 0.5F);
    private static final RAA2D ZERO = new RAA2D(0, 0, 0, 0);
    private static final RAA2D ONE = new RAA2D(1, 0, 0, 0);

    /** One owner per evaluation lane. Only the Bernstein tables and gradient cache mutate. */
    public static final class Work {
        // Includes 64 patches and their directory, two axes and their last immutable inputs,
        // four double arrays (20,20,28,28) and the three enclosing objects. Allows 32-byte
        // headers, 8-byte references and 16-byte alignment. Boxes and Spectrum are separate.
        public static final int RETAINED_BYTES = 12 * 1024;
        private final FastBernstein bernstein = new FastBernstein();

        public Work() {}
    }

    public record Box(RAA2D x, RAA2D z, Work work) {
        public Box scale(float k) {
            return new Box(x.times(k), z.times(k), work);
        }

        public boolean within(float k) {
            return work != null && x.mag() <= k && z.mag() <= k;
        }

        /** The last block on either axis is origin + side - 1, inclusive. */
        public static Box blocks(int x, int z, int side, Work work) {
            if (work == null || side <= 0 || (long) x + side - 1 > Integer.MAX_VALUE
                    || (long) z + side - 1 > Integer.MAX_VALUE) return new Box(UNKNOWN, UNKNOWN, work);
            double d = (side - 1) * 0.5;
            return new Box(axis(x, d, true), axis(z, d, false), work);
        }

        private static RAA2D axis(int origin, double d, boolean alongX) {
            // Integer block coordinates are exact in binary32 through 2^24. The midpoint
            // can already lose half a block beyond 2^23, so form it in binary64 first.
            double center = origin + d;
            float m = (float) center, slope = (float) d;
            double error = Math.abs(center - m) + Math.abs(d - slope);
            double end = origin + 2 * d;
            if (origin < -(1 << 24) || end > 1 << 24) {
                // The point path rounds every block independently on conversion to float.
                error += 0.5 * Math.ulp((float) Math.max(Math.abs((double) origin), Math.abs(end)));
            }
            return new RAA2D(m, alongX ? slope : 0, alongX ? 0 : slope, up(error));
        }
    }

    public static RAA2D point(float p) {
        if (p == 1) return ONE;
        if (Float.floatToRawIntBits(p) == 0) return ZERO;
        return new RAA2D(p, 0, 0, 0);
    }

    public static RAA2D bound(Noise noise, Box box, int seed) {
        return AffineNoise.of(noise, box, seed);
    }

    public static Box warp(Domain domain, Box box, int seed) {
        return AffineDomain.warp(domain, box, seed);
    }

    public boolean finite() {
        return r >= 0 && mag() <= Float.MAX_VALUE;
    }

    private double rad() {
        return (double) Math.abs(u) + Math.abs(v) + r;
    }

    private double mag() {
        return Math.abs(c) + rad();
    }

    private static float up(double x) {
        float a = (float) x;
        return a < x ? nextUp(a) : a;
    }

    private static float mid(float a, float b) {
        return (float) (((double) a + b) * 0.5);
    }

    private static float radius(float a, float b) {
        if (!(a <= b)) return Float.POSITIVE_INFINITY;
        float m = mid(a, b);
        float d = up(Math.max((double) m - a, (double) b - m));
        // A tiny endpoint may be lost even in binary64. Cover the far side of zero.
        return a < 0 && b > 0 && d <= Math.abs(m) ? nextUp(d) : d;
    }

    public RAA2D(float a, float b) {
        this(mid(a, b), 0, 0, radius(a, b));
    }

    public float lo() {
        if (u == 0 && v == 0) return -up((double) r - c);
        return nextDown((float) (c - rad() - 0x1p-48 * mag()));
    }

    public float hi() {
        if (u == 0 && v == 0) return up((double) c + r);
        return nextUp((float) (c + rad() + 0x1p-48 * mag()));
    }

    // The native float result rounds once per primitive (u32=2^-24), including underflow.
    // Allow 2u32 and one full subnormal, separately from binary64 coefficient rounding.
    private static double fp(double m) {
        return m * 0x1p-23 + Float.MIN_VALUE;
    }

    public static RAA2D fit(double c, double u, double v, double r) {
        float a = (float) c, b = (float) u, d = (float) v;
        double norm = Math.abs(c) + Math.abs(u) + Math.abs(v) + r;
        // 2^-42 > gamma(1000) for the short double expressions. The callers
        // separately charge terms lost by cancellation against their input norms.
        double error = r + Math.abs(c - a) + Math.abs(u - b) + Math.abs(v - d) + 0x1p-42 * norm;
        return new RAA2D(a, b, d, nextUp((float) error));
    }

    public RAA2D widen(double e) {
        return new RAA2D(c, u, v, nextUp((float) (r + e)));
    }

    public RAA2D neg() {
        return new RAA2D(-c, -u, -v, r);
    }

    public RAA2D plus(RAA2D b) {
        return add(b, 1);
    }

    public RAA2D minus(RAA2D b) {
        return add(b, -1);
    }

    private RAA2D add(RAA2D b, double sign) {
        if (u == 0 && v == 0 && r == 0 && b.u == 0 && b.v == 0 && b.r == 0)
            return point(sign == 1 ? c + b.c : c - b.c);
        double x = c + sign * b.c, y = u + sign * b.u, z = v + sign * b.v, d = (double) r + b.r;
        return fit(x, y, z, d + fp(Math.abs(x) + Math.abs(y) + Math.abs(z) + d) + 0x1p-45 * (mag() + b.mag()));
    }

    public RAA2D times(float k) {
        if (k == 1) return this;
        if (u == 0 && v == 0 && r == 0) return point(c * k);
        return scale(k);
    }

    public RAA2D divide(float k) {
        if (u == 0 && v == 0 && r == 0) return point(c / k);
        return scale(1.0 / k);
    }

    private RAA2D scale(double k) {
        double m = Math.abs(k);
        return fit(c * k, u * k, v * k, r * m + fp(mag() * m));
    }

    public RAA2D times(RAA2D b) {
        if (b.u == 0 && b.v == 0 && b.r == 0) return times(b.c);
        if (u == 0 && v == 0 && r == 0) return b.times(c);
        double d = Math.abs((double) c) * b.r + Math.abs((double) b.c) * r + rad() * b.rad();
        return fit((double) c * b.c, (double) c * b.u + (double) u * b.c,
            (double) c * b.v + (double) v * b.c, d + fp(mag() * b.mag()));
    }

    public RAA2D square() {
        double a = rad(), m = Math.abs((double) c);
        if (a == 0) return point(c * c);
        if (a >= m) return new RAA2D(0, up((m + a) * (m + a) * (1 + 0x1p-22) + Float.MIN_VALUE));
        // The square of the linear part plus residual is in [0,a^2].
        double half = 0.5 * a * a;
        return fit((double) c * c + half, 2.0 * c * u, 2.0 * c * v, half + 2 * m * r + fp((m + a) * (m + a)));
    }

    /** The native operand must be nonnegative, as for a squared length. */
    public RAA2D sqrt() {
        if (!finite()) return UNKNOWN;
        double a = Math.sqrt(Math.max(0, lo())), b = Math.sqrt(Math.max(0, hi()));
        if (a == 0 || a == b) return new RAA2D((float) a, (float) b);
        // Secant, shifted by half its largest deviation at sqrt(x)=(a+b)/2.
        double k = 1 / (a + b), s = (b - a) * (b - a) * k / 8;
        return fit((c + a * b) * k + s, u * k, v * k, r * k + s + fp(b));
    }

    public RAA2D abs() {
        if (lo() >= 0) return this;
        if (hi() <= 0) return neg();
        return new RAA2D(0, Math.max(-lo(), hi()));
    }

    public RAA2D min(RAA2D b) {
        if (hi() <= b.lo()) return this;
        if (b.hi() <= lo()) return b;
        return new RAA2D(Math.min(lo(), b.lo()), Math.min(hi(), b.hi()));
    }

    public RAA2D max(RAA2D b) {
        if (lo() >= b.hi()) return this;
        if (b.lo() >= hi()) return b;
        return new RAA2D(Math.max(lo(), b.lo()), Math.max(hi(), b.hi()));
    }

    public RAA2D hull(RAA2D b) {
        if (this == b) return this;
        if (!finite() || !b.finite()) return UNKNOWN;
        return new RAA2D(Math.min(lo(), b.lo()), Math.max(hi(), b.hi()));
    }

    public RAA2D intersect(RAA2D b) {
        float a = lo(), d = hi(), x = b.lo(), y = b.hi();
        if (a >= x && d <= y) return this;
        if (a <= x && d >= y) return b;
        return new RAA2D(Math.max(a, x), Math.min(d, y));
    }

    public RAA2D clamp(float a, float b) {
        if (!finite() || !(a <= b)) return UNKNOWN;
        float x = lo(), y = hi();
        if (x >= a && y <= b) return this;
        if (y <= a) return point(a);
        if (x >= b) return point(b);
        return new RAA2D(Math.max(x, a), Math.min(y, b));
    }

    public RAA2D map(float a, float b, float span) {
        if (!finite() || !(a <= b && span > 0) || !Float.isFinite(span)) return UNKNOWN;
        if (hi() <= a) return ZERO;
        if (lo() >= b) return point(NoiseUtil.map(b, a, b, span));
        RAA2D f = clamp(a, b).minus(point(a)).divide(span);
        if (f.lo() >= 0 && f.hi() <= 1) return f;
        return new RAA2D(NoiseUtil.map(lo(), a, b, span), NoiseUtil.map(hi(), a, b, span));
    }

    /** Native a + t*(b-a), reusing a in the linear part and bounding all three roundings. */
    public RAA2D blend(RAA2D b, RAA2D t) {
        if (!finite() || !b.finite() || !t.finite()) return UNKNOWN;
        // Even zero weight cannot mask overflow in the native b-a.
        if (mag() + b.mag() > Float.MAX_VALUE) return UNKNOWN;
        if (t.mag() == 0) return this;
        if (t.lo() < 0 || t.hi() > 1) return plus(t.times(b.minus(this)));
        double s = t.c, h = 1 - s, d = (double) b.c - c;
        double err = 8 * fp(mag() + b.mag());
        double ru = (double) b.u - u, rv = (double) b.v - v;
        double e = h * r + s * b.r + Math.abs(d) * t.r + t.rad() * (Math.abs(ru) + Math.abs(rv) + r + b.r);
        var mixed = fit(c + s * d, h * u + s * b.u + d * t.u, h * v + s * b.v + d * t.v, e + err);
        // For a wide residual, the exact convex hull can be tighter than the
        // linearized cross term. Extreme endpoints suffice since 0 <= t <= 1.
        double l = lo(), m = hi(), p = b.lo(), q = b.hi();
        double low = l + (p - l) * (p < l ? t.hi() : t.lo()) - err;
        double high = m + (q - m) * (q > m ? t.hi() : t.lo()) + err;
        if (mixed.lo() >= low && mixed.hi() <= high) return mixed;
        return mixed.intersect(new RAA2D(-up(-low), up(high)));
    }

    public static RAA2D hermite(RAA2D t) {
        if (!t.finite()) return UNKNOWN;
        if (t.lo() < -0.01 || t.hi() > 1.01) return t.square().times(point(3).minus(t.times(2)));
        double a = t.c, d = t.rad(), s = 6 * a * (1 - a), b = (3 - 6 * a) * d * d * 0.5;
        RAA2D f = fit(a * a * (3 - 2 * a) + b, s * t.u, s * t.v,
            Math.abs(s) * t.r + Math.abs(b) + 2 * d * d * d + 0x1p-20);
        if (t.lo() < 0 || t.hi() > 1 || d < 0.08) return f;
        double x = t.lo(), y = t.hi();
        return f.intersect(new RAA2D((float) (x * x * (3 - 2 * x) - 0x1p-20), (float) (y * y * (3 - 2 * y) + 0x1p-20)));
    }

    static RAA2D octaves(Box box, int seed, float frequency, int count, float lacunarity, float gain,
                         float min, float max, int form) {
        if (!(max > min) || !Float.isFinite(max - min) || count < 1 || count > 16
                || !(Math.abs(gain) <= 16)) return UNKNOWN;
        box = box.scale(frequency);
        float amp = form == 0 || form == 3 ? 1 : gain;
        RAA2D sum = ZERO;
        for (int i = 0; i < count; i++) {
            if (!box.within(1 << 20)) return UNKNOWN;
            sum = sum.plus(cell(box, seed + i, form).times(amp));
            if (i + 1 < count) box = box.scale(lacunarity);
            amp *= gain;
        }
        return sum.map(min, max, max - min);
    }

    // Cauchy-Schwarz on the four nonnegative interpolation weights gives
    // E(dx^2) = x^2 + (1-2x)h(x) <= x(1-x) <= 1/4, likewise dz.
    // Both interpolants push x away from 1/2. Gradient norms are at most
    // sqrt(2) on the grid and 1.000001 when rotated. Include both rounded lerps.
    private static final float ROT = 0.7072F, GRID = 1.0001F;

    static RAA2D cell(Box b, int seed, int form) {
        if (form == 0 || form == 3) return simplex(b.x, b.z, seed, form == 3 ? 99.83685F : 79.869484F);
        // Forms 1/2 are cubic Perlin/Perlin2, 4/5 are their quintic equivalents.
        boolean rotated = form == 2 || form == 5;
        if (b.x.rad() >= 0.5 || b.z.rad() >= 0.5) {
            float limit = rotated ? ROT : GRID;
            return new RAA2D(-limit, limit);
        }
        return b.work.bernstein.bound(b.x, b.z, seed, rotated, form >= 4);
    }

    private static RAA2D simplex(RAA2D x, RAA2D z, int seed, float scale) {
        var skew = x.plus(z).times(0.36602542F);
        var a = x.plus(skew);
        var b = z.plus(skew);
        int left = NoiseUtil.floor(a.lo()), right = NoiseUtil.floor(a.hi());
        int top = NoiseUtil.floor(b.lo()), bottom = NoiseUtil.floor(b.hi());
        // Each compact corner <= 1.000001*max q*(1/2-q^2)^4 < .0093.
        if (right - left > 1 || bottom - top > 1) return new RAA2D(-0.028F, 0.028F).times(scale);
        RAA2D out = null;
        for (int j = top; j <= bottom; j++) {
            for (int i = left; i <= right; i++) {
                float shift = (i + j) * 0.21132487F;
                var dx = x.minus(point(i - shift));
                var dz = z.minus(point(j - shift));
                RAA2D first = corner(dx, dz, seed, i, j), middle = null;
                var s = point(0.21132487F);
                var twice = point(0.42264974F);
                if (dx.hi() > dz.lo()) middle = corner(dx.minus(ONE).plus(s), dz.plus(s), seed, i + 1, j);
                if (dx.lo() <= dz.hi()) {
                    var other = corner(dx.plus(s), dz.minus(ONE).plus(s), seed, i, j + 1);
                    middle = middle == null ? other : middle.hull(other);
                }
                var last = corner(dx.minus(ONE).plus(twice), dz.minus(ONE).plus(twice), seed, i + 1, j + 1);
                var piece = first.plus(middle).plus(last).times(scale);
                out = out == null ? piece : out.hull(piece);
            }
        }
        return out == null ? UNKNOWN : out;
    }

    private static RAA2D corner(RAA2D x, RAA2D z, int seed, int i, int j) {
        double a = x.c, b = z.c, rx = x.rad(), rz = z.rad();
        double l = Math.max(0, Math.abs(a) - rx), d = Math.max(0, Math.abs(b) - rz);
        double tmax = 0.5 - l * l - d * d;
        if (tmax < -0x1p-19) return ZERO;
        if (rx + rz > 0.25) return new RAA2D(-0.0093F, 0.0093F);
        var g = NoiseUtil.coord2D_24(seed, i, j);
        double y = a * g.x() + b * g.y(), t = Math.max(0, 0.5 - a * a - b * b), t3 = t * t * t, t4 = t3 * t;
        double px = t4 * g.x() - 8 * t3 * a * y, pz = t4 * g.y() - 8 * t3 * b * y;
        // f=(1/2-|p|^2)_+^4(g.p) is C2 including the support boundary.
        // ||H|| <= ||g|| (24 t^3 |p| + 48 t^2 |p|^3).
        double q = Math.min(0.708, Math.hypot(x.mag(), z.mag())), m = Math.max(0, tmax);
        double error = 1.00001 * (12 * m + 24 * q * q) * m * m * q * (rx * rx + rz * rz);
        // At |coordinate|<=1, <=6u in t and |d(t^4)/dt|<=.501, |g.p|<=1
        // on support. 16u also covers dots, squares, output and double arithmetic.
        var f = fit(t4 * y, px * x.u + pz * z.u, px * x.v + pz * z.v,
            error + Math.abs(px) * x.r + Math.abs(pz) * z.r + 0x1p-20);
        return f.lo() < -0.0093F || f.hi() > 0.0093F ? f.intersect(new RAA2D(-0.0093F, 0.0093F)) : f;
    }

    /** Restrict the shared normalized variables to a descendant square. */
    public RAA2D child(int dx, int dz, int from, int to) {
        if (to < 1 || from < to || dx < 0 || dz < 0 || dx > from - to || dz > from - to) return UNKNOWN;
        if (from == to || u == 0 && v == 0) return this;
        double k = 1.0 / (from - 1), scale = k * (to - 1);
        return fit(c + k * (u * (2.0 * dx + to - from) + v * (2.0 * dz + to - from)),
            u * scale, v * scale, r + 0x1p-43 * mag());
    }

    /** The two coast Perlin2 nodes share coordinates and rounded amplitudes within one tile. */
    public static final class Spectrum {
        private Box blocks, at;
        private RAA2D x, z;
        private Perlin2 a, b;
        private float amp, strength;
        public int done;

        public void begin(Box blocks, Perlin2 a, Perlin2 b, float strength) {
            this.blocks = blocks;
            this.a = a;
            this.b = b;
            this.strength = strength;
            x = z = ZERO;
            done = 0;
            amp = a.gain();
            at = blocks.scale(a.frequency());
        }

        public int left() {
            return a.octaves() - done;
        }

        public Box extend(int count) {
            if (count < done || count > a.octaves() || a.octaves() < 1 || a.octaves() > 16
                    || a.octaves() != b.octaves() || a.frequency() != b.frequency() || a.gain() != b.gain()
                    || !(Math.abs(a.gain()) <= 16) || a.lacunarity() != b.lacunarity()
                    || a.interpolation() != Interpolation.CURVE3 || b.interpolation() != Interpolation.CURVE3)
                return new Box(UNKNOWN, UNKNOWN, blocks.work);
            while (done < count) {
                if (!at.within(1 << 20)) return new Box(UNKNOWN, UNKNOWN, blocks.work);
                x = x.plus(cell(at, a.seed() + done, 2).times(amp));
                z = z.plus(cell(at, b.seed() + done, 2).times(amp));
                done++;
                if (left() > 0) {
                    amp *= a.gain();
                    at = at.scale(a.lacunarity());
                }
            }
            RAA2D p = x, q = z;
            if (left() > 0) {
                double tail = 0;
                float k = amp;
                Box future = at;
                for (int i = done; i < a.octaves(); i++) {
                    if (!future.within(1 << 20)) return new Box(UNKNOWN, UNKNOWN, blocks.work);
                    tail += Math.abs((double) k) * ROT;
                    if (i + 1 < a.octaves()) future = future.scale(a.lacunarity());
                    k *= a.gain();
                }
                // Up to 16 products and 16 adds have gamma(32) < 2^-18.
                double pad = tail + 0x1p-18 * (Math.max(x.mag(), z.mag()) + tail) + 64 * Float.MIN_VALUE;
                p = x.widen(pad);
                q = z.widen(pad);
            }
            var dx = p.map(a.min(), a.max(), a.max() - a.min()).minus(point(0.5F));
            var dz = q.map(b.min(), b.max(), b.max() - b.min()).minus(point(0.5F));
            return new Box(blocks.x.plus(dx.times(strength)), blocks.z.plus(dz.times(strength)), blocks.work);
        }
    }
}
