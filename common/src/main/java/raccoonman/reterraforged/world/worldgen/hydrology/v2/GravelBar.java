package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/** An exposed bar has a path of block faces to land. A diagonal touch alone leaves a shoal. */
final class GravelBar {
    private GravelBar() {}

    static boolean attached(FluvialReader reader, int stream, int x, int z, double distance) {
        // Every column takes the same steepest outward step. Increasing normalized distance precludes a cycle.
        while (true) {
            int next = -1;
            for (int k = 0; k < 4; k++) {
                double d = outward(reader, stream, x + FluvialReader.OFFSET_X[k], z + FluvialReader.OFFSET_Z[k]);
                if (d >= 1) return true;
                if (d > distance) {
                    next = k;
                    distance = d;
                }
            }
            if (next < 0) return false;
            x += FluvialReader.OFFSET_X[next];
            z += FluvialReader.OFFSET_Z[next];
        }
    }

    private static double outward(FluvialReader reader, int stream, int x, int z) {
        var v = reader.v;
        int cell = ColumnComposer.channelCell(v, x, z);
        if (cell < 0) return 1;
        int best = -1;
        double at = 0, distance = 1, half = 0;
        for (int k = v.cellStart[cell]; k < v.cellStart[cell + 1]; k++) {
            int q = v.cellSegment[k];
            if (reader.dryAt != null && reader.dryAt[q]) continue;
            // The packed cell reaches well beyond the wet band. Only a wet segment can beat 1 here.
            double reach = RiverSection.halfWidth(RiverSection.widest(v.width, q, true), reader.rp.minHalfWidth) + 1;
            if (x < Math.min(v.x[q], v.x[q + 1]) - reach || x > Math.max(v.x[q], v.x[q + 1]) + reach
                    || z < Math.min(v.z[q], v.z[q + 1]) - reach || z > Math.max(v.z[q], v.z[q + 1]) + reach) continue;
            double ax = v.x[q], az = v.z[q], dx = v.x[q + 1] - ax, dz = v.z[q + 1] - az;
            double t = ColumnComposer.projectionT(x - ax, z - az, dx, dz, dx * dx + dz * dz);
            double u = ax + t * dx - x, w = az + t * dz - z;
            double radius = RiverSection.halfWidth(RiverSection.width(v, q, t), reader.rp.minHalfWidth);
            double d = Math.sqrt(u * u + w * w) / radius;
            if (d < distance) {
                distance = d;
                at = t;
                best = q;
                half = radius;
            }
        }
        if (best < 0) return 1;
        if (reader.streamOf(best) != stream) return -1;
        double row = RiverSection.row(v, reader.arcAt, stream, best, at);
        return RiverSection.bar(v.table, stream, row, half, RiverSection.offset(v, best, at, x, z)) ? distance : -1;
    }

    /** On a dropping reach an adjoining wet block can stand higher than the bar's own section. */
    static double seal(FluvialReader reader, int x, int z, double level, BlockSample out) {
        for (int k = 0; k < 4; k++) {
            double neighbor = ChannelBanks.channelWater(reader, x + FluvialReader.OFFSET_X[k], z + FluvialReader.OFFSET_Z[k], out, true);
            level = Math.max(level, neighbor);
        }
        return level;
    }
}
