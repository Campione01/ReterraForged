package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/** The first crossing of a face fixes the crest, even when a vertex divides the falling water. */
final class RiverSill {
    private static final byte ROCK = ColumnClass.GRAIN_ROCK | ColumnClass.STRENGTH_MAX << RiverTable.GRAIN_STRENGTH_SHIFT;

    // One crest per caller, including its reference in BlockSample.
    static final int BYTES = 72;
    private Object reader;
    private int first, stop, seed, teeth, reach;
    private double half, limit;

    private RiverSill() {}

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
        table.reach[row] = (byte) (rapid ? ColumnClass.PLACE_STEP : ColumnClass.PLACE_RIFFLE);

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
                table.reach[i] = ColumnClass.PLACE_STEP;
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
        return rows.grain[i] == ROCK && rows.reach[i] == ColumnClass.PLACE_STEP && rows.deepAt[i] == 0;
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
        teeth = half < 7 ? 2 : half < 10 ? 2 + (seed & 1) : 3 + (seed & 1);
        reach = half < 10 ? 2 : 4;
        limit = Math.min(arc[last], (stop - start) * (double) RiverTable.ROW_BLOCKS);
        reader = r.identity;
    }

    private double shift(RiverTable rows, int stream, double across) {
        if (half < 4) return 0;
        double left = RiverSection.edge(rows, stream, first, half, across, false);
        double right = RiverSection.edge(rows, stream, first, half, across, true);
        double edge = Math.min(across - left, right - across);
        if (edge <= 0) return 0;
        double slot = (0.5 + 0.5 * across / half) * teeth;
        double noise = ValueNoise.along(seed, Math.floor(slot));
        double centre = 0.4 + 0.2 * noise;
        double f = slot - Math.floor(slot);
        double wave = Planform.smooth(f < centre ? f / centre : (1 - f) / (1 - centre));
        return reach * (0.8 + 0.2 * noise) * wave * Planform.smooth(edge);
    }

    // The caller has already chosen the wet outline. At a fixed offset the advance
    // is constant until the first free row, so the borrowed station never retreats.
    static boolean notch(FluvialReader r, int stream, double row, double across, BlockSample out) {
        RiverTable rows = r.v.table;
        int i = (int) row;
        if (!crest(rows, i)) {
            i++;
            if (i == rows.start[stream + 1] || !crest(rows, i)) return false;
        }
        int q = out.waterSegment;
        RiverSill sill = out.sill;
        if (sill == null) out.sill = sill = new RiverSill();
        if (sill.reader != r.identity || i < sill.first || i >= sill.stop) sill.locate(r, stream, i, q);
        double shift = sill.shift(rows, stream, across);
        if (shift == 0) return false;
        double[] arc = r.arcAt;
        double base = arc[q] + out.waterParameter * (arc[q + 1] - arc[q]);
        double at = Math.min(sill.limit, base + shift);
        if (at <= base) return false;
        while (arc[q + 1] < at) q++;
        out.waterSegment = q;
        out.waterParameter = (at - arc[q]) / (arc[q + 1] - arc[q]);
        return true;
    }
}
