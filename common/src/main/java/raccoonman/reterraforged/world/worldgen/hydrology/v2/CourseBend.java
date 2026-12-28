package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;

/** Lay a tributary along a cubic and a final straight chord into the receiver. */
final class CourseBend {
    private static final int FINE = 64;

    private CourseBend() {}

    static double[][] lay(double[][] line, double[] along, double[][] trunk, int from, int to, double[] curve, boolean moving) {
        double x = line[CourseLine.X][from], z = line[CourseLine.Z][from];
        double[][] fine = new double[2][FINE + 2];
        for (int i = 0; i <= FINE; i++) {
            double t = (double) i / FINE, s = 1 - t;
            fine[0][i] = s * s * s * x + 3 * s * s * t * curve[0] + 3 * s * t * t * curve[2] + t * t * t * curve[4];
            fine[1][i] = s * s * s * z + 3 * s * s * t * curve[1] + 3 * s * t * t * curve[3] + t * t * t * curve[5];
        }
        for (int r = 0; r < 2; r++) fine[r][FINE + 1] = trunk[r][to];
        double[] way = ChannelNetwork.arc(fine);
        if (moving && way[FINE + 1] > CourseApproach.MAX_BLOCKS) return null;
        int steps = Math.max(2, (int) Math.ceil(way[FINE + 1] / CourseRules.stationStep(line[CourseLine.BASE_WIDTH][from])));
        int end = along.length - 1;
        double[][] result = new double[line.length][];
        for (int r = 0; r < line.length; r++) {
            result[r] = Arrays.copyOf(line[r], from + 1 + steps);
            result[r][from + steps] = r < 2 ? trunk[r][to] : line[r][end];
        }
        int point = 0, source = from;
        for (int i = 1; i < steps; i++) {
            double share = (double) i / steps;
            point = interpolate(fine, way, point, share * way[FINE + 1], result, from + i, 0, 2);
            double at = EpochPlanformCorridor.lerp(along[from], along[end], share);
            source = interpolate(line, along, source, at, result, from + i, 2, line.length);
        }
        return result;
    }

    // Same ties and operations as ChannelNetwork.valueAt. The station advances once for all fields.
    private static int interpolate(double[][] rows, double[] arc, int q, double at, double[][] result, int i, int first, int end) {
        int last = arc.length - 1;
        while (q < last && arc[q + 1] <= at) q++;
        if (q == last) {
            for (int r = first; r < end; r++) result[r][i] = rows[r][q];
        } else {
            double span = arc[q + 1] - arc[q];
            double f = span > 0 ? Math.max(0.0, Math.min(1.0, (at - arc[q]) / span)) : 0.0;
            for (int r = first; r < end; r++) result[r][i] = rows[r][q] + f * (rows[r][q + 1] - rows[r][q]);
        }
        return q;
    }
}
