package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/**
 * Loose rubble in the bed of a river. Only steep water and walls of rock leave stones that stand out of it, so sand and gravel
 * reaches have none. The stones lie where they fell or stuck: patches are drawn along the river and know nothing of its steps.
 */
final class RapidRocks {
    // Blocks along the river that share one draw. Its patches lie anywhere in it, so the seams do not show.
    private static final double CELL = 64;
    private static final int PATCHES = 2, STONES = 6, ROOM = PATCHES * STONES;
    // From here on a gravel bed gives way to steps and pools, Montgomery and Buffington 1997.
    static final double STEEP = .03;
    // The slope is that of the reach. One flight in a calm river makes no rapid.
    private static final double REACH = 128;
    private static final double WALLED = .3, OPEN = .5;
    private static final double SHORE = 1.3;
    private static final double LARGEST = 2.5, SMALLEST = .7, LONGEST = 1.7;
    // The farthest column a patch can reach beyond its own middle.
    private static final double SPREAD = 7, OVERLAP = SPREAD + LONGEST * LARGEST + 2;
    // No stone fits between the open lane and the banks of a smaller brook.
    private static final double LEAST_WIDTH = 7;
    static final long BYTES = 120 + 6 * AdaptiveLeaves.arrayBytes(8L * ROOM) + AdaptiveLeaves.arrayBytes(ROOM)
        + 2 * AdaptiveLeaves.arrayBytes(4L * ROOM);

    private final double[] x = new double[ROOM], z = new double[ROOM], ux = new double[ROOM], uz = new double[ROOM];
    private final double[] radius = new double[ROOM], length = new double[ROOM];
    private final boolean[] core = new boolean[ROOM];
    private final int[] first = new int[ROOM], last = new int[ROOM];
    private Object owner;
    private int stream, cell, count, seed, cursor;

    /** Names the rows that hold a stone and no drop, after every other mark of the stream is set. */
    static void mark(FluvialReader r, int s, byte[] fronts) {
        var v = r.v;
        if (v.kind != null && v.kind[s] != ChannelVectors.KIND_ACTIVE || v.isDry(s) || v.start[s + 1] - v.start[s] < 2) return;
        var rocks = new RapidRocks();
        for (int k = cell(r.arcAt[v.start[s + 1] - 1]); k >= 0; k--) {
            rocks.lay(r, s, k, fronts);
            for (int i = 0; i < rocks.count; i++) {
                for (int row = rocks.first[i]; row <= rocks.last[i]; row++) if (fronts[row] == 0) fronts[row] = StepFront.RUBBLE;
            }
        }
    }

    static boolean rock(RiverTable table, int row) {
        int type = table.types.type()[table.types.pieceAt(row)] & 255, kind = type & 127;
        return kind == RiverTypes.STEP_POOL || kind == RiverTypes.BEDROCK || (type & RiverTypes.GORGE) != 0;
    }

    static int cell(double arc) {
        return (int) (arc / CELL);
    }

    /** The other cell whose patches can reach this station, or the same one. */
    static int beside(double arc) {
        int k = cell(arc);
        double in = arc - k * CELL;
        return in < OVERLAP && k > 0 ? k - 1 : in > CELL - OVERLAP ? k + 1 : k;
    }

    boolean covers(Object reader, int s, int k) {
        return owner == reader && stream == s && cell == k;
    }

    /** The marks may still lack those of the rubble itself. Both times the same stones lie. */
    void lay(FluvialReader r, int s, int k, byte[] fronts) {
        owner = null;
        count = 0;
        var table = r.v.table;
        double end = r.arcAt[r.v.start[s + 1] - 1], middle = Math.min((k + .5) * CELL, end);
        int q = StepFront.incoming(r, s, middle);
        if (RiverSection.width(r.v, q, RiverEdges.fraction(r, q, middle)) >= LEAST_WIDTH) {
            boolean rock = rock(table, row(table, s, middle));
            double slope = slope(r, s, middle);
            boolean steep = slope >= STEEP;
            double share = steep ? (rock ? 1 : OPEN) * (.75 + .25 * Planform.smooth((slope - STEEP) / .05)) : rock ? WALLED : 0;
            seed = RiverEdges.key(r.v, r.v.start[s]) * 31 + k;
            for (int p = 0; p < PATCHES && share > 0; p++) {
                cursor = p * 64;
                // The second patch comes half as often, so that some stretches are crowded and others bare.
                if (draw() < share * (p == 0 ? .8 : .42)) patch(r, s, (k + draw()) * CELL, end, !steep, fronts);
            }
        }
        stream = s;
        cell = k;
        owner = r.identity;
    }

    private static int row(RiverTable table, int s, double at) {
        return Math.min(table.start[s] + (int) (at / RiverTable.ROW_BLOCKS), table.start[s + 1] - 1);
    }

    /** Fall of the reach about this station, blocks for each block along the river. */
    static double slope(FluvialReader r, int s, double at) {
        double a = Math.max(0, at - REACH), b = Math.min(r.arcAt[r.v.start[s + 1] - 1], at + REACH);
        return b > a ? (level(r, s, a) - level(r, s, b)) / (b - a) : 0;
    }

    private static double level(FluvialReader r, int s, double at) {
        int q = StepFront.incoming(r, s, at);
        double t = RiverEdges.fraction(r, q, at);
        return r.v.water[q] + t * ((double) r.v.water[q + 1] - r.v.water[q]);
    }

    private double draw() {
        return ValueNoise.corner(seed, cursor++, 43);
    }

    // Mostly small stones and few of them, rarely one as large as such a bed can hold.
    private void patch(FluvialReader r, int s, double middle, double end, boolean gentle, byte[] fronts) {
        int n = 1 + (int) (STONES * Math.pow(draw(), 1.7));
        double spread = 2 + (SPREAD - 2) * draw();
        double wall = draw() < .5 ? -1 : 1;
        // What a wall drops stays at its foot. A rapid also strews its bed.
        boolean fallen = draw() < .5 || gentle;
        for (int k = 0; k < n; k++) {
            double at = middle + spread * (draw() + draw() - 1);
            double size = draw(), stretch = draw(), place = draw(), bank = draw(), turn = 2.4 * draw() - 1.2, top = draw();
            if (at < 0 || at > end) continue;
            // The cell sets the chance of a patch. Only the stone's own reach can supply it.
            if (r.rp.gradedFills && !rock(r.v.table, row(r.v.table, s, at)) && slope(r, s, at) < STEEP) continue;
            int q = StepFront.incoming(r, s, at);
            double span = r.arcAt[q + 1] - r.arcAt[q];
            if (span <= 0) continue;
            double half = .5 * RiverSection.width(r.v, q, RiverEdges.fraction(r, q, at));
            double most = Math.clamp(.5 + .18 * half, SMALLEST, LARGEST);
            double wide = SMALLEST + (most - SMALLEST) * Math.pow(size, 4), tall = wide * (1 + (LONGEST - 1) * stretch);
            double c = Math.cos(turn), d = Math.sin(turn);
            double aside = Math.hypot(tall * d, wide * c), ahead = Math.hypot(tall * c, wide * d);
            // One lane stays open along the axis, narrower in a brook.
            double inner = Math.clamp(.28 * half, .8, RiverIslands.BANK_GAP * .5) + aside, outer = half - SHORE - aside;
            int from = row(r.v.table, s, Math.max(0, at - ahead - 1)), to = row(r.v.table, s, at + ahead + 1);
            if (outer < inner || !whole(r.v.table, from, to, fronts)) continue;
            double across = fallen ? wall * (outer - .45 * (outer - inner) * Math.pow(place, 1.5))
                : (bank < .5 ? -1 : 1) * (inner + (outer - inner) * place);
            double dx = (r.v.x[q + 1] - (double) r.v.x[q]) / span, dz = (r.v.z[q + 1] - (double) r.v.z[q]) / span;
            double run = at - r.arcAt[q];
            int i = count++;
            x[i] = r.v.x[q] + run * dx - across * dz;
            z[i] = r.v.z[q] + run * dz + across * dx;
            ux[i] = dx * c - dz * d;
            uz[i] = dz * c + dx * d;
            radius[i] = wide;
            length[i] = tall;
            core[i] = wide > 1.5 && top < .6;
            first[i] = from;
            last[i] = to;
        }
    }

    // A stone stands whole or not at all. Joins, outlets and falls have rock of their own, a mouth and a riffle
    // have none, and a border of the rock ends it.
    private static boolean whole(RiverTable table, int from, int to, byte[] fronts) {
        boolean rock = rock(table, from);
        for (int i = from; i <= to; i++) {
            byte tag = fronts[i];
            if (tag == RiffleFront.PIN || tag == StepFront.PLUNGE || StepFront.held(tag) || Riffle.marks(tag) || RiverSill.crest(table, i)
                    || rock(table, i) != rock || (table.types.type()[table.types.pieceAt(i)] & 127) == RiverTypes.MOUTH) return false;
        }
        return true;
    }

    /** What stands in this column: a stone, its raised core, the gravel round it, or nothing. */
    int at(int px, int pz) {
        double least = 2;
        for (int i = 0; i < count; i++) {
            double u = px - x[i], v = pz - z[i];
            if (u * u + v * v > 64) continue;
            double a = u * ux[i] + v * uz[i], b = v * ux[i] - u * uz[i];
            double d = a * a / (length[i] * length[i]) + b * b / (radius[i] * radius[i]);
            if (core[i] && d < .34) return StepFront.BOULDER;
            least = Math.min(least, d);
        }
        if (least >= 2) return 0;
        // A worn outline, or every stone would be the same egg. The core stays whole.
        if (least > .8 && least < 1.2) least += .4 * ValueNoise.at(seed, px / 2.2, pz / 2.2) - .2;
        return least < 1 ? RiffleFront.SHOAL : StepFront.GRAVEL;
    }
}
