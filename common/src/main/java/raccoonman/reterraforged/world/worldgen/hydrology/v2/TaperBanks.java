package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/** The two banks of a narrowing end, a stretch of it at a time: the
 * largest profile below the stored banks with the steepest allowed change. */
final class TaperBanks {
    static final int STEPS = 32;
    private static final double RATE = 1.3;
    static final long BYTES = 48 + 2 * AdaptiveLeaves.arrayBytes((STEPS + 1) * 8L);
    private final double[] left = new double[STEPS + 1], right = new double[STEPS + 1];
    private Object owner;
    private int stream, first;

    boolean covers(FluvialReader r, int s, int start) {
        return owner == r.identity && stream == s && first == start;
    }

    void sample(FluvialReader r, int s, int start, int end, double origin, double step, RiverEdges edges) {
        int count = Math.min(STEPS, end - start);
        int key = RiverEdges.key(r.v, r.v.start[s]);
        double run = end * step;
        double span = Math.min(run, r.v.width[r.v.start[s + 1] - 1]);
        for (int i = 0; i <= count; i++) {
            double along = (start + i) * step;
            double share = Planform.smooth(along / span);
            edges.taperStation(r, s, origin + along);
            left[i] = MouthTaper.bank(r, edges, false, key, origin, run, along, share);
            right[i] = MouthTaper.bank(r, edges, true, key, origin, run, along, share);
        }
        // A narrow station beyond this window can still force an earlier
        // retreat. Stop once even a bank of zero can no longer affect the end.
        double rise = step * RATE;
        for (int d = 1; d <= start && d * rise < Math.max(left[0], right[0]); d++) {
            double along = (start - d) * step;
            double share = Planform.smooth(along / span);
            edges.taperStation(r, s, origin + along);
            left[0] = Math.min(left[0], MouthTaper.bank(r, edges, false, key, origin, run, along, share) + d * rise);
            right[0] = Math.min(right[0], MouthTaper.bank(r, edges, true, key, origin, run, along, share) + d * rise);
        }
        for (int d = 1; start + count + d <= end && d * rise < Math.max(left[count], right[count]); d++) {
            double along = (start + count + d) * step;
            double share = Planform.smooth(along / span);
            edges.taperStation(r, s, origin + along);
            left[count] = Math.min(left[count], MouthTaper.bank(r, edges, false, key, origin, run, along, share) + d * rise);
            right[count] = Math.min(right[count], MouthTaper.bank(r, edges, true, key, origin, run, along, share) + d * rise);
        }
        for (int i = 1; i <= count; i++) {
            left[i] = Math.min(left[i], left[i - 1] + rise);
            right[i] = Math.min(right[i], right[i - 1] + rise);
        }
        for (int i = count - 1; i >= 0; i--) {
            left[i] = Math.min(left[i], left[i + 1] + rise);
            right[i] = Math.min(right[i], right[i + 1] + rise);
        }
        // A dip ahead may limit the retreat, but cannot pull the first
        // station off the incoming banks. Keep this anchor across windows.
        edges.taperStation(r, s, origin);
        double a = -edges.left(), b = edges.right();
        for (int i = 0; i <= count; i++) {
            double limit = (start + i) * rise;
            if (limit >= Math.max(a, b)) break;
            left[i] = Math.max(left[i], a - limit);
            right[i] = Math.max(right[i], b - limit);
        }
        first = start;
        stream = s;
        owner = r.identity;
    }

    double at(boolean positive, int index, double f) {
        double[] bank = positive ? right : left;
        int i = index - first;
        return bank[i] + (bank[i + 1] - bank[i]) * f;
    }
}
