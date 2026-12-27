package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/** River-relative terrace classes on the final lattice. The treads keep their own elevations. */
public final class TerraceClasses {
    public static final int ABANDONED_STEPS = 5;
    public static final double MIN_HEIGHT = 2.0;
    public static final double MIN_WIDTH = 12.0;

    /** Zero off the terrace, then the youngest level or the combined older level. Null when there is no terrace. */
    public final byte[] levels;
    /** Width rows <12, 12–16, 16–24, 24+. Columns floors, >2, >4, >10, >20, candidates, class 1, class 2. */
    public final int[][] counts;
    public final int detachedFloors;
    final java.util.BitSet leftFloors;

    private TerraceClasses(byte[] levels, int[][] counts, int detachedFloors, java.util.BitSet leftFloors) {
        this.levels = levels;
        this.counts = counts;
        this.detachedFloors = detachedFloors;
        this.leftFloors = leftFloors;
    }

    static TerraceClasses classify(ErosionState state, FlowRouting routing, ChannelNetwork network, int[] streamOfNode,
                                    int[] indexOfNode, double[][] reachWater, boolean rememberLeft) {
        Lattice lattice = state.lattice;
        FloorRecord record = state.floorRecord;
        ChannelNetwork.Parameters params = network.params;
        int streams = network.streams.size();
        double[][] water = new double[streams][];
        for (int k = 0; k < streams; k++) {
            ChannelNetwork.Stream stream = network.streams.get(k);
            water[k] = new double[stream.nodes.length];
            int start = 0;
            for (int reach : stream.reaches) {
                int length = network.reaches.get(reach).nodes.length;
                System.arraycopy(reachWater[reach], 0, water[k], start, length);
                start += length;
            }
        }
        int[] youngest = new int[streams];
        int[][] counts = new int[4][8];
        byte[] marks = null;
        java.util.BitSet left = rememberLeft ? new java.util.BitSet() : null;
        int detached = 0;
        boolean levees = RiverPieces.LEVEES.on();
        for (int i = 0; i < lattice.size; i++) {
            int flags = state.flags[i];
            if ((flags & (NodeFlags.FIXED | NodeFlags.LAKE_OUTLET | NodeFlags.FLOODPLAIN)) != NodeFlags.FLOODPLAIN
                || streamOfNode[i] >= 0) continue;
            int step = record.step(i);
            if (step == 0) continue;
            int source = record.source(i);
            int river = streamOfNode[source];
            if (river < 0) {
                detached++;
                continue;
            }
            int pathNode = nearest(lattice, streamOfNode, i, source, river);
            double width = Math.max(params.minWidth, Math.min(params.maxWidth, params.widthCoefficient * Math.sqrt(routing.area[pathNode])));
            double bank = water[river][indexOfNode[pathNode]] + params.freeboard;
            double above = (double) state.z[i] - bank;
            int band = widthClass(width);
            int[] row = counts[band];
            row[0]++;
            if (above > 2.0) row[1]++;
            if (above > 4.0) row[2]++;
            if (above > 10.0) row[3]++;
            if (above > 20.0) row[4]++;

            RiverKinds kinds = network.streams.get(river).kinds;
            if (levees && kinds != null && kinds.gorgeAt(indexOfNode[pathNode])) continue;
            if (width < (levees ? 8 : MIN_WIDTH) || step > record.steps - ABANDONED_STEPS
                || Math.min((double) record.height(i) - bank, above) < MIN_HEIGHT) continue;
            if (marks == null) marks = new byte[lattice.size];
            marks[i] = (byte) ((band << 2) | 3);
            if (left != null) left.set(i);
            row[5]++;
            youngest[river] = Math.max(youngest[river], step);
        }
        if (marks == null) return new TerraceClasses(null, counts, detached, left);

        for (int i = 0; i < marks.length; i++) {
            if (marks[i] == 0) continue;
            int river = streamOfNode[record.source(i)];
            int level = record.step(i) == youngest[river] ? 1 : 2;
            marks[i] = (byte) ((marks[i] & ~3) | level);
        }
        dropSmall(lattice, streamOfNode, record, marks);
        boolean present = false;
        for (int i = 0; i < marks.length; i++) {
            if (marks[i] == 0) continue;
            int level = marks[i] & 3;
            counts[marks[i] >>> 2][5 + level]++;
            marks[i] = (byte) level;
            present = true;
        }
        return new TerraceClasses(present ? marks : null, counts, detached, left);
    }

    private static int widthClass(double width) {
        if (width < MIN_WIDTH) return 0;
        if (width < 16.0) return 1;
        return width < 24.0 ? 2 : 3;
    }

    /** The recorded source supplies an upper bound on the distance to a node of the same river. */
    private static int nearest(Lattice lattice, int[] owner, int node, int source, int river) {
        int w = lattice.width;
        int x = node % w, z = node / w;
        long dx = source % w - x, dz = source / w - z;
        long best = dx * dx + dz * dz;
        int chosen = source;
        int radius = (int) Math.sqrt(best);
        int x0 = Math.max(0, x - radius), x1 = (int) Math.min(w - 1L, (long) x + radius);
        int z0 = Math.max(0, z - radius), z1 = (int) Math.min(lattice.height - 1L, (long) z + radius);
        for (int zz = z0; zz <= z1; zz++) {
            long dzz = zz - z;
            for (int xx = x0; xx <= x1; xx++) {
                int q = zz * w + xx;
                if (owner[q] != river) continue;
                long dxx = xx - x;
                long distance = dxx * dxx + dzz * dzz;
                if (distance < best || distance == best && q < chosen) {
                    best = distance;
                    chosen = q;
                }
            }
        }
        return chosen;
    }

    /** An undirected set has fewer than three nodes only when isolated or when both ends have one neighbour. */
    private static void dropSmall(Lattice lattice, int[] owner, FloorRecord record, byte[] marks) {
        for (int i = 0; i < marks.length; i++) {
            if (marks[i] == 0) continue;
            int only = neighbours(lattice, owner, record, marks, i);
            if (only == -2) continue;
            if (only >= 0 && neighbours(lattice, owner, record, marks, only) == -2) continue;
            marks[i] = 0;
            if (only >= 0) marks[only] = 0;
        }
    }

    /** Return -2 for at least two neighbours, -1 for none, or the sole neighbour's node. */
    private static int neighbours(Lattice lattice, int[] owner, FloorRecord record, byte[] marks, int node) {
        int river = owner[record.source(node)];
        int level = marks[node] & 3;
        int only = -1;
        for (int k = 0; k < 8; k += 2) {
            int q = node + lattice.offset[k];
            if ((marks[q] & 3) != level || owner[record.source(q)] != river) continue;
            if (only >= 0) return -2;
            only = q;
        }
        return only;
    }
}
