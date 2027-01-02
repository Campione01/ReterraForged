package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/** The last part of a river, measured along its bends. The flood queue holds the nearest segment until the flood starts. */
final class MouthPlanTrace {
    private static final int STEPS = 18;
    static final double MAX_LENGTH = 8.0;
    static final double BANK_NOISE = 0.10, FLAT_NOISE = 0.14, FLAT_REACH = 0.92;
    private final double[] x = new double[STEPS + 2], z = new double[STEPS + 2], at = new double[STEPS + 2];
    private final double width, flare, spread, outward;
    private int last;
    double left, right, top, bottom;

    MouthPlanTrace(ChannelVectors vectors, int first, int land, int x0, int z0, double width, double length,
                   double flare, double spread, boolean moving) {
        this(vectors, first, land, x0, z0, width, length, flare, spread, moving, 0, 0, 0);
    }

    /** @param seaward blocks by which the line goes straight on beyond the river's end, in the direction {@code outX}, {@code outZ} of length 1 */
    MouthPlanTrace(ChannelVectors vectors, int first, int land, int x0, int z0, double width, double length,
                   double flare, double spread, boolean moving, double seaward, double outX, double outZ) {
        this.width = width;
        this.flare = flare;
        this.spread = spread;
        outward = outward(width, moving);
        int more = seaward > 0 ? 1 : 0;
        if (more > 0) {
            x[0] = x0 + seaward * outX;
            z[0] = z0 + seaward * outZ;
            at[0] = -seaward;
        }
        x[more] = x0;
        z[more] = z0;
        last = more;
        double a = x0, b = z0, way = 0;
        for (int q = land; q >= first && last < STEPS + more; q--) {
            double dx = vectors.x[q] - a, dz = vectors.z[q] - b;
            double step = Math.sqrt(dx * dx + dz * dz);
            if (step == 0) continue;
            while (last < STEPS + more) {
                double end = length * (last - more + 1) / STEPS;
                if (end > way + step && q > first) break;
                double u = Math.min(1, (end - way) / step);
                last++;
                x[last] = a + u * dx;
                z[last] = b + u * dz;
                at[last] = way + u * step;
                if (u == 1) break;
            }
            way += step;
            a = vectors.x[q];
            b = vectors.z[q];
        }
        left = right = x[0];
        top = bottom = z[0];
        for (int k = 1; k <= last; k++) {
            double r = radius(k);
            left = Math.min(left, Math.min(x[k - 1], x[k]) - r);
            top = Math.min(top, Math.min(z[k - 1], z[k]) - r);
            right = Math.max(right, Math.max(x[k - 1], x[k]) + r);
            bottom = Math.max(bottom, Math.max(z[k - 1], z[k]) + r);
        }
    }

    // The bank keeps the old opening, so the outer extreme is the offset plus the positive swing.
    static double outward(double width, boolean moving) {
        return moving ? 2 * RiverEdges.amplitude(width) : 0;
    }

    private double radius(int k) {
        // The outer flat narrows upstream. Two extra blocks read the neighbours of every cut, including diagonals.
        double t = at[k - 1] / at[last] - 1;
        double opening = ShoreCurve.fade(t, 1);
        return width * (0.5 + (flare + BANK_NOISE) * opening
            + (spread + FLAT_NOISE) * ShoreCurve.fade(t, FLAT_REACH)) + swingLimit(opening) + outward * opening + 2;
    }

    void trace(int x0, int z0, int stride, int[] queue) {
        for (int k = 1; k <= last; k++) {
            double ax = x[k - 1], az = z[k - 1], bx = x[k], bz = z[k], r = radius(k);
            if (ax == bx && az == bz) continue;
            int first = (int) Math.ceil(Math.min(ax, bx) - r), end = (int) Math.floor(Math.max(ax, bx) + r);
            int top = (int) Math.ceil(Math.min(az, bz) - r), bottom = (int) Math.floor(Math.max(az, bz) + r);
            for (int j = top; j <= bottom; j++) {
                int i = (j - z0) * stride + first - x0;
                for (int p = first; p <= end; p++, i++) {
                    double distance = ShoreCurve.distance(p, j, ax, az, bx, bz);
                    if (distance > r) continue;
                    int entry = (int) Math.round(distance * 1024) << 8 | k;
                    if (queue[i] == 0 || entry < queue[i]) queue[i] = entry;
                }
            }
        }
    }

    private double swingLimit(double opening) {
        // The inner flank stays outside the river. The outer bound still increases all the way to the coast.
        return Math.min(18, width * (flare - BANK_NOISE)) * opening * (1 - opening);
    }

    double along(double t) { return -t * at[last]; }

    /** Blocks beside the line, positive on the right looking down the river. */
    double beside(int entry, int px, int pz) {
        int k = entry & 255;
        // The trace runs inland, opposite to the flow.
        double hand = (z[k] - z[k - 1]) * (px - x[k - 1]) - (x[k] - x[k - 1]) * (pz - z[k - 1]);
        return Math.copySign((entry >>> 8) / 1024.0, hand);
    }

    /** Blocks by which the opening as a whole lies off the line. */
    double shift(double t, double opening, double drift) {
        double turn = 1 - 2 * ShoreCurve.fade(t - 0.67, 0.5);
        return Math.copySign(swingLimit(opening), drift) * turn;
    }

    double half(double opening, double wave) { return width * (0.5 + (flare + BANK_NOISE * wave) * opening); }

    double flat(double t, double wave) { return width * (spread + FLAT_NOISE * wave) * ShoreCurve.fade(t - 1, FLAT_REACH); }

    /** Share of the way inland along the river's own part, below 0 beyond its end. */
    double inland(int entry, int px, int pz) {
        int k = entry & 255;
        double ax = x[k - 1], az = z[k - 1], dx = x[k] - ax, dz = z[k] - az;
        double t = Math.clamp(((px - ax) * dx + (pz - az) * dz) / (dx * dx + dz * dz), 0, 1);
        return (at[k - 1] + t * (at[k] - at[k - 1])) / at[last];
    }
}
