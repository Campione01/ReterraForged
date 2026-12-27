package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import static raccoonman.reterraforged.world.worldgen.hydrology.v2.CourseLine.*;

/** Carry a tributary's last turn through the bank of its receiver to the fixed contact on its axis. */
final class JoinBend {
    private final CourseJoins joins;
    private final SolveControl control;
    private final Map<String, Integer> refused = new TreeMap<>();
    private int bent, carried;
    private String reason;

    private JoinBend(CourseJoins joins, SolveControl control) {
        this.joins = joins;
        this.control = control;
    }

    static String finish(List<RiverCourses.River> rivers, CourseJoins joins, int[] order, SolveControl control) {
        long start = RiverCourses.METRICS ? EvolutionMetrics.threadCpu() : 0;
        var bends = new JoinBend(joins, control);
        for (int k : order) {
            var river = rivers.get(k);
            if (river.receiver() < 0 || joins.join(k) < 0) continue;
            control.check();
            bends.lead(k, river);
        }
        return " joinBends=" + bends.bent + " continuing=" + bends.carried + " bendRefusals=" + bends.refused
            + (RiverCourses.METRICS ? " approachCpuMs=" + (EvolutionMetrics.threadCpu() - start) / 1e6 : "");
    }

    private void lead(int k, RiverCourses.River river) {
        double[][] line = joins.rows(k);
        double[] arc = joins.distances(k);
        int end = arc.length - 1, pin = joins.join(k);
        double width = line[WIDTH][end];
        int parent = river.receiver();
        double[][] trunk = joins.rows(parent);
        double[] axis = joins.distances(parent);
        double bearing = CourseAngles.bearing(trunk, axis, pin, 2 * width);
        if (pin == 0) {
            double dx = ChannelNetwork.valueAt(trunk[X], axis, 2 * width) - trunk[X][0];
            double dz = ChannelNetwork.valueAt(trunk[Z], axis, 2 * width) - trunk[Z][0];
            bearing = StrictMath.atan2(dz, dx);
        }
        double old = CourseAngles.turn(CourseAngles.bearing(line, arc, end, 2 * width) - bearing);
        int fixed = CourseAngles.lastFixed(river, joins, k);
        int first = Math.max(fixed, ChannelNetwork.atOrAfter(arc, arc[end] - Math.min(10 * width, CourseApproach.MAX_BLOCKS)));
        reason = "SHORT_OR_HELD";
        if (Double.isFinite(old) && end - first >= 3 && arc[end] - arc[first] >= 4 * width) {
            double side = Math.copySign(1, old);
            double last = StrictMath.atan2(line[Z][end] - line[Z][end - 1], line[X][end] - line[X][end - 1]);
            double turn = side * CourseAngles.turn(CourseAngles.bearing(line, arc, end, 3 * width) - last);
            double curvature = -side * width * ChannelNetwork.menger(line[X], line[Z], end - 2, end - 1, end);
            // A bend already turning into the flow through its final link needs no new alignment.
            if (turn >= 14 && curvature >= 0.12 && curvature <= 1.0 / 3 && Math.abs(old) <= 70) {
                carried++;
                return;
            }
            if (fit(k, line, arc, first, width, bearing, side, Math.abs(old))) {
                bent++;
                return;
            }
        }
        refused.merge(reason, 1, Integer::sum);
        if (RiverCourses.METRICS) {
            System.err.println("RTF_APPROACH river=" + k + " x=" + line[X][end] + " z=" + line[Z][end]
                + " width=" + width + " available=" + (arc[end] - arc[fixed]) + " reason=" + reason);
        }
    }

    private boolean fit(int k, double[][] line, double[] arc, int first, double width, double bearing, double side, double old) {
        int end = arc.length - 1;
        // The angle fit has returned its five scratch rows. Only the coordinates, water and bed may move.
        double[][] trial = line.clone();
        for (int r = X; r <= BED; r++) trial[r] = line[r].clone();
        double[] way = arc.clone();
        reason = "RADIUS";
        // The turn starts at the inflection. Its upstream transition can use the room out to ten widths.
        double[] spans = {7, 8, 6, 5, 4, 9, 10, 6.5, 7.5, 5.5, 4.5, 8.5, 9.5};
        double limit = old <= CourseRules.JOIN_MOST_DEGREES ? CourseRules.JOIN_MOST_DEGREES : Math.max(70, old);
        int previous = end;
        for (double radius : new double[]{3.45, 4.5, 6, 9}) {
            boolean triedFirst = false;
            for (double run : spans) {
                int from = Math.max(first, ChannelNetwork.atOrAfter(arc, arc[end] - run * width));
                if (end - from < 3 || arc[end] - arc[from] < 4 * width) continue;
                if (from == first && triedFirst) continue;
                triedFirst |= from == first;
                control.check();
                if (from > previous) {
                    for (int r = X; r <= Z; r++) System.arraycopy(line[r], previous, trial[r], previous, from - previous + 1);
                    System.arraycopy(arc, previous, way, previous, from - previous + 1);
                }
                previous = from;
                for (int power = 2; power <= 4; power += 2) {
                    if (!spiral(line, trial, arc, way, from, side, width, radius, power)) continue;
                    if (reason.equals("RADIUS")) reason = "NO_HEADING";
                    double angle = side * CourseAngles.turn(CourseAngles.bearing(trial, way, end, 2 * width) - bearing);
                    double last = StrictMath.atan2(trial[Z][end] - trial[Z][end - 1], trial[X][end] - trial[X][end - 1]);
                    double heading = side * CourseAngles.turn(last - bearing);
                    if (!(heading > 0 && heading < angle && angle >= Math.min(CourseRules.JOIN_LEAST_DEGREES, old)
                            && angle <= limit)) continue;
                    for (int r = WATER; r <= BED; r++) System.arraycopy(line[r], first, trial[r], first, end - first + 1);
                    var refusal = joins.turn(k, from, trial);
                    if (refusal == null) return true;
                    reason = refusal.name();
                }
            }
        }
        return false;
    }

    // Heading in chord coordinates is lead - turn*t + b*(power*t - t^power). Its derivative ends at
    // -turn and changes monotonically, linearly for an open bend or later for a shallow approach.
    // Start b at the zero mean heading, then solve for zero sideways travel at the actual stations.
    private static boolean spiral(double[][] line, double[][] trial, double[] arc, double[] way, int from,
                                  double side, double width, double radius, int power) {
        int end = arc.length - 1;
        double x = line[X][from], z = line[Z][from], dx = line[X][end] - x, dz = line[Z][end] - z;
        double chord = Math.hypot(dx, dz), run = arc[end] - arc[from];
        double lead = from == 0 ? 0 : side * StrictMath.IEEEremainder(
            StrictMath.atan2(z - line[Z][from - 1], x - line[X][from - 1]) - StrictMath.atan2(dz, dx), 2 * Math.PI);
        double turn = chord / (radius * width);
        double b = (0.5 * turn - lead) / (0.5 * power - 1.0 / (power + 1));
        if (!(b > 0 && Math.abs(power * b - turn) * 3 * width <= run)) return false;
        double u = 0, v = 0;
        for (int pass = 0; pass < 3; pass++) {
            double slope = 0;
            u = v = 0;
            for (int i = from + 1; i <= end; i++) {
                double step = arc[i] - arc[i - 1];
                double t = (arc[i] - arc[from] - 0.5 * step) / run;
                double basis = power * t - (power == 2 ? t * t : t * t * t * t);
                double angle = lead + b * basis - turn * t;
                double advance = step * StrictMath.cos(angle);
                if (!(advance > 0)) return false;
                slope += advance * basis;
                u += advance;
                v += step * StrictMath.sin(angle);
                if (pass == 2 && i < end) {
                    trial[X][i] = u;
                    trial[Z][i] = side * v;
                }
            }
            if (pass < 2) b -= v / slope;
        }
        double length = chord * run / u;
        double inflection = Math.max(0, 1 - turn / (power * b));
        double bend = length * (1 - (power == 2 ? inflection : Math.cbrt(inflection)));
        if (!(b > 0 && bend >= 4 * width && bend <= 8 * width
                && length <= Math.min(10 * width, CourseApproach.MAX_BLOCKS))) return false;
        way[from] = arc[from];
        for (int i = from + 1; i <= end; i++) {
            if (i < end) {
                double along = trial[X][i] / u, across = trial[Z][i] / u;
                trial[X][i] = x + along * dx - across * dz;
                trial[Z][i] = z + along * dz + across * dx;
            }
            way[i] = way[i - 1] + Math.hypot(trial[X][i] - trial[X][i - 1], trial[Z][i] - trial[Z][i - 1]);
            if (i < 2) continue;
            double minimum = 3 * Math.max(width, line[WIDTH][i - 1]);
            if (minimum * Math.abs(ChannelNetwork.menger(trial[X], trial[Z], i - 2, i - 1, i)) > 1) return false;
        }
        return true;
    }
}
