package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.BitSet;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import static raccoonman.reterraforged.world.worldgen.hydrology.v2.CourseLine.*;

/** Final approach to a pinned receiver. Both bearings are measured over two tributary widths. */
final class CourseAngles {
    private static final double[] RUNS = {10, 13, 16, 8, 7.5, 6, 20, 4, Double.POSITIVE_INFINITY};
    private static final double[] TANGENTS = {43, 52, 35, 59, 64};
    private static final double[] LAST = {68, 76, 85};
    private final Map<String, Integer> refused = new TreeMap<>();
    private int measured, steep, turned, rescued, keptTurns;
    private String reason;

    static String finish(List<RiverCourses.River> original, CourseJoins joined, int[] order, BitSet kept, SolveControl control) {
        var result = new CourseAngles();
        for (int k : order) joined.refresh(k);
        for (int k : order) {
            var river = original.get(k);
            int receiver = river.receiver(), pin = joined.join(k);
            if (receiver < 0 || pin <= 0) continue;
            control.check();
            double[][] rows = joined.rows(k);
            int end = rows[X].length - 1;
            double width = rows[WIDTH][end];
            double bearing = bearing(joined.rows(receiver), joined.distances(receiver), pin, 2 * width);
            double angle = turn(bearing(joined.rows(k), joined.distances(k), end, 2 * width) - bearing);
            if (!Double.isFinite(angle)) continue;
            result.measured++;
            if (Math.abs(angle) <= 70) continue;
            result.steep++;
            int top = lastFixed(river, joined, k);
            result.reason = "SHORT_OR_HELD";
            double fixed = result.fit(joined, k, top, bearing, angle);
            if (fixed <= 70) {
                result.turned++;
                if (kept.get(k)) result.keptTurns++;
            } else if (fixed < Math.abs(angle)) result.rescued++;
            else result.refused.merge(result.reason, 1, Integer::sum);
        }
        return " measuredJoins=" + result.measured + " steepJoins=" + result.steep + " turned=" + result.turned
            + " turnedKept=" + result.keptTurns + " lastResort=" + result.rescued + " angleRefusals=" + result.refused
            + JoinBend.finish(original, joined, order, control)
            + (RiverPieces.guidedJoins() ? JoinGuide.finish(original, joined, order, control) : "");
    }

    static int lastFixed(RiverCourses.River river, CourseJoins joined, int k) {
        int held = river.held().previousSetBit(river.mouth() - 1);
        return Math.max(joined.lastPin(k), held < 0 ? 0 : joined.index(k)[held]);
    }

    static double bearing(double[][] rows, double[] along, int pin, double reach) {
        double at = along[pin] - reach;
        double x = rows[X][pin] - ChannelNetwork.valueAt(rows[X], along, at);
        double z = rows[Z][pin] - ChannelNetwork.valueAt(rows[Z], along, at);
        return x == 0 && z == 0 ? Double.NaN : StrictMath.atan2(z, x);
    }

    static double turn(double radians) {
        return Math.toDegrees(StrictMath.IEEEremainder(radians, 2 * Math.PI));
    }

    private double fit(CourseJoins joined, int k, int top, double bearing, double old) {
        double[][] rows = joined.rows(k);
        double[] along = joined.distances(k);
        int end = along.length - 1;
        double width = rows[WIDTH][end];
        top = Math.max(top, ChannelNetwork.atOrAfter(along, along[end] - CourseApproach.MAX_BLOCKS));
        if (end - top < 2) return Math.abs(old);
        double[][] trial = rows.clone();
        for (int j = X; j <= BED; j++) trial[j] = rows[j].clone();
        double[] way = along.clone();
        int changed = end;
        for (int pass = 0; pass < (Math.abs(old) > 100 ? 3 : 2); pass++) {
            double limit = pass == 0 ? 65 : pass == 1 ? 69 : 99;
            var tried = new BitSet();
            for (double run : RUNS) {
                int from = Math.max(top, ChannelNetwork.atOrBefore(along, along[end] - run * width));
                if (from + 1 >= end || tried.get(from)) continue;
                tried.set(from);
                double reach = along[end] - along[from];
                if (reach <= 2 * width) continue;
                if (from > changed) {
                    for (int r = X; r <= BED; r++) System.arraycopy(rows[r], changed, trial[r], changed, from - changed + 1);
                    System.arraycopy(along, changed, way, changed, from - changed + 1);
                }
                changed = from;
                if (reason.equals("SHORT_OR_HELD")) reason = "RADIUS";
                for (double aim : pass == 2 ? LAST : TANGENTS) {
                    double exit = bearing + Math.copySign(Math.toRadians(aim), old);
                    for (int method = 0; method < 2; method++) {
                        if (!curve(rows, trial, along, way, from, width, exit, method == 1)) continue;
                        if (reason.equals("RADIUS")) reason = "NO_HEADING";
                        double signed = turn(bearing(trial, way, end, 2 * width) - bearing);
                        double angle = Math.abs(signed);
                        if (signed * old <= 0 || !(angle >= 35 && angle <= limit)
                            || pass == 1 && angle <= 65 || pass == 2 && angle <= 69) continue;
                        for (int j = WATER; j <= BED; j++) {
                            System.arraycopy(rows[j], from, trial[j], from, end + 1 - from);
                        }
                        var refused = joined.turn(k, from, trial);
                        if (refused == null) return angle;
                        reason = refused.name();
                    }
                }
            }
        }
        return Math.abs(old);
    }

    // Preserve every station, width, upstream tangent and the exact final knot. The handles
    // vary with the chord, so short steep approaches cannot create a hook on the last link.
    static boolean curve(double[][] line, double[][] trial, double[] arc, double[] way, int from,
                         double width, double exit, boolean arcs) {
        int end = arc.length - 1;
        double x = line[X][from], z = line[Z][from];
        double dx = trial[X][end] - x, dz = trial[Z][end] - z;
        double chord = Math.hypot(dx, dz);
        if (!(chord > 0)) return false;
        double lead = from > 0 ? StrictMath.atan2(z - line[Z][from - 1], x - line[X][from - 1]) : StrictMath.atan2(dz, dx);
        double run = arc[end] - arc[from];
        double ax = chord * StrictMath.cos(lead) - dx, az = chord * StrictMath.sin(lead) - dz;
        double bx = 1.16 * chord * StrictMath.cos(exit) - dx, bz = 1.16 * chord * StrictMath.sin(exit) - dz;
        if (arcs && !biarc(trial, arc, from, lead, exit, width)) return false;
        way[from] = arc[from];
        for (int i = from + 1; i <= end; i++) {
            if (!arcs && i < end) {
                double t = (arc[i] - arc[from]) / run, u = 1 - t;
                trial[X][i] = x + t * dx + u * t * (u * ax - t * bx);
                trial[Z][i] = z + t * dz + u * t * (u * az - t * bz);
            }
            double px = trial[X][i] - trial[X][i - 1], pz = trial[Z][i] - trial[Z][i - 1];
            if (px * dx + pz * dz <= 0) return false;
            way[i] = way[i - 1] + Math.hypot(px, pz);
            if (i >= 2) {
                double radius = 3 * Math.max(width, trial[WIDTH][i - 1]);
                if (radius * Math.abs(ChannelNetwork.menger(trial[X], trial[Z], i - 2, i - 1, i)) > 1) return false;
            }
        }
        double span = way[end] - way[from];
        return span > 2 * width && span <= CourseApproach.MAX_BLOCKS;
    }

    // For large turns a cubic can spend most of its curvature right at the pin.
    // Two tangent circular arcs distribute it over the approach instead.
    private static boolean biarc(double[][] line, double[] arc, int from, double lead, double exit, double width) {
        int end = arc.length - 1;
        double x = line[X][from], z = line[Z][from], dx = line[X][end] - x, dz = line[Z][end] - z;
        double ax = StrictMath.cos(lead), az = StrictMath.sin(lead);
        double bx = StrictMath.cos(exit), bz = StrictMath.sin(exit);
        double dot = dx * (ax + bx) + dz * (az + bz), square = dx * dx + dz * dz;
        double distance = square / (dot + Math.sqrt(dot * dot + 2 * square * Math.max(0, 1 - ax * bx - az * bz)));
        double mx = (dx + distance * (ax - bx)) * 0.5, mz = (dz + distance * (az - bz)) * 0.5;
        double a = 2 * (ax * mz - az * mx) / (mx * mx + mz * mz);
        double b = 2 * (bx * (dz - mz) - bz * (dx - mx)) / (square + mx * mx + mz * mz - 2 * (dx * mx + dz * mz));
        if (!(Math.max(Math.abs(a), Math.abs(b)) * 3 * width <= 1)) return false;
        double first = length(ax, az, mx, mz, a), second = length(bx, bz, dx - mx, dz - mz, b);
        for (int i = from + 1; i < end; i++) {
            double along = (arc[i] - arc[from]) / (arc[end] - arc[from]) * (first + second);
            boolean start = along <= first;
            double s = start ? along : along - first - second;
            double k = start ? a : -b;
            double forward = k == 0 ? s : StrictMath.sin(s * k) / k;
            double across = k == 0 ? 0 : (1 - StrictMath.cos(s * k)) / k;
            double u = start ? ax : bx, v = start ? az : bz;
            line[X][i] = (start ? x : x + dx) + u * forward - v * across;
            line[Z][i] = (start ? z : z + dz) + v * forward + u * across;
        }
        return true;
    }

    private static double length(double x, double z, double dx, double dz, double curvature) {
        return curvature == 0 ? Math.hypot(dx, dz)
            : 2 * StrictMath.atan2(x * dz - z * dx, x * dx + z * dz) / curvature;
    }
}
