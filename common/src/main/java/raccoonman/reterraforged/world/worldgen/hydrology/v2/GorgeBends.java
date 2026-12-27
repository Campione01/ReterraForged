package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/** Bring the two sides of a bend back towards their chord, keeping the tie points fixed. */
final class GorgeBends {
    private GorgeBends() {}

    @FunctionalInterface
    interface Floor {
        boolean contains(int station, double x, double z);
    }

    static void round(double[] x, double[] z, double[] width, int first, int last) {
        round(x, z, width, first, last, null);
    }

    // With the chord fixed, the minor arc of radius R bounds the admissible sagitta at each station.
    // Moving inside that arc also leaves room for the adjacent turns when their common station moves.
    static void round(double[] x, double[] z, double[] width, int first, int last, Floor floor) {
        boolean changed;
        do {
            changed = false;
            for (int i = first + 1; i < last; i++) {
                double dx = x[i + 1] - x[i - 1], dz = z[i + 1] - z[i - 1];
                double length2 = dx * dx + dz * dz;
                if (length2 == 0) continue;
                double px = x[i] - x[i - 1], pz = z[i] - z[i - 1];
                double t = (dx * px + dz * pz) / length2;
                double across = dx * pz - dz * px;
                double normal = 0;
                if (t > 0 && t < 1) {
                    double radius = CourseRules.MIN_RADIUS_WIDTHS * Math.max(width[i], Math.max(width[i - 1], width[i + 1]));
                    double base = radius * radius - 0.25 * length2;
                    if (base <= 0) continue;
                    double reach = length2 * t * (1 - t);
                    double limit = reach / (Math.sqrt(base + reach) + Math.sqrt(base));
                    if (across * across <= length2 * limit * limit) continue;
                    normal = Math.copySign(0.75 * limit / Math.sqrt(length2), across);
                }
                t = 0.5 * (0.5 + Math.clamp(t, 0, 1));
                double u = x[i - 1] + dx * t - dz * normal;
                double v = z[i - 1] + dz * t + dx * normal;
                if (floor != null && !floor.contains(i, u, v)) {
                    // A bank can pin the apex. Translate the same arc back onto it, giving up
                    // the excess bend on both arms without shifting either tie point.
                    changed |= giveWay(x, z, first, last, floor, i, x[i] - u, z[i] - v);
                    continue;
                }
                changed |= u != x[i] || v != z[i];
                x[i] = u;
                z[i] = v;
            }
        } while (changed);
    }

    private static boolean giveWay(double[] x, double[] z, int first, int last, Floor floor, int i, double dx, double dz) {
        if (i - 1 == first || i + 1 == last) return false;
        double ax = x[i - 1] + dx, az = z[i - 1] + dz;
        double bx = x[i + 1] + dx, bz = z[i + 1] + dz;
        if (!floor.contains(i - 1, ax, az) || !floor.contains(i + 1, bx, bz)) return false;
        double before = Math.hypot(x[i - 1] - x[i - 2], z[i - 1] - z[i - 2]) + Math.hypot(x[i] - x[i - 1], z[i] - z[i - 1])
            + Math.hypot(x[i + 1] - x[i], z[i + 1] - z[i]) + Math.hypot(x[i + 2] - x[i + 1], z[i + 2] - z[i + 1]);
        double after = Math.hypot(ax - x[i - 2], az - z[i - 2]) + Math.hypot(x[i] - ax, z[i] - az)
            + Math.hypot(bx - x[i], bz - z[i]) + Math.hypot(x[i + 2] - bx, z[i + 2] - bz);
        if (after >= before) return false;
        x[i - 1] = ax;
        z[i - 1] = az;
        x[i + 1] = bx;
        z[i + 1] = bz;
        return true;
    }

    /** Each arm gives up enough of its excursion to clear the opposite shoulder.
     * Adjacent chords often name the same pinch. Keep the largest correction there, without adding them up. */
    static final class Retreat {
        private final double[] dx, dz;
        private final GorgeCourses.Course old;
        private final double[] x, z;
        private final int first, last;
        private final double[] arc;
        boolean pinched;

        Retreat(GorgeCourses.Course old, double[] x, double[] z, double[] arc, int first, int last) {
            this.old = old;
            this.x = x;
            this.z = z;
            this.first = first;
            this.last = last;
            this.arc = arc;
            dx = new double[last - first + 1];
            dz = new double[dx.length];
        }

        void separate(int a, int b, double t, double nx, double nz, double need, double width) {
            pinched = true;
            double gap = Math.hypot(nx, nz);
            if (gap == 0) return;
            double at = arc[a], other = arc[b] + t * (arc[b + 1] - arc[b]);
            double span = Math.min(GorgeCourses.END_WIDTHS * width, 0.5 * Math.abs(at - other));
            if (span == 0) return;
            nx /= gap;
            nz /= gap;
            double one = Math.max(0, room(a, nx, nz)) * weight(at, span);
            double two = Math.max(0, (1 - t) * room(b, -nx, -nz) + t * room(b + 1, -nx, -nz)) * weight(other, span);
            if (one + two == 0) return;
            double retreat = Math.min(1, (need - gap) / (one + two));
            displace(a, at, span, nx * retreat * one, nz * retreat * one);
            displace(b, other, span, -nx * retreat * two, -nz * retreat * two);
        }

        private double room(int i, double nx, double nz) {
            return (old.oldX()[i] - x[i]) * nx + (old.oldZ()[i] - z[i]) * nz;
        }

        private double weight(double at, double span) {
            return Planform.smooth(Math.min(at - arc[first], arc[last] - at) / span);
        }

        private void displace(int i, double at, double span, double u, double v) {
            while (i > first && arc[i] > at - span) i--;
            for (int q = Math.max(i, first + 1); q < last && arc[q] < at + span; q++) {
                int k = q - first;
                double f = 1 - Planform.smooth(Math.abs(arc[q] - at) / span);
                if (f * f * (u * u + v * v) <= dx[k] * dx[k] + dz[k] * dz[k]) continue;
                dx[k] = f * u;
                dz[k] = f * v;
            }
        }

        void apply() {
            for (int i = first + 1; i < last; i++) {
                x[i] += dx[i - first];
                z[i] += dz[i - first];
            }
        }
    }
}
