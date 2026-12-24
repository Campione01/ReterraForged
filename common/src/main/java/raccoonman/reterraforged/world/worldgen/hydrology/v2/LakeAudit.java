package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Per-lake shape audit: area, depth, compactness, arms, straight lattice-aligned shoreline share (check 9). */
public final class LakeAudit {
    public static final class Lake {
        public int id;
        public int nodes;
        public double areaBlocks;
        public double maxDepth;
        public double compactness;
        public int arms;
        public double straightShare;
        public int pit;
        public double centerX;
        public double centerZ;
        public float level;
    }

    private LakeAudit() {
    }

    public static List<Lake> measure(ErosionState st, double originX, double originZ) {
        Lattice lat = st.lattice;
        int n = lat.size;
        int w = lat.width;
        float[] bed = st.bed();
        List<Lake> out = new ArrayList<>();
        int[] count = new int[st.lakeCount];
        int[] pit = new int[st.lakeCount];
        double[] sx = new double[st.lakeCount];
        double[] sz = new double[st.lakeCount];
        int[] minX = new int[st.lakeCount];
        int[] maxX = new int[st.lakeCount];
        int[] minZ = new int[st.lakeCount];
        int[] maxZ = new int[st.lakeCount];
        java.util.Arrays.fill(minX, Integer.MAX_VALUE);
        java.util.Arrays.fill(minZ, Integer.MAX_VALUE);
        java.util.Arrays.fill(maxX, -1);
        java.util.Arrays.fill(maxZ, -1);
        java.util.Arrays.fill(pit, -1);
        for (int i = 0; i < n; i++) {
            int id = st.lakeId.get(i);
            if (id < 0) continue;
            count[id]++;
            sx[id] += i % w;
            sz[id] += i / w;
            minX[id] = Math.min(minX[id], i % w);
            maxX[id] = Math.max(maxX[id], i % w);
            minZ[id] = Math.min(minZ[id], i / w);
            maxZ[id] = Math.max(maxZ[id], i / w);
            if (pit[id] < 0 || bed[i] < bed[pit[id]]) pit[id] = i;
        }
        int[] perimeterOf = new int[st.lakeCount];
        for (int i = 0; i < n; i++) {
            int id = st.lakeId.get(i);
            if (id < 0) continue;
            for (int d = 0; d < 8; d += 2) if (st.lakeId.get(i + lat.offset[d]) != id) perimeterOf[id]++;
        }
        int max = 1;
        for (int c : count) max = Math.max(max, c);
        LakeShape.Scratch scratch = new LakeShape.Scratch(n);
        for (int k = 0; k < st.lakeCount; k++) {
            if (count[k] == 0) continue;
            Lake l = new Lake();
            l.id = k;
            l.nodes = count[k];
            l.areaBlocks = count[k] * lat.cellArea();
            l.level = st.lakeLevel[k];
            l.maxDepth = st.lakeLevel[k] - bed[pit[k]];
            l.pit = pit[k];
            l.centerX = originX + sx[k] / count[k] * lat.spacing;
            l.centerZ = originZ + sz[k] / count[k] * lat.spacing;
            int perimeter = perimeterOf[k];
            l.compactness = perimeter == 0 ? 0 : 4.0 * Math.PI * count[k] / ((double) perimeter * perimeter);
            l.arms = LakeShape.measure(lat, node -> bed[node], pit[k], Float.POSITIVE_INFINITY, st.lakeId::get, k, scratch).arms;
            l.straightShare = straightShare(st, k, minX[k], maxX[k], minZ[k], maxZ[k]);
            out.add(l);
        }
        out.sort((a, b) -> Integer.compare(b.nodes, a.nodes));
        return out;
    }

    /** Connected parts of the lake farther than half the maximum geodesic distance from the deepest node. */
    private static int arms(ErosionState st, int id, int pit, int[] queue, int[] dist, int[] visited, int v1, int v2) {
        int[] off = st.lattice.offset;
        int head = 0;
        int tail = 0;
        queue[tail++] = pit;
        visited[pit] = v1;
        dist[pit] = 0;
        int maxD = 0;
        while (head < tail) {
            int c = queue[head++];
            maxD = Math.max(maxD, dist[c]);
            for (int k = 0; k < 8; k++) {
                int j = c + off[k];
                if (st.lakeId.get(j) != id || visited[j] == v1) continue;
                visited[j] = v1;
                dist[j] = dist[c] + 1;
                queue[tail++] = j;
            }
        }
        int reached = tail;
        int[] nodes = java.util.Arrays.copyOf(queue, reached);
        int threshold = Math.max(2, maxD / 2);
        int parts = 0;
        for (int q = 0; q < reached; q++) {
            int s = nodes[q];
            if (dist[s] <= threshold || visited[s] == v2) continue;
            parts++;
            head = 0;
            tail = 0;
            queue[tail++] = s;
            visited[s] = v2;
            while (head < tail) {
                int c = queue[head++];
                for (int k = 0; k < 8; k++) {
                    int j = c + off[k];
                    if (st.lakeId.get(j) != id || visited[j] != v1 || dist[j] <= threshold) continue;
                    visited[j] = v2;
                    queue[tail++] = j;
                }
            }
        }
        return parts;
    }

    /**
     * Share of 4-neighbour shore edges lying in straight runs of at least 5 edges along a lattice row or column. Scans the
     * lake's bounding box only (no lake node outside it, so every run starts and ends inside).
     */
    private static double straightShare(ErosionState st, int id, int minX, int maxX, int minZ, int maxZ) {
        Lattice lat = st.lattice;
        int w = lat.width;
        int h = lat.height;
        long total = 0;
        long straight = 0;
        for (int side = -1; side <= 1; side += 2) {
            for (int z = Math.max(1, minZ); z <= Math.min(h - 2, maxZ); z++) {
                int run = 0;
                for (int x = minX; x <= maxX + 1; x++) {
                    boolean edge = x <= maxX && st.lakeId.get(z * w + x) == id && st.lakeId.get((z + side) * w + x) != id;
                    if (edge) {
                        run++;
                        total++;
                    } else {
                        if (run >= 5) straight += run;
                        run = 0;
                    }
                }
            }
            for (int x = Math.max(1, minX); x <= Math.min(w - 2, maxX); x++) {
                int run = 0;
                for (int z = minZ; z <= maxZ + 1; z++) {
                    boolean edge = z <= maxZ && st.lakeId.get(z * w + x) == id && st.lakeId.get(z * w + x + side) != id;
                    if (edge) {
                        run++;
                        total++;
                    } else {
                        if (run >= 5) straight += run;
                        run = 0;
                    }
                }
            }
        }
        return total == 0 ? 0 : straight / (double) total;
    }

    public static Map<String, Object> summary(List<Lake> lakes, double minCompactness, int maxArms) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("lakes", lakes.size());
        int below = 0;
        int armsAtLeast4 = 0;
        double worstCompact = 1;
        double maxStraight = 0;
        for (Lake l : lakes) {
            if (l.compactness < minCompactness) below++;
            if (l.arms >= 4) armsAtLeast4++;
            worstCompact = Math.min(worstCompact, l.compactness);
            maxStraight = Math.max(maxStraight, l.straightShare);
        }
        m.put("belowMinCompactness", below);
        m.put("lakesWith4OrMoreArms", armsAtLeast4);
        m.put("worstCompactness", lakes.isEmpty() ? Double.NaN : worstCompact);
        m.put("maxStraightShoreShare", maxStraight);
        int tooManyArms = 0;
        for (Lake l : lakes) if (l.arms > maxArms) tooManyArms++;
        m.put("lakesAboveMaxArms", tooManyArms);
        m.put("pass", tooManyArms == 0);
        return m;
    }

    public static String csv(List<Lake> lakes) {
        StringBuilder sb = new StringBuilder("id,nodes,areaBlocks2,maxDepth,compactness,arms,straightShoreShare,centerX,centerZ,level\n");
        for (Lake l : lakes) {
            sb.append(String.format(java.util.Locale.ROOT, "%d,%d,%.0f,%.1f,%.3f,%d,%.3f,%.0f,%.0f,%.2f%n",
                l.id, l.nodes, l.areaBlocks, l.maxDepth, l.compactness, l.arms, l.straightShare, l.centerX, l.centerZ, l.level));
        }
        return sb.toString();
    }
}
