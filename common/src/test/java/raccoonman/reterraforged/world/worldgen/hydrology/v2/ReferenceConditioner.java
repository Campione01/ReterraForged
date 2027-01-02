package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/** The single-heap flood that {@link HydrologicalConditioner} replaced, kept as the reference of its parity test. */
final class ReferenceConditioner {
    private ReferenceConditioner() {
    }

    static final int SHALLOW_LENGTH_FACTOR = 8;

    static HydrologicalConditioner.Report condition(ErosionState st, ErosionParameters p) {
        return condition(st, p, SolveControl.NONE);
    }

    static HydrologicalConditioner.Report condition(ErosionState st, ErosionParameters p, SolveControl control) {
        float[] surface = st.initialSurface != null ? st.initialSurface : st.z0;
        boolean breach = p.breachMaxDepth > 0.0;
        HydrologicalConditioner.Report report = condition(st, p, surface, breach, null, control);
        if (!breach || p.lakeMaxArms <= 0 || st.lakeCount == 0) return report;
        var shaped = new HydrologicalConditioner.Report();
        float[] allowance = allowances(st, p, surface, shaped);
        if (allowance == null) return report;
        // Second flood: breaches that start inside a star-shaped lake may cut down to its compact level.
        for (int i = 0; i < st.lattice.size; i++) {
            st.flags[i] &= ~(NodeFlags.LAKE | NodeFlags.LAKE_OUTLET | NodeFlags.FILLED | NodeFlags.BREACHED);
            st.lakeId.set(i, -1);
        }
        control.check();
        HydrologicalConditioner.Report second = condition(st, p, surface, true, allowance, control);
        second.reshapedLakes = shaped.reshapedLakes;
        second.drainedLakes = shaped.drainedLakes;
        return second;
    }

    static HydrologicalConditioner.Report condition(ErosionState st, ErosionParameters p, float[] surface) {
        return condition(st, p, surface, false, null);
    }

    static HydrologicalConditioner.Report condition(ErosionState st, ErosionParameters p, float[] surface, boolean breach, float[] allowance) {
        return condition(st, p, surface, breach, allowance, SolveControl.NONE);
    }

    static HydrologicalConditioner.Report condition(ErosionState st, ErosionParameters p, float[] surface, boolean breach, float[] allowance,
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
        var crossed = new java.util.BitSet();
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
                            st.epochWriteMask, crossed) : -1;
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

        if (!crossed.isEmpty()) settle(st, p, surface, fill, parent, crossed);
        HydrologicalConditioner.Report report = classifyDepressions(st, p, surface, fill, parent);
        report.breaches = breaches;
        report.breachedNodes = breachedNodes;
        return report;
    }

    // Independent component walk. Put every real rim node in the heap and flood each cut basin by itself.
    private static void settle(ErosionState st, ErosionParameters p, float[] surface, float[] fill, int[] parent, java.util.BitSet crossed) {
        int[] offsets = st.lattice.offset;
        boolean[] done = new boolean[fill.length], open = new boolean[fill.length];
        int[] nodes = new int[fill.length];
        for (int start = 0; start < fill.length; start++) {
            if (done[start] || !depression(st, surface, fill, start)) continue;
            boolean cut = false;
            var heap = new NodeHeap(16);
            int count = 1;
            nodes[0] = start;
            done[start] = true;
            for (int k = 0; k < count; k++) {
                int i = nodes[k];
                for (int offset : offsets) {
                    int j = i + offset;
                    if (crossed.get(j) && fill[j] < fill[i]) cut = true;
                    if (done[j] || st.wall(j)) continue;
                    if (depression(st, surface, fill, j)) {
                        nodes[count++] = j;
                        done[j] = true;
                    } else if (st.active(j) || !p.epochFlow || st.terminal(j) != Round6Contracts.Terminal.NONE) {
                        heap.push(st.z[j], j);
                    }
                }
            }
            if (!cut) continue;
            for (int k = 0; k < count; k++) open[nodes[k]] = true;
            while (!heap.isEmpty()) {
                float stage = heap.firstKey();
                int n = 1;
                nodes[0] = heap.pop();
                for (int k = 0; k < n; k++) {
                    int i = nodes[k];
                    for (int offset : offsets) {
                        int j = i + offset;
                        if (j < 0 || j >= open.length || !open[j]) continue;
                        open[j] = false;
                        parent[j] = i;
                        st.z[j] = Math.min(st.z[j], Math.max(surface[j], Math.nextUp(st.z[i])));
                        fill[j] = Math.max(stage, surface[j]);
                        if (surface[j] > stage) heap.push(surface[j], j);
                        else nodes[n++] = j;
                    }
                }
            }
        }
    }

    private static void gradeToParent(ErosionState st, int node, float ground, float lower, float epsilon) {
        float grade = Math.max(ground, lower + epsilon);
        if (st.epochWriteMask != null && Float.floatToRawIntBits(grade) != Float.floatToRawIntBits(ground)) {
            st.admitDrainageWrite(node);
        }
        st.z[node] = grade;
    }

    private static int breach(int c, float sj, float[] z, float[] fill, float[] surface, int[] parent, byte[] flags,
                              float eps, double maxDepth, int maxLength, boolean linear, double shallowCut, EpochWriteMask mask, java.util.BitSet crossed) {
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
        if (!linear || len > maxLength) return cutMinimal(c, sj, z, fill, surface, parent, flags, eps, maxDepth, len, mask, crossed);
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
                crossed.set(u);
                if (mask != null) mask.admitDrainage(u);
                z[u] = cut;
            }
            fill[u] = z[u];
            flags[u] |= NodeFlags.BREACHED;
            u = parent[u];
        }
        return len;
    }

    private static int cutMinimal(int c, float sj, float[] z, float[] fill, float[] surface, int[] parent, byte[] flags,
                                  float eps, double maxDepth, int len, EpochWriteMask mask, java.util.BitSet crossed) {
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
                crossed.set(u);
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

    private static HydrologicalConditioner.Report classifyDepressions(ErosionState st, ErosionParameters p, float[] surface, float[] fill, int[] parent) {
        Lattice lat = st.lattice;
        int n = lat.size;
        int[] component = new int[n];
        java.util.Arrays.fill(component, -1);
        int[] queue = new int[n];
        HydrologicalConditioner.Report report = new HydrologicalConditioner.Report();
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
                    st.lakeId.set(c, lakeCount);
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

    /** Breach allowances per node (0 where none) for many-armed lakes, or null when there are none. The counts go to {@code report}. */
    private static float[] allowances(ErosionState st, ErosionParameters p, float[] bed, HydrologicalConditioner.Report report) {
        Lattice lat = st.lattice;
        int n = lat.size;
        int lakes = st.lakeCount;
        int[] count = new int[lakes];
        int[] pit = new int[lakes];
        java.util.Arrays.fill(pit, -1);
        for (int i = 0; i < n; i++) {
            int id = st.lakeId.get(i);
            if (id < 0) continue;
            count[id]++;
            if (pit[id] < 0 || bed[i] < bed[pit[id]]) pit[id] = i;
        }
        LakeShape.Scratch scratch = new LakeShape.Scratch(n);
        float[] depthAllowance = new float[lakes];
        for (int k = 0; k < lakes; k++) {
            if (count[k] == 0 || pit[k] < 0) continue;
            float level = st.lakeLevel[k];
            LakeShape s = LakeShape.measure(lat, node -> bed[node], pit[k], level, st.lakeId::get, k, scratch);
            if (s.shapingArms <= p.lakeMaxArms) continue;
            float pitBed = bed[pit[k]];
            float shapedLevel = Float.NaN;
            for (float l = level - 1f; l > pitBed + 0.5f; l -= 1f) {
                if (LakeShape.measure(lat, node -> bed[node], pit[k], l, st.lakeId::get, k, scratch).shapingArms <= 2) {
                    shapedLevel = l;
                    break;
                }
            }
            // The level already reflects a breach of up to breachMaxDepth at the sill; lowering it further by D needs a cut of
            // about breachMaxDepth + D there; twice the breach depth leaves room for sills the first pass cut with a straight grade.
            double base = 2.0 * p.breachMaxDepth;
            if (Float.isNaN(shapedLevel) || shapedLevel - pitBed < p.lakeMinDepth * 0.5) {
                depthAllowance[k] = (float) (base + level - pitBed + 2f);
                report.drainedLakes++;
            } else {
                depthAllowance[k] = (float) (base + level - shapedLevel);
                report.reshapedLakes++;
            }
        }
        if (report.reshapedLakes + report.drainedLakes == 0) return null;
        float[] allowance = new float[n];
        for (int i = 0; i < n; i++) {
            int id = st.lakeId.get(i);
            if (id >= 0) allowance[i] = depthAllowance[id];
        }
        return allowance;
    }
}
