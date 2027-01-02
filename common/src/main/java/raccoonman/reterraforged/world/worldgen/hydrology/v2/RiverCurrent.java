package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import raccoonman.reterraforged.world.worldgen.hydrology.current.ChunkCurrent;

/** Which way the rivers of a landmass flow. Read apart from the columns, because only the few that a river wets have a current. */
public final class RiverCurrent {
    /** Strength of a flow without width and fall, its growth per block of width, and per block that the river falls in one block of course. */
    private static final double STRENGTH = 0.12, PER_WIDTH = 0.025, PER_GRADE = 2.0;
    /** Velocity scale in m/s between the level main rivers and rapids of the Quick and Full islands. */
    private static final double VELOCITY_SCALE = 3.2;
    /** Share of the strength at a spring, and at a mouth into the sea. Both are reached within the last segment. */
    private static final double AT_SPRING = 0.5, AT_SEA = 0.15;
    /** The pools of a river up to the first width stand still, from the second on they keep the share. A boat must not stop in every bend. */
    private static final double STILL_POOL_WIDTH = 6, FLOWING_POOL_WIDTH = 12, POOL_SHARE = 0.5;

    private RiverCurrent() {}

    /**
     * Current of an open channel in the placement plan. Tables distinguish its flowing arms from standing water and bars.
     * Any thread, each with its own scratch.
     *
     * @return packed by {@link ChunkCurrent#pack}, 0 where no living river is
     */
    public static byte at(FluvialReader r, int x, int z, BlockSample scratch) {
        if (r.v.table != null) {
            // Placement chooses the channel by position. Its certified shore, exact rows and deltas take precedence.
            r.sampleForClassification(x, z, r.h.seaLevel, scratch);
            if (scratch.landform != BlockSample.CHANNEL || scratch.waterSegment < 0
                || r.kindAt != null && r.kindAt[scratch.waterSegment] != ChannelVectors.KIND_ACTIVE) return 0;
            int place = ColumnClass.place(scratch.columnClass);
            if (r.rp.softWaters) return planned(r, x, z, (int) Math.floor(scratch.water), place, scratch);
            return still(place) ? 0 : along(r, scratch.waterSegment, scratch.waterParameter, x, z, place == ColumnClass.PLACE_POOL, null);
        }
        return fromVectors(r, x, z, scratch, false);
    }

    /** Surface worker. The open water plan has resolved ownership, shore and exact overrides. Only the tangent needs the index. */
    public static byte planned(FluvialReader r, int x, int z, int waterY, int place, BlockSample scratch) {
        if (r.v.table != null && (still(place) || r.v.deltas != null && waterY <= Math.round(r.h.seaLevel)
            && DeltaColumns.kind(r.v.deltas.at(x, z)) == DeltaColumns.ARM)) return 0;
        if (r.rp.softWaters && r.v.table != null) {
            // A bent front shifts the water level. The flow follows the local arm.
            // Repeating the shore vote here would also fetch the terrain a second time.
            var axis = RiverChoice.tangent(r, x, z, scratch);
            int q = axis.segment;
            if (q < 0 || r.kindAt != null && r.kindAt[q] != ChannelVectors.KIND_ACTIVE) return 0;
            return along(r, q, axis.parameter, x, z, place == ColumnClass.PLACE_POOL, axis);
        }
        return fromVectors(r, x, z, scratch, r.v.table != null && place == ColumnClass.PLACE_POOL);
    }

    private static boolean still(int place) {
        return place == ColumnClass.PLACE_BAR || place == ColumnClass.PLACE_DRY_BED;
    }

    // Manning base n adapted from FHWA HEC-20, table 3.1. Blend n across row boundaries.
    private static double roughness(byte grain) {
        return switch (grain & ((1 << RiverTable.GRAIN_STRENGTH_SHIFT) - 1)) {
            case ColumnClass.GRAIN_ROCK -> 0.045;
            case ColumnClass.GRAIN_COARSE_GRAVEL -> 0.035;
            case ColumnClass.GRAIN_FINE_SAND -> 0.022;
            case ColumnClass.GRAIN_MUD -> 0.020;
            default -> 0.028; // Gravel and sand, also the neutral row.
        };
    }

    // One block per 2,500 along the bed where the stored surface is level.
    private static final double BED_SLOPE = 0.0004;

    private static double velocity(ChannelVectors v, int stream, int q, double t, double at, double half,
                                   double left, double right, double offset, double grade) {
        RiverTable table = v.table;
        int i = (int) at, j = Math.min(i + 1, table.start[stream + 1] - 1);
        double f = at - i;
        // The row grade can round below a block. A wetted step still has a one-block trough (RiverRows.grade).
        double depth = Math.max(1, RiverSection.depth(v, q, t)
            + RiverTable.FINE_BLOCKS * (table.deepBy[i] + f * (table.deepBy[j] - table.deepBy[i])));
        double shift = (table.deepAt[i] + f * (table.deepAt[j] - table.deepAt[i])) * RiverTable.DEEP_AT_SHARE;
        double line = RiverSection.armLine(left, right, depth, shift, half);
        double span = offset < line ? line - left : right - line;
        double side = Math.abs(offset - line) / span;
        double profile = 1.2 - 0.85 * Planform.smooth(side);
        double width = right - left, mean = depth * (2.0 / 3);
        double radius = width * mean / (width + 2 * mean);
        double n = roughness(table.grain[i]);
        n += f * (roughness(table.grain[j]) - n);
        return profile * Math.cbrt(radius * radius) * Math.sqrt(Math.max(BED_SLOPE, grade)) / n;
    }

    private static byte fromVectors(FluvialReader r, int x, int z, BlockSample scratch, boolean pool) {
        int cell = ColumnComposer.channelCell(r.v, x, z);
        if (cell < 0) return 0;
        boolean wet;
        if (r.rp.sideReach > 0.0) {
            wet = ChannelWindow.at(r, x, z, cell, scratch).nearestWater(r, x, z, scratch) < 1.0;
        } else {
            wet = ChannelBanks.channelWater(r, x, z, scratch, true) > Double.NEGATIVE_INFINITY;
        }
        if (!wet || r.kindAt != null && r.kindAt[scratch.waterSegment] != ChannelVectors.KIND_ACTIVE) return 0;
        if (r.rp.riffleFronts) {
            int q = scratch.waterSegment, stream = r.streamOf(q);
            double t = scratch.waterParameter;
            RiffleFront.move(r, stream, RiverSection.row(r.v, r.arcAt, stream, q, t),
                RiverSection.offset(r.v, q, t, x, z), x, z, scratch);
        }
        return along(r, scratch.waterSegment, scratch.waterParameter, x, z, pool, null);
    }

    private static byte along(FluvialReader r, int q, double t, int x, int z, boolean pool, RiverChoice axis) {
        ChannelVectors v = r.v;
        int stream = r.streamOf(q), start = v.start[stream], end = v.start[stream + 1] - 1;
        // The direction turns evenly from vertex to vertex, so two segments agree where they meet, also across chunks.
        int before = Math.max(start, q - 1), after = Math.min(end, q + 2);
        double fromX = (double) v.x[q + 1] - v.x[before], fromZ = (double) v.z[q + 1] - v.z[before];
        double toX = (double) v.x[after] - v.x[q], toZ = (double) v.z[after] - v.z[q];
        double dx = fromX + t * (toX - fromX), dz = fromZ + t * (toZ - fromZ);
        double ex = (double) v.x[q + 1] - v.x[q], ez = (double) v.z[q + 1] - v.z[q];
        if (dx * ex + dz * ez <= 0) { // In a very tight bend the mean would point upstream.
            dx = ex;
            dz = ez;
        }
        // The soft-water projection already has the placed width. Producer 34 still uses the raw width.
        boolean hydraulic = axis != null && r.rp.gradedFills;
        double width = hydraulic ? axis.width : v.width[q] + t * (v.width[q + 1] - v.width[q]), river = width;
        double grade = (v.water[before] - v.water[after]) / Math.max(1, r.arcAt[after] - r.arcAt[before]);
        double strength;
        if (v.table != null) {
            double at = RiverSection.row(v, r.arcAt, stream, q, t);
            double half = RiverSection.halfWidth(width, r.rp.minHalfWidth);
            double offset = RiverSection.offset(v, q, t, x, z);
            double left = RiverSection.edge(v.table, stream, at, half, offset, false);
            double right = RiverSection.edge(v.table, stream, at, half, offset, true);
            if (!(left < right)) return 0;
            width = right - left;
            double slope = RiverSection.armSlope(v.table, stream, at, half, offset, r.arcAt[end] - r.arcAt[start]);
            double forward = dx;
            dx -= slope * dz;
            dz += slope * forward;
            if (dx * ex + dz * ez <= 0) {
                dx = ex - slope * ez;
                dz = ez + slope * ex;
            }
            double distance = (r.arcAt[after] - r.arcAt[before]) * Math.sqrt(1.0 + slope * slope);
            grade = (r.effectiveLevel(before, 0) - r.effectiveLevel(after - 1, 1)) / Math.max(1, distance);
            if (hydraulic) {
                if (river < BrookJogs.WIDEST) {
                    BrookJogs jogs = r.derived().jogs();
                    if (jogs != null && jogs.on(q) && RiverEdges.active(r, q)) offset -= jogs.shift(r, stream, at, river);
                }
                double speed = velocity(v, stream, q, t, at, half, left, right, offset, grade);
                strength = speed / Math.sqrt(speed * speed + VELOCITY_SCALE * VELOCITY_SCALE);
            } else {
                strength = legacy(width, grade);
            }
        } else {
            strength = legacy(width, grade);
        }
        if (pool) {
            if (river <= STILL_POOL_WIDTH) return 0;
            strength *= POOL_SHARE * Math.min(1, (river - STILL_POOL_WIDTH) / (FLOWING_POOL_WIDTH - STILL_POOL_WIDTH));
        }
        // Repeated endpoints carry levels but no current. The first and last real chords meet the same arc ends.
        boolean first = r.rp.softWaters ? r.arcAt[q] == r.arcAt[start] : q == start;
        boolean last = r.rp.softWaters ? r.arcAt[q + 1] == r.arcAt[end] : q == end - 1;
        if (first) strength *= AT_SPRING + (1 - AT_SPRING) * t;
        if (last && v.water[end] <= r.h.seaLevel) strength *= 1 - (1 - AT_SEA) * t;
        return ChunkCurrent.pack(dx, dz, strength);
    }

    private static double legacy(double width, double grade) {
        return Math.min(1, STRENGTH + PER_WIDTH * width + PER_GRADE * Math.max(0, grade));
    }
}
