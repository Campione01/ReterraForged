package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.BitSet;
import java.util.List;
import java.util.function.LongConsumer;

/**
 * The stored water bands of all rivers, so that new courses keep apart. A river may use the ground that is nearer to its own stored
 * band than to any other one, less a margin. As every river obeys that against stored bands only, two new courses cannot meet,
 * whichever is drawn first. On its side of a held band, which does not move, it may use all the ground up to the margin. Only read
 * after construction: every worker may ask.
 */
final class CourseNeighbours {
    /**
     * A station on the stored line of a river.
     *
     * @param along blocks along the line from its source
     * @param far   from this many blocks along the line on, the same river counts as another one
     * @param level water level
     */
    record Station(int river, double along, double far, double x, double z, double level) {}

    private static final double CELL_BLOCKS = 64.0;
    /** Room of {@link Nearby}: more bands than rivers that keep apart have within reach of a station. */
    static final int NEARBY_BANDS = 256;
    static final long NEARBY_BYTES = AdaptiveLeaves.arrayBytes((long) Integer.BYTES * NEARBY_BANDS);

    /** Vertices of all rivers one after the other, with the first one of each river and the end of the last. */
    private final int[] start;
    private final int[] riverOf;
    /** For each river, the one it ends in or -1, from how many blocks after its source on it may meet that one, and the taper.
     * One that is led there later ignores its receiver from the same place on, else that place is infinitely far away. */
    private final int[] receiver;
    private final double[] meetsFrom, taper, ledFrom;
    /** Bands that stay where they are, named by their upstream vertex. */
    private final BitSet still;
    private final double[] x, z, half, water, arc;
    private final double originX, originZ;
    private final int cellsX, cellsZ;
    private final int[] cellStart, cellBand;
    /** A two-width margin belongs only to a tributary and its own receiver. */
    private final double[] joinReach;
    private final double marginReach;

    CourseNeighbours(List<RiverCourses.River> rivers, CourseRules rules) {
        this(rivers, rules, false);
    }

    CourseNeighbours(List<RiverCourses.River> rivers, CourseRules rules, boolean finalBanks) {
        this(rivers, rules, finalBanks, bytes -> {});
    }

    CourseNeighbours(List<RiverCourses.River> rivers, CourseRules rules, boolean finalBanks, LongConsumer grant) {
        int vertices = 0, longest = 0;
        for (var river : rivers) {
            int n = river.rows()[0].length;
            vertices = Math.addExact(vertices, n);
            longest = Math.max(longest, n);
        }
        long columns = columns(rivers.size(), vertices);
        if (finalBanks) columns += AdaptiveLeaves.arrayBytes(8L * rivers.size());
        long arcBytes = AdaptiveLeaves.arrayBytes(8L * longest);
        if (vertices > 0) grant.accept(columns + arcBytes);
        start = new int[rivers.size() + 1];
        for (int k = 0; k < rivers.size(); k++) start[k + 1] = start[k] + rivers.get(k).rows()[0].length;
        riverOf = new int[vertices];
        receiver = new int[rivers.size()];
        joinReach = finalBanks ? new double[rivers.size()] : null;
        meetsFrom = new double[rivers.size()];
        taper = new double[rivers.size()];
        ledFrom = new double[rivers.size()];
        still = new BitSet(vertices);
        x = new double[vertices];
        z = new double[vertices];
        half = new double[vertices];
        water = new double[vertices];
        arc = new double[vertices];
        double left = Double.POSITIVE_INFINITY, top = left, right = Double.NEGATIVE_INFINITY, bottom = right, widest = 0;
        for (int k = 0; k < rivers.size(); k++) {
            var river = rivers.get(k);
            double[][] rows = river.rows();
            double[] along = ChannelNetwork.arc(rows);
            double arm = 0;
            receiver[k] = river.receiver();
            approach(k, rivers, rules, along, 0);
            for (int i = 0; i < along.length; i++) {
                int v = start[k] + i;
                riverOf[v] = k;
                still.set(v, i >= river.mouth() || river.held().get(i) && river.held().get(i + 1));
                x[v] = rows[CourseLine.X][i];
                z[v] = rows[CourseLine.Z][i];
                water[v] = rows[CourseLine.WATER][i];
                half[v] = rules.halfWidth(rows[CourseLine.WIDTH][i]);
                arc[v] = along[i];
                left = Math.min(left, x[v]);
                right = Math.max(right, x[v]);
                top = Math.min(top, z[v]);
                bottom = Math.max(bottom, z[v]);
                arm = Math.max(arm, half[v]);
            }
            widest = Math.max(widest, arm);
            if (finalBanks && receiver[k] >= 0) {
                // Leave a block for rounding of the interpolated band and its box.
                double margin = 2 * arm + 1;
                joinReach[k] = Math.max(joinReach[k], margin);
                joinReach[receiver[k]] = Math.max(joinReach[receiver[k]], margin);
            }
        }
        marginReach = finalBanks ? Math.max(CourseRules.MAX_GAP_BLOCKS, 2 * widest) : CourseRules.MAX_GAP_BLOCKS;
        originX = vertices == 0 ? 0 : left - widest;
        originZ = vertices == 0 ? 0 : top - widest;
        cellsX = vertices == 0 ? 1 : 1 + (int) ((right + widest - originX) / CELL_BLOCKS);
        cellsZ = vertices == 0 ? 1 : 1 + (int) ((bottom + widest - originZ) / CELL_BLOCKS);
        int slots = Math.addExact(Math.multiplyExact(cellsX, cellsZ), 1);
        long prefix = AdaptiveLeaves.arrayBytes(4L * slots);
        if (vertices > 0 && prefix > arcBytes) grant.accept(columns + prefix);
        int[] ends = new int[slots];
        eachCell(ends, null);
        for (int cell = 0; cell + 1 < ends.length; cell++) ends[cell + 1] = Math.addExact(ends[cell + 1], ends[cell]);
        cellStart = ends;
        // The prefix and its insertion cursors coexist with every band-cell entry.
        int entries = ends[slots - 1];
        if (vertices > 0) grant.accept(columns + 2 * prefix + AdaptiveLeaves.arrayBytes(4L * entries));
        cellBand = new int[entries];
        eachCell(ends.clone(), cellBand);
    }

    private void approach(int k, List<RiverCourses.River> rivers, CourseRules rules, double[] along, int offset) {
        var river = rivers.get(k);
        ledFrom[k] = Double.POSITIVE_INFINITY;
        if (river.tail() >= 0) {
            meetsFrom[k] = ledFrom[k] = along[offset + river.tail()];
        } else if (receiver[k] >= 0) {
            double width = rivers.get(receiver[k]).rows()[CourseLine.WIDTH][river.join()];
            meetsFrom[k] = along[offset + river.mouth()] - rules.mouth(width);
            taper[k] = CourseRules.MOUTH_TAPER_WIDTHS * width;
        }
    }

    /** A refusal changes the holds and the start of an approach. The indexed input chords stay put. */
    void keep(List<RiverCourses.River> rivers, BitSet affected, CourseRules rules) {
        for (int k = affected.nextSetBit(0); k >= 0; k = affected.nextSetBit(k + 1)) {
            var river = rivers.get(k);
            approach(k, rivers, rules, arc, start[k]);
            for (int i = 0; i < river.mouth(); i++) {
                still.set(start[k] + i, river.held().get(i) && river.held().get(i + 1));
            }
        }
    }

    /** Increase of the boxes of this river after the banks moved, in blocks on either coordinate. */
    double growth(int river, double[] east, double[] south, double[] width, CourseRules rules) {
        double shift = 0, wider = 0;
        for (int i = 0; i < east.length; i++) {
            int v = start[river] + i;
            shift = Math.max(shift, Math.max(Math.abs(east[i] - x[v]), Math.abs(south[i] - z[v])));
            wider = Math.max(wider, rules.halfWidth(width[i]) - half[v]);
        }
        return shift + wider;
    }

    interface WaterTest {
        boolean touches(int river, int segment);
    }

    /** All arms, including the original river and confluence approaches. Test their final geometry. */
    boolean anyWater(double px, double pz, double reach, WaterTest test) {
        int x0 = Math.max(0, cell(px - reach - originX)), x1 = Math.min(cellsX - 1, cell(px + reach - originX));
        int z0 = Math.max(0, cell(pz - reach - originZ)), z1 = Math.min(cellsZ - 1, cell(pz + reach - originZ));
        for (int cz = z0; cz <= z1; cz++) for (int cx = x0; cx <= x1; cx++) {
            int cell = cz * cellsX + cx;
            for (int at = cellStart[cell]; at < cellStart[cell + 1]; at++) {
                int v = cellBand[at], river = riverOf[v];
                if (test.touches(river, v - start[river])) return true;
            }
        }
        return false;
    }

    /** Count, then enter each band in vertex order in every cell its box touches. */
    private void eachCell(int[] cursor, int[] bands) {
        for (int v = 0; v + 1 < x.length; v++) {
            if (riverOf[v] != riverOf[v + 1]) continue;
            int x0 = Math.max(0, cell(left(v) - originX)), x1 = Math.min(cellsX - 1, cell(right(v) - originX));
            int z0 = Math.max(0, cell(top(v) - originZ)), z1 = Math.min(cellsZ - 1, cell(bottom(v) - originZ));
            for (int cz = z0; cz <= z1; cz++) {
                int first = cz * cellsX + x0, last = cz * cellsX + x1;
                if (bands == null) {
                    for (int c = first; c <= last; c++) cursor[c + 1]++;
                } else {
                    for (int c = first; c <= last; c++) bands[cursor[c]++] = v;
                }
            }
        }
    }

    // The box round a band.
    private double left(int v) { return Math.min(x[v], x[v + 1]) - Math.max(half[v], half[v + 1]); }
    private double right(int v) { return Math.max(x[v], x[v + 1]) + Math.max(half[v], half[v + 1]); }
    private double top(int v) { return Math.min(z[v], z[v + 1]) - Math.max(half[v], half[v + 1]); }
    private double bottom(int v) { return Math.max(z[v], z[v + 1]) + Math.max(half[v], half[v + 1]); }

    private static int cell(double distance) {
        return (int) Math.floor(distance / CELL_BLOCKS);
    }

    private static long columns(int rivers, int vertices) {
        return 5 * AdaptiveLeaves.arrayBytes(8L * vertices) + AdaptiveLeaves.arrayBytes(4L * vertices)
            + AdaptiveLeaves.arrayBytes(8L * Math.ceilDiv(vertices, Long.SIZE))
            + AdaptiveLeaves.arrayBytes(4L * (rivers + 1L)) + AdaptiveLeaves.arrayBytes(4L * rivers)
            + 3 * AdaptiveLeaves.arrayBytes(8L * rivers);
    }

    /**
     * Dry blocks between a station and the nearest band of another river, or of a far arm of the same one, after the margin that
     * {@link CourseRules#gap} asks for. Negative inside a margin or a band, and at most {@code limit}.
     */
    double free(Station from, double limit) {
        // Its own next arm bounds the way of nearly every station, and it begins this far off.
        for (double within = from.far + CELL_BLOCKS / 4; within < limit; within *= 2) {
            double free = nearest(from, from.x, from.z, 0, within, 0);
            if (free < within) return free;
        }
        return nearest(from, from.x, from.z, 0, limit, 0);
    }

    /** The least of {@link #dry} over the bands round a point to which a station moves and round the station, at most {@code limit}. */
    private double nearest(Station from, double px, double pz, double relief, double limit, double credit) {
        int ignored = ignoredReceiver(from);
        double margin = joinReach == null ? marginReach : Math.min(marginReach, Math.max(CourseRules.MAX_GAP_BLOCKS, joinReach[from.river]));
        double best = limit, reach = limit + margin;
        int x0 = Math.max(0, cell(Math.min(px, from.x) - reach - originX)), x1 = Math.min(cellsX - 1, cell(Math.max(px, from.x) + reach - originX));
        int z0 = Math.max(0, cell(Math.min(pz, from.z) - reach - originZ)), z1 = Math.min(cellsZ - 1, cell(Math.max(pz, from.z) + reach - originZ));
        for (int cz = z0; cz <= z1; cz++) {
            for (int cx = x0; cx <= x1; cx++) {
                int cell = cz * cellsX + cx;
                int first = cellStart[cell], end = cellStart[cell + 1];
                if (first == end || wholeRiver(first, end, from)) continue;
                for (int at = first; at < end; at++) {
                    int v = cellBand[at];
                    if (!counts(v, from, ignored)) continue;
                    double west = left(v), north = top(v);
                    // A wide band can cover several cells. The first cell common to both
                    // rectangles owns its projection, as in Nearby.collect.
                    if (cx > x0 && cell(west - originX) < cx || cz > z0 && cell(north - originZ) < cz) continue;
                    if (credit == 0) {
                        double r = Math.max(0, best + margin);
                        if (west > px + r || right(v) < px - r || north > pz + r || bottom(v) < pz - r) continue;
                    }
                    best = Math.min(best, dry(v, from, px, pz, relief, credit));
                }
            }
        }
        return best;
    }

    /** The cells are in vertex order. If both extremes belong to the excluded reach then so does every band between. */
    private boolean wholeRiver(int first, int end, Station from) {
        int a = cellBand[first], b = cellBand[end - 1];
        return riverOf[a] == from.river && riverOf[b] == from.river
            && arc[a + 1] >= from.along - from.far && arc[b] <= from.along + from.far;
    }

    /** Keep a receiver clear of the dry approach, even along a tail that kept its old pin. */
    void expose(int arm, int firstWet) {
        meetsFrom[arm] = arc[Math.min(start[arm] + firstWet, start[arm + 1] - 1)];
    }

    /** Once on the led approach the whole receiver is exempt, independent of which band lies in the cell. */
    private int ignoredReceiver(Station from) {
        return from.along >= ledFrom[from.river] ? receiver[from.river] : -1;
    }

    /** Whether a band can stand in the way of a station outside the station's own reach and the join. */
    private boolean counts(int v, Station from, int ignored) {
        int other = riverOf[v];
        if (other == from.river && arc[v + 1] >= from.along - from.far && arc[v] <= from.along + from.far) return false;
        return other != ignored && (receiver[other] != from.river || arc[v] < meetsFrom[other]);
    }

    /**
     * Dry blocks between a point to which a station moves and one band that counts for it, after the margin.
     *
     * @param relief blocks by which the margin shrinks
     * @param credit blocks by which a band that stays where it is counts as farther away, as long as the way does not cross it
     */
    private double dry(int v, Station from, double px, double pz, double relief, double credit) {
        int other = riverOf[v];
        boolean ends = receiver[other] == from.river;
        double last = ends ? Math.min(1, (meetsFrom[other] - arc[v]) / (arc[v + 1] - arc[v])) : 1;
        double dx = x[v + 1] - x[v], dz = z[v + 1] - z[v], squared = dx * dx + dz * dz;
        boolean stays = credit > 0 && still.get(v);
        if (stays && crosses(v, last * dx, last * dz, from, px, pz)) return Double.NEGATIVE_INFINITY;
        double t = squared == 0 ? 0 : Math.clamp(((px - x[v]) * dx + (pz - z[v]) * dz) / squared, 0, last);
        double ox = x[v] + t * dx - px, oz = z[v] + t * dz - pz;
        double margin = CourseRules.gap(from.level - (water[v] + t * (water[v + 1] - water[v])));
        if (joinReach != null && (ends || other == receiver[from.river])) {
            double tributary = ends ? half[v] + t * (half[v + 1] - half[v]) : half[start[from.river + 1] - 1];
            margin = Math.max(margin, Math.max(CourseRules.STRIP_BLOCKS, 2 * tributary));
        }
        double edge = half[v] + t * (half[v + 1] - half[v]) + Math.max(0, margin - relief);
        if (ends && taper[other] > 0) {
            double before = meetsFrom[other] - arc[v] - t * (arc[v + 1] - arc[v]);
            if (before < taper[other]) edge = EpochPlanformCorridor.lerp(CourseRules.MOUTH_AXIS_BLOCKS, edge, before / taper[other]);
        }
        return Math.sqrt(ox * ox + oz * oz) - edge + (stays ? credit : 0);
    }

    /**
     * One worker's bands that count for one station, collected once for all the places to which it might move. For a station with more
     * than {@link #NEARBY_BANDS} of them every place asks the cells instead, so that nothing outgrows what the workspace counts.
     */
    final class Nearby {
        /** A station is tried farther and farther out, so that more is collected than the first place needs. */
        private static final double AHEAD = 1.5;
        private final int[] bands = new int[NEARBY_BANDS];
        private int count;
        private boolean crowded;
        private Station from;
        private double reach;

        boolean empty(Station station, double px, double pz, double away) {
            double needed = Math.max(Math.abs(px - station.x), Math.abs(pz - station.z)) + away + CourseRules.MAX_GAP_BLOCKS;
            if (station != from || needed > reach) collect(station, AHEAD * needed);
            if (crowded) return false;
            if (count == 0) return true;
            // The adjacent segment already reaches the station. Its distance from the query
            // cannot exceed away, so taken() can only visit a subset of this rectangle.
            double r = away + marginReach + 1;
            double x0 = Math.min(station.x, px - r), x1 = Math.max(station.x, px + r);
            double z0 = Math.min(station.z, pz - r), z1 = Math.max(station.z, pz + r);
            for (int k = 0; k < count; k++) {
                int v = bands[k];
                if (left(v) <= x1 && right(v) >= x0 && top(v) <= z1 && bottom(v) >= z0) return false;
            }
            return true;
        }

        /**
         * Whether a station may not carry its river to a point, because the ground there is for another one.
         *
         * @param station the same object for all places of one station
         * @param own     dry blocks from the point to the stored band of the station's river, more than 0
         * @param relief  blocks by which the stored line itself is short of its margin at the station; the margin shrinks by it
         */
        boolean taken(Station station, double px, double pz, double relief, double own) {
            double needed = Math.max(Math.abs(px - station.x), Math.abs(pz - station.z)) + own + CourseRules.MAX_GAP_BLOCKS;
            if (station != from || needed > reach) collect(station, AHEAD * needed);
            if (crowded) return nearest(station, px, pz, relief, own, own) < own;
            // Include the entire approach for crossings of stationary bands and leave a block for roundoff.
            double r = own + marginReach + 1;
            double x0 = Math.min(station.x, px - r), x1 = Math.max(station.x, px + r);
            double z0 = Math.min(station.z, pz - r), z1 = Math.max(station.z, pz + r);
            for (int k = 0; k < count; k++) {
                int v = bands[k];
                if (left(v) > x1 || right(v) < x0 || top(v) > z1 || bottom(v) < z0) continue;
                if (dry(v, station, px, pz, relief, own) < own) return true;
            }
            return false;
        }

        private void collect(Station station, double blocks) {
            from = station;
            int ignored = ignoredReceiver(station);
            reach = blocks;
            count = 0;
            crowded = false;
            double west = from.x - reach, east = from.x + reach, north = from.z - reach, south = from.z + reach;
            int x0 = Math.max(0, cell(west - originX)), x1 = Math.min(cellsX - 1, cell(east - originX));
            int z0 = Math.max(0, cell(north - originZ)), z1 = Math.min(cellsZ - 1, cell(south - originZ));
            for (int cz = z0; cz <= z1; cz++) {
                for (int cx = x0; cx <= x1; cx++) {
                    int cell = cz * cellsX + cx;
                    if (cellStart[cell] == cellStart[cell + 1] || wholeRiver(cellStart[cell], cellStart[cell + 1], from)) continue;
                    for (int at = cellStart[cell]; at < cellStart[cell + 1]; at++) {
                        int v = cellBand[at];
                        double left = left(v), top = top(v);
                        if (left > east || top > south || right(v) < west || bottom(v) < north) continue;
                        // A band in several of these cells is taken from the first one.
                        if (cx != Math.max(x0, cell(left - originX)) || cz != Math.max(z0, cell(top - originZ)) || !counts(v, from, ignored)) continue;
                        if (count == bands.length) {
                            // Farther out there are no fewer.
                            crowded = true;
                            reach = Double.POSITIVE_INFINITY;
                            return;
                        }
                        bands[count++] = v;
                    }
                }
            }
        }
    }

    /** Whether the way from a station to a point crosses the band that starts at vertex {@code v} and is this long. */
    private boolean crosses(int v, double dx, double dz, Station from, double px, double pz) {
        double wx = px - from.x, wz = pz - from.z, ax = x[v] - from.x, az = z[v] - from.z;
        double start = wx * az - wz * ax, end = start + wx * dz - wz * dx;
        double left = dz * ax - dx * az, right = left + dx * wz - dz * wx;
        return start < 0 != end < 0 && left < 0 != right < 0;
    }
}
