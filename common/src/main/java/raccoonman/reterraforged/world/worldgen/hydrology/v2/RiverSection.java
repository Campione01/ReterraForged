package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/**
 * The cross-section of a stored river: how wide it is at a place, how deep its bed lies and how high its banks stand. Everything that
 * draws a river, cuts the ground beside it or leaves it out asks here, so that water, bank and reach always fit together.
 * <p>
 * A place is a segment {@code q}, named by its first vertex, and the share {@code t} (0 to 1) of its length. All lengths are blocks.
 */
public final class RiverSection {
    /** How high a bank stands over its water where nothing else is known of it: the default of {@link ReadParameters#freeboard}. */
    public static final float PLAIN_BANK_BLOCKS = 1.0F;
    // Wetting is strict. An axis through block centres needs a radius just over one.
    private static final double CLEAR_WIDTH = Math.nextUp(2.0);

    private RiverSection() {}

    /** Signed transverse distance in blocks. Right is positive looking downstream. */
    static double offset(ChannelVectors v, int q, double t, int x, int z) {
        double dx = (double) v.x[q + 1] - v.x[q], dz = (double) v.z[q + 1] - v.z[q];
        double px = (double) x - v.x[q] - t * dx, pz = (double) z - v.z[q] - t * dz;
        return Math.copySign(Math.sqrt(px * px + pz * pz), dx * pz - dz * px);
    }

    /** Edge of the flowing arm on one side of a column, signed blocks from the axis. */
    static double edge(RiverTable table, int stream, double at, double half, double offset, boolean right) {
        return edge(table, stream, at, at, half, offset, right, 0);
    }

    /** Follow the column's fraction of one arm, even where an island tapers to a point. */
    static double armSlope(RiverTable table, int stream, double at, double half, double offset, double length) {
        if (!(length > 0)) return 0;
        int first = table.start[stream], last = table.start[stream + 1] - 1;
        double step = RiverTable.ROW_BLOCKS;
        double end = (last - first - 1) * step;
        double position = at <= last - 1 ? (at - first) * step : end + (at - last + 1) * (length - end);
        double lo = Math.max(0, position - step * 0.5), hi = Math.min(length, position + step * 0.5);
        double from = row(first, last, lo, length), to = row(first, last, hi, length);
        int islands = divides(table, false, from, to) ? 1 : 0;
        if (table.island2Half != null && divides(table, true, from, to)) islands |= 2;
        double left = edge(table, stream, at, at, half, offset, false, islands);
        double right = edge(table, stream, at, at, half, offset, true, islands);
        if (!(right > left)) return 0;
        double fraction = Math.clamp((offset - left) / (right - left), 0.0, 1.0);
        double before = across(table, stream, at, from, half, offset, fraction, islands);
        double after = across(table, stream, at, to, half, offset, fraction, islands);
        return (after - before) / (hi - lo);
    }

    private static boolean divides(RiverTable table, boolean second, double from, double to) {
        for (int row = (int) from; row <= (int) Math.ceil(to); row++) {
            if ((second ? table.island2Half[row] : RiverIslands.halfSteps(table, row)) != 0) return true;
        }
        return false;
    }

    private static double across(RiverTable table, int stream, double at, double row, double half, double offset,
                                 double fraction, int islands) {
        double left = edge(table, stream, at, row, half, offset, false, islands);
        double right = edge(table, stream, at, row, half, offset, true, islands);
        return left + fraction * (right - left);
    }

    private static double edge(RiverTable table, int stream, double at, double row, double half, double offset, boolean right,
                               int islands) {
        int i = (int) row, j = Math.min(i + 1, table.start[stream + 1] - 1);
        double f = row - i;
        double edge = bankEdge(table, i, j, f, half, right);
        if (islands == 0 && table.islandHalf[i] == 0 && table.islandHalf[j] == 0
                && table.islandTop[i] == 0 && table.islandTop[j] == 0
                && (table.island2Half == null || (table.island2Half[i] | table.island2Half[j]) == 0)) return edge;
        int a = (int) at, b = Math.min(a + 1, table.start[stream + 1] - 1);
        edge = islandEdge(table, false, i, j, f, offset >= center(table.islandAt, a, b, at - a),
            right, edge, (islands & 1) != 0);
        return table.island2Half == null ? edge
            : islandEdge(table, true, i, j, f, offset >= center(table.island2At, a, b, at - a),
                right, edge, (islands & 2) != 0);
    }

    private static double bankEdge(RiverTable table, int i, int j, double f, double half, boolean right) {
        double bar = unsigned(right ? table.barRight : table.barLeft, i, j, f) * RiverTable.FINE_BLOCKS;
        int side = right ? RiverTable.CAUSE_RIGHT_SHIFT : 0;
        if (((table.causes[i] | table.causes[j]) >> side & 15) != 0) {
            double motion = motion(table, i, j, f, side, half);
            if (motion != 0) bar = Math.max(bar, -motion);
            if (motion > 0 && bar == 0) bar = -motion;
        }
        return right ? half - bar : bar - half;
    }

    private static double islandEdge(RiverTable table, boolean second, int i, int j, double f, boolean onRight,
                                     boolean right, double edge, boolean keepTip) {
        if (onRight == right) return edge;
        int left = second ? table.island2Half[i] & 255 : RiverIslands.halfSteps(table, i);
        int next = second ? table.island2Half[j] & 255 : RiverIslands.halfSteps(table, j);
        double radius = (left + f * (next - left)) * RiverTable.ISLAND_HALF_BLOCKS;
        if (radius == 0 && !keepTip) return edge;
        double middle = center(second ? table.island2At : table.islandAt, i, j, f);
        return right ? Math.min(edge, middle - radius) : Math.max(edge, middle + radius);
    }

    private static double unsigned(byte[] values, int i, int j, double f) {
        int a = values[i] & 255;
        return a + f * ((values[j] & 255) - a);
    }

    static int limit(double width) { return width < 8 ? 1 : width < 21 ? 2 : 3; }

    // The marked stations come from the river's groups. Let each lobe run out before the next peak.
    // Positive is a recess, negative is solid ground inside the nominal channel.
    static double motion(RiverTable table, int i, int j, double f, int side, double half) {
        int a = table.causes[i] >> side & 15, b = table.causes[j] >> side & 15;
        if (a == 0 && b == 0) return 0;
        int peak = a == 0 ? j : b == 0 || f < 0.5 ? i : j;
        int cause = peak == i ? a : b;
        boolean cut = cause == RiverTable.CAUSE_SCAR || cause == RiverTable.CAUSE_WATERING_PLACE;
        if (!cut && cause != RiverTable.CAUSE_ROOTS && cause != RiverTable.CAUSE_ROCK && cause != RiverTable.CAUSE_SLUMP) return 0;
        if (cut && ((side == 0 ? table.bankLeft : table.bankRight)[peak] & 255) == RiverTable.BANK_AS_GROUND) return 0;
        int size = limit(2 * half);
        int seed = (table.phase[peak] & 255) * 31 + table.deepAt[peak] * 17 + table.deepBy[peak];
        double height = 1 + (seed & 255) % size;
        if (cause == RiverTable.CAUSE_SLUMP) height = 1;
        double along = (peak == i ? f : 1 - f) * RiverTable.ROW_BLOCKS;
        double radius = 1.5 + (seed >>> 3 & 15) / 6.0;
        if (a != b) height *= Planform.smooth((radius - along) / (radius - 1));
        if (cut) return height;
        // Preserve the two clear blocks between any opposing features, including a submerged bar, and the full arm beside an island.
        double other = unsigned(side == 0 ? table.barRight : table.barLeft, i, j, f) * RiverTable.FINE_BLOCKS;
        double space = 2 * half - other - CLEAR_WIDTH;
        int opposite = RiverTable.CAUSE_RIGHT_SHIFT - side;
        if (((table.causes[i] | table.causes[j]) >> opposite & 15) != 0) {
            space = Math.min(space, half - CLEAR_WIDTH * 0.5);
        }
        if ((table.islandHalf[i] | table.islandHalf[j]) != 0) {
            double centre = center(table.islandAt, i, j, f);
            double rim = unsigned(table.islandHalf, i, j, f) * RiverTable.ISLAND_HALF_BLOCKS;
            space = Math.min(space, half - (side == 0 ? -centre : centre) - rim - RiverIslands.BANK_GAP);
        }
        if (table.island2Half != null && (table.island2Half[i] | table.island2Half[j]) != 0) {
            double centre = center(table.island2At, i, j, f);
            double rim = unsigned(table.island2Half, i, j, f) * RiverTable.ISLAND_HALF_BLOCKS;
            space = Math.min(space, half - (side == 0 ? -centre : centre) - rim - RiverIslands.BANK_GAP);
        }
        if (space <= 0) return 0;
        return -Math.min(height, space);
    }

    static boolean right(ChannelVectors v, int q, int x, int z) {
        return ((double) v.x[q + 1] - v.x[q]) * (z - (double) v.z[q])
            >= ((double) v.z[q + 1] - v.z[q]) * (x - (double) v.x[q]);
    }

    static double motion(RiverTable table, int stream, double at, double half, boolean right) {
        int i = (int) at, j = Math.min(i + 1, table.start[stream + 1] - 1);
        return motion(table, i, j, at - i, right ? RiverTable.CAUSE_RIGHT_SHIFT : 0, half);
    }

    static int feature(RiverTable table, int stream, double at, boolean right) {
        int i = (int) at, j = Math.min(i + 1, table.start[stream + 1] - 1);
        int side = right ? RiverTable.CAUSE_RIGHT_SHIFT : 0;
        int a = table.causes[i] >> side & 15, b = table.causes[j] >> side & 15;
        return a == 0 ? b : b == 0 || at - i < 0.5 ? a : b;
    }

    /** The same signed contact is used for the placed column, neighbouring seals and the lake inlet. */
    static double recess(FluvialReader r, int q, double t, int x, int z, double width) {
        var table = r.v.table;
        if (table == null || r.kindAt != null && r.kindAt[q] != ChannelVectors.KIND_ACTIVE) return 0;
        int stream = r.streamOf(q);
        double at = row(r.v, r.arcAt, stream, q, t);
        return Math.max(0, motion(table, stream, at, halfWidth(width, r.rp.minHalfWidth), right(r.v, q, x, z)));
    }

    private static double center(byte[] values, int i, int j, double f) {
        return (values[i] + f * (values[j] - values[i])) * RiverTable.ISLAND_AT_BLOCKS;
    }

    /** Height above water, or NaN where this cross-section carries water. */
    static double island(RiverTable table, int stream, double at, double offset) {
        int i = (int) at, j = Math.min(i + 1, table.start[stream + 1] - 1);
        double f = at - i;
        byte[] tops = islandTops(table, i, j, f, offset);
        return tops == null ? Double.NaN : top(tops, i, j, f);
    }

    private static byte[] islandTops(RiverTable table, int i, int j, double f, double offset) {
        if (inside(table.islandAt, table.islandHalf, i, j, f, offset)) return table.islandTop;
        return table.island2Half != null && inside(table.island2At, table.island2Half, i, j, f, offset)
            ? table.island2Top : null;
    }

    private static boolean inside(byte[] centers, byte[] widths, int i, int j, double f, double offset) {
        double radius = unsigned(widths, i, j, f) * RiverTable.ISLAND_HALF_BLOCKS;
        // The last sub-block of a point can leave isolated dry pixels on a diagonal. It stays a shoal.
        return radius >= 1 && Math.abs(offset - center(centers, i, j, f)) <= radius;
    }

    private static double top(byte[] heights, int i, int j, double f) {
        int a = heights[i] & ~RiverTable.ISLAND_WOODED & 255;
        return (a + f * ((heights[j] & ~RiverTable.ISLAND_WOODED & 255) - a)) * RiverTable.FINE_BLOCKS;
    }

    static boolean bar(RiverTable table, int stream, double at, double half, double across) {
        int i = (int) at, j = Math.min(i + 1, table.start[stream + 1] - 1);
        boolean right = across > 0;
        int shift = right ? RiverTable.CAUSE_RIGHT_SHIFT : 0;
        byte[] bars = right ? table.barRight : table.barLeft;
        int first = (table.causes[i] >> shift) & 15, last = (table.causes[j] >> shift) & 15;
        int a = first == RiverTable.CAUSE_BAR || first == RiverTable.CAUSE_SPIT ? bars[i] & 255 : 0;
        int b = last == RiverTable.CAUSE_BAR || last == RiverTable.CAUSE_SPIT ? bars[j] & 255 : 0;
        double width = (a + (at - i) * (b - a)) * RiverTable.FINE_BLOCKS;
        double inward = half - Math.abs(across);
        if (inward < 0 || inward > width || width == 0) return false;
        if (first == RiverTable.CAUSE_SPIT || last == RiverTable.CAUSE_SPIT) {
            return inward <= limit(2 * half) && inward <= 2 * half - CLEAR_WIDTH;
        }
        // A thin tip sinks into the shoal, leaving a progressively smaller shelf above water.
        return width >= 2 * RiverIslands.BAR_BLOCKS || inward <= width * ShoreCurve.fade(-width, 2 * RiverIslands.BAR_BLOCKS);
    }

    /** Dry mid-channel land only, excluding deposits connected to a bank. */
    static boolean islandAt(FluvialReader r, int q, double t, int x, int z) {
        return landAt(r, q, t, x, z, false, null, 0);
    }

    /** The nearest segment owns its whole section, including dry bars and islands. No other segment may flood one. */
    static boolean landAt(FluvialReader r, int q, double t, int x, int z) {
        return landAt(r, q, t, x, z, true, null, 0);
    }

    static boolean landAt(FluvialReader r, int q, double t, int x, int z, boolean banks, BarLinks.Walk walk, double nd) {
        if (r.v.table == null || r.kindAt != null && r.kindAt[q] != ChannelVectors.KIND_ACTIVE) return false;
        int stream = r.streamOf(q);
        double at = row(r.v, r.arcAt, stream, q, t), across = offset(r.v, q, t, x, z);
        if (Double.isFinite(island(r.v.table, stream, at, across))) return true;
        if (!banks) return false;
        double half = halfWidth(width(r.v, q, t), r.rp.minHalfWidth);
        double inward = half - Math.abs(across);
        if (inward > 0 && inward <= 3 && inward <= -motion(r.v.table, stream, at, half, across > 0)) return true;
        return bar(r.v.table, stream, at, half, across) && GravelBar.attached(r, stream, x, z, Math.abs(across) / half, nd, walk);
    }

    /** Annotate the winning active channel. A gravel bar reaches the bank at the water level. */
    static boolean classify(FluvialReader r, int q, double t, int x, int z, double base, double water, double nd,
                            double at, double across, BlockSample out) {
        ChannelVectors v = r.v;
        RiverTable table = v.table;
        int stream = out.stream;
        int nearest = (int) Math.round(at);
        double half = halfWidth(out.channelWidth, r.rp.minHalfWidth);
        int i = (int) at, j = Math.min(i + 1, table.start[stream + 1] - 1);
        byte[] tops = islandTops(table, i, j, at - i, across);
        double high = tops == null ? Double.NaN : top(tops, i, j, at - i);
        boolean beach = bar(table, stream, at, half, across) && GravelBar.attached(r, stream, x, z, Math.abs(across) / half, nd, out.bars);
        if (beach) high = 0;
        double inward = half - Math.abs(across);
        int projection = 0;
        if (!Double.isFinite(high) && inward > 0 && inward <= 3
                && inward <= -motion(table, stream, at, half, across > 0)) {
            projection = feature(table, stream, at, across > 0);
            high = projection == RiverTable.CAUSE_ROCK ? 1 : 0;
        }
        // Only a wet bed needs the two margins of its arm.
        double left = 0, right = 0;
        if (!Double.isFinite(high)) {
            left = edge(table, stream, at, half, across, false);
            right = edge(table, stream, at, half, across, true);
        }
        out.waterSegment = q;
        out.waterParameter = t;
        int front = 0;
        if (!Double.isFinite(high) && (RiverSill.notch(r, stream, at, across, out)
                || r.rp.riffleFronts && (front = RiffleFront.move(r, stream, at, across, x, z, out)) != 0)) {
            q = out.waterSegment;
            t = out.waterParameter;
            if (front == RiffleFront.SHOAL) {
                high = 0;
                projection = RiverTable.CAUSE_ROCK;
            } else water = r.effectiveLevel(q, t);
            at = row(v, r.arcAt, stream, q, t);
            nearest = (int) Math.round(at);
        }
        int place = table.reach[nearest] & 255;
        if (Double.isFinite(high) || across <= left || across >= right) place = ColumnClass.PLACE_BAR;
        int grain = table.grain[nearest] & 255;
        int material = beach ? ColumnClass.GRAIN_COARSE_GRAVEL : grain & ((1 << RiverTable.GRAIN_STRENGTH_SHIFT) - 1);
        if (front == RiffleFront.GRAVEL && place != ColumnClass.PLACE_BAR) place = ColumnClass.PLACE_RIFFLE;
        if (beach && feature(table, stream, at, across > 0) == RiverTable.CAUSE_SPIT) place = ColumnClass.PLACE_SPIT;
        if (projection == RiverTable.CAUSE_ROOTS) {
            material = ColumnClass.GRAIN_LEAVE;
            place = ColumnClass.PLACE_ROOT_SPUR;
        } else if (front == RiffleFront.SHOAL) {
            // Describe the exposed part. Its material belongs to the world's surface rules.
            place = ColumnClass.PLACE_RIFFLE;
        } else if (projection == RiverTable.CAUSE_ROCK) {
            material = ColumnClass.GRAIN_ROCK;
            place = ColumnClass.PLACE_ROCK;
        } else if (projection == RiverTable.CAUSE_SLUMP) {
            material = ColumnClass.GRAIN_GRAVEL_SAND;
            place = ColumnClass.PLACE_SCAR;
        }
        out.columnClass = ColumnClass.of(material, place, ColumnClass.BAND_NONE, grain >> RiverTable.GRAIN_STRENGTH_SHIFT);
        if (!Double.isFinite(high)) {
            out.water = water;
            out.bed = bed(r, q, t, water, nd * nd, stream, at, across, half, left, right);
            if (front == RiffleFront.GRAVEL) out.bed = Math.min(out.bed, water - 2);
            if (place == ColumnClass.PLACE_BAR && out.bed < water - 1 && (table.islandTop[(int) at] != 0
                || table.islandTop[Math.min((int) at + 1, table.start[stream + 1] - 1)] != 0)) {
                out.columnClass = ColumnClass.of(material, table.reach[nearest] & 255, 0, grain >> RiverTable.GRAIN_STRENGTH_SHIFT);
            }
            return false;
        }
        double sealed = GravelBar.seal(r, x, z, water, out);
        if (beach || projection != 0) water = sealed;
        else if (r.rp.variedBars && (table.types.type()[table.types.pieceAt(nearest)] & 127) != RiverTypes.ANASTOMOSING
                && MiddleBars.graded(tops, table.start[stream], nearest)) {
            high = MiddleBars.surface(table, stream, i, j, at - i, across, x, z, tops == table.island2Top, out, v, r.arcAt);
        }
        out.waterSegment = -1;
        out.absolute = true;
        out.height = Math.max(water + high, sealed);
        out.correction = out.height - base;
        out.relative = out.height;
        out.landform = BlockSample.BANK;
        if (out.pointDetail) {
            out.geometrySegment = q;
            out.geometryParameter = t;
        }
        out.distanceToWater = 0.0;
        out.edgeLevel = water;
        if (r.rp.riverSurface) out.bankSegment = q;
        RiverBand.apply(out);
        return true;
    }

    /** Discard a channel's marks when an exact column, lake or delta replaced its water. */
    static void finish(BlockSample out) {
        if (out.landform == BlockSample.CHANNEL && out.waterSegment >= 0 && Double.isFinite(out.water)) return;
        if (out.exactColumn != null && out.exactColumn.overridesPlacement() && out.waterSegment < 0) RiverBand.apply(out);
        if (Double.isFinite(out.water) || out.landform == BlockSample.DELTA
            || out.waterSegment >= 0) out.columnClass = 0;
        out.waterSegment = -1;
    }

    /** Stored width at a place. */
    public static double width(ChannelVectors v, int q, double t) {
        double width = v.width[q] + t * (v.width[q + 1] - v.width[q]);
        if (width <= 2 && v.table != null) {
            int s = v.streamOf(q);
            if ((v.kind == null || v.kind[s] == ChannelVectors.KIND_ACTIVE)
                    && v.table.types.type()[v.table.types.pieceAt(v.table.start[s])] != RiverTypes.NONE) return CLEAR_WIDTH;
        }
        return width;
    }

    /** The stored floats are subtracted before widening, so interpolation at one can exceed the last vertex. */
    static double widest(ChannelVectors v, int q) {
        return widest(v.width, q, v.tableIndex);
    }

    static double widest(float[] widths, int q, boolean table) {
        if (!table) return Math.max(widths[q], widths[q + 1]);
        return Math.max(CLEAR_WIDTH, Math.max(widths[q], (double) widths[q] + (widths[q + 1] - widths[q])));
    }

    /**
     * From the line of a river of this width to the edge of its water.
     *
     * @param minHalfWidth {@link ReadParameters#minHalfWidth}
     */
    public static double halfWidth(double width, double minHalfWidth) {
        return Math.max(0.5 * width, minHalfWidth);
    }

    /** Over how many blocks from the water of a river of this width the ground counts as its bank. */
    static double bankZone(ReadParameters rp, double width) {
        return Math.max(rp.bankBlendWidths * width, rp.minBankBlocks);
    }

    static boolean oldChannel(FluvialReader r, int q) {
        return r.kindAt != null && ChannelVectors.oldChannel(r.v.tableIndex, r.kindAt[q]);
    }

    static double sideReach(FluvialReader r, int q, double width) {
        return oldChannel(r, q) ? ChannelVectors.OLD_SHORE : sideReach(r.rp, width);
    }

    static double sideReach(ReadParameters rp, double width) {
        return rp.sideReach + bankZone(rp, width);
    }

    /** Stored depth at a place. */
    static double depth(ChannelVectors v, int q, double t) {
        return v.depth[q] + t * (v.depth[q + 1] - v.depth[q]);
    }

    /**
     * Height of the bed.
     *
     * @param level   of the water there
     * @param square2 square of the distance from the line in half widths, below 1
     */
    static double bed(FluvialReader r, int q, double t, double level, double square2) {
        double depth = depth(r.v, q, t);
        double edge = Math.min(r.rp.edgeDepth, depth);
        return level - (edge + (depth - edge) * (1.0 - square2 * square2));
    }

    /** Contacts at the lake and in the rock use the same section as the winning river column. */
    static double bed(FluvialReader r, int q, double t, double level, double square2, int x, int z) {
        var table = r.v.table;
        if (table == null) return bed(r, q, t, level, square2);
        int stream = r.streamOf(q);
        double at = row(r.v, r.arcAt, stream, q, t);
        double half = halfWidth(width(r.v, q, t), r.rp.minHalfWidth);
        double across = offset(r.v, q, t, x, z);
        return bed(r, q, t, level, square2, stream, at, across, half,
            edge(table, stream, at, half, across, false), edge(table, stream, at, half, across, true));
    }

    static double axisDepth(FluvialReader r, int stream, int q, double t) {
        double at = row(r.v, r.arcAt, stream, q, t);
        double half = halfWidth(width(r.v, q, t), r.rp.minHalfWidth);
        return -bed(r, q, t, 0, 0, stream, at, 0, half,
            edge(r.v.table, stream, at, half, 0, false), edge(r.v.table, stream, at, half, 0, true));
    }

    /** The row's common depth must fit either arm. A forming shoal takes over from the single channel gradually. */
    static double armDepth(RiverTable table, int row, double width) {
        double left = (table.barLeft[row] & 255) * RiverTable.FINE_BLOCKS - width * 0.5;
        double right = width * 0.5 - (table.barRight[row] & 255) * RiverTable.FINE_BLOCKS;
        double span = right - left;
        double radius = RiverIslands.halfSteps(table, row) * RiverTable.ISLAND_HALF_BLOCKS;
        if (radius > 0) {
            double centre = table.islandAt[row] * RiverTable.ISLAND_AT_BLOCKS;
            double narrow = Math.min(centre - radius - left, right - centre - radius);
            if (table.island2Half != null && table.island2Half[row] != 0) {
                double next = table.island2At[row] * RiverTable.ISLAND_AT_BLOCKS;
                double rim = (table.island2Half[row] & 255) * RiverTable.ISLAND_HALF_BLOCKS;
                narrow = Math.min(narrow, Math.min(right - next - rim, next - rim - centre - radius));
            }
            span += split(radius) * (narrow - span);
        }
        return Math.max(1, 1 + span * 0.5);
    }

    private static double split(double radius) {
        return Planform.smooth(radius * 0.5);
    }

    private static double bed(FluvialReader r, int q, double t, double level, double square2,
                              int stream, double at, double across, double half, double left, double right) {
        var table = r.v.table;
        int i = (int) at, j = Math.min(i + 1, table.start[stream + 1] - 1);
        int a = table.deepAt[i], b = table.deepAt[j], c = table.deepBy[i], d = table.deepBy[j];
        // Bar width and offset both reach zero at a mouth's round end. Keep its section
        // through the cap, even where the projection rests on the very last station.
        if ((a | b | c | d) == 0 && (table.islandTop[i] | table.islandTop[j] | table.barLeft[i] | table.barLeft[j]
            | table.barRight[i] | table.barRight[j]) == 0
            && (table.types.type()[table.types.pieceAt(i)] & 127) != RiverTypes.MOUTH) return bed(r, q, t, level, square2);
        double f = at - i;
        // A sill carries its depth in the vertices and has no row displacement.
        boolean fromRiffle = half < 4 && (a | c) != 0 && table.reach[i] == ColumnClass.PLACE_RIFFLE;
        boolean toRiffle = half < 4 && (b | d) != 0 && table.reach[j] == ColumnClass.PLACE_RIFFLE;
        double run = RiverTable.ROW_BLOCKS;
        if (j != i && j == table.start[stream + 1] - 1) {
            run = r.arcAt[r.v.start[stream + 1] - 1] - r.arcAt[r.v.start[stream]] - (i - table.start[stream]) * run;
        }
        double deepest = trough(depth(r.v, q, t), c, d, f, run, fromRiffle, toRiffle);
        double offset = (a + f * (b - a)) * RiverTable.DEEP_AT_SHARE;
        double depth = arm(left, right, across, deepest, offset, half, r.rp.edgeDepth);
        if ((table.islandTop[i] | table.islandTop[j] | table.islandHalf[i] | table.islandHalf[j]) != 0) {
            int start = RiverIslands.halfSteps(table, i), end = RiverIslands.halfSteps(table, j);
            double share = split((start + f * (end - start)) * RiverTable.ISLAND_HALF_BLOCKS);
            if (share < 1) {
                double whole = arm(bankEdge(table, i, j, f, half, false), bankEdge(table, i, j, f, half, true),
                    across, deepest, offset, half, r.rp.edgeDepth);
                depth = whole + share * (depth - whole);
            }
        }
        return level - depth;
    }

    private static double arm(double left, double right, double across, double deepest, double offset,
                              double half, double shoreDepth) {
        if (across <= left || across >= right) return 1;
        double radius = (right - left) * 0.5;
        double middle = (left + right) * 0.5;
        if (radius <= 1) return 1;
        deepest = Math.min(deepest, radius + 1);
        // A sub-block rounding residual must not deepen a one-block riffle. A closing slot between shoals stays shallow.
        if (deepest <= 1 + 0.5 * RiverTable.FINE_BLOCKS) deepest = 1;
        if (half >= 4 && radius < 2) deepest = 1 + (deepest - 1) * Planform.smooth(radius - 1);
        double desired = left < 0 && right > 0 ? offset * half : middle + offset * radius;
        // Keep a block of floor on either side of the moving line before the shoulders rise.
        double margin = Math.max(Math.max(1.5, radius * 0.25), Math.min(0.65 * radius, 0.75 * (deepest - 1)));
        double line = radius <= margin ? middle : Math.clamp(desired, left + margin, right - margin);
        double distance = Math.abs(across - line);
        if (distance <= 1) return deepest;
        double span = across < line ? line - left : right - line;
        double edgeDepth = Math.max(1, Math.min(shoreDepth, deepest));
        return deepest - (deepest - edgeDepth) * Planform.smooth((distance - 1) / (span - 1));
    }

    // Hold each cross-section for a block on either side of its station, including the back of the strip.
    static double sectionShare(double f) {
        return Math.clamp((f * RiverTable.ROW_BLOCKS - 1) / (RiverTable.ROW_BLOCKS - 2), 0, 1);
    }

    private static double trough(double base, int from, int to, double f, double run, boolean fromRiffle, boolean toRiffle) {
        double a = fromRiffle ? 1 : base + from * RiverTable.FINE_BLOCKS;
        double b = toRiffle ? 1 : base + to * RiverTable.FINE_BLOCKS;
        // Retain flat extrema where there is room, and give a full two-block change the whole interval.
        double room = run > 0 ? Math.max(0, 1 - 2 * Math.abs(b - a) / run) : 0;
        double hold = Math.min(room * 0.5, 0.25);
        double start = fromRiffle ? Math.min(room, 0.5) : toRiffle ? 0 : hold;
        double end = toRiffle ? 1 - Math.min(room, 0.5) : fromRiffle ? 1 : 1 - hold;
        if (f <= start) return a;
        if (f >= end) return b;
        return a + (b - a) * (f - start) / (end - start);
    }

    /** Bank top in blocks. Resolve the ground at this column before interpolating or choosing the lower bank at an end. */
    static double bankTop(FluvialReader r, int q, double t, int x, int z, double level, double surface) {
        if (r.v.table == null) return level + r.rp.freeboard;
        double ground = Math.max(level, surface);
        return bank(r, q, t, x, z, level, ground, ground);
    }

    /** A gap in the ordinary rim has two level sides. Rock walls keep the ground sentinel. */
    static boolean rimGap(FluvialReader r, int q, double t) {
        if (ChannelBanks.gorge(r.v, q) || r.kindAt != null && r.kindAt[q] != ChannelVectors.KIND_ACTIVE) return false;
        var table = r.v.table;
        int s = r.streamOf(q);
        double at = row(r.v, r.arcAt, s, q, t);
        int i = (int) at, j = Math.min(i + 1, table.start[s + 1] - 1);
        int rim = RiverTable.rimHeight(r.rp.shortRims, 0);
        if ((RiverTable.bank(table.bankLeft, i, rim) | RiverTable.bank(table.bankLeft, j, rim)
            | RiverTable.bank(table.bankRight, i, rim) | RiverTable.bank(table.bankRight, j, rim)) != 0) return false;
        int kind = table.types.type()[table.types.pieceAt((int) Math.round(at))] & 255;
        return switch (kind) {
            case RiverTypes.POOL_RIFFLE, RiverTypes.MEANDERING, RiverTypes.BRAIDED, RiverTypes.DESERT_GUEST,
                RiverTypes.SNOW, RiverTypes.KARST -> true;
            default -> false;
        };
    }

    /** Mandatory rise above water. An untouched bank needs only the water seal, even on high ground. */
    static double sealRise(FluvialReader r, int q, double t, int x, int z, double aboveWater) {
        if (r.v.table == null) return r.rp.freeboard;
        return bank(r, q, t, x, z, 0, 0, Math.max(0, aboveWater));
    }

    private static double bank(FluvialReader r, int q, double t, int x, int z, double level, double ground, double limit) {
        ChannelVectors v = r.v;
        RiverTable table = v.table;
        int s = r.streamOf(q);
        double at = row(v, r.arcAt, s, q, t);
        int row = (int) at, next = Math.min(row + 1, table.start[s + 1] - 1);
        double share = at - row;
        double ex = (double) v.x[q + 1] - v.x[q], ez = (double) v.z[q + 1] - v.z[q];
        double right = ex * ((double) z - v.z[q]) - ez * ((double) x - v.x[q]);
        int rim = RiverTable.rimHeight(r.rp.shortRims, limit - level);
        if (right > 0.0) return between(table.bankRight, row, next, share, level, ground, limit, rim);
        double left = between(table.bankLeft, row, next, share, level, ground, limit, rim);
        return right < 0.0 ? left : Math.min(left, between(table.bankRight, row, next, share, level, ground, limit, rim));
    }

    /** No bank of the segment is lower over the water than this. */
    static double lowestBank(FluvialReader r, int q) {
        byte[] extremes = r.derived().bankExtremes();
        if (extremes == null) return r.rp.freeboard;
        int low = extremes[2 * q] & 255;
        return low == RiverTable.BANK_AS_GROUND ? 0 : low * RiverTable.FINE_BLOCKS;
    }

    /** Upper bound in blocks. A window passes positive infinity until it knows the column's surface. */
    static double highestTop(FluvialReader r, int q, double surface) {
        byte[] extremes = r.derived().bankExtremes();
        if (extremes == null) return r.v.water[q] + r.rp.freeboard;
        double fixed = r.v.water[q] + (extremes[2 * q + 1] & 255) * RiverTable.FINE_BLOCKS;
        return (extremes[2 * q] & 255) == RiverTable.BANK_AS_GROUND ? Math.max(fixed, surface) : fixed;
    }

    /**
     * The low slot marks any row left to the ground, whose minimum rise is zero. The high slot always holds the greatest fixed
     * rise, so the window can bound both kinds with two bytes per vertex.
     *
     * @param arcAt length of the line from the first vertex of the river to each vertex, blocks
     */
    static byte[] bankExtremes(ChannelVectors v, double[] arcAt, boolean shortRims) {
        RiverTable table = v.table;
        if (table == null) return null;
        byte[] extremes = new byte[2 * v.x.length];
        int highRim = RiverTable.rimHeight(shortRims, RiverTable.CREST_RISE);
        for (int s = 0; s < v.streamCount; s++) {
            int first = table.start[s], last = table.start[s + 1] - 1;
            for (int q = v.start[s]; q + 1 < v.start[s + 1]; q++) {
                // A row more than the segment lies between at either end: no rounding of a length leaves one out.
                int from = Math.max(first, (int) row(v, arcAt, s, q, 0.0) - 1), to = Math.min(last, (int) row(v, arcAt, s, q, 1.0) + 2);
                int lowest = RiverTable.BANK_AS_GROUND, highest = 0;
                boolean ground = false;
                for (int row = from; row <= to; row++) {
                    int left = RiverTable.bank(table.bankLeft, row, highRim), right = RiverTable.bank(table.bankRight, row, highRim);
                    // A gap may contribute zero at the toe or one block higher up.
                    if (shortRims && ((table.bankLeft[row] & 255) == RiverTable.SHORT_BANK
                            || (table.bankRight[row] & 255) == RiverTable.SHORT_BANK)) lowest = 0;
                    else lowest = Math.min(lowest, Math.min(left, right));
                    if (left == RiverTable.BANK_AS_GROUND) ground = true;
                    else highest = Math.max(highest, left);
                    if (right == RiverTable.BANK_AS_GROUND) ground = true;
                    else highest = Math.max(highest, right);
                }
                extremes[2 * q] = (byte) (ground ? RiverTable.BANK_AS_GROUND : lowest);
                extremes[2 * q + 1] = (byte) highest;
            }
        }
        return extremes;
    }

    /** The place in rows of the table: its whole part is the row before it, the rest the share of the way to the next one. */
    static double row(ChannelVectors v, double[] arcAt, int s, int q, double t) {
        int first = v.table.start[s], last = v.table.start[s + 1] - 1;
        double length = arcAt[v.start[s + 1] - 1] - arcAt[v.start[s]];
        double at = (t == 1.0 ? arcAt[q + 1] : arcAt[q] + t * (arcAt[q + 1] - arcAt[q])) - arcAt[v.start[s]];
        return row(first, last, at, length);
    }

    /** Only the last interval may be short. Its outer endpoint is the cap written at the true end of the line. */
    static double row(int first, int last, double at, double length) {
        if (at <= 0) return first;
        double end = (last - first - 1) * (double) RiverTable.ROW_BLOCKS;
        if (at <= end) return first + at / RiverTable.ROW_BLOCKS;
        return at >= length ? last : last - 1 + (at - end) / (length - end);
    }

    private static double between(byte[] banks, int row, int next, double share, double level, double ground, double limit, int rim) {
        int a = RiverTable.bank(banks, row, rim), b = RiverTable.bank(banks, next, rim);
        if (a != RiverTable.BANK_AS_GROUND && (share == 0 || b != RiverTable.BANK_AS_GROUND)) {
            double from = a * RiverTable.FINE_BLOCKS;
            return level + (from + share * (b * RiverTable.FINE_BLOCKS - from));
        }
        if (a == b || share == 0) return ground;
        double from = a == RiverTable.BANK_AS_GROUND ? ground : level + a * RiverTable.FINE_BLOCKS;
        double to = b == RiverTable.BANK_AS_GROUND ? ground : level + b * RiverTable.FINE_BLOCKS;
        return Math.min(limit, from + share * (to - from));
    }
}
