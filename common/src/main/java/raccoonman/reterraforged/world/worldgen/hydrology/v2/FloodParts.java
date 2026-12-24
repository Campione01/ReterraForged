package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap;
import it.unimi.dsi.fastutil.ints.IntArrayList;

/**
 * Division of a priority flood into parts that can run side by side. In the flood of the whole lattice a node is opened by the first
 * neighbour that leaves the queue. Nodes leave it in the order of their spill levels, outlets of one height in the order of their
 * numbers. So the opener is known where one neighbour has the lowest level, and else it is among the neighbours that share that level.
 * A part holds with every node all its possible openers. The flood restricted to a part then meets the nodes of the part in the same
 * order and opens each from the same node as the flood of everything.
 */
final class FloodParts {
    /** The part is a positive byte and its complement in sign marks a node as opened. */
    static final int MOST_PARTS = Byte.MAX_VALUE;
    static final int PARTS = 64;

    /**
     * Part of each node at index {@code node + margin}: positive while the node waits to be opened, negative afterwards, 0 for a node the
     * flood never opens. The margins let a neighbour above or below the lattice read as 0.
     */
    final byte[] part;
    final int margin;
    /** Outlets of part p at index p - 1, ascending. */
    final int[][] outlets;
    /** Nodes of part p at index p - 1, without its outlets. */
    final int[] sizes;

    private FloodParts(Lattice lattice, int parts) {
        margin = margin(lattice);
        part = new byte[lattice.size + 2 * margin];
        outlets = new int[parts][];
        sizes = new int[parts];
    }

    static int margin(Lattice lattice) { return lattice.width + 1; }

    /** One part for everything, on the calling thread. */
    static FloodParts whole(ErosionState st, boolean terminals) {
        var all = new FloodParts(st.lattice, 1);
        for (int i = 0; i < st.lattice.size; i++) {
            if (!st.active(i)) continue;
            all.part[i + all.margin] = 1;
            all.sizes[0]++;
        }
        var found = new IntArrayList();
        int[] offset = st.lattice.offset;
        for (int i = 0; i < st.lattice.size; i++) {
            if (st.active(i) || !SpillLevels.outlet(st, terminals, i)) continue;
            // The row ends that adjoin in the column are border nodes, which are never active.
            for (int k = 0; k < 8; k++) {
                if (all.part[i + all.margin + offset[k]] == 0) continue;
                found.add(i);
                break;
            }
        }
        all.outlets[0] = found.toIntArray();
        return all;
    }

    /**
     * At most {@code most} parts of about one size from the levels of {@link SpillLevels}. {@code nodes} is one free int per node. It
     * holds -1 afterwards on active land that no outlet reaches, and nothing of use elsewhere.
     */
    static FloodParts of(ErosionState st, float[] level, int[] nodes, int most, RowParallel workers, RegularPoll poll) {
        var bands = new Band[Math.ceilDiv(st.lattice.height, BAND_ROWS)];
        workers.forTasks(bands.length, b -> {
            poll.check();
            bands[b] = new Band(st, level, nodes, b);
            bands[b].joinOpeners();
        });
        for (var band : bands) {
            for (int k = 0; k < band.across.size(); k += 2) join(nodes, band.across.getInt(k), band.across.getInt(k + 1));
        }
        workers.forTasks(bands.length, b -> bands[b].findRoots());
        // Every set holds an outlet, so there are few. The first node of a set stands for it.
        int sets = 0;
        for (var band : bands) for (int k = 0; k < band.roots.size(); k++) nodes[band.roots.getInt(k)] = ~sets++;
        workers.forTasks(bands.length, b -> bands[b].count());
        int[] counts = new int[sets];
        long total = 0;
        for (var band : bands) {
            for (var count : band.counts.int2IntEntrySet()) {
                counts[count.getIntKey()] += count.getIntValue();
                total += count.getIntValue();
            }
        }
        long wanted = Math.max(1L, Math.ceilDiv(total, (long) most));
        byte[] partOf = new byte[sets];
        int parts = sets == 0 ? 0 : 1;
        long size = 0;
        for (int s = 0; s < sets; s++) {
            if (size >= wanted && parts < most) {
                parts++;
                size = 0;
            }
            size += counts[s];
            partOf[s] = (byte) parts;
        }
        var divided = new FloodParts(st.lattice, parts);
        workers.forTasks(bands.length, b -> bands[b].divide(divided, partOf));
        int[] many = new int[parts];
        for (int s = 0; s < sets; s++) divided.sizes[partOf[s] - 1] += counts[s];
        for (var band : bands) for (int k = 0; k < band.outlets.size(); k++) many[partOf[set(nodes, band.outlets.getInt(k))] - 1]++;
        for (int p = 0; p < parts; p++) {
            divided.outlets[p] = new int[many[p]];
            many[p] = 0;
        }
        for (var band : bands) {
            for (int k = 0; k < band.outlets.size(); k++) {
                int node = band.outlets.getInt(k), p = partOf[set(nodes, node)] - 1;
                divided.outlets[p][many[p]++] = node;
            }
        }
        return divided;
    }

    /** Rows of one task. A union that crosses its first or last row is left to the calling thread. */
    private static final int BAND_ROWS = 48;

    private static final class Band {
        final ErosionState st;
        final float[] level;
        final int[] nodes;
        final int from, to;
        /** Pairs of a node and an opener in another band. */
        final IntArrayList across = new IntArrayList();
        final IntArrayList roots = new IntArrayList(), outlets = new IntArrayList();
        final Int2IntOpenHashMap counts = new Int2IntOpenHashMap();

        Band(ErosionState st, float[] level, int[] nodes, int band) {
            this.st = st;
            this.level = level;
            this.nodes = nodes;
            from = band * BAND_ROWS * st.lattice.width;
            to = Math.min(st.lattice.size, from + BAND_ROWS * st.lattice.width);
        }

        private boolean reached(int i) { return level[i] < Float.POSITIVE_INFINITY; }

        void joinOpeners() {
            for (int i = from; i < to; i++) nodes[i] = i;
            int[] offset = st.lattice.offset;
            for (int i = from; i < to; i++) {
                if (!st.active(i) || !reached(i)) continue;
                float lowest = Float.POSITIVE_INFINITY;
                int first = -1, ties = 0;
                for (int k = 0; k < 8; k++) {
                    int q = i + offset[k];
                    float at = level[q];
                    if (at < lowest) {
                        lowest = at;
                        first = q;
                        ties = 1;
                    } else if (at == lowest) {
                        ties++;
                    }
                }
                if (ties == 1) joinOpener(i, first);
                else joinTies(i, lowest);
            }
        }

        private void joinTies(int i, float lowest) {
            int[] offset = st.lattice.offset;
            int first = Integer.MAX_VALUE;
            boolean land = false;
            for (int k = 0; k < 8; k++) {
                int q = i + offset[k];
                if (level[q] != lowest) continue;
                first = Math.min(first, q);
                land |= st.active(q);
            }
            // Outlets wait in the queue from the start, so the lower number goes first.
            if (!land) joinOpener(i, first);
            else for (int k = 0; k < 8; k++) if (level[i + offset[k]] == lowest) joinOpener(i, i + offset[k]);
        }

        private void joinOpener(int i, int opener) {
            if (opener >= from && opener < to) {
                join(nodes, i, opener);
            } else {
                across.add(i);
                across.add(opener);
            }
        }

        // Each band writes its own nodes only: a way shortened from elsewhere could put an older node in the place of a root. Links go
        // to lower numbers, so inside the band the next node already has its root.
        void findRoots() {
            for (int i = from; i < to; i++) {
                int root = nodes[i];
                while (nodes[root] != root) root = nodes[root];
                nodes[i] = root;
                if (root == i && reached(i)) roots.add(i);
            }
        }

        void count() {
            int set = -1, run = 0;
            for (int i = from; i < to; i++) {
                if (!st.active(i) || !reached(i)) continue;
                int s = set(nodes, i);
                if (s != set) {
                    if (run > 0) counts.addTo(set, run);
                    set = s;
                    run = 0;
                }
                run++;
            }
            if (run > 0) counts.addTo(set, run);
        }

        void divide(FloodParts divided, byte[] partOf) {
            for (int i = from; i < to; i++) {
                if (reached(i)) {
                    if (st.active(i)) divided.part[i + divided.margin] = partOf[set(nodes, i)];
                    else outlets.add(i);
                } else if (st.active(i)) {
                    nodes[i] = -1;
                }
            }
        }
    }

    /** Number of the set of a reached node, once each root holds the complement of it. */
    private static int set(int[] nodes, int i) {
        int up = nodes[i];
        return ~(up < 0 ? up : nodes[up]);
    }

    // Disjoint sets. A link always goes from a higher to a lower number, so the lowest number is the root of its set whatever the order.
    private static void join(int[] up, int a, int b) {
        a = root(up, a);
        b = root(up, b);
        if (a < b) up[b] = a;
        else up[a] = b;
    }

    private static int root(int[] up, int i) {
        while (true) {
            int next = up[i];
            if (next == i) return i;
            int over = up[next];
            if (over == next) return next;
            up[i] = over;
            i = over;
        }
    }
}
