package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import java.util.function.IntPredicate;

/**
 * The latest planation stamp of each lattice node, packed and in node order. A finished table never changes, so an epoch
 * that is rolled back leaves the table before it as it was.
 */
final class TerraceFloors {
    static final TerraceFloors NONE = new TerraceFloors(0);
    private int[] nodes, sources, receivers, epochs;
    private long[] basins;
    private byte[] banks;
    private float[] raw;
    private int size;

    private TerraceFloors(int capacity) {
        nodes = new int[capacity];
        sources = new int[capacity];
        receivers = new int[capacity];
        epochs = new int[capacity];
        basins = new long[capacity];
        banks = new byte[capacity];
        raw = new float[capacity];
    }

    int size() { return size; }
    int node(int at) { return nodes[at]; }
    int source(int at) { return sources[at]; }
    int receiver(int at) { return receivers[at]; }
    int epoch(int at) { return epochs[at]; }
    long basin(int at) { return basins[at]; }
    /** Side of the source's flow line, 1 or -1. */
    int bank(int at) { return banks[at]; }
    /** Uplifted datum of the node in blocks. */
    float raw(int at) { return raw[at]; }

    /** This table with the later stamps in place of its own at the same nodes. */
    TerraceFloors with(TerraceFloors later) {
        if (later.size == 0) return this;
        if (size == 0) return later;
        int shared = 0;
        for (int i = 0, j = 0; i < size && j < later.size;) {
            int order = Integer.compare(nodes[i], later.nodes[j]);
            if (order == 0) shared++;
            if (order <= 0) i++;
            if (order >= 0) j++;
        }
        var merged = new TerraceFloors(Math.addExact(size, later.size - shared));
        for (int i = 0, j = 0; merged.size < merged.nodes.length;) {
            if (j == later.size || i < size && nodes[i] < later.nodes[j]) {
                merged.copy(this, i++);
            } else {
                if (i < size && nodes[i] == later.nodes[j]) i++;
                merged.copy(later, j++);
            }
        }
        return merged;
    }

    /** The stamps whose index is accepted, in the same order. */
    TerraceFloors only(IntPredicate accepted) {
        var kept = new Builder();
        for (int i = 0; i < size; i++) if (accepted.test(i)) kept.add(nodes[i], sources[i], receivers[i], epochs[i], basins[i], banks[i], raw[i]);
        return kept.build();
    }

    private void copy(TerraceFloors from, int at) {
        set(from.nodes[at], from.sources[at], from.receivers[at], from.epochs[at], from.basins[at], from.banks[at], from.raw[at]);
    }

    private void set(int node, int source, int receiver, int epoch, long basin, byte bank, float datum) {
        nodes[size] = node;
        sources[size] = source;
        receivers[size] = receiver;
        epochs[size] = epoch;
        basins[size] = basin;
        banks[size] = bank;
        raw[size++] = datum;
    }

    private void resize(int capacity) {
        nodes = Arrays.copyOf(nodes, capacity);
        sources = Arrays.copyOf(sources, capacity);
        receivers = Arrays.copyOf(receivers, capacity);
        epochs = Arrays.copyOf(epochs, capacity);
        basins = Arrays.copyOf(basins, capacity);
        banks = Arrays.copyOf(banks, capacity);
        raw = Arrays.copyOf(raw, capacity);
    }

    /** Takes stamps with ascending nodes. */
    static final class Builder {
        private TerraceFloors table = NONE;

        void add(int node, int source, int receiver, int epoch, long basin, int bank, float raw) {
            if (table.size != 0 && table.nodes[table.size - 1] >= node) throw new IllegalArgumentException("Unordered terrace stamp");
            if (table == NONE) table = new TerraceFloors(256);
            else if (table.size == table.nodes.length) table.resize(Math.multiplyExact(2, table.size));
            table.set(node, source, receiver, epoch, basin, (byte) bank, raw);
        }

        TerraceFloors build() {
            var built = table;
            table = NONE;
            if (built.size != built.nodes.length) built.resize(built.size);
            return built;
        }
    }
}
