package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockCompositionAssembly.Lease;

/** Bounded minimax frontier. Keys live in the caller's output column. No stale
 * entry survives a decrease and there is one position per shared port. */
final class IndexedSpillQueue implements AutoCloseable {
    private final RegionalSpill.Grid grid;
    private final SpillQueuePages pages;
    private final int horizontal;
    private float[] level;
    private int size, peak;
    private long decreases;

    IndexedSpillQueue(RegionalSpill.Grid grid, Lease lease) {
        this.grid = grid;
        horizontal = grid.horizontalPorts();
        pages = new SpillQueuePages(grid.portCount(), lease);
    }

    int size() { return size; }
    int peak() { return peak; }
    long decreases() { return decreases; }
    boolean settled(int id) { return pages.position(id) < 0; }

    /** Only final levels and proved upper bounds may seed a new pass. */
    void begin(float[] seeds) {
        open(seeds);
        for (int id = 0; id < level.length; id++) {
            if (level[id] == Float.POSITIVE_INFINITY) continue;
            // Missing border columns are legal sinks at negative infinity. Dry
            // ground and wet levels have already been checked by SpillPerimeter.
            if (Float.isNaN(level[id])) throw new IllegalArgumentException("Invalid spill seed");
            pages.put(size++, id);
        }
        order();
    }

    /** A new pass over levels that an earlier pass settled, after only the first count of these ports were lowered.
     * No port may occur twice. Every other port enters when a path from one of them improves it. */
    void begin(float[] settled, int[] lowered, int count) {
        open(settled);
        for (int i = 0; i < count; i++) {
            if (Float.isNaN(level[lowered[i]])) throw new IllegalArgumentException("Invalid spill seed");
            pages.put(size++, lowered[i]);
        }
        order();
    }

    private void open(float[] levels) {
        if (size != 0) throw new IllegalStateException("Spill frontier still active");
        if (levels.length != grid.portCount()) throw new IllegalArgumentException("Different spill grid");
        if (level != null) pages.reset();
        level = levels;
        peak = 0;
        decreases = 0;
    }

    private void order() {
        peak = size;
        for (int i = size >>> 1; i > 0;) {
            int at = --i;
            down(at, pages.id(at));
        }
    }

    boolean lower(int id, float value) {
        if (Float.isNaN(value)) throw new IllegalArgumentException("Invalid spill edge");
        if (SpillColumnOrder.compareHeight(value, level[id]) >= 0) return false;
        int position = pages.position(id);
        if (position < 0) throw new IllegalStateException("Improvement after settlement");
        level[id] = value;
        int at;
        if (position == 0) {
            at = size++;
            peak = Math.max(peak, size);
        } else {
            at = position - 1;
            decreases++;
        }
        while (at != 0) {
            int parent = (at - 1) >>> 1;
            int above = pages.id(parent);
            if (!less(id, above)) break;
            pages.put(at, above);
            at = parent;
        }
        pages.put(at, id);
        return true;
    }

    int pop() {
        int first = pages.id(0);
        pages.settle(first);
        if (--size != 0) down(0, pages.id(size));
        return first;
    }

    private void down(int at, int id) {
        while (at < (size >>> 1)) {
            int child = 2 * at + 1;
            int next = pages.id(child);
            if (child + 1 < size && less(pages.id(child + 1), next)) next = pages.id(++child);
            if (!less(next, id)) break;
            pages.put(at, next);
            at = child;
        }
        pages.put(at, id);
    }

    private boolean less(int a, int b) {
        int order = SpillColumnOrder.compareHeight(level[a], level[b]);
        if (order != 0) return order < 0;
        // Within each grid section ids increase in world row order. The two
        // disjoint row sets must be interleaved, never compared by section id.
        if ((a < horizontal) == (b < horizontal)) return a < b;
        return grid.portZ(a) < grid.portZ(b);
    }

    @Override public void close() {
        level = null;
        pages.close();
    }
}
