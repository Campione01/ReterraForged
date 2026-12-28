package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/** Continue a level bar into the hillside before the support and the bank seal take their share. */
final class LooseBank {
    private LooseBank() {}

    static double target(FluvialReader r, int q, double t, int x, int z, double width, double edge,
                         double level, double hillside, double strength) {
        if (hillside <= level || r.kindAt != null && r.kindAt[q] != ChannelVectors.KIND_ACTIVE) return hillside;
        int s = r.streamOf(q);
        double at = RiverSection.row(r.v, r.arcAt, s, q, t);
        int i = (int) at, j = Math.min(i + 1, r.v.table.start[s + 1] - 1);
        RiverTable table = r.v.table;
        boolean right = RiverSection.right(r.v, q, x, z);
        double first = shelf(table, i, right, width), next = shelf(table, j, right, width);
        if (first == 0 && next == 0) return hillside;
        int row = (int) Math.round(at);
        int type = table.types.type()[table.types.pieceAt(row)] & 255;
        if (type == RiverTypes.NONE || type == RiverTypes.BEDROCK || type == RiverTypes.STEP_POOL
                || type == RiverTypes.KARST || type == RiverTypes.SNOW || (type & RiverTypes.GORGE) != 0) return hillside;
        double bar = first + (at - i) * (next - first);
        double noise = ValueNoise.at(right ? 173 : 719, x / 27.0, z / 27.0);
        double slope = grade(type == RiverTypes.DESERT_GUEST, noise);
        // Where a low plain becomes a valley, the ordinary level strip disappears as the
        // valley takes over. Start the climb at the end of the remaining strip.
        double span = 0;
        if (strength < 1) {
            double a = DryBankCut.stripWidth(table, i, right, width, 0);
            double b = DryBankCut.stripWidth(table, j, right, width, 0);
            span = (a + RiverSection.sectionShare(at - i) * (b - a)) * (1 - strength);
        }
        double toe = level + slope * Math.max(0, edge - span);
        double share = Planform.smooth(bar / RiverIslands.BAR_BLOCKS) * Planform.smooth((20 - edge) / 10);
        double cut = Math.max(0, hillside - toe);
        cut -= (1 - strength) * Math.max(0, cut - RiverSection.limit(width));
        return hillside - share * cut;
    }

    static double grade(boolean sand, double noise) {
        return sand ? (1.55 + 0.45 * noise) / 3 : 0.72 + 0.24 * noise;
    }

    private static double shelf(RiverTable table, int row, boolean right, double width) {
        int cause = (table.causes[row] >> (right ? RiverTable.CAUSE_RIGHT_SHIFT : 0)) & 15;
        if (cause == RiverTable.CAUSE_NONE && (right ? table.bankRight : table.bankLeft)[row] == 0) {
            return DryBankCut.stripWidth(table, row, right, width, 0);
        }
        if (cause != RiverTable.CAUSE_BAR && cause != RiverTable.CAUSE_SPIT) return 0;
        return ((right ? table.barRight : table.barLeft)[row] & 255) * RiverTable.FINE_BLOCKS;
    }
}
