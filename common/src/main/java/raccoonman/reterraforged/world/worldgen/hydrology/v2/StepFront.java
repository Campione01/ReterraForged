package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/** A single bow crosses all arms of a ledge or a flight of shallow steps. */
final class StepFront {
    private static final int STEP = RiverTable.ROW_BLOCKS;
    // The rows of a riffle start at nine. Codes one to eight count
    // whole rows down to the foot of a flight.
    static final int ROWS = 8;
    static final int ROCK = 4, GRAVEL = 5, WATER = 6, BOULDER = 7;
    static final byte PLUNGE = (byte) 249;
    // The four rows about a fixed lip have no change of station.
    private static final int HELD = 251;
    // Rows without a drop that hold loose stones.
    static final byte RUBBLE = (byte) 254;
    // Not every flight over rock has a rib in it.
    private static final double RIBBED = .4;

    private static final int TONGUES = 5;
    private static final int SLOT = 17;
    static final long BYTES = 144 + AdaptiveLeaves.arrayBytes(8 * (TONGUES + 1)) + 2 * AdaptiveLeaves.arrayBytes(8 * TONGUES)
        + 2 * RapidRocks.BYTES;
    private final double[] joint = new double[TONGUES + 1];
    private final double[] tip = new double[TONGUES], length = new double[TONGUES];
    private Object owner;
    private int foot, seed, count, treads;
    private double begin, limit, first, last, width, crown, bow, scale;
    private RapidRocks rocks, beside;

    static void build(FluvialReader r, int s, byte[] fronts) {
        var v = r.v;
        double[] arc = r.arcAt;
        if (v.kind != null && v.kind[s] != ChannelVectors.KIND_ACTIVE || v.isDry(s)) return;
        int head = v.start[s], tail = v.start[s + 1] - 1;
        int start = v.table.start[s], end = v.table.start[s + 1] - 1;
        if (head >= tail || end <= start) return;
        int q = head, before = start, first = -1, stop = start;
        int top = (int) Math.floor((float) r.effectiveLevel(q, 0));
        for (int i = start + 1; i <= end; i++) {
            double at = Math.min(arc[tail], (i - start) * (double) STEP);
            while (q + 1 < tail && arc[q + 1] < at) q++;
            double span = arc[q + 1] - arc[q];
            double t = span > 0 ? (at - arc[q]) / span : 0;
            int next = (int) Math.floor((float) r.effectiveLevel(q, t));
            boolean fixed = fronts[i - 1] != 0 || RiverSill.crest(v.table, i - 1) || RiverSill.crest(v.table, i);
            // Neighbouring lips share a bow, even with one level row
            // between them. Leave space for a lead in the eight rows.
            if (first >= 0 && (fixed || i - first > 5 || i - stop > 2)) {
                before = mark(fronts, first, stop, before, i - 1, start, RiverSection.width(v, q, t));
                first = -1;
            }
            if (fixed) {
                before = i;
                if (next < top && fronts[i - 1] == RiffleFront.PIN && RiverSection.width(v, q, t) >= 16
                        && !RiverSill.crest(v.table, i - 1) && !RiverSill.crest(v.table, i)) {
                    hold(fronts, start, end, i - 1, RiffleFront.PIN);
                }
            } else if (next < top) {
                if (first < 0) first = i - 1;
                stop = i;
            }
            top = next;
        }
        if (first >= 0) mark(fronts, first, stop, before, end, start, v.width[tail]);
    }

    static void hold(byte[] fronts, int start, int end, int lip, byte replace) {
        for (int i = Math.max(start, lip - 1); i < Math.min(end, lip + 3); i++) {
            if (fronts[i] == replace) fronts[i] = (byte) (HELD + i - lip);
        }
    }

    static boolean held(byte tag) {
        return (tag & 255) >= HELD - 1 && tag != RUBBLE && tag != RiffleFront.PIN;
    }

    /** Whether the water of this row drops or is held for a drop. A pin, loose stones and the bed about a riffle leave it as it is. */
    static boolean drops(FluvialReader r, byte tag) {
        return tag != 0 && tag != RiffleFront.PIN && tag != RUBBLE && !Riffle.beds(r, tag);
    }

    // In a slot steeper than one in one, the foot can cross the entire
    // opening on a single chord. Borrow one free row on either side.
    static void plunge(RiverTable table, byte[] fronts, int lip) {
        for (int i = lip - 1; i <= lip + 1; i++) {
            if (fronts[i] != 0 && !held(fronts[i]) || RiverSill.crest(table, i) || RiverSill.crest(table, i + 1)) return;
        }
        fronts[lip - 1] = fronts[lip] = fronts[lip + 1] = PLUNGE;
    }

    static int landing(FluvialReader r, int s, double row, double across, BlockSample out) {
        int i = (int) row;
        byte[] marks = r.fronts(s);
        double share = i == r.v.table.start[s] || marks[i - 1] != PLUNGE ? row - i
            : marks[i + 1] != PLUNGE ? i + 1 - row : 1;
        int start = r.v.table.start[s];
        double side = (r.v.table.phase[start] & 1) == 0 ? .06 : -.06;
        double u = Math.abs(across / r.v.width[r.v.start[s]] - side) / .24;
        // Less than a row of travel in a row of approach. Neither end
        // moves and the water and bed advance together without reversing.
        double at = ((row - start) + .76 * share * (1 - 2 * Planform.smooth(u))) * STEP;
        int q = incoming(r, s, at);
        out.waterSegment = q;
        out.waterParameter = RiverEdges.fraction(r, q, at);
        return WATER;
    }

    // The water can fall on a pool row upstream of the written riffle.
    // Islands divide the wet lanes but don't change the level in either arm.
    private static int mark(byte[] fronts, int first, int stop, int before, int free, int start, double width) {
        if (width < 8) return stop;
        int approach = width < 20 ? 4 : width < 40 ? 5 : 7;
        int from = Math.max(Math.max(first - approach, before), stop - ROWS);
        if (first - start < 2) stop = Math.min(free, Math.min(stop + 2, from + ROWS));
        for (int i = from; i < stop; i++) fronts[i] = (byte) (stop - i);
        return stop;
    }

    // The bend lead may have put all three drops on a single chord
    // upstream of the written sills. Find their actual first and last lip.
    // Match the row scan above. At a stack of vertices on the same
    // station it is the incoming chord that supplies the water.
    static int incoming(FluvialReader r, int s, double arc) {
        int q = RiverEdges.segment(r, s, arc);
        while (q > r.v.start[s] && r.arcAt[q] >= arc) q--;
        return q;
    }

    private static int top(FluvialReader r, int s, double arc) {
        int q = incoming(r, s, arc);
        return (int) Math.floor((float) r.sectionLevel(q, RiverEdges.fraction(r, q, arc)));
    }

    private double crossing(FluvialReader r, int s, int high) {
        double a = begin, b = limit;
        while (b - a > 0.015625) {
            double mid = 0.5 * (a + b);
            if (top(r, s, mid) >= high) a = mid;
            else b = mid;
        }
        return (a + b) * 0.5;
    }

    private void locate(FluvialReader r, int s, int end) {
        int start = r.v.table.start[s];
        byte[] fronts = r.fronts(s);
        int n = 1;
        while (n < ROWS && end - n > start && fronts[end - n - 1] == n + 1) n++;
        begin = (end - n - start) * (double) STEP;
        limit = Math.min((end - start) * (double) STEP, r.arcAt[r.v.start[s + 1] - 1]);
        int high = top(r, s, begin), low = top(r, s, limit);
        foot = end;
        owner = r.identity;
        // At a lake outlet the held water may cover the entire flight.
        if (low >= high) {
            width = 0;
            return;
        }
        treads = high - low - 1;
        first = crossing(r, s, high);
        last = treads == 0 ? first : crossing(r, s, low + 1);
        if (last == first) treads = 0;
        int q = incoming(r, s, first);
        width = RiverSection.width(r.v, q, RiverEdges.fraction(r, q, first));
        if (width < 8) return;
        seed = RiverSill.crestSeed(r.v.table, start, end);
        shape();
    }

    private void shape() {
        bow = Math.clamp(0.18 * width, 6, 12);
        crown = 0.5 + ((seed & 1) == 0 ? -1 : 1) * (0.09 + 0.15 * ValueNoise.corner(seed, 0, 0));
        count = Math.clamp((int) Math.ceil(width / 14), 3, TONGUES);
        // Warp the joints, then cut each tongue between the two actual
        // joints. Neighbouring tongues cannot cross or leave a hole.
        double pitch = width / count;
        double warp = Math.min(.29 * pitch, Math.max(0, (pitch - 4) * .5));
        // Keep adjacent slots short where they fit. In a wider flight
        // the stagger between the upper and lower ledges breaks the line.
        if (!staggered()) warp = Math.min(warp, Math.max(1.6, (SLOT - pitch) * .5));
        joint[0] = -width * 0.5;
        double furthest = 0;
        for (int j = 1; j <= count; j++) {
            joint[j] = j == count ? width * 0.5 : joint[0] + j * pitch + warp * (2 * ValueNoise.corner(seed, j, 1) - 1);
            if (j < count && width >= 14) {
                double clear = Math.min(4, count == 3 ? width * 0.5 - 4 : pitch * 0.5 - 2);
                joint[j] = Math.copySign(Math.max(clear, Math.abs(joint[j])), joint[j]);
            }
            int i = j - 1;
            tip[i] = joint[i] + (joint[j] - joint[i]) * (0.23 + 0.54 * ValueNoise.corner(seed, j, 2));
            double draw = ValueNoise.corner(seed, j, 3);
            length[i] = (seed + i) % 3 == 0 ? draw : 2.5 + 6.5 * draw;
            furthest = Math.max(furthest, length[i]);
        }
        double extra = Math.max(0, treads * 5 - (last - first));
        // On a long staircase in a brook the accumulated opening can
        // put the foot of one tongue next to the head of the next.
        // Give a flight of four drops or more at most half a width.
        double room = treads > 2 ? Math.min(first - begin, width * 0.5) : first - begin;
        scale = Math.min(1, (room + delay()) / (bow + furthest + 1 + extra));
    }

    // At an outlet bend downstream instead of borrowing the lake.
    private double delay() {
        return begin == 0 ? Math.max(0, limit - last - 1) : 0;
    }

    static int move(FluvialReader r, int s, int i, int remaining, double across, int x, int z, BlockSample out) {
        StepFront flight = RiverSill.flight(out);
        int end = i + remaining;
        if (flight.owner != r.identity || flight.foot != end) flight.locate(r, s, end);
        if (flight.width < 8) return 0;
        return flight.project(r, s, i, across, x, z, out);
    }

    private int tongue(double across) {
        int i = Math.clamp((int) ((across / width + 0.5) * count), 0, count - 1);
        if (i > 0 && across < joint[i]) i--;
        else if (i + 1 < count && across > joint[i + 1]) i++;
        return i;
    }

    private int project(FluvialReader r, int s, double row, double across, int x, int z, BlockSample out) {
        double[] arc = r.arcAt;
        int q = out.waterSegment;
        double base = arc[q] + out.waterParameter * (arc[q + 1] - arc[q]);
        // High water of one column along a bank has no source in it and runs dry after seven blocks. The last two share the rim.
        double rim = Math.clamp(across, 2 - width * .5, width * .5 - 2);
        int i = tongue(rim);
        int j = rim < tip[i] ? i : i + 1;
        double wing = Planform.smooth((rim - joint[j]) / (tip[i] - joint[j]));
        double advance = lead(i, rim, wing) - delay();
        // Open the treads independently of the bow. Map the three intervals
        // in order, with positive slopes and the same two outside endpoints.
        double spacing = 1 + 4 * wing;
        double extra = Math.max(0, treads * spacing - (last - first)) * scale;
        // The lower ledge has its own tongues. Blend the two advances
        // without letting one tread overtake another.
        boolean separated = width > 24 && treads >= 2 && last - first > 4;
        if (separated) {
            double tongue = ValueNoise.corner(seed, i, 9);
            double drift = (wing - .5) * 5 + 5 * (tongue - .5);
            extra = Math.clamp(drift, Math.max(1 - (last - first), -advance - delay()), first - begin - advance);
        }
        boolean rapid = treads >= 3 && last - first >= treads && width >= 10;
        int rock = rubble(r, s, base, x, z);
        // A ledge wears back where the water over it is deepest, however low it is.
        if (begin > 0 && (treads == 0 || FallRules.enabled(r.rp) && !rapid && width >= 16)) {
            double half = .5 * width;
            int crest = r.v.table.start[s] + (int) (first / STEP);
            double lane = FallLip.lane(r.v.table, s, crest);
            advance = Math.clamp(FallLip.retreat(seed, half, lane, rim, half - Math.abs(rim)), 0, first - begin);
            extra = Math.clamp(extra, Math.max(Math.min(0, 1 - (last - first)), -advance), first - begin - advance);
            if (treads > 0 && ValueNoise.corner(seed, 0, 41) < RIBBED && RapidRocks.rock(r.v.table, crest)) {
                rock = FallLip.ledge(seed, half, lane, across, base - first + advance + extra);
            }
        }
        double head = first - advance - extra, tail = last - advance;
        if (RiffleFront.exposed(rock)
            && clear(r.v.table, s, row, across, RiverSection.width(r.v, q, out.waterParameter) * 0.5)) return rock;
        double at;
        if (base <= begin) at = base;
        else if (base < head) at = base + (advance + extra) * ((base - begin) / (head - begin));
        else if (base < tail) at = first + (base - head) * ((last - first) / (tail - head));
        else if (advance < 0) at = last + (base - tail) * ((limit - last) / (limit - tail));
        else at = Math.min(base + advance, limit);
        at = Math.clamp(at, begin, limit);
        if (rapid) at = Math.clamp(treads(at, across), begin, limit);
        while (arc[q] > at && q > r.v.start[s]) q--;
        while (arc[q + 1] < at) q++;
        out.waterSegment = q;
        if (arc[q + 1] > arc[q]) out.waterParameter = (at - arc[q]) / (arc[q + 1] - arc[q]);
        if (rock != 0) return GRAVEL;
        return base >= head - 1 && base <= tail + 1 ? GRAVEL : WATER;
    }

    private double arch(double across) {
        double u = Math.clamp(across / width + 0.5, 0, 1);
        double side = (u - crown) / Math.max(crown, 1 - crown);
        return bow * (1 - side * side);
    }

    private double lead(int i, double across, double wing) {
        double rough = 2 * ValueNoise.corner(seed, (int) Math.floor(across), 5) - 1;
        return Math.max(0, arch(across) + length[i] * wing + rough) * scale;
    }

    private boolean staggered() {
        return treads >= 2 && width >= SLOT * count;
    }

    // Keep the ends and order of the grade. Bunch two or three units on a
    // sloping shelf, followed by a glide. The next shelf leans the other way.
    private double treads(double at, double across) {
        int shelves = Math.max(1, (treads + 2) / 3);
        double pitch = (limit - begin) / shelves;
        double u = (at - begin) / pitch;
        int i = Math.min(shelves - 1, (int) u);
        double t = u - i;
        double cross = Math.clamp(2 * across / width, -1, 1);
        double skew = ((seed + i) & 1) == 0 ? cross : -cross;
        double centre = .4 + .2 * ValueNoise.corner(seed, i, 20) + .23 * skew;
        double face = Planform.smooth((t - centre) / .34 + .5);
        return at + .84 * pitch * (face - t);
    }

    /** The loose stones of this place, whichever step it belongs to. */
    private int rubble(FluvialReader r, int s, double base, int x, int z) {
        int k = RapidRocks.cell(base), next = RapidRocks.beside(base);
        int rock = rocks(r, s, k).at(x, z);
        if (next == k || RiffleFront.exposed(rock)) return rock;
        int other = rocks(r, s, next).at(x, z);
        return other == 0 ? rock : other;
    }

    // Near a seam every column asks both cells, so two of them are kept.
    private RapidRocks rocks(FluvialReader r, int s, int k) {
        if (rocks == null) {
            rocks = new RapidRocks();
            beside = new RapidRocks();
        }
        if (!rocks.covers(r.identity, s, k)) {
            RapidRocks last = rocks;
            rocks = beside;
            beside = last;
            if (!rocks.covers(r.identity, s, k)) rocks.lay(r, s, k, r.fronts(s));
        }
        return rocks;
    }

    // Between two steps the water stays as it is, so only a stone answers here.
    static int loose(FluvialReader r, int s, double row, double across, int x, int z, BlockSample out) {
        int q = out.waterSegment;
        double t = out.waterParameter;
        int rock = RiverSill.flight(out).rubble(r, s, r.arcAt[q] + t * (r.arcAt[q + 1] - r.arcAt[q]), x, z);
        return RiffleFront.exposed(rock) && clear(r.v.table, s, row, across, RiverSection.width(r.v, q, t) * .5) ? rock : 0;
    }

    // Only the exposed tip needs the actual bank and island clearance.
    // Leave a continuous passage through either arm of a divided channel.
    private static boolean clear(RiverTable table, int s, double row, double across, double bank) {
        if (bank - Math.abs(across) <= 1.25) return false;
        int i = (int) Math.round(row);
        if (table.islandHalf[i] == 0 && (table.island2Half == null || table.island2Half[i] == 0)) return true;
        double left = RiverSection.edge(table, s, row, bank, across, false);
        double right = RiverSection.edge(table, s, row, bank, across, true);
        if (left < 0 && right > 0) return true;
        return Math.min(across - left, right - across) > 1.25
            && Math.max(across - left, right - across) >= RiverIslands.BANK_GAP;
    }
}
