package raccoonman.reterraforged.world.worldgen.hydrology.v2;


import static raccoonman.reterraforged.world.worldgen.hydrology.v2.GradientNoise.fbm;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.GradientNoise.noise;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.GradientNoise.ridged;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.GradientNoise.smoothstep;

/**
 * Synthetic island used before real RTF exports exist: a warped coastline, a mountain belt of ridged noise, a plateau with an
 * escarpment, rolling plains, a few closed bowls and multi-scale roughness that leaves pits at lattice scale. It is a continuous
 * function of world block coordinates, so detail windows at 1 or 2 block spacing sample exactly the same surface.
 */
public final class SyntheticIsland {
    public final int seed;
    public final double seaLevel;
    public final double centerX;
    public final double centerZ;
    public final double radius;

    private static final double[][] BOWLS = {
        // dx, dz from centre, radius, depth
        { 2600, 1900, 420, 16 },
        { -500, 3900, 330, 12 },
        { -3000, 2300, 260, 14 },
        { 3600, -900, 300, 9 },
        { -4200, -1200, 380, 13 },
    };

    public SyntheticIsland(int seed, double seaLevel, double centerX, double centerZ, double radius) {
        this.seed = seed;
        this.seaLevel = seaLevel;
        this.centerX = centerX;
        this.centerZ = centerZ;
        this.radius = radius;
    }

    private double continent(double x, double z) {
        double dx = x - centerX;
        double dz = z - centerZ;
        double wx = 1100.0 * fbm(x / 5000.0, z / 5000.0, 3, seed + 11);
        double wz = 1100.0 * fbm(x / 5000.0 + 31.7, z / 5000.0 - 12.1, 3, seed + 12);
        double px = dx + wx;
        double pz = dz + wz;
        double r = Math.sqrt(px * px + pz * pz) / radius;
        return 1.0 - r + 0.22 * fbm(x / 1700.0, z / 1700.0, 5, seed + 13) + 0.10 * fbm(x / 600.0, z / 600.0, 3, seed + 14);
    }

    private double belt(double x, double z) {
        double dx = x - centerX;
        double dz = z - centerZ;
        double u = 0.6 * dx + 0.8 * dz + 1400.0 + 1300.0 * fbm(x / 3500.0, z / 3500.0, 3, seed + 31);
        double width = 1900.0 + 500.0 * fbm(x / 2500.0 + 7.0, z / 2500.0, 2, seed + 32);
        return smoothstep(width, 0.35 * width, Math.abs(u));
    }

    private double plateauMask(double x, double z) {
        double qx = x - (centerX + 1700.0) + 600.0 * fbm(x / 2000.0 + 5.0, z / 2000.0, 3, seed + 41);
        double qz = z - (centerZ + 3300.0) + 600.0 * fbm(x / 2000.0, z / 2000.0 + 9.0, 3, seed + 42);
        double rq = Math.sqrt(qx * qx + qz * qz) / 1700.0 + 0.10 * fbm(x / 700.0, z / 700.0, 3, seed + 43);
        return smoothstep(1.0, 0.92, rq);
    }

    /** Base elevation in blocks. */
    public double height(double x, double z) {
        double cont = continent(x, z);
        double landT = smoothstep(-0.03, 0.07, cont);
        double inland = smoothstep(0.02, 0.35, cont);
        double inlandMountain = smoothstep(-0.02, 0.18, cont);
        double belt = belt(x, z);
        double plateau = plateauMask(x, z);

        double plains = 5.0 + 14.0 * (0.5 + 0.5 * fbm(x / 900.0, z / 900.0, 4, seed + 21))
            + 5.0 * fbm(x / 260.0, z / 260.0, 3, seed + 22);
        double hillMask = smoothstep(-0.1, 0.5, fbm(x / 1400.0, z / 1400.0, 3, seed + 23));
        double hillCountry = smoothstep(-0.2, 0.4, fbm(x / 3000.0 + 3.0, z / 3000.0, 2, seed + 25));
        double hills = inland * (18.0 + 30.0 * hillCountry) * hillMask * (0.5 + 0.5 * fbm(x / 380.0, z / 380.0, 4, seed + 24));
        double mountains = belt * inlandMountain
            * (22.0 + 140.0 * ridged(x / 1300.0, z / 1300.0, 6, seed + 51) + 12.0 * fbm(x / 300.0, z / 300.0, 3, seed + 52));
        double plateauHeight = plateau * inland * (58.0 + 7.0 * fbm(x / 500.0, z / 500.0, 3, seed + 44));
        double rough = (2.2 + 5.0 * belt + 1.5 * plateau) * fbm(x / 80.0, z / 80.0, 3, seed + 61)
            + 0.9 * noise(x / 19.0, z / 19.0, seed + 62);

        double bowls = 0.0;
        for (double[] b : BOWLS) {
            double bx = (x - centerX - b[0]) / b[2];
            double bz = (z - centerZ - b[1]) / b[2];
            double q = 1.0 + bx * bx + bz * bz;
            bowls -= b[3] / (q * q);
        }
        bowls *= inland;

        double landHeight = 2.0 + plains + hills + mountains + plateauHeight + rough + bowls;
        double seabed = -38.0 + 6.0 * fbm(x / 600.0, z / 600.0, 2, seed + 71);
        double h = seaLevel + seabed * (1.0 - landT) + landHeight * landT;
        if (h > 215.0) {
            double over = h - 215.0;
            h = 215.0 + over / (1.0 + over / 36.0);
        }
        return h;
    }

    /** Climate moisture 0..1, wetter in the west and on the mountain belt. */
    public double moisture(double x, double z) {
        double m = 0.55 - 0.25 * (x - centerX) / radius + 0.25 * fbm(x / 4000.0, z / 4000.0, 3, seed + 81)
            + 0.15 * belt(x, z);
        return Math.max(0.0, Math.min(1.0, m));
    }

    /** Erodibility multiplier 0.3..3: hard cores in the mountain belt, a hard caprock on the plateau. */
    public double erodibility(double x, double z) {
        double t = 0.5 + 0.5 * fbm(x / 2200.0, z / 2200.0, 3, seed + 91);
        double k = 0.35 + 2.4 * t * t;
        k *= 1.0 - 0.45 * belt(x, z);
        double p = plateauMask(x, z);
        k = k * (1.0 - 0.6 * p) + 0.4 * 0.6 * p;
        return Math.max(0.3, Math.min(3.0, k));
    }
}
