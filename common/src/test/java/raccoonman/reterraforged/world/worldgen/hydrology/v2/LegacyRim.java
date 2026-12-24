package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/** The proof of an empty window as it was with one thread, for a comparison with {@link ValleyRim}. */
final class LegacyRim {
    private final int inner, edge;
    private final LegacyFlood flood;
    private final float[] raw, lower, composed;

    LegacyRim(int h, ValleyGradeProjection.Workspace budget, SolveControl control) {
        inner = Math.min(4 * h, 384);
        edge = inner * 2 + 1;
        budget.claim(2048L + 32L * edge * edge);
        flood = new LegacyFlood(edge, control);
        raw = new float[edge * edge];
        lower = new float[raw.length];
        composed = new float[raw.length];
    }

    boolean empty(int cx, int cz, int radius, ValleySection sampler, TerraceDrainage.HeightSource source,
                  int h, boolean sections, SolveControl control) {
        if (source == null || inner >= radius || 3 * h >= inner) return false;
        sampler.prepare(cx - inner, cz - inner, edge, source);
        for (int z = -inner; z <= inner; z++) {
            if ((z & 31) == 0) control.check();
            for (int x = -inner; x <= inner; x++) {
                int p = (z + inner) * edge + x + inner;
                float value = (float) sampler.survey(cx + x, cz + z, source);
                raw[p] = Float.isFinite(value) ? (float) sampler.raw() : Float.NEGATIVE_INFINITY;
                composed[p] = value;
            }
        }
        flood.levels(raw);
        for (int p = 0; p < raw.length; p++) lower[p] = flood.level[p] - raw[p];
        // If even the optimistic composed exit fails, restricting it to
        // rays cannot certify an empty panel. Fall through to exact discovery.
        if (!clear(3 * h, sections)) return false;
        if (paths(cx, cz, radius, 3 * h, sections, sampler, source)) return true;
        for (int i = -inner; i <= inner; i++) {
            ray(cx, cz, i, -inner, 0, -1, radius, sampler, source);
            ray(cx, cz, i, inner, 0, 1, radius, sampler, source);
            if (Math.abs(i) < inner) {
                ray(cx, cz, -inner, i, -1, 0, radius, sampler, source);
                ray(cx, cz, inner, i, 1, 0, radius, sampler, source);
            }
        }
        return clear(3 * h, sections);
    }

    // Each witness certifies its whole connected interior sublevel set.
    // Mark only cells which individually meet their depth bound. The open
    // inner rim is never used as evidence of a path to the actual panel rim.
    private boolean paths(int cx, int cz, int radius, int span, boolean sections,
                          ValleySection sampler, TerraceDrainage.HeightSource source) {
        java.util.Arrays.fill(flood.end, 0);
        for (int pass = 1; pass <= 4; pass++) {
            int low = -1;
            float limit = Float.POSITIVE_INFINITY;
            for (int z = -span; z <= span; z++) {
                int mid = (inner + z) * edge + inner;
                for (int k = mid - span; k <= mid + span; k++) {
                    if (!(composed[k] < raw[k])) continue;
                    double depth = Math.max(sections ? 5 : 7, lower[k] + SpillClosure.CLOSED_DEPTH);
                    float allowed = (float) (composed[k] + depth);
                    if (allowed - composed[k] > depth) allowed = Math.nextDown(allowed);
                    if (allowed < limit) {
                        low = k;
                        limit = allowed;
                    }
                }
            }
            if (low < 0) return true;
            if (!drains(sampler, cx, cz, radius, low % edge - inner, low / edge - inner, limit, source)) return false;
            int tail = 0;
            flood.end[low] = pass;
            flood.heap[tail++] = low;
            for (int head = 0; head < tail; head++) {
                int k = flood.heap[head];
                double depth = Math.max(sections ? 5 : 7, lower[k] + SpillClosure.CLOSED_DEPTH);
                if (limit - composed[k] <= depth) raw[k] = Float.NEGATIVE_INFINITY;
                if (k >= edge) tail = add(k - edge, limit, pass, tail);
                if (k % edge > 0) tail = add(k - 1, limit, pass, tail);
                if (k % edge < edge - 1) tail = add(k + 1, limit, pass, tail);
                if (k + edge < raw.length) tail = add(k + edge, limit, pass, tail);
            }
        }
        return false;
    }

    private boolean drains(ValleySection sampler, int x, int z, int radius, int dx, int dz, float limit,
                           TerraceDrainage.HeightSource source) {
        int side = 2 * radius + 1, size = 0;
        int[] heap = new int[side * side];
        boolean[] seen = new boolean[heap.length];
        int start = (radius + dz) * side + radius + dx;
        seen[start] = true;
        heap[size++] = start;
        for (int budget = 8 * radius; budget > 0 && size > 0; budget--) {
            int p = heap[--size];
            int a = p % side - radius, b = p / side - radius;
            float value = (float) sampler.survey(x + a, z + b, source);
            if (value > limit) continue;
            if (!Float.isFinite(value) || Math.abs(a) == radius || Math.abs(b) == radius) return true;
            int along = a < 0 ? -1 : 1, across = b < 0 ? -side : side;
            if (Math.abs(a) < Math.abs(b)) {
                int swap = along;
                along = across;
                across = swap;
            }
            for (int q : new int[]{p - along, p - across, p + across, p + along}) {
                if (seen[q]) continue;
                seen[q] = true;
                heap[size++] = q;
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

    private boolean clear(int span, boolean sections) {
        flood.levels(composed);
        for (int z = -span; z <= span; z++) {
            int mid = (inner + z) * edge + inner;
            for (int p = mid - span; p <= mid + span; p++) {
                float upper = flood.level[p] - composed[p];
                if (composed[p] < raw[p] && upper > (sections ? 5 : 7)
                        && upper > lower[p] + SpillClosure.CLOSED_DEPTH) return false;
            }
        }
        return true;
    }

    private void ray(int cx, int cz, int x, int z, int dx, int dz, int radius, ValleySection sampler,
                     TerraceDrainage.HeightSource source) {
        int p = (inner + z) * edge + inner + x;
        float high = composed[p];
        if (!Float.isFinite(high)) return;
        // An omitted ray can only increase the upper bound.
        if (((x + z) & 3) != 0) {
            composed[p] = Float.POSITIVE_INFINITY;
            return;
        }
        for (int k = 1; k <= radius - inner; k++) {
            float level = (float) sampler.survey(cx + x + k * dx, cz + z + k * dz, source);
            if (!Float.isFinite(level)) break;
            high = Math.max(high, level);
        }
        composed[p] = high;
    }
}
