package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;

/** Minimax relaxations never insert a key below the last pop. Equal levels use ascending active slot. */
abstract class AdaptiveFloodQueue {
    final float[] levels;
    final AdaptiveFlowStorage.Budget budget;

    private AdaptiveFloodQueue(float[] levels, AdaptiveFlowStorage.Budget budget) {
        this.levels = levels;
        this.budget = budget;
    }

    static long queueBytes(int active, int edges) {
        if (active >= 1024) return Radix.BYTES;
        int capacity = Math.max(16, active);
        while (capacity < active + edges) capacity *= 2;
        return 2 * (AdaptiveFlowStorage.arrayBytes(4L * capacity) + AdaptiveFlowStorage.arrayBytes(2L * capacity));
    }

    static AdaptiveFloodQueue create(AdaptiveLeafFlow.Fields flow, AdaptiveFlowStorage.Budget budget, SolveControl control) {
        if (flow.spill.length < 1024) return new Heap(flow.spill, budget);
        // At this size the original heap reserves 8,256 bytes before its first push.
        budget.add(Radix.BYTES, Radix.PAYLOAD);
        return new Radix(flow.spill, flow.receiver, flow.outlet, flow.downstream, budget, control);
    }

    abstract void push(int slot, float previous, float level);
    abstract boolean isEmpty();
    abstract int pop();
    abstract void release();
    void finishSamples() {}

    private static final class Heap extends AdaptiveFloodQueue {
        private final NodeHeap heap;
        private int capacity;

        Heap(float[] levels, AdaptiveFlowStorage.Budget budget) {
            super(levels, budget);
            capacity = Math.max(16, levels.length);
            budget.add(2 * AdaptiveFlowStorage.arrayBytes(4L * capacity), 8L * capacity);
            heap = new NodeHeap(capacity);
        }

        @Override void push(int slot, float previous, float level) {
            if (heap.size() < capacity) {
                heap.push(level, slot);
                return;
            }
            int next = Math.multiplyExact(capacity, 2);
            budget.add(2 * AdaptiveFlowStorage.arrayBytes(4L * next), 8L * next);
            heap.push(level, slot);
            budget.release(2 * AdaptiveFlowStorage.arrayBytes(4L * capacity), 8L * capacity);
            capacity = next;
        }

        @Override boolean isEmpty() { return heap.isEmpty(); }
        @Override int pop() {
            float queued = heap.firstKey();
            int slot = heap.pop();
            return queued == levels[slot] ? slot : -1;
        }
        @Override void release() { budget.release(2 * AdaptiveFlowStorage.arrayBytes(4L * capacity), 8L * capacity); }
    }

    /** Four radix digits. A future bucket is split only at a more significant byte than all its destinations.
     * One outstanding entry per slot permits true decrease-key. The two link columns end entirely zero, as
     * required by parallel flat ranking. The downstream scratch is first borrowed after all sample commits. */
    static final class Radix extends AdaptiveFloodQueue {
        private static final int BUCKETS = 4 * 256, WORDS = BUCKETS / Long.SIZE, DEPTH = 7;
        static final long PAYLOAD = 4L * BUCKETS + 8L * WORDS + 4L * DEPTH;
        static final long BYTES = 128 + AdaptiveFlowStorage.arrayBytes(4L * BUCKETS)
            + AdaptiveFlowStorage.arrayBytes(8L * WORDS) + AdaptiveFlowStorage.arrayBytes(4L * DEPTH);
        private final int[] previous, next, ties;
        private final int[] heads = new int[BUCKETS], offsets = new int[DEPTH];
        private final long[] occupied = new long[WORDS];
        private final SolveControl control;
        private final int top;
        private int last, nonempty;

        Radix(float[] levels, int[] previous, int[] next, int[] ties, AdaptiveFlowStorage.Budget budget, SolveControl control) {
            super(levels, budget);
            this.previous = previous;
            this.next = next;
            this.ties = ties;
            this.control = control;
            int depth = 0;
            for (int words = Math.ceilDiv(levels.length, Integer.SIZE); words > 1; words = Math.ceilDiv(words, Integer.SIZE)) {
                offsets[depth + 1] = offsets[depth] + words;
                depth++;
            }
            top = depth;
        }

        @Override void finishSamples() {
            // No finite input has unsigned rank zero, so no seed can write the bitmap during sample classification.
            Arrays.fill(ties, 0, offsets[top] + 1, 0);
        }

        private static int key(float level) {
            int bits = Float.floatToRawIntBits(level == 0.0f ? 0.0f : level);
            return bits ^ ((bits >> 31) | Integer.MIN_VALUE);
        }

        private int bucket(int key) {
            int shift = (31 - Integer.numberOfLeadingZeros(key ^ last)) & 24;
            return (shift << 5) | ((key >>> shift) & 255);
        }

        @Override void push(int slot, float old, float level) {
            int key = key(level);
            int destination = key == last ? -1 : bucket(key);
            if (old != Float.POSITIVE_INFINITY) {
                // A strict improvement is >= last and < old, so the old entry is still in a future bucket.
                int source = bucket(key(old));
                if (source == destination) return;
                unlink(slot, source);
            }
            add(slot, destination);
        }

        private void unlink(int slot, int bucket) {
            int before = previous[slot], after = next[slot];
            if (before == 0) {
                heads[bucket] = after;
                if (after == 0) clearBucket(bucket);
            } else next[before - 1] = after;
            if (after != 0) previous[after - 1] = before;
        }

        private void add(int slot, int bucket) {
            previous[slot] = 0;
            if (bucket < 0) {
                next[slot] = 0;
                for (int depth = 0, bit = slot; ; depth++, bit >>>= 5) {
                    int word = offsets[depth] + (bit >>> 5), prior = ties[word];
                    ties[word] = prior | (1 << bit);
                    if (prior != 0 || depth == top) return;
                }
            }
            int head = heads[bucket], link = slot + 1;
            next[slot] = head;
            if (head != 0) previous[head - 1] = link;
            else {
                int group = bucket >>> 6;
                occupied[group] |= 1L << bucket;
                nonempty |= 1 << group;
            }
            heads[bucket] = link;
        }

        @Override boolean isEmpty() { return nonempty == 0 && ties[offsets[top]] == 0; }

        @Override int pop() {
            while (ties[offsets[top]] == 0) {
                int group = Integer.numberOfTrailingZeros(nonempty);
                int bucket = (group << 6) + Long.numberOfTrailingZeros(occupied[group]);
                int slot = heads[bucket] - 1;
                heads[bucket] = 0;
                clearBucket(bucket);
                int firstKey = key(levels[slot]);
                if (next[slot] == 0) {
                    last = firstKey;
                    return slot;
                }
                // All entries agree through this byte. Setting lower bytes to zero places the new bound
                // below the whole bucket and strictly above the old bound, without scanning for the minimum.
                last = firstKey & (-1 << ((bucket >>> 8) << 3));
                int moved = 0;
                do {
                    if ((moved++ & 1023) == 0) control.check();
                    int after = next[slot], key = key(levels[slot]);
                    add(slot, key == last ? -1 : bucket(key));
                    slot = after - 1;
                } while (slot >= 0);
            }
            int index = 0;
            for (int depth = top; depth >= 0; depth--) {
                index = (index << 5) + Integer.numberOfTrailingZeros(ties[offsets[depth] + index]);
            }
            for (int depth = 0, bit = index; ; depth++, bit >>>= 5) {
                int at = offsets[depth] + (bit >>> 5);
                int word = ties[at];
                if ((ties[at] = word & (word - 1)) != 0 || depth == top) return index;
            }
        }

        private void clearBucket(int bucket) {
            int group = bucket >>> 6;
            if ((occupied[group] &= ~(1L << bucket)) == 0) nonempty &= ~(1 << group);
        }

        @Override void release() { budget.release(BYTES, PAYLOAD); }
    }
}
