package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.AbstractList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.RandomAccess;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.Saddle;

/** One least saddle per unordered pair of outlet IDs, in signed outlet order. */
final class AdaptiveFlowSaddles extends AbstractList<Saddle> implements RandomAccess {
    private final AdaptiveLeafFlow.Fields flow;
    private final AdaptiveFlowStorage.Rows rows;
    private int count;
    private int[] slots;

    private static int loadLimit(int capacity) { return capacity - (capacity >>> 2); }

    static long tablePeak(int rows) {
        if (rows == 0) return 0;
        int capacity = 16;
        while (capacity < (1 << 30) && rows > loadLimit(capacity)) capacity *= 2;
        return AdaptiveFlowStorage.arrayBytes(4L * capacity)
            + (capacity == 16 ? 0L : AdaptiveFlowStorage.arrayBytes(2L * capacity));
    }

    private AdaptiveFlowSaddles(AdaptiveLeafFlow.Fields flow, int edges) {
        this.flow = flow;
        this.rows = new AdaptiveFlowStorage.Rows(3, edges);
    }

    static List<Saddle> compile(CompactAdaptiveGraph graph, AdaptiveLeafFlow.Fields flow,
                                AdaptiveFlowStorage.Changes passes, AdaptiveFlowStorage.Budget budget, SolveControl control, AdaptiveFlowBands bands) {
        var saddles = new AdaptiveFlowSaddles(flow, graph.edgeCount());
        int groups = Math.ceilDiv(graph.edgeCount(), Byte.SIZE);
        AdaptivePackedArcWindow window = bands.parallel(groups) ? graph.routeWindow() : null;
        long stamp = window != null && window.fitsSaddles(groups) ? window.borrowRoutes() : 0;
        if (stamp == 0) {
            for (int edge = 0; edge < graph.edgeCount(); edge++) {
                if ((edge & 1023) == 0) control.check();
                saddles.visit(graph, passes, budget, edge);
            }
        } else {
            try {
                // Only immutable basin tests run out of order. Both directed passes remain candidates.
                bands.ranges(0, groups, (band, from, to) -> {
                    for (int group = from; group < to; group++) {
                        int bits = 0, begin = group << 3, end = Math.min(begin + 8, graph.edgeCount());
                        for (int edge = begin; edge < end; edge++) {
                            long pair = graph.endpoints(edge);
                            int a = (int) (pair >>> 32), b = (int) pair;
                            if (flow.outlet[flow.active.slot(a)] != flow.outlet[flow.active.slot(b)] && flow.leaves.owned(b) != 0) {
                                bits |= 1 << (edge - begin);
                            }
                        }
                        window.saddleBits(groups, group, bits);
                    }
                });
                for (int group = 0; group < groups; group++) {
                    if ((group & 127) == 0) control.check();
                    for (int bits = window.saddleBits(groups, group); bits != 0; bits &= bits - 1) {
                        saddles.visit(graph, passes, budget, (group << 3) + Integer.numberOfTrailingZeros(bits));
                    }
                }
            } finally {
                window.returnRoutes(stamp);
            }
        }
        if (saddles.slots != null) {
            long payload = 4L * saddles.slots.length;
            saddles.slots = null;
            budget.release(AdaptiveFlowStorage.arrayBytes(payload), payload);
        }
        saddles.sortPairs();
        return Collections.unmodifiableList(saddles);
    }

    private void visit(CompactAdaptiveGraph graph, AdaptiveFlowStorage.Changes passes, AdaptiveFlowStorage.Budget budget, int edge) {
        long endpoints = graph.endpoints(edge);
        int from = (int) (endpoints >>> 32), to = (int) endpoints;
        int fromSlot = flow.active.slot(from), toSlot = flow.active.slot(to);
        int fromOutlet = flow.outlet[fromSlot], toOutlet = flow.outlet[toSlot];
        // Arcs join participating leaves. A common terminal ordinal implies a common basin.
        if (fromOutlet == toOutlet || flow.leaves.owned(to) == 0) return;
        long a = flow.leaves.outletId(fromOutlet), b = flow.leaves.outletId(toOutlet);
        if (a == b) return; // Distinct terminal leaves can carry the same outlet ID.
        int first = a < b ? from : to;
        int second = a < b ? to : from;
        float pass = Float.intBitsToFloat(passes.get(edge, Float.floatToRawIntBits(graph.baseElevation(edge))));
        float elevation = Math.max(pass, Math.max(flow.height(fromSlot, from), flow.height(toSlot, to)));
        offer(first, second, Math.min(a, b), Math.max(a, b), elevation, budget);
    }

    private void offer(int first, int second, long a, long b, float elevation, AdaptiveFlowStorage.Budget budget) {
        if (slots == null) rehash(16, budget);
        int slot = find(slots, a, b);
        int row = slots[slot] - 1;
        if (row >= 0) {
            float previous = Float.intBitsToFloat(rows.get(row, 2));
            int oldFirst = rows.get(row, 0);
            if (!(elevation < previous || (elevation == previous && (first < oldFirst
                    || (first == oldFirst && second < rows.get(row, 1)))))) return;
        } else {
            if (count >= loadLimit(slots.length)) {
                rehash(Math.multiplyExact(2, slots.length), budget);
                slot = find(slots, a, b);
            }
            row = count;
            rows.ensure(row, budget);
            slots[slot] = ++count;
        }
        rows.set(row, 0, first);
        rows.set(row, 1, second);
        rows.set(row, 2, Float.floatToRawIntBits(elevation));
    }

    private void rehash(int capacity, AdaptiveFlowStorage.Budget budget) {
        long payload = 4L * capacity;
        budget.add(AdaptiveFlowStorage.arrayBytes(payload), payload);
        int[] next = new int[capacity];
        for (int row = 0; row < count; row++) {
            int slot = find(next, basin(row, 0), basin(row, 1));
            next[slot] = row + 1;
        }
        if (slots != null) {
            long old = 4L * slots.length;
            budget.release(AdaptiveFlowStorage.arrayBytes(old), old);
        }
        slots = next;
    }

    private int find(int[] table, long a, long b) {
        int mask = table.length - 1;
        long mixed = a * 0x9e3779b97f4a7c15L + Long.rotateLeft(b * 0xc2b2ae3d27d4eb4fL, 31);
        int slot = Long.hashCode(mixed ^ (mixed >>> 29)) & mask;
        for (; table[slot] != 0; slot = (slot + 1) & mask) {
            int row = table[slot] - 1;
            if (basin(row, 0) == a && basin(row, 1) == b) break;
        }
        return slot;
    }

    private long basin(int row, int column) { return flow.basin(rows.get(row, column)); }

    // Sorting the primitive candidate rows in place avoids a second complete index at publication.
    private void sortPairs() {
        for (int parent = count / 2 - 1; parent >= 0; parent--) sift(parent, count);
        for (int end = count - 1; end > 0; end--) {
            swap(0, end);
            sift(0, end);
        }
    }

    private void sift(int parent, int limit) {
        while (parent < limit / 2) {
            int child = parent * 2 + 1;
            if (child + 1 < limit && compare(child, child + 1) < 0) child++;
            if (compare(parent, child) >= 0) break;
            swap(parent, child);
            parent = child;
        }
    }

    private int compare(int left, int right) {
        int order = Long.compare(basin(left, 0), basin(right, 0));
        return order == 0 ? Long.compare(basin(left, 1), basin(right, 1)) : order;
    }

    private void swap(int left, int right) {
        for (int col = 0; col < 3; col++) {
            int value = rows.get(left, col);
            rows.set(left, col, rows.get(right, col));
            rows.set(right, col, value);
        }
    }

    @Override public int size() { return count; }

    @Override public Saddle get(int at) {
        Objects.checkIndex(at, count);
        return new Saddle(basin(at, 0), basin(at, 1), rows.get(at, 0), rows.get(at, 1), Float.intBitsToFloat(rows.get(at, 2)));
    }
}
