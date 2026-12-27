package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChannelNetwork.Stream;

/** Contact directions are secants through the same two widths of water on the arm and the parent. */
final class BranchShape {
    private BranchShape() {}

    /** A long arm turns round the first end of the wood, back across its waist, then round the far end.
     * Integrate the three arcs in heading space. One rotation and scale connects the exact pins. */
    static void lobes(Stream arm, double x, double z, double dx, double dz, double start, double join,
                      int side, double skew, double shape, double swing) {
        int end = arm.mouthVertex;
        double axis = StrictMath.atan2(dz, dx);
        double a = StrictMath.IEEEremainder(start - axis, 2 * Math.PI);
        double b = StrictMath.IEEEremainder(join - axis, 2 * Math.PI);
        double turn = side * Math.toRadians(14 + 3 * shape);
        double first = 0.42 + 0.025 * skew, last = first + 0.16;
        // Where a broad island needs room, spread the turn toward the waist.
        double bias = Math.clamp(9 * (Math.abs(swing) / Math.hypot(dx, dz) - 0.126), 0.18, 0.78);
        double u = 0, v = 0;
        for (int i = 1; i <= end; i++) {
            double t = (i - 0.5) / end;
            double angle = t < first ? a - (a + turn) * phase(t / first, bias)
                : t < last ? turn * (2 * (t - first) / (last - first) - 1)
                : b + (turn - b) * phase((1 - t) / (1 - last), bias);
            u += StrictMath.cos(angle);
            v += StrictMath.sin(angle);
            arm.x[i] = u;
            arm.z[i] = v;
        }
        connect(arm, x, z, dx, dz);
    }

    static void connect(Stream arm, double x, double z, double dx, double dz) {
        int end = arm.mouthVertex;
        double u = arm.x[end], v = arm.z[end];
        double scale = (dx * u + dz * v) / (u * u + v * v);
        double cross = (dz * u - dx * v) / (u * u + v * v);
        arm.x[0] = x;
        arm.z[0] = z;
        for (int i = 1; i < end; i++) {
            double px = arm.x[i], pz = arm.z[i];
            arm.x[i] = x + scale * px - cross * pz;
            arm.z[i] = z + cross * px + scale * pz;
        }
    }

    private static double phase(double t, double bias) {
        return t * (1 - bias * (1 - t));
    }

    static double heading(Stream s, int pin, int direction, double distance) {
        int i = pin;
        while (i + direction >= 0 && i + direction <= s.mouthVertex) {
            int j = i + direction;
            double dx = s.x[j] - s.x[i], dz = s.z[j] - s.z[i];
            double span = Math.hypot(dx, dz);
            if (span >= distance) {
                double t = distance / span;
                return StrictMath.atan2(direction * (s.z[i] - s.z[pin] + t * dz), direction * (s.x[i] - s.x[pin] + t * dx));
            }
            distance -= span;
            i = j;
        }
        return Double.NaN;
    }

    static boolean contact(Stream parent, int pin, Stream arm, int end, int direction, int side) {
        double distance = 2 * arm.width[end];
        double turn = heading(arm, end, direction, distance) - heading(parent, pin, direction, distance);
        double angle = Math.toDegrees(StrictMath.atan2(StrictMath.sin(turn), StrictMath.cos(turn))) * side * direction;
        return angle >= 25 && angle <= 55;
    }

    /** Circumradius at every interior vertex, in local arm widths, on the published float coordinates. */
    static boolean bends(Stream arm) {
        for (int i = 1; i < arm.mouthVertex; i++) {
            double x = (float) arm.x[i], z = (float) arm.z[i];
            double ax = x - (float) arm.x[i - 1], az = z - (float) arm.z[i - 1];
            double bx = (float) arm.x[i + 1] - x, bz = (float) arm.z[i + 1] - z;
            double across = ax * bz - az * bx;
            double a = ax * ax + az * az, b = bx * bx + bz * bz;
            double c = (ax + bx) * (ax + bx) + (az + bz) * (az + bz);
            double limit = 6 * (float) arm.width[i] * across;
            if (a * b * c == 0 || limit * limit > a * b * c) return false;
        }
        return true;
    }

    /** Collinear at block scale: every station lies within half a block of the chord. */
    static boolean straight(Stream arm) {
        for (int i = 0; i < arm.mouthVertex; i++) {
            double x = (float) arm.x[i], z = (float) arm.z[i], widths = 0;
            for (int j = i + 1; j <= arm.mouthVertex; j++) {
                double dx = (double) (float) arm.x[j] - (float) arm.x[j - 1];
                double dz = (double) (float) arm.z[j] - (float) arm.z[j - 1];
                widths += 2 * Math.sqrt(dx * dx + dz * dz) / ((double) (float) arm.width[j] + (float) arm.width[j - 1]);
                if (widths <= 8) continue;
                double u = (float) arm.x[j] - x, v = (float) arm.z[j] - z;
                double half2 = 0.25 * (u * u + v * v);
                int k = i + 1;
                for (; k < j; k++) {
                    double cross = u * ((float) arm.z[k] - z) - v * ((float) arm.x[k] - x);
                    if (cross * cross > half2) break;
                }
                if (k == j) return true;
            }
        }
        return false;
    }
}
