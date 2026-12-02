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
    private void measureLakes(ErosionState st, ErosionParameters p) {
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

    public void apply(ErosionState st, FlowRouting routing, ErosionParameters p, Report report, RowParallel parallel) {
        int chunks = routing.chunkCount;
        if (pending == null) pending = new float[lattice.size];
        if (st.lakesChanged) measureLakes(st, p);
        long t0 = System.nanoTime();
        parallel.forTasks(chunks, c -> applyChunk(st, routing, p, c));
        long t1 = System.nanoTime();
        double released = 0.0;
        double deposited = 0.0;
        double lake = 0.0;
        double exported = 0.0;
        double carried = 0.0;
        for (int c = 0; c < chunks; c++) {
            released += chunkReleased[c];
            deposited += chunkDeposited[c];
            lake += chunkLake[c];
            exported += chunkExported[c];
            carried += chunkCarried[c];
            report.passedThrough += chunkPassed[c];
            report.lakesCapped += chunkCapped[c];
            report.lakesUnresolved += chunkUnresolved[c];
            report.lakesUnresolvedExported += chunkUnresolvedExported[c];
        }
        report.unresolvedCarried += carried;
        double residual = released - deposited - lake - exported - carried;
        double relative = released > 0.0 ? Math.abs(residual) / released : Math.abs(residual);
        if (!Double.isFinite(relative) || relative > p.sedimentTolerance) {
            throw new IllegalStateException(String.format(java.util.Locale.ROOT,
                "sediment ledger does not close: set loose %.6g, laid %.6g, lake fill %.6g, exported %.6g, carried %.6g (relative residual %.3g)",
                released, deposited, lake, exported, carried, relative));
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

    private void applyChunk(ErosionState st, FlowRouting routing, ErosionParameters p, int chunk) {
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
        double lambda = p.depositionLength;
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
                        double top = (double) lakeLevel[id] - fillDepth;
                        double total = 0.0;
                        for (int q = -1; q < 8; q++) {
                            int j = q < 0 ? i : i + off[q];
                            if (q >= 0 && lakeId[j] != id) continue;
                            double room = top - ((double) bed[j] + lakeBedFill[j]);
                            if (room > 0.0) total += room;
                        }
                        if (total > 0.0) {
                            double want = -s * Math.expm1(-d / lakeLength[id]);
                            for (int q = -1; q < 8; q++) {
                                int j = q < 0 ? i : i + off[q];
                                if (q >= 0 && lakeId[j] != id) continue;
                                double room = top - ((double) bed[j] + lakeBedFill[j]);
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
                } else if ((f & NO_DEPOSIT) == 0) {
                    double slope = Math.max(0.0, (double) z[i] - z[r]) / d;
                    double capacity = perCell * area[i] * slope;
                    if (s > capacity && (floors == null || floors[i] == Float.NEGATIVE_INFINITY)) {
                        // At most the raise at which the steeper link to the receiver carries the rest (implicit in the
                        // node's own height): a large river aggrades a little, a small stream at a slope break a lot.
                        double excess = s - capacity;
                        double want = Math.min(excess * d / (d + lambda * Math.sqrt(area[i])), excess / (1.0 + perCell * area[i] / d));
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
            if (s > 0.0) flux[r] += (float) s;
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

}
