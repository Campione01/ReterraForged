package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.BitSet;
import java.util.List;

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

    CourseNeighbours(List<RiverCourses.River> rivers, CourseRules rules) {
        start = new int[rivers.size() + 1];
        for (int k = 0; k < rivers.size(); k++) start[k + 1] = Math.addExact(start[k], rivers.get(k).rows()[0].length);
        int vertices = start[rivers.size()];
        riverOf = new int[vertices];
        receiver = new int[rivers.size()];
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
            receiver[k] = river.receiver();
            ledFrom[k] = Double.POSITIVE_INFINITY;
            if (river.tail() >= 0) {
                meetsFrom[k] = ledFrom[k] = along[river.tail()];
            } else if (receiver[k] >= 0) {
                double width = rivers.get(receiver[k]).rows()[CourseLine.WIDTH][river.join()];
                meetsFrom[k] = along[river.mouth()] - rules.mouth(width);
                taper[k] = CourseRules.MOUTH_TAPER_WIDTHS * width;
            }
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
                widest = Math.max(widest, half[v]);
            }
        }
        originX = vertices == 0 ? 0 : left - widest;
        originZ = vertices == 0 ? 0 : top - widest;
        cellsX = vertices == 0 ? 1 : 1 + (int) ((right + widest - originX) / CELL_BLOCKS);
        cellsZ = vertices == 0 ? 1 : 1 + (int) ((bottom + widest - originZ) / CELL_BLOCKS);
        int[] ends = new int[Math.addExact(Math.multiplyExact(cellsX, cellsZ), 1)];
        eachCell((cell, band) -> ends[cell + 1]++);
        for (int cell = 0; cell + 1 < ends.length; cell++) ends[cell + 1] = Math.addExact(ends[cell + 1], ends[cell]);
        cellStart = ends;
        cellBand = new int[ends[ends.length - 1]];
        int[] next = ends.clone();
        eachCell((cell, band) -> cellBand[next[cell]++] = band);
    }

    private interface CellVisitor {
        void accept(int cell, int band);
    }

    /** Every cell that the box round each band touches. A band is named by its upstream vertex. */
    private void eachCell(CellVisitor visitor) {
        for (int v = 0; v + 1 < x.length; v++) {
            if (riverOf[v] != riverOf[v + 1]) continue;
            double reach = Math.max(half[v], half[v + 1]);
            int x0 = cell(Math.min(x[v], x[v + 1]) - reach - originX), x1 = cell(Math.max(x[v], x[v + 1]) + reach - originX);
            int z0 = cell(Math.min(z[v], z[v + 1]) - reach - originZ), z1 = cell(Math.max(z[v], z[v + 1]) + reach - originZ);
            for (int cz = Math.max(0, z0); cz <= Math.min(cellsZ - 1, z1); cz++) {
                for (int cx = Math.max(0, x0); cx <= Math.min(cellsX - 1, x1); cx++) visitor.accept(cz * cellsX + cx, v);
            }
        }
    }

    private static int cell(double distance) {
        return (int) Math.floor(distance / CELL_BLOCKS);
    }

    static long bytes(int rivers, int vertices, double widthBlocks, double heightBlocks) {
        long cells = (long) ((widthBlocks / CELL_BLOCKS + 3) * (heightBlocks / CELL_BLOCKS + 3));
        // A band is rarely longer than a cell. Four cells each leave room for the wide ones.
        return 5 * AdaptiveLeaves.arrayBytes(8L * vertices) + 2 * AdaptiveLeaves.arrayBytes(4L * vertices)
            + 4 * AdaptiveLeaves.arrayBytes(8L * rivers)
            + 2 * AdaptiveLeaves.arrayBytes(4L * cells) + AdaptiveLeaves.arrayBytes(16L * vertices);
    }

    /**
     * Dry blocks between a station and the nearest band of another river, or of a far arm of the same one, after the margin that
     * {@link CourseRules#gap} asks for. Negative inside a margin or a band, and at most {@code limit}.
     */
    double free(Station from, double limit) {
        return nearest(from, from.x, from.z, 0, limit, 0);
    }

    /**
     * Whether a station may not carry its river to a point, because the ground there is for another one.
     *
     * @param own    dry blocks from the point to the stored band of the station's river, more than 0
     * @param relief blocks by which the stored line itself is short of its margin at the station; the margin shrinks by it
     */
    boolean taken(Station from, double px, double pz, double relief, double own) {
        return nearest(from, px, pz, relief, own, own) < own;
    }

    /**
     * As {@link #free}, but from a point to which the station moves.
     *
     * @param credit blocks by which a band that stays where it is counts as farther away, as long as the way does not cross it
     */
    private double nearest(Station from, double px, double pz, double relief, double limit, double credit) {
        double best = limit, reach = limit + CourseRules.MAX_GAP_BLOCKS;
        int x0 = Math.max(0, cell(Math.min(px, from.x) - reach - originX)), x1 = Math.min(cellsX - 1, cell(Math.max(px, from.x) + reach - originX));
        int z0 = Math.max(0, cell(Math.min(pz, from.z) - reach - originZ)), z1 = Math.min(cellsZ - 1, cell(Math.max(pz, from.z) + reach - originZ));
        for (int cz = z0; cz <= z1; cz++) {
            for (int cx = x0; cx <= x1; cx++) {
                int cell = cz * cellsX + cx;
                for (int at = cellStart[cell]; at < cellStart[cell + 1]; at++) {
                    int v = cellBand[at], other = riverOf[v];
                    if (other == receiver[from.river] && from.along >= ledFrom[from.river]) continue;
                    if (other == from.river && arc[v + 1] >= from.along - from.far && arc[v] <= from.along + from.far) continue;
                    boolean ends = receiver[other] == from.river;
                    if (ends && arc[v] >= meetsFrom[other]) continue;
                    double last = ends ? Math.min(1, (meetsFrom[other] - arc[v]) / (arc[v + 1] - arc[v])) : 1;
                    double dx = x[v + 1] - x[v], dz = z[v + 1] - z[v], squared = dx * dx + dz * dz;
                    boolean stays = credit > 0 && still.get(v);
                    if (stays && crosses(v, last * dx, last * dz, from, px, pz)) return Double.NEGATIVE_INFINITY;
                    double t = squared == 0 ? 0 : Math.clamp(((px - x[v]) * dx + (pz - z[v]) * dz) / squared, 0, last);
                    double ox = x[v] + t * dx - px, oz = z[v] + t * dz - pz;
                    double margin = CourseRules.gap(from.level - (water[v] + t * (water[v + 1] - water[v])));
                    double edge = half[v] + t * (half[v + 1] - half[v]) + Math.max(0, margin - relief);
                    if (ends && taper[other] > 0) {
                        double before = meetsFrom[other] - arc[v] - t * (arc[v + 1] - arc[v]);
                        if (before < taper[other]) edge = EpochPlanformCorridor.lerp(CourseRules.MOUTH_AXIS_BLOCKS, edge, before / taper[other]);
                    }
                    best = Math.min(best, Math.sqrt(ox * ox + oz * oz) - edge + (stays ? credit : 0));
                }
            }
        }
        return best;
    }

    /** Whether the way from a station to a point crosses the band that starts at vertex {@code v} and is this long. */
    private boolean crosses(int v, double dx, double dz, Station from, double px, double pz) {
        double wx = px - from.x, wz = pz - from.z, ax = x[v] - from.x, az = z[v] - from.z;
        double start = wx * az - wz * ax, end = start + wx * dz - wz * dx;
        double left = dz * ax - dx * az, right = left + dx * wz - dz * wx;
        return start < 0 != end < 0 && left < 0 != right < 0;
    }
}
