package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;

/**
 * Priority-flood queue ordered by spill height, then node ID. Height keys can be inserted in any
 * order before the first pop and may equal or exceed the last popped height thereafter.
 * Each node has a stable, non-NaN level while queued. The caller lends the links array to the flood.
 */
final class SpillQueue {
    private final int[] links;
    private final int[] heads = new int[33];
    private final long[] nodes, words, groups;
    private float[] levels;
    private int last;
    private long pending, plateau;

    SpillQueue(int[] links) {
        this.links = links;
        nodes = new long[wordCount(links.length)];
        words = new long[wordCount(nodes.length)];
        groups = new long[wordCount(words.length)];
        if (groups.length > Long.SIZE) throw new IllegalArgumentException("Too many spill queue nodes");
        Arrays.fill(heads, -1);
    }

    private static int wordCount(int size) {
        return (size + 63) >>> 6;
    }

    void reset(float[] levels) {
        this.levels = levels;
        last = 0;
        if (pending != 0) {
            Arrays.fill(heads, -1);
            pending = 0;
        }
        if (plateau != 0) {
            Arrays.fill(nodes, 0);
            Arrays.fill(words, 0);
            Arrays.fill(groups, 0);
            plateau = 0;
        }
    }

    boolean isEmpty() {
        return (plateau | pending) == 0;
    }

    private static int rank(float level) {
        int bits = Float.floatToRawIntBits(level);
        if (bits == Integer.MIN_VALUE) bits = 0; // NodeHeap compares -0.0f and +0.0f as equal.
        return bits ^ ((bits >> 31) | Integer.MIN_VALUE);
    }

    void push(int node) {
        int key = rank(levels[node]);
        assert Integer.compareUnsigned(key, last) >= 0 : "Non-monotone spill level";
        insert(node, key);
    }

    private void insert(int node, int key) {
        int bucket = 32 - Integer.numberOfLeadingZeros(key ^ last);
        if (bucket == 0) {
            addToPlateau(node);
        } else {
            links[node] = heads[bucket];
            heads[bucket] = node;
            pending |= 1L << bucket;
        }
    }

    int pop() {
        return plateau != 0 ? popPlateau() : popBucket();
    }

    private int popBucket() {
        // The lowest nonempty radix bucket contains the next key. Rebasing to its least key
        // moves all its other entries to lower buckets and keeps all higher buckets valid.
        int bucket = Long.numberOfTrailingZeros(pending);
        int first = heads[bucket];
        heads[bucket] = -1;
        pending &= pending - 1;

        int best = first;
        int minimum = rank(levels[first]);
        for (int node = links[first]; node >= 0; node = links[node]) {
            int key = rank(levels[node]);
            if (Integer.compareUnsigned(key, minimum) < 0 || (key == minimum && node < best)) {
                minimum = key;
                best = node;
            }
        }
        last = minimum;
        for (int node = first; node >= 0;) {
            int next = links[node];
            if (node != best) insert(node, rank(levels[node]));
            node = next;
        }
        return best;
    }

    private void addToPlateau(int node) {
        // Each summary bit marks a nonempty word one level below it.
        int word = node >>> 6;
        long present = nodes[word];
        nodes[word] = present | (1L << (node & 63));
        if (present != 0) return;
        int group = word >>> 6;
        present = words[group];
        words[group] = present | (1L << (word & 63));
        if (present != 0) return;
        int top = group >>> 6;
        groups[top] |= 1L << (group & 63);
        plateau |= 1L << top;
    }

    private int popPlateau() {
        int top = Long.numberOfTrailingZeros(plateau);
        long groupBits = groups[top];
        int group = (top << 6) + Long.numberOfTrailingZeros(groupBits);
        long wordBits = words[group];
        int word = (group << 6) + Long.numberOfTrailingZeros(wordBits);
        long nodeBits = nodes[word];
        int node = (word << 6) + Long.numberOfTrailingZeros(nodeBits);

        if ((nodes[word] = nodeBits & (nodeBits - 1)) == 0) {
            if ((words[group] = wordBits & (wordBits - 1)) == 0) {
                if ((groups[top] = groupBits & (groupBits - 1)) == 0) plateau &= plateau - 1;
            }
        }
        return node;
    }
}
