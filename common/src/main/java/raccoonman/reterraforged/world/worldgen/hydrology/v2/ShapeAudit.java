package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Audit of shapes that betray the generator, in numbers, with the location of the worst instance of each kind (check 10);
 * the figures that became checks are listed in SPEC-V2.md.
 */
final class ShapeAudit {
    private ShapeAudit() {
    }

    static Map<String, Object> run(ErosionState st, FlowRouting fr, ChannelNetwork net, ErosionParameters p, double ox, double oz) {
        Lattice lat = st.lattice;
        int n = lat.size;
        int w = lat.width;
        double s = lat.spacing;
        float[] zf = st.finalElevation();
        Map<String, Object> out = new LinkedHashMap<>();

        // (a) raster: channel nodes (A >= 1e5) in runs of >= 8 links with the same receiver direction.
        long chan = 0;
        long inRuns = 0;
        int worstRun = 0;
        int worstRunNode = -1;
        byte[] counted = new byte[n];
        for (int i = 0; i < n; i++) {
            if (!st.active(i) || (st.flags[i] & NodeFlags.LAKE) != 0 || fr.area[i] < 1e5 || counted[i] != 0) continue;
            int d = fr.direction[i];
            int len = 1;
            int c = i;
            while (true) {
                int r = fr.receiver[c];
                if (r < 0 || !st.active(r) || (st.flags[r] & NodeFlags.LAKE) != 0 || fr.direction[r] != d || fr.area[r] < 1e5) break;
                c = r;
                len++;
            }
            // only count from the upstream start of a run
            boolean start = true;
            for (int k = 0; k < 8; k++) {
                int j = i + lat.offset[k];
                if (fr.receiver[j] == i && fr.direction[j] == d && fr.area[j] >= 1e5) start = false;
            }
            if (!start) continue;
            c = i;
            for (int q = 0; q < len; q++) {
                counted[c] = 1;
                chan++;
                if (len >= 8) inRuns++;
                c = fr.receiver[c];
            }
            if (len > worstRun) {
                worstRun = len;
                worstRunNode = i;
            }
        }
        long chanAll = 0;
        for (int i = 0; i < n; i++) if (st.active(i) && (st.flags[i] & NodeFlags.LAKE) == 0 && fr.area[i] >= 1e5) chanAll++;
        Map<String, Object> a = new LinkedHashMap<>();
        a.put("channelNodesA1e5", chanAll);
        a.put("shareInStraightRunsOf8", chanAll == 0 ? 0 : inRuns / (double) chanAll);
        a.put("longestRunNodes", worstRun);
        a.put("longestRunBlocks", worstRun * s);
        a.put("worstAt", at(worstRunNode, w, s, ox, oz));
        // vector: straight polyline stretches >= 200 blocks without turning more than 3 degrees in total
        double straightLen = 0;
        double total = 0;
        double longest = 0;
        String longestAt = "";
        for (ChannelNetwork.Stream sm : net.streams) {
            int m = sm.x.length;
            int q = 0;
            while (q + 1 < m) {
                double ang0 = StrictMath.atan2(sm.z[q + 1] - sm.z[q], sm.x[q + 1] - sm.x[q]);
                double len = 0;
                int e = q;
                while (e + 1 < m) {
                    double ang = StrictMath.atan2(sm.z[e + 1] - sm.z[e], sm.x[e + 1] - sm.x[e]);
                    double diff = Math.abs(StrictMath.IEEEremainder(ang - ang0, 2 * Math.PI));
                    if (diff > StrictMath.toRadians(3)) break;
                    len += StrictMath.hypot(sm.x[e + 1] - sm.x[e], sm.z[e + 1] - sm.z[e]);
                    e++;
                }
                total += len;
                if (len >= 200) straightLen += len;
                if (len > longest) {
                    longest = len;
                    longestAt = String.format("%.0f,%.0f", sm.x[q], sm.z[q]);
                }
                q = Math.max(e, q + 1);
            }
        }
        a.put("vectorShareInStraight200", total == 0 ? 0 : straightLen / total);
        a.put("vectorLongestStraightBlocks", longest);
        a.put("vectorLongestAt", longestAt);
        out.put("a_straightChannels", a);

        // (c) channel nodes next to sea-level base water, excluding the last 3 nodes of each mouth reach.
        byte[] nearMouth = new byte[n];
        for (ChannelNetwork.Reach r : net.reaches) {
            if (!r.oceanMouth) continue;
            for (int q = Math.max(0, r.nodes.length - 3); q < r.nodes.length; q++) nearMouth[r.nodes[q]] = 1;
        }
        long hug = 0;
        long channelNodes = 0;
        int hugNode = -1;
        int hugCount = 0;
        for (ChannelNetwork.Reach r : net.reaches) {
            int run = 0;
            for (int node : r.nodes) {
                channelNodes++;
                boolean shore = false;
                for (int k = 0; k < 8 && !shore; k++) {
                    int j = node + lat.offset[k];
                    shore = (st.flags[j] & NodeFlags.BASE) != 0 && st.z[j] <= st.seaLevel + 0.01;
                }
                if (shore && nearMouth[node] == 0) {
                    hug++;
                    run++;
                    if (run > hugCount) {
                        hugCount = run;
                        hugNode = node;
                    }
                } else {
                    run = 0;
                }
            }
        }
        Map<String, Object> c = new LinkedHashMap<>();
        c.put("channelNodes", channelNodes);
        c.put("shareAlongShore", channelNodes == 0 ? 0 : hug / (double) channelNodes);
        c.put("longestShoreRunNodes", hugCount);
        c.put("worstAt", at(hugNode, w, s, ox, oz));
        out.put("c_channelsAlongShore", c);

        // (d) junction angles between a tributary's last segment and the receiving stream at the join.
        int[] bins = new int[6];
        int barbed = 0;
        int joins = 0;
        String barbedAt = "";
        for (ChannelNetwork.Stream sm : net.streams) {
            if (sm.receivingStream < 0) continue;
            ChannelNetwork.Stream rs = net.streams.get(sm.receivingStream);
            int m = sm.x.length;
            if (m < 3) continue;
            double tx = sm.x[m - 1] - sm.x[Math.max(0, m - 6)];
            double tz = sm.z[m - 1] - sm.z[Math.max(0, m - 6)];
            int best = 0;
            double bd = Double.POSITIVE_INFINITY;
            for (int q = 0; q < rs.x.length; q++) {
                double d = StrictMath.hypot(rs.x[q] - sm.x[m - 1], rs.z[q] - sm.z[m - 1]);
                if (d < bd) {
                    bd = d;
                    best = q;
                }
            }
            int q1 = Math.min(rs.x.length - 1, best + 5);
            int q0 = Math.max(0, best - 5);
            double mx = rs.x[q1] - rs.x[q0];
            double mz = rs.z[q1] - rs.z[q0];
            double norm = StrictMath.hypot(tx, tz) * StrictMath.hypot(mx, mz);
            if (norm == 0) continue;
            double ang = StrictMath.toDegrees(Math.acos(Math.max(-1, Math.min(1, (tx * mx + tz * mz) / norm))));
            joins++;
            bins[Math.min(5, (int) (ang / 30))]++;
            if (ang > 110) {
                barbed++;
                if (barbedAt.isEmpty()) barbedAt = String.format("%.0f,%.0f", sm.x[m - 1], sm.z[m - 1]);
            }
        }
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("joins", joins);
        d.put("angleBins30deg", bins);
        d.put("shareAbove110deg", joins == 0 ? 0 : barbed / (double) joins);
        d.put("firstBarbedAt", barbedAt);
        out.put("d_junctionAngles", d);

        // (f) breach notches: breached nodes cut >= 8 blocks whose 8 neighbours are mostly uncut (< 2 blocks).
        int notches = 0;
        double worstNotch = 0;
        int notchNode = -1;
        int breached = 0;
        for (int i = 0; i < n; i++) {
            if ((st.flags[i] & NodeFlags.BREACHED) == 0 || !st.active(i)) continue;
            breached++;
            double cut = st.z0[i] - zf[i];
            if (cut < 8) continue;
            int cutNeighbours = 0;
            for (int k = 0; k < 8; k++) {
                int j = i + lat.offset[k];
                if (st.z0[j] - zf[j] >= 2) cutNeighbours++;
            }
            if (cutNeighbours <= 2) {
                notches++;
                if (cut > worstNotch) {
                    worstNotch = cut;
                    notchNode = i;
                }
            }
        }
        Map<String, Object> f = new LinkedHashMap<>();
        f.put("breachedNodes", breached);
        f.put("notchNodes", notches);
        f.put("deepestNotchBlocks", worstNotch);
        f.put("worstAt", at(notchNode, w, s, ox, oz));
        out.put("f_breachNotches", f);

        // (h) filled basins: components of FILLED nodes; flat discs when large.
        int[] comp = new int[n];
        java.util.Arrays.fill(comp, -1);
        int[] queue = new int[n];
        int large = 0;
        int largest = 0;
        int largestNode = -1;
        int comps = 0;
        for (int i = 0; i < n; i++) {
            if ((st.flags[i] & NodeFlags.FILLED) == 0 || comp[i] >= 0 || !st.active(i)) continue;
            int head = 0;
            int tail = 0;
            queue[tail++] = i;
            comp[i] = comps;
            while (head < tail) {
                int cc = queue[head++];
                for (int k = 0; k < 8; k++) {
                    int j = cc + lat.offset[k];
                    if ((st.flags[j] & NodeFlags.FILLED) == 0 || comp[j] >= 0 || !st.active(j)) continue;
                    comp[j] = comps;
                    queue[tail++] = j;
                }
            }
            comps++;
            if (tail >= 64) large++;
            if (tail > largest) {
                largest = tail;
                largestNode = i;
            }
        }
        Map<String, Object> h = new LinkedHashMap<>();
        h.put("filledBasins", comps);
        h.put("basinsOf64NodesOrMore", large);
        h.put("largestNodes", largest);
        h.put("largestBlocks2", largest * lat.cellArea());
        h.put("largestAt", at(largestNode, w, s, ox, oz));
        out.put("h_filledFlats", h);

        // (i) boundary: reaches ending on a base node that is not sea-level water (other land in the box, the box border).
        int odd = 0;
        String oddAt = "";
        for (ChannelNetwork.Reach r : net.reaches) {
            if (!r.oceanMouth) continue;
            if (st.z[r.endNode] > st.seaLevel + 0.01) {
                odd++;
                if (oddAt.isEmpty()) oddAt = at(r.endNode, w, s, ox, oz);
            }
        }
        int borderActive = 0;
        for (int i = 0; i < n; i++) if (st.active(i) && lat.onBorder(i)) borderActive++;
        Map<String, Object> b = new LinkedHashMap<>();
        b.put("riversEndingOnNonSeaBase", odd);
        b.put("firstAt", oddAt);
        b.put("activeNodesOnLatticeBorder", borderActive);
        out.put("i_boundary", b);
        return out;
    }

    private static String at(int node, int w, double s, double ox, double oz) {
        if (node < 0) return "";
        return String.format("%.0f,%.0f", ox + (node % w) * s, oz + (node / w) * s);
    }
}
