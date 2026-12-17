package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/**
 * Stage 0. Priority-Flood with epsilon (Barnes, Lehman, Mulla 2014; plain FIFO inside depressions) from the base-level nodes.
 * Depressions of the pure fill surface become lakes (deep and large) or filled basins (all others). Afterwards every active
 * node has a strictly lower neighbour on {@code z}: its flood parent. The same pass re-conditions a running solve when lakes
 * have drained: the input surface is then the working elevation with lake beds restored.
 */
public final class HydrologicalConditioner {
    public static final class Report {
        public int depressions;
        public int lakes;
        public int lakeNodes;
        public int filledBasins;
        public int filledNodes;
        public double maxFillDepth;
        public int breaches;
        public int breachedNodes;
        public int reshapedLakes;
        public int drainedLakes;
    }

    private HydrologicalConditioner() {
    }

    /**
     * A breach longer than breachMaxLength (up to this factor) is allowed when it cuts no deeper than lakeMinDepth: such a
     * basin could never hold a lake, and draining it beats filling it into a flat plug.
     */
    static final int SHALLOW_LENGTH_FACTOR = 8;

    public static Report condition(ErosionState st, ErosionParameters p) {
        return condition(st, p, SolveControl.NONE);
    }

    /** Conditioning with a cancellation check about every 65,000 flooded nodes. */
    public static Report condition(ErosionState st, ErosionParameters p, SolveControl control) {
        float[] surface = st.initialSurface != null ? st.initialSurface : st.z0;
        boolean breach = p.breachMaxDepth > 0.0;
        Report report = condition(st, p, surface, breach, null, control);
        if (!breach || p.lakeMaxArms <= 0 || st.lakeCount == 0) return report;
        LakeShaping.Result shaping = LakeShaping.allowances(st, p, surface);
        if (shaping.allowance == null) return report;
        // Second flood: breaches that start inside a star-shaped lake may cut down to its compact level.
        for (int i = 0; i < st.lattice.size; i++) {
            st.flags[i] &= ~(NodeFlags.LAKE | NodeFlags.LAKE_OUTLET | NodeFlags.FILLED | NodeFlags.BREACHED);
            st.lakeId[i] = -1;
        }
        control.check();
        Report second = condition(st, p, surface, true, shaping.allowance, control);
        second.reshapedLakes = shaping.reshaped;
        second.drainedLakes = shaping.drained;
        return second;
    }

    public static Report condition(ErosionState st, ErosionParameters p, float[] surface) {
        return condition(st, p, surface, false, null);
    }

    /**
     * Floods {@code surface} (z0 at the start, or the working surface with lake beds restored) and writes the epsilon routing
     * surface into {@code st.z}. LAKE, LAKE_OUTLET and lake ids must be cleared by the caller before re-conditioning.
     */
    public static Report condition(ErosionState st, ErosionParameters p, float[] surface, boolean breach, float[] allowance) {
        return condition(st, p, surface, breach, allowance, SolveControl.NONE);
    }

    public static Report condition(ErosionState st, ErosionParameters p, float[] surface, boolean breach, float[] allowance,
                                   SolveControl control) {
        Lattice lat = st.lattice;
        int n = lat.size;
        int w = lat.width;
        int h = lat.height;
        float eps = p.epsilon;
        float[] z = st.z;
        byte[] flags = st.flags;

        float[] fill = new float[n];
        int[] parent = new int[n];
        byte[] closed = new byte[n];
        int[] pitQueue = new int[n];
        int pitHead = 0;
        int pitTail = 0;
        NodeHeap heap = new NodeHeap(1 << 16);
        int breaches = 0;
        int breachedNodes = 0;

        for (int i = 0; i < n; i++) {
            parent[i] = -1;
            if ((flags[i] & NodeFlags.BASE) == 0) continue;
            if (p.epochFlow && st.terminal(i) == Round6Contracts.Terminal.NONE) continue;
            int x = i % w;
            int zz = i / w;
            boolean touchesActive = false;
            for (int k = 0; k < 8 && !touchesActive; k++) {
                int nx = x + Lattice.DX[k];
                int nz = zz + Lattice.DZ[k];
                if (nx < 0 || nz < 0 || nx >= w || nz >= h) continue;
                touchesActive = (flags[nz * w + nx] & NodeFlags.BASE) == 0;
            }
            if (touchesActive) {
                closed[i] = 1;
                fill[i] = z[i];
                heap.push(z[i], i);
            }
        }

        // The processing order and the pit test use the pure fill level; the epsilon surface is derived from the parent only.
        // Keying on the raised surface would let the FIFO run ahead of the priority order and swallow nodes up to
        // (chain length * epsilon) above the true spill level.
        int visited = 0;
        while (pitHead < pitTail || !heap.isEmpty()) {
            if ((++visited & 0xFFFF) == 0) control.check();
            int c = pitHead < pitTail ? pitQueue[pitHead++] : heap.pop();
            int cx = c % w;
            int cz = c / w;
            for (int k = 0; k < 8; k++) {
                int nx = cx + Lattice.DX[k];
                int nz = cz + Lattice.DZ[k];
                if (nx < 0 || nz < 0 || nx >= w || nz >= h) continue;
                int j = nz * w + nx;
                if (closed[j] != 0 || (flags[j] & NodeFlags.BASE) != 0) continue;
                closed[j] = 1;
                parent[j] = c;
                float sj = surface[j];
                // fill[c] and z[c] are read here, not before the loop: a breach through c lowers both.
                float level = fill[c];
                if (sj <= level) {
                    double maxDepth = p.breachMaxDepth;
                    int maxLength = p.breachMaxLength;
                    boolean shaping = allowance != null && allowance[j] > 0f;
                    if (shaping) {
                        maxDepth = Math.max(maxDepth, allowance[j]);
                        maxLength = 4 * maxLength;
                    }
                    // A sink of a star-shaped lake may breach even from a filled cell: such basins are often entered through a
                    // small filled depression on their rim, which would otherwise pass its fill on to the whole basin.
                    int cut = breach && (level <= surface[c] || shaping)
                        ? breach(c, sj, z, fill, surface, parent, flags, eps, maxDepth, maxLength, !shaping, p.lakeMinDepth,
                            st.epochWriteMask) : -1;
                    if (cut >= 0) {
                        breaches++;
                        breachedNodes += cut;
                        z[j] = sj;
                        fill[j] = sj;
                        heap.push(sj, j);
                    } else {
                        gradeToParent(st, j, sj, z[c], eps);
                        fill[j] = level;
                        pitQueue[pitTail++] = j;
                    }
                } else {
                    gradeToParent(st, j, sj, z[c], eps);
                    fill[j] = sj;
                    heap.push(sj, j);
                }
            }
        }

        Report report = classifyDepressions(st, p, surface, fill, parent);
        report.breaches = breaches;
        report.breachedNodes = breachedNodes;
        return report;
    }

    private static void gradeToParent(ErosionState st, int node, float ground, float lower, float epsilon) {
        float grade = Math.max(ground, lower + epsilon);
        if (st.epochWriteMask != null && Float.floatToRawIntBits(grade) != Float.floatToRawIntBits(ground)) {
            st.admitDrainageWrite(node);
        }
        st.z[node] = grade;
    }

    /**
     * Breach-before-fill (after Lindsay 2016): node j at {@code sj} is not above node c, so instead of filling j, cut the flood
     * path from c toward the outlet: it ends at the first node already below the minimal (epsilon-step) cut, and the cut
     * grades linearly from sj down to that node, so a breach is a sloping channel and not a flat canal. Linear lies below
     * the epsilon chain, so the path stays strictly descending. Accepted only if no node is cut deeper than breachMaxDepth
     * and at most breachMaxLength nodes are cut; base nodes are never lowered. Returns the number of cut nodes, or -1 when
     * the depression must be filled instead.
     */
    private static int breach(int c, float sj, float[] z, float[] fill, float[] surface, int[] parent, byte[] flags,
                              float eps, double maxDepth, int maxLength, boolean linear, double shallowCut, EpochWriteMask mask) {
        float t = sj - eps;
        int u = c;
        int len = 0;
        double deepest = 0.0;
        while (u >= 0 && z[u] >= t) {
            if ((flags[u] & NodeFlags.BASE) != 0) return -1;
            deepest = Math.max(deepest, surface[u] - t);
            // A long breach is accepted while its cut stays shallow: a river crossing a flat plain to lower ground, not a gorge.
            if (++len > maxLength && (len > SHALLOW_LENGTH_FACTOR * maxLength || deepest > shallowCut)) return -1;
            t -= eps;
            u = parent[u];
        }
        if (u < 0) return -1;
        if (!linear || len > maxLength) return cutMinimal(c, sj, z, fill, surface, parent, flags, eps, maxDepth, len, mask);
        double end = z[u];
        double step = (sj - end) / (len + 1);
        u = c;
        for (int k = 0; k < len; k++) {
            if (surface[u] - (sj - (k + 1) * step) > maxDepth) return -1;
            u = parent[u];
        }
        u = c;
        for (int k = 0; k < len; k++) {
            float cut = (float) (sj - (k + 1) * step);
            if (cut < z[u]) {
                if (mask != null) mask.admitDrainage(u);
                z[u] = cut;
            }
            fill[u] = z[u];
            flags[u] |= NodeFlags.BREACHED;
            u = parent[u];
        }
        return len;
    }

    /**
     * 5e: the linear grade of {@link #breach} on an explicit path: path[0 .. len) graded from {@code start} toward
     * {@code end} in len + 1 equal steps, each node only lowered (the same arithmetic as the breach).
     */
    static void gradeLinear(float[] z, int[] path, int len, float start, double end) {
        double step = (start - end) / (len + 1);
        for (int k = 0; k < len; k++) {
            float cut = (float) (start - (k + 1) * step);
            int u = path[k];
            if (cut < z[u]) z[u] = cut;
        }
    }

    /** 5e: the deepest cut {@link #gradeLinear} would make. */
    static double gradeDepth(float[] z, int[] path, int len, float start, double end) {
        double step = (start - end) / (len + 1);
        double deepest = 0.0;
        for (int k = 0; k < len; k++) {
            float cut = (float) (start - (k + 1) * step);
            deepest = Math.max(deepest, (double) z[path[k]] - cut);
        }
        return deepest;
    }

    /**
     * The shallowest valid breach: each node on the path just below the previous one (epsilon steps), kept where the terrain
     * is already lower. Used when a star-shaped lake is lowered: the path from its core to beyond the sill can be long, and a
     * straight grade would cut far below the valley floor in its upper part.
     */
    private static int cutMinimal(int c, float sj, float[] z, float[] fill, float[] surface, int[] parent, byte[] flags,
                                  float eps, double maxDepth, int len, EpochWriteMask mask) {
        float t = sj - eps;
        int u = c;
        for (int k = 0; k < len; k++) {
            if (surface[u] - t > maxDepth) return -1;
            t -= eps;
            u = parent[u];
        }
        t = sj - eps;
        u = c;
        for (int k = 0; k < len; k++) {
            if (t < z[u]) {
                if (mask != null) mask.admitDrainage(u);
                z[u] = t;
            }
            fill[u] = z[u];
            flags[u] |= NodeFlags.BREACHED;
            t -= eps;
            u = parent[u];
        }
        return len;
    }

    private static boolean depression(ErosionState st, float[] surface, float[] fill, int i) {
        return (st.flags[i] & NodeFlags.BASE) == 0 && fill[i] > surface[i];
    }

    private static Report classifyDepressions(ErosionState st, ErosionParameters p, float[] surface, float[] fill, int[] parent) {
        Lattice lat = st.lattice;
        int n = lat.size;
        int[] component = new int[n];
        java.util.Arrays.fill(component, -1);
        int[] queue = new int[n];
        Report report = new Report();
        double cellArea = lat.cellArea();
        float[] levels = new float[64];
        int[] outlets = new int[64];
        int lakeCount = 0;

        for (int start = 0; start < n; start++) {
            if (component[start] >= 0 || !depression(st, surface, fill, start)) continue;
            int id = report.depressions++;
            float level = fill[start];
            int head = 0;
            int tail = 0;
            queue[tail++] = start;
            component[start] = id;
            double maxDepth = 0.0;
            while (head < tail) {
                int c = queue[head++];
                maxDepth = Math.max(maxDepth, level - surface[c]);
                for (int k = 0; k < 8; k++) {
                    int j = c + lat.offset[k];
                    if (component[j] >= 0 || !depression(st, surface, fill, j) || fill[j] != level) continue;
                    component[j] = id;
                    queue[tail++] = j;
                }
            }
            report.maxFillDepth = Math.max(report.maxFillDepth, maxDepth);
            boolean lake = p.isLake(maxDepth, tail, cellArea);
            if (lake) {
                int outlet = start;
                while (outlet >= 0 && (p.epochFlow ? component[outlet] == id : depression(st, surface, fill, outlet))) {
                    outlet = parent[outlet];
                }
                if (lakeCount == levels.length) {
                    levels = java.util.Arrays.copyOf(levels, lakeCount * 2);
                    outlets = java.util.Arrays.copyOf(outlets, lakeCount * 2);
                }
                levels[lakeCount] = level;
                outlets[lakeCount] = outlet;
                for (int q = 0; q < tail; q++) {
                    int c = queue[q];
                    st.flags[c] |= NodeFlags.LAKE;
                    st.lakeId[c] = lakeCount;
                }
                if (outlet >= 0 && st.active(outlet)) st.flags[outlet] |= NodeFlags.LAKE_OUTLET;
                lakeCount++;
                report.lakes++;
                report.lakeNodes += tail;
            } else {
                for (int q = 0; q < tail; q++) st.flags[queue[q]] |= NodeFlags.FILLED;
                report.filledBasins++;
                report.filledNodes += tail;
            }
        }
        st.lakeCount = lakeCount;
        st.lakeLevel = java.util.Arrays.copyOf(levels, lakeCount);
        st.lakeOutlet = java.util.Arrays.copyOf(outlets, lakeCount);
        return report;
    }
}
