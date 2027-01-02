package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/** The signed cut of a scar or watering place, or the projection of a solid spur into the water. */
final class BankLobe {
    private BankLobe() {}

    /** Whether a column of the water is taken by the root, slump or rock that reaches in from its bank. */
    static boolean spur(FluvialReader r, int stream, int q, double row, double half, double across, double bank, int x, int z) {
        double inward = bank - Math.abs(across);
        return inward > 0 && inward <= 3 && inward <= -at(r, stream, q, row, half, across > 0, x, z);
    }

    static double at(FluvialReader r, int stream, int q, double row, double half, boolean right, int x, int z) {
        RiverTable table = r.v.table;
        if (!r.rp.softWaters) return RiverSection.motion(table, stream, row, half, right);
        int i = (int) row, j = Math.min(i + 1, table.start[stream + 1] - 1);
        int side = right ? RiverTable.CAUSE_RIGHT_SHIFT : 0;
        double f = row - i;
        int a = table.causes[i] >> side & 15, b = table.causes[j] >> side & 15;
        if ((a | b) == 0) return 0;
        int peak = a == 0 ? j : b == 0 || f < 0.5 ? i : j;
        int kind = peak == i ? a : b;
        double height = RiverSection.peak(table, peak, kind, side, half);
        if (a == b) {
            // Two adjoining marks of one kind share an unbroken back.
            double other = RiverSection.peak(table, peak == i ? j : i, kind, side, half);
            height += (other - height) * Planform.smooth(peak == i ? f : 1 - f);
        } else {
            if (height == 0) return 0;
            height *= weight(r, stream, q, row, peak, right, half, x, z);
            // An adjoining deposit owns the other half of this interval.
            if (a != 0 && b != 0) height *= Planform.smooth(Math.abs(2 * f - 1));
        }
        return height >= 0 ? height : RiverSection.spur(table, i, j, f, side, half, -height);
    }

    private static double weight(FluvialReader r, int stream, int q, double row, int peak, boolean right,
                                 double half, int x, int z) {
        ChannelVectors v = r.v;
        int local = peak - v.table.start[stream];
        int key = RiverEdges.key(v, v.start[stream]);
        int seed = key ^ local * 31 ^ (right ? 17 : 0);
        // One end takes three to 3.4 blocks, the other 3.6 to four.
        // The unmarked station between two peaks stays clear.
        double skew = (0.1 + (seed >>> 1 & 15) / 37.5) * ((seed & 1) == 0 ? 1 : -1);
        double along = (row - peak) * RiverTable.ROW_BLOCKS;
        double u = position(along, skew);
        if (u >= 1) return 0;
        double centre = Math.min(local * (double) RiverTable.ROW_BLOCKS, r.arcAt[v.start[stream + 1] - 1]);
        // Keep the winning station for the level and the mark. For the shape
        // alone, continue the mark's tangent across the outside of a bend.
        // The station envelope closes even where that tangent doubles back.
        u *= u;
        if (q >= 0) {
            if (centre < r.arcAt[q] || centre >= r.arcAt[q + 1]) q = RiverEdges.segment(r, stream, centre);
            double dx = (double) v.x[q + 1] - v.x[q], dz = (double) v.z[q + 1] - v.z[q];
            double span = r.arcAt[q + 1] - r.arcAt[q];
            if (span > 0) {
                double projection = ((x - (double) v.x[q]) * dx + (z - (double) v.z[q]) * dz) / span;
                u = Math.max(u, position(projection - (centre - r.arcAt[q]), skew));
            }
        }
        if (u >= 1) return 0;
        double share = Planform.smooth(1 - u);
        double wave = RiverEdges.noise(right ? 22 : 21, centre + along, key, 2 * half, 13, 19, 22);
        // This perturbation vanishes at both ends and the peak. Its coefficient
        // stays below one even at a blend of two noise scales.
        return share + 0.65 * wave * share * (1 - share);
    }

    private static double position(double along, double skew) {
        return along < 0 ? -along / (3.5 - skew) : along / (3.5 + skew);
    }
}
