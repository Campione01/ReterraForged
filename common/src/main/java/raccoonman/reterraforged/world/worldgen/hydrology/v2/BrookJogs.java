package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/**
 * A brook goes round a rock that stands in its bank: the whole channel moves aside a few blocks above the rock and once more below it.
 * Immutable, any thread may ask.
 */
final class BrookJogs {
    /** From this width on a river takes a rock in without turning aside. */
    static final int WIDEST = 8;
    /** Dry blocks that stay between a brook that moves aside and any other water. */
    private static final int APART = 3;

    /** For every row of the table the quarters of a full jog, positive to the right bank. */
    private final byte[] rows;
    /** Whether a jog reaches a chord. */
    private final boolean[] chords;

    private BrookJogs(byte[] rows, boolean[] chords) {
        this.rows = rows;
        this.chords = chords;
    }

    static long bytes(int rows, int vertices) {
        return 40L + AdaptiveLeaves.arrayBytes(rows) + AdaptiveLeaves.arrayBytes(vertices);
    }

    static BrookJogs of(FluvialReader r) {
        ChannelVectors v = r.v;
        RiverTable table = v.table;
        byte[] rows = new byte[table.start[v.streamCount]];
        boolean[] chords = new boolean[v.x.length];
        for (int s = 0; s < v.streamCount; s++) {
            if (v.kind != null && v.kind[s] != ChannelVectors.KIND_ACTIVE) continue;
            int first = table.start[s], end = table.start[s + 1], q = v.start[s], last = v.start[s + 1] - 2;
            for (int k = first; k < end; k++) {
                int score = score(table, s, k);
                if (score == 0) continue;
                double arc = Math.min((k - first) * (double) RiverTable.ROW_BLOCKS, r.arcAt[last + 1]);
                while (q < last && r.arcAt[q + 1] < arc) q++;
                if (RiverSection.width(v, q, RiverEdges.fraction(r, q, arc)) >= WIDEST || !clear(r, s, q, arc)) continue;
                rows[k] = (byte) score;
                // The jog dies out only at the next row on either side.
                for (int p = q; p >= v.start[s] && r.arcAt[p + 1] >= arc - RiverTable.ROW_BLOCKS; p--) chords[p] = true;
                for (int p = q; p <= last && r.arcAt[p] <= arc + RiverTable.ROW_BLOCKS; p++) chords[p] = true;
            }
        }
        return new BrookJogs(rows, chords);
    }

    // The strongest mark per side wins.
    static int score(RiverTable rows, int stream, int k) {
        int first = rows.start[stream], end = rows.start[stream + 1];
        int far = rock(rows, first, end, k - 3) | rock(rows, first, end, k + 3);
        int near = rock(rows, first, end, k - 2) | rock(rows, first, end, k + 2);
        int left = (far & 1) != 0 ? 4 : (near & 1) != 0 ? 3 : 0;
        int right = (far & 2) != 0 ? 4 : (near & 2) != 0 ? 3 : 0;
        return left - right;
    }

    private static int rock(RiverTable table, int first, int end, int k) {
        if (k < first || k >= end || table.causes[k] == 0
            || (table.bankLeft[k] & 255) != RiverTable.BANK_AS_GROUND
            || (table.bankRight[k] & 255) != RiverTable.BANK_AS_GROUND) return 0;
        int mark = table.causes[k] & 255;
        return ((mark & 15) == RiverTable.CAUSE_ROCK ? 1 : 0)
            | (mark >> RiverTable.CAUSE_RIGHT_SHIFT == RiverTable.CAUSE_ROCK ? 2 : 0);
    }

    /** Whether no other river and no other limb of this one lies so near that it would lose its dry ground. */
    private static boolean clear(FluvialReader r, int s, int q, double arc) {
        ChannelVectors v = r.v;
        double t = RiverEdges.fraction(r, q, arc);
        double x = v.x[q] + t * ((double) v.x[q + 1] - v.x[q]), z = v.z[q] + t * ((double) v.z[q + 1] - v.z[q]);
        int cell = ColumnComposer.channelCell(v, (int) Math.round(x), (int) Math.round(z));
        if (cell < 0) return true;
        double own = RiverSection.halfWidth(RiverSection.width(v, q, t), r.rp.minHalfWidth) + RiverEdges.amplitude(WIDEST) + APART;
        for (int k = v.cellStart[cell]; k < v.cellStart[cell + 1]; k++) {
            int p = v.cellSegment[k];
            if (r.dryAt != null && r.dryAt[p]) continue;
            double dx = (double) v.x[p + 1] - v.x[p], dz = (double) v.z[p + 1] - v.z[p];
            double f = ColumnComposer.projectionT(x - v.x[p], z - v.z[p], dx, dz, dx * dx + dz * dz);
            double ax = v.x[p] + f * dx - x, az = v.z[p] + f * dz - z, away = Math.sqrt(ax * ax + az * az);
            double need = own + RiverSection.halfWidth(RiverSection.widest(v, p), r.rp.minHalfWidth);
            if (away >= need) {
                if (!r.rp.gradedFills || away >= need + RiverEdges.amplitude(WIDEST) || !RiverEdges.active(r, p)) continue;
                int side = dz * ax - dx * az >= 0 ? 1 : -1;
                if (away >= need + toward(r, p, f, side)) continue;
            }
            // Its own line goes on from here. Only a limb that has come back is another water.
            if (r.streamOf(p) != s || Math.abs(RiverEdges.mix(r.arcAt[p], r.arcAt[p + 1], f) - arc) > 2 * away + WIDEST) return false;
        }
        return true;
    }

    // Read rock marks, not accepted jogs: the other reach may be drawn later.
    // Either row can lose its jog, so an outward move cannot cancel an inward one here.
    private static double toward(FluvialReader r, int p, double f, int side) {
        double width = RiverSection.width(r.v, p, f);
        if (width >= WIDEST) return 0;
        int s = r.streamOf(p);
        double row = RiverSection.row(r.v, r.arcAt, s, p, f);
        int i = (int) row, j = Math.min(i + 1, r.v.table.start[s + 1] - 1);
        int from = Math.max(0, side * score(r.v.table, s, i)), to = Math.max(0, side * score(r.v.table, s, j));
        double quarters = RiverEdges.mix(from, to, Planform.smooth(row - i));
        return 0.25 * quarters * Planform.smooth(WIDEST - width) * RiverEdges.amplitude(width);
    }

    /** Whether a jog reaches this chord. */
    boolean on(int q) { return chords[q]; }

    /** Blocks by which the whole channel moves towards its right bank at a place of the table. */
    double shift(FluvialReader r, int s, double row, double width) {
        int i = (int) row, from = rows[i], to = rows[Math.min(i + 1, r.v.table.start[s + 1] - 1)];
        if ((from | to) == 0 || width >= WIDEST) return 0;
        double share = 0.25 * (from + Planform.smooth(row - i) * (to - from)) * Planform.smooth(WIDEST - width);
        return share * RiverEdges.amplitude(width) * BedReach.free(r, s, row);
    }
}
