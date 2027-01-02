package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/** An exposed bar has a path of block faces to land. A diagonal touch alone leaves a shoal. */
final class GravelBar {
    private GravelBar() {}

    /** Start with the section distance. After a step the projected distance leads and the section distance is the other. */
    static boolean attached(FluvialReader reader, int stream, int x, int z, double distance, double other, BarLinks.Walk walk) {
        return attached(reader, stream, x, z, distance, other, walk, null);
    }

    static boolean attached(FluvialReader reader, int stream, int x, int z, double distance, double other, BarLinks.Walk walk,
                            BlockSample scratch) {
        // Every column takes the same steepest outward step. Increasing normalized distance precludes a cycle.
        while (true) {
            int slot = walk == null ? -1 : walk.slot(reader.identity, x, z);
            if (slot >= 0) {
                int answer = walk.answer(slot);
                if (answer != 0) return walk.finish(answer == 1);
            }
            int next = -1;
            double best = -1, direct = 0;
            for (int k = 0; k < 4; k++) {
                int nx = x + FluvialReader.OFFSET_X[k], nz = z + FluvialReader.OFFSET_Z[k];
                double d = reader.rp.softWaters ? moved(reader, stream, nx, nz, walk, scratch)
                    : outward(reader, stream, nx, nz, walk);
                if (reader.rp.softWaters ? d == Double.POSITIVE_INFINITY : d >= 1) {
                    if (slot >= 0) walk.remember(slot);
                    if (walk != null) walk.finish(true);
                    return true;
                }
                if (d > best) {
                    next = k;
                    best = d;
                    if (walk != null) direct = walk.direct;
                }
            }
            // A section subtracts the origin first, a step adds the projection first. Share only
            // if both distances stop here or both take the same first maximum.
            if (slot >= 0 && (best > distance) == (best > other)) walk.remember(slot);
            if (!(best > distance)) {
                if (walk != null) walk.finish(false);
                return false;
            }
            distance = best;
            other = direct;
            x += FluvialReader.OFFSET_X[next];
            z += FluvialReader.OFFSET_Z[next];
        }
    }

    private static double moved(FluvialReader r, int stream, int x, int z, BarLinks.Walk walk, BlockSample scratch) {
        RiverChoice choice = RiverChoice.walk(r, x, z, scratch);
        if (choice.ratio >= 1) return Double.POSITIVE_INFINITY;
        int q = choice.segment;
        if (r.streamOf(q) != stream) return -1;
        double t = choice.parameter;
        double at = RiverSection.row(r.v, r.arcAt, stream, q, t);
        double across = RiverSection.offset(r.v, q, t, x, z);
        RiverEdges edges = choice.banks(r);
        if (!RiverSection.bar(r.v.table, stream, at, edges.bank(across), across, true)) return -1;
        // The bank can bulge beyond the nominal radius. Its moving ratio can
        // have local maxima at a change of winner and strand an entire row.
        // Walk the original outward gradient but test membership on the new bank.
        double radial = Math.abs(across) / RiverSection.halfWidth(choice.width, r.rp.minHalfWidth);
        if (walk != null) walk.direct = radial;
        return radial;
    }

    private static double outward(FluvialReader reader, int stream, int x, int z, BarLinks.Walk walk) {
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
        double across = RiverSection.offset(v, best, at, x, z);
        if (!RiverSection.bar(v.table, stream, row, half, across)) return -1;
        if (walk != null) walk.direct = Math.abs(across) / half;
        return distance;
    }

    /** On a dropping reach an adjoining wet block can stand higher than the bar's own section. */
    static double seal(FluvialReader reader, int x, int z, double level, BlockSample out) {
        for (int k = 0; k < 4; k++) {
            int nx = x + FluvialReader.OFFSET_X[k], nz = z + FluvialReader.OFFSET_Z[k];
            double neighbor;
            if (reader.rp.softWaters) {
                RiverChoice choice = RiverChoice.scan(reader, nx, nz, out, true, RingProjections.at(reader, out));
                // A wet winner can only lose its water to a deposit, never
                // transfer the column to a higher reach.
                if (choice.ratio < 1 && reader.effectiveLevel(choice.segment, choice.parameter) <= level) continue;
                neighbor = choice.neighbor(reader, nx, nz, out, true);
            } else neighbor = ChannelBanks.channelWater(reader, nx, nz, out, true);
            level = Math.max(level, neighbor);
        }
        return level;
    }
}
