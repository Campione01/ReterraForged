package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/** The end of a river where a mouth goes on: its last section runs out into the dug bed, and its round end does not lie smooth. */
final class MouthSeam {
    /** The river's last section takes hold of a margin carved in dry land from this depth on, and fully so many blocks deeper. */
    static final double LIP = .85, LIP_RUN = 1.75;

    private MouthSeam() {}

    static double hold(double depth) { return MouthFans.smooth((depth - LIP) / LIP_RUN); }

    // Beyond the last projection every bearing reads the same row. Ripple only the
    // submerged flank between its three-block shelf and the wet edge, never the lip.
    static void hollow(FluvialReader r, int x, int z, double base, BlockSample out) {
        int s = out.stream, q = out.waterSegment;
        var v = r.v;
        if (q < 0 || s < 0 || out.waterParameter != 1 || q + 2 != v.start[s + 1]
                || v.end[s] != ChannelVectors.END_OCEAN || v.tapers != null && v.tapers[s] > 0
                || out.exactColumn != null && !out.exactColumn.sectionOnly()
                || DeltaColumns.higherWaterBlock(out.water, r.h.seaLevel) || v.deltas != null && v.deltas.at(x, z, out) != 0) return;
        double depth = out.water - out.bed;
        double room = Math.min(depth - 1, 3 - depth);
        if (room <= 0) return;
        double dx = v.x[q + 1] - v.x[q], dz = v.z[q + 1] - v.z[q];
        double along = (x - v.x[q + 1]) * dx + (z - v.z[q + 1]) * dz;
        if (along <= 0) return;
        double fade = MouthFans.smooth(along / (6 * Math.hypot(dx, dz)));
        int key = RiverEdges.key(v, v.start[s]);
        double u = .8 * x + .6 * z, w = .8 * z - .6 * x;
        double ripple = .62 * ShoreCurve.noise(key, u, w, 13) + .38 * ShoreCurve.noise(key + 1, u, w, 6);
        out.height = out.bed = out.bed + fade * room * ripple;
        out.correction = out.height - base;
    }

    static void bed(FluvialReader r, int stream, double width, int goalX, int goalZ,
                    int x, int z, double base, BlockSample out) {
        if (DeltaColumns.higherWaterBlock(out.water, r.h.seaLevel)) return;
        double depth = carried(r, stream, width, goalX, goalZ, x, z, out.water - out.height, out.landform == BlockSample.CHANNEL, out);
        if (Double.isNaN(depth)) return;
        out.height = out.bed = out.water - depth;
        out.correction = out.height - base;
    }

    /**
     * How deep a dug column is read, blocks, once the last section of the river has run out into it. NaN beyond the runout. The writer of a
     * cut asks this too.
     *
     * @param depth   as it is written, blocks below the water
     * @param river   the column lies in the river's own water
     * @param scratch its edges are used, nothing else in it changes
     */
    static double carried(FluvialReader r, int stream, double width, int goalX, int goalZ,
                          int x, int z, double depth, boolean river, BlockSample scratch) {
        // Continue the actual transverse section. Radius from the final vertex
        // describes a cap and would raise both sides of the trough across the cut.
        ChannelVectors v = r.v;
        int end = v.start[stream + 1] - 1;
        double u = x - (double) v.x[end], w = z - (double) v.z[end];
        double dx = goalX - (double) v.x[end], dz = goalZ - (double) v.z[end];
        double way = Math.hypot(dx, dz);
        double along = u * dx + w * dz;
        if (way == 0 || along < 0 || along >= width * way) return Double.NaN;
        double ax = (double) v.x[end] - v.x[end - 1], az = (double) v.z[end] - v.z[end - 1];
        double length = Math.hypot(ax, az);
        if (length == 0) return Double.NaN;
        double t = MouthFans.smooth(along / (width * way));
        double across = (1 - t) * (ax * w - az * u) / length + t * (dx * w - dz * u) / way;
        double incoming = RiverSection.mouth(r, stream, x, z, across, scratch);
        double weight = 1 - t;
        // The margin carved in dry land already meets its own bank at one block.
        if (!river) weight *= hold(depth);
        return depth + weight * (incoming - depth);
    }
}
