package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import java.util.BitSet;

/**
 * Cheap proof of an empty window, for one lane. Opening the inner rim understates native escape. Restricting each exit to
 * its straight ray overstates composed escape. Neither approximation is ever used for an accepted saddle, low or
 * constraint.
 */
final class ValleyRim {
    // Every search is given up after eight columns for each block of the radius, and each column adds four at most.
    private static final int ADDED = 32;
    private final int h, inner, edge, least;
    private final SolveControl control;
    private final ValleyFlood flood;
    private final float[] raw, lower, composed;
    private final float[] lineRaw = new float[HeightColumns.PAGE], line = new float[HeightColumns.PAGE];
    private final BitSet seen = new BitSet(square(2 * ValleyDiscovery.MAX_RADIUS + 1));
    private final int[] stack = new int[ADDED * ValleyDiscovery.MAX_RADIUS + 1];

    private static int square(int side) { return side * side; }

    private static int inner(int h) { return Math.min(4 * h, ValleyDiscovery.MAX_RADIUS); }

    static long bytes(int h) {
        return 4096 + 28L * square(2 * inner(h) + 1) + square(2 * ValleyDiscovery.MAX_RADIUS + 1) / 8
            + 4L * ADDED * ValleyDiscovery.MAX_RADIUS;
    }

    /** The caller has claimed {@link #bytes}. The control must be fit for the lane. */
    ValleyRim(int h, boolean sections, SolveControl control) {
        this.h = h;
        this.control = control;
        least = sections ? 5 : 7;
        inner = inner(h);
        edge = inner * 2 + 1;
        flood = ValleyFlood.withoutTrial(edge, control);
        raw = new float[edge * edge];
        lower = new float[raw.length];
        composed = new float[raw.length];
    }

    /** Whether a window of this radius around a column is certainly empty. Without a terrain nothing is certain. */
    boolean empty(int cx, int cz, int radius, ValleySection section, TerraceDrainage.HeightSource terrain) {
        if (terrain == null || inner >= radius || 3 * h >= inner) return false;
        for (int row = section.pageRows(cz - inner, edge) - 1; row >= 0; row--) {
            control.check();
            section.loadPageRow(cx - inner, cz - inner, edge, row, terrain, raw, composed);
        }
        flood.levels(raw);
        for (int p = 0; p < raw.length; p++) lower[p] = flood.level[p] - raw[p];
        // If even the optimistic composed exit fails, restricting it to
        // rays cannot certify an empty panel. Fall through to exact discovery.
        if (!clear()) return false;
        if (paths(cx, cz, radius, section, terrain)) return true;
        for (int i = -inner; i <= inner; i++) {
            ray(cx, cz, i, -inner, 0, -1, radius, section, terrain);
            ray(cx, cz, i, inner, 0, 1, radius, section, terrain);
            if (Math.abs(i) < inner) {
                ray(cx, cz, -inner, i, -1, 0, radius, section, terrain);
                ray(cx, cz, inner, i, 1, 0, radius, section, terrain);
            }
        }
        return clear();
    }

    // Each witness certifies its whole connected interior sublevel set.
    // Mark only cells which individually meet their depth bound. The open
    // inner rim is never used as evidence of a path to the actual panel rim.
    private boolean paths(int cx, int cz, int radius, ValleySection section, TerraceDrainage.HeightSource terrain) {
        int span = 3 * h;
        Arrays.fill(flood.end, 0);
        for (int pass = 1; pass <= 4; pass++) {
            int low = -1;
            float limit = Float.POSITIVE_INFINITY;
            for (int z = -span; z <= span; z++) {
                int mid = (inner + z) * edge + inner;
                for (int k = mid - span; k <= mid + span; k++) {
                    if (!(composed[k] < raw[k])) continue;
                    double depth = Math.max(least, lower[k] + SpillClosure.CLOSED_DEPTH);
                    float allowed = (float) (composed[k] + depth);
                    if (allowed - composed[k] > depth) allowed = Math.nextDown(allowed);
                    if (allowed < limit) {
                        low = k;
                        limit = allowed;
                    }
                }
            }
            if (low < 0) return true;
            if (!drains(cx, cz, radius, low % edge - inner, low / edge - inner, limit, section, terrain)) return false;
            int tail = 0;
            flood.end[low] = pass;
            flood.heap[tail++] = low;
            for (int head = 0; head < tail; head++) {
                int k = flood.heap[head];
                double depth = Math.max(least, lower[k] + SpillClosure.CLOSED_DEPTH);
                if (limit - composed[k] <= depth) raw[k] = Float.NEGATIVE_INFINITY;
                if (k >= edge) tail = add(k - edge, limit, pass, tail);
                if (k % edge > 0) tail = add(k - 1, limit, pass, tail);
                if (k % edge < edge - 1) tail = add(k + 1, limit, pass, tail);
                if (k + edge < raw.length) tail = add(k + edge, limit, pass, tail);
            }
        }
        return false;
    }

    private int add(int k, float limit, int pass, int tail) {
        if (flood.end[k] != pass && composed[k] <= limit) {
            flood.end[k] = pass;
            flood.heap[tail++] = k;
        }
        return tail;
    }

    /**
     * Try one actual path at the permitted height, from a column given by its offset to the centre. An exhausted search
     * budget is inconclusive and always falls back to the original proof.
     */
    boolean drains(int cx, int cz, int radius, int dx, int dz, float limit, ValleySection section,
                   TerraceDrainage.HeightSource terrain) {
        int side = 2 * radius + 1, size = 1;
        seen.clear();
        stack[0] = (radius + dz) * side + radius + dx;
        seen.set(stack[0]);
        for (int budget = 8 * radius; budget > 0 && size > 0; budget--) {
            int p = stack[--size];
            int a = p % side - radius, b = p / side - radius;
            float value = (float) section.sample(cx + a, cz + b, terrain);
            if (value > limit) continue;
            if (!Float.isFinite(value) || Math.abs(a) == radius || Math.abs(b) == radius) return true;
            // Prefer progress toward the closest side. All four directions
            // remain legal when an adjoining shoulder blocks that route.
            int along = a < 0 ? -1 : 1, across = b < 0 ? -side : side;
            if (Math.abs(a) < Math.abs(b)) {
                int swap = along;
                along = across;
                across = swap;
            }
            size = push(p - along, size);
            size = push(p - across, size);
            size = push(p + across, size);
            size = push(p + along, size);
        }
        return false;
    }

    private int push(int p, int size) {
        if (seen.get(p)) return size;
        seen.set(p);
        stack[size] = p;
        return size + 1;
    }

    private boolean clear() {
        int span = 3 * h;
        flood.levels(composed);
        for (int z = -span; z <= span; z++) {
            int mid = (inner + z) * edge + inner;
            for (int p = mid - span; p <= mid + span; p++) {
                float upper = flood.level[p] - composed[p];
                if (composed[p] < raw[p] && upper > least && upper > lower[p] + SpillClosure.CLOSED_DEPTH) return false;
            }
        }
        return true;
    }

    private void ray(int cx, int cz, int x, int z, int dx, int dz, int radius, ValleySection section,
                     TerraceDrainage.HeightSource terrain) {
        int p = (inner + z) * edge + inner + x;
        float high = composed[p];
        if (!Float.isFinite(high)) return;
        // An omitted ray can only increase the upper bound.
        if (((x + z) & 3) != 0) {
            composed[p] = Float.POSITIVE_INFINITY;
            return;
        }
        for (int k = 1, last; k <= radius - inner; k = last + 1) {
            last = Math.min(radius - inner, k + HeightColumns.PAGE - 1);
            int n = last - k + 1, back = dx + dz < 0 ? last : k;
            section.load(cx + x + back * dx, cz + z + back * dz, dx == 0 ? 1 : n, dz == 0 ? 1 : n, terrain,
                lineRaw, line, 0, dx == 0 ? 1 : n);
            for (int j = 0; j < n; j++) {
                float level = line[back == k ? j : n - 1 - j];
                if (!Float.isFinite(level)) {
                    composed[p] = high;
                    return;
                }
                high = Math.max(high, level);
            }
        }
        composed[p] = high;
    }
}
