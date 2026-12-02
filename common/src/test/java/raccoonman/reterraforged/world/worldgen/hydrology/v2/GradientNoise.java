package raccoonman.reterraforged.world.worldgen.hydrology.v2;


/**
 * Deterministic 2D gradient noise and fractal sums built only from + - * / and integer hashing.
 * Octaves are rotated by the 3-4-5 angle (cos 0.8, sin 0.6, exact) to break lattice alignment.
 */
public final class GradientNoise {
    private static final double[] GX = {
        1.0, 0.9238795325112867, 0.7071067811865476, 0.3826834323650898,
        0.0, -0.3826834323650898, -0.7071067811865476, -0.9238795325112867,
        -1.0, -0.9238795325112867, -0.7071067811865476, -0.3826834323650898,
        0.0, 0.3826834323650898, 0.7071067811865476, 0.9238795325112867 };
    private static final double[] GZ = {
        0.0, 0.3826834323650898, 0.7071067811865476, 0.9238795325112867,
        1.0, 0.9238795325112867, 0.7071067811865476, 0.3826834323650898,
        0.0, -0.3826834323650898, -0.7071067811865476, -0.9238795325112867,
        -1.0, -0.9238795325112867, -0.7071067811865476, -0.3826834323650898 };

    private GradientNoise() {
    }

    public static int hash(int x, int z, int seed) {
        int h = seed * 0x27d4eb2d + x * 0x165667b1 + z * 0x61c88647;
        h ^= h >>> 15;
        h *= 0x85ebca6b;
        h ^= h >>> 13;
        h *= 0xc2b2ae35;
        h ^= h >>> 16;
        return h;
    }

    /** Uniform value in [0, 1) from a 32-bit hash. */
    public static double unit(int h) {
        return (h >>> 8) * (1.0 / 16777216.0);
    }

    private static double fade(double t) {
        return t * t * t * (t * (t * 6.0 - 15.0) + 10.0);
    }

    /** Gradient noise in roughly [-1, 1]. */
    public static double noise(double x, double z, int seed) {
        double fx = Math.floor(x);
        double fz = Math.floor(z);
        int ix = (int) fx;
        int iz = (int) fz;
        double tx = x - fx;
        double tz = z - fz;
        double n00 = corner(ix, iz, seed, tx, tz);
        double n10 = corner(ix + 1, iz, seed, tx - 1.0, tz);
        double n01 = corner(ix, iz + 1, seed, tx, tz - 1.0);
        double n11 = corner(ix + 1, iz + 1, seed, tx - 1.0, tz - 1.0);
        double u = fade(tx);
        double v = fade(tz);
        double a = n00 + (n10 - n00) * u;
        double b = n01 + (n11 - n01) * u;
        return 1.4 * (a + (b - a) * v);
    }

    private static double corner(int ix, int iz, int seed, double dx, double dz) {
        int g = hash(ix, iz, seed) & 15;
        return GX[g] * dx + GZ[g] * dz;
    }

    /** Fractal Brownian motion, normalised to roughly [-1, 1]. */
    public static double fbm(double x, double z, int octaves, int seed) {
        double sum = 0.0;
        double amp = 1.0;
        double norm = 0.0;
        for (int o = 0; o < octaves; o++) {
            sum += amp * noise(x, z, seed + o * 1013);
            norm += amp;
            amp *= 0.5;
            double rx = 0.8 * x - 0.6 * z;
            double rz = 0.6 * x + 0.8 * z;
            x = rx * 2.0 + 19.1;
            z = rz * 2.0 - 7.3;
        }
        return sum / norm;
    }

    /** Ridged multifractal in [0, 1]: sharp crests, smooth valleys. */
    public static double ridged(double x, double z, int octaves, int seed) {
        double sum = 0.0;
        double amp = 1.0;
        double norm = 0.0;
        double weight = 1.0;
        for (int o = 0; o < octaves; o++) {
            double n = noise(x, z, seed + o * 7919);
            n = 1.0 - Math.abs(n);
            n = n * n;
            n *= weight;
            weight = Math.min(1.0, Math.max(0.0, n * 1.6));
            sum += amp * n;
            norm += amp;
            amp *= 0.5;
            double rx = 0.8 * x - 0.6 * z;
            double rz = 0.6 * x + 0.8 * z;
            x = rx * 2.0 + 3.7;
            z = rz * 2.0 + 11.9;
        }
        return sum / norm;
    }

    public static double smoothstep(double e0, double e1, double v) {
        double t = (v - e0) / (e1 - e0);
        if (t <= 0.0) return 0.0;
        if (t >= 1.0) return 1.0;
        return t * t * (3.0 - 2.0 * t);
    }
}
