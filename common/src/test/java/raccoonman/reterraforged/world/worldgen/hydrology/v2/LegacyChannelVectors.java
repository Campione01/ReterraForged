package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/**
 * Test oracle from 4762d9fa ChannelVectors.java:20-25,210-433. Retain the original boolean
 * pin/keep arrays, tolerances and forward fill. Read the dense columns directly from the
 * input streams so neither side borrows the other's stored vertices or index.
 */
final class LegacyChannelVectors {
    private static final int INDEX_CELL = 32;
    private static final byte END_JOIN = 0, END_OCEAN = 1, END_LAKE = 2, END_CLOSED = 3;

    /** Largest distance of a dropped vertex from the chord of its kept neighbours, blocks (revision 4: 0.15, was 0.05;
     * depth 0.05, was 0.01; width 0.1, was 0.02). */
    static final double THIN_POSITION = 0.15;
    /** Largest level difference at a dropped vertex, blocks (1/1024: far below the 1/16 block of the stored final elevation). */
    static final double THIN_LEVEL = 1.0 / 1024.0;
    static final double THIN_DEPTH = 0.05;
    static final double THIN_WIDTH = 0.1;
    /** Longest kept segment, blocks: long segments would list their bounding box in many index cells they do not reach. */
    static final double THIN_MAX_LENGTH = 64.0;

    static double reach(ReadParameters rp, double w) {
        double halfWidth = Math.max(0.5 * w, rp.minHalfWidth);
        double reach = bankReach(rp, w, halfWidth);
        return rp.lakeStrip > 0.0 ? Math.max(reach, halfWidth + rp.lakeStrip) : reach;
    }

    static double bankReach(ReadParameters rp, double w, double halfWidth) {
        return halfWidth + Math.max(rp.bankBlendWidths * w, rp.minBankBlocks) + rp.waterSearch + 1.0;
    }

    /** Float stations used by both the writer and terminal checks. The latter vary depth as they cut the bed. */
    static void storeActive(double[][] rows, int offset, float[] x, float[] z, float[] water, float[] depth, float[] width) {
        float prev = Float.POSITIVE_INFINITY;
        for (int q = 0; q < rows[0].length; q++) {
            int g = offset + q;
            x[g] = (float) rows[0][q];
            z[g] = (float) rows[1][q];
            // Rounding to float must not make a level rise downstream.
            water[g] = Math.min((float) rows[2][q], prev);
            prev = water[g];
            if (depth != null) depth[g] = (float) (rows[2][q] - rows[3][q]);
            width[g] = (float) rows[4][q];
        }
    }

    static ChannelVectors build(ChannelNetwork net, ErosionState st, ReadParameters rp, double originX, double originZ) {
        int active = net.streams.size();
        int streams = active + net.relicts.size();
        int[] fullStart = new int[streams + 1];
        for (int s = 0; s < active; s++) fullStart[s + 1] = fullStart[s] + net.streams.get(s).x.length;
        for (int s = active; s < streams; s++) fullStart[s + 1] = fullStart[s] + net.relicts.get(s - active).x.length;
        int full = fullStart[streams];
        float[] fx = new float[full];
        float[] fz = new float[full];
        float[] fwater = new float[full];
        float[] fdepth = new float[full];
        float[] fwidth = new float[full];
        float[] fshoulder = null;
        int[] order = new int[streams];
        int[] receiving = new int[streams];
        byte[] end = new byte[streams];
        byte[] kind = streams > active ? new byte[streams] : null;
        int[] parent = streams > active ? new int[streams] : null;
        float[] age = streams > active ? new float[streams] : null;
        if (parent != null) java.util.Arrays.fill(parent, 0, active, -1);
        // Relict reaches (revision 5c): one level on every vertex; an open branch ends on its parent's vertex, at the level
        // that vertex is stored with.
        for (int s = active; s < streams; s++) {
            Planform.Relict rel = net.relicts.get(s - active);
            ChannelNetwork.Stream of = net.streams.get(rel.stream);
            boolean open = rel.kind == Planform.OPEN_BRANCH;
            kind[s] = rel.kind;
            parent[s] = rel.stream;
            age[s] = (float) rel.age;
            order[s] = of.order;
            receiving[s] = open ? rel.stream : -1;
            end[s] = open ? END_JOIN : END_CLOSED;
            float level = (float) rel.level;
            if (open) {
                // The parent's level at the join vertex as the parent stores it (the running minimum of its float levels).
                float prev = Float.POSITIVE_INFINITY;
                for (int q = 0; q <= rel.joinVertex; q++) prev = Math.min((float) of.water[q], prev);
                level = prev;
            }
            int m = rel.x.length;
            for (int q = 0; q < m; q++) {
                int g = fullStart[s] + q;
                boolean join = open && q == m - 1;
                fx[g] = (float) (join ? of.x[rel.joinVertex] : rel.x[q]);
                fz[g] = (float) (join ? of.z[rel.joinVertex] : rel.z[q]);
                fwater[g] = level;
                fdepth[g] = (float) rel.depth[q];
                fwidth[g] = (float) rel.width[q];
            }
        }
        for (int s = 0; s < active; s++) {
            ChannelNetwork.Stream sm = net.streams.get(s);
            if (sm.shoulder != null) {
                if (fshoulder == null) {
                    fshoulder = new float[full];
                    java.util.Arrays.fill(fshoulder, Float.NaN);
                }
                System.arraycopy(sm.shoulder, 0, fshoulder, fullStart[s], sm.shoulder.length);
            }
            ChannelNetwork.Reach last = net.reaches.get(sm.reaches[sm.reaches.length - 1]);
            order[s] = sm.order;
            receiving[s] = sm.receivingStream;
            end[s] = last.oceanMouth ? END_OCEAN : last.lakeMouth ? END_LAKE : END_JOIN;
            storeActive(new double[][] {sm.x, sm.z, sm.water, sm.bed, sm.width}, fullStart[s],
                fx, fz, fwater, fdepth, fwidth);
        }
        // Vertices a tributary ends on stay (the tributary's last vertex is a copy of one of its receiver's vertices).
        boolean[] pinned = new boolean[full];
        if (fshoulder != null) {
            for (int q = 0; q < full; q++) if (Float.isFinite(fshoulder[q])) {
                pinned[q] = true;
                if (q > 0) pinned[q - 1] = true;
                if (q + 1 < full) pinned[q + 1] = true;
            }
        }
        if (net.params.c4Hydraulics) {
            for (int s = 0; s < active; s++) {
                var stream = net.streams.get(s);
                for (int q = 0, span = 0; q < stream.param.length; q++) {
                    double at = stream.param[q];
                    while (span < stream.phaseLinks.size() && stream.phaseLinks.get(span).end() < at) span++;
                    if (at <= stream.headTaperEnd || at >= stream.terminalRepairStart
                            || q >= stream.mouthVertex || span < stream.phaseLinks.size() && stream.phaseLinks.get(span).start() <= at) {
                        pinned[fullStart[s] + q] = true;
                    }
                }
            }
        }
        for (int s = 0; s < streams; s++) {
            int r = receiving[s];
            if (r < 0) continue;
            int lastQ = fullStart[s + 1] - 1;
            for (int q = fullStart[r]; q < fullStart[r + 1]; q++) {
                if (fx[q] == fx[lastQ] && fz[q] == fz[lastQ]) pinned[q] = true;
            }
        }
        boolean[] keep = new boolean[full];
        int[] start = new int[streams + 1];
        for (int s = 0; s < streams; s++) {
            int a = fullStart[s];
            int b = fullStart[s + 1] - 1;
            keep[a] = true;
            keep[b] = true;
            int i = a;
            while (i < b) {
                int k = i + 1;
                while (k < b && !pinned[k] && chordFits(fx, fz, fwater, fdepth, fwidth, i, k + 1)) k++;
                keep[k] = true;
                i = k;
            }
            int kept = 0;
            for (int q = a; q <= b; q++) if (keep[q]) kept++;
            start[s + 1] = start[s] + kept;
        }
        int total = start[streams];
        float[] x = new float[total];
        float[] z = new float[total];
        float[] water = new float[total];
        float[] depth = new float[total];
        float[] width = new float[total];
        float[] shoulder = fshoulder == null ? null : new float[total];
        for (int q = 0, g = 0; q < full; q++) {
            if (!keep[q]) continue;
            x[g] = fx[q];
            z[g] = fz[q];
            water[g] = fwater[q];
            depth[g] = fdepth[q];
            width[g] = fwidth[q];
            if (shoulder != null) shoulder[g] = fshoulder[q];
            g++;
        }
        float[] lakeLevel = new float[st.lakeCount];
        int[] lakeNodes = new int[st.lakeCount];
        for (int k = 0; k < st.lakeCount; k++) lakeLevel[k] = st.lakeLevel[k];
        for (int i = 0; i < st.lattice.size; i++) if (st.lakeId.get(i) >= 0) lakeNodes[st.lakeId.get(i)]++;

        Lattice lat = st.lattice;
        int cellsX = (int) Math.ceil((lat.width - 1) * lat.spacing / INDEX_CELL) + 1;
        int cellsZ = (int) Math.ceil((lat.height - 1) * lat.spacing / INDEX_CELL) + 1;
        int[] count = new int[cellsX * cellsZ + 1];
        for (int pass = 0; pass < 2; pass++) {
            int[] fill = pass == 1 ? new int[cellsX * cellsZ] : null;
            int[] seg = pass == 1 ? new int[count[cellsX * cellsZ]] : null;
            for (int s = 0; s < streams; s++) {
                for (int q = start[s]; q + 1 < start[s + 1]; q++) {
                    double r = reach(rp, Math.max(width[q], width[q + 1]));
                    int ax = Math.max(0, (int) Math.floor((Math.min(x[q], x[q + 1]) - r - originX) / INDEX_CELL));
                    int bx = Math.min(cellsX - 1, (int) Math.floor((Math.max(x[q], x[q + 1]) + r - originX) / INDEX_CELL));
                    int az = Math.max(0, (int) Math.floor((Math.min(z[q], z[q + 1]) - r - originZ) / INDEX_CELL));
                    int bz = Math.min(cellsZ - 1, (int) Math.floor((Math.max(z[q], z[q + 1]) + r - originZ) / INDEX_CELL));
                    for (int cz = az; cz <= bz; cz++) {
                        for (int cx = ax; cx <= bx; cx++) {
                            int c = cz * cellsX + cx;
                            if (pass == 0) count[c + 1]++;
                            else seg[count[c] + fill[c]++] = q;
                        }
                    }
                }
            }
            if (pass == 0) {
                for (int c = 0; c < cellsX * cellsZ; c++) count[c + 1] += count[c];
            } else {
                return new ChannelVectors(start, x, z, water, depth, width, order, receiving, end, kind, parent, age, lakeLevel,
                    lakeNodes, originX, originZ, cellsX, cellsZ, count, seg, shoulder);
            }
        }
        throw new IllegalStateException();
    }

    /** True when the chord from vertex i to vertex j reproduces every vertex between them within the thinning tolerances. */
    private static boolean chordFits(float[] x, float[] z, float[] water, float[] depth, float[] width, int i, int j) {
        double ex = x[j] - x[i];
        double ez = z[j] - z[i];
        double len2 = ex * ex + ez * ez;
        if (len2 == 0.0 || len2 > THIN_MAX_LENGTH * THIN_MAX_LENGTH) return false;
        for (int m = i + 1; m < j; m++) {
            double px = x[m] - x[i];
            double pz = z[m] - z[i];
            double t = (px * ex + pz * ez) / len2;
            if (t < 0.0 || t > 1.0) return false;
            double dx = px - t * ex;
            double dz = pz - t * ez;
            if (dx * dx + dz * dz > THIN_POSITION * THIN_POSITION) return false;
            if (Math.abs(water[i] + t * (water[j] - water[i]) - water[m]) > THIN_LEVEL) return false;
            if (Math.abs(depth[i] + t * (depth[j] - depth[i]) - depth[m]) > THIN_DEPTH) return false;
            if (Math.abs(width[i] + t * (width[j] - width[i]) - width[m]) > THIN_WIDTH) return false;
        }
        return true;
    }
}
