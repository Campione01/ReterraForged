package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/**
 * The end of a river in a lake of a new landmass, and the floor of the lake before it. The river keeps its section up to the last
 * point, and the floor goes on from that section: into a shallower lake the channel runs on and dies out, and before a deeper one the
 * bed slides down like a bank. Both sides hold the same height at the point, so no border shows there. A link between two lakes on one
 * level has such an end at its head as well.
 */
final class LakeInflow {
    /** Most blocks beyond a river's end at which its channel still shapes the floor of the lake. */
    static final int REACH = 48;
    /** River widths after which its channel is gone, and the share by which it has grown wider there. */
    private static final double RUN = 1.25, SPREAD = 0.5;
    /** River widths before the end within which the uneven section of a pool or a bar gives way to a plain one. Its depth stays. */
    private static final double PLAIN = 1, EASE = 0.75;
    private static final double GRADE = 0.85, SLIDE = 20;

    /** The vertex of the river. */
    final int point;
    /** Index of the lake. */
    final int lake;
    private final double x, z, towardX, towardZ, half, depth, run, level;

    private LakeInflow(FluvialReader r, int point, int lake, double towardX, double towardZ) {
        var v = r.v;
        this.point = point;
        this.lake = lake;
        this.towardX = towardX;
        this.towardZ = towardZ;
        x = v.x[point];
        z = v.z[point];
        level = v.water[point];
        half = RiverSection.halfWidth(v.width[point], r.rp.minHalfWidth);
        int s = r.streamOf(point), first = v.start[s];
        depth = Math.max(1, Math.min(depth(r, s, point == first ? first : v.start[s + 1] - 2, point == first ? 0 : 1), before(r, point)));
        run = Math.min(RUN * 2 * half, REACH);
    }

    /** Blocks before the end of a river over which it grows no deeper. */
    private static double last(double width) {
        return Math.min(PLAIN * width, REACH);
    }

    // The sill at the head of a short link can take nearly all of it, and the stored bed then falls only in the last blocks. A river
    // does not dig itself in where its current ends, so it keeps the depth there that it came with.
    private static double before(FluvialReader r, int point) {
        int s = r.streamOf(point), first = r.v.start[s], last = r.v.start[s + 1] - 1;
        double back = last(Math.max(2 * r.rp.minHalfWidth, r.v.width[point]));
        double arc = Math.clamp(point == first ? r.arcAt[first] + back : r.arcAt[last] - back, r.arcAt[first], r.arcAt[last]);
        int q = RiverEdges.segment(r, s, arc);
        return depth(r, s, q, RiverEdges.fraction(r, q, arc));
    }

    /** Depth of a river at its deepest line, with the pools and shallows that the solve has laid into it. */
    private static double depth(FluvialReader r, int s, int q, double t) {
        var v = r.v;
        double depth = RiverSection.depth(v, q, t);
        if (v.table == null) return depth;
        double row = RiverSection.row(v, r.arcAt, s, q, t);
        int i = (int) row, j = Math.min(i + 1, v.table.start[s + 1] - 1);
        return depth + RiverTable.FINE_BLOCKS * (v.table.deepBy[i] + (row - i) * (v.table.deepBy[j] - v.table.deepBy[i]));
    }

    /**
     * The end of a river at a vertex, or null where no lake of its level lies there.
     *
     * @param head whether the vertex is the first of its river
     */
    static LakeInflow at(FluvialReader r, int point, boolean head) {
        var v = r.v;
        int id = LakeMouth.node(r, (int) Math.floor((v.x[point] - r.h.originX) * r.invSpacing + 0.5),
            (int) Math.floor((v.z[point] - r.h.originZ) * r.invSpacing + 0.5));
        if (id == 0 || v.lakeLevel[id - 1] != v.water[point]) return null;
        // A last chord of a block or two can point anywhere. Take the course of the last third of a width.
        int s = r.streamOf(point), step = head ? 1 : -1, end = head ? v.start[s + 1] - 1 : v.start[s];
        double least = v.width[point] / 3;
        int from = point;
        while (from != end && (Math.abs(r.arcAt[point] - r.arcAt[from]) < least || v.x[from] == v.x[point] && v.z[from] == v.z[point])) from += step;
        double dx = (double) v.x[point] - v.x[from], dz = (double) v.z[point] - v.z[from], length = Math.sqrt(dx * dx + dz * dz);
        return length == 0 ? null : new LakeInflow(r, point, id - 1, dx / length, dz / length);
    }

    /** Whether a river runs into a lake with its own water, not into another river there. */
    static boolean ends(FluvialReader r, int s) {
        var v = r.v;
        return v.end[s] == ChannelVectors.END_LAKE && v.receiving[s] < 0 && (v.kind == null || v.kind[s] == ChannelVectors.KIND_ACTIVE);
    }

    /**
     * The floor of the lake at a place, from the floor that it would have without the river.
     *
     * @param cap whether the place belongs to the round end of the river itself
     */
    double floor(double px, double pz, double floor, boolean cap) {
        return channel(px, pz, slope(px, pz, floor, cap), cap);
    }

    /** The floor of the lake with the ends of all rivers near a place. The sand of one never lies across the channel of another. */
    static double floor(LakeInflow[] inflows, int lake, double px, double pz, double floor) {
        for (var inflow : inflows) if (inflow.lake == lake) floor = inflow.slope(px, pz, floor, false);
        double bed = floor;
        for (var inflow : inflows) if (inflow.lake == lake) bed = Math.min(bed, inflow.channel(px, pz, floor, false));
        return bed;
    }

    /** The bed of a river with the channels of others that end near a place and run on across it. */
    static double crossed(FluvialReader r, LakeInflow[] inflows, int stream, double level, double px, double pz, double river) {
        double bed = river;
        for (var inflow : inflows) {
            if (r.streamOf(inflow.point) != stream && Math.floor(inflow.level) == Math.floor(level)) bed = Math.min(bed, inflow.channel(px, pz, river, false));
        }
        return bed;
    }

    private double slope(double px, double pz, double floor, boolean cap) {
        double past = past(px, pz, cap), aside = aside(px, pz), beside = Math.max(0, aside - half);
        return past < 0 ? floor : Math.max(floor, section(aside, half) - slide(Math.sqrt(past * past + beside * beside)));
    }

    private double channel(double px, double pz, double floor, boolean cap) {
        double past = past(px, pz, cap);
        if (past < 0 || past >= run) return floor;
        double channel = section(aside(px, pz), half * (1 + SPREAD * past / run));
        return channel >= floor ? floor : floor + (1 - Planform.smooth(past / run)) * (channel - floor);
    }

    /** Blocks beyond the end of the river, or a negative number where its own line has the word, see {@link #along}. */
    private double past(double px, double pz, boolean cap) {
        double dx = px - x, dz = pz - z, past = dx * towardX + dz * towardZ;
        return past >= 0 ? past : cap || dx * dx + dz * dz < half * half ? 0 : -1;
    }

    private double aside(double px, double pz) {
        return Math.abs((px - x) * towardZ - (pz - z) * towardX);
    }

    /**
     * How far sand has slid down at a distance from the water of a river, in blocks. The slope begins level and grows steep, so that it
     * meets any floor within the reach of the index of rivers.
     */
    static double slide(double far) {
        return far >= SLIDE ? Double.POSITIVE_INFINITY : GRADE * far * far / (far + 3) / (1 - far * far / (SLIDE * SLIDE));
    }

    /**
     * The floor of the lake where its water covers the last stretch of a river, or lies beside it, farther up than the end. It is the
     * bed of the river, and beside that the slope of its sand.
     */
    static double along(FluvialReader r, int x, int z, int lake, double level, double bed, StoredForm.Tile tile, BlockSample out) {
        var v = r.v;
        int cell = ColumnComposer.channelCell(v, x, z);
        if (cell < 0) return bed;
        double nearest = SLIDE, at = 0, ratio2 = 0;
        int chord = -1;
        for (int k = v.cellStart[cell]; k < v.cellStart[cell + 1]; k++) {
            int q = v.cellSegment[k];
            if (r.dryAt != null && r.dryAt[q] || !ends(r, r.streamOf(q)) || RiverSection.point(v, q)) continue;
            double t = ChannelBanks.parameterOn(v, q, x, z);
            double dx = v.x[q] + t * ((double) v.x[q + 1] - v.x[q]) - x, dz = v.z[q] + t * ((double) v.z[q + 1] - v.z[q]) - z;
            double half = RiverSection.halfWidth(RiverSection.width(v, q, t), r.rp.minHalfWidth), d2 = dx * dx + dz * dz;
            double beside = Math.sqrt(d2) - half;
            if (beside >= nearest || Math.floor(r.effectiveLevel(q, t)) != Math.floor(level)) continue;
            nearest = beside;
            chord = q;
            at = t;
            ratio2 = d2 / (half * half);
        }
        if (chord < 0) return bed;
        int s = r.streamOf(chord), first = v.start[s], last = v.start[s + 1] - 1;
        double arc = r.arcAt[chord] + at * (r.arcAt[chord + 1] - r.arcAt[chord]);
        boolean linked = LakeEnds.drowned(r, s);
        if (arc >= r.arcAt[last] || linked && arc <= r.arcAt[first]) return bed;
        if (LakeColumns.lakeAt(r, Math.round(v.x[last]), Math.round(v.z[last]), tile) != lake
                && !(linked && LakeColumns.lakeAt(r, Math.round(v.x[first]), Math.round(v.z[first]), tile) == lake)) return bed;
        if (nearest >= 0) return Math.max(bed, level - 1 - slide(nearest));
        // The lake covers a bar of the river with a block of water.
        double own = RiverSection.landAt(r, chord, at, x, z, out) ? level - 1 : RiverSection.bed(r, chord, at, level, ratio2, x, z, out);
        return LakeOutline.crossed(r, out, x, z, s, level, river(r, chord, at, ratio2, level, own, Double.NaN, x, z, null));
    }

    private double section(double aside, double half) {
        double axis = Math.max(0, 1 - aside * aside / (half * half));
        return level - 1 - (depth - 1) * axis * axis;
    }

    /**
     * The bed of a river near its end in a lake.
     *
     * @param radius2 square of the distance from its line in half widths
     * @param survey floor of the lake by the stored nodes, NaN where none is near
     * @param channel takes the class of the bed, or null where the lake covers the river
     */
    static double river(FluvialReader r, int q, double t, double radius2, double level, double bed, double survey, int x, int z,
                        BlockSample channel) {
        var v = r.v;
        int s = r.streamOf(q);
        if (!ends(r, s) || channel != null && ColumnClass.sill(channel.columnClass)) return bed;
        int first = v.start[s], last = v.start[s + 1] - 1;
        double at = r.arcAt[q] + t * (r.arcAt[q + 1] - r.arcAt[q]), gap = r.arcAt[last] - at;
        double width = Math.max(2 * r.rp.minHalfWidth, v.width[last]);
        boolean linked = LakeEnds.drowned(r, s), head = false;
        if (linked) {
            double start = at - r.arcAt[first], wide = Math.max(2 * r.rp.minHalfWidth, v.width[first]);
            head = start / wide < gap / width;
            if (head) {
                gap = start;
                width = wide;
            }
        }
        double distance = gap / width;
        if (distance >= PLAIN + EASE) return bed;
        double axis = Math.max(0, 1 - radius2);
        double depth = depth(r, s, q, t);
        if (gap < last(width)) depth = Math.min(depth, before(r, head ? first : last));
        double section = level - 1 - (Math.max(1, depth) - 1) * axis * axis;
        double share = Planform.smooth((PLAIN + EASE - distance) / EASE);
        bed += (section - bed) * share;
        if (channel != null && distance <= PLAIN && ColumnClass.place(channel.columnClass) == ColumnClass.PLACE_POOL) {
            channel.columnClass = ColumnClass.of(ColumnClass.grain(channel.columnClass), ColumnClass.PLACE_BED,
                ColumnClass.BAND_NONE, ColumnClass.strength(channel.columnClass));
        }
        if (gap <= 0) {
            LakeInflow end = at(r, head ? first : last, head);
            if (end != null) bed = end.floor(x, z, Double.isFinite(survey) ? Math.min(level - 1, survey) : level - 1, true);
        }
        // The lake does the rest itself where it covers the river.
        if (channel == null) return bed;
        bed = LakeOutline.crossed(r, channel, x, z, s, level, bed);
        return bed + share * (fan(r, head ? first : last, level, bed, x, z) - bed);
    }

    // The fan of the lake begins in its river. Its arms go on here, never its dry bars, and across the end of a link as well.
    private static double fan(FluvialReader r, int point, double level, double bed, int x, int z) {
        var v = r.v;
        int first = Math.floor(level) == Math.floor(v.water[point]) ? LakeEnds.firstAtLevel(r, v.water[point]) : -1;
        if (first < 0) return bed;
        int lake = r.latticeLakeAt(Math.round(v.x[point]), Math.round(v.z[point]));
        if (lake < 0 || v.lakeLevel[lake] != v.water[point]) return bed;
        return Math.min(level - Math.max(1, r.rp.edgeDepth), LakeEnds.deltaBed(r, null, x, z, lake, v.water[point], bed, first, null));
    }
}
