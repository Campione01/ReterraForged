package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/** The last active chord and the short standing pool at the head of a dry river share one shore. */
final class EndPools {
    static final double RUNOUT = 12;

    private EndPools() {}

    // Change the winning section only. A bank can take back water here,
    // but a losing reach behind it cannot supply a different level.
    static double pull(FluvialReader r, int s, int q, double t, int x, int z) {
        var v = r.v;
        if (v.table == null) return 0;
        if (v.kind != null && v.kind[s] == ChannelVectors.KIND_OXBOW) {
            int dry = v.parent[s];
            if (dry >= 0 && v.kind[dry] == ChannelVectors.KIND_DRY_RIVER && q == v.start[s]
                    && v.x[q] == v.x[v.start[dry]] && v.z[q] == v.z[v.start[dry]]) {
                return tip(v, dry, x, z, -t * r.arcAt[q + 1]);
            }
            return 0;
        }
        if (v.kind != null && v.kind[s] != ChannelVectors.KIND_ACTIVE) return 0;
        int end = v.start[s + 1] - 1;
        double w = v.width[end];
        if (r.arcAt[end] - r.arcAt[q + 1] > 1.5 * w) return 0;
        double back = r.arcAt[end] - (r.arcAt[q] + t * (r.arcAt[q + 1] - r.arcAt[q]));
        int next = v.receiving[s];
        if (next >= 0 && v.kind != null && v.kind[next] == ChannelVectors.KIND_DRY_RIVER
                && v.x[end] == v.x[v.start[next]] && v.z[end] == v.z[v.start[next]]) {
            return tip(v, next, x, z, back);
        }
        if (v.end[s] != ChannelVectors.END_OCEAN || w < 8 || back >= w || v.tapers != null && v.tapers[s] != 0
                || !shared(r, end) || v.fans != null && v.fans.continues(s)) return 0;
        // Keep both inflows to a common pool. Only the wider section has
        // a visible cap beyond the two centre lines.
        double wave = ripple(RiverEdges.key(v, end), x, z);
        double loss = .21 + .20 * wave;
        // Follow the approach over a third of a width. A very short
        // final chord can point across the basin instead of into it.
        int a = RiverEdges.segment(r, s, r.arcAt[end] - w / 3);
        double dx = v.x[end] - v.x[a], dz = v.z[end] - v.z[a];
        double u = x - v.x[end], h = z - v.z[end];
        double scale = Math.sqrt((dx * dx + dz * dz) * Math.max(.01 * w * w, u * u + h * h));
        if (scale > 0) {
            double along = (dx * u + dz * h) / scale;
            double side = (dx * h - dz * u) / scale;
            double longer = Planform.smooth(1 - Math.abs((side + .13) / .49));
            double shorter = Planform.smooth(1 - Math.abs((side - .59) / .44));
            double rim = .405 - .31 * longer - .20 * shorter - .145 * wave;
            loss += (Math.max(.025, rim) - loss) * Planform.smooth((along - .20) / .61);
        }
        return loss * Planform.smooth(1 - back / w);
    }

    private static double tip(ChannelVectors v, int dry, int x, int z, double back) {
        int a = v.start[dry];
        double w = v.width[a];
        if (w <= 3 || back >= 1.5 * w) return 0;
        double loss = .67 + .26 * ripple(RiverEdges.key(v, a), x, z);
        return Math.min(1 - 3 / w, loss) * Planform.smooth((1.5 * w - back) / (1.5 * w + 4));
    }

    // The index cell at the common vertex contains both final chords.
    // Keep ordinary mouths, cut channels and their deposits intact.
    private static boolean shared(FluvialReader r, int end) {
        var v = r.v;
        int x = Math.round(v.x[end]), z = Math.round(v.z[end]);
        if (v.deltas != null && v.deltas.at(x, z) != 0) return false;
        int cell = ColumnComposer.channelCell(v, x, z);
        if (cell < 0) return false;
        for (int k = v.cellStart[cell]; k < v.cellStart[cell + 1]; k++) {
            int b = v.cellSegment[k] + 1;
            if (v.x[b] != v.x[end] || v.z[b] != v.z[end] || v.width[b] >= v.width[end]) continue;
            int other = r.streamOf(b - 1);
            if (b == v.start[other + 1] - 1 && v.end[other] == ChannelVectors.END_OCEAN
                    && (v.kind == null || v.kind[other] == ChannelVectors.KIND_ACTIVE) && (v.tapers == null || v.tapers[other] == 0)) return true;
        }
        return false;
    }

    // Let the bed rise to one wet layer at the pulled-in edges. Keep the dry sill beyond.
    static double bed(FluvialReader r, int s, int q, double t, int x, int z, double nd, double level, double bed) {
        double loss = pull(r, s, q, t, x, z);
        if (loss <= 0 || bed >= level - 1) return bed;
        if (r.v.end[s] == ChannelVectors.END_OCEAN) {
            // nd already follows the lobed shore. Shift the deep water
            // off the centre without moving either wet edge.
            int e = r.v.start[s + 1] - 1;
            double w = r.v.width[e];
            int a = RiverEdges.segment(r, s, r.arcAt[e] - w / 3);
            double dx = r.v.x[e] - r.v.x[a], dz = r.v.z[e] - r.v.z[a];
            double lateral = (dx * (z - r.v.z[e]) - dz * (x - r.v.x[e])) / (Math.max(1, Math.sqrt(dx * dx + dz * dz)) * w);
            double slope = Planform.smooth(nd + .55 * lateral * (1 - nd));
            double back = r.arcAt[e] - (r.arcAt[q] + t * (r.arcAt[q + 1] - r.arcAt[q]));
            double rise = (.08 + .92 * slope) * Planform.smooth(1 - back / w);
            return bed + (level - 1 - bed) * rise;
        }
        double side = Planform.smooth((nd - .35) / .65);
        double fill = loss + (1 - loss) * side * Planform.smooth(6 * loss);
        return bed + fill * (level - 1 - bed);
    }

    // A dry channel keeps the bed that its river has left. Only at the last pool the sand
    // runs out in uneven tongues along it. Leave the outer shoulders there to the local soil.
    static double groove(FluvialReader r, int q, double t, int x, int z, double ratio) {
        var v = r.v;
        double width = RiverSection.width(v, q, t);
        int s = r.streamOf(q);
        double arc = r.arcAt[q] + t * (r.arcAt[q + 1] - r.arcAt[q]);
        if (arc >= 1.6 * width || v.table == null || v.table.reach[v.table.start[s]] != ColumnClass.PLACE_STEP) return ratio;
        // If the next inflow meets the sill itself, the whole section
        // is the dry separator. There is no downstream incision to narrow.
        if (r.arcAt[v.start[s + 1] - 1] <= DryRivers.sillEnd(r, v.start[s])) return ratio;
        double patch = ShoreCurve.noise(RiverEdges.key(v, v.start[s]), .8 * x + .6 * z, .8 * z - .6 * x, 4);
        double sand = Math.clamp((RiverSection.right(v, q, x, z) ? .43 : .69) + .35 * patch, .24, .94);
        return ratio / (1 + (sand - 1) * Planform.smooth(1 - arc / (1.6 * width)));
    }

    // Leave the whole sill under the pool. Only its downstream lip
    // descends into the dry bed, earlier on one side than the other.
    static double runout(ChannelVectors v, int first, int q, double t, int x, int z, double radius,
                         double beyond, double crest, double ground) {
        int key = RiverEdges.key(v, first);
        double side = Math.clamp(RiverSection.offset(v, q, t, x, z) / radius, -1, 1);
        double wave = ShoreCurve.noise(key, .8 * x + .6 * z, .8 * z - .6 * x, 6);
        double bias = Math.clamp(((key & 1) == 0 ? side : -side) + .6 * wave, -1, 1);
        double start = 1.25 * (1 + bias);
        double length = 8.5 + bias;
        if (beyond >= start + length) return ground;
        return crest + (ground - crest) * Planform.smooth((beyond - start) / length);
    }

    private static double ripple(int key, int x, int z) {
        double u = .8 * x + .6 * z, w = .8 * z - .6 * x;
        return .60 * ShoreCurve.noise(key, u, w, 14) + .40 * ShoreCurve.noise(key + 1, u, w, 6);
    }
}
