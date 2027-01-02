package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;

/**
 * The two banks of a river at one place of its line, and what its bed needs to know of them. A bank lies where the solve stored it.
 * Two things still move it here: a brook goes round a rock that stands in it ({@link BrookJogs}), and a river that ends before the sea
 * retreats to its tip ({@link MouthTaper}). Borrowed until the next question.
 */
final class RiverEdges {
    /** From this many blocks outside of the stored half width on no bank moves. A tip shifts by six at most and lets go over eighteen. */
    static final int DRY_REACH = 29;
    // The section with its two choices, what it makes for a bed, and the two sections it lends out with a tip of their own.
    static final long BYTES = 264 + 2 * 128 + RiverBedRelief.BYTES + 2 * TaperBanks.BYTES + PoolLips.Station.BYTES
        + 2 * (264 + 2 * TaperBanks.BYTES);

    private final RiverEdges owner;
    private RiverEdges face, walk;
    final RiverChoice choice, adjacent;
    private PoolLips.Station pool;
    private RiverBedRelief relief;
    private TaperBanks current, previous;

    private Object lastReader;
    private int lastSegment;
    private long lastParameter;

    private double left, right, half, bedWidth;
    /** Blocks by which a bank can lie off the stored one here, and how far each of them does. The hillside takes it up further out. */
    private double allowance, shiftLeft, shiftRight;
    /** Half width before the tip of the river narrows, 0 elsewhere, and how far the narrower channel has a bed of its own. */
    private double originalBank, taperRelief;
    /** The place: a number that belongs to this river, and the blocks from its head. */
    private int key;
    private double arc;
    /** How much of its own bed the river has here, 0 at a join, an end or a plunge. The second is 0 at drops, crests and bars too. */
    double fade, bedFade;
    double bedShift;
    private double core;
    private double bedArc, bedRough;
    /** For a single wet column whether the gravel there hangs on a bank: 1 yes, -1 no, 0 nobody has asked. */
    byte barVote;
    int warpedSegment;
    double warpedT, warpedOffset;

    RiverEdges() {
        owner = this;
        choice = new RiverChoice();
        adjacent = new RiverChoice();
    }

    // A walk can ask a vote while the main column is still live.
    private RiverEdges(RiverEdges owner) {
        this.owner = owner;
        choice = owner.choice;
        adjacent = owner.adjacent;
    }

    RiverEdges face() {
        if (owner.face == null) owner.face = new RiverEdges(owner);
        return owner.face;
    }

    RiverEdges walk() {
        if (owner.walk == null) owner.walk = new RiverEdges(owner);
        return owner.walk;
    }

    static RiverEdges at(FluvialReader r, int q, double t, BlockSample scratch) {
        return ChannelWindow.edges(scratch).read(r, q, t);
    }

    static RiverEdges atArc(FluvialReader r, int stream, double arc, BlockSample scratch) {
        int q = segment(r, stream, arc);
        return at(r, q, fraction(r, q, arc), scratch);
    }

    double left() { return left; }
    double right() { return right; }
    double halfWidth() { return (right - left) * 0.5; }
    double centre() { return (left + right) * 0.5; }

    double bank(double offset) {
        double moving = offset < 0 ? -left : right;
        return originalBank > 0 ? mix(moving, originalBank, taperRelief) : moving;
    }

    double ratio(double offset) { return Math.abs(offset - centre()) / halfWidth(); }

    PoolLips.Station pool(FluvialReader r, int row) {
        if (pool == null) pool = new PoolLips.Station();
        return pool.at(r, row);
    }

    double trough(double depth) {
        return originalBank == 0 ? depth : MouthTaper.depth(depth, originalBank, half);
    }

    double deepFraction(double fraction) {
        return originalBank == 0 ? fraction : .5 + (fraction - .5) * Math.min(1, half / originalBank);
    }

    /** The rows whose bed is asked for next, and how far between them. Its unevenness belongs to the place along the river and the grain there. */
    void bed(RiverTable table, int s, int i, int j, double f) {
        bedArc = (i - table.start[s] + f) * RiverTable.ROW_BLOCKS;
        bedRough = mix(RiverBedRelief.rough(table, i), j == i ? 0 : RiverBedRelief.rough(table, j), f);
    }

    double depth(double b, double span, double deep, double shore, boolean arm) {
        if (relief == null) relief = new RiverBedRelief();
        double across = b;
        double share = bedFade;
        if (arm && core < 1) {
            // The written grade may already spend the whole one-block step between pools.
            double shoulder = Planform.smooth((Math.abs(b) - 1) / (0.35 * (span - 1)));
            share *= core + (1 - core) * shoulder;
        }
        boolean wall = bedWidth > 24 && deep > 3 && bedRough != 0;
        if (share == 0 && !wall) return relief.depth(key, bedArc, across, 0, b, span, deep, shore, arm, 0, bedWidth, 0);
        boolean far = b >= 0;
        double slope = slope(far, arc, key, bedWidth);
        if (wall) {
            b = RiverBedRelief.wall(b, span, arm, deep, slope, noise(far ? 22 : 21, arc, key, bedWidth, 13, 19, 22),
                fade * bedRough * Planform.smooth((bedWidth - 24) / 16));
        }
        return relief.depth(key, bedArc, across, bedRough, b, span, deep, shore, arm, slope, bedWidth, share);
    }

    private static double grade(RiverTable table, int s, double fraction, int i, int j) {
        if (table.deepBy[i] != table.deepBy[j]) return 0;
        double start = i > table.start[s] && table.deepBy[i - 1] != table.deepBy[i] ? Planform.smooth(fraction) : 1;
        return j + 1 < table.start[s + 1] && table.deepBy[j + 1] != table.deepBy[j]
            ? Math.min(start, Planform.smooth(1 - fraction)) : start;
    }

    double distance(double offset) {
        double d = Math.abs(offset) - half, shift = offset < 0 ? shiftLeft : shiftRight;
        double run = d - allowance;
        if (run <= 0 || shift == 0) return d - shift;
        // The hillside takes up the shift of its bank over eight blocks and more.
        return d - shift * (1 - Planform.smooth(run / Math.max(8, 3 * allowance)));
    }

    /** The largest shift of a bank of the narrow end of a river, and of a brook, by width. The mouths swing their banks by it too. */
    static double amplitude(double w) {
        if (w <= 3) return 0;
        if (w <= 6) return (w - 3) / 3;
        if (w <= 8) return 1 + (w - 6) * 0.25;
        if (w <= 16) return 1.5 + (w - 8) * 0.125;
        if (w <= 24) return 2.5 + (w - 16) * 0.05;
        if (w <= 36) return 2.9 + (w - 24) * (1.1 / 12);
        if (w <= 48) return 4 + (w - 36) * 0.05;
        return w >= 100 ? 6 : 4.6 + (w - 48) * (1.4 / 52);
    }

    static boolean active(FluvialReader r, int q) {
        return r.rp.softWaters && r.v.table != null && (r.kindAt == null || r.kindAt[q] == ChannelVectors.KIND_ACTIVE)
            && (r.dryAt == null || !r.dryAt[q]) && !RiverSection.point(r.v, q);
    }

    /** Blocks by which the water of an active river can leave its stored half width at a place this wide. */
    static double extent(FluvialReader r, int q, double width) {
        return width < BrookJogs.WIDEST && jogs(r, q) || tapered(r, q) ? amplitude(width) : 0;
    }

    /** A bound of {@link #extent} for questions asked while the landmass is being opened, before the jogs are known. */
    static double play(FluvialReader r, int q, double width) {
        return width < BrookJogs.WIDEST || tapered(r, q) ? amplitude(width) : 0;
    }

    private static boolean jogs(FluvialReader r, int q) {
        BrookJogs jogs = r.derived().jogs();
        return jogs != null && jogs.on(q);
    }

    /** The most of {@link #extent} along one chord. */
    static double pad(FluvialReader r, int q) {
        double width = RiverSection.widest(r.v, q);
        if (tapered(r, q)) return amplitude(width);
        return jogs(r, q) ? amplitude(Math.min(BrookJogs.WIDEST, width)) : 0;
    }

    // The handover begins a width above the taper.
    private static boolean tapered(FluvialReader r, int q) {
        if (r.v.tapers == null) return false;
        int s = r.streamOf(q);
        double run = r.v.tapers[s];
        return run > 0 && r.arcAt[q + 1] + 1.0e-6 >= r.arcAt[r.v.start[s + 1] - 1] - 2 * run;
    }

    static double radius(FluvialReader r, int q) {
        double width = RiverSection.widest(r.v, q);
        return RiverSection.halfWidth(width, r.rp.minHalfWidth) + (active(r, q) ? pad(r, q) : 0);
    }

    static double envelope(FluvialReader r, int q) {
        double radius = radius(r, q);
        return active(r, q) && ChannelWindow.cutNear(r, q) ? radius + RiverSection.limit(RiverSection.widest(r.v, q)) : radius;
    }

    static double ring(FluvialReader r, int q, boolean recess) {
        double extra = recess ? 3 : 0;
        if (active(r, q)) extra += pad(r, q);
        return r.ringBand[q] + extra;
    }

    static double outside(FluvialReader r, int q, double t, int x, int z, double d, double width, BlockSample scratch) {
        return Math.max(0, dry(r, q, t, x, z, d, width, scratch));
    }

    /** Blocks from a column to the water of a chord, below 0 in it. {@code d} is its distance to the axis at the projection {@code t}. */
    static double dry(FluvialReader r, int q, double t, int x, int z, double d, double width, BlockSample scratch) {
        double v = d - RiverSection.halfWidth(width, r.rp.minHalfWidth);
        if (!active(r, q) || stays(r, q, t, width, v)) return v;
        return ChannelWindow.edges(scratch).pointDistance(r, q, t, RiverSection.right(r.v, q, x, z) ? d : -d, x, z);
    }

    // Lower bound on outside(). The taper may project to another chord so has no positive bound here.
    static double leastOutside(FluvialReader r, int q, double raw, double width) {
        if (raw <= 0) return 0;
        if (raw >= DRY_REACH || !active(r, q)) return raw;
        if (tapered(r, q)) return 0;
        double extent = extent(r, q, width);
        return extent == 0 ? raw : Math.max(0, raw - extent - 1.0e-6);
    }

    /** Whether the bank of an active river lies for a column so far outside of it where the solve stored it. */
    static boolean stays(FluvialReader r, int q, double t, double width, double outside) {
        if (outside >= DRY_REACH) return true;
        if (handover(r, q, t) || t == 1 && r.v.tapers != null && MouthTaper.fraction(r, r.streamOf(q), r.arcAt[q + 1]) > 0) return false;
        return width >= BrookJogs.WIDEST || !jogs(r, q);
    }

    /** Whether the water can lie elsewhere here than the solve put it: at a jog, or where the river runs out. */
    boolean moved(FluvialReader r, int q) { return fade > 0 && (shiftRight != 0 || tapered(r, q)); }

    static boolean handover(FluvialReader r, int q, double t) {
        if (r.v.tapers == null) return false;
        int s = r.streamOf(q), last = r.v.start[s + 1] - 1;
        double run = r.v.tapers[s];
        if (run == 0) return false;
        return mix(r.arcAt[q], r.arcAt[q + 1], t) > r.arcAt[last] - run - Math.min(run, r.v.width[last]);
    }

    double pointDistance(FluvialReader r, int q, double t, double offset, int x, int z) {
        return warp(r, q, t, x, z) ? distance(warpedOffset) : read(r, q, t).distance(offset);
    }

    // Keep the winning segment and level. Only the shore and its floor see the displaced column.
    boolean warp(FluvialReader r, int q, double t, int x, int z) {
        if (r.v.tapers == null) return false;
        int s = r.streamOf(q);
        double run = r.v.tapers[s];
        return run != 0 && active(r, q) && warpTaper(r, s, q, t, x, z, run);
    }

    private boolean warpTaper(FluvialReader r, int s, int q, double t, int x, int z, double run) {
        var v = r.v;
        int last = v.start[s + 1] - 1;
        double arc = t == 1 ? r.arcAt[q + 1] : mix(r.arcAt[q], r.arcAt[q + 1], t);
        double origin = r.arcAt[last] - run, span = Math.min(run, v.width[last]);
        if (arc <= origin - span) return false;
        double w = RiverSection.width(v, q, t);
        if (w <= 3) return false;
        double offset = RiverSection.offset(v, q, t, x, z);
        double at = MouthTaper.station(r, s, origin, span, arc, offset, x, z);
        double progress = (at - origin) / run;
        if (progress <= 0) {
            if (at == arc) return false;
            warpedOffset = offset;
            station(r, s, at);
            return true;
        }
        double radius = MouthTaper.halfWidth(r, RiverSection.halfWidth(w, r.rp.minHalfWidth), Planform.smooth(progress), 0);
        // Warp both bank and floor. The longer swing already comes from the
        // taper stations. Move the contours on the scale of individual shoals.
        double remaining = Planform.smooth((r.arcAt[last] - at) / 20);
        double scale = MouthTaper.entry(progress) * (.25 + .75 * Math.max(.8 * remaining, Planform.smooth((radius - 2) / 15)));
        double u = .8 * x + .6 * z, b = .8 * z - .6 * x;
        double px = x + scale * (3 * ShoreCurve.noise(71, u, b, 20) + 1.6 * ShoreCurve.noise(72, b, -u, 9));
        double pz = z + scale * (3 * ShoreCurve.noise(73, u, b, 20) + 1.6 * ShoreCurve.noise(74, b, -u, 9));

        // A displacement across a bend may put the foot on the neighbouring chord.
        double nearest = Double.POSITIVE_INFINITY;
        int before = Math.max(v.start[s], q - 1), after = Math.min(last - 1, q + 1);
        while (before > v.start[s] && RiverSection.point(v, before)) before--;
        while (after < last - 1 && RiverSection.point(v, after)) after++;
        for (int k = before; k <= after; k++) {
            double dx = (double) v.x[k + 1] - v.x[k], dz = (double) v.z[k + 1] - v.z[k];
            if (dx == 0 && dz == 0) continue; // The endpoint already belongs to the active chord.
            double a = px - v.x[k], c = pz - v.z[k];
            double f = ColumnComposer.projectionT(a, c, dx, dz, dx * dx + dz * dz);
            a -= f * dx;
            c -= f * dz;
            double d = a * a + c * c;
            if (d >= nearest) continue;
            nearest = d;
            warpedSegment = k;
            warpedT = f;
            warpedOffset = Math.copySign(Math.sqrt(d), dx * c - dz * a);
        }
        double foot = mix(r.arcAt[warpedSegment], r.arcAt[warpedSegment + 1], warpedT);
        double projected = MouthTaper.station(r, s, origin, span, foot, warpedOffset, px, pz);
        if (foot != projected) station(r, s, projected);
        else read(r, warpedSegment, warpedT);
        return true;
    }

    private void station(FluvialReader r, int stream, double arc) {
        warpedSegment = segment(r, stream, arc);
        warpedT = fraction(r, warpedSegment, arc);
        read(r, warpedSegment, warpedT);
    }

    static int segment(FluvialReader r, int s, double arc) {
        int first = r.v.start[s], last = r.v.start[s + 1] - 1;
        int q = Arrays.binarySearch(r.arcAt, first, last + 1, arc);
        return RiverSection.tangent(r, Math.clamp(q < 0 ? -q - 2 : q, first, last - 1));
    }

    static double fraction(FluvialReader r, int q, double arc) {
        double start = r.arcAt[q], length = r.arcAt[q + 1] - start;
        return length > 0 ? Math.clamp((arc - start) / length, 0, 1) : 0;
    }

    RiverEdges read(FluvialReader r, int q, double t) {
        barVote = 0;
        long bits = Double.doubleToRawLongBits(t);
        if (lastReader == r.identity && lastSegment == q && lastParameter == bits) {
            // A bed question can have moved it since.
            bedShift = 0;
            return this;
        }
        lastReader = null;
        section(r, q, t);
        if (originalBank > 0) taper(r, q, t);
        lastSegment = q;
        lastParameter = bits;
        lastReader = r.identity;
        return this;
    }

    /** The {@link #barVote} of the last section, 0 when that was another one. */
    byte barVote(FluvialReader r, int q, double t) {
        return lastReader == r.identity && lastSegment == q && lastParameter == Double.doubleToRawLongBits(t) ? barVote : 0;
    }

    // The banks alone, before the tip narrows. TaperBanks starts from these.
    void taperStation(FluvialReader r, int s, double arc) {
        lastReader = null;
        int q = segment(r, s, arc);
        banks(r, s, q, fraction(r, q, arc));
    }

    double taperRadius() { return half; }

    private void taper(FluvialReader r, int q, double t) {
        int s = r.streamOf(q);
        double end = r.arcAt[r.v.start[s + 1] - 1];
        double origin = Math.max(0, end - r.v.tapers[s]);
        if (!(origin < end)) return;
        int n = (int) Math.ceil(end - origin);
        double step = (end - origin) / n;
        double at = Math.clamp((arc - origin) / step, 0, n);
        int i = Math.min(n - 1, (int) at), first = i & -TaperBanks.STEPS;
        if (current == null || !current.covers(r, s, first)) {
            TaperBanks old = current;
            current = previous == null ? new TaperBanks() : previous;
            previous = old;
            if (!current.covers(r, s, first)) {
                current.sample(r, s, first, n, origin, step, this);
                section(r, q, t); // Sampling borrowed this section. Restore the caller's bed.
            }
        }
        left = -current.at(false, i, at - i);
        right = current.at(true, i, at - i);
        half = mix(originalBank, halfWidth(), taperRelief);
        bedWidth = mix(2 * originalBank, 2 * halfWidth(), taperRelief);
        shiftLeft = -left - half;
        shiftRight = right - half;
        allowance = Math.max(allowance, Math.abs(centre()));
    }

    private void section(FluvialReader r, int q, double t) {
        int s = r.streamOf(q);
        fade = bedFade = core = taperRelief = originalBank = bedShift = 0;
        banks(r, s, q, t);
        if (!active(r, q)) return;
        RiverTable table = r.v.table;
        double row = RiverSection.row(r.v, r.arcAt, s, q, t);
        int k = (int) row, last = Math.min(k + 1, table.start[s + 1] - 1);
        fade = BedReach.free(r, s, row);
        bedFade = BedReach.calm(r, s, row, fade);
        core = grade(table, s, row - k, k, last);
        // Each arm of a divided pool must still attain its capped floor.
        if (fade > 0 && divided(table, k, last) && table.reach[(int) Math.round(row)] == ColumnClass.PLACE_POOL) core = 0;
        if (MouthTaper.fraction(r, s, arc) > 0) {
            originalBank = half;
            taperRelief = MouthTaper.entry(1 - (r.arcAt[r.v.start[s + 1] - 1] - arc) / r.v.tapers[s]);
            bedFade = Math.max(bedFade, taperRelief);
        }
    }

    private void banks(FluvialReader r, int s, int q, double t) {
        double w = RiverSection.width(r.v, q, t);
        key = key(r.v, r.v.start[s]);
        arc = t == 1 ? r.arcAt[q + 1] : mix(r.arcAt[q], r.arcAt[q + 1], t);
        half = RiverSection.halfWidth(w, r.rp.minHalfWidth);
        left = -half;
        right = half;
        bedWidth = w;
        allowance = shiftLeft = shiftRight = 0;
        if (!active(r, q)) return;
        allowance = extent(r, q, w);
        double jog = jogs(r, q) ? r.derived().jogs().shift(r, s, RiverSection.row(r.v, r.arcAt, s, q, t), w) : 0;
        if (jog == 0) return;
        left += jog;
        right += jog;
        shiftLeft = -jog;
        shiftRight = jog;
    }

    static boolean divided(RiverTable table, int k, int last) {
        return (table.islandHalf[k] | table.islandHalf[last] | table.islandTop[k] | table.islandTop[last]) != 0
            || table.island2Half != null && (table.island2Half[k] | table.island2Half[last]) != 0;
    }

    static double mix(double a, double b, double f) {
        return a + f * (b - a);
    }

    // A one-dimensional lattice. The channel chooses a row of corners, so the only interpolation is along the river.
    private static double corner(int salt, long at, long key) {
        long v = at * 0x9e3779b97f4a7c15L + key * 0xd6e8feb86659fd93L + salt * 0xc2b2ae3d27d4eb4fL;
        v = (v ^ (v >>> 30)) * 0xbf58476d1ce4e5b9L;
        v = (v ^ (v >>> 27)) * 0x94d049bb133111ebL;
        v ^= v >>> 31;
        return (v >>> 11) * 0x1.0p-52 - 1;
    }

    static double line(int salt, double arc, double key, double span) {
        double at = arc / span;
        long i = (long) Math.floor(at);
        return mix(corner(salt, i, (long) key), corner(salt, i + 1, (long) key), Planform.smooth(at - i));
    }

    // The phases remain fixed even many kilometres from the head. Width only mixes the two neighbouring scales.
    static double noise(int salt, double arc, double key, double w, double small, double middle, double large) {
        if (w <= 8) return line(salt, arc, key, small);
        if (w >= 100) return line(salt, arc, key, large);
        double f = w <= 48 ? (w - 8) / 40 : (w - 48) / 52;
        double a = line(salt, arc, key, (w <= 48 ? small : middle));
        double b = line(salt, arc, key, (w <= 48 ? middle : large));
        return blend(a, b, f);
    }

    static double blend(double a, double b, double f) {
        double g = 1 - f;
        return (g * a + f * b) / Math.sqrt(g * g + f * f);
    }

    // The second coordinate identifies the stream, not a second interpolation axis.
    static int key(ChannelVectors v, int head) {
        return (Math.round(v.x[head]) * 73856093 ^ Math.round(v.z[head]) * 19349663) >> 16;
    }

    static double slope(boolean right, double arc, int key, double w) {
        return Math.clamp(0.5 + 0.8 * noise(right ? 52 : 51, arc, key, w, 18, 34, 40), 0, 1);
    }

    /** Displacement of a bank in a mouth, positive towards land. A river has none before it. */
    static double swing(boolean right, double arc, double key, double w) {
        key = Math.floor(key);
        double common = 0.55 * noise(5, arc, key, w, 30, 44, 52);
        int side = right ? 1 : 0;
        double middle = noise(21 + side, arc, key, w, 13, 19, 22);
        double own = noise(11 + side, arc, key, w, 0.86 * 30, 0.86 * 44, 0.86 * 52);
        double n = 0.62 * ((right ? common : -common) + 0.6 * own) + 0.42 * middle;
        double u = 2.9 * (n + 0.3 * line(31 + side, arc, key, 6));
        return amplitude(w) * (u / Math.sqrt(1 + u * u));
    }
}
