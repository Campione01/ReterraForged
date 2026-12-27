package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import java.util.BitSet;

/** The incision and the course drawing borrow the same sparse floor until the last network has taken it. */
final class GorgeTrace implements java.util.function.IntToDoubleFunction {
    private final int[] node, slot, receiver, sills, plateau;
    private final float[] target;
    private final float[] floorShare;
    private final double[] x, z;
    private final long bytes;
    static final String PART = "river-gorges";

    GorgeTrace(ErosionState state, GorgeCourses.Result result, java.util.List<GorgeCourses.Course> courses) {
        var grid = state.lattice;
        node = result.node();
        target = result.height();
        receiver = result.receiver();
        int n = node.length;
        slot = new int[Integer.highestOneBit(n) << 2];
        for (int i = 0; i < n; i++) slot[slot(node[i])] = i + 1;
        x = new double[n];
        z = new double[n];
        Arrays.fill(x, Double.NaN);
        floorShare = new float[n];
        for (var move : result.moves()) {
            var course = courses.stream().filter(c -> c.id() == move.river()).findFirst().orElseThrow();
            project(grid, move, course.width());
        }
        sills = Arrays.stream(result.joins()).mapToInt(GorgeCourses.Join::from)
            .filter(i -> (state.flags[i] & NodeFlags.LAKE_OUTLET) != 0).sorted().toArray();
        // A pinch can keep part of the original channel between two moved bends in the same rock slot.
        plateau = courses.stream().filter(c -> c.oldNodes() != null && Arrays.stream(result.moves()).anyMatch(m -> m.river() == c.id()))
            .flatMapToInt(c -> Arrays.stream(c.oldNodes())).sorted().toArray();
        bytes = 256L + SolverColumns.bytes(slot) + SolverColumns.bytes(sills) + SolverColumns.bytes(plateau) + 32L * n;
    }

    private int slot(int key) {
        int h = key * 0x9e3779b9, mask = slot.length - 1;
        int at = (h ^ h >>> 16) & mask;
        while (slot[at] != 0 && node[slot[at] - 1] != key) at = at + 1 & mask;
        return at;
    }

    int index(int key) { return slot[slot(key)] - 1; }
    float height(int k) { return target[k]; }
    boolean sill(int key) { return Arrays.binarySearch(sills, key) >= 0; }
    long bytes() { return bytes; }

    // Locate each D8 centre on its own chord, in the same traversal as the rasterizer.
    private void project(Lattice grid, GorgeCourses.Move line, double[] width) {
        double[] a = line.x(), b = line.z();
        double[] arc = ChannelNetwork.arc(new double[][]{a, b});
        int previous = -1;
        double best = Double.POSITIVE_INFINITY;
        for (int i = 1; i < a.length; i++) {
            double dx = a[i] - a[i - 1], dz = b[i] - b[i - 1];
            int steps = GorgeCourses.steps(dx, dz, grid.spacing);
            for (int j = i == 1 ? 0 : 1; j <= steps; j++) {
                double t = (double) j / steps;
                double px = a[i - 1] + t * dx, pz = b[i - 1] + t * dz;
                int key = (int) Math.round(pz / grid.spacing) * grid.width + (int) Math.round(px / grid.spacing);
                if (previous != key) {
                    previous = key;
                    best = Double.POSITIVE_INFINITY;
                }
                double u = px - key % grid.width * grid.spacing, v = pz - key / grid.width * grid.spacing;
                double squared = u * u + v * v;
                if (squared >= best) continue;
                best = squared;
                int at = index(key);
                x[at] = px;
                z[at] = pz;
                double atBlock = arc[i - 1] + t * (arc[i] - arc[i - 1]);
                floorShare[at] = (float) GorgeCourses.endShare(atBlock, arc[arc.length - 1] - atBlock,
                    width[line.first()], width[line.last()]);
            }
        }
        int last = index(line.centres()[line.centres().length - 1]);
        x[last] = a[a.length - 1];
        z[last] = b[b.length - 1];
        floorShare[last] = floorShare[index(line.centres()[0])] = 0;
    }

    @Override public double applyAsDouble(int node) {
        int k = index(node);
        return k < 0 ? 0 : floorShare[k];
    }

    boolean onAxis(int key) {
        int k = index(key);
        return k >= 0 && !Double.isNaN(x[k]);
    }

    void mark(int[] nodes, byte[] gorge) {
        for (int i = 0; i < nodes.length; i++) {
            if (onAxis(nodes[i]) || Arrays.binarySearch(plateau, nodes[i]) >= 0) gorge[i] = 1;
        }
    }

    // A row interpolates to either neighbour. Keep the last taper of an island outside the rock slot.
    static boolean allowsIsland(RiverTypes types, int piece, int row) {
        byte[] kind = types.type();
        int[] start = types.firstRow();
        return (kind[piece] & RiverTypes.GORGE) == 0
            && (piece == 0 || row != start[piece] || (kind[piece - 1] & RiverTypes.GORGE) == 0)
            && (piece + 1 == kind.length || row + 1 != start[piece + 1] || (kind[piece + 1] & RiverTypes.GORGE) == 0);
    }

    private boolean onAxis(ChannelNetwork.Stream s, int q) {
        double t = s.param[q];
        return t >= 0 && t < s.nodes.length && onAxis(s.nodes[(int) t]);
    }

    /** Join the two undisturbed bank widths over the same three widths as the relief. */
    void blendWidths(ChannelNetwork.Stream s, double[] width, double[] arc) {
        for (int i = 0; i <= s.mouthVertex;) {
            if (!onAxis(s, i)) { i++; continue; }
            int a = i;
            while (i <= s.mouthVertex && onAxis(s, i)) i++;
            int b = i - 1;
            if (a == b) continue;
            double head = width[Math.max(0, a - 1)], tail = width[Math.min(s.mouthVertex, b + 1)];
            double span = arc[b] - arc[a];
            if (span == 0) continue;
            for (int q = a; q <= b; q++) {
                double up = arc[q] - arc[a], down = arc[b] - arc[q];
                double outside = head + (tail - head) * Planform.smooth(up / span);
                double share = GorgeCourses.endShare(up, down, s.baseWidth[a], s.baseWidth[b]);
                width[q] = outside + share * (width[q] - outside);
            }
        }
    }

    void finish(ChannelNetwork.Stream s, double[] width, double[] arc, ErosionState state, double ox, double oz) {
        blendWidths(s, width, arc);
        var grid = state.lattice;
        GorgeBends.Floor floor = (q, px, pz) -> {
            if (!onAxis(s, q)) return true;
            int col = (int) Math.round((px - ox) / grid.spacing);
            int row = (int) Math.round((pz - oz) / grid.spacing);
            return col >= 0 && col < grid.width && row >= 0 && row < grid.height
                && (state.flags[row * grid.width + col] & NodeFlags.FLOODPLAIN) != 0;
        };
        for (int i = 0; i <= s.mouthVertex;) {
            if (!onAxis(s, i)) { i++; continue; }
            int a = i;
            while (i <= s.mouthVertex && onAxis(s, i)) i++;
            int b = i - 1;
            if (a == b) continue;
            // Projection onto D8 centres changes the chord lengths. Include the neighbouring valley
            // at either end so a refused lobe cannot leave an elbow at the last moved station.
            int from = ChannelNetwork.atOrBefore(arc, arc[a] - GorgeCourses.END_WIDTHS * width[a]);
            int to = Math.min(s.mouthVertex, ChannelNetwork.atOrAfter(arc, arc[b] + GorgeCourses.END_WIDTHS * width[b]));
            GorgeBends.round(s.x, s.z, width, from, to, floor);
        }
    }

    void place(int key, double[][] line, int q, double ox, double oz) {
        int i = index(key);
        if (i >= 0 && !Double.isNaN(x[i])) {
            line[0][q] = ox + x[i];
            line[1][q] = oz + z[i];
        }
    }

    void hold(ChannelNetwork.Stream s, BitSet held) {
        for (int q = 0; q <= s.mouthVertex;) {
            if (!onAxis(s, q)) { q++; continue; }
            int a = q;
            while (q <= s.mouthVertex && onAxis(s, q)) q++;
            int b = q - 1;
            // Only a built centre constrains the course. A refused shoulder still has its ordinary banks.
            held.set(a, b + 1);
        }
    }

    // Lake and fan passes can assign new shore links. Only dry links still descending along the channel survive.
    void keep(ErosionState state, FlowRouting flow) {
        for (int i = 0; i < node.length; i++) {
            int from = node[i], to = receiver[i];
            if (NodeFlags.fixed(state.flags[from]) || NodeFlags.fixed(state.flags[to]) || state.z[from] <= state.z[to]) continue;
            direct(state.lattice, flow, from, to);
        }
    }

    static void direct(Lattice grid, FlowRouting flow, int from, int to) {
        for (int d = 0; d < 8; d++) if (grid.offset[d] == to - from) {
            flow.receiver[from] = to;
            flow.direction[from] = (byte) d;
            return;
        }
        throw new IllegalArgumentException("Gorge receiver is not adjacent to " + from);
    }
}
