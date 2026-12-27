package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import java.util.concurrent.atomic.AtomicIntegerArray;

/**
 * Cuts the great basins of a flow stack at their tributaries, so that the walks and the passes over the stack can use every
 * worker. A subtree is one range of the stack. The cut nodes are chosen by the size of the subtrees in an earlier stack:
 * they decide who does the work, never the stack or what a pass finds.
 */
final class BasinCuts {
    /** Works on the stack positions from {@code from} to {@code to}, all of one chunk. */
    @FunctionalInterface interface Range { void run(int chunk, int from, int to); }

    // The largest part is a 64th of the stack, the smallest a 16th of that, so little is left beside the main stems.
    private static final int PARTS = 64, SMALLER = 16;
    private static final int LEAST_NODES = 32;
    // The subtrees are disjoint. Both sizes are rounded down, which leaves room for a few more than the product.
    static final int LIMIT = PARTS * SMALLER + PARTS * SMALLER / LEAST_NODES + 1;
    private static final int CUT_BITS = 11, POSITION_BITS = 31;
    /** Added to the direction of a donor whose node is cut. Neither one of the eight directions nor the -1 of an outlet has it. */
    static final int HIDDEN = 8;

    /** The chosen nodes in rising order. While the walks run, the donors of the first {@code cuts} are hidden. */
    private int[] nodes;
    private int chosen, cuts;
    // Per cut: the walk that met it, its place in the order of that walk, the length of its own walk, the size of its whole
    // subtree without the node itself, and where that begins on the stack.
    private int[] parent, position, length, size, start;
    // The cuts by the walk that met them and by their place in it: walk, place, cut.
    private long[] links = {};
    private int linked;
    // The cuts that a chunk itself met, in stack order. A cut inside another one belongs to that part.
    private int[] part;
    private int parts;

    /** Coordinator only. Picks the cuts for the stacks to come by the active nodes of every subtree of this one. */
    void choose(ErosionState state, FlowRouting flow, int[] subtree) {
        int most = flow.stackSize / PARTS, least = most / SMALLER;
        chosen = 0;
        if (least < LEAST_NODES) return;
        int[] receiver = flow.receiver, open = new int[PARTS];
        var lattice = state.lattice;
        for (int c = 0; c < flow.chunkCount; c++) {
            int end = flow.chunkStart[c + 1];
            if (end - flow.chunkStart[c] <= most) continue;
            for (int at = flow.chunkStart[c]; at < end; ) {
                int root = flow.stack[at];
                at += subtree[root] + (state.active(root) ? 0 : 1);
                if (subtree[root] <= most) continue;
                if (nodes == null) allocate();
                open[0] = root;
                for (int left = 1; left > 0; ) {
                    int node = open[--left];
                    if (left + 8 > open.length) open = Arrays.copyOf(open, 2 * open.length);
                    boolean border = lattice.onBorder(node);
                    for (int k = 0; k < 8; k++) {
                        if (border && !FlowRouting.inside(lattice, node, k)) continue;
                        int donor = node + lattice.offset[k];
                        if (receiver[donor] != node || subtree[donor] < least) continue;
                        if (subtree[donor] > most) open[left++] = donor;
                        else if (chosen < LIMIT) nodes[chosen++] = donor;
                    }
                }
            }
        }
        if (chosen > 1) Arrays.sort(nodes, 0, chosen);
    }

    private void allocate() {
        nodes = new int[LIMIT];
        parent = new int[LIMIT];
        position = new int[LIMIT];
        length = new int[LIMIT];
        size = new int[LIMIT];
        start = new int[LIMIT];
        part = new int[LIMIT];
        links = new long[LIMIT];
    }

    /**
     * Marks the direction of every donor of a cut node as {@link #HIDDEN}, so that the walk that meets the node goes no further.
     * Returns the number of cuts, at most {@code room}. {@link #attach} has to follow, however the walks end.
     */
    int detach(byte[] direction, Lattice lattice, int room) {
        cuts = parts = linked = 0;
        for (int k = 0; k < chosen && cuts < room; k++) {
            int node = nodes[k];
            // An outlet starts a walk anyway.
            if (direction[node] < 0 || !swap(direction, lattice, node, 0, HIDDEN)) continue;
            parent[cuts] = -1;
            nodes[cuts++] = node;
        }
        chosen = cuts;
        return cuts;
    }

    void attach(byte[] direction, Lattice lattice) {
        for (int k = 0; k < cuts; k++) swap(direction, lattice, nodes[k], HIDDEN, 0);
    }

    // Exchanges the mark of the donors that have the first one. Returns whether there are any.
    private static boolean swap(byte[] direction, Lattice lattice, int node, int from, int to) {
        boolean donors = false;
        for (int k = 0; k < 8; k++) {
            int donor = node + lattice.offset[k], back = k + 4 & 7;
            if (direction[donor] != (back | from)) continue;
            direction[donor] = (byte) (back | to);
            donors = true;
        }
        return donors;
    }

    int node(int cut) { return nodes[cut]; }

    /** A walk has a node with hidden donors at this place of its order. Any worker, once per cut. */
    void meet(int walk, int node, int place) {
        int cut = Arrays.binarySearch(nodes, 0, cuts, node);
        parent[cut] = walk;
        position[cut] = place;
    }

    void walked(int cut, int nodes) { length[cut] = nodes; }

    /**
     * Finds the place of every walk on the stack from their lengths. The walks of the chunks have the first numbers, the cuts
     * follow. Returns the size of the stack.
     */
    int place(int chunks, int[] lengths, int[] starts) {
        for (int k = 0; k < cuts; k++) {
            if (parent[k] >= 0) links[linked++] = ((long) parent[k] << POSITION_BITS | position[k]) << CUT_BITS | k;
        }
        if (linked > 1) Arrays.sort(links, 0, linked);
        int offset = 0;
        for (int c = 0; c < chunks; c++) {
            starts[c] = offset;
            offset += measure(c, lengths[c], chunks);
            seat(c, starts[c], chunks);
        }
        starts[chunks] = offset;
        return offset;
    }

    // Only cuts that a walk from an outlet reaches are asked for, so a loop of receivers cannot trap this.
    private int measure(int walk, int nodes, int chunks) {
        for (int link = first(walk); met(link, walk); link++) {
            int cut = cut(link);
            nodes += size[cut] = measure(chunks + cut, length[cut], chunks);
        }
        return nodes;
    }

    private void seat(int walk, int from, int chunks) {
        for (int link = first(walk); met(link, walk); link++) {
            int cut = cut(link);
            start[cut] = from + position[cut] + 1;
            from += size[cut];
            if (walk < chunks) part[parts++] = cut;
            seat(chunks + cut, start[cut], chunks);
        }
    }

    // The cuts of a walk follow each other in the order in which it met them.
    int first(int walk) {
        int at = Arrays.binarySearch(links, 0, linked, (long) walk << POSITION_BITS + CUT_BITS);
        return at < 0 ? ~at : at;
    }

    boolean met(int link, int walk) { return link < linked && (int) (links[link] >>> POSITION_BITS + CUT_BITS) == walk; }
    int cut(int link) { return (int) links[link] & (1 << CUT_BITS) - 1; }
    int position(int cut) { return position[cut]; }
    int length(int cut) { return length[cut]; }
    int start(int cut) { return start[cut]; }
    int size(int cut) { return size[cut]; }

    /**
     * One pass over the stack that needs every node after all nodes above it. A range runs from its end to its beginning. The
     * ranges of one chunk cover it from its end to its beginning too, except for the cut subtrees, which come first.
     */
    void upstreamFirst(FlowRouting flow, RowParallel workers, Range pass) {
        int[] starts = flow.chunkStart;
        if (parts == 0) {
            workers.forTasks(flow.chunkCount, c -> pass.run(c, starts[c], starts[c + 1]));
            return;
        }
        var left = new AtomicIntegerArray(flow.chunkCount);
        for (int p = 0; p < parts; p++) left.setPlain(parent[part[p]], left.getPlain(parent[part[p]]) + 1);
        workers.forTasks(parts + flow.chunkCount, task -> {
            int c = task - parts;
            if (c >= 0) {
                if (!hasParts(c)) pass.run(c, starts[c], starts[c + 1]);
                return;
            }
            int cut = part[task];
            c = parent[cut];
            pass.run(c, start[cut], start[cut] + size[cut]);
            if (left.decrementAndGet(c) != 0) return;
            int end = starts[c + 1], p = firstPart(c);
            while (p < parts && parent[part[p]] == c) p++;
            while (--p >= 0 && parent[part[p]] == c) {
                pass.run(c, start[part[p]] + size[part[p]], end);
                end = start[part[p]];
            }
            pass.run(c, starts[c], end);
        });
    }

    /** One pass over the stack that needs every node after its receiver. A range runs from its beginning to its end. */
    void downstreamFirst(FlowRouting flow, RowParallel workers, Range pass) {
        int[] starts = flow.chunkStart;
        // The great chunks begin, each without its cut subtrees.
        workers.forTasks(parts + flow.chunkCount, task -> {
            int c = task - parts, from;
            if (c >= 0) {
                if (!hasParts(c)) pass.run(c, starts[c], starts[c + 1]);
                return;
            }
            c = parent[part[task]];
            if (task != firstPart(c)) return;
            from = starts[c];
            for (int p = task; p < parts && parent[part[p]] == c; p++) {
                pass.run(c, from, start[part[p]]);
                from = start[part[p]] + size[part[p]];
            }
            pass.run(c, from, starts[c + 1]);
        });
        if (parts != 0) workers.forTasks(parts, p -> pass.run(parent[part[p]], start[part[p]], start[part[p]] + size[part[p]]));
    }

    private boolean hasParts(int chunk) {
        int p = firstPart(chunk);
        return p < parts && parent[part[p]] == chunk;
    }

    private int firstPart(int chunk) {
        int p = 0;
        for (int end = parts; p < end; ) {
            int middle = (p + end) >>> 1;
            if (parent[part[middle]] < chunk) p = middle + 1;
            else end = middle;
        }
        return p;
    }
}
