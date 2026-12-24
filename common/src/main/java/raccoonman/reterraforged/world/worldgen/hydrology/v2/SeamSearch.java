package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;

/**
 * Exact D4 minimax search from an exposed dry port. A path to a known outlet gives an
 * upper bound. Each minimum crossing of the reached set bounds escape from every
 * vertex already in it from below. The entering cost is just the destination's
 * activation: the path already paid the source. Thus the first insertion fixes
 * the cost of a frontier vertex. Only the winning chain gets memoized.
 *
 * All large arrays are borrowed from one worker between panel builds and floods.
 * A cut that does not fit returns NaN to request further full panels.
 */
final class SeamSearch {
    private final RegionalSpill.Grid grid;
    private final RegionalSpill.Sampler sample;
    private final TerraceDrainage.HeightSource base;
    private final SolveControl control;
    private final SeamProof.Slot slot;
    private final float[] upper, cost, solved;
    private final long[] keys;
    private final int[] seen, parent, heap;
    private final byte[] dry;
    private final int mask, limit, width, height;
    private int used, generation, count, last;
    private float best;

    SeamSearch(RegionalSpill.Grid grid, RegionalSpill.Sampler sample, TerraceDrainage.HeightSource base,
               SolveControl control, SeamProof.Slot slot, float[] upper, long[] keys, int[] seen,
               int[] parent, int[] heap, RegionalSpill.Panel panel) {
        this.grid = grid;
        this.sample = sample;
        this.base = base;
        this.control = control;
        this.slot = slot;
        this.upper = upper;
        this.keys = keys;
        this.seen = seen;
        this.parent = parent;
        this.heap = heap;
        cost = panel.oldLevel;
        solved = panel.level;
        dry = panel.oldType;
        mask = Integer.highestOneBit(keys.length) - 1;
        limit = (mask + 1) * 3 / 4;
        width = grid.width();
        height = grid.height();
        clear();
    }

    private void clear() {
        Arrays.fill(keys, 0, mask + 1, -1L);
        used = 0;
    }

    private int index(int x, int z) {
        long key = ((long) z << 32) | x;
        int at = (x * 0x9e3779b9) ^ (z * 0x85ebca6b);
        at = (at ^ (at >>> 16)) & mask;
        while (keys[at] != -1L) {
            if (keys[at] == key) return at;
            at = (at + 1) & mask;
        }
        if (used == limit) return -1;
        used++;
        keys[at] = key;
        seen[at] = 0;
        solved[at] = Float.NaN;
        int wx = grid.x0() + x, wz = grid.z0() + z;
        if (base != null) slot.point[0] = base.height(wx, wz);
        sample.read(wx, wz, 1, base == null ? null : slot.point, slot.ground, slot.water, slot.type);
        slot.probes++;
        dry[at] = slot.type[0];
        cost[at] = switch (dry[at]) {
            case RegionalSpill.DRY -> slot.ground[0];
            case RegionalSpill.WET -> slot.water[0];
            case RegionalSpill.MISSING -> Float.NEGATIVE_INFINITY;
            default -> throw new IllegalStateException("Unknown drainage sample");
        };
        if (dry[at] != RegionalSpill.MISSING && !Float.isFinite(cost[at]))
            throw new IllegalArgumentException("Nonfinite seam activation");
        return at;
    }

    /** The next search starts with an empty table. */
    boolean full() {
        return used > limit / 2;
    }

    float escape(int x, int z, float ground) {
        if (full()) clear();
        int root = index(x, z);
        if (root < 0) return Float.NaN;
        if (dry[root] != RegionalSpill.DRY || Float.floatToRawIntBits(cost[root]) != Float.floatToRawIntBits(ground))
            throw new IllegalStateException("Seam point and frame disagree");
        if (!Float.isNaN(solved[root])) {
            slot.memoHits++;
            return solved[root];
        }
        generation++;
        count = 0;
        best = upper[grid.id(x, z)];
        last = root;
        parent[root] = -1;
        seen[root] = generation;
        int v = root;
        while (true) {
            seen[v] = -generation;
            if ((++slot.popped & 4095) == 0 && control instanceof LiveSolveControl live) live.checkpoint(false);
            int px = (int) keys[v], pz = (int) (keys[v] >>> 32);
            if (px == 0 || pz == 0 || px == width - 1 || pz == height - 1) {
                witness(v, cost[v]);
            } else {
                if (px % grid.stride() == 0 || pz % grid.stride() == 0) witness(v, upper[grid.id(px, pz)]);
                if (!offer(v, px - 1, pz) || !offer(v, px + 1, pz)
                        || !offer(v, px, pz - 1) || !offer(v, px, pz + 1)) return Float.NaN;
            }
            if (count == 0 || cost[heap[0]] >= best) break;
            v = pop();
        }
        if (!Float.isFinite(best) && best != Float.NEGATIVE_INFINITY) return Float.NaN;
        // Every later minimum cut also contained this earlier ancestor. The
        // suffix maximum therefore witnesses its exact level, even on ties.
        for (int i = last; i >= 0; i = parent[i]) {
            best = Math.max(best, cost[i]);
            solved[i] = best;
        }
        return solved[root];
    }

    private void witness(int from, float outlet) {
        if (outlet < best) {
            best = outlet;
            last = from;
        }
    }

    private boolean offer(int from, int x, int z) {
        int v = index(x, z);
        if (v < 0) return false;
        if (seen[v] == -generation || cost[v] >= best) return true;
        if (seen[v] == generation) {
            // Same destination activation. A D4 predecessor identifies the edge
            // uniquely. Never redirect a settled link back into its own chain.
            if (keys[from] < keys[parent[v]]) parent[v] = from;
            return true;
        }
        if (dry[v] != RegionalSpill.DRY || !Float.isNaN(solved[v])) {
            seen[v] = -generation;
            witness(from, dry[v] == RegionalSpill.DRY ? solved[v] : cost[v]);
            return true;
        }
        seen[v] = generation;
        parent[v] = from;
        int j = count++;
        while (j > 0 && less(v, heap[(j - 1) >>> 1])) {
            heap[j] = heap[(j - 1) >>> 1];
            j = (j - 1) >>> 1;
        }
        heap[j] = v;
        return true;
    }

    private boolean less(int a, int b) {
        // Both coordinates are nonnegative offsets from the same origin, so
        // this packing has the same order as signed world Z, then signed X.
        int order = SpillColumnOrder.compareHeight(cost[a], cost[b]);
        return order < 0 || order == 0 && keys[a] < keys[b];
    }

    private int pop() {
        int result = heap[0], v = heap[--count], j = 0;
        while (2 * j + 1 < count) {
            int k = 2 * j + 1;
            if (k + 1 < count && less(heap[k + 1], heap[k])) k++;
            if (!less(heap[k], v)) break;
            heap[j] = heap[k];
            j = k;
        }
        heap[j] = v;
        return result;
    }
}
