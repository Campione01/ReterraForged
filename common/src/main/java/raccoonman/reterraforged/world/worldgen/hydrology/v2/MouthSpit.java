package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/** The shore has its own normal. A river entering the sea obliquely need not have a crooked coast. */
final class MouthSpit {
    private static final int STEP = 16, STEPS = 7;
    private static final double STRAIGHT = 0.95;
    static final double DEPTH = 5, FAR_SIDE = 0.65;

    private MouthSpit() {}

    interface Ground {
        double height(double x, double z);
    }

    static MouthPlan.Coast survey(MouthPlan.Coast outlet, Ground ground, double width) {
        double nx = 0, nz = 0;
        for (int i = 0; i < 16; i++) {
            double angle = i * (Math.PI / 8);
            double x = StrictMath.cos(angle), z = StrictMath.sin(angle);
            double h = ground.height(outlet.x() + 2 * STEP * x, outlet.z() + 2 * STEP * z);
            if (!Double.isFinite(h)) return null;
            double side = h < 0 ? 1 : -1;
            nx += side * x;
            nz += side * z;
        }
        double norm = Math.hypot(nx, nz);
        if (norm < 1) return null;
        nx /= norm;
        nz /= norm;
        double length = 0, rise = 0;
        for (int hand = -1; hand <= 1; hand += 2) {
            double last = 0;
            for (int i = 1; i <= STEPS; i++) {
                double s = hand * i * STEP;
                double at = crossing(ground, outlet.x() - nz * s, outlet.z() + nx * s, nx, nz, last);
                if (!Double.isFinite(at)) return null;
                length += Math.hypot(STEP, at - last);
                last = at;
            }
            rise += hand * last;
        }
        double span = 2 * STEPS * STEP, chord = Math.hypot(span, rise);
        if (chord > 280 || chord < STRAIGHT * length) return null;
        double dx = (span * nx + rise * nz) / chord, dz = (span * nz - rise * nx) / chord;
        for (int i = -1; i <= 1; i++) {
            double s = i * 0.6 * width;
            double x = outlet.x() - s * dz, z = outlet.z() + s * dx;
            for (double d = 0.75 * width; d <= 1.5 * width; d *= 2) {
                double h = ground.height(x + d * dx, z + d * dz);
                if (!(h < 0 && h >= -DEPTH)) return null;
            }
        }
        return new MouthPlan.Coast(outlet.x(), outlet.z(), dx, dz, outlet.landVertex());
    }

    /** Follow the nearest crossing. A missing coast must not be replaced by a straight segment. */
    private static double crossing(Ground ground, double x, double z, double dx, double dz, double at) {
        double h = ground.height(x + dx * at, z + dz * at);
        if (!Double.isFinite(h)) return Double.NaN;
        double step = h < 0 ? -8 : 8;
        for (int i = 0; i < 4; i++) {
            double next = at + step;
            double end = ground.height(x + dx * next, z + dz * next);
            if (!Double.isFinite(end)) return Double.NaN;
            if ((end < 0) != (h < 0)) {
                for (int j = 0; j < 5; j++) {
                    double mid = (at + next) * 0.5;
                    double level = ground.height(x + dx * mid, z + dz * mid);
                    if (!Double.isFinite(level)) return Double.NaN;
                    if ((level < 0) == (h < 0)) at = mid;
                    else next = mid;
                }
                return (at + next) * 0.5;
            }
            at = next;
        }
        return Double.NaN;
    }

    static double half(double width, double wave) {
        return Math.clamp(0.18 * width, 3.4, 6.6) + 0.3 * wave;
    }

    /** Distance along the shore in river widths, positive towards the supplying bank. */
    static double crest(double d, double old, double width, double wind) {
        double hook = ShoreCurve.fade(d - 1.74, 1.2);
        double turn = ShoreCurve.fade(d - 0.45, 0.65);
        double root = ShoreCurve.fade(2.10 - d, 2.10);
        return (1 - hook) * old + width * (0.69 + 0.84 * hook - 0.12 * turn - 0.95 * root + 0.035 * wind);
    }
}
