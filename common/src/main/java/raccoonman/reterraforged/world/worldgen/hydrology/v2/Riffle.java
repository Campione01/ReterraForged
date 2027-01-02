package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/**
 * The shallow at the end of a pool, where a river of sand or gravel comes down by one block. The bed rises to one block under the
 * upper water, then stands at the level of the lower one for a few blocks, and the water runs out over it.
 * <p>
 * A pool of still water can only end along the lines of blocks: between two sources the game makes a third. So the rim lies along one
 * of them, slantwise in a slanting river, and turns into the other only where the pool above is too short. The gravel lies upstream of
 * the stored drop. The stored level there is the upper one, which is how high the banks beside it have to stand.
 */
final class Riffle {
    /** What becomes of a column: gravel with water running over it, or a bed that rises towards the gravel and falls away behind it. */
    static final int RUN = 9, BED = 10;

    // The marks of its rows, unsigned: the lip in eighths from the start of its row, then the rows still to go to it, first those
    // whose water it moves, then those of the rising bed above them, and at last the rows of the falling bed behind it.
    private static final int EIGHTHS = 8, ROW = RiverTable.ROW_BLOCKS;
    private static final int LIP = 9, BEFORE = LIP + ROW * EIGHTHS - 1, MOVED_ROWS = 80, ABOVE = 127, ROWS = 100, BEHIND = ABOVE + ROWS, LEE_ROWS = 8;

    /** Narrower rivers have no riffles. */
    static final double LEAST_WIDTH = 8;
    // Water runs seven blocks from a source. A boat still floats on the last one but one. Behind three it stands no more than
    // six ninths of a block above the lower pool.
    private static final int LONGEST = 6, SHORTEST = 3;
    // The bed of the pool rises over about a width of the river, from as deep as a river can be.
    private static final int SHORTEST_APPROACH = 16, LONGEST_APPROACH = 40, LEAST_APPROACH = ROW;
    private static final double SMALL = 3.3;
    // How far a rim may lie aslant, in blocks along the river for each block across it.
    private static final double SLANT = 1.3;
    static final long BYTES = 136;

    private Object owner;
    private int row, seed;
    // Lip: the gravel ends here at the latest. Play: how far a bank can lie off its place at the lip.
    private double lip, head, half, play, run, tilt;
    // The pool ends at this block of the one axis. The rim meets the lower bank at that block of the other, or turns there.
    private boolean onX, turned, aslant;
    private int rim, turn, sign, turnSign;
    private double x, z;
    // Set by the last call of move.
    private double depth;
    private boolean feeds;
    // The last column of gravel.
    private int runX, runZ;

    static boolean marks(byte tag) {
        int code = tag & 255;
        return code >= LIP && code <= BEHIND + LEE_ROWS;
    }

    /** Whether a riffle shapes only the bed of this row. Its water and its banks stay those of the stored section. */
    static boolean beds(FluvialReader r, byte tag) {
        int code = tag & 255;
        return code > ABOVE && code <= BEHIND + LEE_ROWS && r.rp.softWaters;
    }

    /**
     * Blocks along the river from the drop above to a lip that a riffle can need: the row of that drop and two more, the way from the end of
     * the pool to the lip, and up to a width for a rim that crosses the river at 45 degrees.
     */
    static double above(double width) {
        return 20 + width;
    }

    /** Blocks along the river that a riffle needs from its lip to the next drop. */
    static double below(double width) {
        return .5 * width + ROW;
    }

    /** Whether the bed at this drop is loose and its reach gentle. Steeper ones build steps and pools, and rock has ledges. */
    private static boolean loose(FluvialReader r, int s, double lip) {
        RiverTable table = r.v.table;
        int i = table.start[s] + (int) (lip / ROW);
        return loose(table, i) && (table.types.type()[table.types.pieceAt(i)] & 127) != RiverTypes.MOUTH
            && RapidRocks.slope(r, s, lip) < RapidRocks.STEEP;
    }

    private static boolean loose(RiverTable table, int row) {
        return (table.grain[row] & 7) != ColumnClass.GRAIN_ROCK;
    }

    /**
     * Marks the rows of a drop that gets a riffle.
     *
     * @param before the drop above, 0 without one, in blocks along the river like the two others
     * @param after the drop below or the end of the river
     */
    void mark(FluvialReader r, int s, byte[] fronts, double before, double lip, double after) {
        RiverTable table = r.v.table;
        double length = r.arcAt[r.v.start[s + 1] - 1];
        int q = StepFront.incoming(r, s, lip);
        double width = RiverSection.width(r.v, q, RiverEdges.fraction(r, q, lip));
        // Drops that follow at once belong together, in a flight.
        if (width < LEAST_WIDTH || length - lip < width || after - lip < below(width) || !loose(r, s, lip)) return;
        // A bend holds the level of its end, so the water can fall some blocks before the stored drop. The gravel belongs there.
        int low = top(r, s, lip + .5);
        while (lip > before && top(r, s, lip - 1. / EIGHTHS) == low) lip -= 1. / EIGHTHS;
        int start = table.start[s], end = table.start[s + 1] - 1, at = start + (int) (lip / ROW);
        if (lip <= before || !free(table, fronts, at)) return;
        // Another bend above can have taken the level of the pool as well.
        if (top(r, s, lip - 1. / EIGHTHS) != low + 1) return;
        // A spring keeps its own shore, and the ledge of a steep outlet reaches two widths down.
        int least = start, from = at;
        if (before > 0) least += (int) (before / ROW) + 2;
        else if (!LakeOutletSill.outlet(r.v, s)) least += Math.max(2, (int) Math.ceil(.5 * width / ROW));
        else if (LakeOutletSill.ledge(r.v, s)) least += 2 + (int) Math.ceil(2 * r.v.width[r.v.start[s]] / ROW);
        while (from > least && at - from < ROWS && free(table, fronts, from - 1)) from--;
        if (!lay(r, s, lip, from) || top(r, s, head) != low + 1) return;
        from = Math.max(from, start + (int) Math.floor((head - approach()) / ROW));
        int moved = Math.max(at - MOVED_ROWS, start + (int) Math.floor(head / ROW));
        for (int i = from; i < at; i++) fronts[i] = (byte) ((i < moved ? ABOVE : BEFORE) + at - i);
        fronts[at] = (byte) (LIP + Math.round((lip - (at - start) * (double) ROW) * EIGHTHS));
        for (int i = 1; i <= LEE_ROWS && at + i < end && (at + i - start) * (double) ROW < after && fronts[at + i] == 0
                && !RiverSill.crest(table, at + i); i++) {
            fronts[at + i] = (byte) (BEHIND + i);
        }
    }

    // How many rows a row lies above the lip. Zero for every other mark.
    private static int above(byte tag) {
        int code = tag & 255;
        return code > BEFORE && code <= BEFORE + MOVED_ROWS ? code - BEFORE : code > ABOVE && code <= BEHIND ? code - ABOVE : 0;
    }

    // The block of water at this place.
    private static int top(FluvialReader r, int s, double at) {
        int q = StepFront.incoming(r, s, at);
        return (int) Math.floor((float) r.effectiveLevel(q, RiverEdges.fraction(r, q, at)));
    }

    // The falling bed behind one riffle gives way to the rising one before the next.
    private static boolean free(RiverTable table, byte[] fronts, int i) {
        int code = fronts[i] & 255;
        return (code == 0 || code > BEHIND && code <= BEHIND + LEE_ROWS) && !RiverSill.crest(table, i);
    }

    /** Reads the rows again that {@link #mark} has marked. The same rows give the same riffle. */
    static Riffle at(FluvialReader r, int s, int i, byte tag, BlockSample out) {
        Riffle riffle = RiverSill.riffle(out);
        int code = tag & 255, lip = code > BEHIND ? i - (code - BEHIND) : i + above(tag);
        if (riffle.owner == r.identity && riffle.row == lip) return riffle;
        riffle.owner = null;
        byte[] fronts = r.fronts(s);
        int start = r.v.table.start[s], from = lip;
        while (from > start && above(fronts[from - 1]) == lip - from + 1) from--;
        double at = (lip - start) * (double) ROW + (fronts[lip] - LIP) / (double) EIGHTHS;
        riffle.lay(r, s, at, from);
        riffle.row = lip;
        riffle.owner = r.identity;
        return riffle;
    }

    /** @param from the first row the riffle and its rising bed may use */
    private boolean lay(FluvialReader r, int s, double lip, int from) {
        RiverTable table = r.v.table;
        int start = table.start[s];
        this.lip = lip;
        int q = StepFront.incoming(r, s, lip);
        double width = RiverSection.width(r.v, q, RiverEdges.fraction(r, q, lip));
        half = .5 * width;
        play = RiverEdges.play(r, q, width);
        seed = RiverSill.crestSeed(table, start, start + (int) (lip / ROW));
        run = length(RapidRocks.slope(r, s, lip), table.grain[start + (int) (lip / ROW)] & 7, width);
        // Only a gentle outlet can use the first row. Its first point is still a node of the lake.
        double least = from == start ? .5 * r.h.spacing : (from - start) * (double) ROW + LEAST_APPROACH;
        point(r, s, lip, 0);
        double toX = x, toZ = z;
        point(r, s, Math.max(least, lip - Math.max(8, width)), 0);
        double dx = toX - x, dz = toZ - z, chord = Math.sqrt(dx * dx + dz * dz);
        if (chord < LONGEST) return false;
        dx /= chord;
        dz /= chord;
        // The deep water changes sides between two pools. The rim lies farther down on the side it comes from.
        double slant = .5 * (lane(table, s, lip - 1.5 * width) - lane(table, s, lip + 1.5 * width));
        double alongX = dz / dx, alongZ = -dx / dz;
        boolean both = Math.abs(alongX) <= SLANT && Math.abs(alongZ) <= SLANT;
        boolean first = both ? Math.abs(alongX - slant) <= Math.abs(alongZ - slant) : Math.abs(alongX) <= SLANT;
        // Try both lines of blocks before turning a corner.
        for (int i = 0; i < (both ? 4 : 1); i++) {
            boolean x = first == (i % 2 == 0);
            double lies = x ? alongX : alongZ;
            if (!seat(r, s, x, lies, dx, dz, least, !both || i >= 2)) continue;
            // What the lines of blocks do not allow the rim is left to the lower edge.
            tilt = slant - Math.clamp(lies, -1, 1);
            return true;
        }
        return false;
    }

    private static double lane(RiverTable table, int s, double at) {
        int i = Math.clamp(table.start[s] + (int) (at / ROW), table.start[s], table.start[s + 1] - 1);
        return table.deepAt[i] * RiverTable.DEEP_AT_SHARE;
    }

    // A flat and broad river spreads its block of fall over a long shallow. Coarse gravel stands steeper than sand. The mean leaves the
    // uneven edge its room on either side, within what running water allows.
    private static double length(double slope, int grain, double width) {
        double loose = grain == ColumnClass.GRAIN_COARSE_GRAVEL ? .8 : grain == ColumnClass.GRAIN_GRAVEL_SAND ? .9 : 1;
        return SHORTEST + .5 + 2 * loose * Math.min(1, .6 + .01 * width) / (1 + 24 * Math.max(0, slope));
    }

    private double approach() {
        return Math.clamp(2 * half, SHORTEST_APPROACH, LONGEST_APPROACH);
    }

    private boolean seat(FluvialReader r, int s, boolean onX, double lies, double dx, double dz, double least, boolean corner) {
        this.onX = onX;
        turned = false;
        sign = (onX ? dx : dz) > 0 ? 1 : -1;
        turnSign = (onX ? dz : dx) > 0 ? 1 : -1;
        // Everything up to the end of the gravel stays above the stored drop, also where a bank lies farther out.
        double last = lip - 1 - LONGEST - play * Math.abs(lies), side = lies < 0 ? -half : half;
        if (last <= least) return false;
        point(r, s, last, side);
        rim = (int) Math.round(onX ? x : z);
        turn = (int) Math.round(onX ? z : x);
        aslant = Math.abs(lies) > .05;
        // The first station from which on the whole river lies above the rim, up to a bend that can swing back over it.
        head = last;
        for (double at = last; at > least && at > head - bank(r, s, head) - ROW; at--) if (over(r, s, at) > 0) head = at - 1;
        double over = over(r, s, Math.max(least, head));
        // A rim that follows a bend for longer than it takes to cross the river leaves a strip of low water beside the pool.
        if (over < 1 && last - head > 1.3 * (half + bank(r, s, head)) * Math.abs(lies) + 2 * ROW) return false;
        if (over >= 1) {
            // The rim is the last whole block of the pool. A shorter run can still cross on one line.
            head = least;
            rim += (int) Math.floor(over) * sign;
            double reach = bank(r, s, lip);
            if (Math.min(beyondRim(r, s, lip, -reach), beyondRim(r, s, lip, reach)) < SHORTEST) {
                if (!corner || Math.abs(onX ? dz : dx) < .05) return false;
                // Each arm keeps its own bank of the first section in the pool. The normal through the
                // middle of the river can put the other arm inside that section on a short diagonal.
                double bank = bank(r, s, least);
                double across = Math.max(beyondTurn(r, s, least, -bank), beyondTurn(r, s, least, bank));
                turn += (int) Math.floor(across) * turnSign;
                turned = true;
            }
        }
        // Where a river narrows, the blocks along its banks keep the station of the wide part above. All of that lies above the rim here,
        // so that any block behind the rim belongs to the gravel or to the water below it.
        head = Math.max(least, head - bank(r, s, head) - ROW);
        // Only stations from head through lip can run. RiverSection takes their grain
        // from the nearest row of the bed, even where the water borrows another station.
        if (r.rp.gradedFills) {
            var table = r.v.table;
            int start = table.start[s], lastRow = start + (int) Math.round(lip / ROW);
            for (int i = start + (int) Math.round(head / ROW); i <= lastRow; i++) {
                if (!loose(table, i)) return false;
            }
        }
        // A river that bends back over the line would fill and empty twice. The bank must first reach
        // a block of running water. A fraction of a block past the rim still has no gravel on it.
        for (int k = -2; k <= 2; k++) {
            boolean left = false;
            for (double at = head; ; at = Math.min(lip, at + 3)) {
                point(r, s, at, .5 * k * bank(r, s, at));
                boolean out = beyond(x, z) >= 1;
                if (left && !out) return false;
                left = out;
                if (at >= lip) break;
            }
            if (!left) return false;
        }
        return true;
    }

    // From the middle line to the farthest place the water of this station can reach.
    private static double bank(FluvialReader r, int s, double at) {
        int q = StepFront.incoming(r, s, at);
        double width = RiverSection.width(r.v, q, RiverEdges.fraction(r, q, at));
        return .5 * width + RiverEdges.play(r, q, width);
    }

    // How far the farther one of both banks lies behind the rim at this station, in blocks. Outside a bend a whole fan of blocks has
    // the station of its vertex. Its middle stands out farther than the two ends.
    private double over(FluvialReader r, int s, double at) {
        double bank = bank(r, s, at), over = Math.max(beyondRim(r, s, at, -bank), beyondRim(r, s, at, bank));
        ChannelVectors v = r.v;
        int q = RiverEdges.segment(r, s, at), p = q - 1;
        if (p < v.start[s] || r.arcAt[q] <= at - 1) return over;
        while (p > v.start[s] && r.arcAt[p] == r.arcAt[q]) p--;
        double in = r.arcAt[q] - r.arcAt[p], out = r.arcAt[q + 1] - r.arcAt[q];
        if (in <= 0 || out <= 0) return over;
        double dx = (v.x[q] - (double) v.x[p]) / in + (v.x[q + 1] - (double) v.x[q]) / out;
        double dz = (v.z[q] - (double) v.z[p]) / in + (v.z[q + 1] - (double) v.z[q]) / out, length = Math.sqrt(dx * dx + dz * dz);
        if (length <= 0) return over;
        double middle = sign * ((onX ? v.x[q] : v.z[q]) - rim), swing = bank * Math.abs(onX ? dz : dx) / length;
        return Math.max(over, middle + swing);
    }

    private double beyondRim(FluvialReader r, int s, double at, double across) {
        point(r, s, at, across);
        return sign * ((onX ? x : z) - rim);
    }

    private double beyondTurn(FluvialReader r, int s, double at, double across) {
        point(r, s, at, across);
        return turnSign * ((onX ? z : x) - turn);
    }

    private void point(FluvialReader r, int s, double at, double across) {
        ChannelVectors v = r.v;
        int q = RiverEdges.segment(r, s, at);
        double span = r.arcAt[q + 1] - r.arcAt[q];
        if (span <= 0) {
            x = v.x[q];
            z = v.z[q];
            return;
        }
        double dx = (v.x[q + 1] - (double) v.x[q]) / span, dz = (v.z[q + 1] - (double) v.z[q]) / span, in = at - r.arcAt[q];
        x = v.x[q] + in * dx - across * dz;
        z = v.z[q] + in * dz + across * dx;
    }

    // Blocks the water has to run from the pool to this place, 0 within it.
    private double beyond(double x, double z) {
        double out = Math.max(0, sign * ((onX ? x : z) - rim));
        return turned ? out + Math.max(0, turnSign * ((onX ? z : x) - turn)) : out;
    }

    // Past the lower end of a slanting rim the bank stands between this place and the pool, and the water comes from the side.
    private double detour(int x, int z) {
        if (turned || !aslant) return 0;
        return Math.max(0, turnSign * ((onX ? z : x) - turn) + .5 * play);
    }

    private double within(int x, int z) {
        double in = sign * (rim - (onX ? x : z));
        return turned ? Math.min(in, turnSign * (turn - (onX ? z : x))) : in;
    }

    /**
     * Shapes a column of a marked row. The lower water beyond the gravel takes its level from just behind the drop.
     *
     * @return {@link #RUN}, {@link #BED} or 0
     */
    static int move(FluvialReader r, int s, int i, byte tag, double across, int x, int z, BlockSample out) {
        Riffle riffle = at(r, s, i, tag, out);
        double[] arc = r.arcAt;
        int q = out.waterSegment;
        double base = arc[q] + out.waterParameter * (arc[q + 1] - arc[q]);
        int beyond = base < riffle.head ? 0 : (int) riffle.beyond(x, z);
        riffle.feeds = false;
        riffle.depth = 1;
        if (beyond == 0) {
            if (base > riffle.lip) return 0;
            double in = Math.max(Math.max(0, riffle.within(x, z)), riffle.head - base);
            riffle.feeds = in < 4;
            double share = (in + riffle.rough(x, z) * Math.min(.3 * riffle.approach(), .8 * in)) / riffle.approach();
            riffle.depth = 1 + WidthLaw.MAX_DEPTH_BLOCKS * share * (.2 + .8 * share);
            return BED;
        }
        // The gravel is a surface that falls gently away below its rim and is as uneven as the bed. It ends where the
        // lower water covers it: sooner on the side to which the next pool leans, unless the rim lies that way already.
        int gravel = (int) Math.clamp(riffle.run + riffle.tilt * Math.clamp(across / riffle.half, -1, 1) + riffle.ragged(x, z), SHORTEST, LONGEST);
        if (base <= riffle.lip) {
            if (beyond <= gravel && beyond + riffle.detour(x, z) <= LONGEST) {
                riffle.runX = x;
                riffle.runZ = z;
                return RUN;
            }
            double next = riffle.lip + .5;
            while (arc[q + 1] < next) q++;
            out.waterSegment = q;
            out.waterParameter = RiverEdges.fraction(r, q, next);
        }
        double lee = Math.max(0, beyond - gravel);
        riffle.depth = 1 + .3 * lee + .02 * lee * lee;
        return BED;
    }

    // The bed's own unevenness: shoals as wide as a quarter of the river, and small ones of a few blocks.
    private double rough(int x, int z) {
        double wide = wide();
        return 2 * ValueNoise.at(seed, x / wide, z / wide) + ValueNoise.at(seed + 1, x / SMALL, z / SMALL) - 1.5;
    }

    // The same two sizes along the rim, so that the gravel ends once on every line that leaves it and holds no hole.
    private double ragged(int x, int z) {
        boolean lane = onX == (sign * ((onX ? x : z) - rim) > 0);
        int at = lane ? z : x;
        return 5.2 * ValueNoise.along(seed, at / wide()) + 5.7 * ValueNoise.along(seed + 1, at / SMALL) - 5.45;
    }

    private double wide() {
        return Math.clamp(half * .5, 5, 12);
    }

    /** The riffle to which this column belongs as gravel, or null. The sample has just been asked for the column. */
    static Riffle under(FluvialReader r, int x, int z, BlockSample out) {
        Riffle riffle = out.sill == null ? null : out.sill.riffle;
        return riffle != null && riffle.owner == r.identity && riffle.runX == x && riffle.runZ == z ? riffle : null;
    }

    /** Whether a place near the gravel lies on its side of the rim. */
    boolean past(int x, int z) { return beyond(x, z) > 0; }

    /** How deep the bed of the last column may lie under its water, in blocks. */
    double depth() { return depth; }

    /** Whether the last column is one of those the running water comes from. */
    boolean feeds() { return feeds; }

    /** The bed of a column with one block of water, whatever the rounding on its way into the world. */
    static double shallow(double water) {
        return Math.floor(water) - .5;
    }
}
