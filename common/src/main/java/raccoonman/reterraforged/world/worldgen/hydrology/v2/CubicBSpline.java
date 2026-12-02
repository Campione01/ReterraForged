package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/** Uniform cubic B-spline evaluation of a lattice raster: C2, weights non-negative, so no overshoot. Indices clamp at the border. */
public final class CubicBSpline {
    private CubicBSpline() {
    }

    /** Samples at fractional lattice coordinates (u along x, v along z). */
    public static double sample(float[] grid, int width, int height, double u, double v) {
        int iu = (int) Math.floor(u);
        int iv = (int) Math.floor(v);
        double tu = u - iu;
        double tv = v - iv;
        double[] wu = weights(tu);
        double[] wv = weights(tv);
        double sum = 0.0;
        for (int b = 0; b < 4; b++) {
            int z = Math.max(0, Math.min(height - 1, iv - 1 + b));
            double row = 0.0;
            int base = z * width;
            for (int a = 0; a < 4; a++) {
                int x = Math.max(0, Math.min(width - 1, iu - 1 + a));
                row += wu[a] * grid[base + x];
            }
            sum += wv[b] * row;
        }
        return sum;
    }

    /** Writes the four weights for fraction t into out[0..3] (no allocation). */
    public static void weights(double t, double[] out) {
        double t2 = t * t;
        double t3 = t2 * t;
        double s = 1.0 - t;
        out[0] = s * s * s / 6.0;
        out[1] = (3.0 * t3 - 6.0 * t2 + 4.0) / 6.0;
        out[2] = (-3.0 * t3 + 3.0 * t2 + 3.0 * t + 1.0) / 6.0;
        out[3] = t3 / 6.0;
    }

    static double[] weights(double t) {
        double t2 = t * t;
        double t3 = t2 * t;
        double s = 1.0 - t;
        return new double[] {
            s * s * s / 6.0,
            (3.0 * t3 - 6.0 * t2 + 4.0) / 6.0,
            (-3.0 * t3 + 3.0 * t2 + 3.0 * t + 1.0) / 6.0,
            t3 / 6.0 };
    }
}
