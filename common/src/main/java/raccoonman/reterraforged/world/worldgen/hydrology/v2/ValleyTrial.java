package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import java.util.BitSet;

/** Contract only columns which are already in the queue before the first
 * extraction at their height, for every possible trial in this group. */
final class ValleyTrial {
    private static final int VARIABLE = -1;
    private static final int OPEN = 1;
    private static final int FIXED = 2;
    private static final int KEEP = 3;
    private static final int BORDER = 4;

    private ValleyTrial() {}

    // scratch and queue are full-size buffers borrowed from the discovery flood.
    // Mark every open B-spline support, including nodes authorized by other panels.
    static int select(int edge, float[] ground, float[] level, BitSet mutable, BitSet hot,
                      int[] scratch, int[] queue) {
        int tail = 0;
        int size = ground.length;
        Arrays.fill(scratch, 0);
        for (int k = 0; k < size; k++) {
            if (mutable.get(k) && Float.isFinite(ground[k])) scratch[k] = VARIABLE;
            else if (exit(k, edge, size, ground[k])) {
                scratch[k] = FIXED;
                queue[tail++] = k;
            }
        }
        // A path through unchanged heights with nondecreasing original escape
        // labels bounds every trial from above. A STRICT last step into dry
        // ground guarantees a self crest even if another outlet later improves.
        for (int head = 0; head < tail; head++) {
            int k = queue[head];
            if (k >= edge) tail = prove(k - edge, level[k], ground, level, scratch, queue, tail);
            if (k % edge > 0) tail = prove(k - 1, level[k], ground, level, scratch, queue, tail);
            if (k % edge < edge - 1) tail = prove(k + 1, level[k], ground, level, scratch, queue, tail);
            if (k + edge < size) tail = prove(k + edge, level[k], ground, level, scratch, queue, tail);
        }

        // Components not meeting either mask cannot contribute a fresh or broken
        // column. Leave one fixed ring around all remaining components.
        tail = 0;
        for (int k = 0; k < size; k++) {
            if (scratch[k] == VARIABLE || hot.get(k)) {
                scratch[k] = KEEP;
                queue[tail++] = k;
            }
        }
        for (int head = 0; head < tail; head++) {
            int k = queue[head];
            if (k >= edge) tail = include(k - edge, scratch, queue, tail);
            if (k % edge > 0) tail = include(k - 1, scratch, queue, tail);
            if (k % edge < edge - 1) tail = include(k + 1, scratch, queue, tail);
            if (k + edge < size) tail = include(k + edge, scratch, queue, tail);
        }
        int n = 0;
        for (int k = 0; k < size; k++) {
            if (scratch[k] < KEEP) continue;
            queue[n++] = scratch[k] == BORDER || exit(k, edge, size, ground[k]) ? ~k : k;
        }
        return n;
    }

    private static boolean exit(int k, int edge, int size, float ground) {
        return k < edge || k >= size - edge || k % edge == 0 || k % edge == edge - 1 || !Float.isFinite(ground);
    }

    private static int prove(int k, float from, float[] ground, float[] level, int[] state, int[] queue, int tail) {
        if (state[k] == VARIABLE || level[k] < from) return tail;
        if (state[k] == 0) {
            queue[tail++] = k;
            state[k] = OPEN;
        }
        if (ground[k] > from) state[k] = FIXED;
        return tail;
    }

    private static int include(int k, int[] state, int[] queue, int tail) {
        if (state[k] == FIXED) state[k] = BORDER;
        else if (state[k] < KEEP) {
            queue[tail++] = k;
            state[k] = KEEP;
        }
        return tail;
    }

    static int index(int code) { return code < 0 ? ~code : code; }
}
