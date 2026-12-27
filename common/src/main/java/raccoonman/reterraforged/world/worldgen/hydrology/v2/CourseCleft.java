package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.BitSet;

import static raccoonman.reterraforged.world.worldgen.hydrology.v2.CourseLine.*;

/** All displacements in a cleft use the same centre, on the fitted ordinary course. */
final class CourseCleft {
    static final double MAX_BLOCKS = 3;

    private CourseCleft() {}

    static boolean coarse(double[][] line, int i, double step) {
        double[] x = line[X], z = line[Z];
        double dx = x[i] - x[i - 1], dz = z[i] - z[i - 1];
        if (Math.max(Math.abs(dx), Math.abs(dz)) < step || dx != 0 && dz != 0 && Math.abs(dx) != Math.abs(dz)) return false;
        // Only the links sharing a turn need interior knots. A fixed straight keeps its station numbers.
        return i > 1 && dx * (z[i - 1] - z[i - 2]) != dz * (x[i - 1] - x[i - 2])
            || i + 1 < x.length && dx * (z[i + 1] - z[i]) != dz * (x[i + 1] - x[i]);
    }

    /** Consecutive committed stations must stay, but the water between them can follow a common tangent
     * at each pin. The ordinary shoulder filter has zero reach through the ends of such a link. */
    static void betweenPins(double[][] line, BitSet fixed, int end, double[] arc, double step, double[] dx, double[] dz) {
        double[] x = line[X], z = line[Z];
        for (int a = 0, b; a < end; a = b) {
            b = fixed.nextSetBit(a + 1);
            if (b == a + 1) continue;
            double tx = x[b] - x[a], tz = z[b] - z[a], span = Math.hypot(tx, tz);
            if (Math.max(Math.abs(tx), Math.abs(tz)) < step || Math.abs(arc[b] - arc[a] - span) > 1e-7) continue;
            double ax = tx, az = tz, bx = tx, bz = tz;
            if (a > 0 && arc[a] > arc[a - 1]) {
                double scale = span / (arc[a] - arc[a - 1]);
                ax = 0.5 * (tx + scale * (x[a] - x[a - 1]));
                az = 0.5 * (tz + scale * (z[a] - z[a - 1]));
            }
            if (b < end && arc[b + 1] > arc[b]) {
                double scale = span / (arc[b + 1] - arc[b]);
                bx = 0.5 * (tx + scale * (x[b + 1] - x[b]));
                bz = 0.5 * (tz + scale * (z[b + 1] - z[b]));
            }
            if (Math.abs(ax - tx) + Math.abs(az - tz) + Math.abs(bx - tx) + Math.abs(bz - tz) < 1e-7) continue;
            for (int q = a + 1; q < b; q++) {
                double t = (arc[q] - arc[a]) / span, u = 1 - t;
                dx[q] = t * u * (u * (ax - tx) - t * (bx - tx));
                dz[q] = t * u * (u * (az - tz) - t * (bz - tz));
            }
        }
    }

    private static boolean narrow(double[][] ordinary, int i, CourseRules rules, Ground ground) {
        int a = Math.max(0, i - 1), b = Math.min(ordinary[X].length - 1, i + 1);
        double tx = ordinary[X][b] - ordinary[X][a], tz = ordinary[Z][b] - ordinary[Z][a];
        double length = Math.sqrt(tx * tx + tz * tz);
        if (length == 0) return true;
        double w = ordinary[BASE_WIDTH][i], reach = w;
        if (ordinary[WATER][a] - ordinary[WATER][b] > CourseSteering.STEEP * length) {
            reach = Math.max(w, rules.halfWidth(w) + CourseRules.BANK_BLOCKS + MAX_BLOCKS);
        }
        double nx = -tz * reach / length, nz = tx * reach / length;
        double x = ordinary[X][i], z = ordinary[Z][i], lip = ordinary[WATER][i] + rules.network.freeboard + rules.cut(w);
        return ground.height(x + nx, z + nz) > lip && ground.height(x - nx, z - nz) > lip;
    }

    static boolean outside(double[][] ordinary, int q, double x, double z, CourseRules rules, Ground ground) {
        double dx = x - ordinary[X][q], dz = z - ordinary[Z][q];
        return dx * dx + dz * dz > MAX_BLOCKS * MAX_BLOCKS && narrow(ordinary, q, rules, ground);
    }

    /** The joint turns are in place. A migrating window must not replace the stations that carry them. */
    static void anchor(double[][] ordinary, int count, BitSet held, CourseRules rules, Ground ground) {
        for (int i = 1; i + 1 < count; i++) {
            if (!held.get(i) && narrow(ordinary, i, rules, ground)) held.set(i);
        }
    }

    /** Fraction of a bank or shoulder move up to its first exit from the three-block disk. */
    static double share(double[][] ordinary, double[][] line, int i, double dx, double dz, CourseRules rules, Ground ground) {
        double t = line[PARAM][i];
        int q = i < ordinary[PARAM].length && t == ordinary[PARAM][i] ? i : ChannelNetwork.atOrBefore(ordinary[PARAM], t);
        double x = ordinary[X][q], z = ordinary[Z][q];
        boolean between = t > ordinary[PARAM][q] && q + 1 < ordinary[PARAM].length;
        if (between) {
            double u = (t - ordinary[PARAM][q]) / (ordinary[PARAM][q + 1] - ordinary[PARAM][q]);
            x += u * (ordinary[X][q + 1] - x);
            z += u * (ordinary[Z][q + 1] - z);
        }
        double ox = line[X][i] - x, oz = line[Z][i] - z;
        double px = ox + dx, pz = oz + dz;
        if (px * px + pz * pz <= MAX_BLOCKS * MAX_BLOCKS) return 1;
        if (!narrow(ordinary, q, rules, ground) || between && !narrow(ordinary, q + 1, rules, ground)) return 1;
        double squared = dx * dx + dz * dz;
        if (squared == 0) return 0;
        double dot = ox * dx + oz * dz, left = MAX_BLOCKS * MAX_BLOCKS - ox * ox - oz * oz;
        return ChannelNetwork.clamp01((Math.sqrt(Math.max(0, dot * dot + squared * left)) - dot) / squared);
    }

    /** A new approach has different knots. Between knots of either line the displacement is linear. */
    static boolean fits(double[][] ordinary, double[][] trial, int from, CourseRules rules, Ground ground) {
        int first = ChannelNetwork.atOrAfter(ordinary[PARAM], trial[PARAM][from]);
        for (int q = first; q < ordinary[PARAM].length; q++) {
            double t = ordinary[PARAM][q];
            double x = ChannelNetwork.valueAt(trial[X], trial[PARAM], t);
            double z = ChannelNetwork.valueAt(trial[Z], trial[PARAM], t);
            if (outside(ordinary, q, x, z, rules, ground)) return false;
        }
        for (int i = from + 1; i < trial[X].length; i++) {
            if (share(ordinary, trial, i, 0, 0, rules, ground) == 0) return false;
        }
        return true;
    }
}
