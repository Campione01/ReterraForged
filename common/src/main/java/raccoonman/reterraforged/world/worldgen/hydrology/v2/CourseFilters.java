package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import static raccoonman.reterraforged.world.worldgen.hydrology.v2.CourseLine.X;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.CourseLine.Z;

/** One set of station intervals for both banks, their requested swing and successive rounds of the same fade. */
final class CourseFilters {
    static final class Bell {
        private final double[][] stored;
        private final double[] arc;
        private final int count;
        double meanX, meanZ;

        Bell(double[][] stored, double[] arc) {
            this.stored = stored;
            this.arc = arc;
            count = arc.length;
        }

        void average(int i, double width, double share) {
            // (1 - t^2)^3 over three standard deviations: a bell curve in plain arithmetic that ends.
            double reach = 3 * width * share, sumX = 0, sumZ = 0, sum = 0;
            for (int q = i; q >= 0 && arc[i] - arc[q] < reach; q--) {
                double weight = weight((arc[i] - arc[q]) / reach, q);
                sumX += weight * stored[X][q];
                sumZ += weight * stored[Z][q];
                sum += weight;
            }
            for (int q = i + 1; q < count && arc[q] - arc[i] < reach; q++) {
                double weight = weight((arc[q] - arc[i]) / reach, q);
                sumX += weight * stored[X][q];
                sumZ += weight * stored[Z][q];
                sum += weight;
            }
            // Beyond an end the line goes on as its point reflection, so a straight river stays straight up to its end.
            for (int q = 1; q < count && arc[i] + arc[q] < reach; q++) {
                double weight = weight((arc[i] + arc[q]) / reach, q);
                sumX += weight * (2 * stored[X][0] - stored[X][q]);
                sumZ += weight * (2 * stored[Z][0] - stored[Z][q]);
                sum += weight;
            }
            int end = count - 1;
            for (int q = end - 1; q >= 0 && 2 * arc[end] - arc[i] - arc[q] < reach; q--) {
                double weight = weight((2 * arc[end] - arc[i] - arc[q]) / reach, q);
                sumX += weight * (2 * stored[X][end] - stored[X][q]);
                sumZ += weight * (2 * stored[Z][end] - stored[Z][q]);
                sum += weight;
            }
            meanX = sum > 0 ? sumX / sum : stored[X][i];
            meanZ = sum > 0 ? sumZ / sum : stored[Z][i];
        }

        private double weight(double t, int q) {
            double bell = 1 - t * t;
            double blocks = 0.5 * (arc[Math.min(count - 1, q + 1)] - arc[Math.max(0, q - 1)]);
            return bell * bell * bell * blocks;
        }
    }

    private final double[] arc, prefix;
    private final int[] first, last, start, end;

    CourseFilters(double[] arc) {
        this.arc = arc;
        prefix = new double[arc.length + 1];
        first = new int[arc.length];
        last = new int[arc.length];
        start = new int[arc.length];
        end = new int[arc.length];
    }

    /** Both ends may retreat when the width changes. The minimum compares differences, the average compares positions. */
    void plan(double[] radius) {
        int a = 0, b = 0, n = arc.length;
        for (int i = 0; i < n; i++) {
            while (a > 0 && arc[i] - arc[a - 1] <= radius[i]) a--;
            while (arc[i] - arc[a] > radius[i]) a++;
            while (b + 1 < n && arc[b + 1] - arc[i] <= radius[i]) b++;
            while (arc[b] - arc[i] > radius[i]) b--;
            first[i] = a;
            last[i] = b;
        }
        halfReach(radius);
    }

    void halfReach(double[] radius) {
        bounds(arc, radius, 0.5, start, end);
    }

    private static void bounds(double[] arc, double[] radius, double scale, int[] start, int[] end) {
        int a = 0, b = 0, n = arc.length;
        for (int i = 0; i < n; i++) {
            double span = scale * radius[i], low = arc[i] - span, high = arc[i] + span;
            while (a > 0 && arc[a - 1] >= low) a--;
            while (arc[a] < low) a++;
            while (b + 1 < n && arc[b + 1] <= high) b++;
            while (arc[b] > high) b--;
            start[i] = a;
            end[i] = b + 1;
        }
    }

    double[] lowest(double[] values) {
        double[] result = new double[arc.length];
        int left = 0, right = 0, least = 0;
        for (int i = 0; i < result.length; i++) {
            int a = first[i], b = last[i];
            if (least < a || least > b) {
                least = a;
                right = a;
                left = a;
            }
            for (int j = a; j < left; j++) if (values[j] < values[least]) least = j;
            for (int j = right + 1; j <= b; j++) if (values[j] <= values[least]) least = j;
            result[i] = values[least];
            left = a;
            right = b;
        }
        return result;
    }

    /** One full-width pass over the activity of a moving river. Overwrites the raw activity. */
    static double[] average(double[] values, double[] arc, double[] radius) {
        int[] a = new int[arc.length], b = new int[arc.length];
        bounds(arc, radius, 1, a, b);
        average(values, a, b, new double[arc.length + 1]);
        return values;
    }

    private static void average(double[] values, int[] start, int[] end, double[] prefix) {
        for (int i = 0; i < start.length; i++) prefix[i + 1] = prefix[i] + values[i];
        for (int i = 0; i < start.length; i++) values[i] = (prefix[end[i]] - prefix[start[i]]) / (end[i] - start[i]);
    }

    /** Two passes over half the reach leave no corner where values begin to fall or rise. */
    void smooth(double[] values) {
        average(values, start, end, prefix);
        average(values, start, end, prefix);
    }

    double[] faded(double[] most) {
        double[] result = lowest(most);
        smooth(result);
        for (int i = 0; i < result.length; i++) result[i] = Math.min(result[i], most[i]);
        return result;
    }
}
