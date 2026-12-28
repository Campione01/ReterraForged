package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/** A head widens into its downstream channel. Leave a short scarp behind its source. */
final class HeadHollow {
    private static final double REACH = 16;
    private static final short APRON = ColumnClass.of(0, ColumnClass.PLACE_SCREE, 0, 0);

    private HeadHollow() {}

    static void shape(FluvialReader reader, ChannelWindow window, int flags, int x, int z, double ground, BlockSample out) {
        int q = window.nearest;
        double edge = window.nearestEdge;
        if (q < 0 || edge >= REACH || window.nearestWidth > 10 || (flags & StoredForm.WALL) != 0
                || ground < reader.h.seaLevel || ChannelBanks.gorge(reader.v, q)) return;
        var v = reader.v;
        int stream = reader.streamOf(q);
        int first = v.start[stream];
        if (v.kind != null && v.kind[stream] != ChannelVectors.KIND_ACTIVE) {
            if (v.kind[stream] != ChannelVectors.KIND_OXBOW || v.start[stream + 1] - first > 3) return;
            int last = v.start[stream + 1] - 1;
            stream = v.parent[stream];
            if (stream < 0 || v.kind[stream] != ChannelVectors.KIND_ACTIVE) return;
            first = v.start[stream];
            if (v.x[last] != v.x[first] || v.z[last] != v.z[first]) return;
        }
        if (v.width[first] != 1.5f || first + 1 >= v.start[stream + 1]) return;
        double dx = x - (double) v.x[first], dz = z - (double) v.z[first];
        double squared = dx * dx + dz * dz;
        if (squared >= 24 * 24) return;
        double length = Math.sqrt(squared);
        double ax = v.x[first + 1] - (double) v.x[first], az = v.z[first + 1] - (double) v.z[first];
        double run = Math.sqrt(ax * ax + az * az);
        if (run == 0) return;
        double behind = -(dx * ax + dz * az) / run;
        double water = reader.sectionLevel(q, window.nearestT);
        double reach = Math.min(REACH, edge + window.remaining);
        if (reach <= edge) return;
        double weight = Planform.smooth((24 - length) / 12)
            * Planform.smooth((reach - edge) / Math.min(10, reach));
        double extra = ground - target(water, edge, behind, length);
        if (extra <= 0 || weight == 0) return;
        // Blend the requested cut before the existing support, ring, terrace and exact-column limits.
        double old = Double.isFinite(out.sideShare) ? out.sideShare * out.sideWide : 0;
        if (extra > old) {
            out.sideWide = old + weight * (extra - old);
            out.sideShare = 1;
            out.shape |= ColumnComposer.VALLEY_SIDE;
        }
        if (out.rockHard < 0.5 && ColumnClass.place(out.columnClass) == ColumnClass.PLACE_SCREE) {
            out.columnClass &= ~APRON;
        }
    }

    static double target(double water, double edge, double behind, double distance) {
        double scarp = Planform.smooth((behind / Math.max(1, distance) - 0.3) / 0.6);
        return Math.floor(water) + 0.6 + edge * (0.23 + edge * 0.025) + scarp * Planform.smooth(edge / 3) * 2.5;
    }
}
