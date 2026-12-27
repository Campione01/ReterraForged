package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/** A change of surface station on the winning segment. It never changes the water or the reader's class. */
final class BedBoundary {
    private static final int STEP = RiverTable.ROW_BLOCKS;

    private BedBoundary() {}

    static int surface(FluvialReader reader, BlockSample sample, int stream, int piece, int bank, int row,
                       double at, double width, double cross) {
        int place = ColumnClass.place(sample.columnClass);
        if (place < ColumnClass.PLACE_BED || place > ColumnClass.PLACE_STEP || ColumnClass.sill(sample.columnClass)) return 0;
        ChannelVectors v = reader.v;
        RiverTable table = v.table;
        int first = table.start[stream], last = table.start[stream + 1] - 1;
        double reach = Math.min(8, width / 3);
        int lo = Math.max(first, (int) (at + 0.5 - reach / STEP));
        int hi = Math.min(last, (int) (at + 0.5 + reach / STEP));
        int q = sample.waterSegment;
        double along = (at - first) * STEP;
        double length = 0;
        if (hi >= last - 1) {
            double[] arc = reader.arcAt;
            length = arc[v.start[stream + 1] - 1] - arc[v.start[stream]];
            along = arc[q] - arc[v.start[stream]] + sample.waterParameter * (arc[q + 1] - arc[q]);
            lo = (int) Math.round(RiverSection.row(first, last, along - reach, length));
            hi = (int) Math.round(RiverSection.row(first, last, along + reach, length));
        }
        int[] starts = table.types.firstRow();
        boolean seam = lo < starts[piece] || piece + 1 < starts.length && hi >= starts[piece + 1];
        boolean border = false;
        // A sill cannot donate its stone or be crossed to borrow from the pool beyond.
        for (int i = row - 1; i >= lo; i--) {
            if (!movable(table, i)) {
                lo = i + 1;
                break;
            }
            if (different(table, piece, row, i, seam)) border = true;
        }
        for (int i = row + 1; i <= hi; i++) {
            if (!movable(table, i)) {
                hi = i - 1;
                break;
            }
            if (different(table, piece, row, i, seam)) border = true;
        }
        // A previous kind draw may belong to the bank and vegetation only.
        if (!border) return piece == bank ? 0 : cover(table, piece, row);

        double span = reader.arcAt[q + 1] - reader.arcAt[q];
        double across = span > 0 ? cross / span : 0;
        int seed = Math.round(v.x[v.start[stream]]) * 73856093 ^ Math.round(v.z[v.start[stream]]) * 19349663;
        double offset = shift(seed, along, across, width, reach);
        double target = length > 0 ? RiverSection.row(first, last, along + offset, length) : at + offset / STEP;
        int chosen = Math.clamp((int) (target + 0.5), lo, hi);
        if (chosen == row && piece == bank) return 0;
        return cover(table, piece, chosen);
    }

    private static int cover(RiverTable table, int piece, int row) {
        int kind = RiverTransition.kind(table.types, piece, row);
        return RiverDeposit.marks(kind) | (table.reach[row] << 3) | (table.grain[row] & 7);
    }

    private static boolean different(RiverTable table, int piece, int row, int other, boolean seam) {
        return table.reach[other] != table.reach[row]
            || seam && RiverTransition.kind(table.types, piece, other) != (table.types.type()[piece] & 127);
    }

    private static boolean movable(RiverTable table, int row) {
        int place = table.reach[row];
        if (place < ColumnClass.PLACE_BED || place > ColumnClass.PLACE_STEP) return false;
        return place != ColumnClass.PLACE_STEP || (table.grain[row] & 255) !=
            (ColumnClass.GRAIN_ROCK | ColumnClass.STRENGTH_MAX << RiverTable.GRAIN_STRENGTH_SHIFT);
    }

    // Reading upstream in the middle carries the gravel downstream. Both margins read farther ahead.
    static double shift(int seed, double along, double across, double width, double reach) {
        double side = 2 * across / width;
        double slow = ValueNoise.at(seed + 503, along / 27, across / 7) - 0.5;
        double sweep = 1.44 * (Math.abs(side) - 0.5) + 0.72 * slow;
        double fringe = Math.clamp(width * 0.22, 3, 6);
        double patch = ValueNoise.at(seed + 701, along / 3.5, across / 3) - 0.5;
        return Math.clamp(reach * sweep + fringe * patch, -reach, reach);
    }
}
