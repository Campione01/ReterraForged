package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/** The two inward normals of a sharp bend meet before they reach the bank. */
final class BedTurn {
    static final long BYTES = 96;
    private static final int ROW = RiverTable.ROW_BLOCKS;
    private Object owner;
    private int first, end;
    private float from, until;
    private double x, z, tx, tz, sin, centre, range;

    // Reserve only folds that can skip a whole pair of rows. Use the
    // existing protected code after the real fronts have been placed.
    static void mark(ChannelVectors v, double[] arc, int s, byte[] fronts, byte[] folds) {
        if (v.kind != null && v.kind[s] != ChannelVectors.KIND_ACTIVE || v.isDry(s)) return;
        int start = v.table.start[s], last = v.table.start[s + 1] - 1;
        for (int j = v.start[s] + 1; j < v.start[s + 1] - 1; j++) {
            int in = j;
            j = StreamBends.lastAt(v.x, v.z, j, v.start[s + 1] - 1);
            if (j == v.start[s + 1] - 1) break;
            if (folds != null) fold(v, arc, s, in, j, folds);
            if (fronts == null) continue;
            double reach = reach(v, arc, in, j);
            if (Math.abs(reach) < ROW) continue;
            double extent = Math.abs(reach) + Math.max(v.width[in], v.width[j]) * 0.5;
            int a = Math.max(start, start + (int) Math.floor((arc[j] - extent) / ROW));
            int b = Math.min(last, start + (int) Math.ceil((arc[j] + extent) / ROW));
            for (int i = a; i < b; i++) {
                if (fronts[i] == 0 && pool(v.table, i) && pool(v.table, i + 1)) fronts[i] = RiffleFront.PIN;
            }
        }
    }

    static long foldBytes(int vertices) {
        return 8L + AdaptiveLeaves.arrayBytes(vertices);
    }

    // A chord turned past a right angle can put its extension inside
    // the sector shared by two end caps. At radius R the inner normals
    // consume R tan(angle / 2) of each chord. Mark only reversals where
    // that reaches the midpoint between the adjacent chord centres.
    private static void fold(ChannelVectors v, double[] arc, int s, int in, int out, byte[] strength) {
        double ax = (double) v.x[in] - v.x[in - 1], az = (double) v.z[in] - v.z[in - 1];
        double bx = (double) v.x[out + 1] - v.x[out], bz = (double) v.z[out + 1] - v.z[out];
        double dot = ax * bx + az * bz;
        if (dot >= 0) return;
        double a = arc[in] - arc[in - 1], b = arc[out + 1] - arc[out];
        double width = Math.max(v.width[in], v.width[out]);
        // cot(angle / 2) stays finite even on an exact reversal.
        if (a <= 0 || b <= 0 || width <= 0 || (a + b) * Math.abs(ax * bz - az * bx) >= 2 * width * (a * b - dot)) return;
        int first = in;
        while (first > v.start[s] && arc[in] - arc[first - 1] < 1.5 * width) first--;
        for (int p = first; p < v.start[s + 1] && arc[p] - arc[in] < 1.5 * width; p++) {
            double d = Math.abs(arc[p] - arc[in]) / width;
            int share = (int) Math.round(255 * Planform.smooth((1.5 - d) / 0.75));
            strength[p] = (byte) Math.max(strength[p] & 255, share);
        }
    }

    private static boolean pool(RiverTable table, int i) {
        return table.islandTop[i] == 0 && (table.reach[i] == ColumnClass.PLACE_POOL
            || table.reach[i] == ColumnClass.PLACE_BED);
    }

    // The missing half of the arc is d tan(turn / 2) at distance d.
    private static double reach(ChannelVectors v, double[] arc, int in, int j) {
        double ax = (double) v.x[in] - v.x[in - 1], az = (double) v.z[in] - v.z[in - 1];
        double bx = (double) v.x[j + 1] - v.x[j], bz = (double) v.z[j + 1] - v.z[j];
        double product = (arc[in] - arc[in - 1]) * (arc[j + 1] - arc[j]);
        if (product <= 0) return 0;
        double den = product + ax * bx + az * bz;
        if (den <= 0) return 0;
        double half = 0.5 * Math.max(v.width[in], v.width[j]);
        return half * Math.clamp((ax * bz - az * bx) / den, -FluvialReader.BEND_TAN_CAP, FluvialReader.BEND_TAN_CAP);
    }

    private void locate(FluvialReader r, int s, double at, double side) {
        var v = r.v;
        int start = v.table.start[s], last = v.table.start[s + 1] - 1;
        byte[] fronts = r.fronts(s);
        owner = r.identity;
        first = (int) at;
        end = first + 1;
        while (first > start && fronts[first - 1] == RiffleFront.PIN && pool(v.table, first - 1)) first--;
        while (end < last && fronts[end] == RiffleFront.PIN && pool(v.table, end + 1)) end++;
        // Pins can merge. Keep their full extent for the grade, and
        // intersect every decision's interval, including misses.
        double lower = first, upper = end;
        range = 0;
        int a = RiverEdges.segment(r, s, (first - start) * (double) ROW);
        int best = -1, out = -1;
        for (int j = a + 1; j < v.start[s + 1] - 1 && r.arcAt[j] < (end - start) * ROW; j++) {
            int in = j;
            j = StreamBends.lastAt(v.x, v.z, j, v.start[s + 1] - 1);
            if (j == v.start[s + 1] - 1) break;
            double span = reach(v, r.arcAt, in, j);
            if (side * span <= 0 || Math.abs(span) < ROW) continue;
            double station = start + r.arcAt[in] / ROW;
            double extent = (Math.abs(span) + Math.max(v.width[in], v.width[j]) * 0.5) / ROW;
            double lo = station - extent, hi = station + extent;
            if (at <= lo) {
                upper = Math.min(upper, lo);
                continue;
            }
            if (at >= hi) {
                lower = Math.max(lower, hi);
                continue;
            }
            lower = Math.max(lower, Math.nextUp(lo));
            upper = Math.min(upper, hi);
            if (best >= 0) {
                double middle = 0.5 * (centre + station);
                if (at <= middle) {
                    upper = Math.min(upper, middle);
                    continue;
                }
                lower = Math.max(lower, Math.nextUp(middle));
            }
            best = in;
            out = j;
            centre = station;
            range = extent;
        }
        // Keep even part of a row. Round inward so a hit in [from, until)
        // always takes the same branches as the double comparisons above.
        from = (float) lower;
        until = (float) upper;
        if (from < lower) from = Math.nextUp(from);
        if (until > upper) until = Math.nextDown(until);
        if (best < 0) return;
        x = v.x[best];
        z = v.z[best];
        double before = r.arcAt[best] - r.arcAt[best - 1], after = r.arcAt[out + 1] - r.arcAt[out];
        double ax = (x - v.x[best - 1]) / before, az = (z - v.z[best - 1]) / before;
        double bx = (v.x[out + 1] - x) / after, bz = (v.z[out + 1] - z) / after;
        double norm = Math.hypot(ax + bx, az + bz);
        if (norm == 0) {
            range = 0;
            return;
        }
        tx = (ax + bx) / norm;
        tz = (az + bz) / norm;
        sin = Math.abs(ax * tz - az * tx);
    }

    // Both chords use the same tangent through the bisector. Let the
    // ordinary section take over again on the two sides of the fold.
    double shift(FluvialReader r, int s, double at, double side, int px, int pz) {
        if (owner != r.identity || !(at >= from && at < until)) {
            int i = (int) at;
            RiverTable table = r.v.table;
            if (i + 1 >= table.start[s + 1] || !pool(table, i) || !pool(table, i + 1)) return 0;
            locate(r, s, at, side);
        }
        if (range == 0 || Math.abs(at - centre) >= range) return 0;
        double along = (px - x) * tx + (pz - z) * tz;
        double inside = Math.copySign(1, side) * ((pz - z) * tx - (px - x) * tz);
        double spread = 2 * inside * sin;
        if (spread <= Math.abs(along)) return 0;
        double weight = Planform.smooth(1 - Math.abs(along) / spread);
        double room = Math.min(range - Math.abs(at - centre), Math.min(at - first, end - at));
        return weight * Planform.smooth(room * 0.5) * (Math.clamp(centre + along / ROW, first, end) - at);
    }
}
