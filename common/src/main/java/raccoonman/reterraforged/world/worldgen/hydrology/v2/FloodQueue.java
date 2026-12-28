package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/**
 * Pending nodes of a priority flood, popped in ascending (height, node) order exactly like {@link NodeHeap}: heights compare
 * numerically, so both zeros tie. Entries wait unsorted in height buckets and only the lowest bucket is a heap, which stays
 * small where a single heap would hold the whole frontier. Heights may be pushed below the last pop.
 */
final class FloodQueue {
    private static final int NODES_PER_BUCKET = 512, MIN_BUCKETS = 64, MAX_BUCKETS = 1 << 16;
    /** Slots of a chunk. The first holds the next chunk in the high half and the number of entries in the low half. */
    private static final int CHUNK_SHIFT = 4, CHUNK_ENTRIES = (1 << CHUNK_SHIFT) - 1;

    private final double lowest, bucketsPerBlock;
    private final int[] heads;
    private long[] chunks = new long[256 << CHUNK_SHIFT];
    private int chunkCount, freeChunk = -1;
    private long[] heap = new long[1024];
    private int heapSize, size, current;

    /** Heights outside the expected range (in blocks) are legal and share the outermost buckets. */
    FloodQueue(int nodes, float lowest, float highest) {
        int buckets = Math.clamp(nodes / NODES_PER_BUCKET, MIN_BUCKETS, MAX_BUCKETS);
        this.lowest = lowest;
        bucketsPerBlock = highest > lowest ? buckets / ((double) highest - lowest) : 0.0;
        heads = new int[buckets];
        java.util.Arrays.fill(heads, -1);
    }

    boolean isEmpty() {
        return size == 0;
    }

    // Every step is monotone in the height, so a lower bucket never holds a higher entry.
    private int bucket(float height) {
        return Math.clamp((int) (((double) height - lowest) * bucketsPerBlock), 0, heads.length - 1);
    }

    private static long entry(float height, int node) {
        int bits = Float.floatToRawIntBits(height + 0.0f);
        return (long) (bits ^ ((bits >> 31) & Integer.MAX_VALUE)) << 32 | node;
    }

    void push(float height, int node) {
        size++;
        int bucket = bucket(height);
        if (bucket <= current) {
            offer(entry(height, node));
            return;
        }
        int chunk = heads[bucket];
        long header = chunk < 0 ? CHUNK_ENTRIES : chunks[chunk << CHUNK_SHIFT];
        if ((int) header == CHUNK_ENTRIES) {
            header = (long) chunk << 32;
            heads[bucket] = chunk = takeChunk();
        }
        int at = chunk << CHUNK_SHIFT;
        chunks[at] = ++header;
        chunks[at + (int) header] = entry(height, node);
    }

    private int takeChunk() {
        if (freeChunk >= 0) {
            int chunk = freeChunk;
            freeChunk = (int) (chunks[chunk << CHUNK_SHIFT] >> 32);
            return chunk;
        }
        if (chunkCount << CHUNK_SHIFT == chunks.length) chunks = java.util.Arrays.copyOf(chunks, chunks.length * 2);
        return chunkCount++;
    }

    /** The queue must not be empty. */
    int pop() {
        while (heapSize == 0) open(++current);
        size--;
        int node = (int) heap[0];
        long last = heap[--heapSize];
        if (heapSize > 0) settle(0, last);
        return node;
    }

    private void open(int bucket) {
        for (int chunk = heads[bucket]; chunk >= 0; ) {
            int at = chunk << CHUNK_SHIFT, count = (int) chunks[at], next = (int) (chunks[at] >> 32);
            if (heapSize + count > heap.length) heap = java.util.Arrays.copyOf(heap, heap.length * 2);
            System.arraycopy(chunks, at + 1, heap, heapSize, count);
            heapSize += count;
            chunks[at] = (long) freeChunk << 32;
            freeChunk = chunk;
            chunk = next;
        }
        heads[bucket] = -1;
        for (int i = parent(heapSize - 1); i >= 0; i--) settle(i, heap[i]);
    }

    // Four children per level shorten the dependent chain of loads. Negative means no parent, even for an empty bucket.
    private static int parent(int i) {
        return (i - 1) >> 2;
    }

    private void offer(long entry) {
        if (heapSize == heap.length) heap = java.util.Arrays.copyOf(heap, heapSize * 2);
        int i = heapSize++;
        while (i > 0) {
            int parent = parent(i);
            if (heap[parent] <= entry) break;
            heap[i] = heap[parent];
            i = parent;
        }
        heap[i] = entry;
    }

    private void settle(int i, long entry) {
        long[] keys = heap;
        int lastFull = parent(heapSize - 4);
        while (i <= lastFull) {
            int first = 4 * i + 1;
            long a = keys[first], b = keys[first + 1], c = keys[first + 2], d = keys[first + 3];
            long left = Math.min(a, b), right = Math.min(c, d);
            long least = Math.min(left, right);
            if (entry <= least) {
                keys[i] = entry;
                return;
            }
            keys[i] = least;
            int leftOffset = a <= b ? 0 : 1, rightOffset = c <= d ? 2 : 3;
            i = first + (left <= right ? leftOffset : rightOffset);
        }
        // The only partial group is at the end of the array, so its children are leaves.
        if (i <= parent(heapSize - 1)) {
            int child = 4 * i + 1;
            for (int j = child + 1; j < heapSize; j++) if (keys[j] < keys[child]) child = j;
            if (keys[child] < entry) {
                keys[i] = keys[child];
                i = child;
            }
        }
        keys[i] = entry;
    }
}
