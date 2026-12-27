package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import java.util.BitSet;
import java.util.function.Supplier;

import static raccoonman.reterraforged.world.worldgen.hydrology.v2.CourseLine.*;

/** Compare a steep corner with the ordinary course on these same nodes and the same ground. */
final class CourseCorners {
    private CourseCorners() {}

    static void restore(CourseLand land, CourseMotion.Banks banks, double[][] line, int[] station, BitSet fixed,
                        Supplier<double[][]> ordinary) {
        double[] arc = ChannelNetwork.arc(line);
        double[][] old = null;
        CourseArms arms = null;
        int last = arc.length - 1;
        for (int i = 1; i < last; i++) {
            if (fixed.get(i)) continue;
            double width = line[WIDTH][i];
            int a = i;
            while (a > 1 && arc[i] - arc[a - 1] < 2 * width) a--;
            double current = cosine(line, a, i);
            if (current > 0.5 || ChannelNetwork.slopeOver(line[WATER], arc, i, 3 * width) <= 0.01) continue;
            int first = Math.max(fixed.previousSetBit(i), ChannelNetwork.atOrBefore(arc, arc[a] - 4 * width));
            int end = Math.min(fixed.nextSetBit(i), ChannelNetwork.atOrAfter(arc, arc[i] + 4 * width));
            if (first >= a || end <= i) continue;
            if (old == null) old = ordinary.get();
            int p = Math.max(1, ChannelNetwork.atOrAfter(old[PARAM], line[PARAM][a]));
            int q = Math.min(old[X].length - 2, ChannelNetwork.atOrBefore(old[PARAM], line[PARAM][i]));
            if (q < p || cosine(old, p, q) <= current) continue;
            double[][] part = splice(line, old, arc, first, a, i, end);
            if (cosine(part, a - first, i - first) <= current) continue;
            if (!clear(line, part, banks, station, first, end)) continue;
            if (arms == null) arms = new CourseArms(land.rules, line, arc);
            if (arms.place(first, end, part, ChannelNetwork.arc(part)) != null) continue;
            System.arraycopy(part[X], 1, line[X], first + 1, end - first - 1);
            System.arraycopy(part[Z], 1, line[Z], first + 1, end - first - 1);
            fixed.set(first, end + 1);
            i = end;
        }
    }

    private static double cosine(double[][] rows, int first, int last) {
        double ax = rows[X][first] - rows[X][first - 1], az = rows[Z][first] - rows[Z][first - 1];
        double bx = rows[X][last + 1] - rows[X][last], bz = rows[Z][last + 1] - rows[Z][last];
        double length = Math.sqrt((ax * ax + az * az) * (bx * bx + bz * bz));
        return length > 0 ? (ax * bx + az * bz) / length : 1;
    }

    private static double[][] splice(double[][] line, double[][] old, double[] arc, int first, int a, int b, int end) {
        double[][] part = new double[line.length][];
        for (int r = 0; r < line.length; r++) part[r] = Arrays.copyOfRange(line[r], first, end + 1);
        for (int i = first + 1; i < end; i++) {
            double share = i < a ? Planform.smooth((arc[i] - arc[first]) / (arc[a] - arc[first]))
                : i > b ? Planform.smooth((arc[end] - arc[i]) / (arc[end] - arc[b])) : 1;
            for (int r = X; r <= Z; r++) {
                double position = ChannelNetwork.valueAt(old[r], old[PARAM], line[PARAM][i]);
                part[r][i - first] = line[r][i] + share * (position - line[r][i]);
            }
        }
        return part;
    }

    private static boolean clear(double[][] line, double[][] part, CourseMotion.Banks banks, int[] station, int first, int end) {
        for (int i = first + 1; i < end; i++) {
            if (banks.check(station[i], part, i - first) != null) return false;
        }
        // The two fixed endpoints keep their levels, but the direction across each bank changed.
        for (int i = first; i <= end; i += end - first) {
            if (i == 0 || i == line[X].length - 1) continue;
            double[][] joint = new double[line.length][3];
            for (int r = 0; r < line.length; r++) {
                joint[r][0] = i == first ? line[r][i - 1] : part[r][i - first - 1];
                joint[r][1] = line[r][i];
                joint[r][2] = i == end ? line[r][i + 1] : part[r][1];
            }
            if (banks.check(station[i], joint, 1) != null) return false;
        }
        return true;
    }
}
