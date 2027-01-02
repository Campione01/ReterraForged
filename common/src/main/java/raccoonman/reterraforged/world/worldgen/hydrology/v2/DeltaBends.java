package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import java.util.List;

/**
 * Lets the grown arms of a delta wind as their river does: to one side and to the other, a bend in each cycle of pool and shallow, which is
 * five to seven widths long. A river divides at a shallow, so every arm has whole bends between its two ends. The line comes through a fork
 * with its slope, and behind it both arms bend to the side that is next. They wind about their quiet course as far as there is room to the
 * next arm and to the shore. Where arms begin, divide and end does not change.
 */
final class DeltaBends {
    /** Slope of the line against its course where it crosses it. */
    private static final double LEAST_SLOPE = 0.4, MOST_SLOPE = 0.7;
    /** Sets the draws of the bends apart from those of the arms. */
    private static final long SALT = 0x62656e64L;

    /** One arm on its quiet course. Between two crossings it follows a cubic with the slopes that it has there. */
    private static final class Way {
        final DeltaArms.Arm arm;
        final double[][] course;
        /** Blocks along the course to every point, and to every crossing, both ends included. */
        final double[] arc, at;
        /** Slope against the course at every crossing, positive to the right. */
        final double[] slope;
        private final int side;

        /** @param slope at the start of the arm. @param side to which the first bend goes, 1 for the right one looking down the river */
        Way(DeltaArms.Arm arm, DeltaArms.Draws draws, double slope, int side) {
            this.arm = arm;
            course = course(arm);
            arc = ChannelNetwork.arc(course);
            double length = arc[arc.length - 1];
            // A bend is as long as the way from one shallow of a river to the next.
            int count = Math.max(1, (int) Math.round(length / RiverRhythm.cycle(arm.width, 0.5)));
            at = new double[count + 1];
            this.slope = new double[count + 1];
            this.slope[0] = slope;
            this.side = side;
            for (int k = 1; k <= count; k++) at[k] = at[k - 1] + draws.between(RiverRhythm.cycle(1, 0), RiverRhythm.cycle(1, 1));
            for (int k = 1; k <= count; k++) this.slope[k] = -side(k) * draws.between(LEAST_SLOPE, MOST_SLOPE);
            // Into the sea an arm runs out along its course, else it could lead on along the front of the land and across other mouths.
            if (arm.children.isEmpty()) this.slope[count] = 0;
            double whole = at[count];
            for (int k = 1; k <= count; k++) {
                at[k] *= length / whole;
                // A short bend is a flat one, else it would be a corner.
                double steepest = MOST_SLOPE * (at[k] - at[k - 1]) / RiverRhythm.cycle(arm.width, 0);
                flatten(k - 1, steepest);
                flatten(k, steepest);
            }
        }

        /** The side to which a bend goes, 1 for the right one. */
        int side(int bend) { return (bend & 1) == 1 ? side : -side; }

        /** The bend that holds this way along the course, by the number of the crossing at its end. */
        int bend(double along) {
            int k = 1;
            while (k + 1 < at.length && at[k] < along) k++;
            return k;
        }

        /** Lets the arm cross its course here no steeper than this, to the same side as before. */
        void flatten(int crossing, double steepest) {
            slope[crossing] = Math.copySign(Math.min(Math.abs(slope[crossing]), steepest), slope[crossing]);
        }

        /** Keeps a bend within so many blocks beside the course at this place. The crossing that is nearer to it gives way first. */
        void keepWithin(double along, double blocks) {
            int bend = bend(along);
            double done = done(bend, along), left = 1 - done, reach = (at[bend] - at[bend - 1]) * done * left;
            if (reach <= 0 || Math.abs(off(along)) <= blocks) return;
            double open = blocks / reach;
            if (done < 0.5) {
                flatten(bend - 1, Math.max(0, open - Math.abs(slope[bend]) * done) / left);
                flatten(bend, open / done);
            } else {
                flatten(bend, Math.max(0, open - Math.abs(slope[bend - 1]) * left) / done);
                flatten(bend - 1, open / left);
            }
        }

        /** How far the course itself leaves its chord to the sides to which the bends go, summed over them in widths. */
        double agreement() {
            double sum = 0;
            for (int k = 1; k < at.length; k++) {
                int a = ChannelNetwork.atOrBefore(arc, at[k - 1]), b = ChannelNetwork.atOrBefore(arc, at[k]);
                int middle = ChannelNetwork.atOrBefore(arc, 0.5 * (at[k - 1] + at[k]));
                double dx = course[0][b] - course[0][a], dz = course[1][b] - course[1][a], chord = Math.sqrt(dx * dx + dz * dz);
                if (chord == 0) continue;
                sum += side(k) * ((course[1][middle] - course[1][a]) * dx - (course[0][middle] - course[0][a]) * dz) / (chord * arm.width);
            }
            return sum;
        }

        private double done(int bend, double along) {
            double length = at[bend] - at[bend - 1];
            return length == 0 ? 0 : Math.clamp((along - at[bend - 1]) / length, 0, 1);
        }

        /** Blocks beside the course, positive on the right. */
        double off(double along) {
            int bend = bend(along);
            double done = done(bend, along), left = 1 - done;
            return (at[bend] - at[bend - 1]) * done * left * (slope[bend - 1] * left - slope[bend] * done);
        }
    }

    private final DeltaSea sea;
    private final List<DeltaArms.Arm> arms;

    private DeltaBends(DeltaSea sea, List<DeltaArms.Arm> arms) {
        this.sea = sea;
        this.arms = arms;
    }

    /** Gives the arms their bends. To be called once for them: they get new points, as many as they had. */
    static void lay(DeltaSea sea, DeltaArms.Grown grown) {
        var arms = grown.arms();
        var delta = new DeltaBends(sea, arms);
        for (var arm : arms) settle(arm);
        var courses = new double[arms.size()][][];
        for (int a = 0; a < courses.length; a++) courses[a] = delta.keepOff(arms.get(a));
        for (int a = 0; a < courses.length; a++) arms.get(a).course(courses[a][0], courses[a][1]);

        // One side at the start decides all others. The ways that the arms take bow already, and the bends must not take that back.
        var ways = delta.ways(grown.seed(), 1);
        double agreement = 0;
        for (var way : ways) agreement += way.agreement();
        if (agreement < 0) ways = delta.ways(grown.seed(), -1);
        for (var way : ways) delta.room(way);
        // An arm and those that it divides into cross their courses at the fork with one slope.
        for (int a = ways.length - 1; a > 0; a--) {
            var above = above(ways, arms.get(a));
            above.flatten(above.slope.length - 1, Math.abs(ways[a].slope[0]));
        }
        for (int a = 1; a < ways.length; a++) {
            double[] above = above(ways, arms.get(a)).slope;
            ways[a].flatten(0, Math.abs(above[above.length - 1]));
        }
        for (var way : ways) wind(way);
    }

    /** All arms with their bends. @param side to which the first one goes. The river comes along its course */
    private Way[] ways(long seed, int side) {
        var ways = new Way[arms.size()];
        for (int a = 0; a < ways.length; a++) {
            var arm = arms.get(a);
            double[] before = arm.parent == null ? null : above(ways, arm).slope;
            double slope = before == null ? 0 : before[before.length - 1];
            ways[a] = new Way(arm, new DeltaArms.Draws(DeltaArms.seed(seed ^ SALT, arm.key)), slope, before == null ? side : slope > 0 ? 1 : -1);
        }
        return ways;
    }

    private static Way above(Way[] ways, DeltaArms.Arm arm) {
        for (var way : ways) if (way != null && way.arm == arm.parent) return way;
        throw new IllegalStateException("arm " + arm.key + " stands before the one it comes from");
    }

    /** The course ran beside the line that has grown. It keeps both ends of it, moved over smoothly, so that it points there as it did. */
    private static void settle(DeltaArms.Arm arm) {
        int from = arm.own, steps = arm.points - 1 - from;
        if (steps < 1) return;
        double dx = arm.x[arm.points - 1] - arm.quietX[arm.points - 1], dz = arm.z[arm.points - 1] - arm.quietZ[arm.points - 1];
        for (int q = 1; q <= steps; q++) {
            double share = Planform.smooth((double) q / steps);
            arm.quietX[from + q] += dx * share;
            arm.quietZ[from + q] += dz * share;
        }
    }

    private static double[][] course(DeltaArms.Arm arm) {
        return new double[][]{Arrays.copyOfRange(arm.quietX, arm.own, arm.points), Arrays.copyOfRange(arm.quietZ, arm.own, arm.points)};
    }

    /** The line that has grown keeps off the shore and the other arms. Where the quiet course comes too near to them the arm stays on that line. */
    private double[][] keepOff(DeltaArms.Arm arm) {
        double[][] line = course(arm);
        int n = line[0].length;
        double[] share = new double[n], reach = new double[n], arc = ChannelNetwork.arc(line);
        Arrays.fill(reach, 2 * arm.width);
        for (int q = 0; q < n; q++) share[q] = Planform.smooth(free(arm, line[0][q], line[1][q], arc[q]) / DeltaArms.LEAST_BETWEEN);
        share = ChannelNetwork.envelope(share, arc, reach);
        for (int q = 0; q < n; q++) {
            line[0][q] = arm.x[arm.own + q] + share[q] * (line[0][q] - arm.x[arm.own + q]);
            line[1][q] = arm.z[arm.own + q] + share[q] * (line[1][q] - arm.z[arm.own + q]);
        }
        return line;
    }

    /** Lets no bend reach beyond the room that the arm has on that side. */
    private void room(Way way) {
        double[][] normal = ChannelNetwork.normals(way.course);
        for (int q = 1; q + 1 < way.arc.length; q++) {
            int side = way.side(way.bend(way.arc[q]));
            way.keepWithin(way.arc[q],
                free(way.arm, way.course[0][q], way.course[1][q], way.arc[q], side * normal[0][q], side * normal[1][q]));
        }
    }

    /** Puts the arm on its bends. Only what the river has given it before its own way stays as it is. */
    private static void wind(Way way) {
        int n = way.arc.length;
        double[][] normal = ChannelNetwork.normals(way.course), line = new double[2][n];
        for (int q = 0; q < n; q++) {
            double off = way.off(way.arc[q]);
            line[0][q] = way.course[0][q] + normal[0][q] * off;
            line[1][q] = way.course[1][q] + normal[1][q] * off;
        }
        way.arm.follow(line[0], line[1]);
    }

    /**
     * Blocks beside an arm at this place beyond the least that has to stay, to the shore and to the courses of other arms.
     *
     * @param along blocks from where the arm goes its own way. Near their fork its two arms lie side by side and bend to the same side
     */
    private double free(DeltaArms.Arm arm, double x, double z, double along) {
        double free = arm.between(arm.given + along) ? Double.POSITIVE_INFINITY : sea.off(x, z) - arm.width / 2 - DeltaArms.LEAST_SHORE;
        for (var other : arms) {
            if (!beside(arm, along, other)) continue;
            double[] to = nearest(other, x, z);
            free = Math.min(free, Math.sqrt(to[0] * to[0] + to[1] * to[1]) - (arm.width + other.width) / 2 - DeltaArms.LEAST_BETWEEN);
        }
        return free;
    }

    /**
     * Blocks by which an arm may leave its course here in this direction of length 1. What lies on its other side does not hold it. Two arms
     * share the land between their courses.
     */
    private double free(DeltaArms.Arm arm, double x, double z, double along, double toX, double toZ) {
        double free = Double.POSITIVE_INFINITY;
        if (!arm.between(arm.given + along)) {
            double nearer = -(toX * sea.shoreX(x, z) + toZ * sea.shoreZ(x, z));
            if (nearer > 0) free = Math.max(0, sea.off(x, z) - arm.width / 2 - DeltaArms.LEAST_SHORE) / nearer;
        }
        for (var other : arms) {
            if (!beside(arm, along, other)) continue;
            double[] to = nearest(other, x, z);
            double apart = Math.sqrt(to[0] * to[0] + to[1] * to[1]), nearer = toX * to[0] + toZ * to[1];
            if (nearer <= 0) continue;
            free = Math.min(free, 0.5 * Math.max(0, apart - (arm.width + other.width) / 2 - DeltaArms.LEAST_BETWEEN) * apart / nearer);
        }
        return free;
    }

    private static boolean beside(DeltaArms.Arm arm, double along, DeltaArms.Arm other) {
        if (other == arm || other == arm.parent || other.parent == arm) return false;
        return other.parent != arm.parent || along >= DeltaArms.FORK_WIDTHS * arm.width;
    }

    /** The way from a place to the nearest one on the course of an arm, blocks along x and z. */
    private static double[] nearest(DeltaArms.Arm arm, double x, double z) {
        double[] to = {Double.POSITIVE_INFINITY, 0};
        double best = Double.POSITIVE_INFINITY;
        for (int q = arm.own; q < arm.points; q++) {
            int p = Math.max(arm.own, q - 1);
            double ax = arm.quietX[p], az = arm.quietZ[p], dx = arm.quietX[q] - ax, dz = arm.quietZ[q] - az, length = dx * dx + dz * dz;
            double t = length == 0 ? 0 : Math.clamp(((x - ax) * dx + (z - az) * dz) / length, 0, 1);
            double u = ax + t * dx - x, v = az + t * dz - z, d = u * u + v * v;
            if (d < best) {
                best = d;
                to[0] = u;
                to[1] = v;
            }
        }
        return to;
    }
}
