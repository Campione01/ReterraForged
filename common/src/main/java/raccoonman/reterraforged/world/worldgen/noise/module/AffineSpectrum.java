package raccoonman.reterraforged.world.worldgen.noise.module;

import raccoonman.reterraforged.world.worldgen.noise.function.Interpolation;

/** The two coast Perlin2 nodes share coordinates and rounded amplitudes within one tile. Belongs to one lane. */
public final class AffineSpectrum {
    private final AffineForm atX = new AffineForm(), atZ = new AffineForm();
    private final AffineForm sumX = new AffineForm(), sumZ = new AffineForm();
    private AffineBox blocks;
    private Perlin2 a, b;
    private float amp, strength;
    public int done;

    /** The box is read again by extend(). */
    public void begin(AffineBox blocks, Perlin2 a, Perlin2 b, float strength) {
        this.blocks = blocks;
        this.a = a;
        this.b = b;
        this.strength = strength;
        sumX.point(0);
        sumZ.point(0);
        done = 0;
        amp = a.gain();
        atX.set(blocks.x()).times(a.frequency());
        atZ.set(blocks.z()).times(a.frequency());
    }

    public int left() {
        return a.octaves() - done;
    }

    /** Fills out with the blocks moved by the first count octaves and a bound of the others. */
    public AffineBox extend(int count, AffineBox out) {
        if (count < done || count > a.octaves() || a.octaves() < 1 || a.octaves() > 16
                || a.octaves() != b.octaves() || a.frequency() != b.frequency() || a.gain() != b.gain()
                || !(Math.abs(a.gain()) <= 16) || a.lacunarity() != b.lacunarity()
                || a.interpolation() != Interpolation.CURVE3 || b.interpolation() != Interpolation.CURVE3)
            return out.unknown();
        var work = blocks.work;
        while (done < count) {
            if (!AffineOctaves.within(atX, atZ)) return out.unknown();
            work.octaves.pair(atX, atZ, a.seed() + done, b.seed() + done, 2, amp, sumX, sumZ);
            done++;
            if (left() > 0) {
                amp *= a.gain();
                atX.times(a.lacunarity());
                atZ.times(a.lacunarity());
            }
        }
        long mark = work.mark();
        AffineForm x = work.form().set(sumX), z = work.form().set(sumZ);
        if (left() > 0) {
            double tail = 0;
            float k = amp;
            AffineForm futureX = work.form().set(atX), futureZ = work.form().set(atZ);
            for (int i = done; i < a.octaves(); i++) {
                if (!AffineOctaves.within(futureX, futureZ)) {
                    work.release(mark);
                    return out.unknown();
                }
                tail += Math.abs((double) k) * AffineOctaves.ROT;
                if (i + 1 < a.octaves()) {
                    futureX.times(a.lacunarity());
                    futureZ.times(a.lacunarity());
                }
                k *= a.gain();
            }
            // Up to 16 products and 16 adds have gamma(32) < 2^-18.
            double pad = tail + 0x1p-18 * (Math.max(x.mag(), z.mag()) + tail) + 64 * Float.MIN_VALUE;
            x.widen(pad);
            z.widen(pad);
        }
        x.map(a.min(), a.max(), a.max() - a.min()).minus(0.5F).times(strength).plus(blocks.x());
        z.map(b.min(), b.max(), b.max() - b.min()).minus(0.5F).times(strength).plus(blocks.z());
        out.fill(x, z);
        work.release(mark);
        return out;
    }
}
