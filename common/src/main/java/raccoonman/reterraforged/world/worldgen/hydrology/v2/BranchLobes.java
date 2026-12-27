package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChannelNetwork.Stream;

/** Detect a circular reach using the circle through its start, half-way station and end. */
final class BranchLobes {
    private static final double WINDOW = 12;

    private BranchLobes() {}

    static boolean varied(Stream arm, double[] widths) {
        int n = arm.mouthVertex;
        widths[0] = 0;
        for (int i = 1; i <= n; i++) {
            double ds = Math.hypot(arm.x[i] - arm.x[i - 1], arm.z[i] - arm.z[i - 1]);
            widths[i] = widths[i - 1] + 2 * ds / (arm.width[i - 1] + arm.width[i]);
        }
        double last = widths[n] - WINDOW;
        if (last < 0) return true;
        // Slide the window in eighths of a width and also check both pins and every station.
        for (double from = 0; from < last; from += 0.125) {
            if (!swings(arm, widths, from)) return false;
        }
        for (int i = 0; i <= n; i++) {
            if (widths[i] <= last && !swings(arm, widths, widths[i])) return false;
            if (widths[i] >= WINDOW && !swings(arm, widths, widths[i] - WINDOW)) return false;
        }
        return true;
    }

    private static boolean swings(Stream arm, double[] widths, double at) {
        double mid = at + WINDOW * 0.5, end = at + WINDOW;
        double x = ChannelNetwork.valueAt(arm.x, widths, at), z = ChannelNetwork.valueAt(arm.z, widths, at);
        double bx = ChannelNetwork.valueAt(arm.x, widths, mid) - x;
        double bz = ChannelNetwork.valueAt(arm.z, widths, mid) - z;
        double cx = ChannelNetwork.valueAt(arm.x, widths, end) - x;
        double cz = ChannelNetwork.valueAt(arm.z, widths, end) - z;
        double b2 = bx * bx + bz * bz, c2 = cx * cx + cz * cz;
        // Scale centre and radius by the determinant. The collinear limit is distance to the chord.
        double scale = 2 * (bx * cz - bz * cx);
        double u = b2 * cz - c2 * bz, v = c2 * bx - b2 * cx;
        double radius = Math.hypot(u, v);
        for (int k = ChannelNetwork.atOrBefore(widths, at) + 1; k < widths.length && widths[k] < end; k++) {
            double dx = arm.x[k] - x, dz = arm.z[k] - z;
            double px = scale * dx - u, pz = scale * dz - v;
            double diff = Math.abs(scale * (dx * dx + dz * dz) - 2 * (dx * u + dz * v));
            if (diff >= 0.5 * arm.width[k] * (radius + Math.sqrt(px * px + pz * pz))) return true;
        }
        return false;
    }

    /** Vary heading in units of local width, easing the turn where the original line is already tight. */
    static void draw(Stream source, Stream trial, double pitch, double phase, double amount) {
        int end = source.mouthVertex;
        double x = 0, z = 0, at = 0, previous = 0, step = 0;
        for (int i = 1; i <= end; i++) {
            double dx = source.x[i] - source.x[i - 1], dz = source.z[i] - source.z[i - 1];
            double length = Math.hypot(dx, dz);
            double advance = 2 * length / (source.width[i - 1] + source.width[i]);
            double angle = StrictMath.atan2(dz, dx) + amount * StrictMath.sin(phase + 2 * Math.PI * (at + advance * 0.5) / pitch);
            if (i > 1) {
                double limit = (step + length) / (6.1 * source.width[i - 1]);
                double turn = StrictMath.IEEEremainder(angle - previous, 2 * Math.PI);
                angle = previous + Math.clamp(turn, -limit, limit);
            }
            previous = angle;
            step = length;
            at += advance;
            x += length * StrictMath.cos(angle);
            z += length * StrictMath.sin(angle);
            trial.x[i] = x;
            trial.z[i] = z;
        }
        BranchShape.connect(trial, source.x[0], source.z[0], source.x[end] - source.x[0], source.z[end] - source.z[0]);
        trial.x[end] = source.x[end];
        trial.z[end] = source.z[end];
    }
}
