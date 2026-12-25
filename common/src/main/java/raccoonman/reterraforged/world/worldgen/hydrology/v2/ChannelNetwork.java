package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.ArrayList;
import java.util.List;

/**
 * Stage 6. Water-bearing channels (area >= areaChannel) split into reaches between sources, confluences and mouths
 * (the topology, with Strahler orders carried through lakes). Geometry is built per stream: a stream follows the larger
 * upstream reach through every confluence, so a main river is smoothed and meandered as one curve, and each tributary
 * ends on the already built polyline of the stream it joins, at or below the confluence. Vertices carry water, area and the
 * floodplain flag through a triangular moving average, a smooth wiggle, Chaikin smoothing and, where the slope over a
 * wavelength is gentle, Kinoshita meanders of varying wavelength and amplitude scaled to the room on the planed floor,
 * and a relaxation of bends tighter than LINE_MIN_RADIUS_WIDTHS widths; all are convex combinations or lateral shifts, so
 * water never rises downstream. Revision 4 also varies the drawn width along the stream
 * and flares ocean and lake mouths and continues them into the receiving water at its level.
 */
public final class ChannelNetwork {
    public static final class Parameters {
        public double areaChannel = 4.0e5;
        /** Drawn (wetted) width w = clamp(widthCoefficient sqrt(A), minWidth, maxWidth); the solver sizes the planed floor with
         * its own channelWidthCoefficient. */
        public double widthCoefficient = 0.008;
        public double minWidth = 3.0;
        public double maxWidth = 64.0;
        public double depthBase = 1.0;
        public double depthCoefficient = 0.35;
        public double maxDepth = 6.0;
        /** Water sits this far below the node elevation, the bank. */
        public double freeboard = 1.0;
        /** Smooth lateral wiggle amplitude as a fraction of the node spacing. */
        public double wiggle = 0.25;
        /** Wiggle wavelength in nodes. */
        public double wiggleWavelength = 5.0;
        /** Half-width in nodes of the triangular moving average that removes the 8-direction staircase. */
        public int smoothingHalfWidth = 2;
        public double meanderWavelengthWidths = 11.0;
        /** Largest meander half amplitude in wavelengths (revision 4: 0.25, about the meander curve's own at its largest
         * amplitude factor, and above what the radius rule allows at the mean wavelength, so seldom binding). */
        public double meanderAmplitudeWavelengths = 0.25;
        /** Meanders fade out where the water surface over one wavelength around a point is steeper than 3/4 of this and stop
         * at it (revision 4: per point; revision 3 tested the whole stream's mean slope). */
        public double meanderMaxSlope = 0.02;
        /** Meanders fade in from 0.75 to 1.25 times this width (revision 4: 5; revision 3: 12). */
        public double meanderMinWidth = 5.0;
        /** Meander room: amplitude at most (floodplainWidthFactor - 1) w. With the drawn width twice the solver's channel width,
         * 3.5 gives the room the valley width NORMAL (6) planes. */
        public double floodplainWidthFactor = 3.5;
        /** Along-stream width variation, a share of the drawn width either way (revision 4). */
        public double widthVariation = 0.25;
        /** Width at an ocean or lake mouth as a multiple of the drawn width (revision 4). */
        public double mouthFlare = 1.8;
        /** Length of the flare upstream of the mouth, in mouth widths (revision 4). */
        public double mouthFlareWidths = 3.0;
        /** The line continues this many mouth widths into the receiving sea or lake at its level (revision 4). */
        public double mouthExtensionWidths = 1.5;
        /** Vertices this many node spacings or less above an ocean or lake mouth carry the terminal level (graded mouth). */
        public double mouthNodes = 2.0;
        /** Bank blend of the block reconstruction in widths and its minimum in blocks; used to find where a bank meets the sea. */
        public double bankBlendWidths = 0.75;
        public double minBankBlocks = 3.0;
        public int seed = 1;
        /** 5c planform evolution; null or migration 0 = the drawing of revision 4. Set and listed as planform.<name>. */
        public Planform.Parameters planform;
        public boolean entrenched;
        public double oldReliefShare = 0.25;

        public java.util.Map<String, Object> asMap() {
            java.util.Map<String, Object> m = new java.util.LinkedHashMap<>();
            m.put("areaChannel", areaChannel);
            m.put("widthCoefficient", widthCoefficient);
            m.put("minWidth", minWidth);
            m.put("maxWidth", maxWidth);
            m.put("depthBase", depthBase);
            m.put("depthCoefficient", depthCoefficient);
            m.put("maxDepth", maxDepth);
            m.put("freeboard", freeboard);
            m.put("wiggle", wiggle);
            m.put("wiggleWavelength", wiggleWavelength);
            m.put("smoothingHalfWidth", smoothingHalfWidth);
            m.put("meanderWavelengthWidths", meanderWavelengthWidths);
            m.put("meanderAmplitudeWavelengths", meanderAmplitudeWavelengths);
            m.put("meanderMaxSlope", meanderMaxSlope);
            m.put("meanderMinWidth", meanderMinWidth);
            m.put("floodplainWidthFactor", floodplainWidthFactor);
            m.put("widthVariation", widthVariation);
            m.put("mouthFlare", mouthFlare);
            m.put("mouthFlareWidths", mouthFlareWidths);
            m.put("mouthExtensionWidths", mouthExtensionWidths);
            m.put("mouthNodes", mouthNodes);
            m.put("bankBlendWidths", bankBlendWidths);
            m.put("minBankBlocks", minBankBlocks);
            m.put("seed", seed);
            if (entrenched) m.put("entrenched", 1);
            if (oldReliefShare != 0.25) m.put("oldReliefShare", oldReliefShare);
            if (planform != null) {
                for (java.util.Map.Entry<String, Object> e : planform.asMap().entrySet()) m.put("planform." + e.getKey(), e.getValue());
            }
            return m;
        }

        public Parameters set(String name, String value) {
            if (name.startsWith("planform.")) {
                if (planform == null) planform = new Planform.Parameters();
                planform.set(name.substring(9), value);
                return this;
            }
            double v = Double.parseDouble(value);
            switch (name) {
                case "areaChannel" -> areaChannel = v;
                case "widthCoefficient" -> widthCoefficient = v;
                case "minWidth" -> minWidth = v;
                case "maxWidth" -> maxWidth = v;
                case "depthBase" -> depthBase = v;
                case "depthCoefficient" -> depthCoefficient = v;
                case "maxDepth" -> maxDepth = v;
                case "freeboard" -> freeboard = v;
                case "wiggle" -> wiggle = v;
                case "wiggleWavelength" -> wiggleWavelength = v;
                case "smoothingHalfWidth" -> smoothingHalfWidth = (int) v;
                case "meanderWavelengthWidths" -> meanderWavelengthWidths = v;
                case "meanderAmplitudeWavelengths" -> meanderAmplitudeWavelengths = v;
                case "meanderMaxSlope" -> meanderMaxSlope = v;
                case "meanderMinWidth" -> meanderMinWidth = v;
                case "floodplainWidthFactor" -> floodplainWidthFactor = v;
                case "widthVariation" -> widthVariation = v;
                case "mouthFlare" -> mouthFlare = v;
                case "mouthFlareWidths" -> mouthFlareWidths = v;
                case "mouthExtensionWidths" -> mouthExtensionWidths = v;
                case "mouthNodes" -> mouthNodes = v;
                case "bankBlendWidths" -> bankBlendWidths = v;
                case "minBankBlocks" -> minBankBlocks = v;
                case "seed" -> seed = (int) v;
                case "entrenched" -> {
                    if (!(v == 0 || v == 1)) throw new IllegalArgumentException("entrenched must be 0 or 1");
                    entrenched = v == 1;
                }
                case "oldReliefShare" -> {
                    if (!(v > 0 && v <= 1)) throw new IllegalArgumentException("oldReliefShare must be in (0, 1]");
                    oldReliefShare = v;
                }
                default -> throw new IllegalArgumentException("unknown network parameter " + name);
            }
            return this;
        }
    }

    /** Topology between sources, confluences and mouths. */
    public static final class Reach {
        /** Lattice nodes, upstream to downstream. */
        public int[] nodes;
        /** First node of the downstream reach, a base node or a lake node. */
        public int endNode;
        public int downstreamReach = -1;
        public int order;
        public boolean oceanMouth;
        public boolean lakeMouth;
        /** True when the downstream reach is the one leaving the lake this reach flows into. */
        public boolean throughLake;
        /** Length of the node path including the link to the end node, in blocks. */
        public double length;
        public int stream = -1;
        /** Lake this reach drains, when it starts at the lake's exit node; -1 otherwise. */
        public int fromLake = -1;
    }

    /** Geometry of one stream: a chain of reaches from a source to a mouth, a lake or a confluence with a larger stream. */
    public static final class Stream {
        public int[] reaches;
        public int[] nodes;
        public int endNode;
        /** Stream this one flows into, -1 at an ocean or lake mouth. */
        public int receivingStream = -1;
        /** Water of the receiving stream at the point this stream joins it. */
        public double joinWater = Double.NaN;
        public int order;
        public double[] x;
        public double[] z;
        public double[] water;
        public double[] bed;
        public double[] width;
        /** Width from drainage area alone, clamp(widthCoefficient sqrt(A), minWidth, maxWidth), before the along-stream
         * variation and the mouth flare (revision 4; not stored). */
        public double[] baseWidth;
        /** Optional shoulder heights along entrenched segments. NaN outside a window. */
        public float[] shoulder;
        /** Index of the vertex at the end node; vertices after it continue into the receiving sea or lake (revision 4). */
        public int mouthVertex;
        /** Position along the node chain (node index, fractional after smoothing), used to place tributary mouths. */
        public double[] param;
        public double length;
        public double slope;
    }

    public final List<Reach> reaches = new ArrayList<>();
    public final List<Stream> streams = new ArrayList<>();
    /** Strahler order per lattice node, 0 off the network. */
    public final byte[] nodeOrder;
    public final Parameters params;
    /** 5c: the planform run (null when off) with its per-stream results, and every relict reach in stream order. */
    public Planform.Run planformRun;
    EntrenchedPlanform entrenched;
    /** 5d: solver-only classes and the census of abandoned floors, or null when off. */
    public TerraceClasses terraces;
    public final List<Planform.Relict> relicts = new ArrayList<>();
    public final List<Planform.Cutoff> cutoffs = new ArrayList<>();
    private double[][] nodeWater;
    private int[] lakeExitFrom;
    /** While the geometry is built: the solve's state, its final elevation as stored (zFinal) and the lattice origin. */
    private ErosionState state;
    private float[] terrain;
    private double gridX;
    private double gridZ;

    private ChannelNetwork(int size, Parameters params) {
        nodeOrder = new byte[size];
        this.params = params;
    }

    public static ChannelNetwork extract(ErosionState st, FlowRouting routing, Parameters p, double originX, double originZ) {
        return extract(st, routing, p, originX, originZ, 1, null);
    }

    /** As above; with the planform stage on, streams that join the same number of streams before the sea are built in parallel. */
    public static ChannelNetwork extract(ErosionState st, FlowRouting routing, Parameters p, double originX, double originZ,
                                         int threads, java.util.concurrent.ThreadFactory factory) {
        return extract(st, routing, p, originX, originZ, threads, factory, false);
    }

    static ChannelNetwork extract(ErosionState st, FlowRouting routing, Parameters p, double originX, double originZ,
                                  int threads, java.util.concurrent.ThreadFactory factory, boolean afterBelt) {
        return extract(st, routing, p, originX, originZ, threads, factory, afterBelt, true);
    }

    static ChannelNetwork extract(ErosionState st, FlowRouting routing, Parameters p, double originX, double originZ,
                                  int threads, java.util.concurrent.ThreadFactory factory, boolean afterBelt, boolean classifyTerraces) {
        Lattice lat = st.lattice;
        int n = lat.size;
        ChannelNetwork net = new ChannelNetwork(n, p);
        float[] area = routing.area;
        int[] recv = routing.receiver;
        byte[] flags = st.flags;
        boolean[] channel = new boolean[n];
        int[] channelDonors = new int[n];
        for (int i = 0; i < n; i++) {
            channel[i] = (flags[i] & (NodeFlags.BASE | NodeFlags.LAKE)) == 0 && area[i] >= p.areaChannel;
        }
        for (int i = 0; i < n; i++) {
            if (channel[i] && channel[recv[i]]) channelDonors[recv[i]]++;
        }
        int[] reachStartingAt = new int[n];
        java.util.Arrays.fill(reachStartingAt, -1);
        // Heads in stack order (downstream first): a reach's downstream reach always has a smaller index.
        for (int q = 0; q < routing.stackSize; q++) {
            int h = routing.stack[q];
            if (!channel[h] || channelDonors[h] == 1) continue;
            Reach r = new Reach();
            List<Integer> nodes = new ArrayList<>();
            int c = h;
            while (true) {
                nodes.add(c);
                int nx = recv[c];
                r.length += lat.distance[routing.direction[c]];
                if (!channel[nx] || channelDonors[nx] != 1) {
                    r.endNode = nx;
                    break;
                }
                c = nx;
            }
            r.nodes = nodes.stream().mapToInt(Integer::intValue).toArray();
            r.oceanMouth = (flags[r.endNode] & NodeFlags.BASE) != 0;
            r.lakeMouth = (flags[r.endNode] & NodeFlags.LAKE) != 0;
            reachStartingAt[h] = net.reaches.size();
            net.reaches.add(r);
        }
        // The node a lake actually drains into: the largest non-lake receiver of its nodes.
        int[] lakeExit = new int[st.lakeCount];
        java.util.Arrays.fill(lakeExit, -1);
        net.lakeExitFrom = new int[st.lakeCount];
        java.util.Arrays.fill(net.lakeExitFrom, -1);
        for (int i = 0; i < n; i++) {
            int id = st.lakeId[i];
            if (id < 0) continue;
            int rcv = recv[i];
            if (rcv < 0 || st.lakeId[rcv] == id) continue;
            if (lakeExit[id] < 0 || area[rcv] > area[lakeExit[id]]) lakeExit[id] = rcv;
        }
        // The lake node that spills into the exit (largest area among them): an outlet stream starts there, at the lake level.
        for (int i = 0; i < n; i++) {
            int id = st.lakeId[i];
            if (id < 0 || lakeExit[id] < 0 || recv[i] != lakeExit[id]) continue;
            int f = net.lakeExitFrom[id];
            if (f < 0 || area[i] > area[f]) net.lakeExitFrom[id] = i;
        }
        for (int id = 0; id < st.lakeCount; id++) {
            if (lakeExit[id] >= 0 && net.lakeExitFrom[id] >= 0 && reachStartingAt[lakeExit[id]] >= 0) {
                net.reaches.get(reachStartingAt[lakeExit[id]]).fromLake = id;
            }
        }
        for (Reach r : net.reaches) {
            if (!r.oceanMouth && !r.lakeMouth) {
                r.downstreamReach = reachStartingAt[r.endNode];
            } else if (r.lakeMouth) {
                int outlet = lakeExit[st.lakeId[r.endNode]];
                if (outlet >= 0 && reachStartingAt[outlet] >= 0) {
                    r.downstreamReach = reachStartingAt[outlet];
                    r.throughLake = true;
                }
            }
        }
        net.strahler();
        for (Reach r : net.reaches) for (int node : r.nodes) net.nodeOrder[node] = (byte) Math.min(127, r.order);
        net.waterLevels(st);
        net.buildStreams(area);
        int[] streamOfNode = new int[n];
        int[] indexOfNode = new int[n];
        java.util.Arrays.fill(streamOfNode, -1);
        for (int k = 0; k < net.streams.size(); k++) {
            Stream s = net.streams.get(k);
            for (int q = 0; q < s.nodes.length; q++) {
                streamOfNode[s.nodes[q]] = k;
                indexOfNode[s.nodes[q]] = q;
            }
        }
        net.state = st;
        net.terrain = st.finalElevation();
        for (int i = 0; i < n; i++) if (!st.active(i)) net.terrain[i] = st.z0[i];
        net.gridX = originX;
        net.gridZ = originZ;
        if (p.planform != null && p.planform.active()) {
            int count = net.streams.size();
            int[][] paths = new int[count][];
            double[][] levels = new double[count][];
            int[] joins = new int[count];
            for (int k = 0; k < count; k++) {
                Stream s = net.streams.get(k);
                paths[k] = s.nodes;
                levels[k] = new double[s.nodes.length];
                int at = 0;
                for (int r : s.reaches) {
                    int len = net.reaches.get(r).nodes.length;
                    System.arraycopy(net.nodeWater[r], 0, levels[k], at, len);
                    at += len;
                }
                if (s.receivingStream >= 0 && streamOfNode[s.endNode] == s.receivingStream) joins[s.receivingStream]++;
            }
            double[][] junctions = new double[count][];
            for (int k = 0; k < count; k++) junctions[k] = new double[joins[k]];
            java.util.Arrays.fill(joins, 0);
            for (int k = 0; k < count; k++) {
                Stream s = net.streams.get(k);
                int r = s.receivingStream;
                if (r >= 0 && streamOfNode[s.endNode] == r) junctions[r][joins[r]++] = indexOfNode[s.endNode];
            }
            Planform.Field field = Planform.field(paths, levels, lat.width, lat.height, lat.spacing, area, net.terrain, st.flags,
                p.planform, p);
            net.planformRun = new Planform.Run(p.planform, p, lat.width, lat.height, lat.spacing, originX, originZ, net.terrain,
                st.flags, st.kRock, st.rain, field, junctions);
            net.planformRun.deferRelicts = afterBelt || p.entrenched;
            if (p.entrenched) net.entrenched = EntrenchedPlanform.start(st, net.planformRun, paths, levels, area, p);
            // A stream reads only the finished line of the stream it joins: one level at a time, any order within it.
            int[] receiving = new int[count];
            for (int k = 0; k < count; k++) receiving[k] = net.streams.get(k).receivingStream;
            int[] level = buildLevels(receiving);
            int deepest = 0;
            for (int k = 0; k < count; k++) deepest = Math.max(deepest, level[k]);
            try (RowParallel parallel = new RowParallel(threads, factory)) {
                for (int lv = 0; lv <= deepest; lv++) {
                    int size = 0;
                    for (int k = 0; k < count; k++) if (level[k] == lv) size++;
                    int[] ids = new int[size];
                    for (int k = 0, o = 0; k < count; k++) if (level[k] == lv) ids[o++] = k;
                    parallel.forTasks(size, t -> net.geometry(st, routing, ids[t], originX, originZ, streamOfNode, indexOfNode));
                }
            }
            for (int k = 0; k < count; k++) {
                Planform.StreamResult r = net.planformRun.results[k];
                if (r == null) continue;
                net.cutoffs.addAll(r.cutoffs);
                net.relicts.addAll(r.relicts);
            }
        } else {
            for (int k = 0; k < net.streams.size(); k++) {
                net.geometry(st, routing, k, originX, originZ, streamOfNode, indexOfNode);
            }
        }
        if (classifyTerraces && st.floorRecord != null) {
            net.terraces = TerraceClasses.classify(st, routing, net, streamOfNode, indexOfNode, net.nodeWater, afterBelt);
        }
        net.state = null;
        net.terrain = null;
        return net;
    }

    void finishBeltRelicts() {
        if (planformRun == null || !planformRun.deferRelicts) return;
        for (int k = 0; k < planformRun.results.length; k++) {
            Planform.StreamResult stream = planformRun.results[k];
            if (stream == null) continue;
            PlanformStream.finishRelicts(planformRun, k, stream);
            relicts.addAll(stream.relicts);
        }
    }

    /** How many streams lie between each stream and its mouth: streams of one level are built in one parallel batch,
     * after the level before (a stream comes after the stream it joins in the list). */
    static int[] buildLevels(int[] receiving) {
        int[] level = new int[receiving.length];
        for (int k = 0; k < receiving.length; k++) {
            int r = receiving[k];
            level[k] = r < 0 ? 0 : level[r] + 1;
        }
        return level;
    }

    private void strahler() {
        int m = reaches.size();
        int[] pending = new int[m];
        int[] maxUp = new int[m];
        int[] countMax = new int[m];
        for (Reach r : reaches) if (r.downstreamReach >= 0) pending[r.downstreamReach]++;
        int[] queue = new int[m];
        int tail = 0;
        for (int k = 0; k < m; k++) if (pending[k] == 0) queue[tail++] = k;
        int head = 0;
        while (head < tail) {
            int k = queue[head++];
            Reach r = reaches.get(k);
            r.order = maxUp[k] == 0 ? 1 : (countMax[k] >= 2 ? maxUp[k] + 1 : maxUp[k]);
            int d = r.downstreamReach;
            if (d < 0) continue;
            if (r.order > maxUp[d]) {
                maxUp[d] = r.order;
                countMax[d] = 1;
            } else if (r.order == maxUp[d]) {
                countMax[d]++;
            }
            if (--pending[d] == 0) queue[tail++] = d;
        }
    }

    /** Node water levels: z - freeboard, never below the receiving water body and never rising downstream. */
    private void waterLevels(ErosionState st) {
        nodeWater = new double[reaches.size()][];
        for (int k = 0; k < reaches.size(); k++) {
            Reach r = reaches.get(k);
            double terminal;
            if (r.oceanMouth) terminal = st.seaLevel;
            else if (r.lakeMouth) terminal = st.lakeLevel[st.lakeId[r.endNode]];
            else if (r.downstreamReach >= 0) terminal = nodeWater[r.downstreamReach][0];
            else throw new IllegalStateException("reach " + k + " ends at node " + r.endNode + " flags " + st.flags[r.endNode]
                + " lakeId " + st.lakeId[r.endNode] + " z " + st.z[r.endNode] + " without a downstream reach");
            int len = r.nodes.length;
            double[] w = new double[len + 1];
            w[len] = terminal;
            for (int q = len - 1; q >= 0; q--) {
                w[q] = Math.max(st.z[r.nodes[q]] - params.freeboard, w[q + 1]);
            }
            nodeWater[k] = w;
        }
    }

    /** Streams from every mouth upstream along the larger reach; tributaries start new streams after their receivers. */
    private void buildStreams(float[] area) {
        int m = reaches.size();
        List<List<Integer>> upstream = new ArrayList<>(m);
        for (int k = 0; k < m; k++) upstream.add(new ArrayList<>());
        for (int k = 0; k < m; k++) {
            Reach r = reaches.get(k);
            if (r.downstreamReach >= 0 && !r.throughLake) upstream.get(r.downstreamReach).add(k);
        }
        List<Integer> starts = new ArrayList<>();
        for (int k = 0; k < m; k++) {
            Reach r = reaches.get(k);
            if (r.downstreamReach < 0 || r.throughLake) starts.add(k);
        }
        int[] receivingOf = new int[m];
        java.util.Arrays.fill(receivingOf, -1);
        for (int head = 0; head < starts.size(); head++) {
            int k = starts.get(head);
            List<Integer> chain = new ArrayList<>();
            int c = k;
            while (true) {
                chain.add(c);
                List<Integer> ups = upstream.get(c);
                if (ups.isEmpty()) break;
                int main = ups.get(0);
                for (int u : ups) {
                    Reach ru = reaches.get(u);
                    Reach rm = reaches.get(main);
                    if (area[ru.nodes[ru.nodes.length - 1]] > area[rm.nodes[rm.nodes.length - 1]]) main = u;
                }
                for (int u : ups) {
                    if (u != main) {
                        starts.add(u);
                        receivingOf[u] = streams.size();
                    }
                }
                c = main;
            }
            java.util.Collections.reverse(chain);
            Stream s = new Stream();
            s.reaches = chain.stream().mapToInt(Integer::intValue).toArray();
            int total = 0;
            for (int r : s.reaches) total += reaches.get(r).nodes.length;
            s.nodes = new int[total];
            int o = 0;
            for (int r : s.reaches) {
                Reach rr = reaches.get(r);
                System.arraycopy(rr.nodes, 0, s.nodes, o, rr.nodes.length);
                o += rr.nodes.length;
                rr.stream = streams.size();
                s.order = Math.max(s.order, rr.order);
            }
            s.endNode = reaches.get(k).endNode;
            s.receivingStream = receivingOf[k];
            streams.add(s);
        }
    }

    private void geometry(ErosionState st, FlowRouting routing, int k, double originX, double originZ,
                          int[] streamOfNode, int[] indexOfNode) {
        Stream sm = streams.get(k);
        Lattice lat = st.lattice;
        Parameters p = params;
        double s = lat.spacing;
        int len = sm.nodes.length;
        int count = len + 1;
        double[][] v = new double[6][count];
        int q = 0;
        for (int r : sm.reaches) {
            Reach rr = reaches.get(r);
            for (int t = 0; t < rr.nodes.length; t++, q++) {
                int node = rr.nodes[t];
                v[0][q] = originX + (node % lat.width) * s;
                v[1][q] = originZ + (node / lat.width) * s;
                v[2][q] = nodeWater[r][t];
                v[3][q] = routing.area[node];
                v[4][q] = (st.flags[node] & NodeFlags.FLOODPLAIN) != 0 ? 1.0 : 0.0;
                v[5][q] = q;
            }
        }
        Reach last = reaches.get(sm.reaches[sm.reaches.length - 1]);
        v[0][len] = originX + (sm.endNode % lat.width) * s;
        v[1][len] = originZ + (sm.endNode / lat.width) * s;
        v[2][len] = nodeWater[sm.reaches[sm.reaches.length - 1]][last.nodes.length];
        v[3][len] = v[3][len - 1];
        v[4][len] = v[4][len - 1];
        v[5][len] = len;
        int fromLake = reaches.get(sm.reaches[0]).fromLake;
        if (fromLake >= 0) v = prependLakeVertex(v, st, fromLake, originX, originZ);
        if (sm.receivingStream >= 0) snapToReceiver(v, sm, streamOfNode, indexOfNode);
        double drop = st.z[sm.nodes[0]] - (last.oceanMouth ? st.seaLevel : st.z[sm.endNode]);
        sm.slope = drop / Math.max(s, len * s);
        v = smoothAndWiggle(v, sm, s);
        v = chaikin(chaikin(v));
        boolean mouth = last.oceanMouth || last.lakeMouth;
        int lake = last.lakeMouth ? st.lakeId[last.endNode] : -1;
        // No third corner cut (revision 3 cut meandered streams once more): the shift is smooth along the line; then every
        // line, meandered or not, has its bends tighter than LINE_MIN_RADIUS_WIDTHS widths relaxed.
        // The widest the band can be at each vertex (width variation and mouth flare included): the underlying line's elbows
        // are relaxed against it first, then the meanders get only the curvature it leaves.
        double[] wide = baseWidths(v);
        double[] wideFlare = flare(v, mouth ? v[0].length - 1 : -1, wide, RELAX_FLARE);
        for (int t = 0; t < wide.length; t++) wide[t] *= RELAX_WIDTH_FACTOR * wideFlare[t];
        v = relax(v, wide, p.meanderMaxSlope, p.meanderWavelengthWidths);
        double[][] axis = v;
        v = shift(v, meanderOffsets(v, sm, wide));
        if (entrenched != null) v = entrenched.handOn(k, sm.nodes[0], axis, v, planformRun);
        else if (planformRun != null) v = planformRun.evolve(k, sm.nodes[0], axis, v);
        int mouthVertex = v[0].length - 1;
        if (mouth) v = extendMouth(v, lake);
        int m = v[0].length;
        double[] w0 = baseWidths(v);
        double[] flare = flare(v, mouth ? mouthVertex : -1, w0, p.mouthFlare);
        // The widest the band can become at each vertex: the bank-zone reach the graded mouth tests with.
        double[] widest = new double[m];
        for (int t = 0; t < m; t++) widest[t] = Math.min(p.mouthFlare * p.maxWidth, w0[t] * (1.0 + p.widthVariation) * flare[t]);
        if (mouth) gradeMouth(v, len, st, last, originX, originZ, widest);
        sm.x = v[0];
        sm.z = v[1];
        sm.water = v[2];
        sm.param = v[5];
        sm.baseWidth = w0;
        sm.mouthVertex = mouthVertex;
        sm.width = widths(v, sm, w0, flare, widest, mouth, lake, last.oceanMouth);
        if (entrenched != null) entrenched.shoulders(k, sm, p.freeboard);
        sm.bed = new double[m];
        double length = 0.0;
        for (int t = 0; t < m; t++) {
            // Depth follows the drainage-area width: a wider bend or mouth is as deep as the reach, not deeper.
            double depth = Math.max(1.0, Math.min(p.maxDepth, p.depthBase + p.depthCoefficient * Math.sqrt(w0[t])));
            sm.bed[t] = sm.water[t] - depth;
            if (t > 0) {
                double dx = sm.x[t] - sm.x[t - 1];
                double dz = sm.z[t] - sm.z[t - 1];
                length += Math.sqrt(dx * dx + dz * dz);
            }
        }
        sm.length = length;
    }

    private double[] baseWidths(double[][] v) {
        Parameters p = params;
        int m = v[0].length;
        double[] w = new double[m];
        for (int t = 0; t < m; t++) w[t] = Math.max(p.minWidth, Math.min(p.maxWidth, p.widthCoefficient * Math.sqrt(v[3][t])));
        return w;
    }

    /**
     * An outlet stream begins on the lake node that spills into its first node, at the lake level; levels below are capped
     * by it so the stream never rises downstream of the lake.
     */
    private double[][] prependLakeVertex(double[][] v, ErosionState st, int lake, double originX, double originZ) {
        int from = lakeExitFrom[lake];
        Lattice lat = st.lattice;
        int count = v[0].length;
        double[][] out = new double[v.length][count + 1];
        for (int a = 0; a < v.length; a++) System.arraycopy(v[a], 0, out[a], 1, count);
        out[0][0] = originX + (from % lat.width) * lat.spacing;
        out[1][0] = originZ + (from / lat.width) * lat.spacing;
        out[2][0] = st.lakeLevel[lake];
        out[3][0] = v[3][0];
        out[4][0] = 0.0;
        out[5][0] = -1.0;
        for (int q = 1; q <= count; q++) out[2][q] = Math.min(out[2][q], out[2][q - 1]);
        return out;
    }

    /**
     * Graded mouth: every vertex from {@code mouthNodes} node spacings above the end on carries the terminal level (sea or lake),
     * so the water surface meets the receiving water at its level before the shore instead of standing above it. The bank
     * zone is measured with the widest band the vertex can get (width variation and mouth flare included).
     */
    private void gradeMouth(double[][] v, int len, ErosionState st, Reach last, double originX, double originZ, double[] widest) {
        int m = v[0].length;
        double terminal = v[2][m - 1];
        int lake = last.lakeMouth ? st.lakeId[last.endNode] : -1;
        Lattice lat = st.lattice;
        double s = lat.spacing;
        double sea = st.seaLevel + 0.01;
        // From the first vertex whose bank zone (plus one node) reaches the receiving water body, the stream is at its level:
        // a river beside the sea or its lake never stands above it at block scale.
        int from = m - 1;
        for (int q = 0; q < m && from == m - 1; q++) {
            if (v[5][q] >= len - params.mouthNodes) {
                from = q;
                break;
            }
            double w = widest[q];
            double reach = 0.5 * w + Math.max(params.bankBlendWidths * w, params.minBankBlocks) + s;
            double cx = (v[0][q] - originX) / s;
            double cz = (v[1][q] - originZ) / s;
            int r = (int) Math.ceil(reach / s);
            int x0 = Math.max(0, (int) Math.floor(cx) - r);
            int x1 = Math.min(lat.width - 1, (int) Math.ceil(cx) + r);
            int z0 = Math.max(0, (int) Math.floor(cz) - r);
            int z1 = Math.min(lat.height - 1, (int) Math.ceil(cz) + r);
            for (int zz = z0; zz <= z1 && from == m - 1; zz++) {
                for (int xx = x0; xx <= x1; xx++) {
                    int j = zz * lat.width + xx;
                    boolean water = lake >= 0 ? st.lakeId[j] == lake
                        : (st.flags[j] & NodeFlags.BASE) != 0 && (st.flags[j] & NodeFlags.WALL) == 0 && st.z[j] <= sea;
                    if (!water) continue;
                    double dx = (xx - cx) * s;
                    double dz = (zz - cz) * s;
                    if (dx * dx + dz * dz <= reach * reach) {
                        from = q;
                        break;
                    }
                }
            }
        }
        for (int q = from; q < m; q++) v[2][q] = terminal;
    }

    /**
     * Moves the stream's mouth onto the receiving stream's polyline: the vertex nearest to the confluence node among those
     * at or below it (within two nodes) whose water is not above the tributary's own terminal water, and takes that water.
     */
    private void snapToReceiver(double[][] v, Stream sm, int[] streamOfNode, int[] indexOfNode) {
        Stream recv = streams.get(sm.receivingStream);
        int last = v[0].length - 1;
        if (streamOfNode[sm.endNode] != sm.receivingStream || recv.x == null) return;
        double from = indexOfNode[sm.endNode];
        int best = -1;
        double bestD = Double.POSITIVE_INFINITY;
        for (int t = 0; t < recv.x.length; t++) {
            if (recv.param[t] < from || recv.param[t] > from + 2.0 || recv.water[t] > v[2][last]) continue;
            double dx = recv.x[t] - v[0][last];
            double dz = recv.z[t] - v[1][last];
            double d = dx * dx + dz * dz;
            if (d < bestD) {
                bestD = d;
                best = t;
            }
        }
        if (best < 0) return;
        v[0][last] = recv.x[best];
        v[1][last] = recv.z[best];
        v[2][last] = recv.water[best];
        sm.joinWater = recv.water[best];
    }

    /**
     * Triangular moving average of the node centres (window shrinking to zero at both ends, so mouths stay put), then a
     * smooth lateral displacement from 1D value noise along the stream, also tapered to zero at the ends.
     */
    private double[][] smoothAndWiggle(double[][] v, Stream sm, double s) {
        Parameters p = params;
        int n = v[0].length;
        double[][] out = new double[v.length][];
        for (int a = 0; a < v.length; a++) out[a] = v[a].clone();
        for (int q = 1; q < n - 1; q++) {
            int h = Math.min(p.smoothingHalfWidth, Math.min(q, n - 1 - q));
            double sx = 0.0;
            double sz = 0.0;
            double sw = 0.0;
            for (int t = -h; t <= h; t++) {
                double wt = h + 1 - Math.abs(t);
                sx += wt * v[0][q + t];
                sz += wt * v[1][q + t];
                sw += wt;
            }
            out[0][q] = sx / sw;
            out[1][q] = sz / sw;
        }
        int seed = p.seed * 31 + sm.nodes[0];
        double[][] res = new double[v.length][];
        for (int a = 0; a < v.length; a++) res[a] = out[a].clone();
        for (int q = 1; q < n - 1; q++) {
            double tx = out[0][q + 1] - out[0][q - 1];
            double tz = out[1][q + 1] - out[1][q - 1];
            double tl = Math.sqrt(tx * tx + tz * tz);
            if (tl == 0.0) continue;
            double taper = Math.min(1.0, Math.min(q, n - 1 - q) / 2.0);
            double noise = 0.7 * (2.0 * ValueNoise.along(seed, q / p.wiggleWavelength) - 1.0)
                + 0.3 * (2.0 * ValueNoise.along(seed + 1, q / (0.43 * p.wiggleWavelength)) - 1.0);
            double off = p.wiggle * s * taper * noise;
            res[0][q] = out[0][q] - tz / tl * off;
            res[1][q] = out[1][q] + tx / tl * off;
        }
        return res;
    }

    /** Chaikin corner cutting on all attribute rows, endpoints fixed. Convex combinations keep monotone rows monotone. */
    static double[][] chaikin(double[][] v) {
        int n = v[0].length;
        if (n < 3) return v;
        int m = 2 * (n - 1);
        double[][] out = new double[v.length][m];
        for (int a = 0; a < v.length; a++) {
            out[a][0] = v[a][0];
            int o = 1;
            for (int q = 0; q < n - 1; q++) {
                if (q > 0) out[a][o++] = 0.75 * v[a][q] + 0.25 * v[a][q + 1];
                if (q < n - 2) out[a][o++] = 0.25 * v[a][q] + 0.75 * v[a][q + 1];
            }
            out[a][m - 1] = v[a][n - 1];
        }
        return out;
    }

    /** A meander shift is at most this share of the radius of the underlying line's bends nearby. */
    static final double MEANDER_FOLD_SHARE = 0.5;
    /** Half-width in vertices of the running minimum and the moving average that make the shift limit a smooth envelope. */
    static final int MEANDER_LIMIT_WINDOW = 8;

    /** The planed floor rises 0.01 per block away from its channel: room counts final terrain up to level + freeboard + this. */
    static final double ROOM_TOLERANCE = 0.25;
    /** Step of the room probe along a normal, blocks. */
    static final double ROOM_STEP = 0.5;
    /** Meanders taper to zero over this many widths at both stream ends (revision 3: one wavelength, 11 widths). */
    static final double MEANDER_TAPER_WIDTHS = 2.0;
    /** Mean sinuosity of the meanders where the room and the radius allow it (1 / the table's down-valley share). */
    static final double SINUOSITY_MEAN = 1.3;
    /** Along-stream variation of the meander wavelength and amplitude (shares either way), and the correlation length of their
     * noise in mean wavelengths (revision 4 round 3). */
    static final double WAVELENGTH_VARIATION = 0.3;
    static final double AMPLITUDE_VARIATION = 0.4;
    static final double WAVELENGTH_NOISE_WAVELENGTHS = 2.5;
    static final double AMPLITUDE_NOISE_WAVELENGTHS = 2.0;
    /** Kinoshita skewness and flatness of the meander curve, as shares of its largest direction angle: theta(phi) = omega
     * (sin phi - SKEW cos 3 phi - FLATNESS sin 3 phi), phi increasing downstream. This sign of the skew puts each apex
     * downstream of its lobe's middle (about 0.15 to 0.2 of the half lobe), so bends lean downstream; the flatness widens the
     * apex a little. */
    static final double KINOSHITA_SKEW = 0.15;
    static final double KINOSHITA_FLATNESS = 0.04;
    /** Smallest bend radius of a meander, in widths (the wave's own radius at its apexes). */
    static final double MEANDER_MIN_RADIUS_WIDTHS = 2.0;
    /** Smallest radius of any drawn line after the meanders, in widths; tighter bends are relaxed (elbows of the lattice path). */
    static final double LINE_MIN_RADIUS_WIDTHS = 1.75;
    static final int RELAX_ROUNDS = 8;
    /** Band width the relaxation holds the radius against, in drawn widths from drainage area: the default width variation and
     * mouth flare at most (constants, so a drawing without them relaxes the same line). */
    static final double RELAX_WIDTH_FACTOR = 1.25;
    static final double RELAX_FLARE = 1.8;
    static final double RELAX_SIGMA_WIDTHS = 1.1;
    /** Width variation: wavelength of its noise in widths, and the |curvature| x width that counts as a bend apex. */
    static final double WIDTH_NOISE_WIDTHS = 5.0;
    static final double WIDTH_APEX_CURVATURE = 0.35;

    /**
     * Kinoshita curve (a sine-generated curve, Langbein and Leopold, with Kinoshita's third harmonics): direction
     * theta(s) = omega (sin phi - KINOSHITA_SKEW cos 3 phi - KINOSHITA_FLATNESS sin 3 phi), phi = 2 pi s / L along the arc s.
     * For each omega of the table: the down-valley wavelength per arc wavelength, the half amplitude across the valley and the
     * smallest radius (L / (2 pi max |d theta / d phi|)) per down-valley wavelength, and the lateral offset at down-valley
     * phase j / SG_SAMPLES normalised to [-1, 1]. Built with StrictMath once.
     */
    static final int SG_OMEGAS = 65;
    static final double SG_OMEGA_MAX = 1.3;
    static final int SG_SAMPLES = 256;
    static final double[] SG_J0 = new double[SG_OMEGAS];
    static final double[] SG_AMP = new double[SG_OMEGAS];
    static final double[] SG_RADIUS = new double[SG_OMEGAS];
    static final double[][] SG_SHAPE = new double[SG_OMEGAS][SG_SAMPLES + 1];

    static {
        int m = 8192;
        double[] xs = new double[m + 1];
        double[] ys = new double[m + 1];
        for (int i = 0; i < SG_OMEGAS; i++) {
            double omega = SG_OMEGA_MAX * (i + 1) / SG_OMEGAS;
            double ymin = 0.0;
            double ymax = 0.0;
            double turn = 0.0;
            for (int k = 1; k <= m; k++) {
                double phi = 2.0 * Math.PI * (k - 0.5) / m;
                double theta = omega * (StrictMath.sin(phi) - KINOSHITA_SKEW * StrictMath.cos(3.0 * phi)
                    - KINOSHITA_FLATNESS * StrictMath.sin(3.0 * phi));
                double dTheta = omega * (StrictMath.cos(phi) + 3.0 * KINOSHITA_SKEW * StrictMath.sin(3.0 * phi)
                    - 3.0 * KINOSHITA_FLATNESS * StrictMath.cos(3.0 * phi));
                turn = Math.max(turn, Math.abs(dTheta));
                xs[k] = xs[k - 1] + StrictMath.cos(theta) / m;
                ys[k] = ys[k - 1] + StrictMath.sin(theta) / m;
                ymin = Math.min(ymin, ys[k]);
                ymax = Math.max(ymax, ys[k]);
            }
            double lambda = xs[m];
            double half = 0.5 * (ymax - ymin);
            double mid = 0.5 * (ymax + ymin);
            SG_J0[i] = lambda;
            SG_AMP[i] = half / lambda;
            SG_RADIUS[i] = 1.0 / (2.0 * Math.PI * turn) / lambda;
            int k = 0;
            for (int j = 0; j <= SG_SAMPLES; j++) {
                double target = lambda * j / SG_SAMPLES;
                while (k < m - 1 && xs[k + 1] < target) k++;
                double f = xs[k + 1] > xs[k] ? Math.max(0.0, Math.min(1.0, (target - xs[k]) / (xs[k + 1] - xs[k]))) : 0.0;
                SG_SHAPE[i][j] = (ys[k] + f * (ys[k + 1] - ys[k]) - mid) / half;
            }
        }
    }

    /** Half amplitude per down-valley wavelength of the curve with sinuosity SINUOSITY_MEAN. */
    static final double SG_AMP_MEAN = sgAt(SG_AMP, sgInvert(SG_J0, 1.0 / SINUOSITY_MEAN, false));

    /** Fractional table index of omega (clamped to the table). */
    static double sgIndex(double omega) {
        return Math.max(0.0, Math.min(SG_OMEGAS - 1.0, omega / SG_OMEGA_MAX * SG_OMEGAS - 1.0));
    }

    static double sgAt(double[] table, double omega) {
        double f = sgIndex(omega);
        int i = Math.min(SG_OMEGAS - 2, (int) f);
        double t = f - i;
        return table[i] + t * (table[i + 1] - table[i]);
    }

    /** Normalised lateral offset of the sine-generated curve of omega at down-valley phase phi (cycles). */
    static double sgShape(double omega, double phi) {
        double f = sgIndex(omega);
        int i = Math.min(SG_OMEGAS - 2, (int) f);
        double t = f - i;
        double p = (phi - Math.floor(phi)) * SG_SAMPLES;
        int j = Math.min(SG_SAMPLES - 1, (int) p);
        double u = p - j;
        double a = SG_SHAPE[i][j] + u * (SG_SHAPE[i][j + 1] - SG_SHAPE[i][j]);
        double b = SG_SHAPE[i + 1][j] + u * (SG_SHAPE[i + 1][j + 1] - SG_SHAPE[i + 1][j]);
        return a + t * (b - a);
    }

    /** The omega in the table range at which table(omega) = value, for a table increasing (up) or decreasing in omega. */
    static double sgInvert(double[] table, double value, boolean up) {
        double lo = SG_OMEGA_MAX / SG_OMEGAS;
        double hi = SG_OMEGA_MAX;
        for (int it = 0; it < 40; it++) {
            double mid = 0.5 * (lo + hi);
            if ((sgAt(table, mid) < value) == up) lo = mid;
            else hi = mid;
        }
        return 0.5 * (lo + hi);
    }

    /**
     * Item A of revision 4: a deterministic Kinoshita meander as a lateral shift along the line's left normal. Per vertex: a
     * down-valley wavelength of meanderWavelengthWidths widths times 1 +- WAVELENGTH_VARIATION and a half amplitude of the
     * SINUOSITY_MEAN curve times 1 +- AMPLITUDE_VARIATION, both from smooth value noise along the stream (correlation about
     * WAVELENGTH_NOISE_WAVELENGTHS and AMPLITUDE_NOISE_WAVELENGTHS wavelengths), at most the amplitude whose curve keeps its
     * smallest radius at least MEANDER_MIN_RADIUS_WIDTHS widths. That half amplitude times a gate on the slope over one
     * wavelength around the vertex and on the width and a smoothstep taper to zero over MEANDER_TAPER_WIDTHS widths at both
     * ends, and at most the room: the larger of the room on the planed floor (both band edges where the final terrain is at
     * most level + freeboard) and revision 3's room ((floodplainWidthFactor - 1) widths times the floodplain share), within
     * meanderAmplitudeWavelengths wavelengths and the fold envelope (D29); and never less than revision 3's own amplitude
     * (rev3Amplitude) where that stays over planed floor and within the radius amplitude. Both are made smooth envelopes over
     * an eighth of a wavelength, and the omega of each vertex is the one whose curve has exactly that amplitude: the room
     * scales the wave, it never clips it, so the direction still varies smoothly along the arc.
     */
    private double[] meanderOffsets(double[][] v, Stream sm, double[] wide) {
        Parameters p = params;
        int n = v[0].length;
        double[] off = new double[n];
        if (n < 4 || !(p.meanderMaxSlope > 0.0) || !(p.meanderAmplitudeWavelengths > 0.0)) return off;
        double[] arc = arc(v);
        double total = arc[n - 1];
        double[] w0 = baseWidths(v);
        double[][] nrm = normals(v);
        int seedNode = sm.nodes[0];
        int noiseSeed = p.seed * 977 + seedNode;
        double phi = FlowRouting.ditherHash(p.seed * 131 + 3, seedNode);
        double[] fp = new double[n];
        for (int q = 0; q < n; q++) {
            double sum = 0.0;
            int c = 0;
            for (int t = Math.max(0, q - 6); t <= Math.min(n - 1, q + 6); t++) {
                sum += v[4][t];
                c++;
            }
            fp[q] = sum / c;
        }
        double[] lambda = new double[n];
        double[] target = new double[n];
        double[] radiusAmp = new double[n];
        double[] half = new double[n];
        double[] bend = new double[n];
        for (int q = 0; q < n; q++) {
            double h = Math.max(1.5, 0.5 * wide[q]);
            bend[q] = Math.abs(menger(v[0], v[1], atOrBefore(arc, arc[q] - h), q, atOrAfter(arc, arc[q] + h)));
        }
        bend = movingAverage(bend, arc, wide);
        double tl = 0.0;
        double ta = 0.0;
        for (int q = 0; q < n; q++) {
            double base = p.meanderWavelengthWidths * w0[q];
            if (q > 0) {
                double da = arc[q] - arc[q - 1];
                tl += da / (WAVELENGTH_NOISE_WAVELENGTHS * base);
                ta += da / (AMPLITUDE_NOISE_WAVELENGTHS * base);
            }
            lambda[q] = base * (1.0 + WAVELENGTH_VARIATION * (2.0 * ValueNoise.along(noiseSeed, tl) - 1.0));
            double share = SG_AMP_MEAN * (1.0 + AMPLITUDE_VARIATION * (2.0 * ValueNoise.along(noiseSeed + 1, ta) - 1.0));
            half[q] = 0.5 * lambda[q];
            // The curve's smallest radius: at least MEANDER_MIN_RADIUS_WIDTHS widths, and within the curvature the underlying
            // line leaves under LINE_MIN_RADIUS_WIDTHS widest bands. radiusAmp is the largest amplitude that keeps it.
            double budget = 1.0 / (LINE_MIN_RADIUS_WIDTHS * wide[q]) - bend[q];
            if (!(budget > 0.0)) continue;
            double radius = Math.max(MEANDER_MIN_RADIUS_WIDTHS * w0[q], 1.0 / budget);
            radiusAmp[q] = sgAt(SG_AMP, sgInvert(SG_RADIUS, radius / lambda[q], false)) * lambda[q];
            if (radius / lambda[q] > SG_RADIUS[0]) radiusAmp[q] *= SG_RADIUS[0] / (radius / lambda[q]);
            target[q] = Math.min(Math.min(share, p.meanderAmplitudeWavelengths) * lambda[q], radiusAmp[q]);
        }
        double[] gate = new double[n];
        for (int q = 0; q < n; q++) {
            double slope = slopeOver(v[2], arc, q, lambda[q]);
            double gs = clamp01((p.meanderMaxSlope - slope) / (0.25 * p.meanderMaxSlope));
            double gw = clamp01((w0[q] - 0.75 * p.meanderMinWidth) / (0.5 * p.meanderMinWidth));
            gate[q] = gs * gw;
        }
        gate = movingAverage(gate, arc, half);
        double[] fold = foldLimit(v);
        double[] rev3 = rev3Amplitude(v, sm, arc, w0, fp, fold, noiseSeed);
        double[] amp = new double[n];
        double[] floor3 = new double[n];
        boolean any = false;
        for (int q = 0; q < n; q++) {
            double t = clamp01(Math.min(arc[q], total - arc[q]) / (MEANDER_TAPER_WIDTHS * w0[q]));
            double want = target[q] * gate[q] * t * t * (3.0 - 2.0 * t);
            if (!(want > 0.0) && !(rev3[q] > 0.0)) continue;
            double probe = want + 0.5 * w0[q] + ROOM_STEP;
            double left = room(v[0][q], v[1][q], nrm[0][q], nrm[1][q], v[2][q], probe, -1, false);
            double right = room(v[0][q], v[1][q], -nrm[0][q], -nrm[1][q], v[2][q], probe, -1, false);
            double floorRoom = Math.max(0.0, Math.min(left, right) - 0.5 * w0[q]);
            double old = rev3[q];
            // Revision 3's room, as far as the band stays over planed floor (FLOODPLAIN nodes or terrain within the limit).
            double rev3Room = (p.floodplainWidthFactor - 1.0) * w0[q] * fp[q];
            if (rev3Room > floorRoom) {
                double fl = room(v[0][q], v[1][q], nrm[0][q], nrm[1][q], v[2][q], rev3Room + 0.5 * w0[q] + ROOM_STEP, -2, false);
                double fr = room(v[0][q], v[1][q], -nrm[0][q], -nrm[1][q], v[2][q], rev3Room + 0.5 * w0[q] + ROOM_STEP, -2, false);
                rev3Room = Math.min(rev3Room, Math.max(0.0, Math.min(fl, fr) - 0.5 * w0[q]));
            }
            double limit = Math.min(Math.max(floorRoom, rev3Room), Math.min((p.floodplainWidthFactor - 1.0) * w0[q], fold[q]));
            amp[q] = Math.max(0.0, Math.min(want, limit));
            // Never less than revision 3's own meander here, as far as it stays over planed floor and keeps the radius rule.
            floor3[q] = Math.min(Math.min(old, rev3Room), radiusAmp[q]);
            any |= amp[q] > 0.0 || floor3[q] > 0.0;
        }
        if (!any) return off;
        double[] eighth = new double[n];
        for (int q = 0; q < n; q++) eighth[q] = 0.125 * lambda[q];
        amp = envelope(amp, arc, eighth);
        floor3 = envelope(floor3, arc, eighth);
        for (int q = 0; q < n; q++) amp[q] = Math.max(amp[q], floor3[q]);
        for (int q = 0; q < n; q++) {
            if (q > 0) phi += (arc[q] - arc[q - 1]) / lambda[q];
            if (!(amp[q] > 0.0)) continue;
            double omega = sgInvert(SG_AMP, Math.min(amp[q] / lambda[q], SG_AMP[SG_OMEGAS - 1]), true);
            off[q] = amp[q] * sgShape(omega, phi);
        }
        return off;
    }

    /** Revision 3's meander amplitude terms (amplitude 0.09 wavelengths, gate 9 to 15 blocks wide, whole-stream slope). */
    static final double REV3_AMPLITUDE_WAVELENGTHS = 0.09;
    static final double REV3_MIN_WIDTH = 12.0;

    /**
     * The amplitude revision 3 gave each vertex (its sine meander, ChannelNetwork.meander of revision 3): 0.09 drifting
     * wavelengths x 0.5 to 1.3, within (floodplainWidthFactor - 1) widths, times the floodplain share and the 9-to-15-block
     * width gate, tapered over one wavelength, within the fold envelope; only on streams whose mean slope is below
     * meanderMaxSlope. The floor that round 2's meanders never go below where the planed floor allows.
     */
    private double[] rev3Amplitude(double[][] v, Stream sm, double[] arc, double[] w0, double[] fp, double[] fold, int noiseSeed) {
        Parameters p = params;
        int n = v[0].length;
        double[] out = new double[n];
        if (!(sm.slope < p.meanderMaxSlope)) return out;
        double total = arc[n - 1];
        for (int q = 0; q < n; q++) {
            double baseLambda = p.meanderWavelengthWidths * w0[q];
            double lambda = baseLambda * (0.7 + 0.6 * ValueNoise.along(noiseSeed, arc[q] / (2.5 * baseLambda)));
            double room = Math.max(0.0, p.floodplainWidthFactor * w0[q] - w0[q]);
            double ampFactor = 0.5 + 0.8 * ValueNoise.along(noiseSeed + 1, arc[q] / (3.0 * baseLambda));
            double gate = clamp01((w0[q] - 0.75 * REV3_MIN_WIDTH) / (0.5 * REV3_MIN_WIDTH));
            double a = Math.min(REV3_AMPLITUDE_WAVELENGTHS * lambda * ampFactor, room) * fp[q] * gate;
            double taper = Math.min(1.0, Math.min(arc[q], total - arc[q]) / lambda);
            out[q] = Math.min(a * taper * taper * (3.0 - 2.0 * taper), fold[q]);
        }
        return out;
    }

    /**
     * Bends tighter than LINE_MIN_RADIUS_WIDTHS widths (radius of the circle through the points half a width, at least 1.5
     * blocks, of arc before and after) are relaxed: a weight that is 1 where the bend is too tight (spread over one width each
     * side and smoothed, times the meanders' slope gate: gentle reaches only) blends the line toward its Gaussian smoothing with
     * sigma RELAX_SIGMA_WIDTHS widths (the line continued
     * past its ends by point reflection), for at most RELAX_ROUNDS rounds. The ends stay; rows other than the position stay with their vertex, so levels keep their order.
     */
    private static double[][] relax(double[][] v, double[] wide, double maxSlope, double wavelengthWidths) {
        int n = v[0].length;
        if (n < 3) return v;
        double[][] out = new double[v.length][];
        for (int a = 0; a < v.length; a++) out[a] = v[a].clone();
        double[] weight = new double[n];
        double[] reach = new double[n];
        // Only gentle reaches (the meanders' slope gate): pulling a steep reach's hairpin together would join its two legs,
        // whose levels differ by the fall between them.
        double[] gentle = new double[n];
        double[] arc0 = arc(v);
        for (int q = 0; q < n; q++) {
            double slope = slopeOver(v[2], arc0, q, wavelengthWidths * wide[q] / RELAX_WIDTH_FACTOR);
            gentle[q] = maxSlope > 0.0 ? clamp01((maxSlope - slope) / (0.25 * maxSlope)) : 0.0;
        }
        for (int round = 0; round < RELAX_ROUNDS; round++) {
            double[] arc = arc(out);
            boolean any = false;
            for (int q = 0; q < n; q++) {
                weight[q] = 0.0;
                reach[q] = wide[q];
                if (q == 0 || q == n - 1) continue;
                double h = Math.max(1.5, 0.5 * wide[q]);
                int a = atOrBefore(arc, arc[q] - h);
                int b = atOrAfter(arc, arc[q] + h);
                double k = Math.abs(menger(out[0], out[1], a, q, b));
                if (gentle[q] > 0.0 && k * LINE_MIN_RADIUS_WIDTHS * wide[q] > 1.0) {
                    weight[q] = 1.0;
                    any = true;
                }
            }
            if (!any) break;
            double[] spread = new double[n];
            for (int q = 0; q < n; q++) {
                if (weight[q] == 0.0) continue;
                for (int t = atOrAfter(arc, arc[q] - reach[q]); t <= atOrBefore(arc, arc[q] + reach[q]); t++) spread[t] = 1.0;
            }
            spread = movingAverage(spread, arc, reach);
            double[] nx = out[0].clone();
            double[] nz = out[1].clone();
            double total = arc[n - 1];
            for (int q = 1; q < n - 1; q++) {
                double f = spread[q] * gentle[q];
                if (f == 0.0) continue;
                double sigma = RELAX_SIGMA_WIDTHS * wide[q];
                double sx = 0.0;
                double sz = 0.0;
                double sw = 0.0;
                for (int t = atOrAfter(arc, arc[q] - 2.0 * sigma); t <= atOrBefore(arc, arc[q] + 2.0 * sigma); t++) {
                    double d = (arc[t] - arc[q]) / sigma;
                    double g = StrictMath.exp(-0.5 * d * d);
                    sx += g * out[0][t];
                    sz += g * out[1][t];
                    sw += g;
                }
                // Beyond either end the line continues as its point reflection through the end vertex (ends stay, no hook).
                for (int t = 1; t < n && arc[t] + arc[q] <= 2.0 * sigma; t++) {
                    double d = (arc[t] + arc[q]) / sigma;
                    double g = StrictMath.exp(-0.5 * d * d);
                    sx += g * (2.0 * out[0][0] - out[0][t]);
                    sz += g * (2.0 * out[1][0] - out[1][t]);
                    sw += g;
                }
                for (int t = n - 2; t >= 0 && (total - arc[t]) + (total - arc[q]) <= 2.0 * sigma; t--) {
                    double d = ((total - arc[t]) + (total - arc[q])) / sigma;
                    double g = StrictMath.exp(-0.5 * d * d);
                    sx += g * (2.0 * out[0][n - 1] - out[0][t]);
                    sz += g * (2.0 * out[1][n - 1] - out[1][t]);
                    sw += g;
                }
                nx[q] = out[0][q] + f * (sx / sw - out[0][q]);
                nz[q] = out[1][q] + f * (sz / sw - out[1][q]);
            }
            out[0] = nx;
            out[1] = nz;
        }
        return out;
    }

    /** The line moved by off[q] along its left normal at each vertex. */
    private static double[][] shift(double[][] v, double[] off) {
        double[][] nrm = normals(v);
        double[][] out = new double[v.length][];
        for (int a = 0; a < v.length; a++) out[a] = v[a].clone();
        for (int q = 0; q < off.length; q++) {
            out[0][q] = v[0][q] + nrm[0][q] * off[q];
            out[1][q] = v[1][q] + nrm[1][q] * off[q];
        }
        return out;
    }

    /**
     * Item D of revision 4: the line continues straight on from its end (the direction over its last mouth width) for
     * mouthExtensionWidths mouth widths into the receiving sea or lake, at the terminal level, as far as all four corner nodes
     * of the lattice cell under each new vertex, and under every point of the band that vertex adds at the widest the band
     * can be there (bandOverWater), are that water body. The band's round cap then lies in the water without cutting land.
     */
    private double[][] extendMouth(double[][] v, int lake) {
        Parameters p = params;
        int m = v[0].length;
        double[] arc = arc(v);
        double wEnd = Math.max(p.minWidth, Math.min(p.maxWidth, p.widthCoefficient * Math.sqrt(v[3][m - 1])));
        int back = atOrBefore(arc, arc[m - 1] - Math.min(wEnd, 0.5 * arc[m - 1]));
        double dx = v[0][m - 1] - v[0][back];
        double dz = v[1][m - 1] - v[1][back];
        double dl = Math.sqrt(dx * dx + dz * dz);
        double length = p.mouthExtensionWidths * wEnd;
        if (!(dl > 0.0) || !(length > 0.0)) return v;
        int steps = Math.max(1, (int) Math.ceil(length / 3.0));
        // The widest the band can be on the extension (width variation and flare): the whole band must lie over the water.
        double hw = 0.5 * Math.min(p.mouthFlare * p.maxWidth, wEnd * (1.0 + p.widthVariation) * p.mouthFlare);
        int accepted = 0;
        for (int i = 1; i <= steps; i++) {
            double t = length * i / steps;
            if (!receivingWater(v[0][m - 1] + dx / dl * t, v[1][m - 1] + dz / dl * t, lake)) break;
            if (!bandOverWater(v[0][m - 1], v[1][m - 1], dx / dl, dz / dl, length * (i - 1) / steps, t, hw, lake)) break;
            accepted = i;
        }
        if (accepted == 0) return v;
        double[][] out = new double[v.length][m + accepted];
        for (int a = 0; a < v.length; a++) System.arraycopy(v[a], 0, out[a], 0, m);
        for (int i = 1; i <= accepted; i++) {
            double t = length * i / steps;
            int q = m - 1 + i;
            out[0][q] = v[0][m - 1] + dx / dl * t;
            out[1][q] = v[1][m - 1] + dz / dl * t;
            out[2][q] = v[2][m - 1];
            out[3][q] = v[3][m - 1];
            out[4][q] = v[4][m - 1];
            // Beyond the window a tributary's snap searches (param from + 2), so no tributary ends in the receiving water.
            out[5][q] = v[5][m - 1] + 3.0 + i;
        }
        return out;
    }

    /**
     * True when the band an extension vertex adds lies over the receiving water: every probe point, a quarter of a node spacing
     * apart, within half-width hw of the extended line between arc a and arc b from the mouth vertex (x, z) along (ux, uz), or
     * within hw of the vertex at b, passes receivingWater; points within hw of the mouth vertex itself are skipped (the band
     * has that cap without an extension).
     */
    private boolean bandOverWater(double x, double z, double ux, double uz, double a, double b, double hw, int lake) {
        double step = 0.25 * state.lattice.spacing;
        int ns = (int) Math.ceil((b + hw - a) / step);
        int nn = (int) Math.ceil(2.0 * hw / step);
        for (int i = 0; i <= ns; i++) {
            double s = Math.min(b + hw, a + i * step);
            for (int k = 0; k <= nn; k++) {
                double n = Math.min(hw, -hw + k * step);
                if (s * s + n * n <= hw * hw) continue;
                if (s > b && (s - b) * (s - b) + n * n > hw * hw) continue;
                if (!receivingWater(x + ux * s - uz * n, z + uz * s + ux * n, lake)) return false;
            }
        }
        return true;
    }

    /** True when every corner node of the lattice cell under (x, z) is lake {@code lake}, or open sea when lake < 0. */
    private boolean receivingWater(double x, double z, int lake) {
        Lattice lat = state.lattice;
        int i = (int) Math.floor((x - gridX) / lat.spacing);
        int j = (int) Math.floor((z - gridZ) / lat.spacing);
        if (i < 0 || j < 0 || i + 1 >= lat.width || j + 1 >= lat.height) return false;
        for (int c = 0; c < 4; c++) {
            int node = (j + (c >> 1)) * lat.width + i + (c & 1);
            byte f = state.flags[node];
            boolean water = lake >= 0 ? (f & NodeFlags.LAKE) != 0 && state.lakeId[node] == lake
                : (f & NodeFlags.BASE) != 0 && (f & NodeFlags.WALL) == 0 && state.z[node] <= state.seaLevel + 0.01;
            if (!water) return false;
        }
        return true;
    }

    /** Item D: width factor 1 up to mouthFlareWidths mouth widths above the mouth vertex, then a smoothstep to mouthFlare there,
     * mouthFlare on the extension; all 1 without a mouth (mouthVertex < 0). */
    private double[] flare(double[][] v, int mouthVertex, double[] w0, double factor) {
        Parameters p = params;
        int m = v[0].length;
        double[] f = new double[m];
        java.util.Arrays.fill(f, 1.0);
        if (mouthVertex < 0) return f;
        double reach = p.mouthFlareWidths * w0[mouthVertex];
        double d = 0.0;
        for (int q = mouthVertex; q >= 0; q--) {
            if (q < mouthVertex) {
                double dx = v[0][q + 1] - v[0][q];
                double dz = v[1][q + 1] - v[1][q];
                d += Math.sqrt(dx * dx + dz * dz);
            }
            if (!(d < reach)) break;
            double t = 1.0 - d / reach;
            f[q] = 1.0 + (factor - 1.0) * t * t * (3.0 - 2.0 * t);
        }
        for (int q = mouthVertex + 1; q < m; q++) f[q] = factor;
        return f;
    }

    /**
     * Item B of revision 4 (with the flare of item D): w = w0 (1 + widthVariation x m) x flare, where m in [-1, 1] mixes
     * along-stream value noise (wavelength about WIDTH_NOISE_WIDTHS widths), the bend at the vertex against the mean bend
     * nearby (wider at apexes, narrower on straight runs) and the slope over one wavelength against the mean slope nearby
     * (narrower on steeper links), averaged over one width each side. A band wider than w0 stays within the room on the
     * planed floor at the vertex (both edges where the final terrain is at most level + freeboard; at the terminal level the
     * receiving water counts as room) and never falls below w0 by that limit; no width is below minWidth.
     */
    private double[] widths(double[][] v, Stream sm, double[] w0, double[] flare, double[] widest, boolean mouth, int lake,
                            boolean ocean) {
        Parameters p = params;
        int m = v[0].length;
        double[] arc = arc(v);
        double[][] nrm = normals(v);
        double terminal = v[2][m - 1];
        double[] cap = new double[m];
        for (int q = 0; q < m; q++) {
            if (!(widest[q] > w0[q])) {
                cap[q] = w0[q];
                continue;
            }
            boolean atTerminal = mouth && v[2][q] <= terminal;
            int allowLake = atTerminal ? lake : -1;
            boolean allowSea = atTerminal && ocean;
            double probe = 0.5 * widest[q] + ROOM_STEP;
            double left = room(v[0][q], v[1][q], nrm[0][q], nrm[1][q], v[2][q], probe, allowLake, allowSea);
            double right = room(v[0][q], v[1][q], -nrm[0][q], -nrm[1][q], v[2][q], probe, allowLake, allowSea);
            cap[q] = Math.max(w0[q], 2.0 * Math.min(left, right));
        }
        cap = envelope(cap, arc, w0);
        double[] lam = new double[m];
        double[] quarter = new double[m];
        double[] twoLam = new double[m];
        for (int q = 0; q < m; q++) {
            lam[q] = p.meanderWavelengthWidths * w0[q];
            quarter[q] = 0.25 * lam[q];
            twoLam[q] = 2.0 * lam[q];
        }
        int noiseSeed = p.seed * 613 + sm.nodes[0];
        double[] noise = new double[m];
        double[] bend = new double[m];
        double[] slope = new double[m];
        double phase = 0.0;
        for (int q = 0; q < m; q++) {
            if (q > 0) phase += (arc[q] - arc[q - 1]) / (WIDTH_NOISE_WIDTHS * w0[q]);
            noise[q] = 2.0 * ValueNoise.along(noiseSeed, phase) - 1.0;
            double k = menger(v[0], v[1], atOrBefore(arc, arc[q] - quarter[q]), q, atOrAfter(arc, arc[q] + quarter[q]));
            bend[q] = clamp01(Math.abs(k) * w0[q] / WIDTH_APEX_CURVATURE);
            slope[q] = slopeOver(v[2], arc, q, lam[q]);
        }
        double[] bendMean = movingAverage(bend, arc, lam);
        double[] slopeMean = movingAverage(slope, arc, twoLam);
        double[] f = new double[m];
        for (int q = 0; q < m; q++) {
            double c = Math.max(-1.0, Math.min(1.0, 2.0 * (bend[q] - bendMean[q])));
            double s = Math.max(-1.0, Math.min(1.0, (slope[q] - slopeMean[q]) / (slopeMean[q] + 0.005)));
            f[q] = 1.0 + p.widthVariation * Math.max(-1.0, Math.min(1.0, 0.4 * noise[q] + 0.4 * c - 0.4 * s));
        }
        f = movingAverage(f, arc, w0);
        double[] w = new double[m];
        for (int q = 0; q < m; q++) {
            double want = w0[q] * f[q] * flare[q];
            if (want > w0[q]) want = Math.max(w0[q], Math.min(want, cap[q]));
            w[q] = Math.max(p.minWidth, want);
        }
        return w;
    }

    /**
     * Distance from (x, z) along the unit direction (nx, nz), probed every ROOM_STEP blocks up to max, over which every probe
     * point is open: not a wall, not a lake other than {@code lake}, not open sea unless {@code sea}, and with the final
     * terrain B(zFinal) (the planed surface the reader damps floors toward) at most level + freeboard + ROOM_TOLERANCE.
     */
    private double room(double x, double z, double nx, double nz, double level, double max, int lake, boolean sea) {
        double limit = level + params.freeboard + ROOM_TOLERANCE;
        double good = 0.0;
        for (double t = 0.0; t <= max; t += ROOM_STEP) {
            if (!open(x + nx * t, z + nz * t, limit, lake, sea)) return good;
            good = t;
        }
        return good;
    }

    private boolean open(double x, double z, double limit, int lake, boolean sea) {
        Lattice lat = state.lattice;
        double u = (x - gridX) / lat.spacing;
        double w = (z - gridZ) / lat.spacing;
        if (!(u >= 1.0 && w >= 1.0 && u <= lat.width - 2.0 && w <= lat.height - 2.0)) return false;
        int node = (int) Math.floor(w + 0.5) * lat.width + (int) Math.floor(u + 0.5);
        byte f = state.flags[node];
        if ((f & NodeFlags.WALL) != 0) return false;
        // lake == -2: the planed floor test of revision 3's room; a FLOODPLAIN node counts as floor.
        if (lake == -2 && (f & (NodeFlags.FLOODPLAIN | NodeFlags.LAKE | NodeFlags.BASE)) == NodeFlags.FLOODPLAIN) return true;
        if ((f & NodeFlags.LAKE) != 0) return lake >= 0 && state.lakeId[node] == lake;
        if ((f & NodeFlags.BASE) != 0 && state.z[node] <= state.seaLevel + 0.01) return sea;
        return terrainAt(u, w) <= limit;
    }

    /** Cubic B-spline of the final elevation at fractional lattice coordinates, as the reader samples zFinal. */
    private double terrainAt(double u, double w) {
        Lattice lat = state.lattice;
        int iu = (int) Math.floor(u);
        int iv = (int) Math.floor(w);
        double a = u - iu;
        double b = w - iv;
        double a2 = a * a;
        double b2 = b * b;
        double ra = 1.0 - a;
        double rb = 1.0 - b;
        double u0 = ra * ra * ra / 6.0;
        double u1 = (3.0 * a2 * a - 6.0 * a2 + 4.0) / 6.0;
        double u2 = (-3.0 * a2 * a + 3.0 * a2 + 3.0 * a + 1.0) / 6.0;
        double u3 = a2 * a / 6.0;
        double sum = 0.0;
        for (int k = 0; k < 4; k++) {
            double wk = k == 0 ? rb * rb * rb / 6.0 : k == 1 ? (3.0 * b2 * b - 6.0 * b2 + 4.0) / 6.0
                : k == 2 ? (-3.0 * b2 * b + 3.0 * b2 + 3.0 * b + 1.0) / 6.0 : b2 * b / 6.0;
            int row = Math.max(0, Math.min(lat.height - 1, iv - 1 + k)) * lat.width;
            int c0 = Math.max(0, Math.min(lat.width - 1, iu - 1));
            int c1 = Math.max(0, Math.min(lat.width - 1, iu));
            int c2 = Math.max(0, Math.min(lat.width - 1, iu + 1));
            int c3 = Math.max(0, Math.min(lat.width - 1, iu + 2));
            sum += wk * (u0 * terrain[row + c0] + u1 * terrain[row + c1] + u2 * terrain[row + c2] + u3 * terrain[row + c3]);
        }
        return sum;
    }

    static double[] arc(double[][] v) {
        int n = v[0].length;
        double[] arc = new double[n];
        for (int q = 1; q < n; q++) {
            double dx = v[0][q] - v[0][q - 1];
            double dz = v[1][q] - v[1][q - 1];
            arc[q] = arc[q - 1] + Math.sqrt(dx * dx + dz * dz);
        }
        return arc;
    }

    /** Unit left normal (-tz, tx) of the central-difference tangent at every vertex; zero where the tangent vanishes. */
    static double[][] normals(double[][] v) {
        int n = v[0].length;
        double[][] out = new double[2][n];
        for (int q = 0; q < n; q++) {
            int a = Math.max(0, q - 1);
            int b = Math.min(n - 1, q + 1);
            double tx = v[0][b] - v[0][a];
            double tz = v[1][b] - v[1][a];
            double tl = Math.sqrt(tx * tx + tz * tz);
            if (tl == 0.0) continue;
            out[0][q] = -tz / tl;
            out[1][q] = tx / tl;
        }
        return out;
    }

    /** Signed Menger curvature of the points a, q, b (positive when the line turns toward its left normal); 0 when degenerate. */
    static double menger(double[] x, double[] z, int a, int q, int b) {
        if (a == q || b == q) return 0.0;
        double ax = x[q] - x[a];
        double az = z[q] - z[a];
        double bx = x[b] - x[q];
        double bz = z[b] - z[q];
        double cx = x[b] - x[a];
        double cz = z[b] - z[a];
        double d = Math.sqrt(ax * ax + az * az) * Math.sqrt(bx * bx + bz * bz) * Math.sqrt(cx * cx + cz * cz);
        return d > 0.0 ? 2.0 * (ax * bz - az * bx) / d : 0.0;
    }

    /** Largest index whose arc length is at most t (0 when none). */
    static int atOrBefore(double[] arc, double t) {
        int lo = 0;
        int hi = arc.length - 1;
        if (arc[0] > t) return 0;
        while (lo < hi) {
            int mid = (lo + hi + 1) >>> 1;
            if (arc[mid] <= t) lo = mid;
            else hi = mid - 1;
        }
        return lo;
    }

    /** Smallest index whose arc length is at least t (the last index when none). */
    static int atOrAfter(double[] arc, double t) {
        int lo = 0;
        int hi = arc.length - 1;
        if (arc[hi] < t) return hi;
        while (lo < hi) {
            int mid = (lo + hi) >>> 1;
            if (arc[mid] >= t) hi = mid;
            else lo = mid + 1;
        }
        return lo;
    }

    /** Drop of the (non-rising) water over the arc window of length span centred on vertex q, per block of that window. */
    static double slopeOver(double[] water, double[] arc, int q, double span) {
        double a = Math.max(0.0, arc[q] - 0.5 * span);
        double b = Math.min(arc[arc.length - 1], arc[q] + 0.5 * span);
        if (!(b > a)) return 0.0;
        return (valueAt(water, arc, a) - valueAt(water, arc, b)) / (b - a);
    }

    static double valueAt(double[] val, double[] arc, double t) {
        int i = atOrBefore(arc, t);
        if (i >= arc.length - 1) return val[arc.length - 1];
        double d = arc[i + 1] - arc[i];
        double f = d > 0.0 ? Math.max(0.0, Math.min(1.0, (t - arc[i]) / d)) : 0.0;
        return val[i] + f * (val[i + 1] - val[i]);
    }

    /** Mean of val over the vertices within radius[q] of arc length from vertex q. */
    static double[] movingAverage(double[] val, double[] arc, double[] radius) {
        int n = val.length;
        double[] sum = new double[n + 1];
        for (int q = 0; q < n; q++) sum[q + 1] = sum[q] + val[q];
        double[] out = new double[n];
        for (int q = 0; q < n; q++) {
            int lo = atOrAfter(arc, arc[q] - radius[q]);
            int hi = atOrBefore(arc, arc[q] + radius[q]);
            if (hi < lo) {
                out[q] = val[q];
                continue;
            }
            out[q] = (sum[hi + 1] - sum[lo]) / (hi - lo + 1);
        }
        return out;
    }

    /**
     * A smooth limit never above val: the running minimum within radius[q], then its moving average over the same window,
     * then at most val[q] (the windows differ where the radius changes along the stream).
     */
    static double[] envelope(double[] val, double[] arc, double[] radius) {
        int n = val.length;
        double[] low = new double[n];
        for (int q = 0; q < n; q++) {
            int lo = atOrAfter(arc, arc[q] - radius[q]);
            int hi = atOrBefore(arc, arc[q] + radius[q]);
            double m = val[q];
            for (int t = lo; t <= hi; t++) m = Math.min(m, val[t]);
            low[q] = m;
        }
        double[] out = movingAverage(low, arc, radius);
        for (int q = 0; q < n; q++) out[q] = Math.min(out[q], val[q]);
        return out;
    }

    static double clamp01(double t) {
        return t <= 0.0 ? 0.0 : t >= 1.0 ? 1.0 : t;
    }

    static double square(double t) {
        return t * t;
    }

    /**
     * Largest meander amplitude per vertex: MEANDER_FOLD_SHARE times the bend radius of the line, divided by 1.3 (the peak of
     * the shift with its second harmonic), as a running minimum over MEANDER_LIMIT_WINDOW vertices on each side followed by
     * a moving average of the same width. The average of values that are each at most the limit nearby stays below it.
     */
    static double[] foldLimit(double[][] v) {
        int n = v[0].length;
        int w = MEANDER_LIMIT_WINDOW;
        double[] raw = new double[n];
        for (int q = 0; q < n; q++) {
            double k = Math.abs(curvature(v, q, 2));
            raw[q] = k > 0.0 ? MEANDER_FOLD_SHARE / k / 1.3 : Double.MAX_VALUE;
        }
        double[] low = new double[n];
        for (int q = 0; q < n; q++) {
            double m = Double.MAX_VALUE;
            for (int t = Math.max(0, q - w); t <= Math.min(n - 1, q + w); t++) m = Math.min(m, raw[t]);
            low[q] = m;
        }
        double[] out = new double[n];
        for (int q = 0; q < n; q++) {
            double sum = 0.0;
            int c = 0;
            for (int t = Math.max(0, q - w); t <= Math.min(n - 1, q + w); t++) {
                sum += Math.min(low[t], 1.0e6);
                c++;
            }
            out[q] = sum / c;
        }
        return out;
    }

    /**
     * Signed curvature of polyline v at vertex q from vertices q - k and q + k (clamped to the ends): turning angle over the
     * mean of the two chord lengths; positive when the line turns toward the side a positive meander shift moves to.
     */
    static double curvature(double[][] v, int q, int k) {
        int n = v[0].length;
        int a = Math.max(0, q - k);
        int b = Math.min(n - 1, q + k);
        double ax = v[0][q] - v[0][a];
        double az = v[1][q] - v[1][a];
        double bx = v[0][b] - v[0][q];
        double bz = v[1][b] - v[1][q];
        double la = Math.sqrt(ax * ax + az * az);
        double lb = Math.sqrt(bx * bx + bz * bz);
        if (la == 0.0 || lb == 0.0) return 0.0;
        return StrictMath.atan2(ax * bz - az * bx, ax * bx + az * bz) / (0.5 * (la + lb));
    }
}
