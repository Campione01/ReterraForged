package raccoonman.reterraforged.world.worldgen.noise.module;

import raccoonman.reterraforged.world.worldgen.noise.NoiseUtil;
import raccoonman.reterraforged.world.worldgen.noise.NoiseUtil.Vec2f;
import raccoonman.reterraforged.world.worldgen.noise.function.Interpolation;

/** Convex hulls of a Perlin octave and of its departure from one common plane. */
final class Bernstein {
    // Four basis tables per axis, at most seven coefficients per table.
    private final double[] bx = new double[28], bz = new double[28];

    Bernstein() {}

    RAA2D bound(RAA2D x, RAA2D z, int seed, boolean rotated, boolean quintic) {
        float xl = x.lo(), xh = x.hi(), zl = z.lo(), zh = z.hi();
        if (!(xl >= -(1 << 23) && xl <= xh && xh <= 1 << 23
                && zl >= -(1 << 23) && zl <= zh && zh <= 1 << 23)) return RAA2D.UNKNOWN;
        if (xl == xh && zl == zh) {
            var curve = quintic ? Interpolation.CURVE4 : Interpolation.CURVE3;
            return RAA2D.point(rotated ? Perlin2.sample(xl, zl, seed, curve) : Perlin.sample(xl, zl, seed, curve));
        }
        int left = NoiseUtil.floor(xl), right = NoiseUtil.floor(xh);
        int top = NoiseUtil.floor(zl), bottom = NoiseUtil.floor(zh);
        if (right - left > 3 || bottom - top > 3) return RAA2D.UNKNOWN;

        // The tangent merely chooses a trend. All clipped cells, including those
        // on the other side of a seam, will bound the residual against this plane.
        int cx = NoiseUtil.floor(x.c()), cz = NoiseUtil.floor(z.c());
        Vec2f a = gradient(seed, cx, cz, rotated), b = gradient(seed, cx + 1, cz, rotated);
        Vec2f c = gradient(seed, cx, cz + 1, rotated), d = gradient(seed, cx + 1, cz + 1, rotated);
        double tx = (double) x.c() - cx, tz = (double) z.c() - cz;
        double hx = fade(tx, quintic), hz = fade(tz, quintic);
        double ax = a.x(), az = a.y(), bx = b.x(), bz = b.y();
        double cxg = c.x(), czg = c.y(), dx = d.x(), dz = d.y();
        double p = tx * ax + tz * az, q = (tx - 1) * bx + tz * bz;
        double s = tx * cxg + (tz - 1) * czg, t = (tx - 1) * dx + (tz - 1) * dz;
        double gx = (1 - hz) * (ax + hx * (bx - ax)) + hz * (cxg + hx * (dx - cxg))
            + derivative(tx, quintic) * ((1 - hz) * (q - p) + hz * (t - s));
        double gz = (1 - hx) * (az + hz * (czg - az)) + hx * (bz + hz * (dz - bz))
            + derivative(tz, quintic) * ((1 - hx) * (s - p) + hx * (t - q));

        double[] X = this.bx, Z = this.bz;
        int n = quintic ? 6 : 4;
        double low = Double.POSITIVE_INFINITY, high = Double.NEGATIVE_INFINITY;
        double remLow = Double.POSITIVE_INFINITY, remHigh = Double.NEGATIVE_INFINITY;
        for (int j = top; j <= bottom; j++) {
            basis(Z, zl, zh, j, z.c(), gz, n);
            for (int i = left; i <= right; i++) {
                basis(X, xl, xh, i, x.c(), gx, n);
                boolean central = i == cx && j == cz;
                Vec2f g00 = central ? a : gradient(seed, i, j, rotated);
                Vec2f g10 = central ? b : gradient(seed, i + 1, j, rotated);
                Vec2f g01 = central ? c : gradient(seed, i, j + 1, rotated);
                Vec2f g11 = central ? d : gradient(seed, i + 1, j + 1, rotated);
                // Each tensor coefficient combines the x and z contributions
                // to all four gradient dots before taking either extremum.
                for (int row = 0; row <= n; row++) {
                    double w = Z[row];
                    double l = (1 - w) * g00.x() + w * g01.x();
                    double r = (1 - w) * g10.x() + w * g11.x();
                    double f = Z[7 + row] * g00.y() + Z[14 + row] * g01.y();
                    double h = Z[7 + row] * g10.y() + Z[14 + row] * g11.y() - f;
                    double planeZ = Z[21 + row];
                    for (int col = 0; col <= n; col++) {
                        double value = l * X[7 + col] + r * X[14 + col] + f + h * X[col];
                        double rem = value - X[21 + col] - planeZ;
                        if (value < low) low = value;
                        if (value > high) high = value;
                        if (rem < remLow) remLow = rem;
                        if (rem > remHigh) remHigh = rem;
                    }
                }
            }
        }

        // Binary32 U=2^-24. The two local subtractions, products and sum cost
        // <=10U per dot (|gradient component|<=1). Including the local coordinate
        // rounding, t²(3-2t) costs <=12U. For t³(t(6t-15)+10) the inner four
        // operations cost <=47U, t³ costs <=2U, and the full weight <=80U.
        // Each lerp level adds <=4.01 times the weight error plus 12U for its
        // three roundings. Both margins include subnormals. Local coordinates keep
        // all double coefficient and residual calculations small even at large
        // origins (degree <=6, |slope|<=9). Reserve 2^-32 for those calculations.
        double error = (quintic ? 768 : 160) * 0x1p-24 + 0x1p-32;
        double u = gx * x.u() + gz * z.u(), v = gx * x.v() + gz * z.v();
        double r = (remHigh - remLow) * 0.5 + Math.abs(gx) * x.r() + Math.abs(gz) * z.r();
        // Both enclosures are valid independently. A plain interval intersection
        // discards both shared slopes even for a negligible improvement in width.
        double direct = (high - low) * 0.5;
        if (r + 0.75 * (Math.abs(u) + Math.abs(v)) <= direct)
            return RAA2D.fit((remLow + remHigh) * 0.5, u, v, r + error);
        return RAA2D.fit((low + high) * 0.5, 0, 0, direct + error);
    }

    private static Vec2f gradient(int seed, int i, int j, boolean rotated) {
        return rotated ? NoiseUtil.coord2D_24(seed, i, j) : NoiseUtil.coord2D(seed, i, j);
    }

    private static double fade(double t, boolean quintic) {
        return quintic ? t * t * t * (t * (6 * t - 15) + 10) : t * t * (3 - 2 * t);
    }

    private static double derivative(double t, boolean quintic) {
        double p = t * (1 - t);
        return quintic ? 30 * p * p : 6 * p;
    }

    private static void basis(double[] out, double lo, double hi, int cell,
                              double center, double slope, int n) {
        double start = Math.max(lo, cell), end = Math.min(hi, cell + 1);
        double a = start - cell, b = end - cell, width = b - a;
        boolean quintic = n == 6;
        // The endpoint values and derivatives determine all cubic controls.
        // For a quintic use the second derivatives as well, scaled by width²/20.
        double ha = fade(a, quintic), hb = fade(b, quintic);
        double da = width * derivative(a, quintic) / (n - 1);
        double db = width * derivative(b, quintic) / (n - 1);
        out[0] = ha;
        out[1] = ha + da;
        out[n - 2] = hb - db;
        out[n - 1] = hb;
        if (quintic) {
            out[2] = ha + 2 * da + 3 * width * width * a * (1 - a) * (1 - 2 * a);
            out[3] = hb - 2 * db + 3 * width * width * b * (1 - b) * (1 - 2 * b);
        }
        // Elevate H and multiply by the linear local offsets in Bernstein form.
        // Tables: H, (1-H)*t, H*(t-1), and the centered plane contribution.
        double previous = ha, step = 1.0 / n;
        for (int k = 0; k <= n; k++) {
            double next = k < n ? out[k] : hb;
            double right = k * step, left = 1 - right;
            out[k] = left * next + right * previous;
            out[7 + k] = left * (1 - next) * a + right * (1 - previous) * b;
            out[14 + k] = left * next * (a - 1) + right * previous * (b - 1);
            out[21 + k] = slope * ((start - center) + right * width);
            previous = next;
        }
    }
}
