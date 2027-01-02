package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import java.util.BitSet;

/**
 * Escape levels around the anchor of a wide panel. Both layers use the original rim. Only the targets
 * are local: every path from them may run all the way to that rim. The panel's normal flood and rows
 * decide the site. If either needs a label outside the visited parts, the whole panel takes over before commit.
 */
final class ReliefBasin {
    private static final int HALF = 80;

    /** A plateau or trial crosses the labelled area. Nothing has left the private panel yet. */
    static final class Outside extends RuntimeException {
        Outside() { super("Beyond local labels", null, false, false); }
    }
    private static final int PAGE = 16;
    private static final int QUEUED = -1, DRAINED = -2;
    private final ReliefPanel panel;
    private final ValleySection reader;
    private final TerraceDrainage.HeightSource terrain;
    private final SolveControl control;
    private final int[] heap, parent, next;
    private final int edge;
    private float[] height, label;
    private int size, left;

    /** The two integers of the flood, then a third from the rows' twelve bytes a cell. */
    ReliefBasin(ReliefPanel panel, ValleySection reader, TerraceDrainage.HeightSource terrain,
                ValleyFlood flood, SolveControl control) {
        this.panel = panel;
        this.reader = reader;
        this.terrain = terrain;
        this.control = control;
        heap = flood.heap;
        parent = flood.outlet;
        next = new int[heap.length];
        edge = panel.edge;
    }

    // Borrow the empty selection until both layers have their labels. Targets are whole parts of
    // ReliefPatch. Follow the first flood out of the centre, including the outlet and its neighbours:
    // the rule for tied crests can walk a long way across a plateau before it sees the way down.
    void run(BitSet targets) {
        Arrays.fill(panel.raw, Float.NaN);
        for (int z = panel.radius - panel.span; z <= panel.radius + panel.span; z++) {
            targets.set(z * edge + panel.radius - panel.span, z * edge + panel.radius + panel.span + 1);
        }
        levels(panel.ground, panel.level, targets);
        for (int z = panel.radius - HALF; z < panel.radius + HALF; z++) {
            targets.set(z * edge + panel.radius - HALF, z * edge + panel.radius + HALF);
        }
        for (int z = 0; z < edge; z += PAGE) {
            for (int x = 0; x < edge; x += PAGE) {
                if (Float.isNaN(panel.raw[z * edge + x])) continue;
                int from = Math.max(0, x - PAGE), until = Math.min(edge, x + 2 * PAGE);
                for (int j = Math.max(0, z - PAGE); j < Math.min(edge, z + 2 * PAGE); j++) {
                    targets.set(j * edge + from, j * edge + until);
                }
            }
        }
        levels(panel.ground, panel.level, targets);
        levels(panel.raw, panel.natural, targets);
        targets.clear();
        Arrays.fill(parent, -1);
        panel.depths(0, edge);
    }

    // At height H every queued low with a path at or below H is connected to an outlet before the
    // heap takes a greater height: the first unvisited point of such a path is already queued,
    // unless its prefix has drained. Conversely we discharge only over edges already reached.
    // A low discovered beyond a high pass can have a cheaper exit of its own. Never use its
    // label as an answer unless it was queued from the start.
    private void levels(float[] layer, float[] result, BitSet targets) {
        height = layer;
        label = result;
        Arrays.fill(parent, 0);
        Arrays.fill(label, Float.NaN);
        size = 0;
        left = 0;
        int work = 0;
        for (int p = targets.nextSetBit(0); p >= 0; p = targets.nextSetBit(p + 1)) {
            if ((work++ & 4095) == 0) control.check();
            load(p);
        }
        for (int p = targets.nextSetBit(0); p >= 0; p = targets.nextSetBit(p + 1)) {
            if ((work++ & 4095) == 0) control.check();
            if (rim(p) || !Float.isFinite(height[p])) label[p] = height[p];
            else if (down(p, targets) == p) {
                label[p] = Float.POSITIVE_INFINITY;
                left++;
                offer(p);
            }
        }
        float spill = Float.NEGATIVE_INFINITY;
        for (int n = 0; left > 0; n++) {
            if ((n & 4095) == 0) control.check();
            int p = pop();
            spill = Math.max(spill, height[p]);
            parent[p] = -3;
            next[p] = p;
            int root = p;
            if (!rim(p) && Float.isFinite(height[p])) {
                root = link(root, p - edge, spill);
                root = link(root, p - 1, spill);
                root = link(root, p + 1, spill);
                root = link(root, p + edge, spill);
                if (parent[root] != DRAINED) {
                    offer(p - edge);
                    offer(p - 1);
                    offer(p + 1);
                    offer(p + edge);
                }
            } else {
                drain(p, spill);
                if (p >= edge) link(p, p - edge, spill);
                if (p % edge != 0) link(p, p - 1, spill);
                if (p % edge != edge - 1) link(p, p + 1, spill);
                if (p + edge < height.length) link(p, p + edge, spill);
            }
        }
        // If q is no higher than p, either q drains at or below p, or both belong to
        // the same basin at their spill level. Thus L(p) = max(h(p), L(q)). Only the
        // sinks of this descent needed the heap. Borrow it now to fill the slopes.
        for (int p = targets.nextSetBit(0); p >= 0; p = targets.nextSetBit(p + 1)) {
            if ((work++ & 4095) == 0) control.check();
            if (!Float.isNaN(label[p])) continue;
            int q = p, depth = 0;
            do {
                if ((work++ & 4095) == 0) control.check();
                heap[depth++] = q;
                q = down(q, targets);
            } while (Float.isNaN(label[q]));
            float level = label[q];
            while (depth > 0) {
                q = heap[--depth];
                label[q] = level = Math.max(height[q], level);
            }
        }
    }

    private boolean rim(int p) {
        return p < edge || p + edge >= height.length || p % edge == 0 || p % edge == edge - 1;
    }

    // Equal neighbours lead only to smaller indices, so a flat never contains a cycle.
    private int down(int p, BitSet targets) {
        float h = height[p];
        if (Float.compare(height[p - edge], h) <= 0 && targets.get(p - edge)) return p - edge;
        if (Float.compare(height[p - 1], h) <= 0 && targets.get(p - 1)) return p - 1;
        if (height[p + 1] < h && targets.get(p + 1)) return p + 1;
        if (height[p + edge] < h && targets.get(p + edge)) return p + edge;
        return p;
    }

    // Unresolved components have a circular list and a root holding minus two minus their size.
    // Once drained, every member is an outlet for later, higher components.
    private int link(int a, int b, float spill) {
        if (parent[b] == 0 || parent[b] == QUEUED) return a;
        while (parent[b] > 0) b = parent[b] - 1;
        if (a == b) return a;
        if (parent[b] == DRAINED) {
            if (parent[a] != DRAINED) drain(a, spill);
        } else if (parent[a] == DRAINED) drain(b, spill);
        else {
            if (parent[b] < parent[a]) {
                int swap = a;
                a = b;
                b = swap;
            }
            parent[a] += parent[b] + 2;
            parent[b] = a + 1;
            int swap = next[a];
            next[a] = next[b];
            next[b] = swap;
        }
        return a;
    }

    private void drain(int start, float spill) {
        int p = start;
        do {
            parent[p] = DRAINED;
            if (label[p] == Float.POSITIVE_INFINITY) {
                label[p] = spill;
                left--;
            }
            p = next[p];
        } while (p != start);
    }

    private void load(int p) {
        if (Float.isNaN(panel.raw[p])) {
            int x = p % edge / PAGE * PAGE, z = p / edge / PAGE * PAGE;
            reader.load(panel.left + x, panel.top + z, Math.min(PAGE, edge - x), Math.min(PAGE, edge - z),
                terrain, panel.raw, panel.ground, z * edge + x, edge);
        }
    }

    private void offer(int p) {
        if (parent[p] != 0) return;
        load(p);
        parent[p] = QUEUED;
        int i = size++;
        while (i > 0) {
            int above = (i - 1) >>> 1;
            if (Float.compare(height[heap[above]], height[p]) <= 0) break;
            heap[i] = heap[above];
            i = above;
        }
        heap[i] = p;
    }

    private int pop() {
        int p = heap[0], end = heap[--size], i = 0;
        while (2 * i + 1 < size) {
            int child = 2 * i + 1;
            if (child + 1 < size && Float.compare(height[heap[child + 1]], height[heap[child]]) < 0) child++;
            if (Float.compare(height[end], height[heap[child]]) <= 0) break;
            heap[i] = heap[child];
            i = child;
        }
        heap[i] = end;
        return p;
    }
}
