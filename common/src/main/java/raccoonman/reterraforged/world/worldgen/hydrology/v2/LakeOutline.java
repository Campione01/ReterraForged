package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;

import raccoonman.reterraforged.world.worldgen.hydrology.rill.RillPlan;

/**
 * The shore of a lake in a new landmass. The lattice says which lake a place belongs to, and the ground of each column says whether
 * it is under the level. A smooth line through the lattice only holds the water where the ground does not.
 * <p>
 * Three values of a column, all smooth and all from stored nodes and rivers alone: {@link #out}, its distance in blocks beyond that
 * line, {@link #room}, how far the ground may take the lake back from it, and {@link #wide}, how far it may lead the lake on. No
 * answer needs the ground of a neighbour, so a point, a tile and any order of reading agree.
 */
final class LakeOutline {
    /** Beside a river or another lake the line itself is the shore, and {@link LakeBasin} parts the two waters. Blocks. */
    static final int GUARD = 28;
    static final int RILL = 8;
    /** Beyond the guard the ground gains its word over this many lattice steps, as the room does that it gets. */
    private static final int FADE_STEPS = 2;
    /** The held bank keeps the full level this far beyond the last place that can be water. Both values change by less in a step. */
    private static final double HELD = 3;
    /** The filters leave open water alone from here on, and with it nearly all the drops that would start there. */
    private static final double SHAPED = 24;
    private static final double FADE = 12;
    /** Part of its own depth by which they may deepen a floor. */
    private static final double DUG = 0.2;
    /** They leave a hollow alone this close to the bank of a river. Blocks. */
    private static final double BESIDE = 8;

    private static final int ROW = 32, CELLS = ROW * ROW;
    private static final int SAMPLES = 6;
    /** Lattice steps from the line at which a dry node still belongs to its shore. */
    private static final double ROOM = 7 / 6.0;
    /** Surveyed relief in blocks. The first block belongs to the shore, and a higher cliff has no more say after twelve more. */
    private static final double RELIEF = 1, RISE = 12;
    /** Blocks that stay dry before water on another block. Three are solid, a fourth may be part of the curve. */
    private static final double PART = 5;
    // The averages have the profile of a bell. Take its distance from the logistic curve, which has no end.
    private static final double SPREAD = 0.47, NODE_SPREAD = 0.34, NODE_SHARE = Math.log(0.7 / 0.3);
    private static final double LEAST = 1e-6;
    private static final int SQUARES = 16;
    /** One outline with all its squares. The lists of a square may hold 512 numbers, those of a river, a brook and two lakes together. */
    static final long BYTES = 208 + 4 * AdaptiveLeaves.arrayBytes(4L * CELLS) + 2 * AdaptiveLeaves.arrayBytes(4L * Double.BYTES)
        + AdaptiveLeaves.arrayBytes(8L * SQUARES) + SQUARES * (104 + AdaptiveLeaves.arrayBytes(4L * 512));

    /** Blocks beyond the smooth line, negative in the lake. */
    double out;
    /** Within the line. Nothing beside other water, where the lake must not lose what joins it to its rivers. */
    double room;
    /**
     * Beyond the line. A hollow belongs to the lake up to its own rim, and water on the same block is no other water. Only what
     * stands on another block needs ground between.
     */
    double wide;
    /** 0 beside other water, 1 where the ground has all its word. */
    double open;
    int lake;
    double level;
    /** Beside other water. No ground takes a column within the line, and {@link LakeBasin} parts the waters beyond it. */
    boolean guarded;
    /** In the bay through which the lake meets one of its rivers. No ground and no bank may close it. */
    boolean mouth;
    /** In such a bay and right beside the first or last point of the river. */
    boolean tip;
    /** From the terrain of the column to the ground that its shore goes by. Blocks, see {@link #hill}. */
    private double change;
    /** Share of the shore around that has a hill's own ground. */
    private double calm;
    /** Share that has neither a rim with lower land behind it nor high surveyed ground under the proposed extension. */
    private double shut;
    /** All 36 nodes around the column belong to one lake. */
    private boolean whole;

    /** Blocks to a river or another lake, before the brooks and with them. */
    private double clear, gap;
    /** Blocks to a river or a lake that stands on another block. */
    private double apart;
    /** Share of the last floor that {@link #sunk} gave to the ground. */
    private double bare;

    // The column of the last question. First comes its line, the rest only when it is asked for.
    private int atX, atZ;
    private boolean placed, measured;
    private RillPlan asked;
    private Object reader;
    private final int[] shareKey = new int[CELLS], coverKey = new int[CELLS];
    private final float[] shares = new float[CELLS], covers = new float[CELLS];
    private final Near[] near = new Near[SQUARES];
    private final double[] a = new double[4], b = new double[4];

    static boolean on(ReadParameters rp) {
        return rp.gradedFills && rp.lakeEnds && rp.softWaters;
    }

    /** Whether a lake node lies in the four by four nodes of the column or in the ring around them. */
    private static boolean near(StoredForm.Tile t, int first, int flags) {
        if (t.lake == null) return false;
        if ((flags & StoredForm.LAKE) != 0) return true;
        int start = first - StoredForm.EDGE - 1;
        for (int i = 0; i < 6; i++) {
            int edge = start + i * StoredForm.EDGE;
            if ((t.lake[start + i] | t.lake[start + 5 * StoredForm.EDGE + i] | t.lake[edge] | t.lake[edge + 5]) != 0) return true;
        }
        return false;
    }

    /**
     * The outline at a column near a lake, or null elsewhere. For a landmass that {@link #on} accepts. The result belongs to the
     * sample and holds until its next question.
     *
     * @param first index in the tile of the first of the column's four by four nodes
     * @param flags union of their flags
     * @param rills the prepared brooks, null where they are not known. They end at the line and keep the edge there
     */
    static LakeOutline at(FluvialReader r, StoredForm.Tile t, int first, int flags, int x, int z, RillPlan rills, BlockSample sample) {
        LakeOutline line = line(r, t, first, flags, x, z, sample);
        if (line != null) line.measure(r, t, first, x, z, rills);
        return line;
    }

    private static LakeOutline line(FluvialReader r, StoredForm.Tile t, int first, int flags, int x, int z, BlockSample sample) {
        if (!near(t, first, flags)) return null;
        var line = sample.outline;
        if (line == null) sample.outline = line = new LakeOutline();
        return line.place(r, t, first, x, z) ? line : null;
    }

    /** As above for a column of which only the place is known. */
    static LakeOutline at(FluvialReader r, StoredForm.Tile hint, int x, int z, RillPlan rills, BlockSample sample) {
        return find(r, hint, x, z, rills, sample, true);
    }

    /** The line alone, with {@link #out}, the lake and its level. A square beside other water asks for nothing else. */
    static LakeOutline line(FluvialReader r, StoredForm.Tile hint, int x, int z, BlockSample sample) {
        return find(r, hint, x, z, null, sample, false);
    }

    private static LakeOutline find(FluvialReader r, StoredForm.Tile hint, int x, int z, RillPlan rills, BlockSample sample, boolean all) {
        int i = (int) Math.floor((x - r.h.originX) * r.invSpacing), j = (int) Math.floor((z - r.h.originZ) * r.invSpacing);
        if (i < 0 || j < 0 || i >= r.h.width || j >= r.h.height) return null;
        int tx = i / StoredForm.TILE, tz = j / StoredForm.TILE;
        var t = hint != null && hint.tx == tx && hint.tz == tz ? hint : r.tiles.tile(tx, tz);
        if (t == null || t.lake == null) return null;
        int first = (j % StoredForm.TILE + StoredForm.APRON_LO - 1) * StoredForm.EDGE + i % StoredForm.TILE + StoredForm.APRON_LO - 1;
        int flags = RasterStencil.footprintFlags(t.flags, first, sample);
        return all ? at(r, t, first, flags, x, z, rills, sample) : line(r, t, first, flags, x, z, sample);
    }

    /**
     * The bed of a river near its end in a lake with the channels of other rivers that end there and run on across it.
     *
     * @param stream the river itself
     */
    static double crossed(FluvialReader r, BlockSample sample, int x, int z, int stream, double level, double bed) {
        var line = sample.outline;
        if (line == null) sample.outline = line = new LakeOutline();
        line.bind(r);
        return LakeInflow.crossed(r, line.square(r, x, z).inflows, stream, level, x, z, bed);
    }

    private void bind(FluvialReader r) {
        if (reader == r.identity) return;
        Arrays.fill(shareKey, 0);
        Arrays.fill(coverKey, 0);
        for (var square : near) if (square != null) square.forget();
        reader = r.identity;
        placed = measured = false;
        asked = null;
    }

    private boolean place(FluvialReader r, StoredForm.Tile t, int first, int x, int z) {
        bind(r);
        if (placed && atX == x && atZ == z) return true;
        placed = measured = false;
        if (!line(r, t, first, x, z)) return false;
        atX = x;
        atZ = z;
        placed = true;
        return true;
    }

    // A tile asks each column twice before its filters, for the lock without the brooks and for the decision with them.
    private void measure(FluvialReader r, StoredForm.Tile t, int first, int x, int z, RillPlan rills) {
        if (measured && asked == rills) return;
        Near around = square(r, x, z);
        if (!measured) {
            hill(r, t, first, x, z);
            clear = around.gap(r, x, z, lake);
            apart = around.foreign;
            measured = true;
        }
        around.foreign = apart;
        gap = rills == null ? clear : around.brook(rills, clear, x, z, (int) Math.floor(level));
        guarded = gap <= GUARD;
        open = Planform.smooth((gap - GUARD) / fade(r));
        room = most(r) * calm * open;
        wide = Math.min(most(r) * shut, Math.max(0, around.foreign - PART));
        asked = rills;
    }

    /** Blocks beyond the line from which no ground leads the lake on. */
    static double most(FluvialReader r) {
        return ROOM * r.h.spacing;
    }

    /** Whether the last question was for this column, with all that it asks for. */
    boolean at(int x, int z) {
        return measured && atX == x && atZ == z;
    }

    private static int fade(FluvialReader r) {
        return (int) Math.ceil(FADE_STEPS * r.h.spacing);
    }

    /** Blocks from the bank of a river beyond which its place no longer matters to a lake. */
    static int reach(FluvialReader r) {
        return GUARD + fade(r);
    }

    private boolean line(FluvialReader r, StoredForm.Tile t, int first, int x, int z) {
        if (!smooth(r, t, first, x, z)) return false;
        var around = whole ? null : square(r, x, z);
        double bay = whole ? Double.POSITIVE_INFINITY : around.mouth(lake, x, z);
        mouth = bay < 0;
        tip = mouth && around.tip(lake, x, z);
        double both = LakeMouth.ROUND - Math.abs(out - bay);
        out = Math.min(out, bay);
        if (both > 0) out -= both * both / (4 * LakeMouth.ROUND);
        return true;
    }

    private boolean smooth(FluvialReader r, StoredForm.Tile t, int first, int x, int z) {
        double u = (x - r.h.originX) * r.invSpacing, v = (z - r.h.originZ) * r.invSpacing;
        int i = (int) Math.floor(u), j = (int) Math.floor(v);
        double fu = u - i, fv = v - j;
        if (!nearest(r, t, first, fu, fv)) return false;
        if (whole) {
            // Open water, every square is full.
            out = distance(1) * SPREAD * r.h.spacing;
            return true;
        }
        double share = LakeColumns.contourShare(r, lake);
        out = 0;
        if (share < 1) {
            CubicBSpline.weights(fu, a);
            CubicBSpline.weights(fv, b);
            out = nodeLine(t, first) * r.h.spacing;
        }
        if (share > 0) {
            // The squares of the lattice have their middle half a step from the nodes.
            int p = (int) Math.floor(u - 0.5), q = (int) Math.floor(v - 0.5);
            CubicBSpline.weights(u - 0.5 - p, a);
            CubicBSpline.weights(v - 0.5 - q, b);
            double cover = 0;
            for (int m = 0; m < 4; m++) {
                double row = 0;
                for (int n = 0; n < 4; n++) row += a[n] * cover(r, t, p - 1 + n, q - 1 + m);
                cover += b[m] * row;
            }
            out += share * (distance(cover) * SPREAD * r.h.spacing - out);
        }
        return true;
    }

    private static double distance(double cover) {
        double c = Math.clamp(cover, LEAST, 1 - LEAST);
        return Math.log((1 - c) / c);
    }

    // The lake of the closest node. Its number decides nothing but the level, so any order of equals will do.
    private boolean nearest(FluvialReader r, StoredForm.Tile t, int first, double fu, double fv) {
        lake = -1;
        double best = Double.POSITIVE_INFINITY;
        int one = t.lake[first];
        whole = one != 0;
        for (int m = -1; m <= 4; m++) {
            int row = first + m * StoredForm.EDGE;
            for (int n = -1; n <= 4; n++) {
                int id = t.lake[row + n];
                whole &= id == one;
                if (id == 0 || (t.flags[row + n] & StoredForm.LAKE) == 0) continue;
                double du = n - 1 - fu, dv = m - 1 - fv, d = du * du + dv * dv;
                if (d < best && !Float.isNaN(r.v.lakeLevel[id - 1])) {
                    best = d;
                    lake = id - 1;
                }
            }
        }
        if (lake < 0) return false;
        level = r.v.lakeLevel[lake];
        return true;
    }

    /**
     * What the shore has to know of the land around the column. Each dry node gives the height of its hill. Where the solve planed a
     * hillside flush with the water, no column there can say where the lake ends, but the hill before the cut can. And a node that it
     * kept dry stands over the water by a stored step at least, or the lake would cross the rim and end at a bank of its own.
     */
    private void hill(FluvialReader r, StoredForm.Tile t, int first, int x, int z) {
        if (whole) {
            // No dry node has a say.
            calm = shut = 1;
            change = 0;
            return;
        }
        double u = (x - r.h.originX) * r.invSpacing, v = (z - r.h.originZ) * r.invSpacing;
        double fu = u - Math.floor(u), fv = v - Math.floor(v);
        CubicBSpline.weights(fu, a);
        CubicBSpline.weights(fv, b);
        double sum = 0, lift = 0, weight = 0.01, held = weight, kept = weight, rise = 0;
        for (int m = 0; m < 4; m++) {
            for (int n = 0; n < 4; n++) {
                int e = first + m * StoredForm.EDGE + n;
                double w = a[n] * b[m];
                // A crack below the level before filtering need not be a hollow in the solved surface.
                // Bound each node's influence before averaging so a cliff cannot close a bay at its foot.
                rise += w * Math.clamp(t.zFinal[e] * StoredForm.Z_QUANTUM - level - RELIEF, 0, RISE);
                if ((t.flags[e] & StoredForm.LAKE) != 0) {
                    sum += w * t.dz[e];
                    continue;
                }
                int planed = Math.min(0, t.dz[e]);
                double over = over(t, e);
                sum += w * (t.dz[e] - planed);
                lift += w * Math.max(0, StoredForm.Z_QUANTUM - over);
                weight += w;
                // Ground that the solve has laid has no slope to follow, and land that falls away behind the rim leads nowhere.
                boolean laid = (t.flags[e] & (StoredForm.FILLED | StoredForm.FLOODPLAIN)) != 0;
                double own = !laid ? stands(over) : planed < 0 ? Planform.smooth((over - 0.25) / 0.75) : 0;
                held += w * own;
                kept += w * Math.min(own, stands(behind(t, e)));
            }
        }
        calm = held / weight;
        // At a node the next row has weight 1/6. Leave a bay its full reach there, and none a row up the cliff.
        // The cubic transfers at most 3/4 of the weight per lattice step along either axis. Across the middle
        // 2/3, with smooth's slope at most 3/2, this changes wide by at most ROOM * 3/4 * 3/2 * 3/2 < 2 per block.
        shut = Math.min(kept / weight, Planform.smooth((5.0 / 6 - rise / RISE) * 1.5));
        int across = fu < 0.5 ? 1 : 2, down = fv < 0.5 ? 1 : 2;
        change = RasterStencil.change(sum,
            RasterStencil.support(r.rp, t, first + down * StoredForm.EDGE + across, fu + 1 - across, fv + 1 - down)) + lift;
    }

    /** How far the hill of a dry node stood over the water before the solve cut into it. Blocks. */
    private double over(StoredForm.Tile t, int e) {
        return t.zFinal[e] * StoredForm.Z_QUANTUM - Math.min(0, t.dz[e]) * StoredForm.DZ_QUANTUM - level;
    }

    private static double stands(double over) {
        return Planform.smooth(2 * over + 1);
    }

    /** As {@link #over} for the lowest dry node right beside a node. */
    private double behind(StoredForm.Tile t, int e) {
        double least = Double.POSITIVE_INFINITY;
        for (int row = e - StoredForm.EDGE - 1; row <= e + StoredForm.EDGE - 1; row += StoredForm.EDGE) {
            for (int p = row; p < row + 3; p++) if ((t.flags[p] & StoredForm.LAKE) == 0) least = Math.min(least, over(t, p));
        }
        return least;
    }

    // A pond of a few nodes would shrink under the broad average. Go round its nodes instead, a lone one included.
    private double nodeLine(StoredForm.Tile t, int first) {
        double sum = 0;
        for (int m = 0; m < 4; m++) {
            for (int n = 0; n < 4; n++) {
                if ((t.flags[first + m * StoredForm.EDGE + n] & StoredForm.LAKE) != 0) sum += a[n] * b[m];
            }
        }
        return NODE_SPREAD * (distance(sum) - NODE_SHARE);
    }

    // On a flat shore the squares either side count too, as a terrace of two steps would print through one average.
    private double cover(FluvialReader r, StoredForm.Tile hint, int i, int j) {
        int slot = (j & ROW - 1) * ROW + (i & ROW - 1), key = key(r, i, j);
        if (coverKey[slot] == key) return covers[slot];
        double own = share(r, i, j);
        int x = (int) Math.floor(r.h.originX + (i + 0.5) * r.h.spacing), z = (int) Math.floor(r.h.originZ + (j + 0.5) * r.h.spacing);
        double flat = LakeColumns.flatShore(r, hint, x, z);
        if (flat > 0) {
            double sum = 0;
            for (int m = -1; m <= 1; m++) {
                for (int n = -1; n <= 1; n++) sum += (2 - Math.abs(m)) * (2 - Math.abs(n)) * share(r, i + n, j + m);
            }
            own += flat * (sum / 16 - own);
        }
        coverKey[slot] = key;
        covers[slot] = (float) own;
        return covers[slot];
    }

    /** Wet share of the lattice square whose first node is (i, j), as the planes through its four nodes have it. */
    private double share(FluvialReader r, int i, int j) {
        if (i < 0 || j < 0 || i + 1 >= r.h.width || j + 1 >= r.h.height) return 0;
        int slot = (j & ROW - 1) * ROW + (i & ROW - 1), key = key(r, i, j);
        if (shareKey[slot] == key) return shares[slot];
        double share = 0;
        var t = r.tiles.tile(i / StoredForm.TILE, j / StoredForm.TILE);
        if (t != null && t.lake != null) {
            int e = (j % StoredForm.TILE + StoredForm.APRON_LO) * StoredForm.EDGE + i % StoredForm.TILE + StoredForm.APRON_LO;
            int p = t.lake[e], q = t.lake[e + 1], s = t.lake[e + StoredForm.EDGE], w = t.lake[e + StoredForm.EDGE + 1];
            if (p != 0 && p == q && p == s && p == w) share = 1;
            else if ((p | q | s | w) != 0) {
                int wet = 0;
                for (int m = 0; m < SAMPLES; m++) {
                    for (int n = 0; n < SAMPLES; n++) {
                        if (LakeColumns.lakeWet(r, t, e, (n + 0.5) / SAMPLES, (m + 0.5) / SAMPLES) >= 0) wet++;
                    }
                }
                share = wet / (double) (SAMPLES * SAMPLES);
            }
        }
        shareKey[slot] = key;
        shares[slot] = (float) share;
        return shares[slot];
    }

    // A square beyond the lattice has a key as well. Its share is zero.
    private static int key(FluvialReader r, int i, int j) {
        return (j + 4) * (r.h.width + 8) + i + 5;
    }

    /** Whether the ground has the word here. Elsewhere the smooth line decides. */
    private boolean free() {
        return !guarded && !mouth && (out < 0 ? -out < room : beyond());
    }

    /** Whether the column lies beyond the line and is lake if its ground lies under the water. */
    boolean beyond() {
        return out >= 0 && out < wide;
    }

    /** Whether the ground leads the lake on here, so far beyond its nodes that they alone would not show it, or its bank stands here. */
    boolean led(ReadParameters rp) {
        return wide > 0 && bank(rp) > Double.NEGATIVE_INFINITY;
    }

    /** Whether the column is water. A tile brings the decision that it made before its height filters. */
    boolean wet(FluvialReader r, int x, int z, double base, FilterMark.Divides source) {
        return free() ? under(r, x, z, base, source) : out < 0;
    }

    /** As {@link #wet} where the ground has the word. */
    boolean under(FluvialReader r, int x, int z, double base, FilterMark.Divides source) {
        var mark = source instanceof FilterMark.Divide known ? known
            : FilterMark.needsIncoming(r, x, z) ? source.at(x, z, level - change) : FilterMark.Divide.NONE;
        if (mark == FilterMark.Divide.NONE) mark = word(base);
        return mark == FilterMark.Divide.WET;
    }

    /** The word of the ground on the terrain before the filters, NONE where it has none. */
    FilterMark.Divide divide(double base) {
        return free() ? word(base) : FilterMark.Divide.NONE;
    }

    /** As {@link #divide} where the ground has the word. */
    FilterMark.Divide word(double base) {
        return FilterMark.Divide.on(base, level - change);
    }

    /** Blocks from the last place that the survey keeps dry, or -1 in open water. */
    double depth() {
        double d = room - out;
        return d >= 11 ? -1 : Math.max(0, d);
    }

    /**
     * Ground as far as a floor takes the work of the height filters. They wear a hill down by blocks, but the edge of the water was found
     * before them and would become a wall. So they may dig by a part of the depth only, nothing at the edge itself. All their work ends
     * before the open water that they leave alone.
     */
    private double worked(double before, double change) {
        return before + Math.max(change, -DUG * Math.max(0, level - before)) * Planform.smooth((out + SHAPED) / FADE);
    }

    /**
     * The floor under a wet column. It is the ground, a block under the water at least. Before a bank that had to be raised the
     * floor comes up to it, and near a river it becomes the surveyed floor.
     *
     * @param filtered blocks by which the height filters have raised the ground, 0 where none ran
     */
    double floor(FluvialReader r, int x, int z, double ground, double filtered, double planned) {
        double top = level - r.rp.edgeDepth, before = ground - filtered, own = filtered == 0 ? ground : worked(before, filtered);
        double bed = Math.min(own, top);
        if (open < 1) {
            double survey = Double.isFinite(planned) ? Math.min(planned, top) : top;
            bed = survey + open * (bed - survey);
        }
        bed = graded(r, x, z, depth(), Math.min(entered(r, x, z, lake, bed), top));
        bare = 0;
        // Beside other water the floor goes by the ground before the filters, as they are kept out of the lake there.
        return open < 1 ? sunk(r, x, z, lake, bed, before + open * (own - before)) : bed;
    }

    /** The bed brought up to a bank that lies d blocks away, or the bed itself for a negative d. */
    private double graded(FluvialReader r, int x, int z, double d, double bed) {
        if (d < 0) return bed;
        double floor = LakeBasin.grade(d, level, bed);
        double slope = LakeBasin.descent(d, level, bed, floor);
        return slope == floor ? floor : floor + (slope - floor) * LakeEnds.shelfRoom(r, x, z, level);
    }

    /**
     * The floor near other water, which comes up to a bank on the line. Over ground that lies lower the lake runs on, and only the
     * bank at the end of its way is left. The sand before a river lies on that ground as on any other.
     *
     * @param lake the lake that the floor belongs to
     */
    double sunk(FluvialReader r, int x, int z, int lake, double floor, double ground) {
        bare = 0;
        // A lake that other water holds to its line keeps the floor that it has.
        double share = Planform.smooth((out + SHAPED) / FADE) * Planform.smooth(wide / HELD);
        if (share == 0 || ground >= floor) return floor;
        double d = wide - out;
        double low = graded(r, x, z, d >= 11 ? -1 : d, entered(r, x, z, lake, ground));
        double bed = Math.min(floor, floor + share * (low - floor));
        bare = Planform.smooth(floor - bed);
        return bed;
    }

    /** Share of its relief that a floor keeps which the ground has lowered. The ground brings its own. */
    double loose() {
        return 1 - bare;
    }

    /** The floor of a lake at a column with the ends of the rivers that enter it. The square around the column is known. */
    double entered(FluvialReader r, int x, int z, int lake, double bed) {
        return LakeInflow.floor(square(r, x, z).inflows, lake, x, z, bed);
    }

    /** Share of its relief that the loose floor has here. It grows from nothing at the bank of a river. */
    double away() {
        return Planform.smooth(gap / GUARD);
    }

    /** Lowest ground of a dry column beside the water, or negative infinity out of its reach. */
    double bank(ReadParameters rp) {
        double beyond = out - wide - HELD;
        return beyond >= rp.lakeShoreReach ? Double.NEGATIVE_INFINITY : level - rp.lakeShoreFall * Math.max(0, beyond);
    }

    /** Whether a column on the held bank can stand at the water itself. */
    boolean beside() {
        return out < wide + 1;
    }

    /**
     * Whether the height filters run on the floor here as on the hill beside it. Farther out nobody sees their work. In a hollow beside
     * other water the parting of the two can still make the column dry, and then it has to be worn like the land around.
     */
    boolean shaped() {
        return guarded ? beyond() && gap > BESIDE : out > -SHAPED;
    }

    /** By how much high ground stands back from water that it could not keep out. */
    double cut(double ground, ReadParameters rp) {
        return DryBankCut.contact(ground, level, Math.max(0, out + room - 1), rp.lakeShoreReach, rp.sideWallSlope);
    }

    boolean canCut(double ground) {
        double height = ground - level;
        return height > 3 && height > out;
    }

    /** Room permits the shore to retreat. It is not a distance from the water. */
    double bankCut(FluvialReader r, StoredForm.Tile tile, int first, double u, double v, double ground, BlockSample point) {
        if (!canCut(ground) || point.entrenched >= 0 || point.terraceLevel != 0) return 0;
        if (point.basinCell >= 0 && LakeSpill.protectedBank(r, point, level)) return 0;

        double height = ground - level;
        double grade = dryGrade(tile, first, u, v) * r.invSpacing;
        if (grade >= 1.5) return 0;
        double cut = LakeBank.lowering(lake, atX, atZ, grade, height, out, 0, Double.POSITIVE_INFINITY);
        double share = Planform.smooth((height - 3) / 3) * Planform.smooth((1.5 - grade) * 4);
        return share * Math.max(0, Math.min(cut, height - Math.max(1, out)));
    }

    // Derivative of the terrain spline. Count only differences between two dry nodes:
    // a drop into the basin, however deep, is no evidence of a cliff on land.
    private double dryGrade(StoredForm.Tile tile, int first, double u, double v) {
        CubicBSpline.weights(u, a);
        CubicBSpline.weights(v, b);
        double dx = 0, dz = 0;
        for (int i = 0; i < 4; i++) {
            dx += b[i] * slope(tile, first + i * StoredForm.EDGE, 1, u);
            dz += a[i] * slope(tile, first + i, StoredForm.EDGE, v);
        }
        return Math.sqrt(dx * dx + dz * dz);
    }

    private static double slope(StoredForm.Tile tile, int start, int step, double t) {
        double left = 0.5 * (1 - t) * (1 - t), right = 0.5 * t * t;
        return left * rise(tile, start, step) + (1 - left - right) * rise(tile, start + step, step)
            + right * rise(tile, start + 2 * step, step);
    }

    private static double rise(StoredForm.Tile tile, int i, int step) {
        if (((tile.flags[i] | tile.flags[i + step]) & StoredForm.LAKE) != 0) return 0;
        return original(tile, i + step) - original(tile, i);
    }

    private static double original(StoredForm.Tile tile, int index) {
        return tile.zFinal[index] * StoredForm.Z_QUANTUM - tile.dz[index] * StoredForm.DZ_QUANTUM;
    }

    private Near square(FluvialReader r, int x, int z) {
        int slot = x >> 5 & SQUARES - 1;
        Near n = near[slot];
        if (n == null) near[slot] = n = new Near();
        if (!n.known || n.x != x >> 5 || n.z != z >> 5) n.read(r, x >> 5, z >> 5);
        return n;
    }

    /** The other waters around one square of 32 blocks. Most squares have none. */
    private static final class Near implements RillPlan.IndexedVisitor {
        private static final int[] NONE = {};
        private static final LakeMouth[] NO_MOUTHS = {};
        private static final LakeInflow[] NO_INFLOWS = {};
        /** Bits of a brook's place on either axis. The widest lattice asks for 72 blocks on each side of the square. */
        private static final int PLACE = 9;
        int x, z;
        private int reach;
        boolean known;
        private int[] chords = NONE, nodes = NONE, rills = NONE;
        private int chordCount, nodeCount, rillCount;
        /** The gap of the last question to water that stands on another block than the lake. */
        double foreign;
        private LakeMouth[] mouths = NO_MOUTHS;
        LakeInflow[] inflows = NO_INFLOWS;
        private RillPlan plan;

        void forget() {
            known = false;
            plan = null;
        }

        void read(FluvialReader r, int cellX, int cellZ) {
            forget();
            x = cellX;
            z = cellZ;
            chordCount = nodeCount = rillCount = 0;
            mouths = NO_MOUTHS;
            inflows = NO_INFLOWS;
            reach = LakeOutline.reach(r);
            // The river at the tip of a long arm can lie far away.
            chords(r, x << 5, z << 5, LakeMouth.arm(r, x << 5, z << 5) ? Math.max(reach, LakeMouth.reach(r)) : reach);
            nodes(r, x << 5, z << 5);
            known = true;
        }

        private void mouths(FluvialReader r, int q, boolean beyond) {
            var v = r.v;
            int s = r.streamOf(q), first = v.start[s], last = v.start[s + 1] - 1;
            if (v.kind != null && v.kind[s] != ChannelVectors.KIND_ACTIVE) return;
            if (v.x[q] == v.x[first] && v.z[q] == v.z[first] && (!beyond || LakeMouth.reaches(r, first, x << 5, z << 5))) {
                mouth(LakeMouth.at(r, first, true));
            }
            if (v.end[s] == ChannelVectors.END_LAKE && v.receiving[s] < 0 && v.x[q + 1] == v.x[last] && v.z[q + 1] == v.z[last]
                    && (!beyond || LakeMouth.reaches(r, last, x << 5, z << 5))) {
                mouth(LakeMouth.at(r, last, false));
            }
        }

        private void mouth(LakeMouth mouth) {
            if (mouth == null) return;
            for (var other : mouths) if (other.point == mouth.point) return;
            mouths = Arrays.copyOf(mouths, mouths.length + 1);
            mouths[mouths.length - 1] = mouth;
        }

        private void inflows(FluvialReader r, int q) {
            var v = r.v;
            int s = r.streamOf(q), first = v.start[s], last = v.start[s + 1] - 1;
            if (!LakeInflow.ends(r, s)) return;
            if (v.x[q + 1] == v.x[last] && v.z[q + 1] == v.z[last]) inflow(LakeInflow.at(r, last, false));
            if (v.x[q] == v.x[first] && v.z[q] == v.z[first] && LakeEnds.drowned(r, s)) inflow(LakeInflow.at(r, first, true));
        }

        private void inflow(LakeInflow inflow) {
            if (inflow == null) return;
            for (var other : inflows) if (other.point == inflow.point) return;
            inflows = Arrays.copyOf(inflows, inflows.length + 1);
            inflows[inflows.length - 1] = inflow;
        }

        /** Blocks beyond the bays in which this lake meets its rivers, negative within one. */
        double mouth(int lake, int px, int pz) {
            double gap = Double.POSITIVE_INFINITY;
            for (var mouth : mouths) if (mouth.lake == lake) gap = Math.min(gap, mouth.gap(px, pz));
            return gap;
        }

        boolean tip(int lake, int px, int pz) {
            for (var mouth : mouths) if (mouth.lake == lake && mouth.tip(px, pz)) return true;
            return false;
        }

        private void brooks(RillPlan rills) {
            rillCount = 0;
            int left = x << 5, top = z << 5, near = around();
            if (rills.isRiverColumnPlan() && !rills.isEmpty()) {
                rills.visitIndexed(left - near, top - near, left + 31 + near, top + 31 + near, this);
            }
            plan = rills;
        }

        /** Blocks around the square from which its brooks are taken. */
        private int around() {
            return reach - GUARD + RILL;
        }

        // One number a column, the block of its water above its place among those around the square.
        @Override public void accept(RillPlan source, int index) {
            if (!source.wetAt(index)) return;
            rills = room(rills, rillCount + 1);
            int dx = source.xAt(index) - (x << 5) + around(), dz = source.zAt(index) - (z << 5) + around();
            rills[rillCount++] = source.waterAt(index) << 2 * PLACE | dz << PLACE | dx;
        }

        private static int[] room(int[] list, int size) {
            return size <= list.length ? list : Arrays.copyOf(list, Math.max(16, 2 * size));
        }

        /** @param ends blocks within which the first and last points of rivers count */
        private void chords(FluvialReader r, int left, int top, double ends) {
            var v = r.v;
            int cell = ChannelVectors.INDEX_CELL;
            double x0 = left - v.indexOriginX, z0 = top - v.indexOriginZ;
            int ax = Math.max(0, (int) Math.floor((x0 - ends) / cell)), bx = Math.min(v.cellsX - 1, (int) Math.floor((x0 + 31 + ends) / cell));
            int az = Math.max(0, (int) Math.floor((z0 - ends) / cell)), bz = Math.min(v.cellsZ - 1, (int) Math.floor((z0 + 31 + ends) / cell));
            // Half the diagonal of the square, rounded up.
            double mx = left + 15.5, mz = top + 15.5, all = reach + 22;
            double bays = Math.max(reach, ends - most(r)) + 22;
            for (int j = az; j <= bz; j++) {
                for (int i = ax; i <= bx; i++) {
                    int c = j * v.cellsX + i;
                    for (int k = v.cellStart[c]; k < v.cellStart[c + 1]; k++) {
                        int q = v.cellSegment[k];
                        // The index lists a chord in every cell of its box. Take it in the first one.
                        if (r.dryAt != null && r.dryAt[q] || i > ax && lists(v, q, c - 1) || j > az && lists(v, q, c - v.cellsX)) continue;
                        double half = RiverSection.halfWidth(RiverSection.widest(v, q), r.rp.minHalfWidth), d2 = apart(v, q, mx, mz);
                        if (d2 < (ends + 22) * (ends + 22)) mouths(r, q, d2 >= bays * bays);
                        if (d2 < (LakeInflow.REACH + 22 + half) * (LakeInflow.REACH + 22 + half)) inflows(r, q);
                        if (d2 >= (all + half) * (all + half)) continue;
                        chords = room(chords, chordCount + 1);
                        chords[chordCount++] = q;
                    }
                }
            }
        }

        private static boolean lists(ChannelVectors v, int q, int cell) {
            return Arrays.binarySearch(v.cellSegment, v.cellStart[cell], v.cellStart[cell + 1], q) >= 0;
        }

        private void nodes(FluvialReader r, int left, int top) {
            double inv = r.invSpacing, pad = reach + r.h.spacing;
            int ax = Math.max(0, (int) Math.ceil((left - pad - r.h.originX) * inv));
            int bx = Math.min(r.h.width - 1, (int) Math.floor((left + 31 + pad - r.h.originX) * inv));
            int az = Math.max(0, (int) Math.ceil((top - pad - r.h.originZ) * inv));
            int bz = Math.min(r.h.height - 1, (int) Math.floor((top + 31 + pad - r.h.originZ) * inv));
            int one = 0;
            for (int j = az; j <= bz; j++) {
                for (int i = ax; i <= bx; i++) {
                    int id = lakeAt(r, i, j);
                    if (id == 0 || id == one) continue;
                    if (one == 0) {
                        one = id;
                        continue;
                    }
                    // A second lake. Only now do the nodes matter.
                    keep(r, ax, bx, az, bz);
                    return;
                }
            }
        }

        private void keep(FluvialReader r, int ax, int bx, int az, int bz) {
            for (int j = az; j <= bz; j++) {
                for (int i = ax; i <= bx; i++) {
                    int id = lakeAt(r, i, j);
                    if (id == 0) continue;
                    nodes = room(nodes, 3 * nodeCount + 3);
                    nodes[3 * nodeCount] = (int) Math.round(r.h.originX + i * r.h.spacing);
                    nodes[3 * nodeCount + 1] = (int) Math.round(r.h.originZ + j * r.h.spacing);
                    nodes[3 * nodeCount++ + 2] = id;
                }
            }
        }

        private static int lakeAt(FluvialReader r, int i, int j) {
            int id = LakeMouth.node(r, i, j);
            return id == 0 || Float.isNaN(r.v.lakeLevel[id - 1]) ? 0 : id;
        }

        /** Blocks to the nearest bank of a river or to another lake, at most the reach of the guard. */
        double gap(FluvialReader r, int px, int pz, int lake) {
            var v = r.v;
            double gap = reach, block = Math.floor(v.lakeLevel[lake]);
            foreign = reach;
            for (int k = 0; k < chordCount; k++) {
                int q = chords[k];
                double half = RiverSection.halfWidth(RiverSection.widest(v, q), r.rp.minHalfWidth);
                double d2 = apart(v, q, px, pz);
                if (d2 < (gap + half) * (gap + half)) gap = Math.sqrt(d2) - half;
                if (d2 < (foreign + half) * (foreign + half) && (Math.floor(v.water[q]) != block || Math.floor(v.water[q + 1]) != block)) {
                    foreign = Math.sqrt(d2) - half;
                }
            }
            // The first half step is already in the bank. Allow another step for the smoothed
            // shore and then the full hollow beyond it. The guard covers both at spacing 8 and 12.
            double half = r.h.spacing / 2, advance = Math.max(0, r.h.spacing + most(r) - GUARD);
            for (int k = 0; k < nodeCount; k++) {
                int other = nodes[3 * k + 2] - 1;
                if (other == lake) continue;
                double dx = px - nodes[3 * k], dz = pz - nodes[3 * k + 1], d2 = dx * dx + dz * dz;
                boolean same = Math.floor(v.lakeLevel[other]) == block;
                double bank = same ? half : half + advance;
                if (d2 < (gap + bank) * (gap + bank)) gap = Math.sqrt(d2) - bank;
                if (!same && d2 < (foreign + bank) * (foreign + bank)) foreign = Math.sqrt(d2) - bank;
            }
            return gap;
        }

        /** The same gaps, less where a brook is near. To the lake's guard it counts as farther away than a river. */
        double brook(RillPlan rills, double gap, int px, int pz, int block) {
            if (plan != rills) brooks(rills);
            double early = GUARD - RILL;
            int cx = px - (x << 5) + around(), cz = pz - (z << 5) + around(), mask = (1 << PLACE) - 1;
            for (int k = 0; k < rillCount && (gap > early || foreign > PART); k++) {
                int brook = this.rills[k], dx = cx - (brook & mask), dz = cz - (brook >> PLACE & mask), d2 = dx * dx + dz * dz;
                if (gap > early && d2 < (gap - early) * (gap - early)) gap = Math.sqrt(d2) + early;
                if (brook >> 2 * PLACE != block && foreign > 0 && d2 < foreign * foreign) foreign = Math.sqrt(d2);
            }
            return gap;
        }

        private static double apart(ChannelVectors v, int q, double px, double pz) {
            double x0 = v.x[q], z0 = v.z[q], ex = v.x[q + 1] - x0, ez = v.z[q + 1] - z0;
            double t = ColumnComposer.projectionT(px - x0, pz - z0, ex, ez, ex * ex + ez * ez);
            double dx = x0 + t * ex - px, dz = z0 + t * ez - pz;
            return dx * dx + dz * dz;
        }
    }
}
