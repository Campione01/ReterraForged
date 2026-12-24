package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/** Binary min-heap of (float key, node) pairs; equal keys pop in ascending node order, so the pop order is deterministic. */
final class NodeHeap {
    private float[] keys;
    private int[] nodes;
    private int size;

    NodeHeap(int capacity) {
        keys = new float[Math.max(16, capacity)];
        nodes = new int[Math.max(16, capacity)];
    }

    boolean isEmpty() {
        return size == 0;
    }

    int size() {
        return size;
    }

    void reportFloodWorkspace(SolveControl control, byte[] closed, float[] level) {
        control.liveWorkspace(nodes, keys, closed, level);
    }

    float firstKey() {
        return keys[0];
    }

    void clear() {
        size = 0;
    }

    /** Heap bytes of both columns, used or not. */
    long heldBytes(HeapRegions regions) {
        return regions.bytes(keys) + regions.bytes(nodes);
    }

    private boolean less(float ka, int na, float kb, int nb) {
        return ka < kb || (ka == kb && na < nb);
    }

    void push(float key, int node) {
        if (size == keys.length) {
            keys = java.util.Arrays.copyOf(keys, size * 2);
            nodes = java.util.Arrays.copyOf(nodes, size * 2);
        }
        int i = size++;
        while (i > 0) {
            int parent = (i - 1) >>> 1;
            if (!less(key, node, keys[parent], nodes[parent])) break;
            keys[i] = keys[parent];
            nodes[i] = nodes[parent];
            i = parent;
        }
        keys[i] = key;
        nodes[i] = node;
    }

    int pop() {
        int top = nodes[0];
        size--;
        if (size > 0) {
            float key = keys[size];
            int node = nodes[size];
            int i = 0;
            while (true) {
                int c = 2 * i + 1;
                if (c >= size) break;
                if (c + 1 < size && less(keys[c + 1], nodes[c + 1], keys[c], nodes[c])) c++;
                if (!less(keys[c], nodes[c], key, node)) break;
                keys[i] = keys[c];
                nodes[i] = nodes[c];
                i = c;
            }
            keys[i] = key;
            nodes[i] = node;
        }
        return top;
    }
}
