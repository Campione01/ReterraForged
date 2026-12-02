package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/**
 * Lakes drain as their rims incise. Every node on a lake's rim (the outlet included) and every lake node gets an incision
 * floor {@code level0 - lakeDrainMax}; the threshold-slope collapse may still undercut it. When any rim node of a lake has
 * dropped below its level, the old lake region is re-flooded locally from its rim. The new surface rises by one float ulp per
 * link ({@code Math.nextUp}) instead of epsilon, so a chain of k nodes rises k ulps (about 3e-5 blocks each), far less than the
 * 0.05-block drop that triggers the update: every region node ends at or below its old value, and rivers graded onto the old
 * lake surface keep a strictly lower receiver. Nodes above the new spill become land; the rest become lakes again or filled
 * basins. With {@code lakeDrainMax = 0} lakes keep their spill level unless a rim collapses.
 * <p>
 * 5b: the re-flood judges lakes on their unfilled bed, exactly as without sediment, so a fill never changes which nodes
 * are lake. Afterwards fill that a lower level would leave less than lakeFillDepth under water, and all fill on nodes that
 * are no longer lake, is washed out: set loose as sediment for the next sediment pass, at the node where it is no longer
 * lake, at the lake's outlet where it still is (it passes on, as the caps' refusals do); so is the share of a re-flooded
 * lake's fill over its caps at the new level ({@link SedimentTransport#capLakes}). Every re-flooded node was lake at the
 * last update, so its depression is judged with the keep margin ({@link ErosionParameters#isLakeKept}): it stays a
 * lake while its depth is at least its class threshold less lakeKeepMargin of it; conditioning judges new ones by isLake.
 */
public final class LakeEvolution {
    private static final float DIRTY_DROP = 0.05f;
    /**
     * An outflow this far above the level is a lifted one (forcing B: the rescale, its pit fill and the step's repair
     * raised the rim above the water); the rescale's own rounding moves a sill by a few ulps only.
     */
    static final float RISE = 1.0e-3f;
    private static final byte IN_REGION = 1;
    private static final byte DONE = 2;
    private static final byte RIM = 3;

    private final Lattice lattice;
    private final float[] fill;
    private final int[] parent;
    private final byte[] mark;
    private final NodeHeap heap = new NodeHeap(1 << 12);
    private int[] region = new int[1024];
    private int[] rim = new int[1024];
    private int[] pit = new int[1024];
    private int[] comp = new int[1024];
    private LakeShape.Scratch shapeScratch;

    public LakeEvolution(Lattice lattice) {
        this.lattice = lattice;
        int n = lattice.size;
        fill = new float[n];
        parent = new int[n];
        mark = new byte[n];
    }

    /** Sets the incision floor of every lake node and rim node. Called once after conditioning. */
    public static void initFloors(ErosionState st, ErosionParameters p) {
        if (st.lakeCount == 0) return;
        Lattice lat = st.lattice;
        st.minElevation = new float[lat.size];
        java.util.Arrays.fill(st.minElevation, Float.NEGATIVE_INFINITY);
        for (int i = 0; i < lat.size; i++) {
            int id = st.lakeId[i];
            if (id < 0) continue;
            float floor = (float) (st.lakeLevel[id] - p.lakeDrainMax);
            st.minElevation[i] = Math.max(st.minElevation[i], floor);
            for (int k = 0; k < 8; k++) {
                int j = i + lat.offset[k];
                if (st.active(j) && st.lakeId[j] != id) st.minElevation[j] = Math.max(st.minElevation[j], floor);
            }
        }
    }

    /** Re-floods every lake that has a rim node below its level. Returns the number of such lakes. */
    public int update(ErosionState st, ErosionParameters p) {
        return update(st, p, null);
    }

    int update(ErosionState st, ErosionParameters p, boolean[] footprint) {
        int lakes = st.lakeCount;
        boolean[] dirty = new boolean[lakes];
        int count = 0;
        int n = lattice.size;
        int[] off = lattice.offset;
        int regionSize = 0;
        for (int i = 0; i < n; i++) {
            int id = st.lakeId[i];
            if (id < 0) continue;
            if (!dirty[id]) {
                float threshold = st.lakeLevel[id] - DIRTY_DROP;
                for (int k = 0; k < 8; k++) {
                    int j = i + off[k];
                    if (st.lakeId[j] != id && st.active(j) && st.z[j] < threshold) {
                        dirty[id] = true;
                        count++;
                        break;
                    }
                }
            }
        }
        if (count == 0) return 0;
        for (int i = 0; i < n; i++) {
            int id = st.lakeId[i];
            if (id < 0 || !dirty[id]) continue;
            if (regionSize == region.length) region = java.util.Arrays.copyOf(region, regionSize * 2);
            region[regionSize++] = i;
            if (footprint != null) footprint[i] = true;
        }
        int[] oldId = new int[regionSize];
        for (int q = 0; q < regionSize; q++) {
            int i = region[q];
            oldId[q] = st.lakeId[i];
            mark[i] = IN_REGION;
            st.flags[i] &= ~(NodeFlags.LAKE | NodeFlags.FILLED);
            st.lakeId[i] = -1;
        }
        for (int k = 0; k < lakes; k++) {
            if (!dirty[k]) continue;
            int o = st.lakeOutlet[k];
            if (o >= 0) st.flags[o] &= ~NodeFlags.LAKE_OUTLET;
        }
        int rimSize = flood(st, regionSize);
        classify(st, p, regionSize, oldId, dirty);
        float[] bedFill = st.lakeBedFill;
        if (bedFill != null) {
            float[] bed = st.bed();
            for (int q = 0; q < regionSize; q++) {
                int i = region[q];
                float f = bedFill[i];
                if (f == 0f) continue;
                float keep = 0f;
                boolean lake = (st.flags[i] & NodeFlags.LAKE) != 0;
                if (lake) keep = (float) Math.max(0.0, Math.min(f, (double) st.lakeLevel[st.lakeId[i]] - p.lakeFillDepth - bed[i]));
                if (keep < f) {
                    st.supply[lake ? SedimentTransport.passOn(st, i) : i] += f - keep;
                    bedFill[i] = keep;
                }
            }
            SedimentTransport.capLakes(st, p, region, regionSize);
        }
        st.lakesChanged = true;
        clearFloors(st, regionSize, rimSize);
        for (int q = 0; q < regionSize; q++) mark[region[q]] = 0;
        for (int q = 0; q < rimSize; q++) mark[rim[q]] = 0;
        return count;
    }

    /**
     * Forcing B: re-levels every lake whose water would have to flow up to leave it: its lowest rim node (its sill) stands
     * more than {@link #RISE} above its level, or a rim node more than RISE above the level stands below a lake node next to
     * it (an outflow over the side). A rescale raises a lake level by its outlet's base rise while an exit channel cut
     * through higher ground rises more and dams the outlet, which the rounding-pit fill then lifts over it, and the step's
     * repair lifts outlets again where it re-grades the epsilon chains the pit fill flattened; it also raises every lake
     * node by its own base rise, so a lake's routing surface tilts and its shallow side can spill over a rim node above the
     * water. Each such lake gets the level max(level, sill) and the sill as its outlet, and its routing surface is laid
     * again from the sill over the lake's own nodes (breadth first, each node the next float above the one it is reached
     * from, at least its bed), so it drains over the sill only. It keeps its nodes and its level never falls, so no lake
     * test can turn against it (the star fill of {@link #classify} is for lakes that drain; a lake whose sill lies below its
     * level drains at an update as before). Returns the number of such lakes.
     */
    public int relevel(ErosionState st) {
        return relevel(st, null);
    }

    int relevel(ErosionState st, boolean[] footprint) {
        lastDropped = 0;
        lastNoOps = 0;
        int lakes = st.lakeCount;
        if (lakes == 0) return 0;
        lastDropped = dropAboveLevel(st, footprint);
        float[] sill = new float[lakes];
        int[] sillNode = new int[lakes];
        java.util.Arrays.fill(sill, Float.POSITIVE_INFINITY);
        java.util.Arrays.fill(sillNode, -1);
        boolean[] dirty = new boolean[lakes];
        int count = 0;
        int n = lattice.size;
        int[] off = lattice.offset;
        float[] z = st.z;
        for (int i = 0; i < n; i++) {
            int id = st.lakeId[i];
            if (id < 0) continue;
            float zi = z[i];
            float above = st.lakeLevel[id] + RISE;
            for (int k = 0; k < 8; k++) {
                int j = i + off[k];
                if (st.lakeId[j] == id || st.wall(j)) continue;
                float zj = z[j];
                if (zj < sill[id] || (zj == sill[id] && j < sillNode[id])) {
                    sill[id] = zj;
                    sillNode[id] = j;
                }
                if (!dirty[id] && zj > above && zj < zi) {
                    dirty[id] = true;
                    count++;
                }
            }
        }
        for (int k = 0; k < lakes; k++) {
            float level = st.lakeLevel[k];
            if (dirty[k] || Float.isNaN(level) || sillNode[k] < 0 || !(sill[k] > level + RISE)) continue;
            dirty[k] = true;
            count++;
        }
        if (count == 0) return 0;
        if (footprint != null) {
            for (int i = 0; i < n; i++) {
                int id = st.lakeId[i];
                if (id >= 0 && dirty[id] && sillNode[id] >= 0) footprint[i] = true;
            }
        }
        float[] bed = st.bed();
        for (int k = 0; k < lakes; k++) {
            if (!dirty[k] || sillNode[k] < 0) continue;
            float level = Math.max(st.lakeLevel[k], sill[k]);
            int o = st.lakeOutlet[k];
            if (o >= 0) st.flags[o] &= ~NodeFlags.LAKE_OUTLET;
            int s = sillNode[k];
            boolean same = level == st.lakeLevel[k] && s == o;
            st.lakeLevel[k] = level;
            st.lakeOutlet[k] = s;
            if (st.active(s)) st.flags[s] |= NodeFlags.LAKE_OUTLET;
            int head = 0;
            int tail = 0;
            for (int d = 0; d < 8; d++) {
                int j = s + off[d];
                if (j < 0 || j >= n || st.lakeId[j] != k || mark[j] != 0) continue;
                mark[j] = DONE;
                float v = Math.nextUp(level);
                same &= Float.floatToRawIntBits(z[j]) == Float.floatToRawIntBits(v);
                z[j] = v;
                if (tail == comp.length) comp = java.util.Arrays.copyOf(comp, tail * 2);
                comp[tail++] = j;
            }
            while (head < tail) {
                int c = comp[head++];
                float raised = Math.nextUp(z[c]);
                for (int d = 0; d < 8; d++) {
                    int j = c + off[d];
                    if (st.lakeId[j] != k || mark[j] != 0) continue;
                    mark[j] = DONE;
                    same &= Float.floatToRawIntBits(z[j]) == Float.floatToRawIntBits(raised);
                    z[j] = raised;
                    if (tail == comp.length) comp = java.util.Arrays.copyOf(comp, tail * 2);
                    comp[tail++] = j;
                }
            }
            for (int t = 0; t < tail; t++) mark[comp[t]] = 0;
            if (same) lastNoOps++;
        }
        // 5b: levels rose; the sediment pass measures volumes and caps again (no fill to cut back: levels only rise).
        st.lakesChanged = true;
        return count;
    }

    /** Lake nodes the last {@link #relevel} took out of their lake (bed above the level), and its re-levellings that changed nothing. */
    public int lastDropped;
    public int lastNoOps;

    /**
     * Forcing B, additive form: a rescale lifts each lake node with its own base and the level with its outlet's, so a
     * shallow node with a higher base can end with its bed above the water. Such a node leaves the lake at its bed (the
     * ground it had as lake bed), so no lake node stands above its level; the pit fill that follows re-levelling restores
     * descent around it. Returns the number of nodes taken out.
     */
    static int dropAboveLevel(ErosionState st) {
        return dropAboveLevel(st, null);
    }

    private static int dropAboveLevel(ErosionState st, boolean[] footprint) {
        float[] bed = st.bed();
        int dropped = 0;
        for (int i = 0; i < lattice(st).size; i++) {
            int id = st.lakeId[i];
            if (id < 0 || !(bed[i] > st.lakeLevel[id])) continue;
            if (footprint != null) footprint[i] = true;
            st.flags[i] &= ~NodeFlags.LAKE;
            st.lakeId[i] = -1;
            st.z[i] = bed[i];
            // 5b: such a node holds no bed fill (the rescale cut every fill to level - lakeFillDepth - bed before this).
            dropped++;
        }
        if (dropped > 0) st.lakesChanged = true;
        return dropped;
    }

    private static Lattice lattice(ErosionState st) {
        return st.lattice;
    }

    /** Priority-Flood over the region from its rim with ulp increments. Returns the rim size. */
    private int flood(ErosionState st, int regionSize) {
        float[] z = st.z;
        float[] z0 = st.bed();
        int[] off = lattice.offset;
        int rimSize = 0;
        for (int q = 0; q < regionSize; q++) {
            int i = region[q];
            for (int k = 0; k < 8; k++) {
                int j = i + off[k];
                if (mark[j] != 0) continue;
                mark[j] = RIM;
                if (rimSize == rim.length) rim = java.util.Arrays.copyOf(rim, rimSize * 2);
                rim[rimSize++] = j;
                fill[j] = z[j];
                heap.push(z[j], j);
            }
        }
        if (pit.length < regionSize) pit = new int[regionSize];
        int pitHead = 0;
        int pitTail = 0;
        while (pitHead < pitTail || !heap.isEmpty()) {
            int c = pitHead < pitTail ? pit[pitHead++] : heap.pop();
            float level = fill[c];
            float raised = Math.nextUp(z[c]);
            for (int k = 0; k < 8; k++) {
                int j = c + off[k];
                if (mark[j] != IN_REGION) continue;
                mark[j] = DONE;
                parent[j] = c;
                z[j] = Math.max(z0[j], raised);
                if (z0[j] <= level) {
                    fill[j] = level;
                    pit[pitTail++] = j;
                } else {
                    fill[j] = z0[j];
                    heap.push(z0[j], j);
                }
            }
        }
        return rimSize;
    }

    private void classify(ErosionState st, ErosionParameters p, int regionSize, int[] oldId, boolean[] dirty) {
        float[] z0 = st.bed();
        byte[] flags = st.flags;
        int[] off = lattice.offset;
        double cellArea = lattice.cellArea();
        boolean[] reused = new boolean[dirty.length];
        if (comp.length < regionSize) comp = new int[regionSize];
        for (int q = 0; q < regionSize; q++) {
            int s = region[q];
            if (!(fill[s] > z0[s]) || st.lakeId[s] != -1 || (flags[s] & NodeFlags.FILLED) != 0) continue;
            float level = fill[s];
            int head = 0;
            int tail = 0;
            comp[tail++] = s;
            st.lakeId[s] = Integer.MAX_VALUE;
            double maxDepth = 0.0;
            while (head < tail) {
                int c = comp[head++];
                maxDepth = Math.max(maxDepth, level - z0[c]);
                for (int k = 0; k < 8; k++) {
                    int j = c + off[k];
                    if (mark[j] != DONE || st.lakeId[j] != -1 || (flags[j] & NodeFlags.FILLED) != 0) continue;
                    if (!(fill[j] > z0[j]) || fill[j] != level) continue;
                    st.lakeId[j] = Integer.MAX_VALUE;
                    comp[tail++] = j;
                }
            }
            // Every node of the region was lake at the last update: the keep margin holds its status (5b).
            boolean lake = p.isLakeKept(maxDepth, tail, cellArea);
            if (lake && p.lakeMaxArms > 0 && arms(st, tail, level) > p.lakeMaxArms) {
                if (tail * cellArea <= p.starFillMaxArea) {
                    lake = false;
                } else {
                    int kept = trimArms(st, p, tail, level);
                    for (int t = kept; t < tail; t++) {
                        flags[comp[t]] |= NodeFlags.FILLED;
                        st.lakeId[comp[t]] = -1;
                    }
                    tail = kept;
                    double keptDepth = 0.0;
                    for (int t = 0; t < tail; t++) keptDepth = Math.max(keptDepth, level - z0[comp[t]]);
                    lake = p.isLakeKept(keptDepth, tail, cellArea);
                }
            }
            if (lake) {
                int previous = oldId[q];
                int id;
                if (!reused[previous]) {
                    reused[previous] = true;
                    id = previous;
                    st.lakeLevel[id] = level;
                } else {
                    id = st.addLake(level, -1);
                }
                int outlet = comp[0];
                while (outlet >= 0 && mark[outlet] == DONE && st.lakeId[outlet] == Integer.MAX_VALUE) outlet = parent[outlet];
                st.lakeOutlet[id] = outlet;
                if (outlet >= 0 && st.active(outlet)) flags[outlet] |= NodeFlags.LAKE_OUTLET;
                for (int t = 0; t < tail; t++) {
                    flags[comp[t]] |= NodeFlags.LAKE;
                    st.lakeId[comp[t]] = id;
                }
            } else {
                for (int t = 0; t < tail; t++) {
                    flags[comp[t]] |= NodeFlags.FILLED;
                    st.lakeId[comp[t]] = -1;
                }
            }
        }
        for (int k = 0; k < dirty.length; k++) {
            if (dirty[k] && !reused[k]) {
                st.lakeLevel[k] = Float.NaN;
                st.lakeOutlet[k] = -1;
            }
        }
    }

    /**
     * Arms (as {@link LakeShape} counts them, check 9) of the lake being classified: comp[0 .. size) marked
     * Integer.MAX_VALUE in lakeId. Conditioning reshapes the lakes it finds; a star that appears later (rim drainage) is
     * handled here: up to starFillMaxArea it becomes a filled basin, a larger one loses its shallowest arms ({@link #trimArms})
     * because filling it whole would leave a wide flat disc over a deep basin.
     */
    private int arms(ErosionState st, int size, float level) {
        float[] bed = st.bed();
        int deepest = comp[0];
        for (int t = 1; t < size; t++) if (bed[comp[t]] < bed[deepest]) deepest = comp[t];
        if (shapeScratch == null) shapeScratch = new LakeShape.Scratch(lattice.size);
        return LakeShape.measure(lattice, bed, deepest, level, st.lakeId, Integer.MAX_VALUE, shapeScratch).arms;
    }

    /**
     * Removes arms of the lake comp[0 .. size), shallowest first (deepest node below the level, then size), until at most
     * lakeMaxArms remain, with arms defined as in {@link LakeShape} (connected parts farther than half the maximum geodesic
     * distance from the deepest node), measured again after every removal. A deep side basin is kept; filled arms are the
     * shallow fringes. Removed nodes get lakeId -1 and are moved behind the kept ones; returns the kept count.
     */
    private int trimArms(ErosionState st, ErosionParameters p, int size, float level) {
        float[] bed = st.bed();
        int[] off = lattice.offset;
        LakeShape.Scratch s = shapeScratch;
        int[] queue = s.queue;
        int[] distance = s.distance;
        int[] visited = s.visited;
        int kept = size;
        while (kept > 0) {
            int deepest = comp[0];
            for (int t = 1; t < kept; t++) if (bed[comp[t]] < bed[deepest]) deepest = comp[t];
            int grown = ++s.stamp;
            int head = 0;
            int tail = 0;
            queue[tail++] = deepest;
            visited[deepest] = grown;
            distance[deepest] = 0;
            int maxDistance = 0;
            while (head < tail) {
                int c = queue[head++];
                maxDistance = Math.max(maxDistance, distance[c]);
                for (int k = 0; k < 8; k++) {
                    int j = c + off[k];
                    if (st.lakeId[j] != Integer.MAX_VALUE || !(bed[j] < level) || visited[j] == grown) continue;
                    visited[j] = grown;
                    distance[j] = distance[c] + 1;
                    queue[tail++] = j;
                }
            }
            int threshold = Math.max(2, maxDistance / 2);
            int reached = tail;
            int[] nodes = java.util.Arrays.copyOf(queue, reached);
            java.util.List<int[]> arms = new java.util.ArrayList<>();
            int counted = ++s.stamp;
            for (int q = 0; q < reached; q++) {
                int start = nodes[q];
                if (distance[start] <= threshold || visited[start] == counted) continue;
                head = 0;
                tail = 0;
                queue[tail++] = start;
                visited[start] = counted;
                while (head < tail) {
                    int c = queue[head++];
                    for (int k = 0; k < 8; k++) {
                        int j = c + off[k];
                        if (visited[j] != grown || distance[j] <= threshold) continue;
                        visited[j] = counted;
                        queue[tail++] = j;
                    }
                }
                arms.add(java.util.Arrays.copyOf(queue, tail));
            }
            if (arms.size() <= p.lakeMaxArms) break;
            arms.sort((a, b) -> {
                float da = level - minBed(bed, a);
                float db = level - minBed(bed, b);
                if (da != db) return Float.compare(da, db);
                return a.length != b.length ? Integer.compare(a.length, b.length) : Integer.compare(a[0], b[0]);
            });
            for (int a = 0; a < arms.size() - p.lakeMaxArms; a++) for (int node : arms.get(a)) st.lakeId[node] = -1;
            int w = 0;
            for (int t = 0; t < kept; t++) {
                if (st.lakeId[comp[t]] == Integer.MAX_VALUE) {
                    int keep = comp[t];
                    comp[t] = comp[w];
                    comp[w++] = keep;
                }
            }
            kept = w;
        }
        return kept;
    }

    private static float minBed(float[] bed, int[] nodes) {
        float m = Float.POSITIVE_INFINITY;
        for (int i : nodes) m = Math.min(m, bed[i]);
        return m;
    }

    /** Floors only protect lakes that still exist: in the re-flooded region and its rim keep them next to lakes only. */
    private void clearFloors(ErosionState st, int regionSize, int rimSize) {
        float[] floor = st.minElevation;
        if (floor == null) return;
        int[] off = lattice.offset;
        for (int pass = 0; pass < 2; pass++) {
            int size = pass == 0 ? regionSize : rimSize;
            int[] nodes = pass == 0 ? region : rim;
            for (int q = 0; q < size; q++) {
                int i = nodes[q];
                if (st.lakeId[i] >= 0 || !st.active(i)) continue;
                boolean nearLake = false;
                for (int k = 0; k < 8 && !nearLake; k++) nearLake = st.lakeId[i + off[k]] >= 0;
                if (!nearLake) floor[i] = Float.NEGATIVE_INFINITY;
            }
        }
    }
}
