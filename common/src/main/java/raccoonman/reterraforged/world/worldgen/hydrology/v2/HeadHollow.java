package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/** A head widens into its downstream channel. Stored land keeps a short scarp behind its source. */
final class HeadHollow {
    private static final double REACH = 16;
    // Blocks from the source of new land: across the valley and behind, and down the valley.
    private static final double LEAST = 12, WIDEST = 16, LONGEST = 30;
    private static final short APRON = ColumnClass.of(0, ColumnClass.PLACE_SCREE, 0, 0);

    private HeadHollow() {}

    static void shape(FluvialReader reader, ChannelWindow window, int flags, int x, int z, double ground, BlockSample out) {
        int q = window.nearest;
        double edge = window.nearestEdge;
        // The mark is set node by node and only says that the ground was worn down. It cut the hollow off along the lattice.
        if (q < 0 || edge >= REACH || window.nearestWidth > 10 || !reader.rp.gradedFills && (flags & StoredForm.WALL) != 0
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
        if (reader.rp.gradedFills) {
            if (squared < LONGEST * LONGEST) wash(reader, window, first, v.start[stream + 1] - 1, x, z, dx, dz, ground, out);
            return;
        }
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
        lay(ground - target(water, edge, behind, length), weight, out);
    }

    /**
     * The water that leaves the ground washes out a low, wet floor. Only the land above it decides whether a wall is left behind:
     * a slope has one as high as it rises there, a meadow has none.
     */
    private static void wash(FluvialReader reader, ChannelWindow window, int first, int last, int x, int z, double dx, double dz,
                             double ground, BlockSample out) {
        var v = reader.v;
        double edge = window.nearestEdge;
        // The valley leads along the first stretch, not along the first of its short chords.
        int next = first + 1;
        while (next < last && reader.arcAt[next] - reader.arcAt[first] < WIDEST) next++;
        double ax = v.x[next] - (double) v.x[first], az = v.z[next] - (double) v.z[first];
        double run = Math.sqrt(ax * ax + az * az);
        if (run == 0) return;
        int seed = Math.round(v.x[first]) * 73856093 ^ Math.round(v.z[first]) * 19349663;
        double wide = LEAST + (WIDEST - LEAST) * ValueNoise.corner(seed, 0, 43);
        double down = (dx * ax + dz * az) / run, across = (dx * az - dz * ax) / run;
        double along = down <= 0 ? wide : wide * (1.6 + (LONGEST / WIDEST - 1.6) * ValueNoise.corner(seed, 1, 43));
        double u = down / along, w = across / wide;
        double share = Math.sqrt(u * u + w * w);
        // No river has cut a wall behind its own source.
        if (down <= 0) out.shape |= ColumnComposer.WASHED;
        if (share >= 1) return;
        // Loose ground gives way farther than firm ground. No slope is of one kind, so its wall does not stand on a circle.
        share /= 0.75 + 0.25 * Planform.smooth(1.5 * ValueNoise.at(seed, x / 11.0, z / 11.0) - 0.25);
        double weight = Planform.smooth(2 - 2 * share) * Planform.smooth(window.remaining / 6);
        // The floor keeps the relief of the land, pressed flat, and with it the lines of the hillside instead of rings round the source.
        double floor = Math.floor(reader.sectionLevel(window.nearest, window.nearestT)) + 0.6;
        double rise = (ground - floor) * (0.15 + 0.15 * Planform.smooth(edge / 10));
        double old = Double.isFinite(out.sideShare) ? out.sideShare * out.sideWide : 0;
        double extra = ground - floor - rise;
        if (weight > 0 && extra > old) out.shape |= ColumnComposer.WASHED;
        lay(extra, weight, out);
    }

    private static void lay(double extra, double weight, BlockSample out) {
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
