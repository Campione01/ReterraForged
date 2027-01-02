package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;

/**
 * Which river mouths build a delta, and how far it reaches. What counts is the sediment that a river has brought since the sea stands
 * where it stands. Half of it lies on the floor of the sea as shoals already ({@link ErosionParameters#seaDepositShare}). The other half
 * builds the delta on top of them, so both together are never more than the river brings. The reach is how far that half fills the sea in
 * front of the mouth. Where it is short, it is just the bar in front of the river.
 */
final class DeltaMouths {
    /** The sea has stood at its present level for this share of the landscape's age. */
    private static final double SEA_STAND_SHARE = 1.0 / 30.0;
    /** Mean height of the plain above the sea, blocks. */
    private static final double PLAIN_ABOVE_SEA = 0.8;
    /** Share of the ground within the reach that becomes land. The rest are bays between the arms. */
    private static final double LAND_SHARE = 0.6;
    /** A mouth without room for this many river widths gets only its bar. */
    static final double LEAST_REACH_WIDTHS = 10.0;
    /** Share of the ground within the reach that has to be sea: a narrow inlet stays an inlet. */
    private static final double LEAST_OPEN_SHARE = 0.25;
    /** Share of the directions ahead in which the sea is open as far as the arms may come. */
    private static final double LEAST_ROOM = 0.5;
    private static final int DIRECTIONS = 23;
    /** The directions lie within this angle of the river's own, degrees. */
    private static final double FAN_HALF_DEGREES = 55.0;
    /** Farthest a delta reaches, blocks. */
    static final double FARTHEST = 480.0;
    /** Sea left open before a coast that faces the mouth, blocks. */
    static final double STRAIT = 48.0;
    /** The open sea begins no farther than this from the end of the river, blocks. */
    private static final double MOUTH_TO_SEA = 96.0;

    /** Steps to the nodes around, dx and dz: straight, diagonal, and the knight's moves between them. */
    private static final int[][] STEPS = {
        {1, 0, -1, 0, 0, 1, 0, -1}, {1, 1, 1, -1, -1, 1, -1, -1}, {1, 2, 1, -2, -1, 2, -1, -2, 2, 1, 2, -1, -2, 1, -2, -1}
    };
    private static final double[] STEP_NODES = {1.0, Math.sqrt(2.0), Math.sqrt(5.0)};

    /**
     * A mouth that builds a delta.
     *
     * @param stream number in the vectors
     * @param x      end of the stream, blocks
     * @param width  as drawn, blocks
     * @param volume blocks to be laid down
     * @param reach  blocks from the end of the stream
     */
    record Mouth(int stream, double x, double z, double width, double depth, double volume, double reach) {}

    enum Verdict { DELTA, NO_OPEN_SEA, ONLY_A_BAR, NARROW_INLET, NO_ROOM }

    private final HydrologyInput in;
    private final StoredForm form;
    private final BitSet open;
    /** Nodes of the sea that were asked for their landmass, and those that are ours. */
    private final BitSet asked = new BitSet(), ours = new BitSet();
    /** How many mouths got which {@link Verdict}. */
    final int[] verdicts = new int[Verdict.values().length];
    /** Per stream the blocks that it has to lay down before its mouth. */
    private double[] sand;

    DeltaMouths(HydrologyInput in, StoredForm form) {
        this.in = in;
        this.form = form;
        this.open = openSea(in.nodeKind, in.width, in.height);
    }

    /** The mouths with a delta, the greatest river first. Belongs to the thread that solves. */
    List<Mouth> find(RiverDeltas.Rivers rivers) {
        double deltaShare = 1.0 - in.erosion.seaDepositShare;
        var vectors = form.vectors;
        var order = new ArrayList<Integer>();
        for (int k = 0; k < rivers.outlet().length; k++) {
            if (rivers.outlet()[k] >= 0 && vectors.end[k] == ChannelVectors.END_OCEAN) order.add(k);
        }
        order.sort(Comparator.<Integer>comparingDouble(k -> -rivers.discharge()[k]).thenComparingInt(vectors::sourceStream));
        var claimed = new HashSet<Integer>();
        var found = new ArrayList<Mouth>();
        sand = new double[rivers.outlet().length];
        for (int k : order) {
            in.control.check();
            double volume = claimed.add(rivers.outlet()[k]) ? Math.max(0.0, deltaShare * rivers.sediment()[k] * SEA_STAND_SHARE) : 0.0;
            sand[k] = volume;
            int end = vectors.start[k + 1] - 1;
            var mouth = new Mouth(k, vectors.x[end], vectors.z[end], rivers.width()[k], rivers.depth()[k], volume, 0.0);
            // One width for the decision in every mode: how wide a mode draws the river does not matter here.
            var verdict = judge(mouth, ChannelNetwork.Parameters.hydraulicWidth(rivers.discharge()[k]), found);
            verdicts[verdict.ordinal()]++;
        }
        return found;
    }

    /** Blocks that a stream has to lay down before its mouth, as a delta or under water. Known once {@link #find} has run, 0 before. */
    double sand(int stream) { return sand == null ? 0.0 : sand[stream]; }

    private Verdict judge(Mouth mouth, double width, List<Mouth> found) {
        var sea = new Spread(mouth.x, mouth.z);
        if (!sea.starts) return Verdict.NO_OPEN_SEA;
        double cell = in.spacing * in.spacing, filled = 0.0, reach = 0.0;
        for (int node = sea.next(); node >= 0; node = sea.next()) {
            filled += LAND_SHARE * (Math.max(0.0, in.seaLevel - in.baseElevation[node] - change(node)) + PLAIN_ABOVE_SEA) * cell;
            reach = sea.at;
            if (filled >= mouth.volume) break;
        }
        reach = Math.min(reach, FARTHEST);
        if (reach < LEAST_REACH_WIDTHS * width) return Verdict.ONLY_A_BAR;
        while (sea.next() >= 0) {}
        if (sea.share(reach) < LEAST_OPEN_SHARE) return Verdict.NARROW_INLET;
        if (room(mouth, width, reach) < LEAST_ROOM) return Verdict.NO_ROOM;
        found.add(new Mouth(mouth.stream, mouth.x, mouth.z, mouth.width, mouth.depth, mouth.volume, reach));
        return Verdict.DELTA;
    }

    /** Share of the directions ahead in which the sea is free as far as the arms and the strait before a far coast need it. */
    private double room(Mouth mouth, double width, double reach) {
        double axis = heading(form.vectors, mouth.stream, 6.0 * width);
        double need = 0.8 * reach + STRAIT;
        int free = 0;
        for (int d = 0; d < DIRECTIONS; d++) {
            double turn = StrictMath.toRadians(FAN_HALF_DEGREES * (2.0 * d / (DIRECTIONS - 1) - 1.0));
            double dx = StrictMath.cos(axis + turn), dz = StrictMath.sin(axis + turn);
            boolean clear = true;
            for (double s = 2.5 * width + in.spacing; clear && s < need; s += 0.5 * in.spacing) {
                int i = (int) Math.rint((mouth.x + s * dx - in.originX) / in.spacing);
                int j = (int) Math.rint((mouth.z + s * dz - in.originZ) / in.spacing);
                clear = i < 0 || j < 0 || i >= in.width || j >= in.height || mine(j * in.width + i);
            }
            if (clear) free++;
        }
        return (double) free / DIRECTIONS;
    }

    /** Direction of a stream over its last blocks, radians. */
    static double heading(ChannelVectors vectors, int stream, double blocks) {
        int end = vectors.start[stream + 1] - 1, q = end;
        for (double way = 0.0; q > vectors.start[stream] && way < blocks; q--) {
            double dx = vectors.x[q] - vectors.x[q - 1], dz = vectors.z[q] - vectors.z[q - 1];
            way += Math.sqrt(dx * dx + dz * dz);
        }
        return StrictMath.atan2(vectors.z[end] - vectors.z[q], vectors.x[end] - vectors.x[q]);
    }

    /** Whether a node is open sea of this landmass. */
    private boolean mine(int node) { return open.get(node) && owns(node); }

    /** The shore plan borrows this mask read-only until the last strip is laid. */
    BitSet ocean() { return open; }

    /** Whether the sea at a node belongs to this landmass. */
    boolean owns(int node) {
        if (!asked.get(node)) {
            asked.set(node);
            if (in.owned[node] != 0 || in.seaOwner != null && in.seaOwner.owns((int) Math.rint(in.originX + node % in.width * in.spacing),
                    (int) Math.rint(in.originZ + node / in.width * in.spacing))) ours.set(node);
        }
        return ours.get(node);
    }

    /** What the solve has laid on a node of the sea, or changed on land, blocks. */
    double change(int node) {
        int i = node % in.width, j = node / in.width;
        var tile = form.tiles[j / StoredForm.TILE * form.header.tilesX + i / StoredForm.TILE];
        return tile == null ? 0.0 : tile.dz[inTile(i, j)] * StoredForm.DZ_QUANTUM;
    }

    private static int inTile(int i, int j) {
        return (j % StoredForm.TILE + StoredForm.APRON_LO) * StoredForm.EDGE + i % StoredForm.TILE + StoredForm.APRON_LO;
    }

    /** Sea nodes of the water that reaches the edge of the lattice through the sides of its cells. */
    static BitSet openSea(byte[] kind, int width, int height) {
        var open = new BitSet(kind.length);
        for (int i = 0; i < width; i++) {
            flood(kind, width, i, open);
            flood(kind, width, (height - 1) * width + i, open);
        }
        for (int j = 0; j < height; j++) {
            flood(kind, width, j * width, open);
            flood(kind, width, j * width + width - 1, open);
        }
        return open;
    }

    private static void flood(byte[] kind, int width, int start, BitSet open) {
        if (kind[start] != HydrologyInput.OCEAN || open.get(start)) return;
        int[] stack = new int[1024];
        stack[0] = start;
        for (int size = 1; size > 0;) {
            int at = stack[--size];
            if (open.get(at)) continue;
            int row = at / width * width, from = at, to = at;
            while (from > row && kind[from - 1] == HydrologyInput.OCEAN) from--;
            while (to < row + width - 1 && kind[to + 1] == HydrologyInput.OCEAN) to++;
            open.set(from, to + 1);
            for (int beside = row - width; beside <= row + width; beside += 2 * width) {
                if (beside < 0 || beside >= kind.length) continue;
                boolean before = false;
                for (int n = beside + from - row, last = beside + to - row; n <= last; n++) {
                    boolean sea = kind[n] == HydrologyInput.OCEAN && !open.get(n);
                    if (sea && !before) {
                        if (size == stack.length) stack = Arrays.copyOf(stack, 2 * size);
                        stack[size++] = n;
                    }
                    before = sea;
                }
            }
        }
    }

    /** Walks the open sea of this landmass outwards from a mouth, the nearest node first. */
    private final class Spread {
        final int left, top, side, mouthI, mouthJ;
        final double[] far;
        final BitSet done;
        /** One waiting line per length of step: each stays in order by itself. */
        final double[][] distance = new double[STEPS.length + 1][16];
        final int[][] node = new int[STEPS.length + 1][16];
        final int[] first = new int[STEPS.length + 1], last = new int[STEPS.length + 1];
        final boolean starts;
        /** Distance of the node that came last, blocks. */
        double at;

        Spread(double x, double z) {
            mouthI = (int) Math.rint((x - in.originX) / in.spacing);
            mouthJ = (int) Math.rint((z - in.originZ) / in.spacing);
            int reach = (int) (FARTHEST / in.spacing) + 3;
            side = 2 * reach + 1;
            left = mouthI - reach;
            top = mouthJ - reach;
            int nearest = -1, around = (int) (MOUTH_TO_SEA / in.spacing);
            double best = Double.POSITIVE_INFINITY;
            for (int j = mouthJ - around; j <= mouthJ + around; j++) {
                for (int i = mouthI - around; i <= mouthI + around; i++) {
                    double dx = i - mouthI, dz = j - mouthJ, d = Math.sqrt(dx * dx + dz * dz) * in.spacing;
                    if (d < best && d <= MOUTH_TO_SEA && sea(i, j)) {
                        best = d;
                        nearest = (j - top) * side + i - left;
                    }
                }
            }
            starts = nearest >= 0;
            far = starts ? new double[side * side] : null;
            done = starts ? new BitSet(side * side) : null;
            if (!starts) return;
            Arrays.fill(far, Double.POSITIVE_INFINITY);
            far[nearest] = best;
            push(STEPS.length, best, nearest);
        }

        private boolean sea(int i, int j) {
            return i >= 0 && j >= 0 && i < in.width && j < in.height && mine(j * in.width + i);
        }

        private void push(int line, double d, int cell) {
            if (last[line] == node[line].length) {
                int used = last[line] - first[line];
                int[] nodes = used * 2 > node[line].length ? new int[node[line].length * 2] : node[line];
                double[] distances = nodes == node[line] ? distance[line] : new double[nodes.length];
                System.arraycopy(node[line], first[line], nodes, 0, used);
                System.arraycopy(distance[line], first[line], distances, 0, used);
                node[line] = nodes;
                distance[line] = distances;
                first[line] = 0;
                last[line] = used;
            }
            node[line][last[line]] = cell;
            distance[line][last[line]++] = d;
        }

        /** The next node of the lattice, or -1 when the sea within reach is through. */
        int next() {
            while (true) {
                int line = -1;
                for (int k = 0; k < first.length; k++) {
                    if (first[k] < last[k] && (line < 0 || distance[k][first[k]] < distance[line][first[line]])) line = k;
                }
                if (line < 0) return -1;
                double d = distance[line][first[line]];
                int cell = node[line][first[line]++];
                if (done.get(cell)) continue;
                done.set(cell);
                at = d;
                int i = cell % side + left, j = cell / side + top;
                for (int k = 0; k < STEPS.length; k++) {
                    double to = d + STEP_NODES[k] * in.spacing;
                    if (to > FARTHEST) continue;
                    for (int s = 0; s < STEPS[k].length; s += 2) {
                        int dx = STEPS[k][s], dz = STEPS[k][s + 1], x = i + dx, z = j + dz;
                        if (x < left || z < top || x >= left + side || z >= top + side) continue;
                        int next = (z - top) * side + x - left;
                        if (!(to < far[next]) || !sea(x, z)) continue;
                        if (k == 2 && !sea(i + Integer.signum(dx), j + Integer.signum(dz))) continue;
                        far[next] = to;
                        push(k, to, next);
                    }
                }
                return j * in.width + i;
            }
        }

        /** Share of the ground around the mouth that is sea reached from it. */
        double share(double radius) {
            double nodes = Math.max(radius / in.spacing, 3.0);
            int all = 0, sea = 0;
            for (int j = 0; j < side; j++) {
                for (int i = 0; i < side; i++) {
                    double dx = i + left - mouthI, dz = j + top - mouthJ;
                    if (dx * dx + dz * dz > nodes * nodes) continue;
                    all++;
                    if (done.get(j * side + i)) sea++;
                }
            }
            return (double) sea / all;
        }
    }
}
