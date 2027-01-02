package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import java.util.BitSet;

/**
 * The ground and the sea around one river mouth: the nodes of the lattice, between which it interpolates, and on squares of
 * {@link #SQUARE} blocks what an arm of the river feels, the distance to the coast and the way out. All positions are blocks of the
 * world. Belongs to the one task that makes the delta.
 */
final class DeltaSea {
    static final int SQUARE = 4;
    /** The way out is found on squares of this many blocks. */
    private static final int WIDE = 8;
    /** New land stays this far from sea that another landmass owns, so that two deltas leave a strait between them. */
    private static final double FOREIGN_SEA = DeltaMouths.STRAIT / 2;
    /** A window reaches at least this far from the mouth, and this many reaches, blocks. */
    private static final int LEAST_HALF = 400;
    private static final double HALF_REACHES = 1.4;
    /** An arm keeps off the shore the more the nearer it is: the distance is evened out over this many blocks. */
    private static final double EVEN_SHORE = 6.0, EVEN_WAY_OUT = 24.0;

    /**
     * Whose a node is. A speck is a node of land that belongs to no landmass and stands in our sea: its land stays, but the water
     * around it is ours. No river comes from it, so new land may lie beside it.
     */
    private static final byte OWN = 0, OTHER_SEA = 1, OTHER_LAND = 2, SPECK = 3;

    /** First block of the window, on the grid of the chunks, and its blocks per side. */
    final int x0, z0, blocks;
    /** Squares per side. */
    final int side;
    private final HydrologyInput in;
    private final int left, top, nodes;
    private final float[] raw, ground;
    private final byte[] owner;

    /** Per square: today's ground in blocks, the distance to the nearest shore, and how much farther new land may grow. */
    float[] height, off, room;
    /** Whether anything keeps new land away. Elsewhere it has {@link #ROOM}, more blocks than any land grows. */
    private boolean narrow;
    private static final float ROOM = 1e4f;
    private float[] shoreX, shoreZ, outX, outZ;
    private int wide;

    /** Copies the nodes. Runs on the thread that solves, which alone may ask whose sea it is. */
    DeltaSea(HydrologyInput in, DeltaMouths mouths, DeltaMouths.Mouth mouth) {
        this.in = in;
        int half = halfBlocks(mouth.reach());
        x0 = Math.floorDiv((int) Math.rint(mouth.x()) - half, DeltaColumns.CELL) * DeltaColumns.CELL;
        z0 = Math.floorDiv((int) Math.rint(mouth.z()) - half, DeltaColumns.CELL) * DeltaColumns.CELL;
        blocks = 2 * half;
        side = blocks / SQUARE;
        left = (int) Math.floor((x0 - in.originX) / in.spacing) - 1;
        top = (int) Math.floor((z0 - in.originZ) / in.spacing) - 1;
        nodes = (int) Math.ceil(blocks / in.spacing) + 4;
        raw = new float[nodes * nodes];
        ground = new float[nodes * nodes];
        owner = new byte[nodes * nodes];
        for (int j = 0, at = 0; j < nodes; j++) {
            for (int i = 0; i < nodes; i++, at++) {
                int x = left + i, z = top + j;
                boolean inside = x >= 0 && z >= 0 && x < in.width && z < in.height;
                int node = Math.clamp(z, 0, in.height - 1) * in.width + Math.clamp(x, 0, in.width - 1);
                byte kind = in.nodeKind[node];
                raw[at] = in.baseElevation[node];
                ground[at] = (float) (raw[at] + mouths.change(node));
                owner[at] = kind == HydrologyInput.OCEAN ? inside && mouths.owns(node) ? OWN : OTHER_SEA
                    : kind == HydrologyInput.LAND && inside && in.owned[node] != 0 ? OWN
                    : kind == HydrologyInput.UNOWNED_LAND && inside && mouths.owns(node) ? SPECK : OTHER_LAND;
            }
        }
    }

    /** Half the side of the window for a delta with this reach, both in blocks: whole cells of {@link DeltaColumns}. */
    static int halfBlocks(double reach) {
        return Math.max(LEAST_HALF, Math.ceilDiv((int) Math.ceil(HALF_REACHES * reach), DeltaColumns.CELL) * DeltaColumns.CELL);
    }

    /** Bytes of the copied nodes of a window with this reach. */
    static long nodeBytes(double spacing, double reach) {
        double nodes = Math.ceil(2 * halfBlocks(reach) / spacing) + 4;
        return (long) (9 * nodes * nodes) + 256;
    }

    /** Bytes of the squares of a window with this reach. */
    static long squareBytes(double reach) {
        double squares = 2 * halfBlocks(reach) / SQUARE;
        // Seven columns stay and as many work beside them while they are made. The wide squares are a quarter as many.
        return (long) (14 * Float.BYTES * squares * squares) + 1024 + HeightColumns.SCRATCH_BYTES + 3 * AdaptiveLeaves.arrayBytes(4L * RealShore.BATCH);
    }

    private double between(float[] column, double x, double z) {
        double u = (x - in.originX) / in.spacing - left, v = (z - in.originZ) / in.spacing - top;
        int i = Math.clamp((int) u, 0, nodes - 2), j = Math.clamp((int) v, 0, nodes - 2);
        return between(column, j * nodes + i, u - i, v - j);
    }

    /** @param at the node before the place on both axes, {@code a} and {@code b} how far it lies behind that, in nodes */
    private double between(float[] column, int at, double a, double b) {
        return (1 - b) * ((1 - a) * column[at] + a * column[at + 1]) + b * ((1 - a) * column[at + nodes] + a * column[at + nodes + 1]);
    }

    /** The nodes beside evenly spaced places along x or z. */
    private final class Axis {
        /** The node before a place, how far the place lies behind it, and the nearest node, which says whose it is. */
        final int[] before, nearest;
        final double[] behind;

        /** @param from first place, blocks, {@code step} blocks to the next, {@code first} the first copied node along this axis */
        Axis(int from, int step, int count, double origin, int first) {
            before = new int[count];
            nearest = new int[count];
            behind = new double[count];
            for (int k = 0; k < count; k++) {
                double place = from + k * step, u = (place - origin) / in.spacing - first;
                before[k] = Math.clamp((int) u, 0, nodes - 2);
                behind[k] = u - before[k];
                nearest[k] = Math.clamp((int) Math.rint((place - origin) / in.spacing) - first, 0, nodes - 1);
            }
        }
    }

    /**
     * Gives the columns of a square of blocks, row by row.
     *
     * @param raw    gets the raw ground and {@code ground} that after the solve without rivers, blocks
     * @param mine   gets whether the delta may change the column at all, see {@link #ours}
     */
    void columns(int fromX, int fromZ, int size, double[] raw, double[] ground, boolean[] mine) {
        var across = new Axis(fromX, 1, size, in.originX, left);
        var down = new Axis(fromZ, 1, size, in.originZ, top);
        for (int j = 0, at = 0; j < size; j++) {
            for (int i = 0; i < size; i++, at++) {
                int node = down.before[j] * nodes + across.before[i];
                double a = across.behind[i], b = down.behind[j];
                raw[at] = between(this.raw, node, a, b);
                ground[at] = between(this.ground, node, a, b);
                byte owner = this.owner[down.nearest[j] * nodes + across.nearest[i]];
                mine[at] = owner == OWN || owner == SPECK && raw[at] < in.seaLevel;
            }
        }
    }

    /**
     * Whether all nodes that a square of blocks is read from are ours.
     *
     * @param raw    gets the least and the greatest raw ground of these nodes, {@code ground} that after the solve, blocks
     */
    boolean ownNodes(int fromX, int fromZ, int size, double[] raw, double[] ground) {
        int i0 = Math.max(0, node(fromX, in.originX, left) - 1), i1 = Math.min(nodes - 1, node(fromX + size - 1, in.originX, left) + 2);
        int j0 = Math.max(0, node(fromZ, in.originZ, top) - 1), j1 = Math.min(nodes - 1, node(fromZ + size - 1, in.originZ, top) + 2);
        raw[0] = ground[0] = Double.POSITIVE_INFINITY;
        raw[1] = ground[1] = Double.NEGATIVE_INFINITY;
        for (int j = j0; j <= j1; j++) {
            for (int at = j * nodes + i0, end = j * nodes + i1; at <= end; at++) {
                if (owner[at] != OWN) return false;
                raw[0] = Math.min(raw[0], this.raw[at]);
                raw[1] = Math.max(raw[1], this.raw[at]);
                ground[0] = Math.min(ground[0], this.ground[at]);
                ground[1] = Math.max(ground[1], this.ground[at]);
            }
        }
        return true;
    }

    private int node(int place, double origin, int first) { return (int) Math.floor((place - origin) / in.spacing) - first; }

    /** Raw ground between the nodes, blocks. */
    double raw(double x, double z) { return between(raw, x, z); }

    /** Ground between the nodes after the solve, without rivers, blocks. */
    double ground(double x, double z) { return between(ground, x, z); }

    private byte owner(double x, double z) {
        int i = Math.clamp((int) Math.rint((x - in.originX) / in.spacing) - left, 0, nodes - 1);
        int j = Math.clamp((int) Math.rint((z - in.originZ) / in.spacing) - top, 0, nodes - 1);
        return owner[j * nodes + i];
    }

    /** Whether the delta may change this column at all. */
    boolean ours(int x, int z) {
        byte owner = owner(x, z);
        return owner == OWN || owner == SPECK && raw(x, z) < in.seaLevel;
    }

    /**
     * Fills the squares.
     *
     * @param earlier deltas that are already there
     * @param startX  where the first arm begins
     * @param strait  from this distance on a coast that faces the mouth keeps its strait, blocks
     */
    void measure(DeltaColumns.Builder earlier, double startX, double startZ, double strait) {
        int n = side * side;
        height = new float[n];
        boolean[] dry = new boolean[n], otherSea = new boolean[n], otherLand = new boolean[n];
        var across = new Axis(x0 + SQUARE / 2, SQUARE, side, in.originX, left);
        var down = new Axis(z0 + SQUARE / 2, SQUARE, side, in.originZ, top);
        boolean anyOther = false;
        // Deltas predating the mouth survey used the solved coast alone.
        boolean preserveLand = in.read.landAboveSea != 0 && RiverPieces.MOUTHS.on();
        for (int j = 0; j < side; j++) anyOther |= look(j, across, down, dry, otherSea, otherLand, preserveLand);
        if (!earlier.isEmpty()) lookAtEarlier(earlier, dry);
        off = distances(dry, side);
        offShore(dry);
        float[] even = blur(off, side, EVEN_SHORE / SQUARE);
        shoreX = new float[n];
        shoreZ = new float[n];
        slope(even, side, SQUARE, shoreX, shoreZ);
        room = new float[n];
        Arrays.fill(room, ROOM);
        keepStrait(dry, earlier, across, down, startX, startZ, strait);
        if (anyOther) {
            // The unevenness of the front stays on this side of it.
            keep(distances(otherSea, side), FOREIGN_SEA + DeltaShape.MOST_ROUGH);
            keep(distances(otherLand, side), DeltaMouths.STRAIT);
        }
        findWayOut();
    }

    /** One row of squares. Whether any of them belongs to others. */
    private boolean look(int j, Axis across, Axis down, boolean[] dry, boolean[] otherSea, boolean[] otherLand, boolean preserveLand) {
        int before = down.before[j] * nodes, nearest = down.nearest[j] * nodes;
        double b = down.behind[j];
        boolean any = false;
        for (int i = 0, at = j * side; i < side; i++, at++) {
            int node = before + across.before[i];
            byte whose = owner[nearest + across.nearest[i]];
            height[at] = (float) between(ground, node, across.behind[i], b);
            dry[at] = height[at] >= in.seaLevel;
            if (whose == OWN) {
                // Even a whole facing coast can be dry only because the reader preserves the raw land.
                if (!dry[at] && preserveLand) dry[at] = between(raw, node, across.behind[i], b) >= in.seaLevel;
                continue;
            }
            otherSea[at] = whose == OTHER_SEA;
            otherLand[at] = whose == OTHER_LAND;
            any |= whose != SPECK;
            dry[at] |= whose != SPECK || !(between(raw, node, across.behind[i], b) < in.seaLevel);
        }
        return any;
    }

    private void lookAtEarlier(DeltaColumns.Builder earlier, boolean[] dry) {
        int cell = DeltaColumns.CELL, squares = cell / SQUARE;
        for (int k = 0, cells = blocks / cell; k < cells * cells; k++) {
            int left = k % cells * cell, top = k / cells * cell;
            short[] columns = earlier.cell(x0 + left, z0 + top);
            if (columns == null) continue;
            for (int s = 0; s < squares * squares; s++) {
                int x = s % squares * SQUARE + SQUARE / 2, z = s / squares * SQUARE + SQUARE / 2;
                short column = columns[z * cell + x];
                if (column == 0) continue;
                int at = (top + z) / SQUARE * side + (left + x) / SQUARE;
                height[at] = (float) (in.seaLevel + DeltaColumns.aboveSea(column));
                dry[at] = !ours(x0 + left + x, z0 + top + z) || height[at] >= in.seaLevel || DeltaColumns.kind(column) == DeltaColumns.ARM;
            }
        }
    }

    private void offShore(boolean[] dry) {
        for (int at = 0; at < off.length; at++) off[at] = dry[at] ? 0f : Math.max(0.5f, off[at] * SQUARE - SQUARE / 2f);
    }

    /** The current keeps a strait open: no new land near a coast that faces the river across the water. */
    private void keepStrait(boolean[] dry, DeltaColumns.Builder earlier, Axis across, Axis down, double startX, double startZ, double from) {
        boolean[] facing = new boolean[side * side], aside = new boolean[side * side];
        boolean any = false;
        for (int j = 1; j < side - 1; j++) any |= facing(j, dry, startX, startZ, from, facing, aside);
        if (!any) return;
        if (in.blockBase != null && in.blockBase.source() instanceof RiverDeltas.ParallelSeaFloor terrain) {
            new RealShore(dry, earlier, across, down, terrain.pointSampler()).follow(facing, aside);
        }
        keep(distances(facing, side), DeltaMouths.STRAIT);
    }

    /**
     * Moves a shore from the straight lines between the nodes to where the real ground crosses the sea. The squares of the line are asked
     * first, and from each that turns out different those around it, so the shore is followed into bays and round points that no node has
     * seen. What is asked does not depend on the order.
     */
    private final class RealShore {
        static final int BATCH = 256;
        final boolean[] dry;
        final DeltaColumns.Builder earlier;
        final Axis across, down;
        final RiverDeltas.ShoreColumns terrain;
        final BitSet asked = new BitSet(side * side);
        int[] waiting = new int[BATCH];
        int count;

        /** @param dry which squares are land by the nodes and by the deltas that are already there. Changed where the ground says otherwise */
        RealShore(boolean[] dry, DeltaColumns.Builder earlier, Axis across, Axis down, RiverDeltas.ShoreColumns terrain) {
            this.dry = dry;
            this.earlier = earlier;
            this.across = across;
            this.down = down;
            this.terrain = terrain;
        }

        /**
         * @param shore squares of water beside the line, none in the outermost row. Afterwards those beside the real shore
         * @param aside those beside the rest of the line. The real shore nearest to them is not taken
         */
        void follow(boolean[] shore, boolean[] aside) {
            for (int at = 0; at < shore.length; at++) {
                if (!shore[at]) continue;
                ask(at);
                for (int beside : new int[]{at - 1, at + 1, at - side, at + side}) if (dry[beside]) ask(beside);
            }
            int[] x = new int[BATCH], z = new int[BATCH];
            float[] base = new float[BATCH];
            for (int from = 0, to; from < count; from = to) {
                to = Math.min(count, from + BATCH);
                for (int k = from; k < to; k++) {
                    x[k - from] = x0 + waiting[k] % side * SQUARE + SQUARE / 2;
                    z[k - from] = z0 + waiting[k] / side * SQUARE + SQUARE / 2;
                }
                terrain.seaHeights(x, z, to - from, base);
                for (int k = from; k < to; k++) dry[waiting[k]] = land(waiting[k], base[k - from]);
                for (int k = from; k < to; k++) unlike(waiting[k], true);
            }
            float[] near = distances(shore, side), nearAside = distances(aside, side);
            for (int k = 0; k < count; k++) {
                int at = waiting[k];
                shore[at] = !dry[at] && near[at] <= nearAside[at] && unlike(at, false);
            }
        }

        /** Whether a square beside this one is land where this is water, or the reverse. */
        private boolean unlike(int at, boolean ask) {
            boolean any = false;
            int i = at % side, j = at / side;
            for (int d = 0; d < 4; d++) {
                int x = i + FluvialReader.OFFSET_X[d], z = j + FluvialReader.OFFSET_Z[d], beside = z * side + x;
                if (x < 0 || z < 0 || x >= side || z >= side || dry[beside] == dry[at]) continue;
                any = true;
                if (ask) ask(beside);
            }
            return any;
        }

        /** What belongs to others, and what an earlier delta has laid, stays as it is. */
        private void ask(int at) {
            int i = at % side, j = at / side;
            byte whose = owner[down.nearest[j] * nodes + across.nearest[i]];
            if (asked.get(at) || whose != OWN && whose != SPECK) return;
            if (!earlier.isEmpty() && earlier.at(x0 + i * SQUARE + SQUARE / 2, z0 + j * SQUARE + SQUARE / 2) != 0) return;
            asked.set(at);
            if (count == waiting.length) waiting = Arrays.copyOf(waiting, 2 * count);
            waiting[count++] = at;
        }

        /** The solve has changed the ground by as much as lies between the nodes. The reader adds the same. */
        private boolean land(int at, float base) {
            int i = at % side, j = at / side, node = down.before[j] * nodes + across.before[i];
            double change = between(ground, node, across.behind[i], down.behind[j]) - between(raw, node, across.behind[i], down.behind[j]);
            boolean speck = owner[down.nearest[j] * nodes + across.nearest[i]] == SPECK;
            // As in ColumnComposer, a correction cannot drown dry ground when the land guard is on.
            return base + change >= in.seaLevel || (speck || in.read.landAboveSea != 0) && base >= in.seaLevel;
        }
    }

    /** Sorts the squares of water beside land in one row. */
    private boolean facing(int j, boolean[] dry, double startX, double startZ, double from, boolean[] facing, boolean[] aside) {
        boolean any = false;
        for (int i = 1, at = j * side + 1; i < side - 1; i++, at++) {
            if (dry[at] || !(dry[at - 1] || dry[at + 1] || dry[at - side] || dry[at + side])) continue;
            double toX = startX - (x0 + (i + 0.5) * SQUARE), toZ = startZ - (z0 + (j + 0.5) * SQUARE);
            double far = Math.sqrt(toX * toX + toZ * toZ);
            double steep = Math.sqrt(shoreX[at] * shoreX[at] + shoreZ[at] * shoreZ[at]);
            if (far > from && shoreX[at] * toX + shoreZ[at] * toZ > 0.45 * steep * far) {
                facing[at] = true;
                any = true;
            } else {
                aside[at] = true;
            }
        }
        return any;
    }

    private void keep(float[] distance, double blocks) {
        narrow = true;
        for (int at = 0; at < room.length; at++) room[at] = Math.min(room[at], (float) (distance[at] * SQUARE - blocks));
    }

    /** Out where the sea is wide, not along the shore. */
    private void findWayOut() {
        wide = side / (WIDE / SQUARE);
        int step = WIDE / SQUARE;
        float[] far = new float[wide * wide], shore = new float[wide * wide];
        Arrays.fill(far, Float.POSITIVE_INFINITY);
        // Equal distances go by number.
        var queue = new NodeHeap(wide * wide);
        for (int j = 0, at = 0; j < wide; j++) {
            for (int i = 0; i < wide; i++, at++) {
                shore[at] = off[j * step * side + i * step];
                if (shore[at] > 0 && (i == 0 || j == 0 || i == wide - 1 || j == wide - 1)) {
                    far[at] = 4000f / (shore[at] + 20f);
                    queue.push(far[at], at);
                }
            }
        }
        float farthest = 0f;
        while (!queue.isEmpty()) {
            float d = queue.firstKey();
            int at = queue.pop();
            if (d > far[at]) continue;
            farthest = d;
            goOn(at, d, shore, far, queue);
        }
        for (int at = 0; at < far.length; at++) if (far[at] == Float.POSITIVE_INFINITY) far[at] = farthest;
        outX = new float[far.length];
        outZ = new float[far.length];
        slope(blur(far, wide, EVEN_WAY_OUT / WIDE), wide, WIDE, outX, outZ);
        for (int at = 0; at < far.length; at++) {
            double size = Math.sqrt(outX[at] * outX[at] + outZ[at] * outZ[at]) + 1e-6;
            outX[at] /= (float) -size;
            outZ[at] /= (float) -size;
        }
    }

    /** From one wide square to those around it. */
    private void goOn(int at, float d, float[] shore, float[] far, NodeHeap queue) {
        int i = at % wide, j = at / wide;
        for (int z = Math.max(0, j - 1); z <= Math.min(wide - 1, j + 1); z++) {
            for (int x = Math.max(0, i - 1); x <= Math.min(wide - 1, i + 1); x++) {
                int to = z * wide + x;
                if (to == at || !(shore[to] > 0)) continue;
                float next = d + (x != i && z != j ? 1.414f : 1f) * WIDE * (1f + 40f / (shore[to] + 8f));
                if (next < far[to]) {
                    far[to] = next;
                    queue.push(next, to);
                }
            }
        }
    }

    boolean contains(double x, double z) { return x >= x0 && z >= z0 && x < x0 + blocks && z < z0 + blocks; }

    private double at(float[] column, int n, int size, double x, double z) {
        double u = (x - x0) / size - 0.5, v = (z - z0) / size - 0.5;
        int i = Math.clamp((int) Math.floor(u), 0, n - 2), j = Math.clamp((int) Math.floor(v), 0, n - 2), at = j * n + i;
        double a = Math.clamp(u - i, 0.0, 1.0), b = Math.clamp(v - j, 0.0, 1.0);
        return (1 - b) * ((1 - a) * column[at] + a * column[at + 1]) + b * ((1 - a) * column[at + n] + a * column[at + n + 1]);
    }

    /** Distance to the nearest shore, blocks, 0 on land. */
    double off(double x, double z) { return at(off, side, SQUARE, x, z); }

    /** Blocks by which new land may still grow at this place; not above 0 in a strait or beside the sea of others. */
    double room(double x, double z) { return narrow ? at(room, side, SQUARE, x, z) : ROOM; }

    /** Away from the shore, about one block per block. */
    double shoreX(double x, double z) { return at(shoreX, side, SQUARE, x, z); }

    double shoreZ(double x, double z) { return at(shoreZ, side, SQUARE, x, z); }

    /** Towards the open sea, length 1. */
    double outX(double x, double z) { return at(outX, wide, WIDE, x, z); }

    double outZ(double x, double z) { return at(outZ, wide, WIDE, x, z); }

    /** The slope along x and z per block of a square grid. */
    private static void slope(float[] column, int side, int size, float[] alongX, float[] alongZ) {
        for (int j = 0; j < side; j++) {
            int row = j * side, last = row + side - 1;
            difference(column, row + 1, 1, 1, side - 2, 2 * size, alongX);
            alongX[row] = (column[row + 1] - column[row]) / size;
            alongX[last] = (column[last] - column[last - 1]) / size;
            int before = j == 0 ? 0 : side, after = j == side - 1 ? 0 : side;
            difference(column, row, before, after, side, (before + after) / side * size, alongZ);
        }
    }

    private static void difference(float[] column, int from, int before, int after, int count, int blocks, float[] slope) {
        for (int at = from; at < from + count; at++) slope[at] = (column[at + after] - column[at - before]) / blocks;
    }

    /** Evens a square grid out with a normal curve of this width in squares. */
    private static float[] blur(float[] column, int side, double sigma) {
        int reach = (int) Math.ceil(3 * sigma);
        float[] weight = new float[reach + 1];
        double sum = 0.0;
        for (int k = 0; k <= reach; k++) sum += (k == 0 ? 1 : 2) * StrictMath.exp(-0.5 * k * k / (sigma * sigma));
        for (int k = 0; k <= reach; k++) weight[k] = (float) (StrictMath.exp(-0.5 * k * k / (sigma * sigma)) / sum);
        float[] rows = new float[column.length], result = new float[column.length];
        // Every square adds up its neighbours from the nearest to the farthest, both sides at once: the sums do not depend on the loops.
        for (int j = 0; j < side; j++) {
            int row = j * side;
            weigh(column, row, side, weight[0], rows);
            for (int k = 1; k <= reach; k++) {
                int inner = Math.min(k, side - k);
                for (int i = 0; i < inner; i++) edge(column, row, side, i, k, weight[k], rows);
                add(column, row + inner - k, row + inner + k, row + inner, side - k - inner, weight[k], rows);
                for (int i = Math.max(inner, side - k); i < side; i++) edge(column, row, side, i, k, weight[k], rows);
            }
        }
        for (int j = 0; j < side; j++) {
            weigh(rows, j * side, side, weight[0], result);
            for (int k = 1; k <= reach; k++) {
                add(rows, Math.max(0, j - k) * side, Math.min(side - 1, j + k) * side, j * side, side, weight[k], result);
            }
        }
        return result;
    }

    private static void weigh(float[] column, int from, int count, float weight, float[] sum) {
        for (int at = from; at < from + count; at++) sum[at] = weight * column[at];
    }

    /** Adds two stretches of a column to a stretch of the sums. */
    private static void add(float[] column, int one, int other, int to, int count, float weight, float[] sum) {
        for (int i = 0; i < count; i++) sum[to + i] += weight * (column[one + i] + column[other + i]);
    }

    /** The same for one square of a row that ends less than k squares from it. */
    private static void edge(float[] column, int row, int side, int i, int k, float weight, float[] sum) {
        sum[row + i] += weight * (column[row + Math.max(0, i - k)] + column[row + Math.min(side - 1, i + k)]);
    }

    /** Distance from every square to the nearest marked one, in squares and exact; beyond the window without one. */
    static float[] distances(boolean[] marked, int side) {
        int[] down = new int[side * side];
        for (int at = 0; at < side; at++) down[at] = marked[at] ? 0 : 2 * side;
        for (int j = 1; j < side; j++) nearestAbove(marked, down, j * side, side);
        for (int j = side - 2; j >= 0; j--) nearestBelow(down, j * side, side);
        float[] result = new float[side * side];
        int[] centre = new int[side], from = new int[side];
        for (int j = 0; j < side; j++) alongRow(down, j * side, side, centre, from, result);
        return result;
    }

    private static void nearestAbove(boolean[] marked, int[] down, int row, int side) {
        for (int at = row; at < row + side; at++) down[at] = marked[at] ? 0 : Math.min(2 * side, down[at - side] + 1);
    }

    private static void nearestBelow(int[] down, int row, int side) {
        for (int at = row; at < row + side; at++) down[at] = Math.min(down[at], down[at + side] + 1);
    }

    /** The lowest of the parabolas over the squares of the row (Meijster). */
    private static void alongRow(int[] down, int row, int side, int[] centre, int[] from, float[] result) {
        int q = 0;
        centre[0] = 0;
        from[0] = 0;
        for (int u = 1; u < side; u++) {
            while (q >= 0 && square(from[q] - centre[q], down[row + centre[q]]) > square(from[q] - u, down[row + u])) q--;
            if (q < 0) {
                q = 0;
                centre[0] = u;
            } else {
                int c = centre[q], g = down[row + c], h = down[row + u];
                int start = 1 + Math.floorDiv(u * u - c * c + h * h - g * g, 2 * (u - c));
                if (start < side) {
                    q++;
                    centre[q] = u;
                    from[q] = start;
                }
            }
        }
        for (int u = side - 1; u >= 0; u--) {
            result[row + u] = (float) Math.sqrt(square(u - centre[q], down[row + centre[q]]));
            if (u == from[q]) q--;
        }
    }

    private static int square(int along, int down) { return along * along + down * down; }
}
