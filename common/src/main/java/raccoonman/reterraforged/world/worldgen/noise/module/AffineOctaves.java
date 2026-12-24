package raccoonman.reterraforged.world.worldgen.noise.module;

import raccoonman.reterraforged.world.worldgen.noise.NoiseUtil;

/** The octave loops of {@link AffineNoise} over the scratch forms of one lane. */
final class AffineOctaves {
    // Cauchy-Schwarz on the four nonnegative interpolation weights gives
    // E(dx^2) = x^2 + (1-2x)h(x) <= x(1-x) <= 1/4, likewise dz.
    // Both interpolants push x away from 1/2. Gradient norms are at most
    // sqrt(2) on the grid and 1.000001 when rotated. Include both rounded lerps.
    static final float ROT = 0.7072F, GRID = 1.0001F;
    /** Largest coordinate, in lattice cells, at which an octave is bounded. */
    static final float MAX_LATTICE = 1 << 20;

    private final FastBernstein bernstein = new FastBernstein();
    private final AffineForm x = new AffineForm(), z = new AffineForm(), sample = new AffineForm();
    private final AffineForm signal = new AffineForm(), weight = new AffineForm();
    // Only for simplex().
    private final AffineForm dx = new AffineForm(), dz = new AffineForm(), px = new AffineForm(), pz = new AffineForm();
    private final AffineForm piece = new AffineForm(), middle = new AffineForm(), corner = new AffineForm();

    static boolean within(AffineForm x, AffineForm z) {
        return x.mag() <= MAX_LATTICE && z.mag() <= MAX_LATTICE;
    }

    /** Whether an octave sum with these parameters has a finite certificate at all. */
    static boolean summable(int count, float gain, float min, float max) {
        return max > min && Float.isFinite(max - min) && count >= 1 && count <= 16 && Math.abs(gain) <= 16;
    }

    /** Forms 0/3 are Simplex/Simplex2, 1/2 are cubic Perlin/Perlin2, 4/5 are their quintic equivalents. */
    AffineForm sum(AffineBox box, int seed, float frequency, int count, float lacunarity, float gain,
                   float min, float max, int form, AffineForm out) {
        if (!summable(count, gain, min, max)) return out.unknown();
        this.enter(box, frequency);
        float amp = form == 0 || form == 3 ? 1 : gain;
        out.point(0);
        for (int i = 0; i < count; i++) {
            if (!within(x, z)) return out.unknown();
            this.octave(x, z, seed + i, form);
            out.plus(sample.times(amp));
            if (i + 1 < count) {
                x.times(lacunarity);
                z.times(lacunarity);
            }
            amp *= gain;
        }
        return out.map(min, max, max - min);
    }

    /** The sums of two cubic nodes that differ in nothing but their seeds, such as the two axes of a domain warp. */
    void axes(AffineBox box, int seedX, int seedZ, float frequency, int count, float lacunarity, float gain,
              float min, float max, int form, AffineForm outX, AffineForm outZ) {
        this.enter(box, frequency);
        float amp = gain, range = max - min;
        outX.point(0);
        outZ.point(0);
        for (int i = 0; i < count; i++) {
            if (!within(x, z)) {
                outX.unknown();
                outZ.unknown();
                return;
            }
            this.pair(x, z, seedX + i, seedZ + i, form, amp, outX, outZ);
            if (i + 1 < count) {
                x.times(lacunarity);
                z.times(lacunarity);
            }
            amp *= gain;
        }
        outX.map(min, max, range);
        outZ.map(min, max, range);
    }

    private void enter(AffineBox box, float frequency) {
        x.set(box.x()).times(frequency);
        z.set(box.z()).times(frequency);
    }

    /** One octave of two cubic axes at the same coordinates. */
    void pair(AffineForm atX, AffineForm atZ, int seedX, int seedZ, int form, float amp, AffineForm sumX, AffineForm sumZ) {
        this.cell(atX, atZ, seedX, form, false);
        sumX.plus(sample.times(amp));
        this.cell(atX, atZ, seedZ, form, true);
        sumZ.plus(sample.times(amp));
    }

    private void octave(AffineForm x, AffineForm z, int seed, int form) {
        if (form == 0 || form == 3) this.simplex(x, z, seed, form == 3 ? 99.83685F : 79.869484F, sample);
        else this.cell(x, z, seed, form, false);
    }

    private void cell(AffineForm x, AffineForm z, int seed, int form, boolean sameAxes) {
        boolean rotated = form == 2 || form == 5;
        if (x.rad() >= 0.5 || z.rad() >= 0.5) {
            float limit = rotated ? ROT : GRID;
            sample.range(-limit, limit);
        } else {
            bernstein.bound(x, z, seed, rotated, form >= 4, sameAxes, sample);
        }
    }

    /** The arguments are those of a checked node. Form 3 is a Simplex2 ridge, the others are Perlin ridges. */
    AffineForm ridge(AffineBox box, int seed, float frequency, int count, float lacunarity, float gain, float[] spectral,
                     float min, float max, int form, AffineForm out) {
        this.enter(box, frequency);
        out.point(0);
        weight.point(1);
        float amp = 2;
        for (int i = 0; i < count; i++) {
            if (!within(x, z) || !(Math.abs(spectral[i]) <= 16)) return out.unknown();
            this.octave(x, z, seed + i, form);
            if (!sample.finite()) return out.unknown();
            signal.set(sample.abs()).subtractFrom(1).square().times(weight).nonnegative();
            if (!signal.finite()) return out.unknown();
            if (i + 1 < count) {
                weight.set(signal).times(amp).clamp(0, 1);
                x.times(lacunarity);
                z.times(lacunarity);
                amp *= gain;
            }
            out.plus(signal.times(spectral[i]));
        }
        return out.map(min, max, max - min);
    }

    private void simplex(AffineForm x, AffineForm z, int seed, float scale, AffineForm out) {
        var skew = px.set(x).plus(z).times(0.36602542F);
        pz.set(x).plus(skew);
        int left = NoiseUtil.floor(pz.lo()), right = NoiseUtil.floor(pz.hi());
        pz.set(z).plus(skew);
        int top = NoiseUtil.floor(pz.lo()), bottom = NoiseUtil.floor(pz.hi());
        // Each compact corner <= 1.000001*max q*(1/2-q^2)^4 < .0093.
        if (right - left > 1 || bottom - top > 1) {
            out.range(-0.028F, 0.028F).times(scale);
            return;
        }
        out.unknown();
        for (int j = top; j <= bottom; j++) {
            for (int i = left; i <= right; i++) {
                float shift = (i + j) * 0.21132487F;
                dx.set(x).minus(i - shift);
                dz.set(z).minus(j - shift);
                corner(dx, dz, seed, i, j, piece);
                float s = 0.21132487F, twice = 0.42264974F;
                boolean below = dx.hi() > dz.lo();
                if (below) corner(px.set(dx).minus(1).plus(s), pz.set(dz).plus(s), seed, i + 1, j, middle);
                if (dx.lo() <= dz.hi()) {
                    corner(px.set(dx).plus(s), pz.set(dz).minus(1).plus(s), seed, i, j + 1, corner);
                    if (below) middle.hull(corner);
                    else middle.set(corner);
                }
                corner(px.set(dx).minus(1).plus(twice), pz.set(dz).minus(1).plus(twice), seed, i + 1, j + 1, corner);
                piece.plus(middle).plus(corner).times(scale);
                if (i == left && j == top) out.set(piece);
                else out.hull(piece);
            }
        }
    }

    private static void corner(AffineForm x, AffineForm z, int seed, int i, int j, AffineForm out) {
        double a = x.c, b = z.c, rx = x.rad(), rz = z.rad();
        double l = Math.max(0, Math.abs(a) - rx), d = Math.max(0, Math.abs(b) - rz);
        double tmax = 0.5 - l * l - d * d;
        if (tmax < -0x1p-19) {
            out.point(0);
            return;
        }
        if (rx + rz > 0.25) {
            out.range(-0.0093F, 0.0093F);
            return;
        }
        var g = NoiseUtil.coord2D_24(seed, i, j);
        double y = a * g.x() + b * g.y(), t = Math.max(0, 0.5 - a * a - b * b), t3 = t * t * t, t4 = t3 * t;
        double px = t4 * g.x() - 8 * t3 * a * y, pz = t4 * g.y() - 8 * t3 * b * y;
        // f=(1/2-|p|^2)_+^4(g.p) is C2 including the support boundary.
        // ||H|| <= ||g|| (24 t^3 |p| + 48 t^2 |p|^3).
        double q = Math.min(0.708, Math.hypot(x.mag(), z.mag())), m = Math.max(0, tmax);
        double error = 1.00001 * (12 * m + 24 * q * q) * m * m * q * (rx * rx + rz * rz);
        // At |coordinate|<=1, <=6u in t and |d(t^4)/dt|<=.501, |g.p|<=1
        // on support. 16u also covers dots, squares, output and double arithmetic.
        out.fit(t4 * y, px * x.u + pz * z.u, px * x.v + pz * z.v, error + Math.abs(px) * x.r + Math.abs(pz) * z.r + 0x1p-20);
        if (out.lo() < -0.0093F || out.hi() > 0.0093F) out.intersect(-0.0093F, 0.0093F);
    }
}
