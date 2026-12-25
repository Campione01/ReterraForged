package raccoonman.reterraforged.world.worldgen.noise.module;

import raccoonman.reterraforged.world.worldgen.noise.NoiseUtil;

import static java.lang.Math.nextDown;
import static java.lang.Math.nextUp;

/**
 * Encloses a native value by c + u*X + v*Z with absolute residual at most r. All forms in a tile share the same
 * normalized block coordinates X,Z in [-1,1]. Residuals are independent, even at two uses of one operand.
 *
 * <p>A form belongs to one lane and is reused: an operation overwrites the form it is called on, leaves its arguments
 * alone and returns the same form, so set() makes the copy where the operand is needed again. Most forms are taken
 * from {@link AffineWork}. A form without a finite bound is {@link #unknown}, and every operation keeps it so.
 */
public final class AffineForm {
    float c, u, v, r;

    public float c() { return c; }
    public float u() { return u; }
    public float v() { return v; }
    public float r() { return r; }

    private AffineForm set(float c, float u, float v, float r) {
        this.c = c;
        this.u = u;
        this.v = v;
        this.r = r;
        return this;
    }

    /** Block coordinates of one axis: the terms are exact, only the residual covers a rounding. */
    AffineForm axis(float center, float alongX, float alongZ, double error) {
        return set(center, alongX, alongZ, up(error));
    }

    public AffineForm set(AffineForm a) {
        return set(a.c, a.u, a.v, a.r);
    }

    public AffineForm unknown() {
        return set(0, 0, 0, Float.POSITIVE_INFINITY);
    }

    public AffineForm point(float p) {
        return set(p, 0, 0, 0);
    }

    /** All values from a to b. Unknown unless a <= b. */
    public AffineForm range(float a, float b) {
        return set(mid(a, b), 0, 0, radius(a, b));
    }

    /** The binary64 form c, u, v, r stored with binary32 terms. */
    public AffineForm fit(double c, double u, double v, double r) {
        float a = (float) c, b = (float) u, d = (float) v;
        double norm = Math.abs(c) + Math.abs(u) + Math.abs(v) + r;
        // 2^-42 > gamma(1000) for the short double expressions. The callers
        // separately charge terms lost by cancellation against their input norms.
        double error = r + Math.abs(c - a) + Math.abs(u - b) + Math.abs(v - d) + 0x1p-42 * norm;
        return set(a, b, d, nextUp((float) error));
    }

    private boolean exact() {
        return u == 0 && v == 0 && r == 0;
    }

    public boolean finite() {
        return r >= 0 && mag() <= Float.MAX_VALUE;
    }

    /** The greatest distance from c. */
    double rad() {
        return rad(u, v, r);
    }

    /** The greatest magnitude. */
    double mag() {
        return mag(c, u, v, r);
    }

    public float lo() {
        return lo(c, u, v, r);
    }

    public float hi() {
        return hi(c, u, v, r);
    }

    private static double rad(float u, float v, float r) {
        return (double) Math.abs(u) + Math.abs(v) + r;
    }

    private static double mag(float c, float u, float v, float r) {
        return Math.abs(c) + rad(u, v, r);
    }

    private static float lo(float c, float u, float v, float r) {
        if (u == 0 && v == 0) return -up((double) r - c);
        return nextDown((float) (c - rad(u, v, r) - 0x1p-48 * mag(c, u, v, r)));
    }

    private static float hi(float c, float u, float v, float r) {
        if (u == 0 && v == 0) return up((double) c + r);
        return nextUp((float) (c + rad(u, v, r) + 0x1p-48 * mag(c, u, v, r)));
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

    // The native float result rounds once per primitive (u32=2^-24), including underflow.
    // Allow 2u32 and one full subnormal, separately from binary64 coefficient rounding.
    private static double fp(double m) {
        return m * 0x1p-23 + Float.MIN_VALUE;
    }

    public AffineForm widen(double e) {
        return set(c, u, v, nextUp((float) (r + e)));
    }

    public AffineForm plus(AffineForm b) {
        return sum(c, u, v, r, b.c, b.u, b.v, b.r, 1);
    }

    public AffineForm plus(float p) {
        return sum(c, u, v, r, p, 0, 0, 0, 1);
    }

    public AffineForm minus(AffineForm b) {
        return sum(c, u, v, r, b.c, b.u, b.v, b.r, -1);
    }

    public AffineForm minus(float p) {
        return sum(c, u, v, r, p, 0, 0, 0, -1);
    }

    /** p minus this form. */
    public AffineForm subtractFrom(float p) {
        return sum(p, 0, 0, 0, c, u, v, r, -1);
    }

    /** The first form plus or minus the second. Sign is 1 or -1. */
    private AffineForm sum(float ac, float au, float av, float ar, float bc, float bu, float bv, float br, double sign) {
        if (au == 0 && av == 0 && ar == 0 && bu == 0 && bv == 0 && br == 0) return point(sign == 1 ? ac + bc : ac - bc);
        double x = ac + sign * bc, y = au + sign * bu, z = av + sign * bv, d = (double) ar + br;
        return fit(x, y, z, d + fp(Math.abs(x) + Math.abs(y) + Math.abs(z) + d)
            + 0x1p-45 * (mag(ac, au, av, ar) + mag(bc, bu, bv, br)));
    }

    public AffineForm times(float k) {
        if (k == 1) return this;
        return exact() ? point(c * k) : scale(k);
    }

    public AffineForm divide(float k) {
        return exact() ? point(c / k) : scale(1.0 / k);
    }

    private AffineForm scale(double k) {
        double m = Math.abs(k);
        return fit(c * k, u * k, v * k, r * m + fp(mag() * m));
    }

    public AffineForm times(AffineForm b) {
        if (b.exact()) return times(b.c);
        if (exact()) {
            float k = c;
            return set(b).times(k);
        }
        double d = Math.abs((double) c) * b.r + Math.abs((double) b.c) * r + rad() * b.rad();
        return fit((double) c * b.c, (double) c * b.u + (double) u * b.c,
            (double) c * b.v + (double) v * b.c, d + fp(mag() * b.mag()));
    }

    public AffineForm square() {
        double a = rad(), m = Math.abs((double) c);
        if (a == 0) return point(c * c);
        if (a >= m) return range(0, up((m + a) * (m + a) * (1 + 0x1p-22) + Float.MIN_VALUE));
        // The square of the linear part plus residual is in [0,a^2].
        double half = 0.5 * a * a;
        return fit((double) c * c + half, 2.0 * c * u, 2.0 * c * v, half + 2 * m * r + fp((m + a) * (m + a)));
    }

    public AffineForm abs() {
        float lo = lo(), hi = hi();
        if (lo >= 0) return this;
        return hi <= 0 ? set(-c, -u, -v, r) : range(0, Math.max(-lo, hi));
    }

    /**
     * Only where a sign follows independently from the native operations. An affine rounding residual can otherwise
     * introduce a spurious negative argument to a power.
     */
    AffineForm nonnegative() {
        return finite() && lo() < 0 ? range(0, hi()) : this;
    }

    public AffineForm min(AffineForm b) {
        float lo = lo(), hi = hi(), x = b.lo(), y = b.hi();
        if (hi <= x) return this;
        return y <= lo ? set(b) : range(Math.min(lo, x), Math.min(hi, y));
    }

    public AffineForm max(AffineForm b) {
        float lo = lo(), hi = hi(), x = b.lo(), y = b.hi();
        if (lo >= y) return this;
        return x >= hi ? set(b) : range(Math.max(lo, x), Math.max(hi, y));
    }

    public AffineForm hull(AffineForm b) {
        return finite() && b.finite() ? range(Math.min(lo(), b.lo()), Math.max(hi(), b.hi())) : unknown();
    }

    /** The hull with all values from a to b. */
    public AffineForm hull(float a, float b) {
        float m = mid(a, b), d = radius(a, b);
        boolean known = finite() && d >= 0 && mag(m, 0, 0, d) <= Float.MAX_VALUE;
        return known ? range(Math.min(lo(), lo(m, 0, 0, d)), Math.max(hi(), hi(m, 0, 0, d))) : unknown();
    }

    /** Both forms enclose the same value. */
    public AffineForm intersect(AffineForm b) {
        return intersect(b.c, b.u, b.v, b.r);
    }

    /** The value is known to lie between a and b as well. */
    public AffineForm intersect(float a, float b) {
        return intersect(mid(a, b), 0, 0, radius(a, b));
    }

    private AffineForm intersect(float bc, float bu, float bv, float br) {
        float a = lo(), d = hi(), x = lo(bc, bu, bv, br), y = hi(bc, bu, bv, br);
        if (a >= x && d <= y) return this;
        if (a <= x && d >= y) return set(bc, bu, bv, br);
        return range(Math.max(a, x), Math.min(d, y));
    }

    public AffineForm clamp(float a, float b) {
        if (!finite() || !(a <= b)) return unknown();
        float x = lo(), y = hi();
        if (x >= a && y <= b) return this;
        if (y <= a) return point(a);
        return x >= b ? point(b) : range(Math.max(x, a), Math.min(y, b));
    }

    /** NoiseUtil.map. */
    public AffineForm map(float a, float b, float span) {
        if (!finite() || !(a <= b && span > 0) || !Float.isFinite(span)) return unknown();
        float lo = lo(), hi = hi();
        if (hi <= a) return point(0);
        if (lo >= b) return point(NoiseUtil.map(b, a, b, span));
        clamp(a, b).minus(a).divide(span);
        return lo() >= 0 && hi() <= 1 ? this : range(NoiseUtil.map(lo, a, b, span), NoiseUtil.map(hi, a, b, span));
    }

    /** Native this + t*(b-this), reusing this form in the linear part and bounding all three roundings. */
    public AffineForm blend(AffineForm b, AffineForm t, AffineWork work) {
        if (!finite() || !b.finite() || !t.finite()) return unknown();
        // Even zero weight cannot mask overflow in the native b-a.
        if (mag() + b.mag() > Float.MAX_VALUE) return unknown();
        if (t.mag() == 0) return this;
        if (t.lo() < 0 || t.hi() > 1) {
            long mark = work.mark();
            var product = work.form().set(t).times(work.form().set(b).minus(this));
            work.release(mark);
            return plus(product);
        }
        double s = t.c, h = 1 - s, d = (double) b.c - c;
        double err = 8 * fp(mag() + b.mag());
        double ru = (double) b.u - u, rv = (double) b.v - v;
        double e = h * r + s * b.r + Math.abs(d) * t.r + t.rad() * (Math.abs(ru) + Math.abs(rv) + r + b.r);
        // For a wide residual, the exact convex hull can be tighter than the
        // linearized cross term. Extreme endpoints suffice since 0 <= t <= 1.
        double l = lo(), m = hi(), p = b.lo(), q = b.hi();
        double low = l + (p - l) * (p < l ? t.hi() : t.lo()) - err;
        double high = m + (q - m) * (q > m ? t.hi() : t.lo()) + err;
        fit(c + s * d, h * u + s * b.u + d * t.u, h * v + s * b.v + d * t.v, e + err);
        return lo() >= low && hi() <= high ? this : intersect(-up(-low), up(high));
    }

    /** 1 over this form. Unknown unless all of it is positive. */
    public AffineForm reciprocal() {
        float low = lo();
        if (!finite() || !(low > 0)) return unknown();
        // 1/(c+e) = 1/c - e/c^2 + e^2/(c^2*(c+e)). The last term is in [0, a^2/(c^2*low)] for |e| <= a.
        double k = 1.0 / c, k2 = k * k, a = rad(), half = 0.5 * a * a * k2 / low;
        return fit(k + half, -k2 * u, -k2 * v, k2 * r + half + fp(1.0 / low));
    }

    /**
     * The average of the first n values, each with its share. The shares enclose numbers that are not negative and add up
     * to one, so any constant can be taken out of the values first: here the middle of them, which leaves a share's own
     * uncertainty only the differences between the values.
     */
    public AffineForm average(AffineForm[] values, AffineForm[] shares, int n) {
        double weight = 0, middle = 0, mag = 0;
        for (int i = 0; i < n; i++) {
            if (!values[i].finite() || !shares[i].finite()) return unknown();
            weight += shares[i].c;
            middle += (double) shares[i].c * values[i].c;
            mag = Math.max(mag, values[i].mag());
        }
        if (!(weight > 0)) return unknown();
        middle /= weight;
        double x = 0, y = 0, z = 0, e = 0, norm = 0;
        for (int i = 0; i < n; i++) {
            var h = values[i];
            var s = shares[i];
            double d = h.c - middle, w = Math.abs((double) s.c);
            x += s.c * d;
            y += (double) s.c * h.u + d * s.u;
            z += (double) s.c * h.v + d * s.v;
            e += w * h.r + Math.abs(d) * s.r + s.rad() * h.rad();
            norm += w * h.mag() + Math.abs(d) * s.mag();
        }
        return fit(middle + x, y, z, e + fp(mag) + 0x1p-45 * norm);
    }

    /** t*t*(3-2*t). */
    public AffineForm hermite(AffineWork work) {
        if (!finite()) return unknown();
        float lo = lo(), hi = hi();
        if (lo < -0.01 || hi > 1.01) {
            long mark = work.mark();
            var slope = work.form().set(this).times(2).subtractFrom(3);
            work.release(mark);
            return square().times(slope);
        }
        double a = c, d = rad(), s = 6 * a * (1 - a), b = (3 - 6 * a) * d * d * 0.5;
        fit(a * a * (3 - 2 * a) + b, s * u, s * v, Math.abs(s) * r + Math.abs(b) + 2 * d * d * d + 0x1p-20);
        if (lo < 0 || hi > 1 || d < 0.08) return this;
        double x = lo, y = hi;
        return intersect((float) (x * x * (3 - 2 * x) - 0x1p-20), (float) (y * y * (3 - 2 * y) + 0x1p-20));
    }

    /** Restrict the shared normalized variables to a descendant square. */
    public AffineForm child(int dx, int dz, int from, int to) {
        if (to < 1 || from < to || dx < 0 || dz < 0 || dx > from - to || dz > from - to) return unknown();
        if (from == to || u == 0 && v == 0) return this;
        double k = 1.0 / (from - 1), scale = k * (to - 1);
        return fit(c + k * (u * (2.0 * dx + to - from) + v * (2.0 * dz + to - from)),
            u * scale, v * scale, r + 0x1p-43 * mag());
    }

    @Override
    public String toString() {
        return c + " + " + u + "*X + " + v + "*Z +- " + r;
    }
}
