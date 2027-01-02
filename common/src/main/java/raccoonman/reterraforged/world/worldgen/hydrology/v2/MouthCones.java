package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;

/**
 * Real distances over a grid of columns. Each column knows the one that it measures from and passes it on to its neighbours, so a line of
 * equal distance bends round a corner as it does on paper instead of following the faces of the columns. One thread.
 */
final class MouthCones {
    /** Parts of a block in which depths and distances count here, those of a stored column. */
    static final int UNITS = (int) (1 / DeltaColumns.HEIGHT_QUANTUM);

    private final int stride;
    private final int[] from;

    MouthCones(int stride, int size) {
        this.stride = stride;
        from = new int[size];
    }

    static long bytes(int size, HeapRegions regions) { return 32 + regions.array((long) Integer.BYTES * size); }

    /** Every column measures from itself. */
    void own() { Arrays.setAll(from, i -> i); }

    /** No column has anything to measure from. */
    void none() { Arrays.fill(from, -1); }

    void take(int i, int source) { from[i] = source; }

    /** The column that this one measures from in the end, -1 without any. */
    int source(int i) {
        while (from[i] != i) {
            if (from[i] < 0) return -1;
            i = from[i] = from[from[i]];
        }
        return i;
    }

    /** From one column to another, in {@link #UNITS} of a block and never more than it is. */
    int away(int a, int b) {
        long dx = a % stride - b % stride, dz = a / stride - b / stride;
        return (int) (UNITS * Math.sqrt(dx * dx + dz * dz));
    }

    /** Takes over the source of a neighbour where that lies nearer than its own and nearer than the limit. */
    boolean nearer(int i, int neighbour, int limit) {
        int s = from[neighbour];
        if (s < 0 || s == from[i]) return false;
        int away = away(i, s);
        if (away >= limit || from[i] >= 0 && away >= away(i, from[i])) return false;
        from[i] = s;
        return true;
    }
}
