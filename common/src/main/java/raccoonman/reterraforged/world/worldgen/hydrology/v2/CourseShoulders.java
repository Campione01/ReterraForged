package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.BitSet;

import static raccoonman.reterraforged.world.worldgen.hydrology.v2.CourseLine.*;

/** A local centreline inside the finished water band. Distances, including the wave phase, follow the bed. */
final class CourseShoulders {
    private CourseShoulders() {}

    static void plan(double[][] line, int end, double[] arc, int seed, BitSet fixed, double[] dx, double[] dz) {
        double[] x = line[X], z = line[Z], w = line[WIDTH];
        double[] bend = new double[end + 1], straight = new double[end + 1];
        double[] weight = new double[end + 1], steep = new double[end + 1];
        double phase = FlowRouting.ditherHash(seed, 73), widths = 0;
        for (int i = 1; i < end; i++) {
            double step = (arc[i] - arc[i - 1]) / w[i];
            widths += step;
            double slope = ChannelNetwork.slopeOver(line[WATER], arc, i, 6 * w[i]);
            steep[i] = Planform.smooth((slope - 0.005) / 0.005);
            phase += step / (9 + 3 * steep[i] + 5 * ValueNoise.at(seed, widths / 17, 74));
            if (fixed.get(i)) continue;
            int a = Math.max(0, ChannelNetwork.atOrBefore(arc, arc[i] - 2 * w[i]));
            int b = Math.min(end, ChannelNetwork.atOrAfter(arc, arc[i] + 2 * w[i]));
            double tx = x[b] - x[a], tz = z[b] - z[a], length = Math.hypot(tx, tz);
            if (length == 0) continue;
            double loss = 1 - length / (arc[b] - arc[a]);
            // Carry the turn over its two shoulders. Gentle arcs and the centres of developed bends stay put.
            double strength = Planform.smooth((loss - 0.009) / 0.04);
            if (strength > 0) {
                for (int j = Math.max(a, 1); j <= Math.min(b, end - 1); j++) {
                    double reach = Math.abs(arc[j] - arc[i]) / (2 * w[i]);
                    bend[j] = Math.max(bend[j], strength * Planform.smooth(1 - reach));
                }
            }
            double quiet = Planform.smooth(1 - loss / 0.013);
            double amp = 0.3 + 0.3 * ValueNoise.at(seed, widths / 12, 75);
            straight[i] = quiet * amp * w[i] * StrictMath.sin(2 * Math.PI * phase);
            dx[i] = -tz / length;
            dz[i] = tx / length;
            double above = arc[i] - arc[fixed.previousSetBit(i)], below = arc[fixed.nextSetBit(i)] - arc[i];
            weight[i] = Planform.smooth(Math.min(above, below) / (1.8 * w[i]));
        }
        // Two box integrals give a triangular kernel. The physical length of a link determines its
        // contribution even when a surveyed pin lies a fraction of a block from its neighbour.
        double[] firstZ = new double[end + 1], sz = new double[end + 1];
        double[] firstX = average(x, z, firstZ, arc, w, end, fixed, 1.85);
        double[] sx = average(firstX, firstZ, sz, arc, w, end, fixed, 1.85);
        straight = average(straight, null, null, arc, w, end, fixed, 1.0);
        for (int i = 1; i < end; i++) {
            if (fixed.get(i)) continue;
            dx[i] = weight[i] * (bend[i] * (sx[i] - x[i]) + dx[i] * straight[i]);
            dz[i] = weight[i] * (bend[i] * (sz[i] - z[i]) + dz[i] * straight[i]);
        }
        for (int i = 1; i < end; i++) fit(i, end, w, arc, fixed, dx, dz);
        for (int i = end - 1; i > 0; i--) fit(i, end, w, arc, fixed, dx, dz);
        // The edge of the bed can move the tightest turn away from the original crown.
        // Open that turn on the new line, working from each end so neither shoulder leads.
        for (int pass = 0; pass < 2; pass++) {
            for (int j = 1; j < end; j++) {
                int i = pass == 0 ? j : end - j;
                if (!fixed.get(i)) open(i, end, line, arc, fixed, dx, dz, steep[i]);
            }
        }
        for (int i = 1; i < end; i++) {
            double d = Math.hypot(dx[i], dz[i]), radius = 0.49 * w[i];
            if (d > radius) {
                dx[i] *= radius / d;
                dz[i] *= radius / d;
            }
        }
    }

    private static void open(int i, int end, double[][] line, double[] arc, BitSet fixed, double[] dx, double[] dz, double steep) {
        double[] w = line[WIDTH], x = line[X], z = line[Z];
        double span = 1.25 * w[i];
        int first = fixed.previousSetBit(i), last = fixed.nextSetBit(i);
        int a = i - 1, b = i + 1;
        while (a > first && arc[i] - arc[a] < span) a--;
        while (b < last && arc[b] - arc[i] < span) b++;
        double ax = x[a] + dx[a], az = z[a] + dz[a], bx = x[b] + dx[b], bz = z[b] + dz[b];
        double px = x[i] + dx[i], pz = z[i] + dz[i];
        double tight = Math.abs(PlanformGeometry.menger(ax, az, px, pz, bx, bz)) * (2.9 + 2.1 * steep) * w[i];
        if (tight <= 1) return;
        double tx = bx - ax, tz = bz - az;
        double height = (tx * (pz - az) - tz * (px - ax)) / (tx * tx + tz * tz);
        double shift = height * (1 - 1 / tight);
        double reach = 2 * w[i];
        int from = Math.max(first + 1, ChannelNetwork.atOrAfter(arc, arc[i] - reach));
        int to = Math.min(last - 1, ChannelNetwork.atOrBefore(arc, arc[i] + reach));
        for (int j = from; j <= to; j++) {
            double t = (arc[j] - arc[i]) / reach, bell = 1 - t * t;
            double gain = shift * bell * bell * bell;
            dx[j] += tz * gain;
            dz[j] -= tx * gain;
        }
        fit(i, end, w, arc, fixed, dx, dz);
    }

    /** Both coordinates have the same support. Integrate each in the original link order. */
    private static double[] average(double[] values, double[] z, double[] sz, double[] arc, double[] width, int end,
                                    BitSet fixed, double spanWidths) {
        double[] result = new double[end + 1];
        for (int i = 0; i <= end; i++) {
            result[i] = values[i];
            if (z != null) sz[i] = z[i];
            if (fixed.get(i)) continue;
            double radius = Math.min(spanWidths * width[i], Math.min(arc[i] - arc[fixed.previousSetBit(i)], arc[fixed.nextSetBit(i)] - arc[i]));
            if (radius <= 0) continue;
            double low = arc[i] - radius, high = arc[i] + radius;
            int a = i;
            while (a > 0 && arc[a] > low) a--;
            double total = 0, south = 0;
            for (int j = a; j < end && arc[j] < high; j++) {
                double span = arc[j + 1] - arc[j];
                if (span == 0) continue;
                double left = Math.max(arc[j], low), right = Math.min(arc[j + 1], high);
                double t = (0.5 * (left + right) - arc[j]) / span;
                total += (right - left) * (values[j] - values[i] + t * (values[j + 1] - values[j]));
                if (z != null) south += (right - left) * (z[j] - z[i] + t * (z[j + 1] - z[j]));
            }
            result[i] += total / (2 * radius);
            if (z != null) sz[i] += south / (2 * radius);
        }
        return result;
    }

    /** When a crown reaches the edge, carry the shoulders with it so clipping cannot create another elbow. */
    private static void fit(int i, int end, double[] w, double[] arc, BitSet fixed, double[] dx, double[] dz) {
        double d = Math.hypot(dx[i], dz[i]), radius = 0.48 * w[i];
        if (!(d > radius)) return;
        double ax = dx[i] * (1 - radius / d), az = dz[i] * (1 - radius / d);
        double span = 2 * w[i];
        int from = Math.max(fixed.previousSetBit(i) + 1, ChannelNetwork.atOrAfter(arc, arc[i] - span));
        int to = Math.min(fixed.nextSetBit(i) - 1, Math.min(end, ChannelNetwork.atOrBefore(arc, arc[i] + span)));
        for (int j = from; j <= to; j++) {
            double amount = Planform.smooth(1 - Math.abs(arc[j] - arc[i]) / span);
            dx[j] -= amount * ax;
            dz[j] -= amount * az;
        }
    }
}
