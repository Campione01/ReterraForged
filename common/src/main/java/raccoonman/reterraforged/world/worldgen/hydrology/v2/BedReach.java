package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;

/**
 * Where along a river its bed is its own, as a share from 0 to 1. It is not at the ends, where another river meets it and where it
 * falls: there somebody else says how deep it is. The columns of a mouth are not asked. Its floor is graded from this bed before they
 * exist, so the river has to read the same with and without them. Any thread may ask.
 */
final class BedReach {
    /** Blocks over which the bed becomes its own again. */
    private static final int RAMP = 8;
    /** Blocks up and down that a join holds, and those behind the head of a river. */
    private static final int JOIN = 16, HEAD = 20;
    private static final int ROW = RiverTable.ROW_BLOCKS;

    private BedReach() {}

    static long bytes(int rows) { return AdaptiveLeaves.arrayBytes(rows); }

    /**
     * For every row of the table 0 where the bed is held to 255 where it is free, as far as the lines alone decide it. Whether a
     * river goes on through the coast is added to the same lines later and asked at the reading. {@code joinEnds} as in
     * {@link RiverJoin#ends}.
     */
    static byte[] build(FluvialReader r, int[] joinEnds) {
        ChannelVectors v = r.v;
        RiverTable table = v.table;
        byte[] free = new byte[table.start[v.streamCount]];
        for (int s = 0; s < v.streamCount; s++) {
            int first = v.start[s], last = v.start[s + 1] - 1;
            if (v.kind != null && v.kind[s] != ChannelVectors.KIND_ACTIVE || last <= first) continue;
            Arrays.fill(free, table.start[s], table.start[s + 1], (byte) -1);
            hold(r, free, s, 0, HEAD);
            if (v.end[s] != ChannelVectors.END_OCEAN) {
                hold(r, free, s, r.arcAt[last], switch (v.end[s]) {
                    case ChannelVectors.END_JOIN -> JOIN;
                    case ChannelVectors.END_LAKE -> 1.5 * Math.max(2 * r.rp.minHalfWidth, v.width[last]);
                    default -> RAMP;
                });
            }
            for (int q = first; q < last; q++) {
                double span = r.arcAt[q + 1] - r.arcAt[q], drop = (double) v.water[q] - v.water[q + 1];
                // Only a drop of more than a block in one block of run interrupts the bed.
                if (drop > Math.max(1, span)) hold(r, free, s, r.arcAt[q] + span * ((v.water[q] - Math.floor(v.water[q])) / drop), ROW + 1);
            }
        }
        for (int pin : joinEnds) {
            if (pin <= 0) continue;
            int s = v.streamOf(pin - 1);
            if (table.start[s] < table.start[s + 1]) hold(r, free, s, r.arcAt[pin - 1], JOIN);
        }
        return free;
    }

    private static void hold(FluvialReader r, byte[] free, int s, double centre, double reach) {
        RiverTable table = r.v.table;
        int first = table.start[s], end = table.start[s + 1];
        double length = r.arcAt[r.v.start[s + 1] - 1];
        int from = first + Math.max(0, (int) Math.floor((centre - reach - RAMP) / ROW));
        for (int k = from; k < end; k++) {
            double arc = Math.min(length, (k - first) * (double) ROW);
            if (arc > centre + reach + RAMP) break;
            int share = (int) Math.round(255 * Planform.smooth((Math.abs(arc - centre) - reach) / RAMP));
            if (share < (free[k] & 255)) free[k] = (byte) share;
        }
    }

    /** The share of its own bed that a river has at a place of its table. */
    static double free(FluvialReader r, int s, double row) {
        byte[] rows = r.derived().bedReach();
        ChannelVectors v = r.v;
        int i = (int) row, j = Math.min(i + 1, v.table.start[s + 1] - 1);
        double lo = rows[i] & 255, hi = rows[j] & 255, limit = 1;
        boolean sea = v.end[s] == ChannelVectors.END_OCEAN;
        // A cut through the coast goes on with this very bed.
        if (sea && !(v.fans != null && v.fans.continues(s))) {
            limit = Planform.smooth((r.arcAt[v.start[s + 1] - 1] - (row - v.table.start[s]) * ROW - RAMP) / RAMP);
        }
        return Math.min(limit, (lo + (row - i) * (hi - lo)) / 255);
    }

    /** As {@code free}, less beside a crest, a drop, a shallow and a mark that stands in the water. Each has a bed of its own. */
    static double calm(FluvialReader r, int s, double row, double free) {
        return free == 0 ? 0 : Math.min(free, Planform.smooth(marks(r, s, row) / RAMP));
    }

    // Blocks to the nearest such place, no more than the ramp.
    private static double marks(FluvialReader r, int s, double row) {
        RiverTable table = r.v.table;
        byte[] fronts = r.fronts(s);
        int first = table.start[s], last = table.start[s + 1] - 1, i = (int) row;
        double arc = (row - first) * ROW, gap = RAMP;
        for (int k = Math.max(first, i - 3); k <= Math.min(last, i + 4); k++) {
            int marks = table.causes[k] & 255;
            boolean spur = marks != 0 && (stands(marks & 15, table.bankLeft[k]) || stands(marks >> 4, table.bankRight[k]));
            boolean crest = RiverSill.crest(table, k), riffle = table.reach[k] == ColumnClass.PLACE_RIFFLE;
            boolean front = fronts != null && StepFront.drops(r, fronts[k]);
            if (!spur && !crest && !front && !riffle) continue;
            double at = (k - first) * (double) ROW;
            double start = spur || crest || riffle ? at - ROW : at, stop = at + ROW;
            if (crest && k < last && table.reach[k + 1] == ColumnClass.PLACE_POOL) stop += ROW;
            gap = Math.min(gap, Math.max(start - arc, arc - stop));
        }
        return gap;
    }

    private static boolean stands(int mark, byte bank) {
        return switch (mark) {
            case RiverTable.CAUSE_ROCK, RiverTable.CAUSE_ROOTS, RiverTable.CAUSE_SLUMP -> true;
            case RiverTable.CAUSE_SCAR, RiverTable.CAUSE_WATERING_PLACE -> (bank & 255) != RiverTable.BANK_AS_GROUND;
            default -> false;
        };
    }
}
