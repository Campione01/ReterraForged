package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;

/** The course kernels at creek scale, from a pinned confluence up to the dry end of the hollow. */
public final class CreekLine {
    private static final double WIDTH = 1.5;

    private CreekLine() {}

    /** Receives the continuous line before any terrain column is read. */
    @FunctionalInterface
    public interface Trace {
        void point(double x, double z, int station);
    }

    /** The first point is the actual join. The other points follow the upstream donors in order. */
    public static void draw(HydrologyInput input, int[] nodes, int count, int x, int z, double upstreamX, double upstreamZ,
                            boolean tributary, Trace trace) {
        if (count < 2) return;
        double[][] way = new double[2][count];
        way[0][0] = x;
        way[1][0] = z;
        for (int i = 1; i < count; i++) {
            way[0][i] = input.originX + nodes[i] % input.width * input.spacing;
            way[1][i] = input.originZ + nodes[i] / input.width * input.spacing;
        }
        double[] widths = new double[count];
        Arrays.fill(widths, WIDTH);
        var rules = new CourseRules(input.network, input.spacing, input.read);
        double[][] axis = CourseLine.smoothAxis(way, widths, rules);
        double[] arc = ChannelNetwork.arc(axis);
        double length = arc[count - 1];
        if (length == 0) return;
        int end = Math.max(1, (int) Math.ceil(length / CourseRules.MIN_STATION_BLOCKS));
        double step = length / end;
        double[][] points = new double[2][end + 1];
        double[] xs = points[0], zs = points[1];
        for (int i = 0; i <= end; i++) {
            xs[i] = ChannelNetwork.valueAt(axis[0], arc, i * step);
            zs[i] = ChannelNetwork.valueAt(axis[1], arc, i * step);
        }
        int seed = input.network.seed ^ nodes[1];
        double[][] normals = ChannelNetwork.normals(points);
        for (int i = 1; i < end; i++) {
            double at = i * step;
            double turns = at / (CourseRules.WIGGLE_TURN_WIDTHS * WIDTH);
            double amplitude = 1 + 2 * ValueNoise.at(seed, turns / 3, 1);
            double wave = ValueNoise.at(seed, turns, 2);
            double detail = ValueNoise.at(seed, turns / CourseRules.WIGGLE_DETAIL, 3);
            double swing = amplitude * (2 * (wave + CourseRules.WIGGLE_DETAIL_SHARE * (detail - wave)) - 1);
            swing *= Planform.smooth(Math.min(1, Math.min(at, length - at) / (CourseRules.SWING_ONSET_WIDTHS * WIDTH)));
            xs[i] += normals[0][i] * swing;
            zs[i] += normals[1][i] * swing;
        }
        if (tributary) approach(xs, zs, step, upstreamX, upstreamZ);

        // Reflected end controls keep the confluence and the uppermost point pinned.
        double px = 2 * x - xs[1], pz = 2 * z - zs[1];
        double qx = 2 * xs[end] - xs[end - 1], qz = 2 * zs[end] - zs[end - 1];
        double[] pair = new double[2];
        int station = 0;
        for (int i = 0; i < end; i++) {
            for (int half = 1; half <= 2; half++) {
                double u = half * 0.5;
                PlanformGeometry.rounded(xs, zs, end + 1, i, u, px, pz, qx, qz, pair);
                while (station + 1 < count && arc[station + 1] <= (i + u) * step + 0.5) station++;
                trace.point(pair[0], pair[1], station);
            }
        }
    }

    private static void approach(double[] x, double[] z, double step, double dx, double dz) {
        if (dx == 0 && dz == 0) return;
        int end = Math.min(x.length - 1, (int) Math.ceil(6 * WIDTH / step));
        double ux = x[end] - x[0], uz = z[end] - z[0];
        double turn = StrictMath.atan2(dx * uz - dz * ux, dx * ux + dz * uz);
        double magnitude = Math.clamp(Math.abs(turn), Math.toRadians(CourseRules.JOIN_LEAST_DEGREES),
            Math.toRadians(CourseRules.JOIN_MOST_DEGREES));
        double angle = StrictMath.atan2(dz, dx) + Math.copySign(magnitude, turn);
        double tx = StrictMath.cos(angle), tz = StrictMath.sin(angle);
        for (int i = 1; i < end; i++) {
            double blend = 1 - Planform.smooth((double) i / end);
            x[i] += blend * (x[0] + i * step * tx - x[i]);
            z[i] += blend * (z[0] + i * step * tz - z[i]);
        }
    }
}
