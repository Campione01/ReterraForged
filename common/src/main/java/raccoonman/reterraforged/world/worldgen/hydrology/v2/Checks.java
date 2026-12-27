package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** DESIGN section 6 checks. Uses logarithms and atan2, which is fine here: this is measurement, not the solver. */
public final class Checks {
    private Checks() {
    }

    public static Map<String, Object> run(ErosionSolver.Result r, ChannelNetwork net, ErosionParameters p) {
        ErosionState st = r.state;
        FlowRouting fr = r.routing;
        float[] zf = st.finalElevation();
        Map<String, Object> out = new LinkedHashMap<>();

        Map<String, Object> pits = new LinkedHashMap<>();
        pits.put("localPits", r.pits.localPits);
        pits.put("floodRaised", r.pits.floodRaised);
        pits.put("pass", r.pits.localPits == 0 && r.pits.floodRaised == 0);
        out.put("1_pits", pits);

        int monoViolations = 0;
        int junctionViolations = 0;
        int bankViolations = 0;
        int vertices = 0;
        for (ChannelNetwork.Stream sm : net.streams) {
            vertices += sm.water.length;
            for (int q = 0; q + 1 < sm.water.length; q++) if (sm.water[q + 1] > sm.water[q] + 1e-9) monoViolations++;
            for (int q = 0; q < sm.water.length; q++) if (!(sm.bed[q] < sm.water[q])) bankViolations++;
            if (sm.receivingStream >= 0 && !Double.isNaN(sm.joinWater) && sm.joinWater > sm.water[sm.water.length - 1] + 1e-9) {
                junctionViolations++;
            }
        }
        Map<String, Object> mono = new LinkedHashMap<>();
        mono.put("streams", net.streams.size());
        mono.put("vertices", vertices);
        mono.put("alongStream", monoViolations);
        mono.put("atJunctions", junctionViolations);
        mono.put("bedNotBelowWater", bankViolations);
        mono.put("pass", monoViolations == 0 && junctionViolations == 0 && bankViolations == 0);
        out.put("2_waterMonotonicity", mono);

        Map<String, Object> cost = new LinkedHashMap<>();
        long t0 = System.nanoTime();
        // Check 3 is information only: with breach cuts the regression also sees the long epsilon-graded plains reaches the
        // conditioning cut, which are not stream-power profiles; 3b, without them, is the gate.
        Map<String, Object> s3 = slopeArea(st, fr, zf, p, false);
        s3.put("inRange", s3.remove("pass"));
        s3.put("information", true);
        out.put("3_slopeArea", s3);
        out.put("3b_slopeAreaWithoutBreachCuts", slopeArea(st, fr, zf, p, true));
        long t1 = System.nanoTime();
        out.put("4_relief", relief(st, zf));
        long t2 = System.nanoTime();
        out.put("5_network", network(st, net));
        long t3 = System.nanoTime();
        out.put("6_anisotropy", anisotropy(st, fr, net, p));
        long t4 = System.nanoTime();
        out.put("7_wallSlopes", wallSlopes(st, fr, net, zf, p));
        long t5 = System.nanoTime();
        cost.put("slopeArea", (t1 - t0) / 1e9);
        cost.put("relief", (t2 - t1) / 1e9);
        cost.put("network", (t3 - t2) / 1e9);
        cost.put("anisotropy", (t4 - t3) / 1e9);
        cost.put("wallSlopes", (t5 - t4) / 1e9);
        out.put("statisticsSeconds", cost);

        out.put("8_timing", timing(r, p));
        return out;
    }

    /** Excess of a lake's outflow over its level allowed as rounding: forcing A leaves at most 0.005 (epsilon steps). */
    public static final double LAKE_EXIT_TOLERANCE = 0.01;

    /**
     * Check 13, lake exits: from every lake node whose receiver lies outside its lake, the outflow path downstream until it
     * falls below the lake's level; the highest final height on it (a lake reached on the way counts with its level; a
     * path back into the same lake crosses an islet and is not an outflow) must not stand more than LAKE_EXIT_TOLERANCE
     * above the level. Also reports forcing B's re-levelled lakes.
     */
    public static Map<String, Object> lakeExits(ErosionSolver.Result r) {
        ErosionState st = r.state;
        int[] rec = r.routing.receiver;
        float[] zf = st.finalElevation();
        int n = st.lattice.size;
        int lakes = st.lakeCount;
        double[] excess = new double[lakes];
        int[] worstExit = new int[lakes];
        boolean[] hasExit = new boolean[lakes];
        java.util.Arrays.fill(excess, Double.NEGATIVE_INFINITY);
        long exits = 0;
        for (int i = 0; i < n; i++) {
            int id = st.lakeId.get(i);
            if (id < 0 || (st.flags[i] & NodeFlags.LAKE) == 0) continue;
            int e = rec[i];
            if (e < 0 || st.lakeId.get(e) == id) continue;
            float level = st.lakeLevel[id];
            double top = Double.NEGATIVE_INFINITY;
            boolean back = false;
            for (int c = e; c >= 0; c = rec[c]) {
                int cid = st.lakeId.get(c);
                if (cid >= 0 && (st.flags[c] & NodeFlags.LAKE) != 0) {
                    if (cid == id) back = true;
                    else top = Math.max(top, st.lakeLevel[cid]);
                    break;
                }
                if (zf[c] < level) break;
                top = Math.max(top, zf[c]);
            }
            if (back) continue;
            exits++;
            hasExit[id] = true;
            double ex = top - level;
            if (ex > excess[id]) {
                excess[id] = ex;
                worstExit[id] = e;
            }
        }
        int over = 0;
        int withExit = 0;
        int worst = -1;
        for (int k = 0; k < lakes; k++) {
            if (!hasExit[k]) continue;
            withExit++;
            if (excess[k] > LAKE_EXIT_TOLERANCE) over++;
            if (worst < 0 || excess[k] > excess[worst]) worst = k;
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("lakesWithExit", withExit);
        out.put("exits", exits);
        out.put("tolerance", LAKE_EXIT_TOLERANCE);
        out.put("lakesAbove", over);
        out.put("maxExcess", worst < 0 ? 0.0 : Math.max(0.0, excess[worst]));
        out.put("worstExitNode", worst < 0 ? -1 : worstExit[worst]);
        out.put("relevels", r.upliftRelevels);
        out.put("pass", over == 0);
        return out;
    }

    /**
     * Gate 14, lake beds: no lake node's final ground (its bed) stands above its lake's level. Reports the count, the
     * largest excess and forcing B's lake nodes taken out at re-levelling and no-op re-levellings.
     */
    public static Map<String, Object> lakeBeds(ErosionSolver.Result r) {
        ErosionState st = r.state;
        float[] zf = st.finalElevation();
        long above = 0;
        double worst = 0.0;
        int worstNode = -1;
        for (int i = 0; i < st.lattice.size; i++) {
            int id = st.lakeId.get(i);
            if (id < 0 || (st.flags[i] & NodeFlags.LAKE) == 0) continue;
            double ex = (double) zf[i] - st.lakeLevel[id];
            if (ex > 0.0) {
                above++;
                if (ex > worst) {
                    worst = ex;
                    worstNode = i;
                }
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("lakeNodesAbove", above);
        out.put("maxExcess", worst);
        out.put("worstNode", worstNode);
        out.put("droppedAtRelevel", r.upliftLakeNodesDropped);
        out.put("relevelNoOps", r.upliftRelevelNoOps);
        out.put("pass", above == 0);
        return out;
    }

    /**
     * Gate 15, lake pieces: at the end of a run every lake with a level has nodes, and its nodes form one 8-connected
     * piece. Under forcing B a lake node leaving its lake at re-levelling can split a lake; re-levelling lays the surface
     * on the piece that holds the sill only, and the next lake update re-floods every piece, so a relief schedule must
     * leave a lake update after its last rescale.
     */
    public static Map<String, Object> lakePieces(ErosionSolver.Result r) {
        ErosionState st = r.state;
        Lattice lat = st.lattice;
        int n = lat.size;
        int lakes = st.lakeCount;
        int[] nodes = new int[lakes];
        int[] pieces = new int[lakes];
        boolean[] seen = new boolean[n];
        int[] queue = new int[64];
        for (int i = 0; i < n; i++) {
            int id = st.lakeId.get(i);
            if (id < 0 || id >= lakes || (st.flags[i] & NodeFlags.LAKE) == 0) continue;
            nodes[id]++;
            if (seen[i]) continue;
            pieces[id]++;
            int head = 0;
            int tail = 0;
            queue[tail++] = i;
            seen[i] = true;
            while (head < tail) {
                int c = queue[head++];
                int cx = c % lat.width;
                int cz = c / lat.width;
                for (int k = 0; k < 8; k++) {
                    int xx = cx + Lattice.DX[k];
                    int zz = cz + Lattice.DZ[k];
                    if (xx < 0 || zz < 0 || xx >= lat.width || zz >= lat.height) continue;
                    int j = zz * lat.width + xx;
                    if (seen[j] || st.lakeId.get(j) != id || (st.flags[j] & NodeFlags.LAKE) == 0) continue;
                    seen[j] = true;
                    if (tail == queue.length) queue = java.util.Arrays.copyOf(queue, tail * 2);
                    queue[tail++] = j;
                }
            }
        }
        int live = 0;
        int empty = 0;
        int split = 0;
        int most = 0;
        int worst = -1;
        for (int k = 0; k < lakes; k++) {
            if (Float.isNaN(st.lakeLevel[k])) continue;
            live++;
            if (nodes[k] == 0) empty++;
            if (pieces[k] > 1) split++;
            if (pieces[k] > most) {
                most = pieces[k];
                worst = k;
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("lakesWithLevel", live);
        out.put("withoutNodes", empty);
        out.put("inPieces", split);
        out.put("mostPieces", most);
        out.put("worstLake", worst);
        out.put("pass", empty == 0 && split == 0);
        return out;
    }

    /** Check 8: stage timings of the solve (free; also reported when the statistics are not requested). */
    public static Map<String, Object> timing(ErosionSolver.Result r, ErosionParameters p) {
        Map<String, Object> timing = new LinkedHashMap<>();
        timing.put("stagesSeconds", r.timer.seconds());
        timing.put("totalSeconds", r.timer.total());
        timing.put("nodes", r.state.lattice.size);
        timing.put("activeNodes", r.state.activeCount);
        timing.put("threads", p.threads);
        if (r.sediment.steps > 0) {
            timing.put("sedimentChunkSeconds", r.sediment.chunkSeconds);
            timing.put("sedimentShoalSeconds", r.sediment.shoalSeconds);
        }
        return timing;
    }

    /**
     * Gate 3b checks that stream-power channels are graded. Floors the fill left at an epsilon grade (slope at most
     * epsilon / spacing, under 1.25e-4 at the 8-block lattice floor; on every forcing, most of them under forcing B's additive
     * form, whose rescales bend planed floors that the rounding-pit fill then flattens) are not such channels: the gate's fit
     * leaves them out and reports them, and the fit with them, as information.
     */
    static final double FLOOR_SLOPE = 1.5e-4;

    private static Map<String, Object> slopeArea(ErosionState st, FlowRouting fr, float[] zf, ErosionParameters p, boolean skipBreached) {
        double sx = 0, sy = 0, sxx = 0, sxy = 0, syy = 0;
        int count = 0;
        double fx = 0, fy = 0, fxx = 0, fxy = 0;
        int floors = 0;
        int breached = 0;
        // Channels only: below the channel head the nodes are hillslopes, which the slope-area law does not describe.
        double minArea = Math.max(1.0e4, p.channelHeadArea);
        List<double[]> pts = new ArrayList<>();
        for (int i = 0; i < st.lattice.size; i++) {
            if (!st.active(i) || NodeFlags.fixed(st.flags[i])) continue;
            if (fr.area[i] < minArea || zf[i] - st.z0[i] > -1.0f) continue;
            if (skipBreached && (st.flags[i] & NodeFlags.BREACHED) != 0) {
                if ((st.z[i] - st.z[fr.receiver[i]]) > 0) breached++;
                continue;
            }
            int rcv = fr.receiver[i];
            double s = (st.z[i] - st.z[rcv]) * st.lattice.inverseDistance[fr.direction[i]];
            if (s <= 0) continue;
            double x = StrictMath.log10(fr.area[i]);
            double y = StrictMath.log10(s);
            if (skipBreached && s <= FLOOR_SLOPE) {
                fx += x;
                fy += y;
                fxx += x * x;
                fxy += x * y;
                floors++;
                continue;
            }
            sx += x;
            sy += y;
            sxx += x * x;
            sxy += x * y;
            syy += y * y;
            count++;
            if ((count & 31) == 0) pts.add(new double[] { x, y });
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("nodes", count);
        if (count > 2) {
            double slope = (count * sxy - sx * sy) / (count * sxx - sx * sx);
            double intercept = (sy - slope * sx) / count;
            double ssTot = syy - sy * sy / count;
            double ssRes = 0;
            ssRes = syy - 2 * slope * sxy - 2 * intercept * sy + slope * slope * sxx + 2 * slope * intercept * sx + count * intercept * intercept;
            m.put("concavity", -slope);
            m.put("ksnLog10", intercept);
            m.put("r2", 1.0 - ssRes / ssTot);
            m.put("residualStd", Math.sqrt(Math.max(0, ssRes / count)));
            m.put("pass", -slope >= 0.3 && -slope <= 0.7);
        }
        if (skipBreached) {
            m.put("floorNodes", floors);
            m.put("floorSlope", FLOOR_SLOPE);
            // The share of the channel nodes the floor rule (G) leaves out of the gate's fit.
            m.put("floorShare", count + floors > 0 ? floors / (double) (count + floors) : 0.0);
            m.put("breachedNodes", breached);
            long k = (long) count + floors;
            double ax = sx + fx, ay = sy + fy, axx = sxx + fxx, axy = sxy + fxy;
            m.put("concavityWithFloors", k > 2 ? -(k * axy - ax * ay) / (k * axx - ax * ax) : Double.NaN);
        }
        m.put("minArea", minArea);
        // Binned medians of log slope by log area for the report.
        List<Object> bins = new ArrayList<>();
        for (double lo = 4.0; lo < 9.0; lo += 0.5) {
            List<Double> ys = new ArrayList<>();
            double from = StrictMath.pow(10, lo);
            double to = StrictMath.pow(10, lo + 0.5);
            for (int i = 0; i < st.lattice.size; i++) {
                if (!st.active(i) || NodeFlags.fixed(st.flags[i]) || zf[i] - st.z0[i] > -1.0f) continue;
                double a = fr.area[i];
                if (a < from || a >= to) continue;
                int rcv = fr.receiver[i];
                double s = (st.z[i] - st.z[rcv]) * st.lattice.inverseDistance[fr.direction[i]];
                if (s > 0) ys.add(s);
            }
            if (ys.isEmpty()) continue;
            ys.sort(null);
            Map<String, Object> b = new LinkedHashMap<>();
            b.put("log10AreaFrom", lo);
            b.put("n", ys.size());
            b.put("medianSlope", ys.get(ys.size() / 2));
            bins.add(b);
        }
        m.put("bins", bins);
        return m;
    }

    /** Active nodes at least minBase high that are the highest base node within radiusBlocks (square window): dz there. */
    private static void peakStats(ErosionState st, float[] zf, double minBase, double radiusBlocks, String key, Map<String, Object> m) {
        int w = st.lattice.width;
        int h = st.lattice.height;
        int r = Math.max(1, (int) Math.round(radiusBlocks / st.lattice.spacing));
        float[] max = slidingMax(slidingMax(st.z0, w, h, r, true), w, h, r, false);
        float[] dz = new float[st.activeCount];
        int count = 0;
        double sum = 0;
        int worst = -1;
        for (int i = 0; i < st.lattice.size; i++) {
            if (!st.active(i) || st.z0[i] < minBase || st.z0[i] < max[i]) continue;
            dz[count] = zf[i] - st.z0[i];
            if (worst < 0 || dz[count] < zf[worst] - st.z0[worst]) worst = i;
            sum += dz[count];
            count++;
        }
        java.util.Arrays.sort(dz, 0, count);
        Map<String, Object> s = new LinkedHashMap<>();
        s.put("count", count);
        s.put("dzMean", count == 0 ? 0 : sum / count);
        s.put("dzP05", count == 0 ? 0 : percentile(dz, count, 0.05));
        s.put("dzMin", count == 0 ? 0 : dz[0]);
        s.put("worstNode", worst < 0 ? new int[0] : new int[] { worst % w, worst / w });
        m.put(key, s);
    }

    /** Running maximum over 2r+1 cells along rows or columns (van Herk / Gil-Werman, outside = -infinity). */
    private static float[] slidingMax(float[] src, int w, int h, int r, boolean alongRows) {
        int len = alongRows ? w : h;
        int lines = alongRows ? h : w;
        int stride = alongRows ? 1 : w;
        int k = 2 * r + 1;
        int ext = len + 2 * r;
        float[] e = new float[ext];
        float[] pre = new float[ext];
        float[] suf = new float[ext];
        float[] out = new float[src.length];
        for (int line = 0; line < lines; line++) {
            int base = alongRows ? line * w : line;
            for (int j = 0; j < ext; j++) {
                int x = j - r;
                e[j] = x < 0 || x >= len ? Float.NEGATIVE_INFINITY : src[base + x * stride];
            }
            for (int j = 0; j < ext; j++) pre[j] = j % k == 0 ? e[j] : Math.max(pre[j - 1], e[j]);
            for (int j = ext - 1; j >= 0; j--) suf[j] = (j % k == k - 1 || j == ext - 1) ? e[j] : Math.max(suf[j + 1], e[j]);
            for (int x = 0; x < len; x++) out[base + x * stride] = Math.max(suf[x], pre[x + 2 * r]);
        }
        return out;
    }

    private static double percentile(float[] sorted, int count, double q) {
        return sorted[Math.min(count - 1, (int) Math.floor(q * (count - 1)))];
    }

    private static Map<String, Object> relief(ErosionState st, float[] zf) {
        int n = st.lattice.size;
        float[] a = new float[st.activeCount];
        float[] b = new float[st.activeCount];
        int c = 0;
        int quiet = 0;
        double sa = 0, sb = 0;
        float[] dzs = new float[st.activeCount];
        for (int i = 0; i < n; i++) {
            if (!st.active(i)) continue;
            a[c] = st.z0[i];
            b[c] = zf[i];
            dzs[c] = zf[i] - st.z0[i];
            sa += a[c];
            sb += b[c];
            if (Math.abs(dzs[c]) < 0.5f) quiet++;
            c++;
        }
        java.util.Arrays.sort(a);
        java.util.Arrays.sort(b);
        java.util.Arrays.sort(dzs);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("p95Base", percentile(a, c, 0.95));
        m.put("p95Final", percentile(b, c, 0.95));
        m.put("p99Base", percentile(a, c, 0.99));
        m.put("p99Final", percentile(b, c, 0.99));
        m.put("meanBase", sa / c);
        m.put("meanFinal", sb / c);
        m.put("shareAbsDzBelowHalf", quiet / (double) c);
        m.put("dzP01", percentile(dzs, c, 0.01));
        m.put("dzP05", percentile(dzs, c, 0.05));
        m.put("dzP50", percentile(dzs, c, 0.50));
        m.put("dzMin", dzs[0]);
        m.put("dzMax", dzs[c - 1]);
        // Summits: the top 1 % and 0.1 % of base elevation, and base maxima within 96 and 480 blocks above the base P95.
        double p99 = percentile(a, c, 0.99);
        double p999 = percentile(a, c, 0.999);
        double p95 = percentile(a, c, 0.95);
        m.put("p999Base", p999);
        m.put("p999Final", percentile(b, c, 0.999));
        m.put("maxBase", a[c - 1]);
        m.put("maxFinal", b[c - 1]);
        double s1 = 0, s01 = 0;
        int n1 = 0, n01 = 0;
        for (int i = 0; i < n; i++) {
            if (!st.active(i)) continue;
            float d = zf[i] - st.z0[i];
            if (st.z0[i] >= p99) {
                s1 += d;
                n1++;
            }
            if (st.z0[i] >= p999) {
                s01 += d;
                n01++;
            }
        }
        m.put("dzMeanTop1Percent", n1 == 0 ? 0 : s1 / n1);
        m.put("dzMeanTop01Percent", n01 == 0 ? 0 : s01 / n01);
        peakStats(st, zf, p95, 96.0, "peaks96", m);
        peakStats(st, zf, p95, 480.0, "summits480", m);
        return m;
    }

    private static Map<String, Object> network(ErosionState st, ChannelNetwork net) {
        Map<String, Object> m = new LinkedHashMap<>();
        int ocean = 0;
        int lake = 0;
        double total = 0;
        int maxOrder = 0;
        for (ChannelNetwork.Reach r : net.reaches) {
            if (r.oceanMouth) ocean++;
            if (r.lakeMouth) lake++;
            total += r.length;
            maxOrder = Math.max(maxOrder, r.order);
        }
        double landKm2 = st.activeCount * st.lattice.cellArea() / 1.0e6;
        m.put("reaches", net.reaches.size());
        m.put("oceanMouths", ocean);
        m.put("lakeMouths", lake);
        int through = 0;
        for (ChannelNetwork.Reach r : net.reaches) if (r.throughLake) through++;
        m.put("linkedThroughLakes", through);
        m.put("channelLengthKm", total / 1000.0);
        m.put("drainageDensityPerKm", total / 1000.0 / landKm2);
        m.put("maxStrahler", maxOrder);
        // Strahler streams: chains of reaches with equal order.
        int[] upSame = new int[net.reaches.size()];
        for (ChannelNetwork.Reach r : net.reaches) {
            if (r.downstreamReach >= 0 && net.reaches.get(r.downstreamReach).order == r.order) upSame[r.downstreamReach]++;
        }
        long[] streams = new long[maxOrder + 1];
        double[] lengths = new double[maxOrder + 1];
        for (int k = 0; k < net.reaches.size(); k++) {
            ChannelNetwork.Reach r = net.reaches.get(k);
            if (upSame[k] == 0) streams[r.order]++;
            lengths[r.order] += r.length;
        }
        double[] rb = new double[Math.max(0, maxOrder - 1)];
        double[] rl = new double[Math.max(0, maxOrder - 1)];
        for (int o = 1; o < maxOrder; o++) {
            rb[o - 1] = streams[o + 1] > 0 ? (double) streams[o] / streams[o + 1] : Double.NaN;
            double lo = streams[o] > 0 ? lengths[o] / streams[o] : Double.NaN;
            double hi = streams[o + 1] > 0 ? lengths[o + 1] / streams[o + 1] : Double.NaN;
            rl[o - 1] = hi / lo;
        }
        m.put("streamsPerOrder", java.util.Arrays.copyOfRange(streams, 1, maxOrder + 1));
        m.put("bifurcationRatios", rb);
        m.put("lengthRatios", rl);
        return m;
    }

    private static boolean channel(ErosionState st, FlowRouting fr, ChannelNetwork net, ErosionParameters p, int i) {
        return st.starts == null ? fr.area[i] >= p.areaChannel : net.nodeOrder[i] != 0;
    }

    private static Map<String, Object> anisotropy(ErosionState st, FlowRouting fr, ChannelNetwork net, ErosionParameters p) {
        long[] links = new long[8];
        long[] linksAll = new long[8];
        for (int i = 0; i < st.lattice.size; i++) {
            if (!st.active(i) || fr.direction[i] < 0) continue;
            if (channel(st, fr, net, p, i)) links[fr.direction[i]]++;
            if (fr.area[i] >= 1.0e4) linksAll[fr.direction[i]]++;
        }
        double[] seg = new double[16];
        for (ChannelNetwork.Stream r : net.streams) {
            for (int q = 0; q + 1 < r.x.length; q++) {
                double dx = r.x[q + 1] - r.x[q];
                double dz = r.z[q + 1] - r.z[q];
                double len = Math.sqrt(dx * dx + dz * dz);
                if (len == 0) continue;
                double ang = StrictMath.atan2(dz, dx);
                if (ang < 0) ang += 2 * Math.PI;
                int bin = (int) Math.floor(ang / (2 * Math.PI) * 16 + 0.5) & 15;
                seg[bin] += len;
            }
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("channelLinkDirections8", links);
        m.put("gullyLinkDirections8_A1e4", linksAll);
        m.put("cardinalShareChannels", share(links));
        m.put("cardinalShareGullies", share(linksAll));
        m.put("polylineLength16", seg);
        double mx = 0, mn = Double.POSITIVE_INFINITY;
        for (double v : seg) {
            mx = Math.max(mx, v);
            mn = Math.min(mn, v);
        }
        m.put("polylineMaxOverMin16", mx / mn);
        return m;
    }

    private static double share(long[] dirs) {
        long card = dirs[0] + dirs[2] + dirs[4] + dirs[6];
        long all = card + dirs[1] + dirs[3] + dirs[5] + dirs[7];
        return all == 0 ? Double.NaN : (double) card / all;
    }

    private static Map<String, Object> wallSlopes(ErosionState st, FlowRouting fr, ChannelNetwork net, float[] zf, ErosionParameters p) {
        Lattice lat = st.lattice;
        List<Float> slopes = new ArrayList<>();
        int above = 0;
        int count = 0;
        for (int i = 0; i < lat.size; i++) {
            if (!st.active(i) || NodeFlags.fixed(st.flags[i])) continue;
            if (zf[i] - st.z0[i] >= -1.0f || channel(st, fr, net, p, i)) continue;
            double best = 0;
            int bestK = -1;
            for (int k = 0; k < 8; k++) {
                double s = (st.z[i] - st.z[i + lat.offset[k]]) * lat.inverseDistance[k];
                if (s > best) {
                    best = s;
                    bestK = k;
                }
            }
            slopes.add((float) best);
            count++;
            if (bestK >= 0 && best > st.slopeLimit(i, i + lat.offset[bestK], lat.distance[bestK], p) + 1e-3) above++;
        }
        slopes.sort(null);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("nodes", count);
        if (count > 0) {
            m.put("p10", slopes.get(count / 10));
            m.put("p50", slopes.get(count / 2));
            m.put("p90", slopes.get(count * 9 / 10));
            m.put("p99", slopes.get(Math.min(count - 1, count * 99 / 100)));
            m.put("shareAboveSlim", above / (double) count);
        }
        return m;
    }
}
