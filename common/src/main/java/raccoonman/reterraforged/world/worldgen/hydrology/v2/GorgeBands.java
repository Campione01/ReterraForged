package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;

import static raccoonman.reterraforged.world.worldgen.hydrology.v2.GorgeCourses.*;

/** Select complete plateau stretches. Only missing relief can be bridged, never a lake, divide or steep reach. */
final class GorgeBands {
    private static final double MAX_GAP_WIDTHS = 2;

    private GorgeBands() {}

    /** Null is a qualifying station. A gap occupies the half links either side of its stations. */
    static void select(Reason[] reason, double[] arc, double[] width) {
        int n = reason.length;
        double[] along = new double[n];
        for (int i = 1; i < n; i++) {
            along[i] = along[i - 1] + 2 * (arc[i] - arc[i - 1]) / (width[i] + width[i - 1]);
        }
        int[] score = new int[n + 1], maximum = new int[n + 1];
        for (int i = 0; i < n;) {
            if (reason[i] != null) { i++; continue; }
            int first = i++;
            while (i < n) {
                if (reason[i] == null) { i++; continue; }
                if (reason[i] != Reason.RELIEF) break;
                int low = i;
                while (i < n && reason[i] == Reason.RELIEF) i++;
                if (i == n || reason[i] != null || 0.5 * (along[i] + along[i - 1] - along[low] - along[low - 1]) > MAX_GAP_WIDTHS) {
                    choose(reason, along, score, maximum, first, low);
                    first = i;
                    break;
                }
            }
            if (first < i) choose(reason, along, score, maximum, first, i);
        }
    }

    // One credit per good station, nine spent per low one. Take the longest admissible extension of each head.
    private static void choose(Reason[] reason, double[] along, int[] score, int[] maximum, int first, int end) {
        score[first] = 0;
        for (int i = first; i < end; i++) score[i + 1] = score[i] + (reason[i] == null ? 1 : -9);
        maximum[end] = score[end];
        for (int i = end - 1; i > first; i--) {
            maximum[i] = reason[i - 1] == null ? Math.max(score[i], maximum[i + 1]) : maximum[i + 1];
        }
        for (int a = first, min = first; a < end;) {
            if (reason[a] != null) { a++; continue; }
            while (min < end && along[min] - along[a] < TWO_BENDS_WIDTHS) min++;
            if (min == end || maximum[min + 1] < score[a]) {
                reason[a++] = Reason.SHORT;
                continue;
            }
            int b = end;
            while (reason[b - 1] != null || score[b] < score[a]) b--;
            Arrays.fill(reason, a, b, null);
            a = b;
        }
    }
}
