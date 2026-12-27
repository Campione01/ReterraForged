package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import static raccoonman.reterraforged.world.worldgen.hydrology.v2.FluvialReader.BEND_LEAD_SLOPE;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.FluvialReader.BEND_MARGIN;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.FluvialReader.BEND_TAN_CAP;

/** Builds the bend runs of stored streams and decides which streams begin at a lake outlet. */
final class StreamBends {
    private StreamBends() {}

    static FluvialReader.BendRuns bendRuns(ReadParameters rp, ChannelVectors v, boolean[] lakeOutlet) {
        return bendRuns(rp, v.start, v.x, v.z, v.water, v.width, lakeOutlet, v.table == null ? null : v);
    }

    // Both ends of a returning arm are exact copies of kept vertices. Use the existing cell
    // directory and the receiver number. A close pass without identical coordinates is not a join.
    private static void contacts(ChannelVectors v, int[] runFrom, int[] runs, double[] arc, double[] start, double[] floor) {
        for (int s = 0; s < v.streamCount; s++) {
            int parent = v.receiving[s];
            if (parent < 0 || v.isDry(s) || v.isDry(parent) || v.start[s + 1] - v.start[s] < 2) continue;
            int first = v.table.start[parent];
            if (first == v.table.start[parent + 1] || v.table.types.type()[v.table.types.pieceAt(first)] == RiverTypes.NONE) continue;
            int head = v.start[s];
            for (int side = 0; side < 2; side++) {
                int end = side == 0 ? head : v.start[s + 1] - 1;
                int cell = ColumnComposer.channelCell(v, Math.round(v.x[end]), Math.round(v.z[end]));
                if (cell < 0) continue;
                for (int i = v.cellStart[cell]; i < v.cellStart[cell + 1]; i++) {
                    int q = v.cellSegment[i];
                    if (q < v.start[parent] || q >= v.start[parent + 1] - 1
                            || v.x[q] != v.x[end] || v.z[q] != v.z[end] || v.water[q] != v.water[end]) continue;
                    pin(q, runs[parent + 1], v.water[q], runFrom, arc, start, floor);
                    if (end == head) pin(head, runs[s + 1], v.water[head], runFrom, arc, start, floor);
                }
            }
        }
    }

    private static void pin(int q, int limit, float water, int[] runFrom, double[] arc, double[] start, double[] floor) {
        int r = runFrom[q];
        if (r == limit) return;
        // In the gap before a bend only its lead can reach the pin.
        double minimum = water - BEND_LEAD_SLOPE * Math.max(0, start[r] - arc[q]);
        floor[r] = Math.max(floor[r], minimum);
    }

    /**
     * Bend runs (revision 4, round 3). Blocks on the inner side of a bend at vertex j project onto the line within
     * (hw + BEND_MARGIN) tan(theta / 2) of the vertex (theta its turning angle, hw the largest half-width at j - 1 .. j + 1): a
     * block at distance d from the line on the inner side projects onto the segment before the vertex at least d tan(theta / 2)
     * before it, onto the segment after it at least as far after it, and a 1-block step across the bisector moves the
     * projection back by at most 2 tan(theta / 2) more. The zones of all interior vertices, merged where they touch, are the runs
     * over which a wetted block takes the level at the run's downstream end; levels never rise downstream, so no step between
     * blocks of one stream raises the water.
     *
     * At a verified lake origin the straight outflow keeps its stored profile up to the first
     * turn. Extra collinear stations (e.g. depth or width pins) are not hydraulic bends.
     * Beyond that turn the same bend intervals, drops and inheritance rules still apply.
     */
    static FluvialReader.BendRuns bendRuns(ReadParameters rp, int[] streamStart, float[] x, float[] z, float[] water,
                                           float[] width, boolean[] lakeOutlet) {
        return bendRuns(rp, streamStart, x, z, water, width, lakeOutlet, null);
    }

    private static FluvialReader.BendRuns bendRuns(ReadParameters rp, int[] streamStart, float[] x, float[] z, float[] water,
                                                    float[] width, boolean[] lakeOutlet, ChannelVectors vectors) {
        int n = x.length;
        double[] arcAt = new double[n];
        int[] runFrom = new int[n];
        int[] runsOfStream = new int[streamStart.length];
        double[] start = new double[Math.max(1, n)];
        double[] end = new double[Math.max(1, n)];
        int count = 0;
        for (int s = 0; s + 1 < streamStart.length; s++) {
            int a = streamStart[s];
            int b = streamStart[s + 1] - 1;
            runsOfStream[s] = count;
            if (b < a) continue;
            arcAt[a] = 0.0;
            for (int q = a + 1; q <= b; q++) {
                double dx = (double) x[q] - x[q - 1];
                double dz = (double) z[q] - z[q - 1];
                arcAt[q] = arcAt[q - 1] + Math.sqrt(dx * dx + dz * dz);
            }
            int first = count;
            for (int j = a + 1; j < b; j++) {
                double half = bendZone(j, x, z, width, rp.minHalfWidth);
                if (!(half > 0.0)) continue;
                double lo = Math.max(0.0, arcAt[j] - half);
                double hi = Math.min(arcAt[b], arcAt[j] + half);
                // A zone centred after every earlier one ends at or after the last run's start: it merges with each run it reaches.
                while (count > first && lo <= end[count - 1]) {
                    lo = Math.min(lo, start[count - 1]);
                    hi = Math.max(hi, end[count - 1]);
                    count--;
                }
                start[count] = lo;
                end[count] = hi;
                count++;
            }
            int r = first;
            for (int q = a; q <= b; q++) {
                while (r < count && end[r] < arcAt[q]) r++;
                runFrom[q] = r;
            }
            if (lakeOutlet != null && lakeOutlet[s]) {
                java.util.Arrays.fill(runFrom, a, firstTurn(a, b, x, z), count);
            }
        }
        runsOfStream[streamStart.length - 1] = count;
        double[] level = new double[count];
        // Stored level at each run's start (in the end: how far the run lies below it) and the run's own drop.
        double[] head = new double[count];
        double[] own = new double[count];
        // The pin floor is consumed before this same slot is needed for the bend's own drop.
        if (vectors != null) {
            java.util.Arrays.fill(own, Double.NEGATIVE_INFINITY);
            contacts(vectors, runFrom, runsOfStream, arcAt, start, own);
        }
        boolean changed = false;
        for (int s = 0; s + 1 < streamStart.length; s++) {
            int a = streamStart[s];
            int b = streamStart[s + 1] - 1;
            int k = a;
            for (int r = runsOfStream[s]; r < runsOfStream[s + 1]; r++) {
                while (k < b - 1 && arcAt[k + 1] < end[r]) k++;
                double len = arcAt[k + 1] - arcAt[k];
                double f = len > 0.0 ? Math.max(0.0, Math.min(1.0, (end[r] - arcAt[k]) / len)) : 1.0;
                level[r] = water[k] + f * ((double) water[k + 1] - water[k]);
            }
            k = a;
            for (int r = runsOfStream[s]; r < runsOfStream[s + 1]; r++) {
                while (k < b - 1 && arcAt[k + 1] < start[r]) k++;
                double len = arcAt[k + 1] - arcAt[k];
                double f = len > 0.0 ? Math.max(0.0, Math.min(1.0, (start[r] - arcAt[k]) / len)) : 0.0;
                head[r] = water[k] + f * ((double) water[k + 1] - water[k]);
            }
            // Keep the existing inheritance limit on each plateau. After its last use,
            // reuse own[r + 1] for the change in allowed lowering through the gap.
            int last = runsOfStream[s + 1] - 1;
            for (int r = last; r >= runsOfStream[s]; r--) {
                double floor = vectors == null ? Double.NEGATIVE_INFINITY : Math.min(head[r], own[r]);
                own[r] = head[r] - level[r];
                if (r == last) {
                    level[r] = Math.max(level[r], floor);
                    continue;
                }
                double led = Math.min(level[r], level[r + 1] + BEND_LEAD_SLOPE * (start[r + 1] - end[r]));
                double change = 0.0;
                if (rp.bendInherit >= 0.0) {
                    double drop = head[r + 1] - level[r + 1];
                    double plateau = Math.max(led, level[r] - Math.min(own[r + 1] + rp.bendInherit, drop));
                    double right = Math.max(led, level[r] - drop);
                    if (plateau > right) {
                        change = drop - (level[r] - plateau);
                        changed = true;
                    }
                    led = plateau;
                }
                own[r + 1] = change;
                level[r] = Math.max(led, floor);
            }
            if (runsOfStream[s] < runsOfStream[s + 1]) own[runsOfStream[s]] = 0.0;
            for (int r = runsOfStream[s]; r < runsOfStream[s + 1]; r++) head[r] -= level[r];
        }
        return new FluvialReader.BendRuns(rp.bendInherit, water, arcAt, runFrom, runsOfStream,
            java.util.Arrays.copyOf(start, count), java.util.Arrays.copyOf(end, count), level, head, changed ? own : null);
    }

    static FluvialReader.BendRuns bendRuns(ReadParameters rp, int[] streamStart, float[] x, float[] z, float[] water, float[] width) {
        return bendRuns(rp, streamStart, x, z, water, width, null);
    }

    // Certification still owns the originating reach. A decoded vector has
    // no fromLake, but prependLakeVertex places its first station exactly on
    // the contributing lake control. Match that control, not a nearby shore.
    static boolean lip(ReadParameters read, float head, float origin) {
        return read.bendInherit >= 0 && Float.isFinite(origin) && head == origin;
    }

    static int firstTurn(int a, int b, float[] x, float[] z) {
        for (int q = a + 1; q < b; q++) {
            double ax = (double) x[q] - x[q - 1], az = (double) z[q] - z[q - 1];
            double bx = (double) x[q + 1] - x[q], bz = (double) z[q + 1] - z[q];
            if (ax * bz != az * bx || ax * bx + az * bz <= 0) return q;
        }
        return b;
    }

    static final class Outlet {
        final int turn;
        final double[] sum;
        volatile Boolean confirmed;

        Outlet(int turn, int samples) {
            this.turn = turn;
            sum = samples == 0 ? null : new double[samples];
        }

        static long bytes(int samples) {
            return 48L + (samples == 0 ? 0 : AdaptiveLeaves.arrayBytes(8L * samples));
        }
    }

    static boolean possibleOutlet(ReadParameters read, ChannelVectors v, int stream) {
        int a = v.start[stream];
        if (v.start[stream + 1] - a < 2 || v.kind != null && v.kind[stream] != ChannelVectors.KIND_ACTIVE) return false;
        for (int id = 0; id < v.lakeCount; id++) if (lip(read, v.water[a], v.lakeLevel[id])) return true;
        return false;
    }

    static boolean outletAt(StoredForm.Header header, TileSource tiles, ChannelVectors v, int stream) {
        if (!possibleOutlet(header.read, v, stream)) return false;
        int a = v.start[stream];
        float level = v.water[a];
        int x = (int) Math.rint((v.x[a] - header.originX) / header.spacing);
        int z = (int) Math.rint((v.z[a] - header.originZ) / header.spacing);
        if (x < 0 || z < 0 || x >= header.width || z >= header.height
            || (float) (header.originX + x * header.spacing) != v.x[a]
            || (float) (header.originZ + z * header.spacing) != v.z[a]) return false;
        var tile = tiles.tile(x / StoredForm.TILE, z / StoredForm.TILE);
        if (tile == null || tile.lake == null) return false;
        int node = (z % StoredForm.TILE + StoredForm.APRON_LO) * StoredForm.EDGE + x % StoredForm.TILE + StoredForm.APRON_LO;
        if ((tile.flags[node] & StoredForm.LAKE) == 0) return false;
        int lake = tile.lake[node] - 1;
        return lake >= 0 && lake < v.lakeCount && v.lakeNodes[lake] > 0 && lip(header.read, level, v.lakeLevel[lake]);
    }

    /** Half-length along the line of the bend zone of interior vertex j: (hw + BEND_MARGIN) tan(theta / 2), tan capped. */
    private static double bendZone(int j, float[] x, float[] z, float[] width, double minHalfWidth) {
        double ax = (double) x[j] - x[j - 1];
        double az = (double) z[j] - z[j - 1];
        double bx = (double) x[j + 1] - x[j];
        double bz = (double) z[j + 1] - z[j];
        double hw = Math.max(0.5 * Math.max(width[j - 1], Math.max(width[j], width[j + 1])), minHalfWidth);
        return bendZone(ax, az, bx, bz, hw);
    }

    static double bendZone(double ax, double az, double bx, double bz, double hw) {
        double la = Math.sqrt(ax * ax + az * az);
        double lb = Math.sqrt(bx * bx + bz * bz);
        if (la == 0.0 || lb == 0.0) return 0.0;
        double sin = Math.abs(ax * bz - az * bx);
        // tan(theta / 2) = |sin theta| / (1 + cos theta), with the lengths multiplied through.
        double den = la * lb + ax * bx + az * bz;
        double tanHalf = den * BEND_TAN_CAP > sin ? sin / den : BEND_TAN_CAP;
        return (hw + BEND_MARGIN) * tanHalf;
    }
}
