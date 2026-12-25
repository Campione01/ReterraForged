package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/** Smooth noise for the ground of a delta: a cubic B-spline over random numbers on a lattice, so without edges and directions. */
final class DeltaNoise {
    /** Blocks between two random numbers per block of wavelength. */
    private static final double SPACING = 0.385;
    /** Brings the spread of the noise to 0.55, so that it stays mostly within -1 and 1. */
    static final double GAIN = 2.0;

    private DeltaNoise() {}

    /** Greatest change of such noise per block along x or z. */
    static double steepest(double wave, double weight) { return 2 * GAIN * weight / (SPACING * wave); }

    /**
     * Adds noise at n x n points.
     *
     * @param out    row by row
     * @param x0     first point, blocks
     * @param step   blocks between the points
     * @param wave   wavelength, blocks
     */
    static void add(float[] out, double x0, double z0, double step, int n, long seed, double wave, double weight) {
        double spacing = SPACING * wave;
        int left = (int) Math.floor(x0 / spacing) - 1, top = (int) Math.floor(z0 / spacing) - 1;
        int across = (int) Math.floor((x0 + (n - 1) * step) / spacing) + 3 - left;
        int down = (int) Math.floor((z0 + (n - 1) * step) / spacing) + 3 - top;
        double[] values = new double[across * down];
        for (int j = 0, at = 0; j < down; j++) {
            for (int i = 0; i < across; i++, at++) values[at] = value(seed, left + i, top + j);
        }
        double[] rows = new double[n * down], w = new double[4];
        for (int i = 0; i < n; i++) {
            double u = (x0 + i * step) / spacing;
            int from = (int) Math.floor(u);
            CubicBSpline.weights(u - from, w);
            for (int j = 0; j < down; j++) {
                int at = j * across + from - 1 - left;
                rows[j * n + i] = w[0] * values[at] + w[1] * values[at + 1] + w[2] * values[at + 2] + w[3] * values[at + 3];
            }
        }
        for (int j = 0, at = 0; j < n; j++) {
            double v = (z0 + j * step) / spacing;
            int from = (int) Math.floor(v);
            CubicBSpline.weights(v - from, w);
            int row = (from - 1 - top) * n;
            for (int i = 0; i < n; i++, at++) {
                out[at] += (float) (GAIN * weight * (w[0] * rows[row + i] + w[1] * rows[row + n + i] + w[2] * rows[row + 2 * n + i]
                    + w[3] * rows[row + 3 * n + i]));
            }
        }
    }

    /** From -1 to 1. */
    private static double value(long seed, int x, int z) {
        return (mix(seed ^ x * 0x9e3779b97f4a7c15L ^ z * 0xc2b2ae3d27d4eb4fL) >> 11) * 0x1.0p-52;
    }

    /** Spreads the bits of a number (SplitMix64). */
    static long mix(long value) {
        long v = (value ^ value >>> 30) * 0xbf58476d1ce4e5b9L;
        v = (v ^ v >>> 27) * 0x94d049bb133111ebL;
        return v ^ v >>> 31;
    }
}
