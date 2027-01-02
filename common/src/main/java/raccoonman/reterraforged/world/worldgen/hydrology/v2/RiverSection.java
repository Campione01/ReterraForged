package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/**
 * The cross-section of a stored river: how wide it is at a place, how deep its bed lies and how high its banks stand. Everything that
 * draws a river, cuts the ground beside it or leaves it out asks here, so that water, bank and reach always fit together.
 * <p>
 * A place is a segment {@code q}, named by its first vertex, and the share {@code t} (0 to 1) of its length. All lengths are blocks.
 */
public final class RiverSection {
    /** How high a bank stands over its water where nothing else is known of it: the default of {@link ReadParameters#freeboard}. */
    public static final float PLAIN_BANK_BLOCKS = 1.0F;
    // Wetting is strict. An axis through block centres needs a radius just over one.
    private static final double CLEAR_WIDTH = Math.nextUp(2.0);

    private RiverSection() {}

    /** Signed transverse distance in blocks. Right is positive looking downstream. */
    static double offset(ChannelVectors v, int q, double t, int x, int z) {
        double dx = (double) v.x[q + 1] - v.x[q], dz = (double) v.z[q + 1] - v.z[q];
        double px = (double) x - v.x[q] - t * dx, pz = (double) z - v.z[q] - t * dz;
        return Math.copySign(Math.sqrt(px * px + pz * pz), dx * pz - dz * px);
    }

    static double offset(FluvialReader r, int q, double t, int x, int z) {
        double d = offset(r.v, q, t, x, z);
        // A lone pool has no tangent to borrow. Keep placement's signed cross product, even at zero.
        if (!r.repeated(q)) return d;
        return right(r, q, x, z) ? Math.abs(d) : -Math.abs(d);
    }

    // Beyond a corner, the whole sector projecting onto the vertex belongs
    // to the outside of the turn. The extension of either chord can run
    // through that sector. It is not a boundary between the two banks.
    private static double bedOffset(FluvialReader r, int stream, int q, double t, int x, int z, double radius, OutletRapid rapid) {
        if (rapid != null || !r.rp.softWaters || t != 0 && t != 1) return radius;
        var v = r.v;
        int vertex = t == 0 ? q : q + 1;
        int a = vertex - 1, b = vertex;
        int start = v.start[stream], end = v.start[stream + 1] - 1;
        while (a >= start && point(v, a)) a--;
        while (b < end && point(v, b)) b++;
        double px = x - (double) v.x[vertex], pz = z - (double) v.z[vertex];
        if (a >= start && b < end) {
            double ax = (double) v.x[vertex] - v.x[a], az = (double) v.z[vertex] - v.z[a];
            double bx = (double) v.x[b + 1] - v.x[vertex], bz = (double) v.z[b + 1] - v.z[vertex];
            // A widening chord can win on its clamped end even while
            // the other chord still projects inside. Only the sector
            // *past both ends* belongs to the outside of the bend.
            if (t == 0 ? px * ax + pz * az < 0 : px * bx + pz * bz > 0) return radius;
            double turn = ax * bz - az * bx;
            if (turn != 0) return Math.copySign(radius, -turn);
            if (ax * bx + az * bz > 0) return radius;
        }
        // A free cap (also at a join) has no outside. The shoulders use
        // the lateral component, leaving the axial run to the round toe.
        int k = a >= start ? a : b;
        if (k >= end) return radius;
        double dx = (double) v.x[k + 1] - v.x[k], dz = (double) v.z[k + 1] - v.z[k];
        return Math.clamp((dx * pz - dz * px) / Math.sqrt(dx * dx + dz * dz), -Math.abs(radius), Math.abs(radius));
    }

    private static boolean folded(FluvialReader r, int q) {
        byte[] folds = r.derived().folds();
        return folds != null && (folds[q] | folds[q + 1]) != 0;
    }

    // Inside a reversal the offset trough can cross its own centreline:
    // even a single winning chord can send a whole row through that fold.
    // Give the overlapping arms a common trough, retaining the unshifted
    // depth of each row. Blend in depth, never in station or water level.
    private static double foldedBed(FluvialReader r, int s, int q, double t, double at, int x, int z, double radius,
                                    double half, double level, double floor, RiverEdges edges) {
        byte[] folds = r.derived().folds();
        double share = ((1 - t) * (folds[q] & 255) + t * (folds[q + 1] & 255)) / 255;
        double d = Math.abs(radius);
        if (d >= half) return floor;
        var v = r.v;
        var table = v.table;
        double[] arc = r.arcAt;
        double here = arc[q] + t * (arc[q + 1] - arc[q]);
        int first = q, end = v.start[s + 1] - 1;
        while (first > v.start[s] && arc[first] > here - 3 * half) first--;
        double sum = 0, weights = 0;
        // The rank is distance in half-widths. Use the same candidates on
        // both sides of the bisector, fading the farther bed over six blocks.
        for (int k = first; k < end && arc[k] < here + 3 * half; k++) {
            double dx = (double) v.x[k + 1] - v.x[k], dz = (double) v.z[k + 1] - v.z[k];
            double run = arc[k + 1] - arc[k];
            if (run <= 0) continue;
            double px = x - (double) v.x[k], pz = z - (double) v.z[k];
            double u = ColumnComposer.projectionT(px, pz, dx, dz, dx * dx + dz * dz);
            px -= u * dx;
            pz -= u * dz;
            double span = halfWidth(width(v, k, u), r.rp.minHalfWidth);
            double distance = Math.sqrt(px * px + pz * pz);
            double gap = distance * half / span - d;
            if (gap >= 6) continue;
            double along = Math.abs(arc[k] + u * run - here);
            double weight = Planform.smooth(1 - gap / 6) * Planform.smooth(3 - along / half);
            if (weight == 0) continue;
            double other = ((1 - u) * (folds[k] & 255) + u * (folds[k + 1] & 255)) / 255;
            share = Math.max(share, weight * other);
            double row = row(v, arc, s, k, u);
            int i = (int) row, j = Math.min(i + 1, table.start[s + 1] - 1);
            double deep = depth(v, k, u) + (table.deepBy[i] + (row - i) * (table.deepBy[j] - table.deepBy[i]))
                * RiverTable.FINE_BLOCKS;
            double shore = Math.max(1, Math.min(r.rp.edgeDepth, deep));
            double side = Planform.smooth((distance - 1) / Math.max(1, span - 1));
            sum += weight * (Math.max(1, deep) * (1 - side) + shore * side);
            weights += weight;
        }
        if (weights <= 0) return floor;
        share *= Planform.smooth((half - d) / 3);
        double depth = sum / weights;
        double rough = edges == null ? 0 : RiverBedRelief.rough(table, (int) at);
        // The two arms count their blocks along the river from different ends of the bend. The fold takes a field of the map.
        if (rough != 0) depth += rough * edges.pool(r, (int) at).wave(x, z) * Math.min(1, (depth - 1) * 0.5);
        return floor + share * (level - depth - floor);
    }

    private static double capBed(double floor, double water, double half, double radius, double lateral) {
        // Fraction of the squared run left from this cross-section to the rim.
        double room = half * half - lateral * lateral;
        if (room <= 0 || floor >= water - 1) return floor;
        double share = Planform.smooth((half * half - radius * radius) / room);
        return water - 1 - (water - 1 - floor) * share;
    }

    /** Edge of the flowing arm on one side of a column, signed blocks from the axis. */
    static double edge(RiverTable table, int stream, double at, double half, double offset, boolean right) {
        return edge(table, stream, at, at, half, offset, right, 0);
    }

    /** Follow the column's fraction of one arm, even where an island tapers to a point. */
    static double armSlope(RiverTable table, int stream, double at, double half, double offset, double length) {
        if (!(length > 0)) return 0;
        int first = table.start[stream], last = table.start[stream + 1] - 1;
        double step = RiverTable.ROW_BLOCKS;
        double end = (last - first - 1) * step;
        double position = at <= last - 1 ? (at - first) * step : end + (at - last + 1) * (length - end);
        double lo = Math.max(0, position - step * 0.5), hi = Math.min(length, position + step * 0.5);
        double from = row(first, last, lo, length), to = row(first, last, hi, length);
        int islands = divides(table, false, from, to) ? 1 : 0;
        if (table.island2Half != null && divides(table, true, from, to)) islands |= 2;
        double left = edge(table, stream, at, at, half, offset, false, islands);
        double right = edge(table, stream, at, at, half, offset, true, islands);
        if (!(right > left)) return 0;
        double fraction = Math.clamp((offset - left) / (right - left), 0.0, 1.0);
        double before = across(table, stream, at, from, half, offset, fraction, islands);
        double after = across(table, stream, at, to, half, offset, fraction, islands);
        return (after - before) / (hi - lo);
    }

    private static boolean divides(RiverTable table, boolean second, double from, double to) {
        for (int row = (int) from; row <= (int) Math.ceil(to); row++) {
            if ((second ? table.island2Half[row] : RiverIslands.halfSteps(table, row)) != 0) return true;
        }
        return false;
    }

    private static double across(RiverTable table, int stream, double at, double row, double half, double offset,
                                 double fraction, int islands) {
        double left = edge(table, stream, at, row, half, offset, false, islands);
        double right = edge(table, stream, at, row, half, offset, true, islands);
        return left + fraction * (right - left);
    }

    private static double edge(RiverTable table, int stream, double at, double row, double half, double offset, boolean right,
                               int islands) {
        int i = (int) row, j = Math.min(i + 1, table.start[stream + 1] - 1);
        double f = row - i;
        int side = right ? RiverTable.CAUSE_RIGHT_SHIFT : 0;
        double edge = bankEdge(table, i, j, f, half, right, motion(table, i, j, f, side, half));
        return clipped(table, stream, at, offset, right, islands, i, j, f, edge);
    }

    private static double clipped(RiverTable table, int stream, double at, double offset, boolean right,
                                  int islands, int i, int j, double f, double edge) {
        if (islands == 0 && table.islandHalf[i] == 0 && table.islandHalf[j] == 0
                && table.islandTop[i] == 0 && table.islandTop[j] == 0
                && (table.island2Half == null || (table.island2Half[i] | table.island2Half[j]) == 0)) return edge;
        int a = (int) at, b = Math.min(a + 1, table.start[stream + 1] - 1);
        edge = islandEdge(table, false, i, j, f, offset >= center(table.islandAt, a, b, at - a),
            right, edge, (islands & 1) != 0);
        return table.island2Half == null ? edge
            : islandEdge(table, true, i, j, f, offset >= center(table.island2At, a, b, at - a),
                right, edge, (islands & 2) != 0);
    }

    private static double bankEdge(RiverTable table, int i, int j, double f, double half, boolean right, double motion) {
        double bar = unsigned(right ? table.barRight : table.barLeft, i, j, f) * RiverTable.FINE_BLOCKS;
        if (motion != 0) bar = Math.max(bar, -motion);
        if (motion > 0 && bar == 0) bar = -motion;
        return right ? half - bar : bar - half;
    }

    private static double islandEdge(RiverTable table, boolean second, int i, int j, double f, boolean onRight,
                                     boolean right, double edge, boolean keepTip) {
        if (onRight == right) return edge;
        int left = second ? table.island2Half[i] & 255 : RiverIslands.halfSteps(table, i);
        int next = second ? table.island2Half[j] & 255 : RiverIslands.halfSteps(table, j);
        double radius = (left + f * (next - left)) * RiverTable.ISLAND_HALF_BLOCKS;
        if (radius == 0 && !keepTip) return edge;
        double middle = center(second ? table.island2At : table.islandAt, i, j, f);
        return right ? Math.min(edge, middle - radius) : Math.max(edge, middle + radius);
    }

    static double unsigned(byte[] values, int i, int j, double f) {
        int a = values[i] & 255;
        return a + f * ((values[j] & 255) - a);
    }

    static int limit(double width) { return width < 8 ? 1 : width < 21 ? 2 : 3; }

    // The marked stations come from the river's groups. Let each lobe run out before the next peak.
    // Positive is a recess, negative is solid ground inside the nominal channel.
    static double motion(RiverTable table, int stream, double at, double half, boolean right) {
        int i = (int) at, j = Math.min(i + 1, table.start[stream + 1] - 1);
        return motion(table, i, j, at - i, right ? RiverTable.CAUSE_RIGHT_SHIFT : 0, half);
    }

    private static double motion(RiverTable table, int i, int j, double f, int side, double half) {
        int a = table.causes[i] >> side & 15, b = table.causes[j] >> side & 15;
        if (a == 0 && b == 0) return 0;
        int peak = a == 0 ? j : b == 0 || f < 0.5 ? i : j;
        int cause = peak == i ? a : b;
        double mark = peak(table, peak, cause, side, half);
        if (mark == 0) return 0;
        double height = Math.abs(mark);
        double along = (peak == i ? f : 1 - f) * RiverTable.ROW_BLOCKS;
        double radius = 1.5 + (seed(table, peak) >>> 3 & 15) / 6.0;
        if (a != b) height *= Planform.smooth((radius - along) / (radius - 1));
        return mark > 0 ? height : spur(table, i, j, f, side, half, height);
    }

    private static int seed(RiverTable table, int peak) {
        return (table.phase[peak] & 255) * 31 + table.deepAt[peak] * 17 + table.deepBy[peak];
    }

    static double peak(RiverTable table, int row, int cause, int side, double half) {
        boolean cut = cause == RiverTable.CAUSE_SCAR || cause == RiverTable.CAUSE_WATERING_PLACE;
        if (!cut && cause != RiverTable.CAUSE_ROOTS && cause != RiverTable.CAUSE_ROCK && cause != RiverTable.CAUSE_SLUMP) return 0;
        if (cut && ((side == 0 ? table.bankLeft : table.bankRight)[row] & 255) == RiverTable.BANK_AS_GROUND) return 0;
        int height = 1 + (seed(table, row) & 255) % limit(2 * half);
        if (cause == RiverTable.CAUSE_SLUMP) return -1;
        return cut ? height : -height;
    }

    static double spur(RiverTable table, int i, int j, double f, int side, double half, double height) {
        // Preserve the two clear blocks between any opposing features, including a submerged bar, and the full arm beside an island.
        double other = unsigned(side == 0 ? table.barRight : table.barLeft, i, j, f) * RiverTable.FINE_BLOCKS;
        double space = 2 * half - other - CLEAR_WIDTH;
        int opposite = RiverTable.CAUSE_RIGHT_SHIFT - side;
        if (((table.causes[i] | table.causes[j]) >> opposite & 15) != 0) {
            space = Math.min(space, half - CLEAR_WIDTH * 0.5);
        }
        if ((table.islandHalf[i] | table.islandHalf[j]) != 0) {
            double centre = center(table.islandAt, i, j, f);
            double rim = unsigned(table.islandHalf, i, j, f) * RiverTable.ISLAND_HALF_BLOCKS;
            space = Math.min(space, half - (side == 0 ? -centre : centre) - rim - RiverIslands.BANK_GAP);
        }
        if (table.island2Half != null && (table.island2Half[i] | table.island2Half[j]) != 0) {
            double centre = center(table.island2At, i, j, f);
            double rim = unsigned(table.island2Half, i, j, f) * RiverTable.ISLAND_HALF_BLOCKS;
            space = Math.min(space, half - (side == 0 ? -centre : centre) - rim - RiverIslands.BANK_GAP);
        }
        if (space <= 0) return 0;
        return -Math.min(height, space);
    }

    static boolean point(ChannelVectors v, int q) {
        return v.x[q] == v.x[q + 1] && v.z[q] == v.z[q + 1];
    }

    // A vertical drop keeps its radius and water. Borrow only a direction
    // from this stream, downstream first, upstream at a terminal drop.
    static int tangent(FluvialReader r, int q) {
        ChannelVectors v = r.v;
        if (!r.rp.softWaters || !point(v, q)) return q;
        int s = r.streamOf(q), last = v.start[s + 1] - 1;
        while (q < last && point(v, q)) q++;
        if (q < last) return q;
        q--;
        while (q > v.start[s] && point(v, q)) q--;
        return q;
    }

    static boolean right(FluvialReader r, int q, int x, int z) {
        return right(r.v, tangent(r, q), x, z);
    }

    static boolean right(ChannelVectors v, int q, int x, int z) {
        return ((double) v.x[q + 1] - v.x[q]) * (z - (double) v.z[q])
            >= ((double) v.z[q + 1] - v.z[q]) * (x - (double) v.x[q]);
    }

    static int feature(RiverTable table, int stream, double at, boolean right) {
        int i = (int) at, j = Math.min(i + 1, table.start[stream + 1] - 1);
        int side = right ? RiverTable.CAUSE_RIGHT_SHIFT : 0;
        int a = table.causes[i] >> side & 15, b = table.causes[j] >> side & 15;
        return a == 0 ? b : b == 0 || at - i < 0.5 ? a : b;
    }

    /** The same signed contact is used for the placed column, neighbouring seals and the lake inlet. */
    static double recess(FluvialReader r, int q, double t, int x, int z, double width) {
        var table = r.v.table;
        if (table == null || r.kindAt != null && r.kindAt[q] != ChannelVectors.KIND_ACTIVE) return 0;
        int stream = r.streamOf(q);
        double at = row(r.v, r.arcAt, stream, q, t);
        return Math.max(0, bankMotion(r, stream, q, t, at, width, right(r, q, x, z), x, z));
    }

    // A watering recess starts at the stored shore. Once the rapid owns the
    // section that recess would put water behind the solid shoulder.
    static double bankMotion(FluvialReader r, int stream, int q, double t, double at, double width, boolean right, int x, int z) {
        double half = halfWidth(width, r.rp.minHalfWidth);
        double move = BankLobe.at(r, stream, q, at, half, right, x, z);
        if (move <= 0 || !r.rp.softWaters) return move;
        return OutletRapid.section(r, stream, q, t, -half, half) == null ? move : 0;
    }

    private static double center(byte[] values, int i, int j, double f) {
        return (values[i] + f * (values[j] - values[i])) * RiverTable.ISLAND_AT_BLOCKS;
    }

    /** Height above water, or NaN where this cross-section carries water. */
    static double island(RiverTable table, int stream, double at, double offset) {
        int i = (int) at, j = Math.min(i + 1, table.start[stream + 1] - 1);
        double f = at - i;
        byte[] tops = islandTops(table, i, j, f, offset);
        return tops == null ? Double.NaN : top(tops, i, j, f);
    }

    static boolean hasIslands(RiverTable table, int i, int j) {
        return (table.islandHalf[i] | table.islandHalf[j]) != 0
            || table.island2Half != null && (table.island2Half[i] | table.island2Half[j]) != 0;
    }

    static boolean hasBars(RiverTable table, int i, int j) {
        return barMask(table, i, j) != 0;
    }

    // The union of the four unsigned widths bounds either interpolation,
    // including the two different side conventions on the centre line.
    private static int barMask(RiverTable table, int i, int j) {
        return (table.barLeft[i] | table.barLeft[j] | table.barRight[i] | table.barRight[j]) & 255;
    }

    // Each deposit code is a single bit. Keep the ordinary lobe test
    // for their union, which could also indicate a watering place.
    private static boolean lobe(int causes) {
        return causes != 0 && causes != RiverTable.CAUSE_BAR && causes != RiverTable.CAUSE_SPIT;
    }

    static boolean hasLobes(RiverTable table, int i, int j) {
        int causes = (table.causes[i] | table.causes[j]) & 255;
        return causes != 0 && (lobe(causes & 15) || lobe(causes >> RiverTable.CAUSE_RIGHT_SHIFT));
    }

    private static byte[] islandTops(RiverTable table, int i, int j, double f, double offset) {
        if (inside(table.islandAt, table.islandHalf, i, j, f, offset)) return table.islandTop;
        return table.island2Half != null && inside(table.island2At, table.island2Half, i, j, f, offset)
            ? table.island2Top : null;
    }

    private static boolean inside(byte[] centers, byte[] widths, int i, int j, double f, double offset) {
        double radius = unsigned(widths, i, j, f) * RiverTable.ISLAND_HALF_BLOCKS;
        // The last sub-block of a point can leave isolated dry pixels on a diagonal. It stays a shoal.
        return radius >= 1 && Math.abs(offset - center(centers, i, j, f)) <= radius;
    }

    private static double top(byte[] heights, int i, int j, double f) {
        int a = heights[i] & ~RiverTable.ISLAND_WOODED & 255;
        return (a + f * ((heights[j] & ~RiverTable.ISLAND_WOODED & 255) - a)) * RiverTable.FINE_BLOCKS;
    }

    static boolean bar(RiverTable table, int stream, double at, double half, double across) {
        return bar(table, stream, at, half, across, false);
    }

    static boolean bar(RiverTable table, int stream, double at, double half, double across, boolean moving) {
        int i = (int) at, j = Math.min(i + 1, table.start[stream + 1] - 1);
        boolean right = across > 0;
        int shift = right ? RiverTable.CAUSE_RIGHT_SHIFT : 0;
        byte[] bars = right ? table.barRight : table.barLeft;
        int first = (table.causes[i] >> shift) & 15, last = (table.causes[j] >> shift) & 15;
        int a = first == RiverTable.CAUSE_BAR || first == RiverTable.CAUSE_SPIT ? bars[i] & 255 : 0;
        int b = last == RiverTable.CAUSE_BAR || last == RiverTable.CAUSE_SPIT ? bars[j] & 255 : 0;
        double width = (a + (at - i) * (b - a)) * RiverTable.FINE_BLOCKS;
        double inward = half - Math.abs(across);
        if (moving) {
            // A voted face just outside the geometric bank must stay attached.
            if (inward < -1 || inward > width || width == 0) return false;
            double dry = exposed(table, stream, at, half, right);
            return dry > 0 && inward <= dry;
        }
        if (inward < 0 || inward > width || width == 0) return false;
        if (first == RiverTable.CAUSE_SPIT || last == RiverTable.CAUSE_SPIT) {
            return inward <= limit(2 * half) && inward <= 2 * half - CLEAR_WIDTH;
        }
        // A thin tip sinks into the shoal, leaving a progressively smaller shelf above water.
        return width >= 2 * RiverIslands.BAR_BLOCKS || inward <= width * ShoreCurve.fade(-width, 2 * RiverIslands.BAR_BLOCKS);
    }

    // Grade the width itself, including a step between two nonzero rows.
    // An exposed edge can end no farther out than either neighbouring row permits.
    static double exposed(RiverTable table, int stream, double at, double half, boolean right) {
        int first = table.start[stream], end = table.start[stream + 1];
        int i = (int) at, j = Math.min(i + 1, end - 1);
        int shift = right ? RiverTable.CAUSE_RIGHT_SHIFT : 0;
        byte[] bars = right ? table.barRight : table.barLeft;
        double a = shelf(table, i, bars, shift, half);
        double b = shelf(table, j, bars, shift, half);
        double width = a + (at - i) * (b - a);
        if (width <= 0) return 0;
        double step = .85 * RiverTable.ROW_BLOCKS;
        width = Math.min(width, a + (at - i) * step);
        for (int k = i - 1; k >= first && (at - k) * step < width; k--) {
            width = Math.min(width, shelf(table, k, bars, shift, half) + (at - k) * step);
        }
        width = Math.min(width, b + (j - at) * step);
        for (int k = j + 1; k < end && (k - at) * step < width; k++) {
            width = Math.min(width, shelf(table, k, bars, shift, half) + (k - at) * step);
        }
        return width;
    }

    private static double shelf(RiverTable table, int row, byte[] bars, int shift, double half) {
        int kind = table.causes[row] >> shift & 15;
        double width = (bars[row] & 255) * RiverTable.FINE_BLOCKS;
        if (kind == RiverTable.CAUSE_SPIT) return Math.max(0, Math.min(width, Math.min(limit(2 * half), 2 * half - CLEAR_WIDTH)));
        if (kind != RiverTable.CAUSE_BAR) return 0;
        return width * ShoreCurve.fade(-width, 2 * RiverIslands.BAR_BLOCKS);
    }

    /** Dry mid-channel land only, excluding deposits connected to a bank. */
    static boolean islandAt(FluvialReader r, int q, double t, int x, int z) {
        return landAt(r, q, t, x, z, false, null, 0, null);
    }

    /** The nearest segment owns its whole section, including dry bars and islands. No other segment may flood one. */
    static boolean landAt(FluvialReader r, int q, double t, int x, int z) {
        return landAt(r, q, t, x, z, null);
    }

    static boolean landAt(FluvialReader r, int q, double t, int x, int z, BlockSample scratch) {
        return landAt(r, q, t, x, z, true, null, 0, scratch);
    }

    static boolean landAt(FluvialReader r, int q, double t, int x, int z, boolean banks, BarLinks.Walk walk, double nd,
                          BlockSample scratch) {
        var face = land(r, q, t, x, z, banks, walk, nd, scratch, true, null);
        return face == DepositEdge.Face.LAND || face == DepositEdge.Face.BAR;
    }

    static DepositEdge.Face land(FluvialReader r, int q, double t, int x, int z, boolean banks, BarLinks.Walk walk,
                                 double nd, BlockSample scratch, boolean fill, RiverChoice winner) {
        RiverTable table = r.v.table;
        if (table == null || r.kindAt != null && r.kindAt[q] != ChannelVectors.KIND_ACTIVE) return DepositEdge.Face.WATER;
        int stream = r.streamOf(q);
        double at = row(r.v, r.arcAt, stream, q, t);
        int i = (int) at, j = Math.min(i + 1, table.start[stream + 1] - 1);
        boolean islands = hasIslands(table, i, j);
        if (!islands && !banks) return DepositEdge.Face.WATER;
        if (banks && RiverSill.exposed(r, stream, q, t, at, x, z, scratch)) return DepositEdge.Face.LAND;
        double width = width(r.v, q, t);
        boolean rockHead = table.reach[table.start[stream]] == ColumnClass.PLACE_ROCK;
        boolean marked = hasLobes(table, i, j);
        if (!islands && !marked && !rockHead && !hasBars(table, i, j)) return DepositEdge.Face.WATER;
        double across = offset(r, q, t, x, z), half = halfWidth(width, r.rp.minHalfWidth);
        if (islands && Double.isFinite(island(table, stream, at, across))) return DepositEdge.Face.LAND;
        if (!banks) return DepositEdge.Face.WATER;
        RiverEdges edges = winner != null ? winner.banks(r) : r.rp.softWaters ? RiverEdges.at(r, q, t, scratch) : null;
        double bank = edges == null ? half : edges.bank(across);
        boolean brook = BrookPath.reserved(r, q, width, across, x, z);
        if (marked && !brook && BankLobe.spur(r, stream, q, at, half, across, bank, x, z)) return DepositEdge.Face.LAND;
        OutletRapid rapid = edges == null || !rockHead ? null : OutletRapid.section(r, stream, q, t, edges.left(), edges.right());
        if (rapid != null && rapid.shoulder(across)) return DepositEdge.Face.LAND;
        if (brook) return DepositEdge.Face.WATER;
        boolean deposit = bar(r.v.table, stream, at, bank, across, edges != null);
        if (deposit && GravelBar.attached(r, stream, x, z, Math.abs(across) / half,
                edges == null ? nd : Math.abs(across) / half, walk, scratch)) return DepositEdge.Face.BAR;
        if (fill && edges != null && DepositEdge.near(r.v.table, stream, at, bank, across, deposit)
                && DepositEdge.fill(r, stream, x, z, scratch)) return DepositEdge.Face.BAR;
        return deposit ? DepositEdge.Face.SHOAL : DepositEdge.Face.WATER;
    }

    /** Annotate the winning active channel. A gravel bar reaches the bank at the water level. */
    static boolean classify(FluvialReader r, int q, double t, int x, int z, double base, double surface, double water,
                            double nd, double at, double across, BlockSample out, RiverEdges edges) {
        return classify(r, q, t, x, z, base, surface, water, nd, at, across, out, edges, false);
    }

    static boolean classify(FluvialReader r, int q, double t, int x, int z, double base, double surface, double water,
                            double nd, double at, double across, BlockSample out, RiverEdges edges, boolean marking) {
        ChannelVectors v = r.v;
        RiverTable table = v.table;
        int stream = out.stream;
        double half = halfWidth(out.channelWidth, r.rp.minHalfWidth);
        int last = table.start[stream + 1] - 1;
        int i = (int) at, j = Math.min(i + 1, last);
        boolean islands = hasIslands(table, i, j);
        byte[] tops = islands ? islandTops(table, i, j, at - i, across) : null;
        double high = tops == null ? Double.NaN : top(tops, i, j, at - i);
        double leftHalf = edges == null ? half : -edges.left(), rightHalf = edges == null ? half : edges.right();
        OutletRapid rapid = edges == null || table.reach[table.start[stream]] != ColumnClass.PLACE_ROCK
            ? null : OutletRapid.section(r, stream, q, t, -leftHalf, rightHalf);
        boolean shoulder = rapid != null && rapid.shoulder(across);
        int mask = barMask(table, i, j);
        boolean bars = mask != 0;
        boolean marked = hasLobes(table, i, j);
        boolean brook = (bars || marked) && tops == null && !shoulder && BrookPath.reserved(r, q, out.channelWidth, across, x, z);
        double bank = edges != null && (bars || marked) ? edges.bank(across) : half;
        // The attachment walk and its four faces depend on the banks,
        // not the filtered ground. The seal below still reads its own
        // neighbours, even when MARK already settled the attachment.
        int vote = edges == null || marking ? 0 : edges.barVote;
        if (brook) vote = -1;
        double inward = bank - Math.abs(across);
        boolean testBar = vote == 0 && bars && !shoulder && inward >= -1 && inward <= 1 + mask * RiverTable.FINE_BLOCKS;
        boolean deposit = testBar && bar(table, stream, at, bank, across, edges != null);
        boolean beach = vote > 0 || deposit && GravelBar.attached(r, stream, x, z,
            Math.abs(across) / half, edges == null ? nd : Math.abs(across) / half, out.bars, out);
        if (beach || shoulder) high = 0;
        int projection = shoulder ? RiverTable.CAUSE_ROCK : 0;
        if (marked && !brook && inward > 0 && inward <= 3 && !Double.isFinite(high)
                && BankLobe.spur(r, stream, q, at, half, across, bank, x, z)) {
            projection = feature(table, stream, at, across > 0);
            high = projection == RiverTable.CAUSE_ROCK ? 1 : 0;
        }
        if (testBar && !Double.isFinite(high) && edges != null) {
            boolean near = DepositEdge.near(table, stream, at, bank, across, deposit);
            if (near && DepositEdge.fill(r, stream, x, z, out)) {
                beach = true;
                high = 0;
            }
        }
        if (marking && bars && edges != null) edges.barVote = (byte) (beach ? 1 : -1);
        // Only a wet bed needs the two margins of its arm.
        double bedSide = across, left = 0, right = 0;
        if (!marking && !Double.isFinite(high)) {
            if (t == 0 || t == 1) bedSide = bedOffset(r, stream, q, t, x, z, across, rapid);
            // A submerged shoal still divides the bed even when no dry island remains.
            if (!islands && !marked && !bars && (table.islandTop[i] | table.islandTop[j]) == 0) {
                left = edges == null ? -half : openMargin(edges, leftHalf, false);
                right = edges == null ? half : openMargin(edges, rightHalf, true);
            } else {
                left = margin(r, stream, q, at, leftHalf, bedSide, false, edges, half, x, z);
                right = margin(r, stream, q, at, rightHalf, bedSide, true, edges, half, x, z);
            }
        }
        out.waterSegment = q;
        out.waterParameter = t;
        int section = q;
        double fraction = t, row = at;
        int front = 0;
        if (!Double.isFinite(high) && ((front = RiverSill.move(r, stream, at, across, out)) != 0
                || r.rp.riffleFronts && (front = moveFront(r, stream, at, across, bedSide, x, z, out, marking ? null : edges)) != 0)) {
            if (front == RiverSill.NOTCH) front = 0;
            if (RiffleFront.exposed(front)) {
                high = front == StepFront.BOULDER ? 1 : 0;
                projection = RiverTable.CAUSE_ROCK;
            } else water = r.effectiveLevel(out.waterSegment, out.waterParameter);
            if (edges != null && front != 0) {
                // The bent front advances the water only. Its stone query
                // borrowed the banks, so restore the local bed section.
                if (!marking && (front == RiffleFront.WATER || front == RiffleFront.GRAVEL)) edges.read(r, q, t);
            } else {
                edges = null;
                q = out.waterSegment;
                t = out.waterParameter;
                at = row(v, r.arcAt, stream, q, t);
            }
        }
        double deepest = Double.POSITIVE_INFINITY;
        boolean feeds = false;
        if (front == Riffle.BED) {
            deepest = RiverSill.riffle(out).depth();
            feeds = RiverSill.riffle(out).feeds();
            // Only the level is that of the next pool. The place stays its own.
            out.waterSegment = section;
            out.waterParameter = fraction;
        }
        if (marking) {
            if (!Double.isFinite(high)) {
                out.water = water;
                return false;
            }
            // A delta flat compares its own surface with this crest.
            if (!FilterMark.flat(r, x, z, out)) {
                out.waterSegment = -1;
                out.absolute = true;
                out.landform = BlockSample.BANK;
                return true;
            }
        }
        double bedAt = at;
        if (!Double.isFinite(high)) {
            out.water = water;
            out.bed = profile(r, q, t, water, nd * nd, stream, at, bedSide, half, left, right, edges, x, z);
            if (edges != null && edges.bedShift != 0) bedAt += edges.bedShift;
        }
        int nearest = (int) Math.round(bedAt);
        int place = table.reach[nearest] & 255;
        if (Double.isFinite(high) || bedSide <= left || bedSide >= right) place = ColumnClass.PLACE_BAR;
        int grain = table.grain[nearest] & 255;
        int material = beach ? ColumnClass.GRAIN_COARSE_GRAVEL : grain & ((1 << RiverTable.GRAIN_STRENGTH_SHIFT) - 1);
        if (front == StepFront.ROCK) material = ColumnClass.GRAIN_ROCK;
        if (front == StepFront.GRAVEL) material = ColumnClass.GRAIN_COARSE_GRAVEL;
        // A tongue of lower water can reach back into a deep pool. Do
        // not raise a three-block riffle shelf across that pool.
        if (front == RiffleFront.GRAVEL && place != ColumnClass.PLACE_BAR
                && (edges == null || out.bed >= water - 3)) place = ColumnClass.PLACE_RIFFLE;
        if (front == Riffle.RUN) {
            place = ColumnClass.PLACE_RIFFLE;
            if (material == ColumnClass.GRAIN_MUD) material = ColumnClass.GRAIN_GRAVEL_SAND;
        }
        if (beach && feature(table, stream, at, across > 0) == RiverTable.CAUSE_SPIT) place = ColumnClass.PLACE_SPIT;
        if (projection == RiverTable.CAUSE_ROOTS) {
            material = ColumnClass.GRAIN_LEAVE;
            place = ColumnClass.PLACE_ROOT_SPUR;
        } else if (RiffleFront.exposed(front)) {
            // Describe the exposed part. Its material belongs to the world's surface rules.
            place = ColumnClass.PLACE_RIFFLE;
        } else if (projection == RiverTable.CAUSE_ROCK) {
            material = ColumnClass.GRAIN_ROCK;
            place = ColumnClass.PLACE_ROCK;
        } else if (projection == RiverTable.CAUSE_SLUMP) {
            material = ColumnClass.GRAIN_GRAVEL_SAND;
            place = ColumnClass.PLACE_SCAR;
        }
        int strength = grain >> RiverTable.GRAIN_STRENGTH_SHIFT;
        out.columnClass = r.rp.softWaters && front == StepFront.BOULDER ? ColumnClass.boulder(strength)
            : front == Riffle.RUN ? ColumnClass.run(material, strength)
            : ColumnClass.of(material, place, ColumnClass.BAND_NONE, strength);
        if (!Double.isFinite(high)) {
            // A flight breaks on wet rock. Keep one layer over each spur.
            if (front == StepFront.ROCK) out.bed = water - 1;
            if (front == RiffleFront.GRAVEL) out.bed = Math.min(out.bed, water - 2);
            int bedRow = (int) bedAt;
            boolean divide = (table.islandTop[bedRow] | table.islandTop[Math.min(bedRow + 1, last)]) != 0;
            if (place == ColumnClass.PLACE_BAR && out.bed < water - 1 && (divide || table.islandTop[(int) at] != 0
                    || table.islandTop[Math.min((int) at + 1, last)] != 0)) {
                out.columnClass = ColumnClass.of(material, table.reach[nearest] & 255, 0, grain >> RiverTable.GRAIN_STRENGTH_SHIFT);
            }
            // A notch can borrow the water row. The unshifted lake floor
            // still belongs to the original section.
            if (edges == null) {
                if ((table.islandTop[i] | table.islandTop[j]) != 0) {
                    out.bed = LakeEnds.poolBed(r, section, fraction, row, bedSide, out);
                }
            } else if (divide) out.bed = poolBed(r, q, t, at, bedSide, x, z, out, edges);
            out.bed = finishBed(r, stream, section, fraction, row, x, z, across, bedSide, half,
                water, out.bed, edges, rapid, front);
            if (front == Riffle.BED) out.bed = Math.max(out.bed, Math.min(water - deepest, Riffle.shallow(water)));
            if (feeds || FallRules.enabled(r.rp) && BrookPath.liquid(table, stream, i, out.channelWidth, across)) {
                out.columnClass |= ColumnClass.OPEN_WATER;
            }
            return false;
        }
        double sealed = GravelBar.seal(r, x, z, water, out);
        out.seal = sealed;
        if (shoulder) sealed = rapid.top(r, i, j, at - i, water, surface, sealed, across, leftHalf, rightHalf, x, z);
        else if (beach || projection != 0) water = sealed;
        else if (r.rp.variedBars && (table.types.type()[table.types.pieceAt(nearest)] & 127) != RiverTypes.ANASTOMOSING
                && MiddleBars.graded(tops, table.start[stream], nearest)) {
            high = MiddleBars.surface(table, stream, i, j, at - i, across, x, z, tops == table.island2Top, out, v, r.arcAt);
        }
        out.waterSegment = -1;
        out.absolute = true;
        out.height = Math.max(water + high, sealed);
        out.correction = out.height - base;
        out.relative = out.height;
        out.landform = BlockSample.BANK;
        if (out.pointDetail) {
            out.geometrySegment = q;
            out.geometryParameter = t;
        }
        out.distanceToWater = shoulder ? rapid.distance(across) : 0.0;
        out.edgeLevel = water;
        if (r.rp.riverSurface) out.bankSegment = q;
        RiverBand.apply(out);
        if (shoulder && rapid.stone(x, z, across)) {
            int band = ColumnClass.band(out.columnClass);
            out.columnClass = band == ColumnClass.BAND_WET_EDGE
                ? ColumnClass.of(ColumnClass.GRAIN_ROCK, ColumnClass.PLACE_RIFFLE, band, ColumnClass.STRENGTH_MAX)
                : ColumnClass.withBand(ColumnClass.deposit(ColumnClass.BAR_HEAD), band);
        }
        return true;
    }

    // A pin displaces only the bed. At a corner use its final side once;
    // real fronts still move the water on the original signed radius.
    private static int moveFront(FluvialReader r, int stream, double at, double across, double bedSide,
                                 int x, int z, BlockSample out, RiverEdges edges) {
        byte tag = r.fronts(stream)[(int) at];
        if (tag == 0 || tag == RiffleFront.PIN && edges == null) return 0;
        int front = RiffleFront.move(r, stream, at, tag == RiffleFront.PIN ? bedSide : across, x, z, out, edges);
        if (RiffleFront.exposed(front) && BrookPath.reserved(r, out.waterSegment, out.channelWidth, across, x, z)) {
            // The clearance probe borrowed the bank but left the water station in place.
            if (edges != null) edges.read(r, out.waterSegment, out.waterParameter);
            return 0;
        }
        return front;
    }

    /** Discard a channel's marks when an exact column, lake or delta replaced its water. */
    static void finish(BlockSample out) {
        if (out.landform == BlockSample.CHANNEL && out.waterSegment >= 0 && Double.isFinite(out.water)) return;
        if (out.exactColumn != null && out.exactColumn.overridesPlacement() && out.waterSegment < 0) RiverBand.apply(out);
        if (Double.isFinite(out.water) || out.landform == BlockSample.DELTA
            || out.waterSegment >= 0) out.columnClass = 0;
        out.waterSegment = -1;
    }

    /** Stored width at a place. */
    public static double width(ChannelVectors v, int q, double t) {
        double width = v.width[q] + t * (v.width[q + 1] - v.width[q]);
        return width <= 2 ? narrowWidth(v, q, width) : width;
    }

    private static double narrowWidth(ChannelVectors v, int q, double width) {
        if (v.table == null) return width;
        int s = v.streamOf(q);
        return (v.kind == null || v.kind[s] == ChannelVectors.KIND_ACTIVE)
            && v.table.types.type()[v.table.types.pieceAt(v.table.start[s])] != RiverTypes.NONE ? CLEAR_WIDTH : width;
    }

    /** The stored floats are subtracted before widening, so interpolation at one can exceed the last vertex. */
    static double widest(ChannelVectors v, int q) {
        return widest(v.width, q, v.tableIndex);
    }

    static double widest(float[] widths, int q, boolean table) {
        if (!table) return Math.max(widths[q], widths[q + 1]);
        return Math.max(CLEAR_WIDTH, Math.max(widths[q], (double) widths[q] + (widths[q + 1] - widths[q])));
    }

    /**
     * From the line of a river of this width to the edge of its water.
     *
     * @param minHalfWidth {@link ReadParameters#minHalfWidth}
     */
    public static double halfWidth(double width, double minHalfWidth) {
        return Math.max(0.5 * width, minHalfWidth);
    }

    /** Over how many blocks from the water of a river of this width the ground counts as its bank. */
    static double bankZone(ReadParameters rp, double width) {
        return Math.max(rp.bankBlendWidths * width, rp.minBankBlocks);
    }

    static boolean oldChannel(FluvialReader r, int q) {
        return r.kindAt != null && ChannelVectors.oldChannel(r.v.tableIndex, r.kindAt[q]);
    }

    static double sideReach(FluvialReader r, int q, double width) {
        return oldChannel(r, q) ? ChannelVectors.OLD_SHORE : sideReach(r.rp, width);
    }

    static double sideReach(ReadParameters rp, double width) {
        return rp.sideReach + bankZone(rp, width);
    }

    /** Stored depth at a place. */
    static double depth(ChannelVectors v, int q, double t) {
        return v.depth[q] + t * (v.depth[q + 1] - v.depth[q]);
    }

    /**
     * Height of the bed.
     *
     * @param level   of the water there
     * @param square2 square of the distance from the line in half widths, below 1
     */
    static double bed(FluvialReader r, int q, double t, double level, double square2) {
        double depth = depth(r.v, q, t);
        double edge = Math.min(r.rp.edgeDepth, depth);
        return level - (edge + (depth - edge) * (1.0 - square2 * square2));
    }

    // Only the depth and the trough position bridge a submerged shoal.
    // Replacing the whole bed with a section on the original banks
    // ends the moved wall abruptly, sometimes in the middle of the pool.
    private static double poolBed(FluvialReader r, int q, double t, double at, double across, int x, int z,
                                  BlockSample out, RiverEdges edges) {
        int place = ColumnClass.place(out.columnClass);
        double floor = poolFloor(r, q, t, at, across, x, z, out, edges, out.stream, out.channelWidth, out.water, place);
        if (Double.isNaN(floor)) return out.bed;
        if (place == ColumnClass.PLACE_BAR) {
            byte reach = r.v.table.reach[(int) Math.round(at + edges.bedShift)];
            out.columnClass = ColumnClass.of(ColumnClass.grain(out.columnClass), reach,
                ColumnClass.BAND_NONE, ColumnClass.strength(out.columnClass));
        }
        return floor;
    }

    // A borrowed section may cross the same submerged divide as the
    // winning channel. Keep the caller's stream, marks and level intact.
    private static double poolFloor(FluvialReader r, int q, double t, double at, double across, int x, int z,
                                    BlockSample out, RiverEdges edges, int s, double width, double level, int place) {
        if (!r.rp.lakeEnds || place != ColumnClass.PLACE_POOL && place != ColumnClass.PLACE_BAR
            && place != ColumnClass.PLACE_BED) return Double.NaN;
        RiverTable table = r.v.table;
        double bedAt = at + edges.bedShift;
        int i = (int) bedAt, j = Math.min(i + 1, table.start[s + 1] - 1);
        long rows = PoolLips.fullRows(r, s, i, j, out);
        if (rows == 0) return Double.NaN;
        int a = (int) (rows >>> 32), b = (int) rows;
        double f = (bedAt - a) / (b - a), half = halfWidth(width, r.rp.minHalfWidth);
        double left = margin(r, s, q, at, -edges.left(), -half, false, edges, half, x, z);
        double right = margin(r, s, q, at, edges.right(), half, true, edges, half, x, z);
        if (across <= left || across >= right) return Double.NaN;
        double extra = RiverTable.FINE_BLOCKS * (table.deepBy[a] + f * (table.deepBy[b] - table.deepBy[a]));
        double deep = edges.trough(depth(r.v, q, t) + extra);
        double offset = (table.deepAt[a] + f * (table.deepAt[b] - table.deepAt[a])) * RiverTable.DEEP_AT_SHARE;
        int k = (int) at;
        edges.bed(table, s, k, Math.min(k + 1, table.start[s + 1] - 1), at - k);
        return level - arm(left, right, across, deep, offset, half, ownLine(r, i, j), r.rp.edgeDepth,
            edge(table, s, at, half, -half, false), edge(table, s, at, half, half, true), edges, x, z, 0, deep);
    }

    // Nothing stands on either bank or between them.
    private static boolean plain(RiverTable table, int i, int j) {
        return (table.causes[i] | table.causes[j] | table.barLeft[i] | table.barLeft[j] | table.barRight[i] | table.barRight[j]
                | table.islandHalf[i] | table.islandHalf[j] | table.islandTop[i] | table.islandTop[j]) == 0
            && (table.island2Half == null || (table.island2Half[i] | table.island2Half[j]) == 0);
    }

    private static double openMargin(RiverEdges edges, double half, boolean right) {
        return right ? Math.min(half, edges.bank(1)) : Math.max(-half, -edges.bank(-1));
    }

    private static double margin(FluvialReader r, int stream, int q, double at, double half, double across,
                                 boolean right, RiverEdges edges, double nominal, int x, int z) {
        RiverTable table = r.v.table;
        if (edges == null) return edge(table, stream, at, half, across, right);
        int i = (int) at, j = Math.min(i + 1, table.start[stream + 1] - 1);
        double bank = edges.bank(right ? 1 : -1);
        int causes = (table.causes[i] | table.causes[j]) >> (right ? RiverTable.CAUSE_RIGHT_SHIFT : 0) & 15;
        double move = lobe(causes) ? BankLobe.at(r, stream, q, at, nominal, right, x, z) : 0;
        double toe = unsigned(right ? table.barRight : table.barLeft, i, j, at - i) * RiverTable.FINE_BLOCKS;
        toe = move > 0 && toe == 0 ? -move : Math.max(toe, -move);
        double edge = right ? bank - toe : toe - bank;
        double limit = clipped(table, stream, at, across, right, 0, i, j, at - i, edge);
        if (bank == half) return limit;
        return right ? Math.min(half, limit) : Math.max(-half, limit);
    }

    /** Contacts at the lake and in the rock use the same section as the winning river column. */
    static double bed(FluvialReader r, int q, double t, double level, double square2, int x, int z, BlockSample scratch) {
        RiverEdges edges = RiverEdges.active(r, q) ? RiverEdges.at(r, q, t, scratch) : null;
        return bed(r, q, t, level, square2, x, z, scratch, edges, false);
    }

    static double bed(FluvialReader r, int q, double t, double level, double square2, int x, int z,
                      BlockSample scratch, RiverEdges edges, boolean receiving) {
        var table = r.v.table;
        if (table == null) return bed(r, q, t, level, square2);
        int stream = r.streamOf(q);
        double at = row(r.v, r.arcAt, stream, q, t);
        double width = width(r.v, q, t);
        double half = halfWidth(width, r.rp.minHalfWidth);
        double radius = offset(r, q, t, x, z);
        double left = edges == null ? -half : edges.left(), right = edges == null ? half : edges.right();
        boolean rockHead = table.reach[table.start[stream]] == ColumnClass.PLACE_ROCK;
        OutletRapid rapid = edges == null || !rockHead ? null : OutletRapid.section(r, stream, q, t, left, right);
        double across = bedOffset(r, stream, q, t, x, z, radius, rapid);
        if (edges != null && r.rp.riffleFronts && r.fronts(stream)[(int) at] == RiffleFront.PIN) {
            edges.bedShift = edges.pool(r, (int) at).turn(r, stream, at, across, x, z);
        }
        int last = table.start[stream + 1] - 1;
        int i = (int) at, j = Math.min(i + 1, last);
        double low, high;
        if (plain(table, i, j)) {
            low = edges == null ? -half : openMargin(edges, -left, false);
            high = edges == null ? half : openMargin(edges, right, true);
        } else {
            low = margin(r, stream, q, at, -left, across, false, edges, half, x, z);
            high = margin(r, stream, q, at, right, across, true, edges, half, x, z);
        }
        double floor = profile(r, q, t, level, square2, stream, at, across, half, low, high, edges, x, z);
        if (receiving && r.rp.lakeEnds) {
            double bedAt = at + edges.bedShift;
            int row = (int) bedAt;
            if ((table.islandTop[row] | table.islandTop[Math.min(row + 1, last)]) != 0) {
                int reach = table.reach[(int) Math.round(bedAt)];
                double pool = poolFloor(r, q, t, at, across, x, z, scratch, edges, stream, width, level, reach);
                if (!Double.isNaN(pool)) floor = pool;
            }
        }
        return finishBed(r, stream, q, t, at, x, z, radius, across, half, level, floor, edges, rapid, 0);
    }

    // A lake throat has its own section on the original signed radius. A
    // displaced pool borrows a row, never the projection of a moved lip.
    private static double finishBed(FluvialReader r, int stream, int q, double t, double at, int x, int z,
                                    double radius, double across, double half, double level, double floor,
                                    RiverEdges edges, OutletRapid rapid, int front) {
        if (rapid != null) floor = rapid.bed(x, z, radius, floor);
        else if (front == 0 && folded(r, q)) {
            double bedAt = edges == null ? at : at + edges.bedShift;
            int place = r.v.table.reach[(int) Math.round(bedAt)];
            if (place == ColumnClass.PLACE_POOL || place == ColumnClass.PLACE_BED) {
                floor = foldedBed(r, stream, q, t, at, x, z, radius, half, level, floor, edges);
            }
        }
        if (rapid == null && Math.abs(across) < Math.abs(radius)) floor = capBed(floor, level, half, radius, across);
        return floor;
    }

    static double mouth(FluvialReader r, int stream, int x, int z, double across, BlockSample scratch) {
        int q = r.v.start[stream + 1] - 2;
        double half = halfWidth(width(r.v, q, 1), r.rp.minHalfWidth);
        RiverEdges edges = RiverEdges.at(r, q, 1, scratch);
        double at = row(r.v, r.arcAt, stream, q, 1);
        double nd = edges.ratio(across);
        if (nd >= 1) return 1;
        return -profile(r, q, 1, 0, nd * nd, stream, at, across, half,
            margin(r, stream, q, at, -edges.left(), across, false, edges, half, x, z),
            margin(r, stream, q, at, edges.right(), across, true, edges, half, x, z), edges, x, z);
    }

    static double axisDepth(FluvialReader r, int stream, int q, double t) {
        double at = row(r.v, r.arcAt, stream, q, t);
        double half = halfWidth(width(r.v, q, t), r.rp.minHalfWidth);
        return -profile(r, q, t, 0, 0, stream, at, 0, half,
            edge(r.v.table, stream, at, half, 0, false), edge(r.v.table, stream, at, half, 0, true), null, 0, 0);
    }

    /** The row's common depth must fit either arm. A forming shoal takes over from the single channel gradually. */
    static double armDepth(RiverTable table, int row, double width) {
        double left = (table.barLeft[row] & 255) * RiverTable.FINE_BLOCKS - width * 0.5;
        double right = width * 0.5 - (table.barRight[row] & 255) * RiverTable.FINE_BLOCKS;
        double span = right - left;
        double radius = RiverIslands.halfSteps(table, row) * RiverTable.ISLAND_HALF_BLOCKS;
        if (radius > 0) {
            double centre = table.islandAt[row] * RiverTable.ISLAND_AT_BLOCKS;
            double narrow = Math.min(centre - radius - left, right - centre - radius);
            if (table.island2Half != null && table.island2Half[row] != 0) {
                double next = table.island2At[row] * RiverTable.ISLAND_AT_BLOCKS;
                double rim = (table.island2Half[row] & 255) * RiverTable.ISLAND_HALF_BLOCKS;
                narrow = Math.min(narrow, Math.min(right - next - rim, next - rim - centre - radius));
            }
            span += split(radius) * (narrow - span);
        }
        return Math.max(1, 1 + span * 0.5);
    }

    private static double split(double radius) {
        return Planform.smooth(radius * 0.5);
    }

    private static double profile(FluvialReader r, int q, double t, double level, double square2,
                                  int stream, double at, double across, double half, double left, double right,
                                  RiverEdges edges, int x, int z) {
        double turn = edges == null ? 0 : edges.bedShift;
        var table = r.v.table;
        if (edges != null && edges.fade <= 0 && edges.bedFade <= 0) edges = null;
        if (edges != null && edges.warp(r, q, t, x, z)) {
            q = edges.warpedSegment;
            t = edges.warpedT;
            across = edges.warpedOffset;
            double incoming = at;
            at = row(r.v, r.arcAt, stream, q, t);
            // PoolLips.bed starts from the winning water row after this
            // method returns. Carry the same displaced bed row through it.
            edges.bedShift = at - incoming;
            turn = 0;
            half = halfWidth(width(r.v, q, t), r.rp.minHalfWidth);
            left = margin(r, stream, q, at, -edges.left(), across, false, edges, half, x, z);
            right = margin(r, stream, q, at, edges.right(), across, true, edges, half, x, z);
        }
        double shoreAt = at;
        // Move only the bed, unless the whole taper moved above.
        at += turn;
        int i = (int) at, j = Math.min(i + 1, table.start[stream + 1] - 1);
        double f = at - i;
        if (edges != null) edges.bed(table, stream, i, j, f);
        double base = depth(r.v, q, t);
        boolean shoal = (table.islandTop[i] | table.islandTop[j]) != 0;
        int a = table.deepAt[i], b = table.deepAt[j], c = table.deepBy[i], d = table.deepBy[j];
        double grade = edges == null || edges.fade <= 0 || half <= 4 ? 0 : PoolLips.grade(r, stream, i, j, f, edges)
            * Planform.smooth(half - 4) * edges.fade;
        // Bar width and offset both reach zero at a mouth's round end. Keep its section
        // through the cap, even where the projection rests on the very last station.
        if (grade == 0 && (a | b | c | d) == 0 && !shoal && !hasBars(table, i, j)
            && (table.types.type()[table.types.pieceAt(i)] & 127) != RiverTypes.MOUTH) {
            if (edges == null) return bed(r, q, t, level, square2);
            double deep = edges.trough(base);
            return level - edges.depth(across - edges.centre(), edges.halfWidth(), deep, Math.min(r.rp.edgeDepth, deep), false);
        }
        double oldLeft = left, oldRight = right;
        if (edges != null) {
            boolean open = plain(table, i, j);
            oldLeft = open ? -half : edge(table, stream, at, half, across, false);
            oldRight = open ? half : edge(table, stream, at, half, across, true);
        }
        boolean fromRiffle = half < 4 && (a | c) != 0 && table.reach[i] == ColumnClass.PLACE_RIFFLE;
        boolean toRiffle = half < 4 && (b | d) != 0 && table.reach[j] == ColumnClass.PLACE_RIFFLE;
        double run = RiverTable.ROW_BLOCKS;
        if (j != i && j == table.start[stream + 1] - 1) {
            run = r.arcAt[r.v.start[stream + 1] - 1] - r.arcAt[r.v.start[stream]] - (i - table.start[stream]) * run;
        }
        double deepest = trough(base, c, d, f, run, fromRiffle, toRiffle);
        if (edges != null) deepest = edges.trough(deepest);
        // Keep the curved shoulder through a shallow level riffle. A
        // deeper scour already has the long ramp under its shallow plane.
        if (edges != null && edges.fade > 0 && half > 4 && deepest < 4) {
            grade = Math.max(grade, PoolLips.shelf(r, stream, i, j, f) * Planform.smooth(half - 4) * edges.fade
                * Planform.smooth((4 - deepest) / 1.5));
        }
        double offset = (a + f * (b - a)) * RiverTable.DEEP_AT_SHARE;
        double depth = arm(left, right, across, deepest, offset, half, ownLine(r, i, j), r.rp.edgeDepth, oldLeft, oldRight, edges, x, z,
            grade, deepest);
        if (shoal || (table.islandHalf[i] | table.islandHalf[j]) != 0) {
            int start = RiverIslands.halfSteps(table, i), end = RiverIslands.halfSteps(table, j);
            double share = split((start + f * (end - start)) * RiverTable.ISLAND_HALF_BLOCKS);
            if (share < 1) {
                int m = (int) shoreAt, n = Math.min(m + 1, table.start[stream + 1] - 1);
                double u = shoreAt - m;
                oldLeft = bankEdge(table, m, n, u, half, false, motion(table, m, n, u, 0, half));
                oldRight = bankEdge(table, m, n, u, half, true, motion(table, m, n, u, RiverTable.CAUSE_RIGHT_SHIFT, half));
                double whole = arm(edges == null ? oldLeft : bankEdge(table, m, n, u, -edges.left(), false,
                        BankLobe.at(r, stream, q, shoreAt, half, false, x, z)),
                    edges == null ? oldRight : bankEdge(table, m, n, u, edges.right(), true,
                        BankLobe.at(r, stream, q, shoreAt, half, true, x, z)),
                    across, deepest, offset, half, false, r.rp.edgeDepth, oldLeft, oldRight, edges, x, z, 0, deepest);
                depth = whole + share * (depth - whole);
            }
        }
        return level - depth;
    }

    private static double arm(double left, double right, double across, double deep, double offset, double half, boolean own,
                              double shoreDepth, double oldLeft, double oldRight, RiverEdges edges, int x, int z,
                              double grade, double stationDepth) {
        if (across <= left || across >= right) return 1;
        double radius = (right - left) * 0.5;
        if (radius <= 1) return 1;
        double deepest = armLimit(deep, radius, half);
        double original = (oldRight - oldLeft) * 0.5;
        if (edges != null) {
            if (original <= 1) return 1;
            double cap = armLimit(deep, original, half);
            deepest = Math.min(deepest, cap);
            double shore = Math.max(1, Math.min(shoreDepth, deepest));
            if (deepest <= shore) return shore;
            double oldLine = storedLine(oldLeft, oldRight, original, cap, offset, half, own);
            double line = movedLine(left, right, oldLeft, oldRight, oldLine, radius, deepest, edges);
            double span = across < line ? line - left : right - line;
            double bed = edges.depth(across - line, span, deepest, shore, true);
            if (bed <= shore) return bed;
            double side = Math.abs(across - line);
            double oldSpan = across < line ? oldLine - oldLeft : oldRight - oldLine;
            bed = RiverBedRelief.foot(bed, shore, deepest, span - side, span, oldSpan, half);
            if (grade <= 0) return bed;
            return RiverBedRelief.shoulder(x, z, side, span, bed, shore, stationDepth, grade);
        }
        double line = storedLine(left, right, radius, deepest, offset, half, own);
        double distance = Math.abs(across - line);
        if (distance <= 1) return deepest;
        double span = across < line ? line - left : right - line;
        double edgeDepth = Math.max(1, Math.min(shoreDepth, deepest));
        return deepest - (deepest - edgeDepth) * Planform.smooth((distance - 1) / (span - 1));
    }

    /**
     * Where the deepest water of one arm beside a bar or island runs. The row stores one deep line for the whole river. Every arm takes
     * the same share of its own half width and keeps it clear of its edges.
     *
     * @param left   edge of the arm in blocks from the middle of the river, like {@code right} and the result
     * @param deep   greatest depth of the row in blocks
     * @param offset the stored deep line as a share of {@code half}, the half width of the river in blocks
     */
    static double armLine(double left, double right, double deep, double offset, double half) {
        double radius = (right - left) * 0.5;
        return radius <= 1 ? (left + right) * 0.5 : storedLine(left, right, radius, armLimit(deep, radius, half), offset, half, true);
    }

    /**
     * Whether an arm between two rows has a deep line of its own. Through producer 33 the arm that holds the middle of the river took the
     * line of the undivided one, and it jumped aside where the edge of a bar crosses the middle. The second row of bars of a braided river
     * has no share here, because its tips do not ease into the undivided bed.
     */
    private static boolean ownLine(FluvialReader r, int i, int j) {
        var table = r.v.table;
        return r.rp.softWaters && (table.islandHalf[i] | table.islandHalf[j] | table.islandTop[i] | table.islandTop[j]) != 0;
    }

    private static double storedLine(double left, double right, double radius, double depth, double offset, double half, boolean own) {
        double middle = (left + right) * 0.5;
        double desired = !own && left < 0 && right > 0 ? offset * half : middle + offset * radius;
        return deepLine(left, right, radius, depth, desired);
    }

    // The stored line belongs to this arm, even when a bank crosses the original centre.
    private static double movedLine(double left, double right, double oldLeft, double oldRight,
                                    double line, double radius, double depth, RiverEdges edges) {
        double fraction = edges.deepFraction((line - oldLeft) / (oldRight - oldLeft));
        return deepLine(left, right, radius, depth, left + fraction * (right - left));
    }

    private static double armLimit(double deepest, double radius, double half) {
        deepest = Math.min(deepest, radius + 1);
        // A sub-block rounding residual must not deepen a one-block riffle. A closing slot between shoals stays shallow.
        if (deepest <= 1 + 0.5 * RiverTable.FINE_BLOCKS) deepest = 1;
        if (half >= 4 && radius < 2) deepest = 1 + (deepest - 1) * Planform.smooth(radius - 1);
        return deepest;
    }

    private static double deepLine(double left, double right, double radius, double deepest, double desired) {
        // Keep a block of floor on either side of the moving line before the shoulders rise.
        double margin = Math.max(Math.max(1.5, radius * 0.25), Math.min(0.65 * radius, 0.75 * (deepest - 1)));
        return radius <= margin ? (left + right) * 0.5 : Math.clamp(desired, left + margin, right - margin);
    }

    // Hold each cross-section for a block on either side of its station, including the back of the strip.
    static double sectionShare(double f) {
        return Math.clamp((f * RiverTable.ROW_BLOCKS - 1) / (RiverTable.ROW_BLOCKS - 2), 0, 1);
    }

    private static double trough(double base, int from, int to, double f, double run, boolean fromRiffle, boolean toRiffle) {
        double a = fromRiffle ? 1 : base + from * RiverTable.FINE_BLOCKS;
        if (from == to && !fromRiffle && !toRiffle) return a;
        double b = toRiffle ? 1 : base + to * RiverTable.FINE_BLOCKS;
        // Retain flat extrema where there is room, and give a full two-block change the whole interval.
        double room = run > 0 ? Math.max(0, 1 - 2 * Math.abs(b - a) / run) : 0;
        double hold = Math.min(room * 0.5, 0.25);
        double start = fromRiffle ? Math.min(room, 0.5) : toRiffle ? 0 : hold;
        double end = toRiffle ? 1 - Math.min(room, 0.5) : fromRiffle ? 1 : 1 - hold;
        if (f <= start) return a;
        if (f >= end) return b;
        return a + (b - a) * (f - start) / (end - start);
    }

    /** Bank top in blocks. Resolve the ground at this column before interpolating or choosing the lower bank at an end. */
    static double bankTop(FluvialReader r, int q, double t, int x, int z, double level, double surface) {
        if (r.v.table == null) return level + r.rp.freeboard;
        double ground = Math.max(level, surface);
        return bank(r, q, t, x, z, level, ground, ground, r.v.table.leftTop(), r.v.table.rightTop());
    }

    /** A gap in the ordinary rim has two level sides. Rock walls keep the ground sentinel. */
    static boolean rimGap(FluvialReader r, int q, double t) {
        if (ChannelBanks.gorge(r.v, q) || r.kindAt != null && r.kindAt[q] != ChannelVectors.KIND_ACTIVE) return false;
        var table = r.v.table;
        int s = r.streamOf(q);
        double at = row(r.v, r.arcAt, s, q, t);
        int i = (int) at, j = Math.min(i + 1, table.start[s + 1] - 1);
        int rim = RiverTable.rimHeight(r.rp.shortRims, 0);
        if ((RiverTable.bank(table.bankLeft, i, rim) | RiverTable.bank(table.bankLeft, j, rim)
            | RiverTable.bank(table.bankRight, i, rim) | RiverTable.bank(table.bankRight, j, rim)) != 0) return false;
        int kind = table.types.type()[table.types.pieceAt((int) Math.round(at))] & 255;
        return switch (kind) {
            case RiverTypes.POOL_RIFFLE, RiverTypes.MEANDERING, RiverTypes.BRAIDED, RiverTypes.DESERT_GUEST,
                RiverTypes.SNOW, RiverTypes.KARST -> true;
            default -> false;
        };
    }

    /** Mandatory rise above water. An untouched bank needs only the water seal, even on high ground. */
    static double sealRise(FluvialReader r, int q, double t, int x, int z, double aboveWater) {
        if (r.v.table == null) return r.rp.freeboard;
        return bank(r, q, t, x, z, 0, 0, Math.max(0, aboveWater), r.v.table.bankLeft, r.v.table.bankRight);
    }

    private static double bank(FluvialReader r, int q, double t, int x, int z, double level, double ground, double limit,
                               byte[] leftBank, byte[] rightBank) {
        ChannelVectors v = r.v;
        RiverTable table = v.table;
        int s = r.streamOf(q);
        double at = row(v, r.arcAt, s, q, t);
        int row = (int) at, next = Math.min(row + 1, table.start[s + 1] - 1);
        double share = at - row;
        int axis = tangent(r, q);
        double ex = (double) v.x[axis + 1] - v.x[axis], ez = (double) v.z[axis + 1] - v.z[axis];
        double right = ex * ((double) z - v.z[q]) - ez * ((double) x - v.x[q]);
        int rim = RiverTable.rimHeight(r.rp.shortRims, limit - level);
        if (right > 0.0) return between(rightBank, row, next, share, level, ground, limit, rim);
        double left = between(leftBank, row, next, share, level, ground, limit, rim);
        return right < 0.0 ? left : Math.min(left, between(rightBank, row, next, share, level, ground, limit, rim));
    }

    /** No bank of the segment is lower over the water than this. */
    static double lowestBank(FluvialReader r, int q) {
        byte[] extremes = r.derived().bankExtremes();
        if (extremes == null) return r.rp.freeboard;
        int low = extremes[2 * q] & 255;
        return low == RiverTable.BANK_AS_GROUND ? 0 : low * RiverTable.FINE_BLOCKS;
    }

    /** Upper bound in blocks. A window passes positive infinity until it knows the column's surface. */
    static double highestTop(FluvialReader r, int q, double surface) {
        byte[] extremes = r.derived().bankExtremes();
        if (extremes == null) return r.v.water[q] + r.rp.freeboard;
        double fixed = r.v.water[q] + (extremes[2 * q + 1] & 255) * RiverTable.FINE_BLOCKS;
        return (extremes[2 * q] & 255) == RiverTable.BANK_AS_GROUND ? Math.max(fixed, surface) : fixed;
    }

    /**
     * The low slot marks any row left to the ground, whose minimum rise is zero. The high slot always holds the greatest fixed
     * rise, so the window can bound both kinds with two bytes per vertex.
     *
     * @param arcAt length of the line from the first vertex of the river to each vertex, blocks
     */
    static byte[] bankExtremes(ChannelVectors v, double[] arcAt, boolean shortRims) {
        RiverTable table = v.table;
        if (table == null) return null;
        byte[] extremes = new byte[2 * v.x.length];
        int highRim = RiverTable.rimHeight(shortRims, RiverTable.CREST_RISE);
        for (int s = 0; s < v.streamCount; s++) {
            int first = table.start[s], last = table.start[s + 1] - 1;
            for (int q = v.start[s]; q + 1 < v.start[s + 1]; q++) {
                // A row more than the segment lies between at either end: no rounding of a length leaves one out.
                int from = Math.max(first, (int) row(v, arcAt, s, q, 0.0) - 1), to = Math.min(last, (int) row(v, arcAt, s, q, 1.0) + 2);
                int lowest = RiverTable.BANK_AS_GROUND, highest = 0;
                boolean ground = false;
                for (int row = from; row <= to; row++) {
                    int left = RiverTable.bank(table.leftTop(), row, highRim), right = RiverTable.bank(table.rightTop(), row, highRim);
                    // A gap may contribute zero at the toe or one block higher up.
                    if (shortRims && ((table.bankLeft[row] & 255) == RiverTable.SHORT_BANK
                            || (table.bankRight[row] & 255) == RiverTable.SHORT_BANK)) lowest = 0;
                    else lowest = Math.min(lowest, Math.min(left, right));
                    if (left == RiverTable.BANK_AS_GROUND) ground = true;
                    else highest = Math.max(highest, left);
                    if (right == RiverTable.BANK_AS_GROUND) ground = true;
                    else highest = Math.max(highest, right);
                }
                extremes[2 * q] = (byte) (ground ? RiverTable.BANK_AS_GROUND : lowest);
                extremes[2 * q + 1] = (byte) highest;
            }
        }
        return extremes;
    }

    /** The place in rows of the table: its whole part is the row before it, the rest the share of the way to the next one. */
    static double row(ChannelVectors v, double[] arcAt, int s, int q, double t) {
        int first = v.table.start[s], last = v.table.start[s + 1] - 1;
        double start = arcAt[v.start[s]];
        double at = (t == 1.0 ? arcAt[q + 1] : arcAt[q] + t * (arcAt[q + 1] - arcAt[q])) - start;
        // Only the short last interval needs the distant endpoint of the stream.
        if (at <= 0) return first;
        double end = (last - first - 1) * (double) RiverTable.ROW_BLOCKS;
        if (at <= end) return first + at / RiverTable.ROW_BLOCKS;
        return lastRow(last, at, end, arcAt[v.start[s + 1] - 1] - start);
    }

    /** Only the last interval may be short. Its outer endpoint is the cap written at the true end of the line. */
    static double row(int first, int last, double at, double length) {
        if (at <= 0) return first;
        double end = (last - first - 1) * (double) RiverTable.ROW_BLOCKS;
        if (at <= end) return first + at / RiverTable.ROW_BLOCKS;
        return lastRow(last, at, end, length);
    }

    private static double lastRow(int last, double at, double end, double length) {
        return at >= length ? last : last - 1 + (at - end) / (length - end);
    }

    static double between(byte[] banks, int row, int next, double share, double level, double ground, double limit, int rim) {
        int a = RiverTable.bank(banks, row, rim), b = RiverTable.bank(banks, next, rim);
        if (a != RiverTable.BANK_AS_GROUND && (share == 0 || b != RiverTable.BANK_AS_GROUND)) {
            double from = a * RiverTable.FINE_BLOCKS;
            return level + (from + share * (b * RiverTable.FINE_BLOCKS - from));
        }
        if (a == b || share == 0) return ground;
        double from = a == RiverTable.BANK_AS_GROUND ? ground : level + a * RiverTable.FINE_BLOCKS;
        double to = b == RiverTable.BANK_AS_GROUND ? ground : level + b * RiverTable.FINE_BLOCKS;
        return Math.min(limit, from + share * (to - from));
    }
}
