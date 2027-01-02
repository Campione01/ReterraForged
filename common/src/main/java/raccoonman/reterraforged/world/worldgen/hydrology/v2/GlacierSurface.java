package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.GlacierPlan.Valley;

/** Continuous lower and upper boundaries. A fracture can only open into ice under tension. */
public final class GlacierSurface {
    private final Valley valley;
    private final int seed;
    private final double crevasses;

    public GlacierSurface(Valley valley, int seed, double crevasses) {
        this.valley = valley;
        this.seed = seed;
        this.crevasses = crevasses;
    }

    public static final class Column {
        public double bed, roof, fracture;
    }

    /** Before the survey, even an arbitrarily low floor cannot expose a full block
     * at thickness 2.125 or less. (2.125 * 1.18 + 2.55) * smoothstep(1.625 / 6) < 0.92.
     * The fracture only lowers that bound. Coordinates are interior to the cubic grid. */
    boolean needsFloor(int dx, int dz) {
        double u = dx / (double) valley.step(), v = dz / (double) valley.step();
        return value(valley.roof(), u, v) - value(valley.bed(), u, v) > 2.125;
    }

    /** The ground includes the actual cut at this column. Exposed stone can split a tongue. */
    public void sample(int x, int z, double ground, Column out) {
        out.bed = ground;
        out.roof = ground;
        out.fracture = 0;
        double step = valley.step();
        double u = (x - valley.x()) / step, v = (z - valley.z()) / step;
        if (u < 1 || v < 1 || u >= valley.width() - 2 || v >= valley.height() - 2) return;
        double roof = value(valley.roof(), u, v);
        double h = roof - value(valley.bed(), u, v);
        if (h <= 0.5) return;
        double margin = ShoreCurve.fade(0.5 - h, 6);
        double rise = Math.min(h * 1.18, roof - ground);
        if (rise <= 0) return;
        double grain = 1.8 * ShoreCurve.noise(seed + 81, x, z, 23) + 0.75 * ShoreCurve.noise(seed + 82, x, z, 7);
        double height = Math.max(0, (rise + grain) * margin);
        if (height > 4 && crevasses > 0) {
            int i = (int) v * valley.width() + (int) u;
            double east = gradient(i, 1, u, v), south = gradient(i, valley.width(), u, v);
            double grade = Math.hypot(east, south);
            if (grade < 0.14) {
                out.roof = ground + height;
                return;
            }
            double strain = strain(u, v, grade, east / grade, south / grade, h);
            if (strain > 0) {
                double crack = opening(x, z, strain);
                out.fracture = Math.min(height - 2, crack * (3 + 0.55 * height));
            }
        }
        out.roof = ground + height - out.fracture;
    }

    /** The strain at a place, 0 to 1, by which its fractures open. Whether they are switched on makes no difference. */
    double tension(double x, double z) {
        double u = (x - valley.x()) / valley.step(), v = (z - valley.z()) / valley.step();
        if (!(u >= 3 && v >= 3 && u < valley.width() - 4 && v < valley.height() - 4)) return 0;
        int i = (int) v * valley.width() + (int) u;
        double east = gradient(i, 1, u, v), south = gradient(i, valley.width(), u, v);
        double grade = Math.hypot(east, south);
        if (grade < 0.14) return 0;
        return strain(u, v, grade, east / grade, south / grade, value(valley.roof(), u, v) - value(valley.bed(), u, v));
    }

    private double gradient(int i, int d, double x, double z) {
        return gradient(valley, valley.roof(), i, d, x, z);
    }

    static double rockGrade(Valley valley, int dx, int dz) {
        double u = Math.clamp((double) dx / valley.step(), 1, valley.width() - 3);
        double v = Math.clamp((double) dz / valley.step(), 1, valley.height() - 3);
        int i = (int) v * valley.width() + (int) u;
        return Math.hypot(gradient(valley, valley.rock(), i, 1, u, v),
            gradient(valley, valley.rock(), i, valley.width(), u, v));
    }

    private static double gradient(Valley valley, float[] f, int i, int d, double x, double z) {
        int j = i + valley.width();
        double a = f[i + d] - f[i - d], b = f[i + 1 + d] - f[i + 1 - d];
        double c = f[j + d] - f[j - d], e = f[j + 1 + d] - f[j + 1 - d];
        double t = x - Math.floor(x);
        return ((a + (b - a) * t) * (1 + Math.floor(z) - z)
            + (c + (e - c) * t) * (z - Math.floor(z))) / (2 * valley.step());
    }

    private double strain(double u, double v, double grade, double east, double south, double h) {
        if (u < 3 || v < 3 || u >= valley.width() - 4 || v >= valley.height() - 4) return 0;
        float[] roof = valley.roof();
        double before = value(roof, u + 1.8 * east, v + 1.8 * south);
        double here = value(roof, u, v);
        double after = value(roof, u - 1.8 * east, v - 1.8 * south);
        double stretch = (2 * here - before - after) / (1.8 * valley.step());
        double left = value(roof, u + south, v - east), right = value(roof, u - south, v + east);
        double shear = Math.abs(left + right - 2 * here) / valley.step() * (1 - Math.min(h / 36, 1));
        // The outside lengthens where the downhill direction turns towards the thicker ice.
        double thick = left - value(valley.bed(), u + south, v - east)
            - (right - value(valley.bed(), u - south, v + east));
        double bend = crossSlope(u + east, v + south, east, south) - crossSlope(u - east, v - south, east, south);
        double outside = Math.max(0, Math.clamp(thick / 12, -1, 1) * bend);
        return ShoreCurve.fade(0.14 - grade, 0.3) * ShoreCurve.fade(0.055 - stretch - shear * 0.7 - outside * 0.6, 0.29);
    }

    private double crossSlope(double u, double v, double east, double south) {
        float[] roof = valley.roof();
        return (value(roof, u + south, v - east) - value(roof, u - south, v + east)) / (2 * valley.step());
    }

    private double opening(int x, int z, double strain) {
        double widest = 0;
        int bx = Math.floorDiv(x, 22), bz = Math.floorDiv(z, 22);
        double kink = 1.55 * ShoreCurve.noise(seed + 52, x, z, 9) + 0.65 * ShoreCurve.noise(seed + 53, x, z, 4);
        for (int dz = bz - 2; dz <= bz + 2; dz++) {
            for (int dx = bx - 2; dx <= bx + 2; dx++) {
                if (ValueNoise.corner(seed + 44, dx, dz) > crevasses * (0.45 + strain)) continue;
                double a = x - 22 * (dx + ValueNoise.corner(seed + 45, dx, dz));
                double b = z - 22 * (dz + ValueNoise.corner(seed + 46, dx, dz));
                if (a * a + b * b > 43 * 43) continue;
                double u = (x - a - valley.x()) / valley.step(), v = (z - b - valley.z()) / valley.step();
                if (u < 1 || v < 1 || u >= valley.width() - 2 || v >= valley.height() - 2) continue;
                int i = (int) u + (int) v * valley.width();
                double east = gradient(i, 1, u, v), south = gradient(i, valley.width(), u, v);
                double grade = Math.hypot(east, south);
                if (grade < 0.14) continue;
                east /= grade;
                south /= grade;
                double skew = ValueNoise.corner(seed + 47, dx, dz) - 0.5;
                double along = b * east - a * south;
                double size = ValueNoise.corner(seed + 48, dx, dz);
                double tip = Math.abs(along) / (4 + 33 * size * size);
                if (tip >= 1) continue;
                double across = a * east + b * south + skew * along + kink + 3 * tip * tip;
                double width = 0.8 + 3 * ValueNoise.corner(seed + 49, dx, dz) * strain;
                double edge = width * (1 - tip * tip);
                double slit = Math.abs(across);
                if (tip > 0.43 && skew > 0.17) slit = Math.min(slit, Math.abs(across - (tip - 0.43) * 8) + 0.5);
                widest = Math.max(widest, strain * (edge - slit) / width);
            }
        }
        return widest;
    }

    private double value(float[] field, double x, double z) {
        int i = (int) x + valley.width() * (int) z;
        double u = x - (int) x, v = z - (int) z;
        int w = valley.width();
        return cubic(row(field, i - w, u), row(field, i, u), row(field, i + w, u), row(field, i + 2 * w, u), v);
    }

    private static double row(float[] f, int i, double t) {
        return cubic(f[i - 1], f[i], f[i + 1], f[i + 2], t);
    }

    private static double cubic(double a, double b, double c, double d, double t) {
        double s = 1 - t;
        return (a * s * s * s + b * (4 - 6 * t * t + 3 * t * t * t)
            + c * (4 - 6 * s * s + 3 * s * s * s) + d * t * t * t) / 6;
    }
}
