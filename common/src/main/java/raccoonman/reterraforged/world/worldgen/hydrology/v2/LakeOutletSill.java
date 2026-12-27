package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/** A gravel lip passes the lake's water plane unchanged. Only the original channel narrows. */
public final class LakeOutletSill {
    private static final double RAPID_GRADE = 0.008;
    static final double RUN = 150;
    private static final double THROAT = 0.78;

    private LakeOutletSill() {}

    private static boolean outlet(ChannelNetwork net, ChannelNetwork.Stream river) {
        return river.x.length > 1 && river.forkStation < 0 && net.reaches.get(river.reaches[0]).fromLake >= 0;
    }

    public static void shape(ChannelNetwork network, boolean report) {
        int count = 0, rapids = 0, x = 0, z = 0;
        double widest = 0;
        for (var river : network.streams) {
            if (!outlet(network, river)) continue;
            count++;
            double width = river.width[0];
            boolean steep = steep(river);
            if (steep) rapids++;
            if (width > widest) {
                widest = width;
                x = (int) Math.round(river.x[0]);
                z = (int) Math.round(river.z[0]);
            }
            double at = 0;
            for (int i = 0; i < river.x.length && at <= Math.max(RUN, 3 * width); i++) {
                if (i > 0) at += step(river, i);
                double blend = 1 - Planform.smooth(Math.clamp(at / width - 2, 0, 1));
                double depth = river.water[i] - river.bed[i];
                river.width[i] *= 1 - (1 - THROAT) * blend;
                double sill = Math.min(1.75, Math.max(1, depth));
                double target = depth + blend * (sill - depth);
                if (steep && at <= RUN && at > width) {
                    double strength = rapid(at, width);
                    target += (1 - blend) * strength * (1.0 - target);
                }
                river.bed[i] = river.water[i] - target;
            }
        }
        if (report && Boolean.getBoolean("rtf.fluvial.memoryMetrics")) {
            System.err.println("RTF_SILLS outlets=" + count + " rapids=" + rapids + " x=" + x + " z=" + z + " width=" + widest);
        }
    }

    private static boolean steep(ChannelNetwork.Stream river) {
        double at = 0, level = river.water[0];
        for (int i = 1; i < river.x.length && at < RUN; i++) {
            double span = step(river, i);
            if (span <= 0) continue;
            double used = Math.min(span, RUN - at);
            level = river.water[i - 1] + used / span * (river.water[i] - river.water[i - 1]);
            at += used;
        }
        return at > 0 && river.water[0] - level >= RAPID_GRADE * at;
    }

    private static double step(ChannelNetwork.Stream river, int i) {
        double dx = river.x[i] - river.x[i - 1], dz = river.z[i] - river.z[i - 1];
        return Math.sqrt(dx * dx + dz * dz);
    }

    private static double rapid(double at, double width) {
        double phase = at / Math.max(9, width) + 0.25 * StrictMath.sin(at * 0.09);
        return Planform.smooth(Math.clamp(1.6 - 4 * Math.abs(phase - Math.rint(phase)), 0, 1));
    }

    static void rows(RiverTable table, ChannelVectors v, ChannelNetwork net) {
        for (int s = 0; s < net.streams.size(); s++) {
            var river = net.streams.get(s);
            if (!outlet(net, river)) continue;
            boolean steep = steep(river);
            double width = v.width[v.start[s]] / THROAT;
            for (int row = table.start[s]; row < table.start[s + 1]; row++) {
                double at = (row - table.start[s]) * (double) RiverTable.ROW_BLOCKS;
                if (at > RUN) break;
                if (at <= width) {
                    table.reach[row] = (byte) (row == table.start[s] ? ColumnClass.PLACE_ROCK : ColumnClass.PLACE_RIFFLE);
                } else if (steep) {
                    table.reach[row] = (byte) (rapid(at, width) > 0.5 ? ColumnClass.PLACE_STEP : ColumnClass.PLACE_POOL);
                } else break;
                table.grain[row] = (byte) ((ColumnClass.STRENGTH_MAX << RiverTable.GRAIN_STRENGTH_SHIFT)
                    | (at <= width ? ColumnClass.GRAIN_COARSE_GRAVEL : ColumnClass.GRAIN_ROCK));
                table.deepBy[row] = table.deepAt[row] = 0;
                table.islandHalf[row] = 0;
                if (table.island2Half != null) table.island2Half[row] = 0;
            }
        }
    }

    /** Blend back into the lake floor. The lake mask always decides the shoreline. */
    static double bed(FluvialReader r, StoredForm.Tile tile, int x, int z, int lake, double level, double bed, int first, boolean basin) {
        var v = r.v;
        int[] ends = r.derived().lakeEnds();
        for (int k = first; k < ends.length && v.water[ends[k]] == level; k++) {
            int q = ends[k];
            if (v.start[r.streamOf(q)] != q) continue;
            double dx = (double) v.x[q + 1] - v.x[q], dz = (double) v.z[q + 1] - v.z[q];
            double len = Math.sqrt(dx * dx + dz * dz);
            if (len == 0) continue;
            double a = x - v.x[q], b = z - v.z[q];
            double width = v.width[q] / THROAT;
            double along = (dx * a + dz * b) / (width * len);
            double side = Math.abs(dx * b - dz * a) / (width * len);
            double raised;
            if (basin) {
                // A narrow sill can stand above a deep bowl. Grade the toe in blocks from
                // the rounded end of the throat, independently of the depth below.
                double end = Math.max(0, Math.abs(along) - 0.5);
                double distance = width * Math.max(0, Math.sqrt(end * end + side * side) - 0.5);
                raised = Math.max(bed, level - 1.75 - distance);
            } else {
                double blend = Planform.smooth(Math.clamp(Math.min(2 - Math.abs(along), 2 - 2 * side), 0, 1));
                raised = bed + blend * Math.max(0, level - 1.75 - bed);
            }
            if (raised != bed && LakeColumns.lakeAt(r, Math.round(v.x[q]), Math.round(v.z[q]), tile) == lake) {
                if (LakeEnds.drowned(r, r.streamOf(q))) continue;
                bed = raised;
            }
        }
        return bed;
    }
}
