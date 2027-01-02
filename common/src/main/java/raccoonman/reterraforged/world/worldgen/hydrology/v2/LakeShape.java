package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.IntUnaryOperator;

/**
 * Shape of a lake at a given level: the nodes connected to the lake's deepest node (8-neighbour) whose bed lies below the
 * level, inside an allowed mask. Reports area in nodes, perimeter in 4-neighbour edges, compactness {@code 4 pi A / P^2}
 * (about 0.6 for a disc, 0.79 for a square, about 0.14 for a 2 x 40 valley lake) and arms: the connected parts of the lake
 * farther than half its maximum geodesic distance from the deepest node (1 for a disc, 2 for a valley lake, k for a star of k
 * radial arms).
 */
public final class LakeShape {
    public int area;
    public int perimeter;
    public int arms;

    // Shallow fingers still belong to the lake. Only substantial arms may trigger or prolong a cut.
    static final int MIN_ARM_NODES = 32;
    int shapingArms;

    public double compactness() {
        return perimeter == 0 ? 0.0 : 4.0 * Math.PI * area / ((double) perimeter * perimeter);
    }

    /** Scratch shared by repeated measurements: one bit per node of a lattice of {@code n} nodes, and a queue as long as the largest lake. */
    public static final class Scratch {
        // Nodes reached and not yet counted into an arm. Clear between measurements.
        private final long[] open;
        private int[] queue = new int[256];
        // Queue position at which each distance from the deepest node starts.
        private int[] from = new int[64];
        private int tail;

        public Scratch(int n) { open = new long[Math.ceilDiv(n, Long.SIZE)]; }

        private boolean has(int node) { return (open[node >>> 6] & 1L << node) != 0; }

        private void take(int node) { open[node >>> 6] &= ~(1L << node); }

        private void put(int node) {
            open[node >>> 6] |= 1L << node;
            if (tail == queue.length) queue = Arrays.copyOf(queue, 2 * tail);
            queue[tail++] = node;
        }
    }

    /** Height of a node's lake bed in blocks, without its mobile cover. */
    @FunctionalInterface
    interface Bed {
        float at(int node);
    }

    public static LakeShape measure(Lattice lat, float[] bed, int pit, float level, int[] mask, int allowed, Scratch s) {
        return measure(lat, node -> bed[node], pit, level, node -> mask[node], allowed, s);
    }

    static LakeShape measure(Lattice lat, Bed bed, int pit, float level, IntUnaryOperator mask, int allowed, Scratch s) {
        LakeShape shape = new LakeShape();
        for (int start : shape.grow(lat, bed, pit, level, mask, allowed, s)) {
            if (!s.has(start)) continue;
            shape.arms++;
            if (part(lat, start, s) >= MIN_ARM_NODES) shape.shapingArms++;
        }
        return shape;
    }

    /** The arms that {@link #measure} counts, as node lists in the order in which they are found. */
    static List<int[]> arms(Lattice lat, Bed bed, int pit, float level, IntUnaryOperator mask, int allowed, Scratch s) {
        List<int[]> arms = new ArrayList<>();
        for (int start : new LakeShape().grow(lat, bed, pit, level, mask, allowed, s)) {
            if (s.has(start)) arms.add(Arrays.copyOf(s.queue, part(lat, start, s)));
        }
        return arms;
    }

    // Returns the nodes farther than half the maximum distance, nearest first, and leaves only them open.
    private int[] grow(Lattice lat, Bed bed, int pit, float level, IntUnaryOperator mask, int allowed, Scratch s) {
        int[] off = lat.offset;
        int head = 0, levels = 0;
        s.tail = 0;
        s.put(pit);
        while (head < s.tail) {
            if (levels == s.from.length) s.from = Arrays.copyOf(s.from, 2 * levels);
            s.from[levels++] = head;
            for (int end = s.tail; head < end; ) {
                int c = s.queue[head++];
                area++;
                for (int k = 0; k < 8; k++) {
                    int j = c + off[k];
                    boolean inside = mask.applyAsInt(j) == allowed && bed.at(j) < level;
                    if ((k & 1) == 0 && !inside) perimeter++;
                    if (inside && !s.has(j)) s.put(j);
                }
            }
        }
        int threshold = Math.max(2, (levels - 1) / 2);
        int cut = threshold + 1 < levels ? s.from[threshold + 1] : s.tail;
        for (int q = 0; q < cut; q++) s.take(s.queue[q]);
        return Arrays.copyOfRange(s.queue, cut, s.tail);
    }

    // Moves the open nodes connected to start into the queue and returns their number.
    private static int part(Lattice lat, int start, Scratch s) {
        int[] off = lat.offset, queue = s.queue;
        int head = 0, tail = 0;
        queue[tail++] = start;
        s.take(start);
        while (head < tail) {
            int c = queue[head++];
            for (int k = 0; k < 8; k++) {
                int j = c + off[k];
                if (!s.has(j)) continue;
                s.take(j);
                queue[tail++] = j;
            }
        }
        return tail;
    }
}
