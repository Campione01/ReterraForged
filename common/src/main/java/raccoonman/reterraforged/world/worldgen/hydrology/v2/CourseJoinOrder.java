package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import java.util.BitSet;
import java.util.Comparator;
import java.util.List;

import static raccoonman.reterraforged.world.worldgen.hydrology.v2.CourseLine.*;

/** Breadth first from the sea and lakes. At a shared pin, let the downstream approach choose first. */
final class CourseJoinOrder {
    private CourseJoinOrder() {}

    static void byPlace(List<RiverCourses.River> rivers, int[] prior, int[] order, BitSet changed) {
        int n = rivers.size();
        int[] offset = new int[n + 2];
        for (var r : rivers) offset[r.receiver() + 2]++;
        for (int i = 1; i < offset.length; i++) offset[i] += offset[i - 1];
        Integer[] children = new Integer[n];
        int[] next = offset.clone();
        for (int i = 0; i < n; i++) children[next[rivers.get(i).receiver() + 1]++] = i;
        Comparator<Integer> byStation = Comparator.comparingInt((Integer i) -> rivers.get(i).join())
            .thenComparingDouble(i -> -along(rivers, rivers.get(i)))
            .thenComparing((a, b) -> compare(rivers.get(a).rows(), rivers.get(b).rows()));
        int written = 0;
        for (int at = -1; at < written; at++) {
            int group = at < 0 ? 0 : order[at] + 1;
            int first = offset[group], end = offset[group + 1];
            if (end > first + 1) Arrays.sort(children, first, end, byStation);
            for (int i = first; i < end; i++) {
                int k = children[i];
                int previous = i > first && group > 0 && rivers.get(children[i - 1]).join() == rivers.get(k).join()
                    ? children[i - 1] : -1;
                if (changed != null && (order[written] != k || prior[k] != previous)) changed.set(k);
                prior[k] = previous;
                order[written++] = k;
            }
        }
        if (written != n) throw new IllegalStateException("Rivers receive each other");
    }

    static void byNetwork(List<RiverCourses.River> rivers, int[] order) {
        int count = rivers.size(), at = 0;
        var placed = new BitSet(count);
        while (at < count) {
            int before = at;
            for (int k = 0; k < count; k++) {
                int receiver = rivers.get(k).receiver();
                if (placed.get(k) || receiver >= 0 && !placed.get(receiver)) continue;
                placed.set(k);
                order[at++] = k;
            }
            if (at == before) throw new IllegalStateException("Rivers receive each other");
        }
    }

    private static double along(List<RiverCourses.River> rivers, RiverCourses.River r) {
        if (r.receiver() < 0) return 0;
        var trunk = rivers.get(r.receiver()).rows();
        int pin = r.join(), a = Math.max(0, pin - 1), b = Math.min(trunk[X].length - 1, pin + 1);
        int tail = r.tail() >= 0 ? r.tail() : Math.max(0, r.mouth() - 1);
        return (r.rows()[X][tail] - trunk[X][pin]) * (trunk[X][b] - trunk[X][a])
            + (r.rows()[Z][tail] - trunk[Z][pin]) * (trunk[Z][b] - trunk[Z][a]);
    }

    private static int compare(double[][] a, double[][] b) {
        for (int i = 0; i < a.length; i++) {
            int difference = Arrays.compare(a[i], b[i]);
            if (difference != 0) return difference;
        }
        return 0;
    }
}
