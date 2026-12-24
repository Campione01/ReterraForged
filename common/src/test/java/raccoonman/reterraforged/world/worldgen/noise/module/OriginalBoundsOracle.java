package raccoonman.reterraforged.world.worldgen.noise.module;

import static raccoonman.reterraforged.world.worldgen.noise.module.RAA2D.UNKNOWN;
import static raccoonman.reterraforged.world.worldgen.noise.module.RAA2D.point;

import raccoonman.reterraforged.world.worldgen.noise.NoiseUtil;
import raccoonman.reterraforged.world.worldgen.noise.NoiseUtil.Vec2f;
import raccoonman.reterraforged.world.worldgen.noise.function.Interpolation;

/** The octave loops of NoiseRange, RAA2D and AffineNoise as they were with one object per operation. */
final class OriginalBoundsOracle {
    private static final RAA2D ZERO = point(0), ONE = point(1);

    private final Fast bernstein = new Fast();

    private static double rad(RAA2D a) {
        return (double) Math.abs(a.u()) + Math.abs(a.v()) + a.r();
    }

    private static double mag(RAA2D a) {
        return Math.abs(a.c()) + rad(a);
    }

    RAA2D octaves(RAA2D.Box box, int seed, float frequency, int count, float lacunarity, float gain,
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

    private static final float ROT = 0.7072F, GRID = 1.0001F;

    private RAA2D cell(RAA2D.Box b, int seed, int form) {
        if (form == 0 || form == 3) return RAA2D.simplex(b, seed, form);
        // Forms 1/2 are cubic Perlin/Perlin2, 4/5 are their quintic equivalents.
        boolean rotated = form == 2 || form == 5;
        if (rad(b.x()) >= 0.5 || rad(b.z()) >= 0.5) {
            float limit = rotated ? ROT : GRID;
            return new RAA2D(-limit, limit);
        }
        return this.bernstein.bound(b.x(), b.z(), seed, rotated, form >= 4);
    }

    RAA2D ridge(RAA2D.Box box, int seed, int count, float lacunarity, float gain, float[] spectral,
            float min, float max, int form, boolean billow) {
        if (!(max > min && Float.isFinite(max - min)) || count < 1 || count > 16 || spectral == null || spectral.length < count
                || !(Math.abs(gain) <= 16)) return UNKNOWN;
        var value = ZERO;
        var weight = ONE;
        float amp = 2;
        for (int i = 0; i < count; i++) {
            if (!box.within(1 << 20) || !(Math.abs(spectral[i]) <= 16)) return UNKNOWN;
            var sample = cell(box, seed + i, form);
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

    private static RAA2D nonnegative(RAA2D a) {
        return a.finite() && a.lo() < 0 ? new RAA2D(0, a.hi()) : a;
    }

    /** The two coast Perlin2 nodes share coordinates and rounded amplitudes within one tile. */
    final class Spectrum {
        private RAA2D.Box blocks, at;
        private RAA2D x, z;
        private Perlin2 a, b;
        private float amp, strength;
        public int done;

        public void begin(RAA2D.Box blocks, Perlin2 a, Perlin2 b, float strength) {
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

        public RAA2D.Box extend(int count) {
            if (count < done || count > a.octaves() || a.octaves() < 1 || a.octaves() > 16
                    || a.octaves() != b.octaves() || a.frequency() != b.frequency() || a.gain() != b.gain()
                    || !(Math.abs(a.gain()) <= 16) || a.lacunarity() != b.lacunarity()
                    || a.interpolation() != Interpolation.CURVE3 || b.interpolation() != Interpolation.CURVE3)
                return new RAA2D.Box(UNKNOWN, UNKNOWN, blocks.work());
            while (done < count) {
                if (!at.within(1 << 20)) return new RAA2D.Box(UNKNOWN, UNKNOWN, blocks.work());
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
                RAA2D.Box future = at;
                for (int i = done; i < a.octaves(); i++) {
                    if (!future.within(1 << 20)) return new RAA2D.Box(UNKNOWN, UNKNOWN, blocks.work());
                    tail += Math.abs((double) k) * ROT;
                    if (i + 1 < a.octaves()) future = future.scale(a.lacunarity());
                    k *= a.gain();
                }
                // Up to 16 products and 16 adds have gamma(32) < 2^-18.
                double pad = tail + 0x1p-18 * (Math.max(mag(x), mag(z)) + tail) + 64 * Float.MIN_VALUE;
                p = x.widen(pad);
                q = z.widen(pad);
            }
            var dx = p.map(a.min(), a.max(), a.max() - a.min()).minus(point(0.5F));
            var dz = q.map(b.min(), b.max(), b.max() - b.min()).minus(point(0.5F));
            return new RAA2D.Box(blocks.x().plus(dx.times(strength)), blocks.z().plus(dz.times(strength)), blocks.work());
        }
    }

    private static final class Fast {
        private final General general = new General();
        private final Axis xAxis = new Axis(), zAxis = new Axis();
        private final Patch[] patches = new Patch[64];

        Fast() {
            for (int k = 0; k < patches.length; k++) patches[k] = new Patch();
        }

        RAA2D bound(RAA2D x, RAA2D z, int seed, boolean rotated, boolean quintic) {
            if (quintic) return general.bound(x, z, seed, rotated, true);
            Axis X = this.xAxis, Z = this.zAxis;
            // Spectrum visits the same immutable coordinates twice with different
            // seeds. Only the basis and centered offsets are seed independent.
            if (X.input != x || Z.input != z) {
                float xl = x.lo(), xh = x.hi(), zl = z.lo(), zh = z.hi();
                if (!(xl >= -(1 << 23) && xl <= xh && xh <= 1 << 23
                        && zl >= -(1 << 23) && zl <= zh && zh <= 1 << 23)) return RAA2D.UNKNOWN;
                int i = NoiseUtil.floor(xl), j = NoiseUtil.floor(zl);
                // Native floor assigns an exact negative integer to its left cell.
                // On a single cell the center has the same floor as both endpoints.
                if ((xl == xh && zl == zh) || i != NoiseUtil.floor(xh) || j != NoiseUtil.floor(zh))
                    return general.bound(x, z, seed, rotated, false);
                X.set(x, xl, xh, i);
                Z.set(z, zl, zh, j);
            }
            return evaluate(x, z, X, Z, patch(seed, X.cell, Z.cell, rotated));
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
            RAA2D input;
            int cell;
            double t, h, derivative;
            final double[] basis = new double[20];

            void set(RAA2D input, double lo, double hi, int cell) {
                this.input = input;
                this.cell = cell;
                double center = input.c();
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

        private static RAA2D evaluate(RAA2D x, RAA2D z, Axis X, Axis Z, Patch cell) {
            double tx = X.t, tz = Z.t, hx = X.h, hz = Z.h;
            double ax = cell.ax, az = cell.az, bx = cell.bx, bz = cell.bz;
            double cx = cell.cx, cz = cell.cz, dx = cell.dx, dz = cell.dz;
            double p = tx * ax + tz * az, q = (tx - 1) * bx + tz * bz;
            double s = tx * cx + (tz - 1) * cz, t = (tx - 1) * dx + (tz - 1) * dz;
            double gx = (1 - hz) * (ax + hx * (bx - ax)) + hz * (cx + hx * (dx - cx))
                + X.derivative * ((1 - hz) * (q - p) + hz * (t - s));
            double gz = (1 - hx) * (az + hz * (cz - az)) + hx * (bz + hz * (dz - bz))
                + Z.derivative * ((1 - hx) * (s - p) + hx * (t - q));

            double[] a = X.basis, b = Z.basis;
            double x0 = gx * a[3], x1 = gx * a[7], x2 = gx * a[11], x3 = gx * a[15], x4 = gx * a[19];
            double low = Double.POSITIVE_INFINITY, high = Double.NEGATIVE_INFINITY;
            double remLow = Double.POSITIVE_INFINITY, remHigh = Double.NEGATIVE_INFINITY;
            for (int k = 0; k < 20; k += 4) {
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
                low = min(low, min(min(v0, v1), min(v2, min(v3, v4))));
                high = max(high, max(max(v0, v1), max(v2, max(v3, v4))));
                remLow = min(remLow, min(min(e0, e1), min(e2, min(e3, e4))));
                remHigh = max(remHigh, max(max(e0, e1), max(e2, max(e3, e4))));
            }

            // Same native CURVE3 dot/weight/lerp and double margins as Bernstein.
            double error = 160 * 0x1p-24 + 0x1p-32;
            double u = gx * x.u() + gz * z.u(), v = gx * x.v() + gz * z.v();
            double r = (remHigh - remLow) * 0.5 + Math.abs(gx) * x.r() + Math.abs(gz) * z.r();
            double direct = (high - low) * 0.5;
            if (r + 0.75 * (Math.abs(u) + Math.abs(v)) <= direct)
                return RAA2D.fit((remLow + remHigh) * 0.5, u, v, r + error);
            return RAA2D.fit((low + high) * 0.5, 0, 0, direct + error);
        }

        // All controls are finite. Left-biased comparisons preserve the first
        // occurrence in row-major order even for a tie between +0.0 and -0.0.
        private static double min(double a, double b) { return b < a ? b : a; }
        private static double max(double a, double b) { return b > a ? b : a; }
    }

    private static final class General {
        // Four basis tables per axis, at most seven coefficients per table.
        private final double[] bx = new double[28], bz = new double[28];

        General() {}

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

    /** Interval bounds. */
    static final class Ranges {
        private static final OriginalNoiseRange UNKNOWN = OriginalNoiseRange.UNKNOWN;

        private static OriginalNoiseRange lerp(OriginalNoiseRange a, OriginalNoiseRange b, OriginalNoiseRange t) {
            var direct = a.plus(b.minus(a).times(t));
            if (t.lo() < 0 || t.hi() > 1) return direct;
            return direct.intersect(blend(a, b, t));
        }

        static OriginalNoiseRange blend(OriginalNoiseRange a, OriginalNoiseRange b, OriginalNoiseRange t) {
            if (!a.finite() || !b.finite() || !t.finite() || t.lo() < 0 || t.hi() > 1) return UNKNOWN;
            if (!Float.isFinite(b.hi() - a.lo()) || !Float.isFinite(b.lo() - a.hi())) return UNKNOWN;
            if (t.hi() == 0) return a;
            // The exact convex blend is monotone in a and b and affine in t. Each of the three
            // rounded operations has absolute error at most one ulp at four times the largest input.
            float magnitude = Math.max(Math.max(Math.abs(a.lo()), Math.abs(a.hi())), Math.max(Math.abs(b.lo()), Math.abs(b.hi())));
            float error = 4 * Math.ulp(4 * magnitude);
            double low = a.lo() + (double) (a.lo() < b.lo() ? t.lo() : t.hi()) * ((double) b.lo() - a.lo());
            double high = a.hi() + (double) (a.hi() < b.hi() ? t.hi() : t.lo()) * ((double) b.hi() - a.hi());
            float lower = (float) (low - error), upper = (float) (high + error);
            // For nonnegative inputs b-a >= -a after rounding, and multiplication by t preserves that inequality.
            return new OriginalNoiseRange(a.lo() >= 0 && b.lo() >= 0 ? Math.max(0, lower) : lower, upper);
        }

        static OriginalNoiseRange range(OriginalNoiseRange.Box box, int seed, float frequency, int count, float lacunarity,
            float gain, float min, float max, int form) {
            if (!(max > min) || !Float.isFinite(max - min) || count < 1 || count > 16
                || !Float.isFinite(gain) || Math.abs(gain) > 16 || !Float.isFinite(lacunarity)) return UNKNOWN;
            box = box.scale(frequency);
            float amp = form == 0 || form == 3 ? 1 : gain;
            OriginalNoiseRange sum = OriginalNoiseRange.point(0);
            for (int i = 0; i < count; i++) {
                if (!box.within(1 << 20)) return UNKNOWN;
                OriginalNoiseRange sample = cell(box, seed + i, form);
                // A simplex sample outside the small-cell interval implementation is still finite:
                // its three compact-support gradient terms have finite inputs here.
                if (!sample.finite()) sample = new OriginalNoiseRange(-64, 64);
                sum = sum.plus(sample.times(amp));
                amp *= gain;
                box = box.scale(lacunarity);
            }
            return new OriginalNoiseRange(NoiseUtil.map(sum.lo(), min, max, max - min), NoiseUtil.map(sum.hi(), min, max, max - min));
        }

        private static OriginalNoiseRange cell(OriginalNoiseRange.Box box, int seed, int form) {
            OriginalNoiseRange x = box.x(), z = box.z();
            boolean simplex = form == 0 || form == 3;
            OriginalNoiseRange skew = simplex ? x.plus(z).times(0.36602542F) : OriginalNoiseRange.point(0);
            OriginalNoiseRange sx = x.plus(skew), sz = z.plus(skew);
            if (!sx.finite() || !sz.finite() || Math.max(Math.abs(sx.lo()), Math.abs(sx.hi())) >= (1 << 22)
                || Math.max(Math.abs(sz.lo()), Math.abs(sz.hi())) >= (1 << 22)) return UNKNOWN;
            int left = NoiseUtil.floor(sx.lo()), right = NoiseUtil.floor(sx.hi());
            int top = NoiseUtil.floor(sz.lo()), bottom = NoiseUtil.floor(sz.hi());
            // Corner dot products lie in [-2,2]. The two rounded convex blends fit [-4,4].
            if (right - left > 1 || bottom - top > 1) return simplex ? UNKNOWN : new OriginalNoiseRange(-4, 4);
            OriginalNoiseRange result = null;
            for (int j = top; j <= bottom; j++) {
                for (int i = left; i <= right; i++) {
                    OriginalNoiseRange part = simplex ? simplex(x, z, seed, i, j, form == 3 ? 99.83685F : 79.869484F)
                        : perlin(x, z, seed, i, j, form == 2);
                    result = result == null ? part : result.hull(part);
                }
            }
            return result;
        }

        private static OriginalNoiseRange perlin(OriginalNoiseRange x, OriginalNoiseRange z, int seed, int i, int j, boolean rotated) {
            OriginalNoiseRange dx = x.minus(OriginalNoiseRange.point(i)).clamp(0, 1), dz = z.minus(OriginalNoiseRange.point(j)).clamp(0, 1);
            OriginalNoiseRange dx1 = dx.minus(OriginalNoiseRange.point(1)), dz1 = dz.minus(OriginalNoiseRange.point(1));
            OriginalNoiseRange tx = hermite(dx), tz = hermite(dz);
            OriginalNoiseRange a = lerp(gradient(seed, i, j, dx, dz, rotated), gradient(seed, i + 1, j, dx1, dz, rotated), tx);
            OriginalNoiseRange b = lerp(gradient(seed, i, j + 1, dx, dz1, rotated), gradient(seed, i + 1, j + 1, dx1, dz1, rotated), tx);
            return lerp(a, b, tz);
        }

        // t*t*(3-2*t) for a binary32 argument in [0,1].
        private static OriginalNoiseRange hermite(OriginalNoiseRange t) {
            var direct = t.square().times(OriginalNoiseRange.point(3).minus(t.times(2)));
            if (t.lo() < 0 || t.hi() > 1 || t.lo() == t.hi()) return direct;
            // 2*t is exact. The remaining three roundings, their propagation and binary64 endpoint
            // evaluation contribute less than four ulps at 4 (all intermediates are at most 3).
            double error = 4 * Math.ulp(4.0F);
            double low = t.lo(), high = t.hi();
            return direct.intersect(new OriginalNoiseRange((float) (low * low * (3 - 2 * low) - error),
                (float) (high * high * (3 - 2 * high) + error)));
        }

        private static OriginalNoiseRange gradient(int seed, int i, int j, OriginalNoiseRange x, OriginalNoiseRange z, boolean rotated) {
            var g = rotated ? NoiseUtil.coord2D_24(seed, i, j) : NoiseUtil.coord2D(seed, i, j);
            return x.times(g.x()).plus(z.times(g.y()));
        }

        private static OriginalNoiseRange simplex(OriginalNoiseRange x, OriginalNoiseRange z, int seed, int i, int j, float scale) {
            float unskew = (i + j) * 0.21132487F;
            OriginalNoiseRange dx = x.minus(OriginalNoiseRange.point(i - unskew)), dz = z.minus(OriginalNoiseRange.point(j - unskew));
            OriginalNoiseRange a = corner(dx, dz, seed, i, j);
            OriginalNoiseRange b = null;
            if (dx.hi() > dz.lo()) b = corner(dx.minus(OriginalNoiseRange.point(1)).plus(OriginalNoiseRange.point(0.21132487F)), dz.plus(OriginalNoiseRange.point(0.21132487F)), seed, i + 1, j);
            if (dx.lo() <= dz.hi()) {
                var other = corner(dx.plus(OriginalNoiseRange.point(0.21132487F)), dz.minus(OriginalNoiseRange.point(1)).plus(OriginalNoiseRange.point(0.21132487F)), seed, i, j + 1);
                b = b == null ? other : b.hull(other);
            }
            var c = corner(dx.minus(OriginalNoiseRange.point(1)).plus(OriginalNoiseRange.point(0.42264974F)), dz.minus(OriginalNoiseRange.point(1)).plus(OriginalNoiseRange.point(0.42264974F)), seed, i + 1, j + 1);
            return a.plus(b).plus(c).times(scale);
        }

        private static OriginalNoiseRange corner(OriginalNoiseRange x, OriginalNoiseRange z, int seed, int i, int j) {
            var t = OriginalNoiseRange.point(0.5F).minus(x.square()).minus(z.square()).clamp(0, 0.5F);
            return t.square().square().times(gradient(seed, i, j, x, z, true));
        }
    }
}
