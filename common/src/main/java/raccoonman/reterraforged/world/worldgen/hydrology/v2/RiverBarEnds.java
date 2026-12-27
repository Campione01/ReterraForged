package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/** The dry bar and its neighbouring shoal meet at zero width. Only narrow them, so island clearances still hold. */
final class RiverBarEnds {
    private RiverBarEnds() {}

    static void taper(RiverTable table, int stream, double length) {
        int first = table.start[stream], end = table.start[stream + 1];
        taper(table.barLeft, table.causes, 0, first, end, length);
        taper(table.barRight, table.causes, RiverTable.CAUSE_RIGHT_SHIFT, first, end, length);
    }

    private static boolean exposed(byte[] causes, int row, int shift) {
        return ((causes[row] >> shift) & 15) == RiverTable.CAUSE_BAR;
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
            boolean dry = exposed(causes, row++, shift);
            while (row < end && widths[row] != 0 && exposed(causes, row, shift) == dry) {
                peak = Math.max(peak, widths[row++] & 255);
            }
            boolean before = start > first && exposed(causes, start - 1, shift);
            boolean after = row < end && exposed(causes, row, shift);
            if (!dry && !before && !after) continue;
            double from = before ? (start - first) * step : dry ? (start - first - 1) * step : Double.NEGATIVE_INFINITY;
            double to = after ? (row - first - 1) * step : dry ? Math.min(length, (row - first) * step) : Double.POSITIVE_INFINITY;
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
