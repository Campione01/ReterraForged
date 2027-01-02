package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/** A tongue of sediment follows each channel. Distances along and across the inlet are in mouth widths. */
final class LakeFan {
    private LakeFan() {}

    static double bed(double along, double across, double width, double level, double old, int x, int z,
                      int seed, LakeBasin basin) {
        if (along <= -1 || along >= 3.7 || Math.abs(across) >= 3.3) return old;
        boolean large = width >= 20;
        double run = large ? 2.55 : 2.15;
        double t = Math.clamp((along + 0.6) / (run + 0.6), 0, 1);
        double flow = t * (2 - t);
        double bend = 0.45 * ShoreCurve.noise(seed, x, z, 1.6 * width) * flow;
        double fine = ShoreCurve.noise(seed + 7, x, z, 0.45 * width);
        double drift = ShoreCurve.noise(seed + 11, x, z, 0.91 * width);
        double cross = across - bend - 0.05 * fine;
        double spread = (large ? 1.64 : 1.03) * t * (0.85 + 0.15 * t) * (1 + 0.11 * drift);
        double left = -spread * (0.94 + 0.18 * flow) + 0.16 * drift * flow;
        double right = spread * (1.16 - 0.25 * flow) + 0.19 * fine * flow;
        double middle = 0.18 * flow * (drift - fine);
        double a = run * (0.82 + 0.15 * ValueNoise.at(seed, 0.3, 1.5));
        double b = run * (0.75 + 0.28 * ValueNoise.at(seed, 2.5, 9.0));
        double wobble = 0.13 * drift + 0.09 * fine;
        double r = 0.55 + 0.51 * flow + wobble;
        double edge = Math.min(distance(along, cross - left, a), distance(along, cross - right, b)) - r;
        edge = Math.min(edge, distance(along, cross - middle, run) - r * 1.07);
        double cover = ShoreCurve.fade(edge, 0.53) * ShoreCurve.fade(-along - 1, 0.58);
        if (cover == 0) return old;
        if (basin != null) basin.fanCover = cover;

        double size = 0.6 + 0.86 * flow;
        double cut = Math.max(arm(along, cross - left, a, size * (large ? 0.17 : 0.22)),
            arm(along, cross - right, b, size * (large ? 0.15 : 0.18)));
        if (large) cut = Math.max(cut, arm(along, cross - middle, run, size * 0.21));
        cut = Math.max(cut, ShoreCurve.fade(along - 0.32, 0.32) * arm(along, across, 0.32, 0.46));
        double depth = 0.75 + 0.25 * drift;
        double thalweg = 4.95 - 2.8 * t * t;
        // Bars emerge only in the lee between two channels. The shallow fringes must still hold a water block.
        double bar = large ? 0.5 * (left + middle) : 0.5 * (left + right);
        double ridge = ShoreCurve.distance(along, cross - bar, 0.98, 0, 1.45, 0);
        double dry = ShoreCurve.fade(ridge - 0.24 - wobble, 0.14);
        double surface = level - depth + 1.14 * dry;
        double target = surface + (level - thalweg - surface) * cut;
        double height = old + cover * (target - old);
        if (height >= level) return height;
        return Math.min(height, Math.floor(level) - 1.0 / 128);
    }

    private static double distance(double along, double across, double reach) {
        return ShoreCurve.distance(along, across, -0.6, 0, reach - 0.42, 0);
    }

    private static double arm(double along, double across, double reach, double half) {
        double distance = ShoreCurve.distance(along, across, -0.6, 0, reach, 0);
        return ShoreCurve.fade(distance - half, half * 0.8);
    }
}
