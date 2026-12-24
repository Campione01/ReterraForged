package raccoonman.reterraforged.world.worldgen.noise.module;

import raccoonman.reterraforged.world.worldgen.noise.NoiseUtil;
import raccoonman.reterraforged.world.worldgen.noise.NoiseUtil.Vec2f;

/** Single-cell CURVE3 specialization of Bernstein.bound. */
final class FastBernstein {
    private final Bernstein general = new Bernstein();
    private final Axis xAxis = new Axis(), zAxis = new Axis();
    private final Patch[] patches = new Patch[64];
    private final double[] controls = new double[25];
    // Whether the two axes hold the tables of the last call's coordinates.
    private boolean tabled;

    FastBernstein() {
        for (int k = 0; k < patches.length; k++) patches[k] = new Patch();
    }

    /**
     * Encloses one cell sum in out. SameAxes promises the coordinates and the curve of the previous call: Spectrum
     * visits them twice with different seeds, and only the basis and centered offsets are seed independent.
     */
    void bound(AffineForm x, AffineForm z, int seed, boolean rotated, boolean quintic, boolean sameAxes, AffineForm out) {
        Axis X = this.xAxis, Z = this.zAxis;
        if (!sameAxes || !this.tabled) {
            this.tabled = false;
            float xl = x.lo(), xh = x.hi(), zl = z.lo(), zh = z.hi();
            if (!(xl >= -(1 << 23) && xl <= xh && xh <= 1 << 23
                    && zl >= -(1 << 23) && zl <= zh && zh <= 1 << 23)) {
                out.unknown();
                return;
            }
            int i = NoiseUtil.floor(xl), j = NoiseUtil.floor(zl);
            // Native floor assigns an exact negative integer to its left cell.
            // On a single cell the center has the same floor as both endpoints.
            if (quintic || (xl == xh && zl == zh) || i != NoiseUtil.floor(xh) || j != NoiseUtil.floor(zh)) {
                general.bound(x, z, xl, xh, zl, zh, seed, rotated, quintic, out);
                return;
            }
            X.set(x.c, xl, xh, i);
            Z.set(z.c, zl, zh, j);
            this.tabled = true;
        }
        this.evaluate(x, z, X, Z, patch(seed, X.cell, Z.cell, rotated), out);
    }

    // Nearby boxes in one octave often stay in the same lattice cell. The
    // index only selects a slot. Check the full native key before reuse.
    private Patch patch(int seed, int i, int j, boolean rotated) {
        int hash = seed * 0x9e3779b9 + i * 0x85ebca6b + j * 0xc2b2ae35;
        Patch p = patches[(hash >>> 26) ^ (rotated ? 32 : 0)];
        if (p.i != i || p.j != j || p.seed != seed || p.rotated != rotated)
            p.load(seed, i, j, rotated);
        return p;
    }

    private static final class Patch {
        int i = Integer.MIN_VALUE, j, seed;
        boolean rotated;
        double ax, az, bx, bz, cx, cz, dx, dz;

        void load(int seed, int i, int j, boolean rotated) {
            Vec2f a = gradient(seed, i, j, rotated), b = gradient(seed, i + 1, j, rotated);
            Vec2f c = gradient(seed, i, j + 1, rotated), d = gradient(seed, i + 1, j + 1, rotated);
            ax = a.x(); az = a.y(); bx = b.x(); bz = b.y();
            cx = c.x(); cz = c.y(); dx = d.x(); dz = d.y();
            this.i = i; this.j = j; this.seed = seed; this.rotated = rotated;
        }

        private static Vec2f gradient(int seed, int i, int j, boolean rotated) {
            return rotated ? NoiseUtil.coord2D_24(seed, i, j) : NoiseUtil.coord2D(seed, i, j);
        }
    }

    private static final class Axis {
        int cell;
        double t, h, derivative;
        final double[] basis = new double[20];

        void set(double center, double lo, double hi, int cell) {
            this.cell = cell;
            t = center - cell;
            h = fade(t);
            derivative = derivative(t);
            double start = Math.max(lo, cell), end = Math.min(hi, cell + 1);
            double a = start - cell, b = end - cell, width = b - a, offset = start - center;
            double h0 = fade(a), h3 = fade(b);
            double h1 = h0 + width * derivative(a) / 3;
            double h2 = h3 - width * derivative(b) / 3;
            // Elevate the four cubic controls to degree four. Each entry is
            // (H, (1-H)*t, H*(t-1), offset). Keep Bernstein's operation order.
            put( 0, 0.00, h0, h0, a, b, offset, width);
            put( 4, 0.25, h0, h1, a, b, offset, width);
            put( 8, 0.50, h1, h2, a, b, offset, width);
            put(12, 0.75, h2, h3, a, b, offset, width);
            put(16, 1.00, h3, h3, a, b, offset, width);
        }

        private void put(int k, double right, double previous, double next,
                         double a, double b, double offset, double width) {
            double left = 1 - right;
            basis[k]     = left * next + right * previous;
            basis[k + 1] = left * (1 - next) * a + right * (1 - previous) * b;
            basis[k + 2] = left * next * (a - 1) + right * previous * (b - 1);
            basis[k + 3] = offset + right * width;
        }

        private static double fade(double t) { return t * t * (3 - 2 * t); }
        private static double derivative(double t) { return 6 * (t * (1 - t)); }
    }

    private void evaluate(AffineForm x, AffineForm z, Axis X, Axis Z, Patch cell, AffineForm out) {
        double tx = X.t, tz = Z.t, hx = X.h, hz = Z.h;
        double ax = cell.ax, az = cell.az, bx = cell.bx, bz = cell.bz;
        double cx = cell.cx, cz = cell.cz, dx = cell.dx, dz = cell.dz;
        double p = tx * ax + tz * az, q = (tx - 1) * bx + tz * bz;
        double s = tx * cx + (tz - 1) * cz, t = (tx - 1) * dx + (tz - 1) * dz;
        double gx = (1 - hz) * (ax + hx * (bx - ax)) + hz * (cx + hx * (dx - cx))
            + X.derivative * ((1 - hz) * (q - p) + hz * (t - s));
        double gz = (1 - hx) * (az + hz * (cz - az)) + hx * (bz + hz * (dz - bz))
            + Z.derivative * ((1 - hx) * (s - p) + hx * (t - q));

        double[] a = X.basis, b = Z.basis, controls = this.controls;
        double x0 = gx * a[3], x1 = gx * a[7], x2 = gx * a[11], x3 = gx * a[15], x4 = gx * a[19];
        double remLow = Double.POSITIVE_INFINITY, remHigh = Double.NEGATIVE_INFINITY;
        for (int k = 0, at = 0; k < 20; k += 4, at += 5) {
            double w = b[k], left = b[k + 1], right = b[k + 2], planeZ = gz * b[k + 3];
            double l = (1 - w) * ax + w * cx, r = (1 - w) * bx + w * dx;
            double f = left * az + right * cz, h = left * bz + right * dz - f;
            double v0 = l * a[1]  + r * a[2]  + f + h * a[0];
            double v1 = l * a[5]  + r * a[6]  + f + h * a[4];
            double v2 = l * a[9]  + r * a[10] + f + h * a[8];
            double v3 = l * a[13] + r * a[14] + f + h * a[12];
            double v4 = l * a[17] + r * a[18] + f + h * a[16];
            double e0 = v0 - x0 - planeZ, e1 = v1 - x1 - planeZ, e2 = v2 - x2 - planeZ;
            double e3 = v3 - x3 - planeZ, e4 = v4 - x4 - planeZ;
            controls[at] = v0;
            controls[at + 1] = v1;
            controls[at + 2] = v2;
            controls[at + 3] = v3;
            controls[at + 4] = v4;
            // A running extremum is rarely replaced, so these branches predict well.
            if (e0 < remLow) remLow = e0;
            if (e1 < remLow) remLow = e1;
            if (e2 < remLow) remLow = e2;
            if (e3 < remLow) remLow = e3;
            if (e4 < remLow) remLow = e4;
            if (e0 > remHigh) remHigh = e0;
            if (e1 > remHigh) remHigh = e1;
            if (e2 > remHigh) remHigh = e2;
            if (e3 > remHigh) remHigh = e3;
            if (e4 > remHigh) remHigh = e4;
        }

        // Same native CURVE3 dot/weight/lerp and double margins as Bernstein.
        double error = 160 * 0x1p-24 + 0x1p-32;
        double u = gx * x.u + gz * z.u, v = gx * x.v + gz * z.v;
        double r = (remHigh - remLow) * 0.5 + Math.abs(gx) * x.r + Math.abs(gz) * z.r;
        double tangent = r + 0.75 * (Math.abs(u) + Math.abs(v));
        // The spread of all controls is at least that of two of them, also after rounding. The two
        // corners along the slope settle most cells without looking for the extrema.
        int corner = (gz >= 0 ? 20 : 0) + (gx >= 0 ? 4 : 0);
        if (!(tangent <= (controls[corner] - controls[24 - corner]) * 0.5)) {
            double low = Double.POSITIVE_INFINITY, high = Double.NEGATIVE_INFINITY;
            for (int k = 0; k < 25; k++) {
                double value = controls[k];
                if (value < low) low = value;
                if (value > high) high = value;
            }
            double direct = (high - low) * 0.5;
            if (!(tangent <= direct)) {
                out.fit((low + high) * 0.5, 0, 0, direct + error);
                return;
            }
        }
        out.fit((remLow + remHigh) * 0.5, u, v, r + error);
    }
}
