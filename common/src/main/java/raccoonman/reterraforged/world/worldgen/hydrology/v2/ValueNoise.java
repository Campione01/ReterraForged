package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/** Deterministic smooth value noise in [0, 1) from an integer hash and smoothstep-weighted bilinear blending (+ - * / only). */
public final class ValueNoise {
    private ValueNoise() {
    }

    private static double corner(int seed, int x, int z) {
        int h = seed * 0x27d4eb2d + x * 0x165667b1 + z * 0x61c88647;
        h ^= h >>> 15;
        h *= 0x85ebca6b;
        h ^= h >>> 13;
        h *= 0xc2b2ae35;
        h ^= h >>> 16;
        return (h >>> 8) * (1.0 / 16777216.0);
    }

    /** Value noise at (x, z) measured in noise cells. */
    public static double at(int seed, double x, double z) {
        double fx = Math.floor(x);
        double fz = Math.floor(z);
        int ix = (int) fx;
        int iz = (int) fz;
        double tx = x - fx;
        double tz = z - fz;
        tx = tx * tx * (3.0 - 2.0 * tx);
        tz = tz * tz * (3.0 - 2.0 * tz);
        double a = corner(seed, ix, iz);
        double b = corner(seed, ix + 1, iz);
        double c = corner(seed, ix, iz + 1);
        double d = corner(seed, ix + 1, iz + 1);
        double top = a + (b - a) * tx;
        double bottom = c + (d - c) * tx;
        return top + (bottom - top) * tz;
    }

    /** One-dimensional value noise along a curve parameter, in [0, 1). */
    public static double along(int seed, double t) {
        return at(seed, t, 0.5);
    }
}
