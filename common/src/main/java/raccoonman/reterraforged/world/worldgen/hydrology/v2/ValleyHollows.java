package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import java.util.BitSet;

/** The columns of the hollows of one window, row by row, as runs. A bitmap of the widest window takes 74 KB. */
final class ValleyHollows {
    // The first column of each run and the one behind its last, ascending.
    private final int[] ends;

    private ValleyHollows(int[] ends) { this.ends = ends; }

    static ValleyHollows none() { return new ValleyHollows(new int[0]); }

    static ValleyHollows of(BitSet columns) {
        int[] ends = new int[16];
        int n = 0;
        for (int k = columns.nextSetBit(0); k >= 0; k = columns.nextSetBit(k)) {
            if (n == ends.length) ends = Arrays.copyOf(ends, 2 * n);
            ends[n++] = k;
            ends[n++] = k = columns.nextClearBit(k);
        }
        return new ValleyHollows(Arrays.copyOf(ends, n));
    }

    boolean isEmpty() { return ends.length == 0; }

    boolean get(int k) {
        int at = Arrays.binarySearch(ends, k);
        // The last entry up to this column has an even place when it is the first column of a run.
        return ((at < 0 ? ~at - 1 : at) & 1) == 0;
    }

    /** Its room beside the panel. The panel's own charge covers an empty one. */
    long bytes() { return ends.length == 0 ? 0 : 40 + 4L * ends.length; }
}
