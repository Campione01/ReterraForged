package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/** The first crossing of a face fixes the crest, even when a vertex divides the falling water. */
final class RiverSill {
    private static final byte ROCK = ColumnClass.GRAIN_ROCK | ColumnClass.STRENGTH_MAX << RiverTable.GRAIN_STRENGTH_SHIFT;

    // One crest per caller, with the flight and the riffle it can hold.
    static final long BYTES = 88 + StepFront.BYTES + Riffle.BYTES;
    private StepFront flight;
    Riffle riffle;
    private Object reader;
    private int first, stop, seed, teeth, reach;
    private double half, limit, lip;
    private boolean worn;

    private RiverSill() {}

    static StepFront flight(BlockSample out) {
        if (out.sill == null) out.sill = new RiverSill();
        if (out.sill.flight == null) out.sill.flight = new StepFront();
        return out.sill.flight;
    }

    static Riffle riffle(BlockSample out) {
        if (out.sill == null) out.sill = new RiverSill();
        if (out.sill.riffle == null) out.sill.riffle = new Riffle();
        return out.sill.riffle;
    }

    // The deepest permitted hole rises half a block per block to the first row supporting the lip.
    static double approach(double width) {
        return RiverTable.ROW_BLOCKS + 2 * Math.max(0, Math.min(WidthLaw.MAX_DEPTH_BLOCKS, 1 + width * 0.5) - 1.75);
    }

    static void lay(ChannelVectors v, int first, int last, double length, int q, double lip, int blocks) {
        RiverTable table = v.table;
        double at = RiverSection.row(first, last, lip, length);
        int row = (int) Math.round(at);
        int type = table.types.type()[table.types.pieceAt(row)] & 127;
        boolean rapid = type == RiverTypes.STEP_POOL || type == RiverTypes.BEDROCK
            || blocks > 1 || table.reach[row] == ColumnClass.PLACE_STEP;
        // The head keeps its lake mark even when it also supports the lip.
        boolean outlet = table.reach[first] == ColumnClass.PLACE_ROCK;
        if (row != first || !outlet) table.reach[row] = (byte) (rapid ? ColumnClass.PLACE_STEP : ColumnClass.PLACE_RIFFLE);

        // Both interpolation weights belong to the approach. Leave the first free row for the plunge pool.
        double base = Math.max(v.depth[q], v.depth[q + 1]);
        int from = (int) Math.floor(at), to = (int) Math.ceil(at);
        if (Math.abs(at - row) < 0.0001) from = to = row;
        int ceiling = (int) Math.floor(((blocks > 1 ? 1.75 : 2.875) - base) / RiverTable.FINE_BLOCKS);
        for (int i = from; i <= to; i++) {
            table.deepBy[i] = (byte) Math.max(-128, Math.min(table.deepBy[i], ceiling));
            if (blocks > 1) {
                table.deepAt[i] = 0;
                table.grain[i] = ROCK;
                if (i != first || !outlet) table.reach[i] = ColumnClass.PLACE_STEP;
            }
        }
        if (rapid && to < last) {
            double width = v.width[q + 1];
            double depth = width < 8 ? 3 : width < 21 ? 5 : 8;
            double pool = Math.min(WidthLaw.MAX_DEPTH_BLOCKS, depth + Math.min(2, 0.5 * blocks));
            int cut = (int) Math.ceil((pool - v.depth[q + 1]) / RiverTable.FINE_BLOCKS);
            table.deepBy[to + 1] = (byte) Math.clamp(Math.max(table.deepBy[to + 1], cut), 0, 127);
            table.reach[to + 1] = ColumnClass.PLACE_POOL;
        }
    }

    static double floor(double bed, double level, short marks) {
        int place = ColumnClass.place(marks);
        if (ColumnClass.sill(marks)) return Math.clamp(bed, level - 2, level - 1);
        return place == ColumnClass.PLACE_RIFFLE || place == ColumnClass.PLACE_STEP ? Math.max(bed, level - 3) : bed;
    }

    static boolean crest(RiverTable rows, int i) {
        // An outlet starts with coarse gravel. Only a ledge lays solid rock over it.
        return rows.grain[i] == ROCK && rows.deepAt[i] == 0
            && (rows.reach[i] == ColumnClass.PLACE_STEP || rows.reach[i] == ColumnClass.PLACE_ROCK);
    }

    // An earlier river can have a different length in the two packs of the drainage check.
    static int crestSeed(RiverTable rows, int start, int crest) {
        return 31 * (crest - start) + (rows.phase[crest] & 255);
    }

    // One lip may occupy both rows of an interpolation. Use its first station for
    // every offset, including when the river tapers through a tooth-count boundary.
    private void locate(FluvialReader r, int stream, int i, int q) {
        RiverTable rows = r.v.table;
        int start = rows.start[stream], end = rows.start[stream + 1];
        reader = null; // The level above a fall can wait for a lake's tile, and that read can fail.
        first = i;
        while (first > start && crest(rows, first - 1)) first--;
        stop = i + 1;
        while (stop < end && crest(rows, stop)) stop++;

        double[] arc = r.arcAt;
        int head = r.v.start[stream], last = r.v.start[stream + 1] - 1;
        double at = Math.min(arc[last], (first - start) * (double) RiverTable.ROW_BLOCKS);
        while (q > head && arc[q] > at) q--;
        while (q + 1 < last && arc[q + 1] <= at) q++;
        double span = arc[q + 1] - arc[q];
        double t = span > 0 ? (at - arc[q]) / span : 0;
        half = RiverSection.halfWidth(RiverSection.width(r.v, q, t), r.rp.minHalfWidth);
        seed = crestSeed(rows, r.rp.riffleFronts ? start : 0, first);
        worn = r.rp.softWaters;
        teeth = half < 7 ? 2 : half < 10 ? 2 + (seed & 1) : 3 + (seed & 1);
        reach = half < 10 ? 2 : 4;
        limit = Math.min(arc[last], (stop - start) * (double) RiverTable.ROW_BLOCKS);
        lip = Double.NaN;
        if (FallRules.enabled(r.rp)) {
            // Only an actual falling chord can carry a dividing rock. Leave a
            // chain of small steps and a lake's level approach to their own fronts.
            while (q > head && arc[q] > at - RiverTable.ROW_BLOCKS) q--;
            // As in StepFront.single, short ledges up to 24 blocks wide
            // have room for their notches but no separate dividing rock.
            double highest = half > 12 ? 2.5 : 5;
            for (; q < last && arc[q] < limit; q++) {
                double drop = r.effectiveLevel(q, 0) - r.effectiveLevel(q, 1);
                if (drop > highest && arc[q + 1] - arc[q] <= 1) {
                    highest = drop;
                    lip = (arc[q] + arc[q + 1]) * 0.5;
                }
            }
        }
        reader = r.identity;
    }

    private double shift(RiverTable rows, int stream, double across) {
        if (half < 4) return 0;
        double left = RiverSection.edge(rows, stream, first, half, across, false);
        double right = RiverSection.edge(rows, stream, first, half, across, true);
        double edge = Math.min(across - left, right - across);
        if (edge <= 0) return 0;
        if (worn) return FallLip.notch(seed, half, FallLip.lane(rows, stream, first), across, edge);
        double slot = (0.5 + 0.5 * across / half) * teeth;
        double noise = ValueNoise.along(seed, Math.floor(slot));
        double centre = 0.4 + 0.2 * noise;
        double f = slot - Math.floor(slot);
        double wave = Planform.smooth(f < centre ? f / centre : (1 - f) / (1 - centre));
        return reach * (0.8 + 0.2 * noise) * wave * Planform.smooth(edge);
    }

    static boolean notch(FluvialReader r, int stream, double row, double across, BlockSample out) {
        return move(r, stream, row, across, out) != 0;
    }

    static final int NOTCH = 8;

    // Front tags exclude authored crests. A shelf can reach four rows upstream,
    // and the talus at a tall landing can still stand dry below the last crest.
    static boolean nearStone(FluvialReader r, int stream, int q, int row) {
        if (!FallRules.enabled(r.rp)) return false;
        double width = r.v.width[q];
        RiverTable rows = r.v.table;
        if (lipRow(rows, stream, row, width >= 12) >= 0) return true;
        return width <= 30 && FallRules.tall(r.rp)
            && FallLanding.nearLip(rows, rows.start[stream], rows.start[stream + 1], row);
    }

    private static int lipRow(RiverTable rows, int stream, int row, boolean wide) {
        int end = Math.min(rows.start[stream + 1], row + (wide ? 5 : 2));
        for (int i = row; i < end; i++) if (crest(rows, i)) return i;
        return -1;
    }

    // A seal borrows the sill, never the moved water chord of its neighbour.
    static boolean exposed(FluvialReader r, int stream, int q, double t, double row, int x, int z, BlockSample out) {
        if (!nearStone(r, stream, q, (int) row)) return false;
        if (out == null) out = new BlockSample();
        int segment = out.waterSegment;
        double parameter = out.waterParameter;
        out.waterSegment = q;
        out.waterParameter = t;
        int front = move(r, stream, row, RiverSection.offset(r.v, q, t, x, z), out);
        out.waterSegment = segment;
        out.waterParameter = parameter;
        return RiffleFront.exposed(front);
    }

    // A wet notch moves both the level and the bed section. An exposed rib
    // stays on its original chord, including in the lake divide survey.
    static int move(FluvialReader r, int stream, double row, double across, BlockSample out) {
        RiverTable rows = r.v.table;
        int i = (int) row;
        if (FallRules.tall(r.rp)) {
            int rock = FallLanding.stone(r, stream, i, across, out);
            if (rock != 0) return rock;
        }
        int q = out.waterSegment;
        i = lipRow(rows, stream, i, FallRules.enabled(r.rp) && r.v.width[q] >= 12);
        if (i < 0) return 0;
        boolean approach = i > (int) row + 1;
        RiverSill sill = out.sill;
        if (sill == null) out.sill = sill = new RiverSill();
        if (sill.reader != r.identity || i < sill.first || i >= sill.stop) sill.locate(r, stream, i, q);
        double[] arc = r.arcAt;
        double base = arc[q] + out.waterParameter * (arc[q + 1] - arc[q]);
        double shift;
        int shelf = 0;
        if (Double.isFinite(sill.lip)) {
            double lane = FallLip.lane(rows, stream, sill.first);
            double edge = Math.min(across - RiverSection.edge(rows, stream, sill.first, sill.half, across, false),
                RiverSection.edge(rows, stream, sill.first, sill.half, across, true) - across);
            if (edge <= 0) return 0;
            shift = FallLip.retreat(sill.seed, sill.half, lane, across, edge);
            double run = base + shift - sill.lip;
            shelf = RapidRocks.rock(rows, sill.first) ? FallLip.ledge(sill.seed, sill.half, lane, across, run) : 0;
            if (RiffleFront.exposed(shelf)) return shelf;
            if (approach && run < -1 && shelf == 0) return 0;
        } else if (approach) return 0;
        else shift = sill.shift(rows, stream, across);
        if (shift == 0) return 0;
        double at = Math.min(sill.limit, base + shift);
        if (at <= base) return 0;
        while (arc[q + 1] < at) q++;
        out.waterSegment = q;
        if (arc[q + 1] > arc[q]) out.waterParameter = (at - arc[q]) / (arc[q + 1] - arc[q]);
        return shelf == 0 ? NOTCH : shelf;
    }
}
