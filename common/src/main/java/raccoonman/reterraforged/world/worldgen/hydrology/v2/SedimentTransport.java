package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/**
 * 5b, the sediment pass of a step, after planation and before the repair. Upstream first within each stack chunk (the
 * order of the area accumulation; a chunk holds whole basins): every node adds what the step set loose at it (incision,
 * hillslope flux, planation) to what its donors hand on; a land node over its capacity {@code Qc = kt (A / a) S} lays down
 * {@code (supply - Qc) d / (d + lambda sqrt(A))}, but never above its lowest donor (after that donor's own deposit) less
 * epsilon, so every receiver link stays strictly descending. Sediment entering a lake builds a delta from each inflow:
 * along the lake's routing each link drops the share {@code 1 - exp(-d / L)} of what it carries, L = lakeDeltaLength x
 * sqrt(lake area), spread over the node and its same-lake neighbours by their room up to {@code level - lakeFillDepth}; the
 * proposals of a step are held until the lake's outlet comes in the pass, then laid scaled by one factor per lake so that
 * the lake's fill stays within its caps ({@link #lakeCap}); the refused share passes on from the outlet. Proposals are
 * linear in what arrives and the factor is the lake's, so the result does not depend on the order of the inflows. A base
 * node exports what reaches it; at sea a share of it is laid as a shoal under water near the mouth (in outlet order, after
 * the chunks). No deposit on lake outlets or on nodes with an incision floor (lake rims), so no rim rises toward its lake.
 * Per step the ledger (set loose = laid + lake fill + exported; what lakes pass through is part of what moves on) must
 * close within sedimentTolerance; otherwise, or on a NaN, the solve fails.
 */
public final class SedimentTransport {
    public static final class Report {
        /** Totals over the run, node heights (times the cell area: volume). */
        public double released;
        public double deposited;
        /** Low-energy source volume withheld for this epoch's ring settlement, cubic blocks. */
        public double ringOfferedCubicBlocks;
        public double dryHeadOfferedCubicBlocks;
        public double lakeFill;
        public double exported;
        public double seaShoal;
        /** What lakes' caps refused and passed on from their outlets (included in what moved on, not a sink). */
        public double passedThrough;
        /** Forcing B: lake fill a rescale cut back (above level - lakeFillDepth or over a cap), set loose at lake outlets. */
        public double rescaleCutBack;
        /** Lake resolutions scaled down by a cap, and lakes whose outlet the pass never reached (laid capped, refused exported). */
        public long lakesCapped;
        public long lakesUnresolved;
        /** What the caps of unresolved lakes refused, set loose at the lake's actual exit (moves on in the next step). */
        public double unresolvedCarried;
        /** Unresolved lakes whose actual exit is a base node (their refusal is exported). */
        public long lakesUnresolvedExported;
        /** Node heights the outlet settling's slope collapse lowered after the last pass (set loose where they lie). */
        public double settleCollapse;
        /** Loose sediment no pass lays any more at the end of the run (last lake update, settling), node heights. */
        public double looseAtEnd;
        public double largestResidual;
        public int steps;
        /** Wall seconds of the chunk passes and of the shoals (sequential), for the lab. */
        public double chunkSeconds;
        public double shoalSeconds;

        /** Love's per-step report, kept for information (Q6): the ledger's totals in blocks^3 (cell area given). */
        public java.util.Map<String, Object> asMap(double cellArea) {
            java.util.Map<String, Object> m = new java.util.LinkedHashMap<>();
            m.put("steps", steps);
            m.put("setLoose", released * cellArea);
            m.put("laidOnLand", deposited * cellArea);
            if (ringOfferedCubicBlocks > 0) m.put("ringOffered", ringOfferedCubicBlocks);
            if (dryHeadOfferedCubicBlocks > 0) m.put("dryHeadOffered", dryHeadOfferedCubicBlocks);
            m.put("lakeFill", lakeFill * cellArea);
            m.put("exported", exported * cellArea);
            m.put("seaShoals", seaShoal * cellArea);
            m.put("passedThroughLakes", passedThrough * cellArea);
            if (rescaleCutBack > 0.0) m.put("rescaleCutBack", rescaleCutBack * cellArea);
            m.put("lakeResolutionsCapped", lakesCapped);
            m.put("lakesUnresolved", lakesUnresolved);
            m.put("unresolvedCarried", unresolvedCarried * cellArea);
            m.put("lakesUnresolvedExported", lakesUnresolvedExported);
            m.put("settleCollapse", settleCollapse * cellArea);
            m.put("looseAtEnd", looseAtEnd * cellArea);
            m.put("largestRelativeResidual", largestResidual);
            return m;
        }
    }

    private static final int NO_DEPOSIT = NodeFlags.FIXED | NodeFlags.LAKE_OUTLET;

    private final Lattice lattice;
    private final float[] flux;
    private final double[] chunkReleased = new double[FlowRouting.CHUNKS];
    private final double[] chunkDeposited = new double[FlowRouting.CHUNKS];
    private final double[] chunkLake = new double[FlowRouting.CHUNKS];
    private final double[] chunkExported = new double[FlowRouting.CHUNKS];
    private final double[] chunkPassed = new double[FlowRouting.CHUNKS];
    private final long[] chunkCapped = new long[FlowRouting.CHUNKS];
    private final long[] chunkUnresolved = new long[FlowRouting.CHUNKS];
    private final long[] chunkUnresolvedExported = new long[FlowRouting.CHUNKS];
    private final double[] chunkCarried = new double[FlowRouting.CHUNKS];
    private final double[] chunkRingOffers = new double[FlowRouting.CHUNKS];
    private final double[] chunkDryHeadOffers = new double[FlowRouting.CHUNKS];
    /** Per lake: the first node outside it that a lake node passed on to while the lake held proposals, or -1. */
    private int[] lakeExit = new int[0];
    /** First routed source of held sediment, used if none reached an exit in the pass. */
    private int[] lakePendingSource = new int[0];
    /** Lakes with held proposals in each chunk (a lake lies in one chunk with its outlet). */
    private final int[][] chunkLakes = new int[FlowRouting.CHUNKS][];
    private final int[] chunkLakeCount = new int[FlowRouting.CHUNKS];
    /** Held lake proposals per node (0 outside a pass). */
    private float[] pending;
    /** Per lake: nodes, unfilled volume and fill (node heights), cap, delta length (blocks); held proposals this step. */
    private int[] lakeNodes = new int[0];
    private double[] lakeVolume = new double[0];
    private double[] lakeFilled = new double[0];
    private double[] lakeCapacity = new double[0];
    private double[] lakeLength = new double[0];
    private double[] lakePendingSum = new double[0];
    private int[][] lakePendingNodes = new int[0][];
    private int[] lakePendingCount = new int[0];
    private final int[][] chunkMouths = new int[FlowRouting.CHUNKS][];
    private final int[] chunkMouthCount = new int[FlowRouting.CHUNKS];
    private int[] shoalNodes = new int[256];
    /** Sea floor nodes a shoal may be laid on (seaFloor, fixed for the run: 0 not yet known, 1 yes, 2 no), and a visited
     * stamp per node; null until used. */
    private byte[] shoalable;
    private int[] shoalStamp;
    private int stamp;
    /** A mouth exporting less than this (node heights) lays no shoal. */
    private static final double SHOAL_MIN = 1.0e-3;

    public SedimentTransport(Lattice lattice) {
        this.lattice = lattice;
        this.flux = new float[lattice.size];
    }

    /** Private buffers still live at a synchronous graph handoff. The solver already accounts for flux. */
    long retainedTransportScratchBytes() {
        return (pending == null ? 0L : (long) Float.BYTES * pending.length)
            + (shoalable == null ? 0L : shoalable.length)
            + (shoalStamp == null ? 0L : (long) Integer.BYTES * shoalStamp.length);
    }

    /**
     * Sets up 5b's layer after conditioning: initial alluvium {@code alluviumMax x gentle(s0) x low(z0 - sea)} with the
     * rational ramps {@code g^2 / (g^2 + s0^2)} (g = 0.05) and {@code 32 / (32 + max(0, z0 - sea))}, plus the fill depth of
     * filled basins (alluvial flats by construction); the transient and bed arrays when sediment transport is on.
     */
    public static void init(ErosionState st, ErosionParameters p) {
        try (RowParallel one = new RowParallel(1)) {
            init(st, p, one);
        }
    }

    /** As above, the alluvium by rows on the solve's workers (a pure function per node). */
    public static void init(ErosionState st, ErosionParameters p, RowParallel parallel) {
        if (!p.alluvium()) return;
        int n = st.lattice.size;
        int w = st.lattice.width;
        float[] alluvium = new float[n];
        st.alluvium = alluvium;
        double g2 = 0.05 * 0.05;
        parallel.forRows(st.lattice.height, (a, b) -> {
            for (int i = a * w, e = b * w; i < e; i++) {
                if (!st.active(i) || (st.flags[i] & NodeFlags.LAKE) != 0) continue;
                double s0 = st.baseSlope[i];
                double above = Math.max(0.0, (double) st.z0[i] - st.seaLevel);
                double h = p.alluviumMax * (g2 / (g2 + s0 * s0)) * (32.0 / (32.0 + above));
                if ((st.flags[i] & NodeFlags.FILLED) != 0) h += Math.max(0.0, (double) st.z[i] - st.z0[i]);
                alluvium[i] = (float) h;
            }
        });
        if (!p.sediment) return;
        st.supply = new float[n];
        st.lakeBedFill = new float[n];
        st.deposited = new float[n];
        if (p.seaDepositShare > 0.0) st.seaFill = new float[n];
    }

    /**
     * True for a sea floor node: a base outlet held at sea level over ground below it, not within the frozen band
     * (Chebyshev 2) of a wall, so nothing is laid inside the support of an OUTSIDE cut.
     */
    static boolean seaFloor(ErosionState st, int i) {
        if ((st.flags[i] & NodeFlags.BASE) == 0 || (st.flags[i] & NodeFlags.WALL) != 0 || st.z[i] != (float) st.seaLevel
            || !(st.z0[i] < st.seaLevel)) return false;
        Lattice lat = st.lattice;
        int x = i % lat.width;
        int z = i / lat.width;
        for (int zz = Math.max(0, z - HydrologySolver.FROZEN_BAND); zz <= Math.min(lat.height - 1, z + HydrologySolver.FROZEN_BAND); zz++) {
            for (int xx = Math.max(0, x - HydrologySolver.FROZEN_BAND); xx <= Math.min(lat.width - 1, x + HydrologySolver.FROZEN_BAND); xx++) {
                if ((st.flags[zz * lat.width + xx] & NodeFlags.WALL) != 0) return false;
            }
        }
        return true;
    }

    /**
     * Most a lake of the given node count and unfilled volume (node heights) may hold as fill: lakeFillShare of its volume,
     * and no more than leaves its mean depth at {@code max(lakeKeepDepth, lakeKeepDepthShare x mean depth)}; a lake whose
     * mean depth is already at or under that takes nothing.
     */
    public static double lakeCap(ErosionParameters p, int nodes, double volume) {
        if (nodes <= 0 || !(volume > 0.0)) return 0.0;
        double mean = volume / nodes;
        double keep = Math.max(p.lakeKeepDepth, p.lakeKeepDepthShare * mean);
        if (!(mean > keep)) return 0.0;
        return Math.min(p.lakeFillShare * volume, volume - keep * nodes);
    }

    /**
     * After a re-flood: every lake among the given nodes (a re-flooded region holds whole lakes) whose fill is over its cap
     * at its new level keeps the share cap / fill of the fill on each node; the rest is set loose at the lake's outlet.
     */
    public static void capLakes(ErosionState st, ErosionParameters p, int[] nodes, int count) {
        float[] fill = st.lakeBedFill;
        if (fill == null || st.supply == null) return;
        int lakes = st.lakeCount;
        int[] n = new int[lakes];
        double[] volume = new double[lakes];
        double[] filled = new double[lakes];
        float[] bed = st.bed();
        for (int q = 0; q < count; q++) {
            int i = nodes[q];
            int id = st.lakeId[i];
            if (id < 0 || (st.flags[i] & NodeFlags.LAKE) == 0) continue;
            n[id]++;
            volume[id] += Math.max(0.0, (double) st.lakeLevel[id] - bed[i]);
            filled[id] += fill[i];
        }
        for (int q = 0; q < count; q++) {
            int i = nodes[q];
            int id = st.lakeId[i];
            if (id < 0 || (st.flags[i] & NodeFlags.LAKE) == 0 || fill[i] == 0f) continue;
            double cap = lakeCap(p, n[id], volume[id]);
            if (filled[id] <= cap) continue;
            float keep = (float) (fill[i] * (cap / filled[id]));
            if (keep < fill[i]) {
                st.supply[passOn(st, i)] += fill[i] - keep;
                fill[i] = keep;
            }
        }
    }

    /**
     * Where fill that lake node i loses is set loose: the lake's outlet, so that it passes on downstream like what the caps
     * refuse (set loose at the lake node itself, the next pass would lay it again farther down the same lake); the node
     * itself when its lake has no outlet node.
     */
    static int passOn(ErosionState st, int i) {
        int id = st.lakeId[i];
        int o = id >= 0 && id < st.lakeCount ? st.lakeOutlet[id] : -1;
        return o >= 0 ? o : i;
    }

    /** Nodes, unfilled volume, fill, cap and delta length of every lake (after lakes changed). */
    private void measureLakes(ErosionState st, ErosionParameters p, FlowRouting routing,
                              RowParallel parallel) {
        int lakes = st.lakeCount;
        if (lakeNodes.length < lakes) {
            int cap = Math.max(lakes, 2 * lakeNodes.length);
            lakeNodes = new int[cap];
            lakeVolume = new double[cap];
            lakeFilled = new double[cap];
            lakeCapacity = new double[cap];
            lakeLength = new double[cap];
            lakePendingSum = new double[cap];
            lakePendingNodes = java.util.Arrays.copyOf(lakePendingNodes, cap);
            lakePendingCount = new int[cap];
            lakeExit = new int[cap];
            lakePendingSource = new int[cap];
        }
        java.util.Arrays.fill(lakeExit, -1);
        java.util.Arrays.fill(lakeNodes, 0, lakes, 0);
        java.util.Arrays.fill(lakeVolume, 0, lakes, 0.0);
        java.util.Arrays.fill(lakeFilled, 0, lakes, 0.0);
        float[] bed = st.bed();
        float[] fill = st.lakeBedFill;
        if (parallel != null && lakes > 0 && routing != null && routing.exitScratch != null
                && routing.exitScratch.length == lattice.size && routing.chunkCount > 0
                && routing.chunkStart[0] == 0 && routing.chunkStart[routing.chunkCount] == routing.stackSize
                && routing.stackSize == st.activeCount + routing.outletCount) {
            try {
                measureLakeInventory(st, p, routing, bed, fill, parallel);
                st.lakesChanged = false;
                return;
            } finally {
                java.util.Arrays.fill(lakeExit, 0, lakes, -1);
            }
        }

        for (int i = 0; i < lattice.size; i++) {
            if ((st.flags[i] & NodeFlags.LAKE) == 0) continue;
            int id = st.lakeId[i];
            if (id < 0) continue;
            lakeNodes[id]++;
            lakeVolume[id] += Math.max(0.0, (double) st.lakeLevel[id] - bed[i]);
            lakeFilled[id] += fill[i];
        }
        for (int id = 0; id < lakes; id++) {
            lakeCapacity[id] = lakeCap(p, lakeNodes[id], lakeVolume[id]);
            lakeLength[id] = p.lakeDeltaLength * Math.sqrt(lakeNodes[id] * lattice.cellArea());
        }
        st.lakesChanged = false;
    }

    private void measureLakeInventory(ErosionState st, ErosionParameters p, FlowRouting routing,
                                float[] bed, float[] fill, RowParallel parallel) {
        // lakeExit is already cleared to -1. The projection and planation
        // passes are quiescent while the lake parent column holds next links.
        int[] first = lakeExit;
        int[] next = routing.exitScratch;
        for (int i = lattice.size - 1; i >= 0; i--) {
            if ((st.flags[i] & NodeFlags.LAKE) == 0) continue;
            int id = st.lakeId[i];
            if (id < 0) continue;
            next[i] = first[id];
            first[id] = i;
        }
        parallel.forTasks(routing.chunkCount, chunk -> {
            for (int at = routing.chunkStart[chunk], end = routing.chunkStart[chunk + 1]; at < end; at++) {
                int i = routing.stack[at];
                if ((st.flags[i] & NodeFlags.LAKE) == 0) continue;
                int id = st.lakeId[i];
                if (id >= 0 && first[id] == i) measureOneLake(st, p, id, first[id], next, bed, fill);
            }
        });
        // Empty lake slots also need their previous capacity and length reset.
        // The same path handles a first member absent from the routed forest.
        for (int id = 0; id < st.lakeCount; id++) {
            if (lakeNodes[id] == 0) measureOneLake(st, p, id, first[id], next, bed, fill);
        }
    }

    private void measureOneLake(ErosionState st, ErosionParameters p, int id, int first, int[] next,
                               float[] bed, float[] fill) {
        int nodes = 0;
        double volume = 0.0, filled = 0.0;
        for (int i = first; i >= 0; i = next[i]) {
            nodes++;
            volume += Math.max(0.0, (double) st.lakeLevel[id] - bed[i]);
            filled += fill[i];
        }
        lakeNodes[id] = nodes;
        lakeVolume[id] = volume;
        lakeFilled[id] = filled;
        lakeCapacity[id] = lakeCap(p, nodes, volume);
        lakeLength[id] = p.lakeDeltaLength * Math.sqrt(nodes * lattice.cellArea());
    }

    @FunctionalInterface
    interface RingBudget {
        /** Called by the source's sole upstream-first worker. Hold a share of its legal settling volume. */
        double hold(int source, double availableCubicBlocks);
    }

    @FunctionalInterface
    interface LakeHeadBudget {
        /** Called on a dry-to-wet edge with the real routed load remaining after upstream settlement. */
        double hold(int inlet, int wetReceiver, int lake, double availableCubicBlocks);
    }

    /** Geometry and its receipt stay in the caller's private epoch until held material has been accounted for. */
    TransportTrial transportTrial(ErosionState st, FlowRouting routing, ErosionParameters p, RowParallel parallel,
            RingBudget rings, LakeHeadBudget heads) {
        var trial = new Report();
        apply(st, routing, p, trial, parallel, rings, heads);
        return new TransportTrial(trial, lattice.cellArea());
    }

    public void apply(ErosionState st, FlowRouting routing, ErosionParameters p, Report report, RowParallel parallel) {
        apply(st, routing, p, report, parallel, null);
    }

    void apply(ErosionState st, FlowRouting routing, ErosionParameters p, Report report, RowParallel parallel,
            RingBudget rings) {
        apply(st, routing, p, report, parallel, rings, null);
    }

    private void apply(ErosionState st, FlowRouting routing, ErosionParameters p, Report report, RowParallel parallel,
            RingBudget rings, LakeHeadBudget heads) {
        int chunks = routing.chunkCount;
        if (pending == null) pending = new float[lattice.size];
        if (st.lakesChanged) measureLakes(st, p, routing, parallel);
        long t0 = System.nanoTime();
        parallel.forTasks(chunks, c -> applyChunk(st, routing, p, c, rings, heads));
        long t1 = System.nanoTime();
        double released = 0.0;
        double deposited = 0.0;
        double lake = 0.0;
        double exported = 0.0;
        double carried = 0.0;
        double ringOffers = 0.0;
        double dryOffers = 0.0;
        for (int c = 0; c < chunks; c++) {
            released += chunkReleased[c];
            deposited += chunkDeposited[c];
            lake += chunkLake[c];
            exported += chunkExported[c];
            carried += chunkCarried[c];
            ringOffers += chunkRingOffers[c];
            dryOffers += chunkDryHeadOffers[c];
            report.passedThrough += chunkPassed[c];
            report.lakesCapped += chunkCapped[c];
            report.lakesUnresolved += chunkUnresolved[c];
            report.lakesUnresolvedExported += chunkUnresolvedExported[c];
        }
        report.unresolvedCarried += carried;
        double residual = released - deposited - lake - exported - carried - ringOffers - dryOffers;
        report.ringOfferedCubicBlocks += ringOffers * lattice.cellArea();
        report.dryHeadOfferedCubicBlocks += dryOffers * lattice.cellArea();
        double relative = released > 0.0 ? Math.abs(residual) / released : Math.abs(residual);
        if (!Double.isFinite(relative) || relative > p.sedimentTolerance) {
            throw new IllegalStateException(String.format(java.util.Locale.ROOT,
                "sediment ledger does not close: set loose %.6g, laid %.6g, lake fill %.6g, exported %.6g, carried %.6g, ring offers %.6g, dry offers %.6g (relative residual %.3g)",
                released, deposited, lake, exported, carried, ringOffers, dryOffers, relative));
        }
        double shoal = st.seaFill == null ? 0.0 : shoals(st, p, chunks);
        report.chunkSeconds += (t1 - t0) / 1e9;
        report.shoalSeconds += (System.nanoTime() - t1) / 1e9;
        report.released += released;
        report.deposited += deposited;
        report.lakeFill += lake;
        report.exported += exported;
        report.seaShoal += shoal;
        report.largestResidual = Math.max(report.largestResidual, relative);
        report.steps++;
    }

    private void applyChunk(ErosionState st, FlowRouting routing, ErosionParameters p, int chunk,
            RingBudget rings, LakeHeadBudget heads) {
        float[] z = st.z;
        byte[] flags = st.flags;
        float[] supply = st.supply;
        float[] alluvium = st.alluvium;
        float[] deposited = st.deposited;
        float[] lakeBedFill = st.lakeBedFill;
        float[] bed = st.bed();
        float[] floors = st.minElevation;
        int[] lakeId = st.lakeId;
        float[] lakeLevel = st.lakeLevel;
        int[] recv = routing.receiver;
        byte[] dir = routing.direction;
        float[] area = routing.area;
        int[] stack = routing.stack;
        int[] off = lattice.offset;
        double[] dist = lattice.distance;
        double perCell = p.transportCoefficient / lattice.cellArea();
        double lambda = p.settlementLength();
        double fillDepth = p.lakeFillDepth;
        float eps = p.epsilon;
        boolean shoals = st.seaFill != null;
        int[] mouths = chunkMouths[chunk] == null ? new int[16] : chunkMouths[chunk];
        int mouthCount = 0;
        double released = 0.0;
        double laid = 0.0;
        double exported = 0.0;
        float[] held = pending;
        int[] lakeOutlet = st.lakeOutlet;
        if (chunkLakes[chunk] == null) chunkLakes[chunk] = new int[8];
        chunkLakeCount[chunk] = 0;
        chunkLake[chunk] = 0.0;
        chunkPassed[chunk] = 0.0;
        chunkCapped[chunk] = 0;
        chunkUnresolved[chunk] = 0;
        chunkUnresolvedExported[chunk] = 0;
        double carried = 0.0;
        double ringOffers = 0.0;
        double dryOffers = 0.0;
        double support = lattice.cellArea();
        int w = lattice.width;
        int h = lattice.height;
        for (int k = routing.chunkStart[chunk + 1] - 1, e = routing.chunkStart[chunk]; k >= e; k--) {
            int i = stack[k];
            float in = flux[i];
            float own = supply[i];
            double passed = 0.0;
            // A lake's outlet (a land node flagged so, a base node or another lake's node beside the lake) lays the
            // lake's held proposals.
            if (chunkLakeCount[chunk] > 0 && (flags[i] & (NodeFlags.LAKE_OUTLET | NodeFlags.BASE | NodeFlags.LAKE)) != 0) {
                int x = i % w;
                int zz = i / w;
                for (int q = 0; q < 8; q++) {
                    int xx = x + Lattice.DX[q];
                    int zq = zz + Lattice.DZ[q];
                    if (xx < 0 || zq < 0 || xx >= w || zq >= h) continue;
                    int id = lakeId[i + off[q]];
                    if (id >= 0 && lakeOutlet[id] == i && lakePendingSum[id] > 0.0) passed += resolveLake(st, id, chunk);
                }
            }
            if (in == 0f && own == 0f && passed == 0.0) continue;
            flux[i] = 0f;
            supply[i] = 0f;
            double inflow = in + passed;
            double s = inflow + own;
            released += own;
            byte f = flags[i];
            if ((f & NodeFlags.BASE) != 0) {
                if (s > 0.0) {
                    exported += s;
                    if (shoals && area[i] >= p.areaChannel && s * p.seaDepositShare >= SHOAL_MIN && seaFloor(st, i)) {
                        flux[i] = (float) s;
                        if (mouthCount == mouths.length) mouths = java.util.Arrays.copyOf(mouths, mouthCount * 2);
                        mouths[mouthCount++] = i;
                    }
                }
                continue;
            }
            int r = recv[i];
            if (s > 0.0) {
                double d = dist[dir[i]];
                if ((f & NodeFlags.LAKE) != 0) {
                    int id = lakeId[i];
                    // A lake with room under its caps holds a proposal: the share 1 - exp(-d / L) of what this link
                    // carries, up to lakeFillDepth under the level, spread over the node and its 8-neighbours of the same
                    // lake by their room (a fan under water); which nodes are lake never depends on the fill.
                    if (id >= 0 && lakeCapacity[id] > lakeFilled[id]) {
                        // Weights are the rooms before this pass (linear in what arrives); each node takes at most
                        // what is left of its room.
                        double level = lakeLevel[id];
                        double total = 0.0;
                        for (int q = -1; q < 8; q++) {
                            int j = q < 0 ? i : i + off[q];
                            if (q >= 0 && lakeId[j] != id) continue;
                            double room = (level - st.lakeFillDepthAt(j, fillDepth)) - ((double) bed[j] + lakeBedFill[j]);
                            if (room > 0.0) total += room;
                        }
                        if (total > 0.0) {
                            double want = -s * Math.expm1(-d / lakeLength[id]);
                            for (int q = -1; q < 8; q++) {
                                int j = q < 0 ? i : i + off[q];
                                if (q >= 0 && lakeId[j] != id) continue;
                                double room = (level - st.lakeFillDepthAt(j, fillDepth)) - ((double) bed[j] + lakeBedFill[j]);
                                double left = room - held[j];
                                if (!(left > 0.0)) continue;
                                float next = (float) (held[j] + Math.min(left, want * room / total));
                                double got = (double) next - held[j];
                                if (got > 0.0) {
                                    if (held[j] == 0f) holdNode(id, j);
                                    held[j] = next;
                                    if (lakePendingSum[id] == 0.0) {
                                        lakePendingSource[id] = i;
                                        int[] list = chunkLakes[chunk];
                                        if (chunkLakeCount[chunk] == list.length) chunkLakes[chunk] = list = java.util.Arrays.copyOf(list, list.length * 2);
                                        list[chunkLakeCount[chunk]++] = id;
                                    }
                                    lakePendingSum[id] += got;
                                    s -= got;
                                }
                            }
                        }
                    }
                    if (id >= 0 && lakePendingSum[id] > 0.0 && lakeExit[id] < 0 && lakeId[r] != id) lakeExit[id] = r;
                } else if ((f & NO_DEPOSIT) == 0 && st.epochLandAllowed(i)) {
                    double slope = Math.max(0.0, (double) z[i] - z[r]) / d;
                    double capacity = perCell * area[i] * slope;
                    if (s > capacity && (floors == null || floors[i] == Float.NEGATIVE_INFINITY)) {
                        // At most the raise at which the steeper link to the receiver carries the rest (implicit in the
                        // node's own height): a large river aggrades a little, a small stream at a slope break a lot.
                        double want = ordinaryDryOffer(s - capacity, d, lambda, area[i], perCell);
                        // Only what the donors brought settles here: a node's own loosened material moves on at least one
                        // link, so a cut is never refilled in place.
                        want = Math.min(want, inflow);
                        // The lowest donor, all of whose deposits are already laid (they come first in the pass).
                        float low = Float.POSITIVE_INFINITY;
                        for (int q = 0; q < 8; q++) {
                            int j = i + off[q];
                            if (recv[j] == i && z[j] < low) low = z[j];
                        }
                        double room = (double) low - eps - z[i];
                        double dep = Math.min(want, room);
                        if (dep > 0.0 && rings != null) {
                            double offered = dep * support;
                            double heldForRings = rings.hold(i, offered);
                            if (!(heldForRings >= 0 && heldForRings <= offered)) {
                                throw new IllegalStateException("Ring reservation exceeds real settling volume at " + i);
                            }
                            double reserved = heldForRings / support;
                            s -= reserved;
                            dep -= reserved;
                            ringOffers += reserved;
                        }
                        if (dep > 0.0) {
                            float zn = (float) (z[i] + dep);
                            double got = (double) zn - z[i];
                            if (got > 0.0 && zn < low) {
                                z[i] = zn;
                                alluvium[i] += (float) got;
                                deposited[i] += (float) got;
                                laid += got;
                                s -= got;
                            }
                        }
                    }
                }
            }
            if (heads != null && s > 0.0 && lakeId[i] < 0 && lakeId[r] >= 0 &&
                (f & NodeFlags.LAKE_OUTLET) == 0 && z[i] > lakeLevel[lakeId[r]] &&
                ((double) z[i] - lakeLevel[lakeId[r]]) / dist[dir[i]] <= p.alluvialSlope) {
                double offered = s * support;
                double heldAtInlet = heads.hold(i, r, lakeId[r], offered);
                if (!(heldAtInlet >= 0 && heldAtInlet <= offered)) {
                    throw new IllegalStateException("Lake-head reservation exceeds routed inlet volume at " + i);
                }
                double reserved = heldAtInlet / support;
                s -= reserved;
                dryOffers += reserved;
            }
            if (s > 0.0) {
                float before = flux[r];
                flux[r] += (float) s;
                if (routing.materialPorts != null) {
                    routing.materialPorts.transfer(i, r, ((double) flux[r] - before) * support);
                }
            }
        }
        // Lakes whose recorded outlet did not resolve them (the lake drained over another rim between lake updates, or the
        // outlet came first): their proposals are laid within the caps, the rest set loose at the lake's actual exit.
        int[] list = chunkLakes[chunk];
        for (int q = 0; q < chunkLakeCount[chunk]; q++) {
            int id = list[q];
            if (lakePendingSum[id] > 0.0) {
                int x = lakeExit[id];
                if (x < 0) {
                    // Follow the first proposal's route when the lake held all incoming sediment upstream.
                    x = lakePendingSource[id];
                    while (x >= 0 && lakeId[x] == id) x = recv[x];
                    if (x < 0) throw new IllegalStateException("No routed exit for lake " + id);
                }
                double refused = resolveLake(st, id, chunk);
                if (x >= 0 && (flags[x] & NodeFlags.BASE) == 0) {
                    float next = (float) (supply[x] + refused);
                    double got = (double) next - supply[x];
                    supply[x] = next;
                    carried += got;
                    exported += refused - got;
                } else {
                    exported += refused;
                    chunkUnresolvedExported[chunk]++;
                }
                chunkUnresolved[chunk]++;
            }
        }
        chunkCarried[chunk] = carried;
        chunkRingOffers[chunk] = ringOffers;
        chunkDryHeadOffers[chunk] = dryOffers;
        chunkLakeCount[chunk] = 0;
        chunkMouths[chunk] = mouths;
        chunkMouthCount[chunk] = mouthCount;
        chunkReleased[chunk] = released;
        chunkDeposited[chunk] = laid;
        chunkExported[chunk] = exported;
    }

    private void holdNode(int id, int j) {
        int[] nodes = lakePendingNodes[id];
        int c = lakePendingCount[id];
        if (nodes == null) lakePendingNodes[id] = nodes = new int[16];
        else if (c == nodes.length) lakePendingNodes[id] = nodes = java.util.Arrays.copyOf(nodes, c * 2);
        nodes[c] = j;
        lakePendingCount[id] = c + 1;
    }

    /**
     * Lays lake id's held proposals scaled by min(1, room under its cap / held), the same factor on every node; returns
     * what is refused (it passes on from the outlet). The lake lies in this chunk.
     */
    private double resolveLake(ErosionState st, int id, int chunk) {
        double held = lakePendingSum[id];
        double room = Math.max(0.0, lakeCapacity[id] - lakeFilled[id]);
        double factor = held <= room ? 1.0 : room / held;
        float[] fill = st.lakeBedFill;
        int[] nodes = lakePendingNodes[id];
        double got = 0.0;
        for (int q = 0, c = lakePendingCount[id]; q < c; q++) {
            int j = nodes[q];
            float hj = pending[j];
            pending[j] = 0f;
            float next = (float) (fill[j] + factor * hj);
            double add = (double) next - fill[j];
            if (add > 0.0) {
                fill[j] = next;
                got += add;
            }
        }
        lakePendingCount[id] = 0;
        lakePendingSum[id] = 0.0;
        lakeExit[id] = -1;
        lakeFilled[id] += got;
        chunkLake[chunk] += got;
        if (factor < 1.0) chunkCapped[chunk]++;
        double refused = Math.max(0.0, held - got);
        chunkPassed[chunk] += refused;
        return refused;
    }

    /**
     * Shoals under water, one mouth after another in outlet order: seaDepositShare of what a mouth exports is laid on the sea
     * floor nodes nearest to it (breadth first over 8-neighbours, at most seaShoalNodes), each taking half of what is left,
     * up to sea level - seaShoalDepth - seaShoalSlope x its distance from the mouth (a delta front deepening seaward); what
     * none takes stays exported, as does all of a mouth whose share is under SHOAL_MIN or whose basin is smaller than
     * areaChannel (no drawn river ends there). Returns the volume laid (node heights).
     */
    private double shoals(ErosionState st, ErosionParameters p, int chunks) {
        float[] seaFill = st.seaFill;
        float[] z0 = st.z0;
        float[] deposited = st.deposited;
        int[] off = lattice.offset;
        int w = lattice.width;
        int h = lattice.height;
        double top = st.seaLevel - p.seaShoalDepth;
        double slope = p.seaShoalSlope;
        double spacing = lattice.spacing;
        int most = p.seaShoalNodes;
        double total = 0.0;
        if (shoalable == null) {
            shoalable = new byte[lattice.size];
            shoalStamp = new int[lattice.size];
        }
        for (int c = 0; c < chunks; c++) {
            int[] mouths = chunkMouths[c];
            for (int m = 0, e = chunkMouthCount[c]; m < e; m++) {
                int o = mouths[m];
                double left = p.seaDepositShare * flux[o];
                flux[o] = 0f;
                if (left < SHOAL_MIN) continue;
                int id = ++stamp;
                int count = 0;
                int head = 0;
                shoalNodes[count++] = o;
                shoalStamp[o] = id;
                int ox = o % w;
                int oz = o / w;
                while (head < count && left > 1e-6) {
                    int j = shoalNodes[head++];
                    double far = Math.sqrt((double) (j % w - ox) * (j % w - ox) + (double) (j / w - oz) * (j / w - oz)) * spacing;
                    double room = top - slope * far - ((double) z0[j] + seaFill[j]);
                    if (room > 0.0) {
                        float nf = (float) (seaFill[j] + Math.min(room, 0.5 * left));
                        double got = (double) nf - seaFill[j];
                        if (got > 0.0) {
                            seaFill[j] = nf;
                            deposited[j] += (float) got;
                            left -= got;
                            total += got;
                        }
                    }
                    int jx = j % w;
                    int jz = j / w;
                    for (int k = 0; k < 8 && count < most; k++) {
                        int xx = jx + Lattice.DX[k];
                        int zz = jz + Lattice.DZ[k];
                        if (xx < 0 || zz < 0 || xx >= w || zz >= h) continue;
                        int q = j + off[k];
                        if (shoalable[q] == 0) shoalable[q] = (byte) (seaFloor(st, q) ? 1 : 2);
                        if (shoalable[q] != 1 || shoalStamp[q] == id) continue;
                        shoalStamp[q] = id;
                        if (count == shoalNodes.length) shoalNodes = java.util.Arrays.copyOf(shoalNodes, count * 2);
                        shoalNodes[count++] = q;
                    }
                }
            }
            chunkMouthCount[c] = 0;
        }
        return total;
    }

    /** Opening balance after exact bootstrap, keeping the conditioned ground and provenance distinct. */
    public record OpeningCover(double nativeCubicBlocks, double conditionedCubicBlocks) {
        public double totalCubicBlocks() { return nativeCubicBlocks + conditionedCubicBlocks; }
    }

    public static OpeningCover initAfterBootstrap(ErosionState st, ErosionParameters p,
            Round6Contracts.Topology bootstrap, Round6Contracts.DriverFields drivers, RowParallel parallel) {
        if (bootstrap.key().epoch() != 0 || bootstrap.nodeCount() != st.lattice.size) {
            throw new IllegalArgumentException("Opening cover requires the checked bootstrap lattice");
        }
        if (!p.alluvium()) return new OpeningCover(0.0, 0.0);
        int n = st.lattice.size;
        float[] alluvium = new float[n];
        int bandSize = 4096;
        double[] nativeVolume = new double[Math.ceilDiv(n, bandSize)];
        double[] conditionedVolume = new double[nativeVolume.length];
        parallel.forTasks(nativeVolume.length, band -> {
            double nativeSum = 0.0, conditionedSum = 0.0;
            int first = band * bandSize;
            int end = first + Math.min(bandSize, n - first);
            for (int i = first; i < end; i++) {
                if (!st.active(i) || (st.flags[i] & NodeFlags.LAKE) != 0 || !bootstrap.owned(i)) continue;
                double area = bootstrap.geometricArea(i);
                float supply = drivers.sedimentSupply(i);
                double support = bootstrap.ownedArea(i);
                if (!Double.isFinite(area) || area < 0.0 || !(support > 0) || !Double.isFinite(support)
                    || !(supply >= 0f && supply <= 1f)) throw new IllegalArgumentException("Invalid opening balance at " + i);
                double grade = st.baseSlope[i];
                double relief = Math.max(0.0, (double) st.z0[i] - st.seaLevel);
                double length = Math.sqrt(area);
                double drainage = 0.25 + 0.75 * length / (length + 170.0);
                double nativeThickness = p.alluviumMax * (0.0025 / (0.0025 + grade * grade)) *
                    (32.0 / (32.0 + relief)) * drainage * (0.5 + 0.5 * supply);
                double conditioned = (st.flags[i] & NodeFlags.FILLED) == 0 ? 0.0 :
                    Math.max(0.0, (double) st.z[i] - st.z0[i]);
                alluvium[i] = (float) (nativeThickness + conditioned);
                double retainedConditioned = Math.min(conditioned, alluvium[i]);
                if (st.openingNativeCover != null) st.openingNativeCover[i] = (float) (alluvium[i] - retainedConditioned);
                conditionedSum += retainedConditioned * support;
                nativeSum += ((double) alluvium[i] - retainedConditioned) * support;
            }
            nativeVolume[band] = nativeSum;
            conditionedVolume[band] = conditionedSum;
        });
        st.alluvium = alluvium;
        if (p.sediment) {
            st.supply = new float[n];
            st.lakeBedFill = new float[n];
            st.deposited = new float[n];
            if (p.seaDepositShare > 0.0) st.seaFill = new float[n];
        }
        double nativeSum = 0.0, conditionedSum = 0.0;
        for (int i = 0; i < nativeVolume.length; i++) {
            nativeSum += nativeVolume[i];
            conditionedSum += conditionedVolume[i];
        }
        return new OpeningCover(nativeSum, conditionedSum);
    }

    record LakeInletLoad(int inlet, int wetReceiver, int lake, double cubicBlocks) {}

    record LakeHead(int lake, long lakeKey, long inletReach, int wetAnchor, int outlet, double level, float dryGround,
                    double unfilledArea, double dryAreaBefore, double fillRemaining, double retainedDepth,
                    java.util.BitSet wetCells, java.util.BitSet protectedCells) {}

    record DryLakeCell(int node, float previousGround, float surface, double chargedCubicBlocks) {}
    record DryLakePatch(long lakeKey, long inletReach, double area, double cubicBlocks,
                        java.util.List<DryLakeCell> cells) {}
    record DryLakeSettlement(DryLakePatch patch, LateralPlanation.RingRefund refund) {}

    @FunctionalInterface
    interface LakeBlockCheck {
        /** Read post-filter block columns with the trial overlay. Check the dry top, wet halo, sill and outlet. */
        boolean accepts(LakeInletLoad load, LakeHead head, DryLakePatch patch);
    }

    @FunctionalInterface
    interface DryLakeCommit {
        /** Atomically charge held volume and update the lake's allowance, membership and authorized dry ground. */
        boolean settle(LakeInletLoad load, LakeHead head, DryLakePatch patch);
    }

    static DryLakeSettlement settleDryLakeHead(Round6Contracts.Proposal p, Lattice lattice, LakeInletLoad load,
            LakeHead head, Round6Contracts.Quantizer places, LakeBlockCheck blocks, DryLakeCommit commit) {
        var patch = trialDryLakeHead(p, lattice, load, head, places);
        if (!patch.cells().isEmpty()) {
            p.checkCancelled();
            if (!blocks.accepts(load, head, patch) || !commit.settle(load, head, patch)) patch = emptyPatch(head);
        }
        double refund = load.cubicBlocks() - patch.cubicBlocks();
        return new DryLakeSettlement(patch, refund > 0
            ? new LateralPlanation.RingRefund(load.inlet(), load.wetReceiver(), refund) : null);
    }

    /** Builds a paid footprint without changing the input geometry, the held load, or the lake allowance. */
    static DryLakePatch trialDryLakeHead(Round6Contracts.Proposal p, Lattice lattice, LakeInletLoad load,
            LakeHead head, Round6Contracts.Quantizer places) {
        var flow = p.entryFlow();
        if (p.stage() != Round6Contracts.Stage.SETTLEMENT || flow.nodeCount() != lattice.size ||
            head.lake() < 0 || load.lake() != head.lake() || head.lakeKey() < 0 || head.inletReach() < 0 ||
            !(head.unfilledArea() > 0 && head.dryAreaBefore() >= 0 && head.fillRemaining() >= 0 &&
              head.retainedDepth() > 0 && load.cubicBlocks() >= 0) ||
            !Double.isFinite(head.level()) || !Float.isFinite(head.dryGround()) ||
            !Double.isFinite(head.unfilledArea() + head.dryAreaBefore() + head.fillRemaining() + load.cubicBlocks() +
                head.retainedDepth()) || head.wetCells().length() > lattice.size) {
            throw new IllegalArgumentException("Invalid dry lake-head proposal");
        }
        var empty = emptyPatch(head);
        double areaLeft = 0.05 * head.unfilledArea() - head.dryAreaBefore();
        double available = Math.min(load.cubicBlocks(), head.fillRemaining());
        int waterTop = places.waterTopY(head.level());
        if (!(areaLeft > 0) || !(available > 0) || waterTop == Round6Contracts.NO_Y ||
            waterTop == Integer.MAX_VALUE || places.solidTopY(head.dryGround()) != waterTop + 1 ||
            !validLakeShore(p, load, head, places, waterTop)) return empty;

        int[] visited = new int[13]; // Origin and lattice supports within two spacings.
        int first = 0, last = 1;
        visited[0] = load.inlet();
        var dry = new java.util.ArrayList<DryLakeCell>();
        double area = 0, volume = 0;
        while (first < last) {
            int from = visited[first++];
            for (int k = 0; k < 8; k += 2) {
                int cell = adjacent(lattice, from, k);
                if (cell < 0 || cell == head.wetAnchor() || cell == head.outlet() || !head.wetCells().get(cell) ||
                    head.protectedCells().get(cell) || !flow.owned(cell) ||
                    flow.basinKey(cell) != flow.basinKey(load.inlet()) ||
                    flow.terminal(cell) != Round6Contracts.Terminal.NONE) continue;
                int dx = cell % lattice.width - load.inlet() % lattice.width;
                int dz = cell / lattice.width - load.inlet() / lattice.width;
                if ((long) dx * dx + (long) dz * dz > 4) continue;
                boolean examined = false;
                for (int i = 0; i < last; i++) examined |= visited[i] == cell;
                if (examined) continue;
                double support = flow.ownedArea(cell);
                float old = p.ground(cell);
                double charge = ((double) head.dryGround() - old) * support;
                if (!(support > 0 && support <= areaLeft - area && charge > 0 && charge <= available - volume)) continue;
                visited[last++] = cell;
                dry.add(new DryLakeCell(cell, old, head.dryGround(), charge));
                area += support;
                volume += charge;
            }
        }
        if (dry.isEmpty() || !retainsLake(p, lattice, head, dry)) return empty;
        dry.sort(java.util.Comparator.comparingLong(cell -> flow.nodeKey(cell.node())));
        return new DryLakePatch(head.lakeKey(), head.inletReach(), area, volume, java.util.List.copyOf(dry));
    }

    private static DryLakePatch emptyPatch(LakeHead head) {
        return new DryLakePatch(head.lakeKey(), head.inletReach(), 0, 0, java.util.List.of());
    }

    private static boolean validLakeShore(Round6Contracts.Proposal p, LakeInletLoad load, LakeHead head,
            Round6Contracts.Quantizer places, int waterTop) {
        var flow = p.entryFlow();
        int inlet = load.inlet(), receiver = load.wetReceiver(), anchor = head.wetAnchor(), outlet = head.outlet();
        var wet = head.wetCells();
        if (inlet < 0 || inlet >= flow.nodeCount() || receiver < 0 || receiver >= flow.nodeCount() ||
            anchor < 0 || anchor >= flow.nodeCount() || outlet < 0 || outlet >= flow.nodeCount() ||
            !flow.owned(inlet) || wet.get(inlet) || !wet.get(receiver) || !wet.get(anchor) || wet.get(outlet) ||
            flow.terminal(inlet) != Round6Contracts.Terminal.NONE ||
            places.solidTopY(p.ground(inlet)) <= waterTop || flow.receiver(inlet) != receiver ||
            flow.receiver(anchor) != outlet || flow.basinKey(inlet) < 0 ||
            flow.basinKey(anchor) != flow.basinKey(inlet) || flow.basinKey(outlet) != flow.basinKey(inlet)) return false;
        int node = receiver;
        for (int remaining = wet.cardinality(); remaining > 0 && node >= 0 && wet.get(node); remaining--) {
            if (node == anchor) return hasTerminal(flow, outlet);
            node = flow.receiver(node);
        }
        return false;
    }

    private static boolean hasTerminal(Round6Contracts.Topology flow, int node) {
        long basin = flow.basinKey(node);
        for (int i = 0; i < flow.orderedCount() && node >= 0 && flow.basinKey(node) == basin; i++) {
            if (flow.terminal(node) != Round6Contracts.Terminal.NONE) return true;
            node = flow.receiver(node);
        }
        return false;
    }

    private static boolean retainsLake(Round6Contracts.Proposal p, Lattice lattice, LakeHead head,
            java.util.List<DryLakeCell> patch) {
        var remaining = (java.util.BitSet) head.wetCells().clone();
        for (var cell : patch) remaining.clear(cell.node());
        int[] queue = new int[remaining.cardinality()];
        int found = 1;
        queue[0] = head.wetAnchor();
        remaining.clear(head.wetAnchor());
        double wetArea = 0, wetVolume = 0;
        for (int i = 0; i < found; i++) {
            if ((i & 255) == 0) p.checkCancelled();
            int cell = queue[i];
            double depth = head.level() - p.ground(cell);
            double support = p.entryFlow().ownedArea(cell);
            if (!(depth > 0 && support > 0) || !Double.isFinite(depth * support)) return false;
            wetArea += support;
            wetVolume += depth * support;
            for (int k = 0; k < 8; k += 2) {
                int next = adjacent(lattice, cell, k);
                if (next < 0 || !remaining.get(next)) continue;
                remaining.clear(next);
                queue[found++] = next;
            }
        }
        return remaining.isEmpty() && wetVolume >= head.retainedDepth() * wetArea;
    }

    private static int adjacent(Lattice lattice, int cell, int direction) {
        int x = cell % lattice.width + Lattice.DX[direction];
        int z = cell / lattice.width + Lattice.DZ[direction];
        if (x < 0 || z < 0 || x >= lattice.width || z >= lattice.height) return Round6Contracts.NO_NODE;
        return cell + lattice.offset[direction];
    }

    record RefundIntake(double channel, double lake, double sea) {
        static final RefundIntake NONE = new RefundIntake(0, 0, 0);
        double total() { return channel + lake + sea; }
    }

    @FunctionalInterface
    interface RefundSettlement {
        /** Trial and place ordinary sediment in the private geometry, returning only represented volume. */
        RefundIntake consume(int node, double available);
    }

    @FunctionalInterface
    interface RefundExit {
        /** NONE denotes named carry. Every other terminal is a checked export. */
        void leave(int node, Round6Contracts.Terminal terminal, double cubicBlocks);
    }

    @FunctionalInterface
    interface RefundTransfer {
        void cross(int node, int receiver, double cubicBlocks);
    }

    record RefundTransit(double delivered, double channel, double lake, double sea, double exported, double carried,
                         int visited) {
        double settled() { return channel + lake + sea; }
    }

    /** Exact parcels stay in the ordered transit bank. A wet receiver or terminal never owns a float supply slot. */
    static RefundTransit resumeRingRefunds(Round6Contracts.Proposal p,
            java.util.List<LateralPlanation.RingRefund> refunds, java.util.function.IntUnaryOperator downstreamRank,
            RefundSettlement settlement, RefundExit exit) {
        return resumeRingRefunds(p, refunds, downstreamRank, settlement, exit, (node, receiver, volume) -> { });
    }

    static RefundTransit resumeRingRefunds(Round6Contracts.Proposal p,
            java.util.List<LateralPlanation.RingRefund> refunds, java.util.function.IntUnaryOperator downstreamRank,
            RefundSettlement settlement, RefundExit exit, RefundTransfer transfer) {
        if (p.stage() != Round6Contracts.Stage.SETTLEMENT) throw new IllegalArgumentException("Invalid refund stage");
        var flow = p.entryFlow();
        var queued = new java.util.TreeMap<Integer, TransitNode>(java.util.Comparator.reverseOrder());
        double delivered = 0, channel = 0, lake = 0, sea = 0, exported = 0, carried = 0;
        int visited = 0;
        for (var refund : refunds) {
            queueRefund(queued, downstreamRank.applyAsInt(refund.receiver()), refund.receiver(), refund.cubicBlocks());
            transfer.cross(refund.source(), refund.receiver(), refund.cubicBlocks());
            delivered += refund.cubicBlocks();
        }
        while (!queued.isEmpty()) {
            p.checkCancelled();
            var entry = queued.pollFirstEntry();
            int node = entry.getValue().node();
            double amount = entry.getValue().volume();
            visited++;
            var used = settlement.consume(node, amount);
            if (!(used.channel() >= 0 && used.lake() >= 0 && used.sea() >= 0 && used.total() <= amount)) {
                throw new IllegalStateException("Refund settlement exceeds routed volume");
            }
            channel += used.channel();
            lake += used.lake();
            sea += used.sea();
            amount -= used.total();
            if (!(amount > 0)) continue;
            int receiver = flow.receiver(node);
            if (receiver == Round6Contracts.NO_NODE) {
                var terminal = flow.terminal(node);
                exit.leave(node, terminal, amount);
                if (terminal == Round6Contracts.Terminal.NONE) carried += amount;
                else exported += amount;
            } else {
                int rank = downstreamRank.applyAsInt(receiver);
                if (rank >= entry.getKey() || flow.basinKey(receiver) != flow.basinKey(node)) {
                    throw new IllegalArgumentException("Refund crosses the checked basin or downstream order");
                }
                queueRefund(queued, rank, receiver, amount);
                transfer.cross(node, receiver, amount);
            }
        }
        return new RefundTransit(delivered, channel, lake, sea, exported, carried, visited);
    }

    private record TransitNode(int node, double volume) {}

    private static void queueRefund(java.util.Map<Integer, TransitNode> queued, int rank, int node, double volume) {
        if (rank < 0 || !(volume > 0) || !Double.isFinite(volume)) throw new IllegalArgumentException("Invalid ring transit");
        TransitNode before = queued.get(rank);
        if (before != null && before.node() != node) throw new IllegalArgumentException("Non-unique downstream rank");
        queued.put(rank, new TransitNode(node, volume + (before == null ? 0 : before.volume())));
    }

    static final class TransportTrial {
        private final Report ordinary;
        private final double support;
        private boolean posted;

        private TransportTrial(Report ordinary, double support) {
            this.ordinary = ordinary;
            this.support = support;
        }

        double ringOffered() { return ordinary.ringOfferedCubicBlocks; }
        double dryHeadOffered() { return ordinary.dryHeadOfferedCubicBlocks; }

        /** Publish the ordinary receipt only after the shares, exact refunds and named carry close. */
        void post(Report report, double rings, double dryHeads, RefundTransit refunds, double retainedAtSources) {
            double held = ringOffered() + dryHeadOffered();
            double allocated = rings + dryHeads + refunds.delivered() + retainedAtSources;
            double routed = refunds.settled() + refunds.exported() + refunds.carried();
            if (posted || !(rings >= 0 && dryHeads >= 0 && retainedAtSources >= 0 &&
                refunds.delivered() >= 0 && refunds.channel() >= 0 && refunds.lake() >= 0 && refunds.sea() >= 0 &&
                refunds.exported() >= 0 && refunds.carried() >= 0) || !Double.isFinite(allocated) ||
                rings > ringOffered() + receiptSlack(held) || dryHeads > dryHeadOffered() + receiptSlack(held) ||
                Math.abs(held - allocated) > receiptSlack(held) ||
                Math.abs(routed - refunds.delivered()) > receiptSlack(refunds.delivered())) {
                throw new IllegalStateException("Held transport receipt does not balance");
            }
            posted = true;
            report.released += ordinary.released;
            report.deposited += ordinary.deposited + (rings + refunds.channel()) / support;
            report.lakeFill += ordinary.lakeFill + (dryHeads + refunds.lake()) / support;
            // The inherited aggregate records all volume reaching the sea, with underwater shoals as a subaccount.
            report.exported += ordinary.exported + (refunds.exported() + refunds.sea()) / support;
            report.seaShoal += ordinary.seaShoal + refunds.sea() / support;
            report.unresolvedCarried += ordinary.unresolvedCarried + (refunds.carried() + retainedAtSources) / support;
            report.passedThrough += ordinary.passedThrough;
            report.lakesCapped += ordinary.lakesCapped;
            report.lakesUnresolved += ordinary.lakesUnresolved;
            report.lakesUnresolvedExported += ordinary.lakesUnresolvedExported;
            report.ringOfferedCubicBlocks += ringOffered();
            report.dryHeadOfferedCubicBlocks += dryHeadOffered();
            report.largestResidual = Math.max(report.largestResidual, ordinary.largestResidual);
            report.chunkSeconds += ordinary.chunkSeconds;
            report.shoalSeconds += ordinary.shoalSeconds;
            report.steps += ordinary.steps;
        }

        private static double receiptSlack(double volume) {
            return 1e-11 * Math.max(1, volume);
        }
    }

    interface RefundScope {
        boolean allows(Round6Contracts.MaterialTransfer kind, int node);
        double lakeRemaining(int lake);
    }

    record RefundWrite(int node, float before, float after, double cubicBlocks) {}

    record RefundTrial(int source, int lake, Round6Contracts.MaterialTransfer kind, double offered,
                       double placed, java.util.List<RefundWrite> writes) {}

    /** A trial and its settlement use the same private layers consulted by the upstream traversal. */
    OrdinaryRefunds ordinaryRefunds(ErosionState st, FlowRouting routing, ErosionParameters p,
            Round6Contracts.Topology flow, RefundScope scope) {
        return ordinaryRefunds(st, routing, p, flow, scope, null);
    }

    OrdinaryRefunds ordinaryRefunds(ErosionState st, FlowRouting routing, ErosionParameters p,
            Round6Contracts.Topology flow, RefundScope scope, RowParallel parallel) {
        if (st.lakesChanged) measureLakes(st, p, routing, parallel);
        return new OrdinaryRefunds(st, routing, p, flow, scope);
    }

    final class OrdinaryRefunds {
        private final ErosionState state;
        private final FlowRouting routing;
        private final ErosionParameters params;
        private final Round6Contracts.Topology flow;
        private final RefundScope scope;

        private OrdinaryRefunds(ErosionState state, FlowRouting routing, ErosionParameters params,
                Round6Contracts.Topology flow, RefundScope scope) {
            this.state = state;
            this.routing = routing;
            this.params = params;
            this.flow = flow;
            this.scope = scope;
        }

        RefundTrial trial(int node, double offered) {
            if (!(offered > 0) || !Double.isFinite(offered)) throw new IllegalArgumentException("Invalid refund load");
            int lake = state.lakeId[node];
            var terminal = flow.terminal(node);
            if (terminal == Round6Contracts.Terminal.SEA) return trialSea(node, offered);
            if (terminal != Round6Contracts.Terminal.NONE || flow.receiver(node) < 0) {
                return new RefundTrial(node, -1, Round6Contracts.MaterialTransfer.CHANNEL, offered, 0, java.util.List.of());
            }
            return lake >= 0 ? trialLake(node, lake, offered) : trialChannel(node, offered);
        }

        private RefundTrial trialChannel(int node, double offered) {
            var kind = Round6Contracts.MaterialTransfer.CHANNEL;
            if (!scope.allows(kind, node) || (state.flags[node] & NO_DEPOSIT) != 0 ||
                state.minElevation != null && state.minElevation[node] != Float.NEGATIVE_INFINITY) {
                return new RefundTrial(node, -1, kind, offered, 0, java.util.List.of());
            }
            int receiver = flow.receiver(node);
            double distance = lattice.distance[routing.direction[node]];
            double support = flow.ownedArea(node);
            double area = flow.weightedArea(node);
            double perCell = params.transportCoefficient / support;
            float before = state.z[node];
            double grade = Math.max(0, (double) before - state.z[receiver]) / distance;
            double excess = offered / support - perCell * area * grade;
            double want = ordinaryDryOffer(excess, distance, params.settlementLength(), area, perCell);
            double top = Double.POSITIVE_INFINITY;
            for (int k = 0; k < 8; k++) {
                int donor = adjacent(lattice, node, k);
                if (donor >= 0 && flow.receiver(donor) == node) top = Math.min(top, (double) state.z[donor] - params.epsilon);
            }
            var write = payableWrite(node, before, top, support, Math.min(offered, want * support));
            return new RefundTrial(node, -1, kind, offered, write == null ? 0 : write.cubicBlocks(),
                write == null ? java.util.List.of() : java.util.List.of(write));
        }

        private RefundTrial trialLake(int node, int lake, double offered) {
            var kind = Round6Contracts.MaterialTransfer.LAKE;
            double cap = Math.min(scope.lakeRemaining(lake),
                Math.max(0, lakeCapacity[lake] - lakeFilled[lake]) * lattice.cellArea());
            if (!(cap > 0)) return new RefundTrial(node, lake, kind, offered, 0, java.util.List.of());
            double level = state.lakeLevel[lake];
            int[] cells = new int[9];
            double[] room = new double[9];
            int count = 0;
            double roomTotal = 0;
            float[] bed = state.bed();
            for (int k = -1; k < 8; k++) {
                int j = k < 0 ? node : adjacent(lattice, node, k);
                if (j < 0 || state.lakeId[j] != lake || !scope.allows(kind, j)) continue;
                double top = level - state.lakeFillDepthAt(j, params.lakeFillDepth);
                double volume = (top - ((double) bed[j] + state.lakeBedFill[j])) * flow.ownedArea(j);
                if (!(volume > 0)) continue;
                cells[count] = j;
                room[count++] = volume;
                roomTotal += volume;
            }
            double distance = lattice.distance[routing.direction[node]];
            double want = Math.min(cap, -offered * Math.expm1(-distance / lakeLength[lake]));
            var writes = new java.util.ArrayList<RefundWrite>(count);
            double spent = 0;
            for (int k = 0; k < count; k++) {
                int j = cells[k];
                double share = Math.min(want - spent, want * room[k] / roomTotal);
                double top = level - state.lakeFillDepthAt(j, params.lakeFillDepth);
                var write = payableWrite(j, state.lakeBedFill[j], top - bed[j], flow.ownedArea(j), share);
                if (write != null) {
                    writes.add(write);
                    spent += write.cubicBlocks();
                }
            }
            return new RefundTrial(node, lake, kind, offered, spent, java.util.List.copyOf(writes));
        }

        private RefundTrial trialSea(int mouth, double offered) {
            var kind = Round6Contracts.MaterialTransfer.SEA;
            double support = lattice.cellArea();
            double left = params.seaDepositShare * offered;
            if (state.seaFill == null || left / support < SHOAL_MIN || flow.weightedArea(mouth) < params.areaChannel ||
                !seaFloor(state, mouth)) return new RefundTrial(mouth, -1, kind, offered, 0, java.util.List.of());

            int[] queue = new int[Math.min(lattice.size, params.seaShoalNodes)];
            int count = 1;
            queue[0] = mouth;
            var writes = new java.util.ArrayList<RefundWrite>();
            double spent = 0.0;
            double top = Math.min(state.seaLevel - params.seaShoalDepth, Math.nextDown((float) state.seaLevel));
            for (int first = 0; first < count && left / support > 1e-6; first++) {
                int j = queue[first];
                if (scope.allows(kind, j)) {
                    double far = Math.hypot(j % lattice.width - mouth % lattice.width,
                        j / lattice.width - mouth / lattice.width) * lattice.spacing;
                    var write = payableWrite(j, state.seaFill[j], top - params.seaShoalSlope * far - state.z0[j],
                        support, 0.5 * left);
                    if (write != null) {
                        writes.add(write);
                        spent += write.cubicBlocks();
                        left -= write.cubicBlocks();
                    }
                }
                for (int k = 0; k < 8 && count < queue.length; k++) {
                    int j2 = adjacent(lattice, j, k);
                    if (j2 < 0 || !seaFloor(state, j2)) continue;
                    int seen = 0;
                    while (seen < count && queue[seen] != j2) seen++;
                    if (seen == count) queue[count++] = j2;
                }
            }
            return new RefundTrial(mouth, -1, kind, offered, spent, java.util.List.copyOf(writes));
        }

        RefundIntake settle(RefundTrial trial) {
            if (trial.writes().isEmpty()) return RefundIntake.NONE;
            float[] layer = switch (trial.kind()) {
                case CHANNEL -> state.z;
                case LAKE -> state.lakeBedFill;
                case SEA -> state.seaFill;
                default -> throw new IllegalArgumentException("Invalid refund target " + trial.kind());
            };
            for (RefundWrite change : trial.writes()) {
                if (layer[change.node()] != change.before()) throw new IllegalStateException("Stale ordinary refund trial");
            }
            for (RefundWrite change : trial.writes()) {
                int i = change.node();
                layer[i] = change.after();
                float increase = change.after() - change.before();
                if (trial.kind() != Round6Contracts.MaterialTransfer.LAKE) {
                    state.deposited[i] += increase;
                    if (trial.kind() == Round6Contracts.MaterialTransfer.CHANNEL) state.alluvium[i] += increase;
                }
            }
            double spent = trial.placed();
            return switch (trial.kind()) {
                case CHANNEL -> new RefundIntake(spent, 0, 0);
                case LAKE -> {
                    lakeFilled[trial.lake()] += spent / lattice.cellArea();
                    yield new RefundIntake(0, spent, 0);
                }
                case SEA -> new RefundIntake(0, 0, spent);
                default -> throw new AssertionError(trial.kind());
            };
        }
    }

    private static RefundWrite payableWrite(int node, float before, double top, double support, double offered) {
        if (!(offered > 0) || !(support > 0)) return null;
        double ceiling = Math.min(top, before + offered / support);
        float after = (float) ceiling;
        if (after > ceiling || ((double) after - before) * support > offered) after = Math.nextDown(after);
        double cost = ((double) after - before) * support;
        return cost > 0.0 ? new RefundWrite(node, before, after, cost) : null;
    }

    private static double ordinaryDryOffer(double excess, double distance, double adaptation, double area, double perCell) {
        return Math.min(excess * distance / (distance + adaptation * Math.sqrt(area)),
            excess / (1.0 + perCell * area / distance));
    }
}
