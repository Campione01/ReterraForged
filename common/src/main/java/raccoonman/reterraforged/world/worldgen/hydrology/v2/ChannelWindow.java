package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;

/**
 * The channel segments that can matter to a square of blocks, picked once for all the columns that a caller reads there, with bounds
 * that tell for most of them that a column need not measure them. Part of the caller's scratch, so callers gain by reading
 * neighbouring columns one after the other. Any order gives the same samples.
 */
final class ChannelWindow {
    /** Side of a square in blocks. Every index cell holds whole squares. */
    static final int SQUARE = 8;
    private static final int SQUARES_PER_CELL = ChannelVectors.INDEX_CELL / SQUARE;
    /** Windows of one caller: the four squares of a chunk, or four in a row. */
    private static final int KEPT = 4;
    private static final int SEGMENTS = 32;
    private static final double HALF_DIAGONAL = Math.sqrt(0.5) * SQUARE;
    /** Within a segment that falls no more than this, its bank counts at the level of its nearest point. */
    private static final double LEVEL_BLOCKS = 1;
    /** More blocks than rounding can add to a distance or take from it. */
    private static final double ROUNDING = 1.0e-6;

    /** What {@link #bounds} holds for a segment: the least distance to its water from the middle of the square and how that changes
     * per block, its larger half-width, and two levels between which the tops of its banks lie. */
    private static final int EDGE = 0, SLOPE_X = 1, SLOPE_Z = 2, HALF_WIDTH = 3, LOWEST_TOP = 4, HIGHEST_TOP = 5, BOUNDS = 6;

    /** In index order the segments that shape a dry block of the square, give it a wet neighbour or lie within its water search. A
     * segment left out can still be the nearest channel, but then at sideReach + minBankBlocks from its water or more. */
    private int[] segments = new int[SEGMENTS];
    private double[] bounds = new double[BOUNDS * SEGMENTS];
    private int count;
    /** Places in {@link #segments} of those that can wet a block of the square, in the same order. */
    private int[] wetting = new int[SEGMENTS];
    private int wettingCount;
    private double widestCap;
    /** No bank in the square is higher than this. Infinitely low where the ground does not follow the banks. */
    private double highestTop;
    private double middleX, middleZ;
    /** Place in {@link #segments} of the one that was nearest to the last block. A good guess for the next. */
    private int guess;
    /** The {@link FluvialReader#identity} of the reader that the window was picked for, or null. */
    private Object reader;
    private int squareX, squareZ;

    /** For the last dry block the segment with the nearest water, or -1, the parameter there, the distance to its water and its width. */
    int nearest;
    double nearestT, nearestEdge, nearestWidth;
    /** Whether out.candidates had no room for all segments that may wet a neighbour of that block. */
    boolean crowded;
    private final DryBankCut.Beyond beyond = new DryBankCut.Beyond();

    private ChannelWindow() {}

    /** The window around block (x, z), which lies in this cell of the reader's channel index. */
    static ChannelWindow at(FluvialReader r, int x, int z, int cell, BlockSample scratch) {
        ChannelVectors v = r.v;
        int squareX = (int) Math.floor((x - v.indexOriginX) / SQUARE);
        int squareZ = (int) Math.floor((z - v.indexOriginZ) / SQUARE);
        ChannelWindow[] windows = scratch.windows;
        if (windows == null) {
            windows = new ChannelWindow[KEPT];
            for (int i = 0; i < KEPT; i++) windows[i] = new ChannelWindow();
            scratch.windows = windows;
        }
        ChannelWindow window = windows[squareX + 2 * squareZ & KEPT - 1];
        if (window.reader != r.identity || window.squareX != squareX || window.squareZ != squareZ) window.pick(r, squareX, squareZ, cell);
        return window;
    }

    private void pick(FluvialReader r, int squareX, int squareZ, int cell) {
        ChannelVectors v = r.v;
        ReadParameters rp = r.rp;
        reader = null;
        count = wettingCount = guess = 0;
        widestCap = 0;
        middleX = v.indexOriginX + SQUARE * (squareX + 0.5);
        middleZ = v.indexOriginZ + SQUARE * (squareZ + 0.5);
        double least = Double.POSITIVE_INFINITY;
        highestTop = Double.NEGATIVE_INFINITY;
        for (int k = v.cellStart[cell], e = v.cellStart[cell + 1]; k < e; k++) {
            int q = v.cellSegment[k];
            if (!r.inOrdinaryCell(q, squareX / SQUARES_PER_CELL, squareZ / SQUARES_PER_CELL) || r.dryAt != null && r.dryAt[q]) continue;
            double width = Math.max(v.width[q], v.width[q + 1]);
            double halfWidth = Math.max(0.5 * width, rp.minHalfWidth);
            double cap = cap(rp, width);
            double ex = (double) v.x[q + 1] - v.x[q], ez = (double) v.z[q + 1] - v.z[q];
            double t = ColumnComposer.projectionT(middleX - v.x[q], middleZ - v.z[q], ex, ez, ex * ex + ez * ez);
            double dx = middleX - v.x[q] - t * ex, dz = middleZ - v.z[q] - t * ez;
            double distance = Math.sqrt(dx * dx + dz * dz), edge = distance - halfWidth - ROUNDING;
            if (edge - HALF_DIAGONAL >= Math.max(FluvialReader.RING_REACH, Math.max(rp.waterSearch, cap))) continue;
            if (count == segments.length) {
                segments = Arrays.copyOf(segments, 2 * count);
                wetting = Arrays.copyOf(wetting, 2 * count);
                bounds = Arrays.copyOf(bounds, 2 * BOUNDS * count);
            }
            // The distance to a segment is convex, so its gradient at the middle never overestimates it anywhere. Beside the
            // middle itself the direction is lost in rounding, but no distance is less than 0.
            boolean lost = distance < 1.0e-3;
            int row = BOUNDS * count;
            bounds[row + EDGE] = lost ? edge - distance : edge;
            bounds[row + SLOPE_X] = lost ? 0 : dx / distance;
            bounds[row + SLOPE_Z] = lost ? 0 : dz / distance;
            bounds[row + HALF_WIDTH] = halfWidth;
            bounds[row + LOWEST_TOP] = r.lowestSectionLevel(q) + rp.freeboard;
            bounds[row + HIGHEST_TOP] = v.water[q] + rp.freeboard;
            if (rp.heldBetweenRivers) highestTop = Math.max(highestTop, bounds[row + HIGHEST_TOP]);
            if (edge < least) {
                least = edge;
                guess = count;
            }
            widestCap = Math.max(widestCap, cap);
            if (edge < HALF_DIAGONAL) wetting[wettingCount++] = count;
            segments[count++] = q;
        }
        this.squareX = squareX;
        this.squareZ = squareZ;
        reader = r.identity;
    }

    /** The least distance from a block of the square to the water of a segment, in blocks. Below 0 the segment may wet the block. */
    private double leastEdge(int row, double fromMiddleX, double fromMiddleZ) {
        return bounds[row + EDGE] + bounds[row + SLOPE_X] * fromMiddleX + bounds[row + SLOPE_Z] * fromMiddleZ;
    }

    /**
     * The channel segment that wets block (x, z) goes to out.waterSegment and out.waterParameter: the nearest relative to its
     * half-width, the first in index order among equals. Returns that distance in half-widths, or 1 when the block is dry.
     */
    double nearestWater(FluvialReader r, int x, int z, BlockSample out) {
        ChannelVectors v = r.v;
        double fromMiddleX = x - middleX, fromMiddleZ = z - middleZ, nearest = 1.0;
        for (int i = 0; i < wettingCount; i++) {
            int row = BOUNDS * wetting[i];
            if (leastEdge(row, fromMiddleX, fromMiddleZ) >= (nearest - 1.0) * bounds[row + HALF_WIDTH]) continue;
            int q = segments[wetting[i]];
            double ex = (double) v.x[q + 1] - v.x[q], ez = (double) v.z[q + 1] - v.z[q];
            double t = ColumnComposer.projectionT(x - (double) v.x[q], z - (double) v.z[q], ex, ez, ex * ex + ez * ez);
            double dx = v.x[q] + t * ex - x, dz = v.z[q] + t * ez - z;
            double w = v.width[q] + t * (v.width[q + 1] - v.width[q]);
            double nd = Math.sqrt(dx * dx + dz * dz) / Math.max(0.5 * w, r.rp.minHalfWidth);
            if (nd < nearest) {
                nearest = nd;
                out.waterSegment = q;
                out.waterParameter = t;
            }
        }
        return nearest;
    }

    /**
     * Measures dry block (x, z), whose ground stands at {@code surface}: finds the nearest water, puts the segments that may wet a
     * neighbour into out.candidates in index order, and includes every segment that can change the block in its section.
     */
    void measureDry(FluvialReader r, int x, int z, double surface, BlockSample out) {
        double[] ringBand = r.ringBand;
        nearest = -1;
        nearestEdge = Double.POSITIVE_INFINITY;
        crowded = false;
        out.candidateCount = 0;
        DryBankCut.begin(out, surface);
        if (count == 0) return;
        int first = guess;
        double firstDistance = include(r, x, z, surface, first, out);
        beyond.start(out, r.rp, nearestEdge, widestCap);
        double fromMiddleX = x - middleX, fromMiddleZ = z - middleZ;
        for (int k = 0; k < count; k++) {
            int row = BOUNDS * k;
            double distance = firstDistance;
            if (k != first) {
                if (beyond.unchanged(out, r.rp, surface, leastEdge(row, fromMiddleX, fromMiddleZ), bounds[row + LOWEST_TOP],
                    bounds[row + HIGHEST_TOP])) continue;
                distance = include(r, x, z, surface, k, out);
            }
            if (distance >= ringBand[segments[k]]) continue;
            if (out.candidateCount < out.candidates.length) out.candidates[out.candidateCount++] = segments[k];
            else crowded = true;
        }
        if (highestTop > Double.NEGATIVE_INFINITY && out.highSegment >= 0) followBanks(r, x, z, surface, out);
    }

    /**
     * The valley side of the water below a cascade would also cut the ground beside the water above it, and leave that water on a
     * dam. The ground therefore stays at least at the mean height of the banks around it, weighted by their nearness, and rises from
     * there as a bank does. Beside a cascade it falls with the river, and between two waters evenly from one to the other.
     */
    private void followBanks(FluvialReader r, int x, int z, double surface, BlockSample out) {
        ChannelVectors v = r.v;
        ReadParameters rp = r.rp;
        // Ground no higher than this changes nothing.
        double least = Math.max(out.lowBound, Math.min(out.highBound, surface - out.sideMost));
        if (least >= surface || DryBankCut.foot(highestTop, nearestEdge) <= least) return;
        double sum = 0, weights = 0;
        for (int k = 0; k < count; k++) {
            int q = segments[k];
            double fromX = x - (double) v.x[q], fromZ = z - (double) v.z[q];
            double ex = (double) v.x[q + 1] - v.x[q], ez = (double) v.z[q + 1] - v.z[q], squared = ex * ex + ez * ez;
            double t = ColumnComposer.projectionT(fromX, fromZ, ex, ez, squared), w = v.width[q] + t * (v.width[q + 1] - v.width[q]);
            double dx = fromX - t * ex, dz = fromZ - t * ez, halfWidth = Math.max(0.5 * w, rp.minHalfWidth), cap = cap(rp, w);
            double edge = Math.sqrt(dx * dx + dz * dz) - halfWidth, length = Math.sqrt(squared);
            if (edge >= cap || length == 0) continue;
            double beside = Math.abs(fromX * ez - fromZ * ex) / length - halfWidth, along = (fromX * ex + fromZ * ez) / length;
            double share = 1 - edge * edge / (cap * cap);
            // Each block of a fall has its own level.
            int parts = r.sectionLevel(q, 0) - r.sectionLevel(q, 1) > LEVEL_BLOCKS ? (int) Math.ceil(length) : 1;
            for (int i = 0; i < parts; i++) {
                double start = length * i / parts, end = length * (i + 1) / parts;
                double weight = share * DryBankCut.nearness(beside, along - start, end - start);
                sum += weight * (r.sectionLevel(q, Math.max(start, Math.min(end, along)) / length) + rp.freeboard);
                weights += weight;
            }
        }
        double low = DryBankCut.foot(sum / weights, nearestEdge);
        // Not a number where the only water lies so near to its cap that it weighs nothing.
        if (!(low > least)) return;
        out.lowBound = low;
        out.lowSegment = nearest;
        out.lowT = nearestT;
        out.lowEdge = nearestEdge;
        out.lowTop = r.sectionLevel(nearest, nearestT) + rp.freeboard;
    }

    /** Blocks from the water of a segment of this width over which it shapes the ground. Every reader's index lists it that far. */
    private static double cap(ReadParameters rp, double width) {
        return rp.sideReach + Math.max(rp.bankBlendWidths * width, rp.minBankBlocks);
    }

    /** Returns the distance from the block to the axis of the segment at place k. */
    private double include(FluvialReader r, int x, int z, double surface, int k, BlockSample out) {
        ChannelVectors v = r.v;
        ReadParameters rp = r.rp;
        int q = segments[k];
        double ex = (double) v.x[q + 1] - v.x[q], ez = (double) v.z[q + 1] - v.z[q];
        double t = ColumnComposer.projectionT(x - (double) v.x[q], z - (double) v.z[q], ex, ez, ex * ex + ez * ez);
        double dx = v.x[q] + t * ex - x, dz = v.z[q] + t * ez - z;
        double distance = Math.sqrt(dx * dx + dz * dz);
        double w = v.width[q] + t * (v.width[q + 1] - v.width[q]);
        double edge = distance - Math.max(0.5 * w, rp.minHalfWidth);
        // Revision 5a: a segment further than its own cap takes no part, so a stream's nearest segment is the
        // same in every index cell (the index lists a segment for all blocks within that cap).
        double cap = cap(rp, w);
        if (edge < cap) DryBankCut.include(out, rp, q, t, edge, surface, r.sectionLevel(q, t) + rp.freeboard, cap);
        if (edge < nearestEdge || edge == nearestEdge && q < nearest) {
            nearest = q;
            nearestT = t;
            nearestEdge = edge;
            nearestWidth = w;
            guess = k;
        }
        return distance;
    }

    /** All windows of one caller as they are created. Only a square with more segments than that lets them grow. */
    static long bytes() {
        return AdaptiveLeaves.arrayBytes(8L * KEPT) + KEPT * (208 + 2 * AdaptiveLeaves.arrayBytes(4L * SEGMENTS)
            + AdaptiveLeaves.arrayBytes(8L * BOUNDS * SEGMENTS));
    }
}
