package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import java.util.Objects;
import java.util.function.LongConsumer;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.Terminal;

/** Shared rank index. Active slots follow leaf order, including every explicitly fixed terminal. */
final class AdaptiveFlowIndex {
    private static final long FIXED_BYTES = 64;
    final int nodes, size;
    private final int gapStart;
    private final long[] marked;
    // With a bitmap this is the rank before each word. Without one it lists scattered inactive nodes.
    private final int[] first;

    private AdaptiveFlowIndex(int nodes, int size, int gapStart, long[] marked, int[] first) {
        this.nodes = nodes;
        this.size = size;
        this.gapStart = gapStart;
        this.marked = marked;
        this.first = first;
    }

    static AdaptiveFlowIndex build(AdaptiveLeaves leaves, SolveControl control, LongConsumer admission) {
        int nodes = leaves.size(), size = 0, firstHole = nodes, lastHole = -1;
        for (int node = 0; node < nodes; node++) {
            if ((node & 1023) == 0) control.check();
            if (active(leaves, node)) size++;
            else {
                if (firstHole == nodes) firstHole = node;
                lastHole = node;
            }
        }
        int holes = nodes - size;
        if (holes == 0 || lastHole - firstHole + 1 == holes) {
            // Identity, empty, and one contiguous gap all need no arrays, including a single missing leaf.
            admission.accept(FIXED_BYTES);
            return new AdaptiveFlowIndex(nodes, size, firstHole, null, null);
        }
        int words = Math.ceilDiv(nodes, Long.SIZE);
        long holeBytes = AdaptiveFlowStorage.arrayBytes(4L * holes);
        long bitmapBytes = bitmapBytes(words);
        if (holeBytes < bitmapBytes) {
            admission.accept(FIXED_BYTES + holeBytes);
            int[] missing = new int[holes];
            int at = 0;
            for (int node = firstHole; node <= lastHole; node++) {
                if ((node & 1023) == 0) control.check();
                if (!active(leaves, node)) missing[at++] = node;
            }
            return new AdaptiveFlowIndex(nodes, size, firstHole, null, missing);
        }
        admission.accept(FIXED_BYTES + bitmapBytes);
        var index = new AdaptiveFlowIndex(nodes, size, firstHole, new long[words], new int[words]);
        int slot = 0;
        for (int word = 0; word < words; word++) {
            if ((word & 15) == 0) control.check();
            long mask = 0;
            int begin = word << 6;
            for (int bit = 0, length = Math.min(64, nodes - begin); bit < length; bit++) {
                if (active(leaves, begin + bit)) mask |= 1L << bit;
            }
            index.marked[word] = mask;
            index.first[word] = slot;
            slot += Long.bitCount(mask);
        }
        return index;
    }

    private static boolean active(AdaptiveLeaves leaves, int node) {
        return leaves.owned(node) != 0 || leaves.terminal(node) != Terminal.NONE;
    }

    private static long bitmapBytes(int words) {
        return AdaptiveFlowStorage.arrayBytes(8L * words) + AdaptiveFlowStorage.arrayBytes(4L * words);
    }

    static long maximumBytes(int leaves) { return FIXED_BYTES + bitmapBytes(Math.ceilDiv(leaves, Long.SIZE)); }

    long retainedBytes() {
        if (first == null) return FIXED_BYTES;
        return FIXED_BYTES + (marked == null ? AdaptiveFlowStorage.arrayBytes(4L * first.length) : bitmapBytes(first.length));
    }
    long payloadBytes() { return first == null ? 0 : (marked == null ? 4L : 12L) * first.length; }

    int slot(int node) {
        Objects.checkIndex(node, nodes);
        if (marked == null) {
            if (node < gapStart) return node;
            int holes = nodes - size;
            if (first == null) return node - gapStart < holes ? -1 : node - holes;
            if (node > first[holes - 1]) return node - holes;
            int at = Arrays.binarySearch(first, node);
            return at >= 0 ? -1 : node - (-at - 1);
        }
        int group = node >>> 6;
        long bit = 1L << node, mask = marked[group];
        return (mask & bit) == 0 ? -1 : first[group] + Long.bitCount(mask & (bit - 1));
    }

    /** One select per contiguous band. Successive active leaves use next/previous instead. */
    int node(int slot) {
        Objects.checkIndex(slot, size);
        if (marked == null) {
            if (slot < gapStart) return slot;
            if (first == null) return slot + (nodes - size);
            return selectAmongHoles(slot);
        }
        int low = 0, high = first.length;
        while (low + 1 < high) {
            int mid = (low + high) >>> 1;
            if (first[mid] <= slot) low = mid;
            else high = mid;
        }
        return (low << 6) + Long.numberOfTrailingZeros(Long.expand(1L << (slot - first[low]), marked[low]));
    }

    int next(int node) {
        int next = node + 1;
        if (next == nodes) return next;
        if (marked == null) {
            if (next < gapStart) return next;
            if (first == null) return next == gapStart ? next + (nodes - size) : next;
            if (next > first[first.length - 1]) return next;
            int hole = Arrays.binarySearch(first, next);
            return hole < 0 ? next : selectAmongHoles(next - hole);
        }
        int group = next >>> 6;
        long mask = marked[group] & (-1L << next);
        while (mask == 0 && ++group < marked.length) mask = marked[group];
        return mask == 0 ? nodes : (group << 6) + Long.numberOfTrailingZeros(mask);
    }

    int previous(int node) {
        if (node == 0) return -1;
        if (marked == null) {
            int previous = node - 1;
            if (previous < gapStart) return previous;
            if (first == null) return previous - gapStart < nodes - size ? gapStart - 1 : previous;
            if (previous > first[first.length - 1]) return previous;
            int hole = Arrays.binarySearch(first, previous);
            return hole < 0 ? previous : selectAmongHoles(previous - hole - 1);
        }
        int group = (node - 1) >>> 6;
        long mask = marked[group] & (-1L >>> -node);
        while (mask == 0 && --group >= 0) mask = marked[group];
        return mask == 0 ? -1 : (group << 6) + 63 - Long.numberOfLeadingZeros(mask);
    }

    /** Hole i is preceded by first[i] - i active leaves. Also handles the two iteration sentinels. */
    private int selectAmongHoles(int slot) {
        int low = 0, high = first.length;
        while (low < high) {
            int middle = (low + high) >>> 1;
            if (first[middle] - middle <= slot) low = middle + 1;
            else high = middle;
        }
        return slot + low;
    }
}
