package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/** The face-connected cells of a brook chord, queried in either order without a raster. */
final class BrookPath {
    static final double CORE_BLOCKS = .8;

    private BrookPath() {}

    // Keep the feeding row liquid too. A frozen source just above a drop
    // can starve a falling sheet even when the face itself is ice-free.
    static boolean liquid(RiverTable table, int stream, int row, double width, double across) {
        return width < 8 && Math.abs(across) <= CORE_BLOCKS || byFall(table, stream, row);
    }

    static boolean byFall(RiverTable table, int stream, int row) {
        int last = table.start[stream + 1] - 1;
        return RiverSill.crest(table, row) || row < last && RiverSill.crest(table, row + 1)
            || row + 1 < last && RiverSill.crest(table, row + 2)
            || row > table.start[stream] && RiverSill.crest(table, row - 1);
    }

    // A crossed cell lies within sqrt(1/2) of the chord. Even at full
    // swing these cells are inside both banks before the deposits vote.
    static boolean reserved(FluvialReader r, int q, double width, double across, int x, int z) {
        return FallRules.enabled(r.rp) && width < 8 && Math.abs(across) <= CORE_BLOCKS
            && RiverEdges.active(r, q) && follows(r, q, x, z);
    }

    // The projection can give a shared corner to the chord ending there
    // even when the following chord supplies the connecting face.
    static boolean follows(FluvialReader r, int q, int x, int z) {
        var v = r.v;
        if (crosses(v, q, x, z)) return true;
        int s = r.streamOf(q);
        int before = q - 1, after = q + 1;
        while (before >= v.start[s] && RiverSection.point(v, before)) before--;
        while (after < v.start[s + 1] - 1 && RiverSection.point(v, after)) after++;
        return before >= v.start[s] && crosses(v, before, x, z)
            || after < v.start[s + 1] - 1 && crosses(v, after, x, z);
    }

    static boolean crosses(ChannelVectors v, int q, int x, int z) {
        double ax = (double) v.x[q] - x, az = (double) v.z[q] - z;
        double bx = (double) v.x[q + 1] - x, bz = (double) v.z[q + 1] - z;
        // Match the solver's Math.round at vertices on a cell boundary.
        if (Math.min(ax, bx) >= .5 || Math.max(ax, bx) < -.5
                || Math.min(az, bz) >= .5 || Math.max(az, bz) < -.5) return false;
        double dx = bx - ax, dz = bz - az;
        if (dx == 0 || dz == 0) return true;
        // Project the square on the chord normal. At an exact corner take
        // the east cell of the two possible bridges, even on the return trip.
        double side = dx * az - dz * ax;
        if (dz < 0) side = -side;
        double reach = .5 * (Math.abs(dx) + Math.abs(dz));
        return side > -reach && side <= reach;
    }
}
