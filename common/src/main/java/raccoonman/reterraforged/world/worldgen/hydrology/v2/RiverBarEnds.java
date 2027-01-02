package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/**
 * Sand on a bank runs out to nothing at both ends, the dry bar and the shoal under water alike, and the two meet at zero width. A spit
 * below a join has a shape of its own. Only narrow them, so island clearances still hold.
 */
final class RiverBarEnds {
    private RiverBarEnds() {}

    static void taper(RiverTable table, int stream, double length) {
        int first = table.start[stream], end = table.start[stream + 1];
        taper(table.barLeft, table.causes, 0, first, end, length);
        taper(table.barRight, table.causes, RiverTable.CAUSE_RIGHT_SHIFT, first, end, length);
    }

    /** {@link RiverTable#CAUSE_BAR} for a dry bar, {@link RiverTable#CAUSE_SPIT} for a spit, else a shoal. */
    private static int form(byte[] causes, int row, int shift) {
        int cause = causes[row] >> shift & 15;
        return cause == RiverTable.CAUSE_BAR || cause == RiverTable.CAUSE_SPIT ? cause : RiverTable.CAUSE_NONE;
    }

    private static void taper(byte[] widths, byte[] causes, int shift, int first, int end, double length) {
        double step = RiverTable.ROW_BLOCKS;
        int row = first;
        while (row < end) {
            if (widths[row] == 0) {
                row++;
                continue;
            }
            int start = row, peak = widths[row] & 255;
            int form = form(causes, row++, shift);
            while (row < end && widths[row] != 0 && form(causes, row, shift) == form) {
                peak = Math.max(peak, widths[row++] & 255);
            }
            if (form == RiverTable.CAUSE_SPIT) continue;
            // Where a shoal touches a dry bar, it is gone in its own last row and the bar in the first row beyond. Every other end lies one
            // row outside.
            boolean shoal = form == RiverTable.CAUSE_NONE;
            boolean before = shoal && start > first && form(causes, start - 1, shift) == RiverTable.CAUSE_BAR;
            boolean after = shoal && row < end && form(causes, row, shift) == RiverTable.CAUSE_BAR;
            double from = (before ? start - first : start - first - 1) * step;
            double to = after ? (row - first - 1) * step : Math.min(length, (row - first) * step);
            double run = Math.max(2 * step, 2 * peak * RiverTable.FINE_BLOCKS);
            for (int i = start; i < row; i++) {
                double at = Math.min(length, (i - first) * step);
                double distance = Math.min(at - from, to - at);
                if (distance >= run) continue;
                int limit = (int) Math.round(peak * ShoreCurve.fade(-distance, run));
                if ((widths[i] & 255) > limit) widths[i] = (byte) limit;
            }
        }
    }
}
