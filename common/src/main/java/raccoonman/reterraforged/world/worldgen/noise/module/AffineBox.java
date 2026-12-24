package raccoonman.reterraforged.world.worldgen.noise.module;

/**
 * The coordinates of one tile, both axes over the same X,Z in [-1,1]. A box belongs to one lane like its
 * {@link AffineWork} and is refilled in place. Every refill is a new box for the remembered nodes of the lane, so the two
 * forms are only to be read from outside.
 */
public final class AffineBox {
    final AffineWork work;
    private final AffineForm x = new AffineForm(), z = new AffineForm();
    private long id;

    /** A box that stays with its owner. Boxes for one evaluation come from {@link AffineWork#box}. */
    public AffineBox(AffineWork work) {
        this.work = work;
        this.unknown();
    }

    public AffineForm x() { return x; }
    public AffineForm z() { return z; }
    public AffineWork work() { return work; }

    /** Differs for any two contents this lane has ever had in a box. */
    long id() {
        return id;
    }

    private AffineBox refilled() {
        this.id = work.nextBox();
        return this;
    }

    public AffineBox unknown() {
        x.unknown();
        z.unknown();
        return refilled();
    }

    public AffineBox set(AffineBox a) {
        x.set(a.x);
        z.set(a.z);
        return refilled();
    }

    /** Unknown on both axes unless both forms are finite. */
    public AffineBox set(AffineForm x, AffineForm z) {
        return x.finite() && z.finite() ? fill(x, z) : unknown();
    }

    /** Both forms as they are, finite or not. */
    AffineBox fill(AffineForm x, AffineForm z) {
        this.x.set(x);
        this.z.set(z);
        return refilled();
    }

    /** The last block on either axis is origin + side - 1, inclusive. */
    public AffineBox blocks(int x, int z, int side) {
        if (side <= 0 || (long) x + side - 1 > Integer.MAX_VALUE || (long) z + side - 1 > Integer.MAX_VALUE) return unknown();
        double d = (side - 1) * 0.5;
        axis(this.x, x, d, true);
        axis(this.z, z, d, false);
        return refilled();
    }

    private static void axis(AffineForm out, int origin, double d, boolean alongX) {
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
        out.axis(m, alongX ? slope : 0, alongX ? 0 : slope, error);
    }

    public AffineBox scale(float k) {
        return scale(k, k);
    }

    AffineBox scale(float kx, float kz) {
        x.times(kx);
        z.times(kz);
        return refilled();
    }

    public boolean finite() {
        return x.finite() && z.finite();
    }

    public boolean within(float k) {
        return x.mag() <= k && z.mag() <= k;
    }
}
