package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;

/** Shared corners of adjacent channel windows. A change of nearest chord is not an edge of the wall. */
final class SideField {
    private static final int STEP = ChannelWindow.SQUARE;
    private final int stride;
    private final Corner[] corners;

    SideField(int rowSize) {
        stride = Math.max(4, rowSize);
        corners = new Corner[rowSize == 0 ? 16 : 2 * stride];
    }
    double allow, steep, rapid, hard, level, width, face, apron, along, outlet;
    private double weight, support;

    private static final class Corner {
        Object reader;
        int x, z;
        boolean outside;
        double allow, steep, rapid, hard, level, width, face, apron, along, outlet;
    }

    void sample(FluvialReader r, int x, int z, int hint) {
        int left = x & -STEP, top = z & -STEP;
        double u = (x - left) / (double) STEP, v = (z - top) / (double) STEP;
        int a = Math.floorMod(left / STEP, stride), b = a + 1 == stride ? 0 : a + 1;
        int first = (top / STEP & (corners.length == 2 * stride ? 1 : 3)) * stride;
        int next = first + stride == corners.length ? 0 : first + stride;
        support = weight = allow = steep = rapid = hard = level = width = face = apron = along = outlet = 0;
        add(r, left, top, (1 - u) * (1 - v), first + a, hint);
        if (u != 0) add(r, left + STEP, top, u * (1 - v), first + b, hint);
        if (v != 0) {
            add(r, left, top + STEP, (1 - u) * v, next + a, hint);
            if (u != 0) add(r, left + STEP, top + STEP, u * v, next + b, hint);
        }
        // Missing corners are beyond the reach. The shoulder already tapers to it.
        // Count excluded river kinds in the fade, but never spend that distance twice.
        if (support > 0 && support < 1) allow /= support;
        if (weight > 0 && weight != 1) {
            level /= weight;
            width /= weight;
            face /= weight;
            apron /= weight;
            along /= weight;
            hard /= weight;
            rapid /= weight;
            steep /= weight;
            outlet /= weight;
        }
    }

    private void add(FluvialReader r, int x, int z, double w, int index, int hint) {
        Corner c = corners[index];
        if (c == null) corners[index] = c = new Corner();
        if (c.reader != r.identity || x != c.x || z != c.z) {
            c.reader = null;
            c.x = x;
            c.z = z;
            pick(c, r, x, z, hint);
            c.reader = r.identity;
        }
        if (c.outside) return;
        support += w;
        if (c.allow == 0) return;
        allow += w * c.allow;
        weight += w;
        steep += w * c.steep;
        rapid += w * c.rapid;
        hard += w * c.hard;
        level += w * c.level;
        width += w * c.width;
        face += w * c.face;
        apron += w * c.apron;
        along += w * c.along;
        outlet += w * c.outlet;
    }

    static boolean water(FluvialReader r, int q) {
        return r.kindAt == null || r.kindAt[q] == ChannelVectors.KIND_ACTIVE
            || r.kindAt[q] == ChannelVectors.KIND_OXBOW && RiverSection.widest(r.v, q) < 8;
    }

    RiverEdges section;

    private void pick(Corner c, FluvialReader r, int x, int z, int hint) {
        ChannelVectors v = r.v;
        int cell = ColumnComposer.channelCell(v, x, z);
        c.allow = 0;
        c.outside = true;
        if (cell < 0) return;
        int q = -1;
        double edge = Double.POSITIVE_INFINITY, t = 0;
        // Try the column's chord first if it is also in the corner's
        // index. Break ties in index order even after that head start.
        int from = v.cellStart[cell], stop = v.cellStart[cell + 1], best = stop;
        int guess = from;
        if (hint >= 0) {
            while (guess < stop && v.cellSegment[guess] != hint) guess++;
            if (guess == stop) guess = from;
        }
        for (int i = from; i < stop; i++) {
            int slot = i == from ? guess : i == guess ? from : i;
            int k = v.cellSegment[slot];
            if (!water(r, k) || r.repeated(k)) continue;
            double dx = (double) v.x[k + 1] - v.x[k], dz = (double) v.z[k + 1] - v.z[k];
            double a = x - (double) v.x[k], b = z - (double) v.z[k];
            double f = ColumnComposer.projectionT(a, b, dx, dz, dx * dx + dz * dz);
            a -= f * dx;
            b -= f * dz;
            double width = RiverSection.width(v, k, f);
            double distance = Math.sqrt(a * a + b * b);
            double d = distance - RiverSection.halfWidth(width, r.rp.minHalfWidth);
            if (RiverEdges.active(r, k) && !RiverEdges.stays(r, k, f, width, d)) {
                // A taper moves the projection itself.
                if (d > edge + RiverEdges.extent(r, k, width) + 1e-6
                        && (v.tapers == null || v.tapers[r.streamAt[k]] == 0)) continue;
                if (section == null) section = new RiverEdges();
                d = section.pointDistance(r, k, f, Math.copySign(distance, dx * b - dz * a), x, z);
            }
            if (d > edge || d == edge && slot >= best || d >= RiverSection.sideReach(r, k, width)) continue;
            best = slot;
            edge = d;
            q = k;
            t = f;
            c.width = width;
        }
        if (q < 0) return;
        c.outside = false;
        if (ChannelBanks.gorge(v, q)) return;
        profile(c, r, x, z, q, t, edge);
    }

    private static void profile(Corner c, FluvialReader r, int x, int z, int q, double t, double edge) {
        ChannelVectors v = r.v;
        int s = r.streamAt[q], first = v.start[s], last = v.start[s + 1] - 1;
        double at = r.arcAt[q] + t * (r.arcAt[q + 1] - r.arcAt[q]);
        double span = Math.max(48, 4 * c.width);
        double end = Math.min(r.arcAt[last], Math.max(span, at + 0.5 * span));
        double start = Math.max(0, end - span);
        double grade = end > start ? (water(r, first, last, start) - water(r, first, last, end)) / (end - start) : 0;
        c.steep = Planform.smooth((grade - 0.015) / 0.02);
        c.level = r.referenceLevel(q, t, Math.max(3, 0.5 * edge));
        c.along = at;
        boolean right = RiverSection.right(r, q, x, z);
        int seed = Math.round(v.x[first]) * 73856093 ^ Math.round(v.z[first]) * 19349663;
        double turn = r.bendAt == null ? 0 : (right ? -1 : 1) * r.rp.bendAsymmetry
            * (r.bendAt[q] + t * (r.bendAt[q + 1] - r.bendAt[q]));
        c.face = ValleySides.exposure(turn, at, seed, right);
        c.apron = ValleySides.apron(c.width, c.face, at, right ? seed : ~seed);
        if (FallRules.enabled(r.rp) && grade > 0.02) {
            c.apron = FallLip.bench(right, seed, at, c.apron, grade * (end - start), c.width);
        }
        c.hard = c.rapid = c.outlet = 0;
        if (v.table == null) {
            c.allow = 1;
            return;
        }
        // Integrate the length of each kind inside a 48-block moving interval, extending the ends.
        RiverTable table = v.table;
        int base = table.start[s], stop = table.start[s + 1];
        if (table.reach[base] == ColumnClass.PLACE_ROCK) {
            c.outlet = Planform.smooth(2 - at / Math.max(32, c.width * 2));
        }
        int[] rows = table.types.firstRow();
        double from = at - 24, to = at + 24;
        int piece = table.types.pieceAt(Math.min(stop - 1, base + (int) Math.max(0, from / RiverTable.ROW_BLOCKS)));
        while (from < to) {
            double next = piece + 1 < rows.length && rows[piece + 1] < stop
                ? Math.min(to, (rows[piece + 1] - base) * (double) RiverTable.ROW_BLOCKS) : to;
            int kind = table.types.type()[piece++] & 255;
            double w = (next - from) / 48;
            from = next;
            int type = kind & 127;
            if (type == RiverTypes.WADI || type == RiverTypes.SNOW) continue;
            c.allow += w;
            if (type == RiverTypes.BEDROCK || (kind & RiverTypes.GORGE) != 0) c.hard += w;
            if (type == RiverTypes.STEP_POOL || type == RiverTypes.BEDROCK) c.rapid += w;
        }
        c.allow = Math.clamp(c.allow, 0, 1);
    }

    private static double water(FluvialReader r, int first, int last, double at) {
        int q = Arrays.binarySearch(r.arcAt, first, last + 1, at);
        if (q >= 0) return r.v.water[q];
        q = -q - 2;
        return r.v.water[q] + (r.v.water[q + 1] - r.v.water[q]) * (at - r.arcAt[q]) / (r.arcAt[q + 1] - r.arcAt[q]);
    }
}
