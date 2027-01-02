package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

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
        ChannelStarts.Environment sources;
        GlacierBasins glaciers;
        CourseTerrain.Climate courseClimate;
        List<RiverFans.Fan> courseFans = List.of();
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
        /** Applies the native Standard hydraulic dimensions and epoch-owned channel geometry. */
        public boolean c4Hydraulics;
        /** Draws natural courses over the finished network, see {@link RiverCourses}. With {@link #c4Hydraulics} they follow the approaches
         * of the epochs. Without it the network keeps to the links of its lattice until its caller calls {@link ChannelNetwork#drawCourses}. */
        public boolean naturalCourses;
        /** Hydraulic dimensions for a network without {@link #c4Hydraulics}, whose geometry stays that of its lattice. */
        public boolean widthLaw;

        /** Whether width and depth follow the hydraulic law of {@link WidthLaw} and not the coefficients. */
        boolean hydraulicLaw() { return c4Hydraulics || widthLaw; }

        double baseWidth(double weightedArea) {
            return hydraulicLaw() ? WidthLaw.hydraulicWidth(weightedArea) : WidthLaw.coefficientWidth(this, weightedArea);
        }

        /** Width in blocks of a river with the native hydraulic dimensions, from its catchment in blocks^2. */
        static double hydraulicWidth(double weightedArea) { return WidthLaw.hydraulicWidth(weightedArea); }

        double baseDepth(double weightedArea, double width) {
            return hydraulicLaw() ? WidthLaw.hydraulicDepth(weightedArea) : WidthLaw.coefficientDepth(this, width);
        }

        double baseWidthLimit() { return hydraulicLaw() ? WidthLaw.MAX_WIDTH_BLOCKS : maxWidth; }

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
            if (c4Hydraulics) m.put("c4Hydraulics", 1);
            if (naturalCourses) m.put("naturalCourses", 1);
            if (widthLaw) m.put("widthLaw", 1);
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
                case "c4Hydraulics" -> {
                    if (!(v == 0 || v == 1)) throw new IllegalArgumentException("c4Hydraulics must be 0 or 1");
                    c4Hydraulics = v == 1;
                }
                case "naturalCourses" -> {
                    if (!(v == 0 || v == 1)) throw new IllegalArgumentException("naturalCourses must be 0 or 1");
                    naturalCourses = v == 1;
                }
                case "widthLaw" -> {
                    if (!(v == 0 || v == 1)) throw new IllegalArgumentException("widthLaw must be 0 or 1");
                    widthLaw = v == 1;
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
        public boolean partitionMouth;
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
        /** Water at the receiving contact, stored at the receiver's level. */
        public double joinWater = Double.NaN;
        /** Vertex of the receiving stream at which this one ends, -1 without one. */
        public int joinStation = -1;
        /** Vertex of the main river at which a side channel starts, or -1 for an independent source. */
        public int forkStation = -1;
        /** Local drainage threshold at this head in blocks squared. */
        public double sourceArea;
        boolean approachRepaired, approachRefused, approachCapped;
        /** No way into the receiver is certified on the line of the lattice. With natural courses a bend still may be one. */
        boolean approachOpen;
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
        List<PhaseLink> phaseLinks = List.of();
        double headTaperEnd = Double.NEGATIVE_INFINITY;
        double terminalRepairStart = Double.POSITIVE_INFINITY;
        final BitSet junctions = new BitSet();
        public double length;
        public double slope;
        /** Which kind of river it is, piece by piece. Null where nobody asked, and for a river without nodes. */
        public RiverKinds kinds;
        BitSet snowPools;
    }

    // Keep clipped profiles for diagnostics, separate from every consumer of the active graph.
    List<Stream> clippedApproaches = List.of();

    /** Number of streams whose approach had to stop before reaching its receiver. */
    public int approachRefusedCount() {
        int count = clippedApproaches.size();
        for (Stream s : streams) if (s.approachRefused) count++;
        return count;
    }

    /** Matched stations on the original and accepted axes. Offsets are in blocks, averaged by original arc length. */
    public record SmoothSpan(int stream, double fromParam, double toParam, double[] originalX, double[] originalZ,
                             double[] x, double[] z, double[] width, double maxOffset, double meanOffset) {}

    private List<SmoothSpan> smoothedSpans = List.of();
    private Map<String, Integer> smoothingRejections = Map.of();

    public List<SmoothSpan> smoothedSpans() { return smoothedSpans; }
    /** What kept the axes from changing, by reason: bends of long straights, or blocks of river where natural courses are drawn. */
    public Map<String, Integer> smoothingRejections() { return smoothingRejections; }

    public final List<Reach> reaches = new ArrayList<>();
    public final List<Stream> streams = new ArrayList<>();
    LeveeGaps leveeGaps;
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
    /** Lattice nodes swept by each finished course, in stream order. No entry for a held river. */
    int[][] sweptNodes;
    int committedFineSpans;
    List<FineCorridor.Span> usedFineCorridors = List.of();
    private double[][] nodeWater;
    private int[] lakeExitFrom;
    private List<List<FineAxis>> fineAxes = List.of();
    private OwnedBase exactApproachBase;
    private boolean verifyApproaches;
    private SolveControl approachControl;
    private WetBandIndex approachBands;
    /** While the geometry is built: the solve's state, its final elevation as stored (zFinal) and the lattice origin. */
    private ErosionState state;
    private BitSet mouthOcean;
    private float[] terrain;
    private int[] materialReceivers;
    private double gridX;
    private double gridZ;
    private final boolean sameStoredPlaneJoin;
    private final boolean epochAxes;

    private ChannelNetwork(int size, Parameters params, boolean sameStoredPlaneJoin, boolean epochAxes) {
        nodeOrder = new byte[size];
        this.params = params;
        this.sameStoredPlaneJoin = sameStoredPlaneJoin;
        this.epochAxes = epochAxes;
    }

    static ChannelNetwork loopGeometry(Parameters parameters) {
        return new ChannelNetwork(0, parameters, false, false);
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
        return extract(st, routing, p, originX, originZ, threads, factory, afterBelt, classifyTerraces, false);
    }

    static ChannelNetwork extract(ErosionState st, FlowRouting routing, Parameters p, double originX, double originZ,
                                  int threads, java.util.concurrent.ThreadFactory factory, boolean afterBelt,
                                  boolean classifyTerraces, boolean sameStoredPlaneJoin) {
        return extract(st, routing, p, originX, originZ, threads, factory, afterBelt, classifyTerraces,
            sameStoredPlaneJoin, null);
    }

    static ChannelNetwork extract(ErosionState st, FlowRouting routing, Parameters p, double originX, double originZ,
                                  int threads, java.util.concurrent.ThreadFactory factory, boolean afterBelt,
                                  boolean classifyTerraces, boolean sameStoredPlaneJoin, ActiveChannelSelection.Selection selected) {
        return extract(st, routing, p, originX, originZ, threads, factory, afterBelt, classifyTerraces,
            sameStoredPlaneJoin, selected, null, null);
    }

    static ChannelNetwork extract(ErosionState st, FlowRouting routing, Parameters p, double originX, double originZ,
                                  int threads, java.util.concurrent.ThreadFactory factory, boolean afterBelt,
                                  boolean classifyTerraces, boolean sameStoredPlaneJoin, ActiveChannelSelection.Selection selected,
                                  List<FineCorridor.Span> committedFine, Round6Contracts.Topology adaptive) {
        return extract(st, routing, p, originX, originZ, threads, factory, afterBelt, classifyTerraces,
            sameStoredPlaneJoin, selected, committedFine, adaptive, null, SolveControl.NONE);
    }

    /** Transient graph directory before the first upgrade. The last page has the
     * actual lattice tail length. A reach head can only lie on a selected page. */
    public static long aprioriSkeletonBytes(int nodes) {
        return actualSkeletonBytes(nodes, nodes, nodes);
    }

    /** Selected node and head counts give upper bounds on distinct touched pages.
     * The solver can use nodes for selectedNodes if only the reach count survives. */
    public static long actualSkeletonBytes(int nodes, int selectedNodes, int reaches) {
        if (reaches < 0 || reaches > selectedNodes || selectedNodes > nodes) {
            throw new IllegalArgumentException("invalid channel skeleton counts");
        }
        return selectedBytes(nodes, selectedNodes) + pageBound(nodes, reaches, Integer.BYTES);
    }

    private static long selectedBytes(int nodes, int selectedNodes) {
        return 64L + pageBound(nodes, selectedNodes, Byte.BYTES);
    }

    private static long pageBound(int rows, int touched, int width) {
        int full = rows >>> Skeleton.SHIFT, tail = rows & Skeleton.MASK;
        long directory = AdaptiveLeaves.arrayBytes(8L * Math.ceilDiv(rows, Skeleton.PAGE));
        long pages = Math.multiplyExact((long) Math.min(touched, full), AdaptiveLeaves.arrayBytes((long) width * Skeleton.PAGE));
        return directory + pages + (tail != 0 && touched > full ? AdaptiveLeaves.arrayBytes((long) width * tail) : 0);
    }

    public static long aprioriReachWorkBytes(int nodes) {
        return actualReachWorkBytes(nodes);
    }

    public static long actualReachWorkBytes(int reaches) {
        if (reaches < 0) throw new IllegalArgumentException("negative reach count");
        return 32L + pageBound(reaches, reaches, 4 * Integer.BYTES);
    }

    /** Starts, ordering work and node lookups are successive users of the same window.
     * The selected pages survive until the fine axes have been bound. */
    public static long aprioriNetworkWorkspaceBytes(int nodes) {
        return actualNetworkWorkspaceBytes(nodes, nodes, nodes);
    }

    public static long actualNetworkWorkspaceBytes(int nodes, int selectedNodes, int reaches) {
        long indexing = actualSkeletonBytes(nodes, selectedNodes, reaches);
        long scratch = Math.max(actualReachWorkBytes(reaches), streamLookupBytes(nodes));
        return Math.max(indexing, Math.addExact(selectedBytes(nodes, selectedNodes), scratch));
    }

    private static long streamLookupBytes(int nodes) {
        return 2 * AdaptiveLeaves.arrayBytes(4L * nodes);
    }

    /** Primitive coarse skeleton columns retained by one extracted network. Excludes
     * object lists, geometry, junctions, work pages and the separate lake-exit scratch.
     * Every selected node belongs to at most one reach and one stream. Lake IDs may have gaps. */
    public static long aprioriNetworkColumnsBytes(int nodes) {
        if (nodes < 0) throw new IllegalArgumentException("negative coarse node count");
        // r <= n, streams <= r. Per int[] overhead <= 44, per double[] <= 40.
        return AdaptiveLeaves.arrayBytes(nodes) + AdaptiveLeaves.arrayBytes(4L * Integer.MAX_VALUE)
            + AdaptiveLeaves.arrayBytes(8L * nodes)
            + Math.multiplyExact((long) nodes, 3L * (4 + 44) + 2L * 8 + 40);
    }

    public static long actualNetworkColumnsBytes(ChannelNetwork network) {
        long held = AdaptiveLeaves.arrayBytes(network.nodeOrder.length);
        if (network.lakeExitFrom != null) held += AdaptiveLeaves.arrayBytes(4L * network.lakeExitFrom.length);
        if (network.nodeWater != null) {
            held += AdaptiveLeaves.arrayBytes(8L * network.nodeWater.length);
            for (double[] levels : network.nodeWater) {
                held = Math.addExact(held, AdaptiveLeaves.arrayBytes(8L * levels.length));
            }
        }
        for (Reach reach : network.reaches) {
            held = Math.addExact(held, AdaptiveLeaves.arrayBytes(4L * reach.nodes.length));
        }
        for (Stream stream : network.streams) {
            held = Math.addExact(held, AdaptiveLeaves.arrayBytes(4L * stream.reaches.length));
            held = Math.addExact(held, AdaptiveLeaves.arrayBytes(4L * stream.nodes.length));
            if (stream.kinds != null) held += stream.kinds.bytes();
            if (stream.snowPools != null) held += 32 + AdaptiveLeaves.arrayBytes(stream.snowPools.size() / 8L);
        }
        return held;
    }

    /** Only three donor classes are observed: none, one, or a junction. Bit 2 marks a lake exit.
     * The reach directory is even sparser and can retire as soon as downstream IDs have been bound. */
    static final class Skeleton implements AutoCloseable {
        static final int SHIFT = 11, PAGE = 1 << SHIFT, MASK = PAGE - 1;
        /** Pages one worker task looks at. */
        private static final int GROUP = 32;
        private final int nodes;
        private final java.util.function.LongConsumer grant;
        private byte[][] selected;
        private int[][] starts;
        private long held, startBytes, oceanBytes;

        Skeleton(int nodes, java.util.function.LongConsumer grant) {
            this.nodes = nodes;
            this.grant = grant;
        }

        void initialize() {
            int pages = Math.ceilDiv(nodes, PAGE);
            startBytes = AdaptiveLeaves.arrayBytes(8L * pages);
            held = 64 + 2 * startBytes;
            grant.accept(held);
            selected = new byte[pages][];
            starts = new int[pages][];
        }

        long bytes() { return held; }

        private int slots(int page) { return Math.min(PAGE, nodes - (page << SHIFT)); }

        void select(int node) {
            int page = node >>> SHIFT;
            if (selected[page] == null) page(page);
            selected[page][node & MASK] = 1;
        }

        /** {@link #select} on every node the test accepts, in ascending order. The test runs on workers and only reads. */
        void select(java.util.function.IntPredicate drawn, RowParallel workers) {
            int groups = Math.ceilDiv(selected.length, GROUP);
            boolean[] any = new boolean[selected.length];
            workers.forTasks(groups, group -> {
                for (int page = group * GROUP; page < Math.min(selected.length, (group + 1) * GROUP); page++) {
                    int first = page << SHIFT, end = first + slots(page);
                    for (int node = first; node < end && !any[page]; node++) any[page] = drawn.test(node);
                }
            });
            // The owner alone asks for room, page by page and before each page is made.
            for (int page = 0; page < any.length; page++) if (any[page]) page(page);
            workers.forTasks(groups, group -> {
                for (int page = group * GROUP; page < Math.min(selected.length, (group + 1) * GROUP); page++) {
                    if (!any[page]) continue;
                    byte[] nodes = selected[page];
                    for (int slot = 0; slot < nodes.length; slot++) if (drawn.test((page << SHIFT) + slot)) nodes[slot] = 1;
                }
            });
        }

        private void page(int page) {
            int slots = slots(page);
            held += AdaptiveLeaves.arrayBytes(slots);
            grant.accept(held);
            selected[page] = new byte[slots];
        }

        /** The first active node from this one on, or -1. */
        int next(int node) {
            while (node < nodes) {
                byte[] page = selected[node >>> SHIFT];
                if (page != null) {
                    for (int slot = node & MASK; slot < page.length; slot++) if (page[slot] != 0) return (node & ~MASK) + slot;
                }
                node = (node & ~MASK) + PAGE;
            }
            return -1;
        }

        boolean active(int node) {
            byte[] page = selected[node >>> SHIFT];
            return page != null && page[node & MASK] != 0;
        }

        void donor(int node) {
            byte[] page = selected[node >>> SHIFT];
            if (page[node & MASK] < 3) page[node & MASK]++;
        }

        int donors(int node) {
            byte[] page = selected[node >>> SHIFT];
            return page == null ? 0 : Math.max(0, (page[node & MASK] & 3) - 1);
        }

        void lakeExit(int node) { selected[node >>> SHIFT][node & MASK] |= 4; }

        boolean interior(int node) {
            byte[] page = selected[node >>> SHIFT];
            return page != null && page[node & MASK] == 2;
        }

        void head(int node, int reach) {
            int page = node >>> SHIFT;
            if (starts[page] == null) {
                int slots = slots(page);
                long increment = AdaptiveLeaves.arrayBytes(4L * slots);
                startBytes += increment;
                held += increment;
                grant.accept(held);
                starts[page] = new int[slots];
            }
            starts[page][node & MASK] = reach + 1;
        }

        int head(int node) {
            int[] page = starts[node >>> SHIFT];
            return page == null ? -1 : page[node & MASK] - 1;
        }

        void retireHeads() {
            starts = null;
            held -= startBytes;
            grant.accept(held);
        }

        void retireSelection() {
            selected = null;
            held = streamLookupBytes(nodes) + oceanBytes;
            grant.accept(held);
        }

        @Override public void close() {
            selected = null;
            starts = null;
            held = 0;
            grant.accept(0);
        }
    }

    /** Reuse the Strahler work columns for first child, sibling, stream FIFO and reversed chain. */
    static final class ReachWork {
        private final int[][] pages;
        private final long bytes;

        ReachWork(int reaches, Skeleton skeleton) {
            int count = Math.ceilDiv(reaches, Skeleton.PAGE);
            long size = 32 + AdaptiveLeaves.arrayBytes(8L * count)
                + (long) (reaches >>> Skeleton.SHIFT) * AdaptiveLeaves.arrayBytes(16L * Skeleton.PAGE);
            int tail = reaches & Skeleton.MASK;
            bytes = tail == 0 ? size : size + AdaptiveLeaves.arrayBytes(16L * tail);
            skeleton.grant.accept(skeleton.bytes() + bytes);
            pages = new int[count][];
            for (int p = 0; p < count; p++) {
                pages[p] = new int[4 * Math.min(Skeleton.PAGE, reaches - (p << Skeleton.SHIFT))];
            }
        }

        long bytes() { return bytes; }
        int get(int row, int field) { return pages[row >>> Skeleton.SHIFT][4 * (row & Skeleton.MASK) + field]; }
        void set(int row, int field, int value) { pages[row >>> Skeleton.SHIFT][4 * (row & Skeleton.MASK) + field] = value; }
    }

    static ChannelNetwork extract(ErosionState st, FlowRouting routing, Parameters p, double originX, double originZ,
                                  int threads, java.util.concurrent.ThreadFactory factory, boolean afterBelt,
                                  boolean classifyTerraces, boolean sameStoredPlaneJoin, ActiveChannelSelection.Selection selected,
                                  List<FineCorridor.Span> committedFine, Round6Contracts.Topology adaptive,
                                  OwnedBase exactBase, SolveControl control) {
        return extract(st, routing, p, originX, originZ, threads, factory, afterBelt, classifyTerraces, sameStoredPlaneJoin,
            selected, committedFine, adaptive, exactBase, control, (RiverKinds.Land) null);
    }

    /** With {@code land}, null for none, the rivers get their kinds before their courses are drawn. */
    static ChannelNetwork extract(ErosionState st, FlowRouting routing, Parameters p, double originX, double originZ,
                                  int threads, java.util.concurrent.ThreadFactory factory, boolean afterBelt,
                                  boolean classifyTerraces, boolean sameStoredPlaneJoin, ActiveChannelSelection.Selection selected,
                                  List<FineCorridor.Span> committedFine, Round6Contracts.Topology adaptive,
                                  OwnedBase exactBase, SolveControl control, RiverKinds.Land land) {
        return extract(st, routing, p, originX, originZ, threads, factory, afterBelt, classifyTerraces, sameStoredPlaneJoin,
            selected, committedFine, adaptive, exactBase, control, workspace(control), land);
    }

    /** The native coarse bank takes deltas. Each extraction owns only its own window,
     * independent of material retained from routing and of the next belt extraction. */
    private static java.util.function.LongConsumer workspace(SolveControl control) {
        if (!(control instanceof ErosionSolver.MaterialLease lease)) return ignored -> {};
        return new java.util.function.LongConsumer() {
            private long charged;

            @Override public void accept(long bytes) {
                long delta = bytes - charged;
                if (delta > 0) {
                    lease.reserveRequired(delta);
                    lease.allocated(delta);
                } else if (delta < 0) {
                    lease.retire(-delta);
                }
                charged = bytes;
            }
        };
    }

    static ChannelNetwork extract(ErosionState st, FlowRouting routing, Parameters p, double originX, double originZ,
                                  int threads, java.util.concurrent.ThreadFactory factory, boolean afterBelt,
                                  boolean classifyTerraces, boolean sameStoredPlaneJoin, ActiveChannelSelection.Selection selected,
                                  List<FineCorridor.Span> committedFine, Round6Contracts.Topology adaptive,
                                  OwnedBase exactBase, SolveControl control, java.util.function.LongConsumer grant) {
        return extract(st, routing, p, originX, originZ, threads, factory, afterBelt, classifyTerraces, sameStoredPlaneJoin,
            selected, committedFine, adaptive, exactBase, control, grant, null);
    }

    private static ChannelNetwork extract(ErosionState st, FlowRouting routing, Parameters p, double originX, double originZ,
                                  int threads, java.util.concurrent.ThreadFactory factory, boolean afterBelt,
                                  boolean classifyTerraces, boolean sameStoredPlaneJoin, ActiveChannelSelection.Selection selected,
                                  List<FineCorridor.Span> committedFine, Round6Contracts.Topology adaptive,
                                  OwnedBase exactBase, SolveControl control, java.util.function.LongConsumer grant,
                                  RiverKinds.Land land) {
        try (var skeleton = new Skeleton(st.lattice.size, grant); var workers = new RowParallel(threads, factory, control)) {
            skeleton.initialize();
            return build(st, routing, p, originX, originZ, threads, factory, afterBelt, classifyTerraces, sameStoredPlaneJoin,
                selected, committedFine, adaptive, exactBase, control, skeleton, workers, land);
        }
    }

    private static ChannelNetwork build(ErosionState st, FlowRouting routing, Parameters p, double originX, double originZ,
                                  int threads, java.util.concurrent.ThreadFactory factory, boolean afterBelt,
                                  boolean classifyTerraces, boolean sameStoredPlaneJoin, ActiveChannelSelection.Selection selected,
                                  List<FineCorridor.Span> committedFine, Round6Contracts.Topology adaptive,
                                  OwnedBase exactBase, SolveControl control, Skeleton channelDonors,
                                  RowParallel workers, RiverKinds.Land land) {
        Lattice lat = st.lattice;
        int n = lat.size;
        boolean epochAxes = p.c4Hydraulics;
        if (p.naturalCourses && evolvesPlanform(p)) throw new IllegalArgumentException("Natural courses take the place of a planform stage");
        ChannelNetwork net = new ChannelNetwork(n, p, sameStoredPlaneJoin, epochAxes);
        net.exactApproachBase = epochAxes || selected != null ? exactBase : null;
        net.verifyApproaches = selected != null && exactBase != null;
        net.approachControl = control;
        float[] area = routing.area;
        int[] recv = routing.receiver;
        byte[] flags = st.flags;
        channelDonors.select(i -> selected == null ? ChannelStarts.eligible(st, routing, i, p.areaChannel)
            : !NodeFlags.fixed(flags[i]) && selected.drawn(i), workers);
        for (int i = channelDonors.next(0); i >= 0; i = channelDonors.next(i + 1)) {
            int to = recv[i];
            if (selected != null && (to < 0 || !selected.connected(to)
                    || (!channelDonors.active(to) && (flags[to] & NodeFlags.LAKE) == 0
                        && (recv[to] >= 0 || !ActiveChannelSelection.legalMouth(st, to))))) {
                throw new IllegalArgumentException("Selected channel has no connected receiver at " + i);
            }
            if (channelDonors.active(to)) channelDonors.donor(to);
        }
        // The node a lake actually drains into: the largest non-lake receiver of its nodes.
        int[] lakeExit = new int[st.lakeCount];
        java.util.Arrays.fill(lakeExit, -1);
        net.lakeExitFrom = LatticePasses.outlets(st.lakeId, n, recv, area, lakeExit);
        if (selected != null) {
            for (int exit : lakeExit) if (exit >= 0 && channelDonors.active(exit)) channelDonors.lakeExit(exit);
        }
        // Heads in stack order (downstream first): a reach's downstream reach always has a smaller index.
        for (int q = 0; q < routing.stackSize; q++) {
            int h = routing.stack[q];
            if (!channelDonors.active(h) || channelDonors.interior(h)) continue;
            Reach r = new Reach();
            int length = 0;
            int c = h;
            while (true) {
                length++;
                int nx = recv[c];
                r.length += lat.distance[routing.direction[c]];
                if (!channelDonors.interior(nx)) {
                    r.endNode = nx;
                    break;
                }
                c = nx;
            }
            r.nodes = new int[length];
            c = h;
            for (int j = 0; j < length; j++) {
                r.nodes[j] = c;
                c = recv[c];
            }
            r.oceanMouth = selected == null ? (flags[r.endNode] & NodeFlags.BASE) != 0
                : st.terminal(r.endNode) == Round6Contracts.Terminal.SEA;
            r.lakeMouth = (flags[r.endNode] & NodeFlags.LAKE) != 0;
            r.partitionMouth = selected != null && st.terminal(r.endNode) == Round6Contracts.Terminal.AUTHORIZED_PARTITION;
            channelDonors.head(h, net.reaches.size());
            net.reaches.add(r);
        }
        for (int id = 0; id < st.lakeCount; id++) {
            if (lakeExit[id] >= 0 && net.lakeExitFrom[id] >= 0 && channelDonors.head(lakeExit[id]) >= 0) {
                net.reaches.get(channelDonors.head(lakeExit[id])).fromLake = id;
            }
        }
        for (Reach r : net.reaches) {
            if (!r.oceanMouth && !r.lakeMouth && !r.partitionMouth) {
                r.downstreamReach = channelDonors.head(r.endNode);
            } else if (r.lakeMouth) {
                int outlet = lakeExit[st.lakeId.get(r.endNode)];
                if (outlet >= 0 && channelDonors.head(outlet) >= 0) {
                    r.downstreamReach = channelDonors.head(outlet);
                    r.throughLake = true;
                }
            }
        }
        channelDonors.retireHeads();
        var work = new ReachWork(net.reaches.size(), channelDonors);
        net.strahler(work);
        for (Reach r : net.reaches) for (int node : r.nodes) net.nodeOrder[node] = (byte) Math.min(127, r.order);
        net.waterLevels(st);
        net.buildStreams(area, work);
        work = null;
        channelDonors.grant.accept(channelDonors.bytes() + streamLookupBytes(n));
        var columns = st.packColumns == null ? new PackColumns(n) : st.packColumns;
        int[] streamOfNode = LatticePasses.fill(columns.streams(), lat, -1, workers);
        int[] indexOfNode = LatticePasses.fill(columns.places(), lat, 0, workers);
        for (int k = 0; k < net.streams.size(); k++) {
            Stream s = net.streams.get(k);
            s.sourceArea = st.starts == null ? p.areaChannel : st.starts.threshold(st, s.nodes[0]);
            for (int q = 0; q < s.nodes.length; q++) {
                streamOfNode[s.nodes[q]] = k;
                indexOfNode[s.nodes[q]] = q;
                if ((epochAxes || p.naturalCourses) && channelDonors.donors(s.nodes[q]) > 1) s.junctions.set(q);
            }
        }
        net.state = st;
        if (st.mouthKinds != null) for (Reach reach : net.reaches) {
            if (!reach.oceanMouth) continue;
            channelDonors.oceanBytes = NetworkWorkspace.maskBytes(n, st.regions);
            channelDonors.grant.accept(channelDonors.bytes() + streamLookupBytes(n) + channelDonors.oceanBytes);
            net.mouthOcean = MouthReach.ocean(st);
            break;
        }
        net.materialReceivers = routing.receiver;
        // A planform run keeps the terrain.
        net.terrain = st.finalElevation(evolvesPlanform(p) ? new float[n] : columns.heights());
        workers.forRows(lat.height, (from, to) -> {
            for (int i = from * lat.width; i < to * lat.width; i++) if (!st.active(i)) net.terrain[i] = st.z0[i];
        });
        net.gridX = originX;
        net.gridZ = originZ;
        if (adaptive != null && committedFine != null && !committedFine.isEmpty()) {
            net.bindFineAxes(st, routing, adaptive, committedFine, originX, originZ, streamOfNode, indexOfNode, channelDonors);
        }
        // Geometry and terrace classification still borrow both node lookups.
        channelDonors.retireSelection();
        if (evolvesPlanform(p)) {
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
                    // Exact terrain and the waiting checkpoints of a detour belong to the drained coordinator.
                    if (net.verifyApproaches) for (int id : ids) net.finishLegacyGeometry(id, streamOfNode);
                }
            }
            for (int k = 0; k < count; k++) {
                Planform.StreamResult r = net.planformRun.results[k];
                if (r == null) continue;
                net.cutoffs.addAll(r.cutoffs);
                net.relicts.addAll(r.relicts);
            }
        } else {
            double[][][] coarse = epochAxes && net.verifyApproaches ? new double[net.streams.size()][][] : null;
            for (int k = 0; k < net.streams.size(); k++) {
                double[][] axis = net.geometry(st, routing, k, originX, originZ, streamOfNode, indexOfNode);
                if (coarse != null) coarse[k] = axis;
            }
            if (coarse != null) {
                var retired = net.finishEpochApproaches(coarse, streamOfNode, indexOfNode, routing);
                if (retired != null) net.retireDisconnected(retired, streamOfNode, indexOfNode, channelDonors);
                if (p.naturalCourses) net.drawCourses(streamOfNode, indexOfNode, channelDonors, workers, CourseTerrain.full(st, routing), land);
                else net.smoothUnbound(streamOfNode);
            }
        }
        if (epochAxes) net.recordUsedFineCorridors(adaptive);
        if (classifyTerraces && st.floorRecord != null) {
            net.terraces = TerraceClasses.classify(st, routing, net, streamOfNode, indexOfNode, net.nodeWater, afterBelt);
        }
        net.state = null;
        net.mouthOcean = null;
        net.materialReceivers = null;
        net.terrain = null;
        columns.dropLookups();
        net.fineAxes = List.of();
        net.exactApproachBase = null;
        net.approachControl = null;
        return net;
    }

    record PhaseLink(long basin, double start, double end, FineCorridor.Span span) {}

    private record FineAxis(double start, double end, FineCorridor.Span span, long basin) {
        PhaseLink phaseLink() {
            return new PhaseLink(basin, start, end, span);
        }
    }

    private void bindFineAxes(ErosionState st, FlowRouting routing, Round6Contracts.Topology adaptive,
                              List<FineCorridor.Span> spans, double originX, double originZ,
                              int[] streamOfNode, int[] indexOfNode, Skeleton channelDonors) {
        List<List<FineAxis>> byStream = new ArrayList<>(streams.size());
        for (int k = 0; k < streams.size(); k++) byStream.add(new ArrayList<>());
        Lattice lat = st.lattice;
        Map<Integer, AdaptiveMaterialRouting.Transfer> ports = new HashMap<>();
        if (epochAxes && routing.materialPorts != null) {
            for (var span : spans) {
                int from = RegularCorridors.slot(adaptive, span.from());
                if (from >= 0) ports.put(from, null);
            }
            for (var transfer : routing.materialPorts.transfers()) {
                if (ports.containsKey(transfer.port().from())) ports.put(transfer.port().from(), transfer);
            }
        }
        for (FineCorridor.Span span : spans) {
            approachControl.check();
            int last = span.size() - 1;
            if (!epochAxes && last < 2) continue;
            int from = RegularCorridors.slot(adaptive, span.from());
            int to = RegularCorridors.slot(adaptive, span.to());
            if (from < 0 || to < 0) continue;
            if (adaptive.nodeKey(from) != span.from() || adaptive.nodeKey(to) != span.to()
                    || adaptive.receiver(from) != to || !adaptive.owned(from) || !adaptive.owned(to)
                    || span.x(0) != adaptive.x(from) || span.z(0) != adaptive.z(from)
                    || span.x(last) != adaptive.x(to) || span.z(last) != adaptive.z(to)) continue;
            double x = (span.x(0) - originX) / lat.spacing, z = (span.z(0) - originZ) / lat.spacing;
            double endX = (span.x(last) - originX) / lat.spacing, endZ = (span.z(last) - originZ) / lat.spacing;
            boolean matched = false;
            for (int row = Math.max(0, (int) Math.floor(z)); row <= Math.min(lat.height - 1, (int) Math.ceil(z)); row++) {
                for (int col = Math.max(0, (int) Math.floor(x)); col <= Math.min(lat.width - 1, (int) Math.ceil(x)); col++) {
                    int denseFrom = row * lat.width + col;
                    int stream = streamOfNode[denseFrom];
                    if (stream < 0) continue;
                    var axis = matchFineAxis(lat, routing, streamOfNode, indexOfNode, channelDonors,
                        denseFrom, stream, span, adaptive.basinKey(from), x, z, endX, endZ);
                    if (axis != null) {
                        byStream.get(stream).add(axis);
                        matched = true;
                    }
                }
            }
            if (!matched && epochAxes && adaptive instanceof AdaptiveDrainage.Snapshot snapshot) {
                bindAtLeafCrossing(snapshot, from, to, span, ports.get(from), routing, streamOfNode,
                    indexOfNode, channelDonors, byStream);
            }
        }
        for (int k = 0; k < byStream.size(); k++) {
            List<FineAxis> axes = byStream.get(k);
            axes.sort(Comparator.comparingDouble(FineAxis::start).thenComparingDouble(FineAxis::end)
                .thenComparingLong(axis -> axis.span().reach()));
            double previousEnd = Double.NEGATIVE_INFINITY;
            for (var it = axes.iterator(); it.hasNext();) {
                FineAxis axis = it.next();
                if (axis.start() < previousEnd) it.remove();
                else {
                    previousEnd = axis.end();
                    committedFineSpans++;
                }
            }
            streams.get(k).phaseLinks = axes.stream().map(FineAxis::phaseLink).toList();
        }
        fineAxes = byStream;
    }

    private void bindAtLeafCrossing(AdaptiveDrainage.Snapshot snapshot, int from, int to, FineCorridor.Span span,
                                    AdaptiveMaterialRouting.Transfer port, FlowRouting routing, int[] streamOfNode,
                                    int[] indexOfNode, Skeleton donors, List<List<FineAxis>> byStream) {
        var parent = snapshot.leaf(from).bounds();
        var downstream = snapshot.leaf(to).bounds();
        long basin = snapshot.basinKey(from);
        if (basin < 0 || basin != snapshot.basinKey(to)) return;
        if (port != null && port.port().to() == to && routing.receiver[port.donor()] == port.receiver()) {
            int stream = streamOfNode[port.donor()];
            if (stream < 0 || streamOfNode[port.receiver()] != stream) return;
            var axis = anchorAtCrossing(span, basin, parent, downstream, stream, indexOfNode[port.donor()], donors, streamOfNode);
            if (axis != null) byStream.get(stream).add(axis);
            return;
        }
        if (exactApproachBase == null) return;
        Lattice lat = state.lattice;
        int left = Math.max(1, (int) Math.ceil((parent.x0() - gridX) / lat.spacing));
        int right = Math.min(lat.width - 2, (int) Math.ceil((parent.x1() - gridX) / lat.spacing) - 1);
        int top = Math.max(1, (int) Math.ceil((parent.z0() - gridZ) / lat.spacing));
        int bottom = Math.min(lat.height - 2, (int) Math.ceil((parent.z1() - gridZ) / lat.spacing) - 1);
        FineAxis match = null;
        int matchedStream = -1;
        for (int row = top; row <= bottom; row++) {
            for (int col = left; col <= right; col++) {
                int node = row * lat.width + col;
                int stream = streamOfNode[node], next = routing.receiver[node];
                if (stream < 0 || next < 0 || streamOfNode[next] != stream || !insideLeaf(downstream, next)) continue;
                var axis = anchorAtCrossing(span, basin, parent, downstream, stream, indexOfNode[node], donors, streamOfNode);
                if (axis == null) continue;
                if (match != null) return; // Two real routes use the leaf boundary. Without a port there is no unique owner.
                match = axis;
                matchedStream = stream;
            }
        }
        if (match != null) {
            byStream.get(matchedStream).add(match);
        } else {
            bindWithinD8Link(span, basin, parent, downstream, routing, streamOfNode, indexOfNode, byStream);
        }
    }

    /** Two smaller leaves can both land between the same pair of material-lattice stations. */
    private void bindWithinD8Link(FineCorridor.Span span, long basin, AdaptiveDrainage.Bounds from,
                                  AdaptiveDrainage.Bounds to, FlowRouting routing, int[] streamOfNode,
                                  int[] indexOfNode, List<List<FineAxis>> byStream) {
        Lattice lat = state.lattice;
        double x = span.x(0), z = span.z(0);
        int e = span.size() - 1;
        int col = (int) Math.floor((x - gridX) / lat.spacing), row = (int) Math.floor((z - gridZ) / lat.spacing);
        FineAxis match = null;
        int matchedStream = -1;
        for (int j = Math.max(1, row); j <= Math.min(lat.height - 2, row + 1); j++) {
            for (int i = Math.max(1, col); i <= Math.min(lat.width - 2, col + 1); i++) {
                int node = j * lat.width + i, next = routing.receiver[node];
                int stream = streamOfNode[node];
                if (stream < 0 || next < 0 || streamOfNode[next] != stream) continue;
                double ax = nodeX(node), az = nodeZ(node), bx = nodeX(next), bz = nodeZ(next);
                double dx = bx - ax, dz = bz - az, length2 = dx * dx + dz * dz;
                double a = ((x - ax) * dx + (z - az) * dz) / length2;
                double b = ((span.x(e) - ax) * dx + (span.z(e) - az) * dz) / length2;
                if (!(a > 0 && b > a && b < 1)) continue;
                int px = (int) Math.round(ax + a * dx), pz = (int) Math.round(az + a * dz);
                int qx = (int) Math.round(ax + b * dx), qz = (int) Math.round(az + b * dz);
                if (!from.contains(px, pz) || !to.contains(qx, qz)
                        || Math.hypot(px - x, pz - z) > 0.5 * span.width(0)
                        || Math.hypot(qx - span.x(e), qz - span.z(e)) > 0.5 * span.width(e)
                        || !anchorConnector(null, node, x, z, stream, streamOfNode)
                        || !anchorConnector(null, next, span.x(e), span.z(e), stream, streamOfNode)) continue;
                if (match != null) return;
                match = new FineAxis(indexOfNode[node] + a, indexOfNode[node] + b, span, basin);
                matchedStream = stream;
            }
        }
        if (match != null) byStream.get(matchedStream).add(match);
    }

    private FineAxis anchorAtCrossing(FineCorridor.Span span, long basin, AdaptiveDrainage.Bounds from,
                                      AdaptiveDrainage.Bounds to, int stream, int crossing, Skeleton donors, int[] streamOfNode) {
        int[] nodes = streams.get(stream).nodes;
        int first = crossing, last = crossing + 1;
        if (donors.donors(nodes[last]) > 1) return null;
        while (first > 0 && donors.donors(nodes[first]) == 1 && insideLeaf(from, nodes[first - 1])) first--;
        while (last + 1 < nodes.length && donors.donors(nodes[last + 1]) == 1 && insideLeaf(to, nodes[last + 1])) last++;
        int start = closestNode(nodes, first, crossing, span.x(0), span.z(0));
        int e = span.size() - 1;
        int end = closestNode(nodes, crossing + 1, last, span.x(e), span.z(e));
        double startGap = Math.hypot(nodeX(nodes[start]) - span.x(0), nodeZ(nodes[start]) - span.z(0));
        double endGap = Math.hypot(nodeX(nodes[end]) - span.x(e), nodeZ(nodes[end]) - span.z(e));
        if (Math.max(startGap, endGap) > state.lattice.spacing) return null;
        if (startGap != 0 && !anchorConnector(from, nodes[start], span.x(0), span.z(0), stream, streamOfNode)
                || endGap != 0 && !anchorConnector(to, nodes[end], span.x(e), span.z(e), stream, streamOfNode)) return null;
        return new FineAxis(startGap == 0 ? start : start + 0.25, endGap == 0 ? end : end - 0.25, span, basin);
    }

    private int closestNode(int[] nodes, int first, int last, double x, double z) {
        int best = first;
        double distance = Double.POSITIVE_INFINITY;
        for (int i = first; i <= last; i++) {
            double d = Math.hypot(nodeX(nodes[i]) - x, nodeZ(nodes[i]) - z);
            if (d < distance) {
                best = i;
                distance = d;
            }
        }
        return best;
    }

    private boolean anchorConnector(AdaptiveDrainage.Bounds leaf, int node, double x, double z, int stream, int[] streamOfNode) {
        if (exactApproachBase == null) return false;
        double ax = nodeX(node), az = nodeZ(node);
        int steps = Math.max(1, (int) Math.ceil(2 * Math.hypot(x - ax, z - az)));
        for (int i = 0; i <= steps; i++) {
            int px = (int) Math.round(EpochPlanformCorridor.lerp(ax, x, (double) i / steps));
            int pz = (int) Math.round(EpochPlanformCorridor.lerp(az, z, (double) i / steps));
            if ((leaf != null && !leaf.contains(px, pz)) || !Double.isFinite(exactApproachBase.height(px, pz))) return false;
            int owner = nearestNode(px, pz);
            if (owner < 0 || heldDry(owner) || !state.sameEpochBasin(node, owner)
                    || streamOfNode[owner] >= 0 && streamOfNode[owner] != stream) return false;
        }
        return true;
    }

    private boolean insideLeaf(AdaptiveDrainage.Bounds leaf, int node) {
        double x = nodeX(node), z = nodeZ(node);
        return x >= leaf.x0() && x < leaf.x1() && z >= leaf.z0() && z < leaf.z1();
    }

    private double nodeX(int node) { return gridX + (node % state.lattice.width) * state.lattice.spacing; }
    private double nodeZ(int node) { return gridZ + (node / state.lattice.width) * state.lattice.spacing; }

    int nearestNode(double x, double z) {
        Lattice lat = state.lattice;
        int col = (int) Math.round((x - gridX) / lat.spacing), row = (int) Math.round((z - gridZ) / lat.spacing);
        return col <= 0 || col >= lat.width - 1 || row <= 0 || row >= lat.height - 1 ? -1 : row * lat.width + col;
    }

    private boolean heldDry(int node) {
        return !state.active(node) || state.wall(node)
            || (state.flags[node] & (NodeFlags.LAKE | NodeFlags.LAKE_OUTLET)) != 0
            || state.floorRecord != null && state.floorRecord.step(node) != 0;
    }

    /**
     * The anchors must lie on directed D8 links of one active stream. The committed span supplies the exact
     * ownership and corridor proof between them. Its leaf key never addresses a physical lattice slot.
     */
    private static FineAxis matchFineAxis(Lattice lat, FlowRouting routing, int[] streamOfNode, int[] indexOfNode,
                                         Skeleton channelDonors, int from, int stream, FineCorridor.Span span, long basin,
                                         double x, double z, double endX, double endZ) {
        int dir = routing.direction[from];
        int next = routing.receiver[from];
        if (dir < 0 || next < 0 || streamOfNode[next] != stream) return null;
        int dx = Lattice.DX[dir], dz = Lattice.DZ[dir];
        int col = from % lat.width, row = from / lat.width;
        double start = axisPosition(x - col, z - row, dx, dz);
        double end = axisPosition(endX - col, endZ - row, dx, dz);
        if (!(start >= 0.0 && start < 1.0 && end > start)) return null;
        // A span may cover several straight D8 links, as long as it does not pass a confluence.
        for (int steps = 1; steps < end; steps++) {
            if (channelDonors.donors(next) != 1 || routing.direction[next] != dir) return null;
            next = routing.receiver[next];
            if (next < 0 || streamOfNode[next] != stream) return null;
        }
        int at = indexOfNode[from];
        return new FineAxis(at + start, at + end, span, basin);
    }

    private static double axisPosition(double x, double z, int dx, int dz) {
        return Math.abs(x * dz - z * dx) <= 1.0e-8 ? (x * dx + z * dz) / (dx * dx + dz * dz) : Double.NaN;
    }

    private static double[][] spliceFineAxes(double[][] drawn, List<FineAxis> axes, boolean committedGrade) {
        int count = drawn[0].length;
        for (FineAxis axis : axes) count += axis.span().size();
        double[][] out = new double[drawn.length][count];
        int start = 0, size = 0;
        for (FineAxis axis : axes) {
            while (start < drawn[0].length && drawn[5][start] < axis.start()) {
                for (int row = 0; row < out.length; row++) out[row][size] = drawn[row][start];
                start++;
                size++;
            }
            var span = axis.span();
            double higher = valueAt(drawn[2], drawn[5], axis.start());
            double lower = valueAt(drawn[2], drawn[5], axis.end());
            double drop = span.water(0) - span.water(span.size() - 1);
            for (int i = 0; i < span.size(); i++) {
                double at = committedGrade ? EpochPlanformCorridor.lerp(axis.start(), axis.end(), span.along(i))
                    : axis.start() + span.along(i) * (axis.end() - axis.start());
                if (size > 0 && at == out[5][size - 1]) continue; // Shared anchor of consecutive fine spans.
                out[0][size] = span.x(i);
                out[1][size] = span.z(i);
                for (int row = 2; row < 5; row++) out[row][size] = valueAt(drawn[row], drawn[5], at);
                if (committedGrade && drop > 0) {
                    out[2][size] = EpochPlanformCorridor.lerp(higher, lower, (span.water(0) - span.water(i)) / drop);
                }
                out[5][size++] = at;
            }
            while (start < drawn[0].length && drawn[5][start] <= axis.end()) start++;
        }
        int remaining = drawn[0].length - start;
        for (int row = 0; row < out.length; row++) {
            System.arraycopy(drawn[row], start, out[row], size, remaining);
            out[row] = java.util.Arrays.copyOf(out[row], size + remaining);
        }
        return out;
    }

    private void recordUsedFineCorridors(Round6Contracts.Topology adaptive) {
        var used = new ArrayList<FineCorridor.Span>();
        for (Stream stream : streams) {
            for (PhaseLink link : stream.phaseLinks) {
                var span = link.span();
                var water = new double[span.size()];
                var width = new double[span.size()];
                for (int i = 0; i < span.size(); i++) {
                    double at = EpochPlanformCorridor.lerp(link.start(), link.end(), span.along(i));
                    water[i] = valueAt(stream.water, stream.param, at);
                    width[i] = valueAt(stream.width, stream.param, at);
                }
                used.add(RegularCorridors.published(adaptive, span, water, width));
            }
        }
        used.sort(Comparator.comparingLong(FineCorridor.Span::reach));
        usedFineCorridors = List.copyOf(used);
    }

    /** Render a gorge transition only where the adopted axis has a debited, inherited incision phase. */
    void applyCommittedIncision(List<EntrenchedPlanform.IncisedLineage> incision) {
        if (!epochAxes || incision.isEmpty()) return;
        var byReach = new HashMap<Long, EntrenchedPlanform.IncisedLineage>();
        for (var cut : incision) byReach.put(cut.later().reach, cut);
        for (Stream stream : streams) {
            if (stream.phaseLinks.isEmpty()) continue;
            double[] distance = arc(new double[][] {stream.x, stream.z});
            for (var link : stream.phaseLinks) {
                var cut = byReach.get(link.span().reach());
                if (cut == null || cut.later().basin != link.basin() || !sameAxis(link.span(), cut.later())) continue;
                if (stream.shoulder == null) {
                    stream.shoulder = new float[stream.x.length];
                    Arrays.fill(stream.shoulder, Float.NaN);
                }
                double start = valueAt(distance, stream.param, link.start());
                double end = valueAt(distance, stream.param, link.end());
                for (int q = atOrAfter(stream.param, link.start()); q < distance.length && stream.param[q] <= link.end(); q++) {
                    double edge = Math.min(distance[q] - start, end - distance[q]);
                    double transition = Planform.smooth(Math.clamp(edge / (2 * stream.width[q]), 0, 1));
                    stream.shoulder[q] = (float) (stream.water[q] + params.freeboard + transition * cut.meanCutBlocks());
                }
            }
        }
    }

    private static boolean sameAxis(FineCorridor.Span span, Planform.EpochReach axis) {
        if (span.size() != axis.size()) return false;
        for (int i = 0; i < span.size(); i++) {
            if (span.x(i) != axis.x(i) || span.z(i) != axis.z(i)) return false;
        }
        return true;
    }

    void finishBeltRelicts() {
        if (planformRun == null || !planformRun.deferRelicts) return;
        for (int k = 0; k < planformRun.results.length; k++) {
            Planform.StreamResult stream = planformRun.results[k];
            if (stream == null) continue;
            PlanformRelicts.finishRelicts(planformRun, k, stream);
            relicts.addAll(stream.relicts);
        }
    }

    /** Whether an extraction with these settings evolves a planform. Only then is there a {@link #planformRun}, the only thing that belt
     * planing and the gorges work on. Epoch axes come finished from the solve. */
    static boolean evolvesPlanform(Parameters p) {
        return !p.c4Hydraulics && p.planform != null && p.planform.active();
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

    private void strahler(ReachWork work) {
        int m = reaches.size();
        for (Reach r : reaches) {
            int d = r.downstreamReach;
            if (d >= 0) work.set(d, 0, work.get(d, 0) + 1);
        }
        int tail = 0;
        for (int k = 0; k < m; k++) if (work.get(k, 0) == 0) work.set(tail++, 3, k);
        for (int head = 0; head < tail; head++) {
            int k = work.get(head, 3);
            Reach r = reaches.get(k);
            int highest = work.get(k, 1);
            r.order = highest == 0 ? 1 : (work.get(k, 2) >= 2 ? highest + 1 : highest);
            int d = r.downstreamReach;
            if (d < 0) continue;
            if (r.order > work.get(d, 1)) {
                work.set(d, 1, r.order);
                work.set(d, 2, 1);
            } else if (r.order == work.get(d, 1)) {
                work.set(d, 2, work.get(d, 2) + 1);
            }
            int pending = work.get(d, 0) - 1;
            work.set(d, 0, pending);
            if (pending == 0) work.set(tail++, 3, d);
        }
    }

    /** Node water levels: z - freeboard, never below the receiving water body and never rising downstream. */
    private void waterLevels(ErosionState st) {
        nodeWater = new double[reaches.size()][];
        for (int k = 0; k < reaches.size(); k++) {
            Reach r = reaches.get(k);
            double terminal;
            if (r.oceanMouth) terminal = st.seaLevel;
            else if (r.lakeMouth) terminal = st.lakeLevel[st.lakeId.get(r.endNode)];
            else if (r.partitionMouth) terminal = st.z[r.endNode] - params.freeboard;
            else if (r.downstreamReach >= 0) terminal = nodeWater[r.downstreamReach][0];
            else throw new IllegalStateException("reach " + k + " ends at node " + r.endNode + " flags " + st.flags[r.endNode]
                + " lakeId " + st.lakeId.get(r.endNode) + " z " + st.z[r.endNode] + " without a downstream reach");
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
    private void buildStreams(float[] area, ReachWork work) {
        int m = reaches.size(), tail = 0;
        for (int k = 0; k < m; k++) {
            work.set(k, 0, -1);
            Reach r = reaches.get(k);
            if (r.downstreamReach < 0 || r.throughLake) work.set(tail++, 2, k);
        }
        // Prepend in descending reach order. Equal-area branches must still take the first reach.
        for (int k = m - 1; k >= 0; k--) {
            Reach r = reaches.get(k);
            if (r.downstreamReach < 0 || r.throughLake) continue;
            work.set(k, 1, work.get(r.downstreamReach, 0));
            work.set(r.downstreamReach, 0, k);
        }
        for (int head = 0; head < tail; head++) {
            int k = work.get(head, 2);
            int count = 0, total = 0;
            for (int c = k; ; ) {
                work.set(count++, 3, c);
                total = Math.addExact(total, reaches.get(c).nodes.length);
                int first = work.get(c, 0);
                if (first < 0) break;
                int main = first;
                for (int u = first; u >= 0; u = work.get(u, 1)) {
                    Reach ru = reaches.get(u);
                    Reach rm = reaches.get(main);
                    if (area[ru.nodes[ru.nodes.length - 1]] > area[rm.nodes[rm.nodes.length - 1]]) main = u;
                }
                for (int u = first; u >= 0; u = work.get(u, 1)) {
                    if (u != main) work.set(tail++, 2, u);
                }
                c = main;
            }
            Stream s = new Stream();
            s.reaches = new int[count];
            s.nodes = new int[total];
            int offset = 0;
            for (int i = 0; i < count; i++) {
                int id = work.get(count - 1 - i, 3);
                s.reaches[i] = id;
                Reach r = reaches.get(id);
                System.arraycopy(r.nodes, 0, s.nodes, offset, r.nodes.length);
                offset += r.nodes.length;
                r.stream = streams.size();
                s.order = Math.max(s.order, r.order);
            }
            Reach last = reaches.get(k);
            s.endNode = last.endNode;
            s.receivingStream = last.downstreamReach < 0 || last.throughLake ? -1 : reaches.get(last.downstreamReach).stream;
            streams.add(s);
        }
    }

    private double[][] geometry(ErosionState st, FlowRouting routing, int k, double originX, double originZ,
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
                if (st.gorges != null) st.gorges.place(node, v, q, originX, originZ);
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
        if (sm.receivingStream >= 0) {
            boolean registeredLakeOutlet = fromLake >= 0 && st.lakeOutlet[fromLake] == sm.nodes[0];
            snapToReceiver(v, sm, streamOfNode, indexOfNode, registeredLakeOutlet);
        }
        double[][] coarse = epochAxes ? v : null;
        double drop = st.z[sm.nodes[0]] - (last.oceanMouth ? st.seaLevel : st.z[sm.endNode]);
        sm.slope = drop / Math.max(s, len * s);
        boolean mouth = last.oceanMouth || last.lakeMouth;
        int lake = last.lakeMouth ? st.lakeId.get(last.endNode) : -1;
        List<FineAxis> committed = fineAxes.isEmpty() ? List.of() : fineAxes.get(k);
        if (epochAxes || p.naturalCourses) {
            if (!committed.isEmpty()) v = spliceFineAxes(v, committed, true);
            if (exactApproachBase != null || !epochAxes) v = roundUnboundBends(v, sm, committed, streamOfNode, k);
        } else {
            v = chaikin(chaikin(smoothAndWiggle(v, sm, s)));
            double[] wide = baseWidths(v);
            double[] wideFlare = flare(v, mouth ? v[0].length - 1 : -1, wide, RELAX_FLARE);
            for (int t = 0; t < wide.length; t++) wide[t] *= RELAX_WIDTH_FACTOR * wideFlare[t];
            double[][] axis = relax(v, wide, p.meanderMaxSlope, p.meanderWavelengthWidths);
            v = shift(axis, meanderOffsets(axis, sm, wide));
            if (!committed.isEmpty()) v = spliceFineAxes(v, committed, false);
            else if (entrenched != null) v = entrenched.handOn(k, sm.nodes[0], axis, v, planformRun);
            else if (planformRun != null) v = planformRun.evolve(k, sm.nodes[0], axis, v);
        }
        boolean naturalHead = (p.c4Hydraulics || p.naturalCourses) && fromLake < 0 && (st.starts != null || !heldDry(sm.nodes[0]));
        if (naturalHead) v = headStations(v, sm);
        int mouthVertex = v[0].length - 1;
        if (mouth) v = extendMouth(v, lake);
        int m = v[0].length;
        double[] w0 = baseWidths(v);
        // Compare at the coordinates and discharge that the stored vectors and RiverDeltas.outlets carry.
        boolean open = !last.oceanMouth || mouthOcean == null || MouthReach.open(st, mouthOcean, (float) v[0][m - 1] - originX,
            (float) v[1][m - 1] - originZ, p.baseWidth(routing.area[sm.nodes[sm.nodes.length - 1]]) * p.mouthFlare);
        double[] flare = flare(v, mouth && open ? mouthVertex : -1, w0, p.mouthFlare);
        // The widest the band can become at each vertex: the bank-zone reach the graded mouth tests with.
        double[] widest = new double[m];
        for (int t = 0; t < m; t++) widest[t] = Math.min(p.mouthFlare * p.baseWidthLimit(), w0[t] * (1.0 + p.widthVariation) * flare[t]);
        if (mouth) gradeMouth(v, len, st, last, originX, originZ, widest);
        sm.x = v[0];
        sm.z = v[1];
        sm.water = v[2];
        sm.param = v[5];
        sm.baseWidth = w0;
        sm.mouthVertex = mouthVertex;
        sm.width = widths(v, sm, w0, flare, widest, mouth, lake, last.oceanMouth);
        sm.bed = new double[m];
        double length = 0.0;
        for (int t = 0; t < m; t++) {
            // Depth follows the drainage-area width: a wider bend or mouth is as deep as the reach, not deeper.
            double depth = p.baseDepth(v[3][t], w0[t]);
            sm.bed[t] = sm.water[t] - depth;
            if (t > 0) {
                double dx = sm.x[t] - sm.x[t - 1];
                double dz = sm.z[t] - sm.z[t - 1];
                length += Math.sqrt(dx * dx + dz * dz);
            }
        }
        sm.length = length;
        if (epochAxes) limitToFineWidths(sm, committed);
        if (naturalHead) taperHead(sm);
        if (p.hydraulicLaw() && fromLake >= 0) keepOutletProfile(v, sm);
        if (!epochAxes && (planformRun == null || !verifyApproaches)) finishLegacyGeometry(k, streamOfNode);
        return coarse;
    }

    private void finishLegacyGeometry(int k, int[] streamOfNode) {
        Stream stream = streams.get(k);
        if (verifyApproaches && stream.receivingStream >= 0) {
            finishApproach(k, stream, streamOfNode, null, reaches.get(stream.reaches[0]).fromLake);
        }
        if (entrenched != null) entrenched.shoulders(k, stream, params.freeboard);
    }

    private void keepOutletProfile(double[][] v, Stream stream) {
        for (int q = 0; q < stream.param.length && stream.param[q] < 1; q++) {
            double blend = Planform.smooth(Math.max(0.0, stream.param[q]));
            double width = WidthLaw.coefficientWidth(params, v[3][q]);
            double depth = stream.water[q] - stream.bed[q];
            stream.width[q] = Math.min(stream.width[q], EpochPlanformCorridor.lerp(width, stream.width[q], blend));
            stream.bed[q] = stream.water[q] - Math.min(depth, EpochPlanformCorridor.lerp(WidthLaw.coefficientDepth(params, width), depth, blend));
        }
    }

    private double[][] headStations(double[][] v, Stream stream) {
        double[] arc = arc(v);
        double limit = state.starts == null ? Math.min(arc[arc.length - 1], Math.min(16.0, 2 * params.baseWidth(v[3][0])))
            : ChannelStarts.headLength(v, arc, stream, params.baseWidth(v[3][0]));
        if (!(limit > 0)) return v;
        stream.headTaperEnd = valueAt(v[5], arc, limit);
        var stations = new java.util.TreeSet<Double>();
        for (double at : arc) stations.add(at);
        for (int i = 1; i <= 4; i++) stations.add(limit * i / 4);
        return resample(v, arc, stations.stream().mapToDouble(Double::doubleValue).toArray());
    }

    private static double[][] resample(double[][] rows, double[] arc, double[] stations) {
        double[][] result = new double[rows.length][stations.length];
        for (int r = 0; r < rows.length; r++) {
            for (int i = 0; i < stations.length; i++) result[r][i] = valueAt(rows[r], arc, stations[i]);
        }
        return result;
    }

    private void taperHead(Stream stream) {
        if (!Double.isFinite(stream.headTaperEnd)) return;
        double[] distance = arc(new double[][] {stream.x, stream.z});
        double length = valueAt(distance, stream.param, stream.headTaperEnd);
        for (int i = 0; i < distance.length && distance[i] < length; i++) {
            double t = distance[i] / length;
            double blend = t * t * (3 - 2 * t);
            if (state.starts != null) stream.width[i] = 1.5 + (stream.width[i] - 1.5) * blend;
            else stream.width[i] *= 0.6 + 0.4 * blend;
            double depth = stream.water[i] - stream.bed[i];
            double shallow = state.starts == null ? 1.25 : 1.0;
            stream.bed[i] = stream.water[i] - (shallow + (depth - shallow) * blend);
        }
    }

    private static void limitToFineWidths(Stream stream, List<FineAxis> axes) {
        int at = 0;
        for (FineAxis axis : axes) {
            var span = axis.span();
            while (at < stream.param.length && stream.param[at] < axis.start()) at++;
            for (int q = at, segment = 0; q < stream.param.length && stream.param[q] <= axis.end(); q++) {
                double along = (stream.param[q] - axis.start()) / (axis.end() - axis.start());
                while (segment + 1 < span.size() - 1 && span.along(segment + 1) < along) segment++;
                double t = clamp01((along - span.along(segment)) / (span.along(segment + 1) - span.along(segment)));
                stream.width[q] = Math.min(stream.width[q], EpochPlanformCorridor.lerp(span.width(segment), span.width(segment + 1), t));
            }
        }
    }

    private double[][] roundUnboundBends(double[][] rows, Stream stream, List<FineAxis> axes, int[] streamOfNode, int streamId) {
        int n = rows[0].length;
        double[][] result = null;
        int at = 0, axis = 0;
        for (int q = 0; q < n; q++) {
            double param = rows[5][q];
            int nodeIndex = (int) param;
            while (axis < axes.size() && axes.get(axis).end() < param - 1) axis++;
            boolean nearFineAxis = axis < axes.size() && axes.get(axis).start() <= param + 1;
            if ((q & 255) == 0) approachControl.check();
            if (q > 0 && q + 1 < n && !nearFineAxis && param == nodeIndex && nodeIndex > 0
                    && nodeIndex + 1 < stream.nodes.length && !stream.junctions.get(nodeIndex - 1)
                    && !stream.junctions.get(nodeIndex) && !stream.junctions.get(nodeIndex + 1)
                    && !heldDry(stream.nodes[nodeIndex])) {
                double ax = rows[0][q] - rows[0][q - 1], az = rows[1][q] - rows[1][q - 1];
                double bx = rows[0][q + 1] - rows[0][q], bz = rows[1][q + 1] - rows[1][q];
                double before = Math.hypot(ax, az), after = Math.hypot(bx, bz);
                double trim = Math.min(4, 0.5 * params.baseWidth(rows[3][q]));
                if (ax * bx + az * bz < 0.71 * before * after) {
                    double a = Math.min(0.2, trim / before), b = Math.min(0.2, trim / after);
                    if (legalCorner(rows, q, a, b, streamId, streamOfNode)) {
                        if (result == null) {
                            result = new double[rows.length][2 * n];
                            for (int r = 0; r < rows.length; r++) System.arraycopy(rows[r], 0, result[r], 0, q);
                        }
                        for (int r = 0; r < rows.length; r++) {
                            result[r][at] = EpochPlanformCorridor.lerp(rows[r][q], rows[r][q - 1], a);
                            result[r][at + 1] = EpochPlanformCorridor.lerp(rows[r][q], rows[r][q + 1], b);
                        }
                        at += 2;
                        continue;
                    }
                }
            }
            if (result != null) {
                for (int r = 0; r < rows.length; r++) result[r][at] = rows[r][q];
            }
            at++;
        }
        if (result == null) return rows;
        for (int r = 0; r < rows.length; r++) result[r] = Arrays.copyOf(result[r], at);
        return result;
    }

    private boolean legalCorner(double[][] rows, int q, double a, double b, int stream, int[] streamOfNode) {
        double ax = EpochPlanformCorridor.lerp(rows[0][q], rows[0][q - 1], a);
        double az = EpochPlanformCorridor.lerp(rows[1][q], rows[1][q - 1], a);
        double bx = EpochPlanformCorridor.lerp(rows[0][q], rows[0][q + 1], b);
        double bz = EpochPlanformCorridor.lerp(rows[1][q], rows[1][q + 1], b);
        double dx = bx - ax, dz = bz - az, length = Math.hypot(dx, dz);
        if (!(length > 0)) return false;
        double halfWidth = 0.5 * params.baseWidth(rows[3][q]);
        double startWater = EpochPlanformCorridor.lerp(rows[2][q], rows[2][q - 1], a);
        double endWater = EpochPlanformCorridor.lerp(rows[2][q], rows[2][q + 1], b);
        int centre = nearestNode(rows[0][q], rows[1][q]);
        int steps = (int) Math.ceil(length);
        for (int i = 0; i <= steps; i++) {
            double at = (double) i / steps;
            double max = EpochPlanformCorridor.lerp(startWater, endWater, at) + params.freeboard + ROOM_TOLERANCE;
            for (int bank = -1; bank <= 1; bank++) {
                int x = (int) Math.round(ax + at * dx - bank * halfWidth * dz / length);
                int z = (int) Math.round(az + at * dz + bank * halfWidth * dx / length);
                if (stripColumn(x, z, centre, stream, streamOfNode, max, false) != null) return false;
            }
        }
        return true;
    }

    /** Shared centre and shore test. An existing bend may not cut a recorded floor. For a straight reach on
     * the current planed floor, use the final bank surface (as in open), keeping older terraces dry. */
    private String stripColumn(int x, int z, int centre, int stream, int[] owners, double limit, boolean straight) {
        int node = nearestNode(x, z);
        var foreign = foreignGround(x, z, node);
        if (foreign != null) return foreign == CourseLine.Refusal.LAKE ? "lake" : "outsideLand";
        if (!state.sameEpochBasin(node, centre)) return "otherBasin";
        if (owners[node] >= 0 && owners[node] != stream) return "otherStream";
        FloorRecord floor = state.floorRecord;
        int step = floor == null ? 0 : floor.step(node);
        if (step != 0 && (!straight || step != floor.steps)) return "terrace";
        // Without epochs there is no exact base. The solved nodes are owned, and the courses read the same ground.
        double raw = exactApproachBase == null ? 0 : exactApproachBase.height(x, z);
        if (!Double.isFinite(raw)) return "unowned";
        double height = step == 0 && exactApproachBase != null ? workingGround(x, z, raw) : bankHeight(x, z);
        return height <= limit ? null : "highGround";
    }

    /** Whether a column, with its nearest node, is no ground for a river, and why. Null if it is. */
    private CourseLine.Refusal foreignGround(int x, int z, int node) {
        if (node < 0 || !state.active(node) || state.wall(node)) return CourseLine.Refusal.OUTSIDE_LAND;
        return (state.flags[node] & (NodeFlags.LAKE | NodeFlags.LAKE_OUTLET)) != 0 || foreignLakeNode(x, z, -1) >= 0
            ? CourseLine.Refusal.LAKE : null;
    }

    private double bankHeight(double x, double z) {
        return terrainAt((x - gridX) / state.lattice.spacing, (z - gridZ) / state.lattice.spacing);
    }

    /**
     * Natural courses in place of {@link #smoothUnbound}. Everything they read is finished: workers ask at any time. A tributary for
     * which no bend is a legal way into its receiver leaves the network with all that flows into it, and the others are drawn anew.
     */
    private void drawCourses(int[] owners, int[] indices, Skeleton skeleton, RowParallel workers, CourseTerrain valley, RiverKinds.Land land) {
        var log = org.apache.logging.log4j.LogManager.getLogger("ReTerraForged");
        int before = streams.size();
        double blocks = 0;
        java.util.function.LongConsumer scratch = bytes -> skeleton.grant.accept(skeleton.bytes() + bytes);
        if (land != null) giveKinds(land, workers, scratch);
        PublicationProgress.report(approachControl, PublicationProgress.Step.CHANNELS, 1, 1);
        while (true) {
            var applied = applyCourses(workers, scratch, valley, null);
            if (applied.lost().isEmpty()) {
                if (streams.size() < before) log.warn("Withdrawn streams in all={} blocks={}", before - streams.size(), Math.round(blocks));
                return;
            }
            blocks += withdraw(applied.lost(), owners, indices, skeleton, log);
        }
    }

    /**
     * Draws natural courses over this network, which was extracted without epochs along the links of its lattice. The caller has added
     * every stream before. No tributary is lost: a join for which no bend is a legal way keeps its place. For the coordinator, which
     * owns the workers.
     *
     * @param st      the terrain that the network was extracted from
     * @param surface its {@link ErosionState#finalElevation()} in blocks, and the ground without rivers at every node that is not active
     * @param owned   not 0 at every node of the landmass
     * @param scratch told the heap bytes that the courses need before any of them exists, and 0 at the end
     */
    public void drawCourses(ErosionState st, float[] surface, byte[] owned, double originX, double originZ, RowParallel workers,
                            SolveControl control, java.util.function.LongConsumer scratch) {
        drawCourses(st, surface, owned, originX, originZ, workers, control, scratch, (CourseTerrain) null, null);
    }

    /** Supplies fans laid before drawing, in lattice node and block coordinates. Both modes own their floor rule during motion. */
    public static void courseFans(ErosionState state, List<RiverFans.Fan> fans) {
        if (state.floorRule != null && RiverPieces.BENDS.on()) state.floorRule.widths().courseFans = List.copyOf(fans);
    }

    /** As above, with the final flow and erosion rule of the Quick valley floors. */
    public void drawCourses(ErosionState st, float[] surface, byte[] owned, double originX, double originZ, RowParallel workers,
                            SolveControl control, java.util.function.LongConsumer scratch, FlowRouting flow, ErosionParameters erosion) {
        drawCourses(st, surface, owned, originX, originZ, workers, control, scratch, flow, erosion, null);
    }

    /** Quick supplies the settled drainage and optional rock and climate inputs before drawing. */
    public void drawCourses(ErosionState st, float[] surface, byte[] owned, double originX, double originZ, RowParallel workers,
                            SolveControl control, java.util.function.LongConsumer scratch, FlowRouting flow, ErosionParameters erosion,
                            RiverKinds.Land land) {
        drawCourses(st, surface, owned, originX, originZ, workers, control, scratch, CourseTerrain.of(st, flow, erosion, null), land);
    }

    private void drawCourses(ErosionState st, float[] surface, byte[] owned, double originX, double originZ, RowParallel workers,
                             SolveControl control, java.util.function.LongConsumer scratch, CourseTerrain valley, RiverKinds.Land land) {
        if (epochAxes || !params.naturalCourses) throw new IllegalStateException("The network was not extracted along the lattice");
        state = st;
        terrain = surface;
        gridX = originX;
        gridZ = originZ;
        approachControl = control;
        try {
            if (land != null) giveKinds(land, workers, scratch);
            var lost = applyCourses(workers, scratch, valley, owned).lost();
            if (!lost.isEmpty()) throw new IllegalStateException("A join without epochs has no place to keep: " + lost);
        } finally {
            state = null;
            terrain = null;
            approachControl = null;
        }
    }

    /** Once, before the first river is drawn or lost: the courses follow the kind of the river, and the rivers that are left keep theirs. */
    private void giveKinds(RiverKinds.Land land, RowParallel workers, java.util.function.LongConsumer scratch) {
        var kinds = RiverKindSurvey.run(this, state, terrain, gridX, gridZ, land, workers, scratch, approachControl.riverLease());
        for (int k = 0; k < kinds.length; k++) streams.get(k).kinds = kinds[k];
    }

    // Quick owns whole nodes. An epoch can own only part of a node's footprint.
    private boolean ownsCourseColumn(byte[] owned, int x, int z, int node) {
        return epochAxes ? exactApproachBase.owns(x, z) : owned[node] != 0 && Float.isFinite(terrain[node]);
    }

    CourseLine.Ground courseGround(byte[] owned) {
        FloorRecord floor = state.floorRecord;
        return new CourseLine.Ground() {
            @Override public double height(double x, double z) { return bankHeight(x, z); }

            @Override public double seaLevel() { return state.seaLevel; }

            @Override public double lake(double x, double z) {
                int node = foreignLakeNode((int) Math.round(x), (int) Math.round(z), -1);
                return node < 0 ? Double.NaN : state.lakeLevel[state.lakeId.get(node)];
            }

            @Override public int waterTopY(double water) {
                return state.q4Placement == null ? (int) Math.floor(water) : state.q4Placement.gate().quantizer().waterTopY(water);
            }

            // The border of a basin is no obstacle of its own. A divide is higher than the banks, a river behind it has its half of
            // the gap, and beside a mouth every strip of beach is a basin that drains straight into the sea.
            @Override public CourseLine.Refusal refusal(double x, double z) {
                int column = (int) Math.round(x), row = (int) Math.round(z);
                int node = nearestNode(column, row);
                var foreign = foreignGround(column, row, node);
                if (foreign != null) return foreign;
                return ownsCourseColumn(owned, column, row, node) ? null : CourseLine.Refusal.UNOWNED;
            }

            @Override public boolean terrace(double x, double z, double bankTop) {
                // As TerraceClasses has it: abandoned for some steps, and standing over the bank. Younger or lower floors flood.
                int node = floor == null ? -1 : nearestNode(x, z), step = node < 0 ? 0 : floor.step(node);
                return step != 0 && step <= floor.steps - TerraceClasses.ABANDONED_STEPS
                    && floor.height(node) - bankTop >= TerraceClasses.MIN_HEIGHT;
            }
        };
    }

    /** Puts the courses into the network unless a river is lost, and keeps what held them back. */
    private RiverCourses.Applied applyCourses(RowParallel workers, java.util.function.LongConsumer scratch, CourseTerrain valley,
                                              byte[] owned) {
        var rules = new CourseRules(params, state.lattice.spacing, state.epochRead == null ? new ReadParameters() : state.epochRead, valley);
        CourseJoins.Certificate check = (stream, rows, start) -> carriesApproach(stream, rows, start, owned);
        var ground = courseGround(owned);
        var applied = RiverCourses.apply(this, rules, ground, check, workers, scratch, approachControl);
        if (applied.lost().isEmpty() && RiverPieces.TYPES.on()) RiverSteps.grade(this, state, ground, rules, approachControl);
        if (applied.lost().isEmpty()) smoothingRejections = applied.refused();
        return applied;
    }

    /** Returns how many blocks of river go with the lost ones. */
    private double withdraw(List<RiverCourses.Lost> lost, int[] owners, int[] indices, Skeleton skeleton,
                            org.apache.logging.log4j.Logger log) {
        var branches = new Retirements(streams, owners);
        double all = 0;
        for (var loss : lost) {
            if (branches.retired.get(loss.river())) continue;
            Stream s = streams.get(loss.river());
            double blocks = 0;
            int before = branches.retired.cardinality();
            for (int k : branches.retire(loss.river())) blocks += streams.get(k).length;
            all += blocks;
            log.warn("Withdrawn tributary stream={} receiver={} from=({}, {}) to=({}, {}) blocks={} streams={} branchBlocks={}"
                    + " refusedBends={}",
                loss.river(), s.receivingStream, s.x[0], s.z[0], s.x[s.mouthVertex], s.z[s.mouthVertex], Math.round(s.length),
                branches.retired.cardinality() - before, Math.round(blocks), loss.reasons());
            s.approachRefused = true;
            s.receivingStream = -1;
            s.joinStation = -1;
            s.joinWater = Double.NaN;
        }
        retireDisconnected(branches.retired, owners, indices, skeleton);
        return all;
    }

    /** {@link CourseJoins.Certificate} of a drawn approach, as {@link #finishApproach} gives it. Third rivers and the band of the
     * receiver have moved since and are judged by {@link CourseJoins}. */
    private boolean carriesApproach(int stream, double[][] rows, int start, byte[] owned) {
        Stream s = streams.get(stream);
        int fromLake = reaches.get(s.reaches[0]).fromLake, outlet = fromLake < 0 ? -1 : state.lakeOutlet[fromLake];
        TerminalApproach.LegalStep legal = (fx, fz, x, z) -> {
            int node = nearestNode(x, z);
            return node >= 0 && ownsCourseColumn(owned, x, z, node) && validBank(node, s.endNode, fromLake, outlet)
                && foreignLakeNode(x, z, fromLake) < 0;
        };
        return state.q4Placement == null ? legalExistingApproach(rows, start, legal, true)
            : ensureQuantizedWaterOverlap(rows, start, state.q4Placement.gate().quantizer(), WidthLaw.MAX_DEPTH_BLOCKS,
                state.epochRead, outletLevel(fromLake), legal);
    }

    private void smoothUnbound(int[] owners) {
        var smoothing = new UnboundSmoothing(this, state.lattice.spacing, minWetHalf(), approachControl, this::bankHeight,
            (stream, centre, x, z, water) -> stripColumn(x, z, centre, stream, owners,
                water + params.freeboard + ROOM_TOLERANCE, true));
        smoothing.apply();
        smoothedSpans = List.copyOf(smoothing.spans);
        smoothingRejections = java.util.Collections.unmodifiableMap(smoothing.rejections);
    }

    private double[] baseWidths(double[][] v) {
        Parameters p = params;
        int m = v[0].length;
        double[] w = new double[m];
        for (int t = 0; t < m; t++) w[t] = p.baseWidth(v[3][t]);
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
        int lake = last.lakeMouth ? st.lakeId.get(last.endNode) : -1;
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
                    boolean water = lake >= 0 ? st.lakeId.get(j) == lake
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
     * A lake can cap the tributary just below the receiver in double precision. If the ordinary search fails, accept a
     * interior station in the same corridor at the identical stored water plane while retaining the tributary's cap.
     */
    private void snapToReceiver(double[][] v, Stream sm, int[] streamOfNode, int[] indexOfNode, boolean lakeOutlet) {
        Stream recv = streams.get(sm.receivingStream);
        int last = v[0].length - 1;
        if (streamOfNode[sm.endNode] != sm.receivingStream || recv.x == null) return;
        double from = indexOfNode[sm.endNode];
        double terminal = v[2][last];
        if (epochAxes || params.naturalCourses) {
            int pin = Arrays.binarySearch(recv.param, from);
            if (pin < 0 || recv.water[pin] > terminal && (!lakeOutlet || (float) recv.water[pin] != (float) terminal)) {
                // The epochs look for the station again. Here the lines meet at the node, and the courses judge the levels.
                if (!epochAxes) sm.joinStation = atOrAfter(recv.param, from);
                return;
            }
            v[2][last] = Math.min(terminal, recv.water[pin]);
            v[0][last] = recv.x[pin];
            v[1][last] = recv.z[pin];
            sm.joinWater = v[2][last];
            sm.joinStation = pin;
            return;
        }
        int best = receiverStation(recv, from, v[0][last], v[1][last], terminal, false);
        if (best >= 0) v[2][last] = recv.water[best];
        else if (sameStoredPlaneJoin && lakeOutlet) best = receiverStation(recv, from, v[0][last], v[1][last], terminal, true);
        if (best < 0) return;
        v[0][last] = recv.x[best];
        v[1][last] = recv.z[best];
        sm.joinWater = v[2][last];
        sm.joinStation = best;
    }

    private double minWetHalf() {
        return state.epochRead == null ? new ReadParameters().minHalfWidth : state.epochRead.minHalfWidth;
    }

    // Allocate the reverse edges only after the first failed approach. At that point
    // the clipped stream has cleared its receiver, but its end node still names it.
    static final class Retirements {
        private final int[] first, next, branch;
        final BitSet retired = new BitSet();
        private final BitSet excluded = new BitSet();
        private int lastBlocker = -1;

        Retirements(List<Stream> streams, int[] owners) {
            first = new int[streams.size()];
            next = new int[streams.size()];
            branch = new int[streams.size()];
            Arrays.fill(first, -1);
            for (int k = 0; k < streams.size(); k++) {
                Stream s = streams.get(k);
                int receiver = s.approachRefused ? owners[s.endNode] : s.receivingStream;
                if (receiver < 0) continue;
                next[k] = first[receiver];
                first[receiver] = k;
            }
        }

        private int collect(int root) {
            int count = 1;
            branch[0] = root;
            for (int i = 0; i < count; i++) {
                for (int child = first[branch[i]]; child >= 0; child = next[child]) branch[count++] = child;
            }
            return count;
        }

        /** Takes a branch out and returns its streams. */
        int[] retire(int root) {
            int count = collect(root);
            for (int i = 0; i < count; i++) retired.set(branch[i]);
            return Arrays.copyOf(branch, count);
        }

        void withdraw(int root, WetBandIndex bands) {
            int count = collect(root);
            for (int i = 0; i < count; i++) {
                int k = branch[i];
                retired.set(k);
                if (bands.blockedBefore(k, root)) lastBlocker = root;
                bands.clear(k);
            }
        }

        boolean replay(List<Stream> streams, int[] owners, int[] indices) {
            if (lastBlocker < 0) return false;
            // An earlier blocker may itself have failed because of a later withdrawal.
            // Commit only the last blocking loss. Each replay still excludes a new branch.
            int count = collect(lastBlocker);
            for (int i = 0; i < count; i++) excluded.set(branch[i]);
            lastBlocker = -1;
            retired.clear();
            retired.or(excluded);

            // Receivers precede donors. Restore all live pins before geometry rounds any bends.
            for (int k = 0; k < streams.size(); k++) {
                if (retired.get(k)) continue;
                Stream s = streams.get(k);
                s.junctions.clear();
                if (s.approachRefused) s.receivingStream = owners[s.endNode];
                if (s.receivingStream >= 0) streams.get(s.receivingStream).junctions.set(indices[s.endNode]);
            }
            return true;
        }
    }

    private BitSet finishEpochApproaches(double[][][] coarse, int[] owners, int[] indices, FlowRouting routing) {
        Retirements losses = null;
        do {
            // A later sibling's actual wet width matters at a lattice tie too.
            approachBands = new WetBandIndex(minWetHalf(), 0);
            for (int k = 0; k < streams.size(); k++) {
                if (losses != null && losses.retired.get(k)) continue;
                Stream s = streams.get(k);
                if (losses != null) {
                    // Rebuild in receiver order, including any trunk that acquired a
                    // contact knot. The six coarse rows alone are not a full profile.
                    approachControl.check();
                    s.approachRefused = s.approachRepaired = s.approachCapped = false;
                    s.joinStation = -1;
                    s.joinWater = Double.NaN;
                    s.terminalRepairStart = Double.POSITIVE_INFINITY;
                    coarse[k] = geometry(state, routing, k, gridX, gridZ, owners, indices);
                }
                approachBands.replace(k, s);
            }
            for (int k = 0; k < streams.size(); k++) {
                Stream s = streams.get(k);
                if (s.receivingStream < 0 || losses != null && losses.retired.get(k)) continue;
                int receiver = s.receivingStream;
                Stream trunk = streams.get(receiver);
                if (owners[s.endNode] != receiver || trunk.param.length == 0) {
                    throw new IllegalStateException("Invalid receiver for stream " + k + " at node " + s.endNode);
                }
                // The receiver's cap or a previous contact may have inserted new stations.
                s.joinStation = atOrAfter(trunk.param, indices[s.endNode]);
                double[] oldStations = trunk.param;
                finishApproach(k, s, owners, coarse[k], reaches.get(s.reaches[0]).fromLake);
                if (s.approachRefused) {
                    if (losses == null) losses = new Retirements(streams, owners);
                    losses.withdraw(k, approachBands);
                } else {
                    approachBands.replace(k, s);
                }
                if (trunk.param != oldStations) approachBands.replace(receiver, trunk);
            }
            approachBands = null;
        } while (losses != null && losses.replay(streams, owners, indices));
        org.apache.logging.log4j.LogManager.getLogger("ReTerraForged").debug(
            "Channel network streams={} approachRefused={}", streams.size(), approachRefusedCount());
        return losses == null ? null : losses.retired;
    }

    /** A clipped prefix has no hydraulic outlet. Retire its branch once, before smoothing,
     * raster flags, valley membership and vectors can acquire conflicting stream IDs.
     * Keep the physical drainage graph and independent lake inlets intact. */
    private void retireDisconnected(BitSet retired, int[] owners, int[] indices, Skeleton skeleton) {
        var work = new ReachWork(reaches.size(), skeleton);
        var clipped = new ArrayList<Stream>();
        int live = 0;
        for (int k = 0; k < streams.size(); k++) {
            Stream s = streams.get(k);
            if (retired.get(k)) {
                for (int node : s.nodes) {
                    nodeOrder[node] = 0;
                    owners[node] = -1;
                }
                committedFineSpans -= s.phaseLinks.size();
                if (s.approachRefused) {
                    // A provisional failure can disappear when a later blocker retires.
                    int downstream = reaches.get(s.reaches[s.reaches.length - 1]).downstreamReach;
                    org.apache.logging.log4j.LogManager.getLogger("ReTerraForged").warn(
                        "Uncertified confluence stream={} receiver={} pin={} lastLegal=({}, {})",
                        k, reaches.get(downstream).stream, s.endNode, s.x[s.mouthVertex], s.z[s.mouthVertex]);
                    s.reaches = new int[0];
                    clipped.add(s);
                }
                continue;
            }
            work.set(k, 0, live);
            if (s.receivingStream >= 0) {
                s.receivingStream = work.get(s.receivingStream, 0);
                streams.get(s.receivingStream).junctions.set(indices[s.endNode]);
            }
            s.junctions.clear();
            for (int node : s.nodes) owners[node] = live;
            streams.set(live++, s);
        }
        streams.subList(live, streams.size()).clear();
        clippedApproaches = List.copyOf(clipped);

        // Reaches also follow downstream-first order. Only an inlet ending in a lake
        // can survive the loss of its downstream reach (the lake's outlet stream).
        int kept = 0;
        for (int k = 0; k < reaches.size(); k++) {
            Reach r = reaches.get(k);
            if (retired.get(r.stream)) {
                work.set(k, 1, -1);
                continue;
            }
            r.stream = work.get(r.stream, 0);
            if (r.downstreamReach >= 0) {
                r.downstreamReach = work.get(r.downstreamReach, 1);
                if (r.downstreamReach < 0) r.throughLake = false;
            }
            work.set(k, 1, kept);
            nodeWater[kept] = nodeWater[k];
            reaches.set(kept++, r);
        }
        reaches.subList(kept, reaches.size()).clear();
        nodeWater = Arrays.copyOf(nodeWater, kept);
        for (Stream s : streams) {
            for (int i = 0; i < s.reaches.length; i++) s.reaches[i] = work.get(s.reaches[i], 1);
            s.order = 0;
        }
        for (int[] page : work.pages) Arrays.fill(page, 0);
        strahler(work);
        for (Reach r : reaches) {
            Stream s = streams.get(r.stream);
            s.order = Math.max(s.order, r.order);
            for (int node : r.nodes) nodeOrder[node] = (byte) Math.min(127, r.order);
        }
        skeleton.grant.accept(skeleton.bytes());
    }

    private static AdaptiveDrainage.Refusal uncertifiedTerminal(int stream, Stream channel, String reason) {
        return new AdaptiveDrainage.Refusal(AdaptiveDrainage.Reason.UNCERTIFIED_TERMINAL,
            "stream " + stream + " at node " + channel.endNode + ": " + reason);
    }

    private void finishApproach(int stream, Stream tributary, int[] streamOfNode, double[][] coarse, int fromLake) {
        if (tributary.joinStation < 0) {
            if (epochAxes) throw uncertifiedTerminal(stream, tributary, "missing receiver station");
            tributary.approachRefused = true;
            return;
        }
        Stream receiver = streams.get(tributary.receivingStream);
        double trunkWidth = receiver.width[tributary.joinStation];
        double[][] rows = profile(tributary);
        double[] distance = arc(rows);
        int last = distance.length - 1;
        if (last == 0 || distance[last] == 0) {
            if (epochAxes && !Double.isFinite(tributary.joinWater)) {
                throw uncertifiedTerminal(stream, tributary, "missing terminal interval and receiver");
            }
            return;
        }
        int tail = atOrBefore(distance, Math.max(0.0, distance[last] - 2.0 * trunkWidth));
        if (epochAxes && fromLake >= 0) tail = Math.max(tail, atOrAfter(tributary.param, 0));
        if (epochAxes && !tributary.junctions.isEmpty()) {
            tail = Math.max(tail, atOrAfter(tributary.param, tributary.junctions.length() - 1));
        }
        for (PhaseLink link : tributary.phaseLinks) tail = Math.max(tail, atOrAfter(tributary.param, link.end()));
        double reach = Math.max(1.0, 0.5 * trunkWidth);
        if (epochAxes) {
            tributary.terminalRepairStart = rows[6][tail];
            var approach = new Approach(stream, streamOfNode, fromLake, reach, rows, tail);
            if (!approach.direct()) {
                double[][] original = coarse == null ? rows : coarseApproach(rows, coarse, tail);
                if ((!Arrays.equals(original[0], rows[0]) || !Arrays.equals(original[1], rows[1]))
                        && new Approach(stream, streamOfNode, fromLake, reach, original, tail).direct()) {
                    rows = original;
                    approach.repaired("coarse", 0, rows[0].length - 1 - tail);
                } else {
                    rows = approach.route();
                    if (rows == null) {
                        long cpu = EvolutionMetrics.coordinator();
                        rows = approach.levelContact();
                        if (rows == null) {
                            if (!params.naturalCourses) {
                                approach.stopAtLastLegalPixel();
                                return;
                            }
                            tributary.approachOpen = true;
                            rows = approach.line;
                        }
                        reach = Math.max(1.0, 0.5 * receiver.width[tributary.joinStation]);
                        if (cpu != 0 && !tributary.approachOpen) org.apache.logging.log4j.LogManager.getLogger("ReTerraForged").info(
                            "Level confluence stream={} x={} z={} cpuNanos={}", stream, receiver.x[tributary.joinStation],
                            receiver.z[tributary.joinStation], EvolutionMetrics.coordinator() - cpu);
                    }
                    trunkWidth = receiver.width[tributary.joinStation];
                }
            }
        } else {
            rows = legacyApproach(rows, tail, streamOfNode, stream, tributary, reach);
        }
        distance = arc(rows);
        rows = distinctApproachStations(rows, distance);
        distance = arc(rows);
        if (distance.length < 2) return;
        TerminalApproach.Widths cap = TerminalApproach.cap(distance, rows[4], trunkWidth, 0.25);
        if (cap.changed()) {
            rows = resample(rows, distance, cap.station());
            rows[4] = cap.fullWidth();
            tributary.approachCapped = true;
        }
        if (params.c4Hydraulics) rows = joinBed(rows, receiver, tributary.joinStation, trunkWidth, fromLake >= 0);
        if (epochAxes && state.q4Placement != null && !tributary.approachOpen) {
            int start = atOrAfter(rows[6], tributary.terminalRepairStart);
            if (start < rows[0].length - 1) {
                Approach finalAxis = new Approach(stream, streamOfNode, fromLake, reach, rows, start);
                if (!ensureQuantizedWaterOverlap(rows, start, state.q4Placement.gate().quantizer(), WidthLaw.MAX_DEPTH_BLOCKS,
                        state.epochRead, outletLevel(fromLake), (fx, fz, x, z) -> finalAxis.column(x, z) != null)) {
                    if (!params.naturalCourses) {
                        finalAxis.stopAtLastLegalPixel();
                        return;
                    }
                    tributary.approachOpen = true;
                }
            }
        }
        setProfile(tributary, rows);
        tributary.mouthVertex = rows[0].length - 1;
        tributary.length = distance[distance.length - 1];
    }

    /** Seed of the noise that makes a stream vary along its course in its own way. The outlet of a lake may have no node of its own. */
    static int noiseSeed(Parameters p, Stream s) {
        return p.seed * 977 + (s.nodes.length == 0 ? s.endNode : s.nodes[0]);
    }

    /** All rows of a stream with an entry for each vertex, the arrays of the stream itself: in blocks, the last one in nodes along it. */
    public static double[][] profile(Stream s) {
        return new double[][] {s.x, s.z, s.water, s.bed, s.width, s.baseWidth, s.param};
    }

    static void setProfile(Stream s, double[][] rows) {
        s.x = rows[0];
        s.z = rows[1];
        s.water = rows[2];
        s.bed = rows[3];
        s.width = rows[4];
        s.baseWidth = rows[5];
        s.param = rows[6];
    }

    /** Non-epoch planforms retain their original centre test and breadth-first repair. */
    private double[][] legacyApproach(double[][] rows, int start, int[] owners, int stream, Stream s, double reach) {
        int last = rows[0].length - 1;
        int jx = (int) Math.round(rows[0][last]), jz = (int) Math.round(rows[1][last]);
        TerminalApproach.LegalStep legal = (fx, fz, x, z) -> {
            int node = nearestNode(x, z);
            if (node < 0 || !Double.isFinite(exactApproachBase.height(x, z)) || state.wall(node)
                    || NodeFlags.fixed(state.flags[node])) return false;
            int owner = owners[node];
            if (owner >= 0 && owner != stream && owner != s.receivingStream) return false;
            if (owner == s.receivingStream && Math.hypot((double) x - jx, (double) z - jz) > reach + state.lattice.spacing * 0.5) return false;
            return project(rows, start, x, z).distance <= reach;
        };
        if (legalExistingApproach(rows, start, legal, false)) return rows;
        var path = repairApproach(rows, start, jx, jz, reach, legal);
        if (path == null) {
            s.approachRefused = true;
            return rows;
        }
        s.approachRepaired = true;
        return detour(rows, arc(rows), start, path);
    }

    private static double[][] coarseApproach(double[][] rows, double[][] coarse, int start) {
        int last = rows[0].length - 1;
        int firstCoarse = atOrAfter(coarse[5], rows[6][start]);
        if (coarse[5][firstCoarse] <= rows[6][start]) firstCoarse++;
        int endCoarse = atOrAfter(coarse[5], rows[6][last]);
        int count = start + 2 + Math.max(0, endCoarse - firstCoarse);
        double[][] result = new double[rows.length][count];
        for (int r = 0; r < rows.length; r++) {
            System.arraycopy(rows[r], 0, result[r], 0, start + 1);
            for (int q = firstCoarse; q < endCoarse; q++) {
                result[r][start + 1 + q - firstCoarse] = r < 2 ? coarse[r][q] : valueAt(rows[r], rows[6], coarse[5][q]);
            }
            result[r][count - 1] = rows[r][last];
        }
        return result;
    }

    private static double[][] joinBed(double[][] rows, Stream receiver, int join, double width, boolean outlet) {
        double[] distance = arc(rows);
        int last = distance.length - 1;
        double length = Math.min(distance[last], Math.clamp(2.0 * width, 12.0, 64.0));
        if (outlet) length = Math.min(length, distance[last] - valueAt(distance, rows[6], 0));
        if (!(length > 0)) return rows;
        var stations = new java.util.TreeSet<Double>();
        for (double at : distance) stations.add(at);
        for (int i = 1; i <= 4; i++) stations.add(distance[last] - length * i / 4);
        double[] refined = stations.stream().mapToDouble(Double::doubleValue).toArray();
        rows = resample(rows, distance, refined);
        distance = refined;
        last = distance.length - 1;
        double sharedDepth = receiver.water[join] - receiver.bed[join];
        for (int q = last; q >= 0 && distance[last] - distance[q] < length; q--) {
            double t = 1 - (distance[last] - distance[q]) / length;
            double depth = rows[2][q] - rows[3][q];
            rows[3][q] = rows[2][q] - EpochPlanformCorridor.lerp(depth, sharedDepth, t * t * (3 - 2 * t));
        }
        return rows;
    }

    private static final double CORE = Math.sqrt(0.5);

    private record Projection(int segment, double t, double distance) {
        double at(double[] row) {
            return EpochPlanformCorridor.lerp(row[segment], row[segment + 1], t);
        }
    }

    private static Projection project(double[][] line, int start, int x, int z) {
        double best = Double.POSITIVE_INFINITY, fraction = 0;
        int closest = start;
        for (int q = start; q + 1 < line[0].length; q++) {
            double ax = line[0][q], az = line[1][q], dx = line[0][q + 1] - ax, dz = line[1][q + 1] - az;
            double length = dx * dx + dz * dz;
            double t = length == 0 ? 0 : clamp01(((x - ax) * dx + (z - az) * dz) / length);
            double distance = Math.hypot(x - ax - t * dx, z - az - t * dz);
            if (distance >= best) continue;
            best = distance;
            closest = q;
            fraction = t;
        }
        return new Projection(closest, fraction, best);
    }

    private record CommittedEdge(int a, int b, double ax, double az, double bx, double bz) {
        boolean contains(double x, double z) {
            return x >= Math.min(ax, bx) && x <= Math.max(ax, bx) && z >= Math.min(az, bz) && z <= Math.max(az, bz);
        }

        boolean onSegment(double x, double z) {
            double dx = bx - ax, dz = bz - az;
            double t = clamp01(((x - ax) * dx + (z - az) * dz) / (dx * dx + dz * dz));
            return Math.hypot(x - ax - t * dx, z - az - t * dz) <= 1e-6;
        }
    }

    private boolean validBank(int node, int pin, int fromLake, int outlet) {
        return !state.wall(node) && !NodeFlags.fixed(state.flags[node]) && state.sameEpochBasin(node, pin)
            && ((state.flags[node] & NodeFlags.LAKE_OUTLET) == 0 || node == outlet)
            && (state.lakeId.get(node) < 0 || state.lakeId.get(node) == fromLake);
    }

    private CommittedEdge committedEdge(double[][] line, int q, Stream s, int fromLake, int outlet) {
        int i = (int) Math.floor(line[6][q]);
        if (i < 0 || i >= s.nodes.length || line[6][q + 1] > i + 1) return null;
        int a = s.nodes[i], b = i + 1 == s.nodes.length ? s.endNode : s.nodes[i + 1];
        if (materialReceivers[a] != b || !validBank(a, s.endNode, fromLake, outlet)
                || !validBank(b, s.endNode, fromLake, outlet)) return null;
        int w = state.lattice.width;
        if (Math.max(Math.abs(a % w - b % w), Math.abs(a / w - b / w)) != 1) return null;
        var edge = new CommittedEdge(a, b, nodeX(a), nodeZ(a), nodeX(b), nodeZ(b));
        return edge.onSegment(line[0][q], line[1][q]) && edge.onSegment(line[0][q + 1], line[1][q + 1]) ? edge : null;
    }

    // Orient the cell from a (0,0) to b (1,1). Only the flank on this side of the
    // directed diagonal contributes. Its weight vanishes on the river itself.
    static double triangleDelta(double u, double v, double a, double b, double flankX, double flankZ) {
        return (1 - Math.max(u, v)) * a + Math.min(u, v) * b + Math.abs(u - v) * (u > v ? flankX : flankZ);
    }

    private double edgeConsistentGround(double x, double z, double raw, CommittedEdge edge) {
        if (edge == null || edge.ax == edge.bx || edge.az == edge.bz || !edge.contains(x, z)) return workingGround(x, z, raw);
        int w = state.lattice.width;
        int a = edge.a, b = edge.b, fx = a / w * w + b % w, fz = b / w * w + a % w;
        double delta = triangleDelta((x - edge.ax) / (edge.bx - edge.ax), (z - edge.az) / (edge.bz - edge.az),
            terrain[a] - state.z0[a], terrain[b] - state.z0[b], terrain[fx] - state.z0[fx], terrain[fz] - state.z0[fz]);
        return ErosionSolver.baseAt((float) raw, state.seaLevel, state.adaptiveDatumScale) + delta;
    }

    /** Return the nearest supplying lake control for the same signed test as lakeWet. */
    private int foreignLakeNode(int x, int z, int fromLake) {
        if (state.lakeCount == 0) return -1;
        Lattice grid = state.lattice;
        double u = (x - gridX) / grid.spacing, v = (z - gridZ) / grid.spacing;
        int col = (int) Math.floor(u), row = (int) Math.floor(v);
        if (col < 0 || row < 0 || col >= grid.width - 1 || row >= grid.height - 1) return -1;
        int origin = row * grid.width + col;
        u -= col;
        v -= row;
        int lake = -1, source = -1;
        double nearest = Double.POSITIVE_INFINITY;
        for (int corner = 0; corner < 4; corner++) {
            int n = origin + (corner & 1) + (corner >> 1) * grid.width;
            if (state.lakeId.get(n) < 0) continue;
            double du = (corner & 1) - u, dv = (corner >> 1) - v;
            double d = du * du + dv * dv;
            if (d < nearest) {
                nearest = d;
                lake = state.lakeId.get(n);
                source = n;
            }
        }
        if (lake < 0 || lake == fromLake) return -1;
        double level = state.lakeLevel[lake];
        double a = lakeDifference(origin, lake, level), b = lakeDifference(origin + 1, lake, level);
        double c = lakeDifference(origin + grid.width, lake, level), d = lakeDifference(origin + grid.width + 1, lake, level);
        return (a * (1 - u) + b * u) * (1 - v) + (c * (1 - u) + d * u) * v < 0 ? source : -1;
    }

    // A filled, committed spill flat can already be wet under the neighbouring
    // lake's interpolation. Share the existing water layer only along that
    // level contact. Neither lake membership nor the receiving pin is moved.
    static boolean sharedSpillLayer(ErosionState st, int a, int b, int source, double upper, double lower,
                                    double pin, Round6Contracts.Quantizer quantizer) {
        if (quantizer == null || !Double.isFinite(pin) || upper != pin || lower != pin
                || st.lakeId.get(a) >= 0 || st.lakeId.get(b) >= 0
                || (st.flags[a] & st.flags[b] & NodeFlags.FILLED) == 0
                || !st.sameEpochBasin(a, source) || !st.sameEpochBasin(b, source)) return false;
        int lake = st.lakeId.get(source);
        if (lake < 0 || !Float.isFinite(st.lakeLevel[lake])) return false;
        return quantizer.waterTopY(st.lakeLevel[lake]) == quantizer.waterTopY((float) pin);
    }

    private double lakeDifference(int node, int lake, double level) {
        double g = StoredForm.quantize(terrain[node], StoredForm.Z_QUANTUM) * StoredForm.Z_QUANTUM - level;
        if (state.lakeId.get(node) == lake) return g;
        return (state.flags[node] & NodeFlags.FILLED) != 0 ? g - 0.5 : Math.max(0, g);
    }

    private record Column(boolean direct, double excess, double terrace) {
        double resistance() { return 1 + excess + terrace; }
    }

    private final class Approach {
        final int stream, fromLake, outlet, start, last, jx, jz;
        final int[] owners;
        final Stream tributary, trunk;
        final double reach, searchReach;
        final double[][] line;
        final CommittedEdge[] edges;

        Approach(int stream, int[] owners, int fromLake, double reach, double[][] line, int start) {
            this.stream = stream;
            this.owners = owners;
            this.tributary = streams.get(stream);
            this.trunk = streams.get(tributary.receivingStream);
            this.fromLake = fromLake;
            this.outlet = fromLake < 0 ? -1 : state.lakeOutlet[fromLake];
            this.reach = reach;
            this.searchReach = Math.max(reach, state.lattice.spacing);
            this.line = line;
            this.start = start;
            this.last = line[0].length - 1;
            this.jx = (int) Math.round(line[0][last]);
            this.jz = (int) Math.round(line[1][last]);
            this.edges = new CommittedEdge[last - start];
            for (int q = start; q < last; q++) edges[q - start] = committedEdge(line, q, tributary, fromLake, outlet);
        }

        boolean direct() {
            if (!Double.isFinite(tributary.joinWater)) return false;
            return legalExistingApproach(line, start, (fx, fz, x, z) -> {
                Column c = column(x, z);
                return c != null && c.direct;
            }, true);
        }

        private Column column(int x, int z) {
            Projection p = project(line, start, x, z);
            if (p.distance > searchReach) return null;
            int node = nearestNode(x, z);
            if (node < 0) return null;
            double raw = exactApproachBase.height(x, z);
            if (!Double.isFinite(raw)) return null;
            CommittedEdge edge = edges[p.segment - start];
            boolean core = edge != null && p.distance <= CORE && edge.contains(x, z);
            if (core) {
                int source = foreignLakeNode(x, z, fromLake);
                if (source >= 0 && (!edge.onSegment(x, z) || !sharedSpillLayer(state, edge.a, edge.b, source,
                        line[2][p.segment], line[2][p.segment + 1], tributary.joinWater,
                        state.q4Placement == null ? null : state.q4Placement.gate().quantizer()))) return null;
                if ((state.wall(node) || NodeFlags.fixed(state.flags[node])) && raw < state.seaLevel) return null;
            } else if (!validBank(node, tributary.endNode, fromLake, p.distance <= CORE ? outlet : -1)) {
                return null;
            }
            double water = p.at(line[2]), bed = p.at(line[3]);
            if (!(bed < water)) return null;
            if (state.q4Placement != null) {
                var quantizer = state.q4Placement.gate().quantizer();
                int top = quantizer.waterTopY(water);
                if (quantizer.solidTopY(bed) >= top && quantizer.solidTopY(water - WidthLaw.MAX_DEPTH_BLOCKS) >= top) return null;
            }
            int owner = owners[node];
            if (approachBands.thirdStream(stream, tributary.receivingStream, jx, jz, x, z,
                    band -> incomingCap(band, x, z))) return null;
            if (owner == tributary.receivingStream && Math.hypot((double) x - jx, (double) z - jz) > reach + state.lattice.spacing * 0.5
                    && !outsideWetBand(trunk, x, z)
                    && !overlapsPinnedLink(tributary, node, x, z, p.distance, p.at(line[4]), water, bed)) return null;

            FloorRecord floors = state.floorRecord;
            int age = owner < 0 && floors != null ? floors.step(node) : 0;
            double bank = water + params.freeboard;
            double ax = p.at(line[0]), az = p.at(line[1]);
            double reference = exactApproachBase.height((int) Math.round(ax), (int) Math.round(az));
            double envelope = Double.isFinite(reference) ? Math.max(bank, edgeConsistentGround(ax, az, reference, edge)) : bank;
            double excess = Math.max(0, edgeConsistentGround(x, z, raw, edge) - envelope);
            double terrace = age != 0 && age <= floors.steps - TerraceClasses.ABANDONED_STEPS
                ? Math.max(0, floors.height(node) - bank) : 0;
            return new Column(core || p.distance <= CORE && age == 0 || excess <= ROOM_TOLERANCE, excess, terrace);
        }

        // A short reach can start at the preceding confluence. Its incoming mouth already
        // shares that station's water. Only the downstream cap of the incident chord is
        // shared, never the feeder's upstream axis, a returning arm or a different river.
        private boolean incomingCap(WetBandIndex.Band band, int x, int z) {
            double at = line[6][start];
            int node = (int) at;
            if (node < 0 || node != at || !tributary.junctions.get(node)) return false;
            Stream feeder = streams.get(band.stream());
            if (feeder.receivingStream != stream || feeder.endNode != tributary.nodes[node]
                    || band.segment() != feeder.x.length - 2 || band.fraction(x, z) != 1) return false;
            return band.bx() == (float) line[0][start] && band.bz() == (float) line[1][start]
                && (float) feeder.joinWater == (float) line[2][start]
                && band.distance(x, z, 1) < Math.max(minWetHalf(), 0.5 * (float) line[4][start]);
        }

        private double resistance(int x, int z) {
            Column c = column(x, z);
            return c == null ? Double.POSITIVE_INFINITY : c.resistance();
        }

        void repaired(String mode, double cut, int steps) {
            tributary.approachRepaired = true;
            org.apache.logging.log4j.LogManager.getLogger("ReTerraForged").info(
                "Confluence stream={} receiver={} pin={} mode={} maxExcessCut={} steps={}",
                stream, tributary.receivingStream, tributary.endNode, mode, cut, steps);
        }

        double[][] route() {
            int sx = (int) Math.round(line[0][start]), sz = (int) Math.round(line[1][start]);
            BlockWindow window = TerminalApproach.window(line, start, searchReach);
            if (window == null) return null;
            boolean moveStart = column(sx, sz) == null;
            if (moveStart) {
                if (fixedStart()) return null;
                int anchor = nearestAnchor(window, sx, sz);
                if (anchor < 0) return null;
                sx = window.x(anchor);
                sz = window.z(anchor);
            }
            var path = !moveStart && Double.isFinite(tributary.joinWater) && column(jx, jz) != null
                ? TerminalApproach.shortestWeighted(window, sx, sz, (x, z) -> x == jx && z == jz, this::resistance, approachControl)
                : null;
            String mode = "fixed";
            if (path == null) {
                mode = "downstream";
                var targets = contacts(window);
                path = TerminalApproach.shortestWeighted(window, sx, sz,
                    (x, z) -> targets.containsKey(BlockWindow.key(x, z)), this::resistance, approachControl);
                if (path == null) return null;
                int end = path.length();
                Contact contact = targets.get(BlockWindow.key(path.x()[end], path.z()[end]));
                int join = pinContact(trunk, contact);
                tributary.joinStation = join;
                tributary.joinWater = trunk.water[join];
                path = path.extend(contact.pixels);
            }
            double maxCut = 0;
            for (int i = 0; i <= path.length(); i++) {
                Column c = column(path.x()[i], path.z()[i]);
                if (c != null) maxCut = Math.max(maxCut, c.excess);
            }
            double[][] result = detour(line, arc(line), start, path);
            if (moveStart) {
                result[0][start] = sx;
                result[1][start] = sz;
                if (start > 0) tributary.terminalRepairStart = line[6][start - 1];
            }
            int end = result[0].length - 1;
            result[0][end] = trunk.x[tributary.joinStation];
            result[1][end] = trunk.z[tributary.joinStation];
            TerminalApproach.gradeContact(result, start, tributary.joinWater);
            repaired(mode, maxCut, path.length());
            return result;
        }

        // On a level reach a wider downstream river can isolate the pin and every
        // downstream target. Try the preceding two D8 stations, nearest first, without
        // crossing a junction or borrowing a third river's existing contact at the old pin.
        private double[][] levelContact() {
            int pin = tributary.joinStation;
            if (!Double.isFinite(tributary.joinWater) || line[2][last] != tributary.joinWater) return null;
            for (int q = pin - 1; q >= 0 && trunk.param[q] >= trunk.param[pin] - 2; q--) {
                if (trunk.water[q] != tributary.joinWater || trunk.param[q] < 0) break;
                int node = (int) trunk.param[q];
                if (trunk.param[q] != node) continue;
                if (trunk.junctions.get(node)) break;
                int x = (int) Math.round(trunk.x[q]), z = (int) Math.round(trunk.z[q]);
                Projection p = project(line, start, x, z);
                if (p.distance > searchReach || approachBands.reservedByOther(stream, tributary.receivingStream, x, z)) continue;
                // Preserve the fixed prefix and grade the remaining interval directly to
                // the existing receiver vertex. Recheck the entire tail against this pin.
                int end = p.segment + 1;
                if (line[0][end - 1] == trunk.x[q] && line[1][end - 1] == trunk.z[q]) continue;
                double[][] candidate = new double[line.length][];
                for (int i = 0; i < line.length; i++) {
                    candidate[i] = Arrays.copyOf(line[i], end + 1);
                    candidate[i][end] = line[i][last];
                }
                candidate[0][end] = trunk.x[q];
                candidate[1][end] = trunk.z[q];
                double radius = Math.max(1.0, 0.5 * trunk.width[q]);
                var trial = new Approach(stream, owners, fromLake, radius, candidate, start);
                tributary.joinStation = q;
                if (!trial.direct()) {
                    tributary.joinStation = pin;
                    continue;
                }
                repaired("level", 0, end - start);
                return candidate;
            }
            return null;
        }

        private boolean fixedStart() {
            double at = line[6][start];
            if (at == 0 && fromLake >= 0) return true;
            if (at >= 0 && at == (int) at && at < tributary.nodes.length) {
                int index = (int) at;
                if (tributary.junctions.get(index) || (state.flags[tributary.nodes[index]] & NodeFlags.LAKE_OUTLET) != 0) return true;
            }
            for (PhaseLink link : tributary.phaseLinks) {
                if (at == link.start() || at == link.end()) return true;
            }
            return false;
        }

        private int nearestAnchor(BlockWindow window, int x, int z) {
            // The new connector starts one station upstream. Test it against the
            // original corridor, including both choices of bridge for each diagonal.
            Approach incoming = start == 0 ? null : new Approach(stream, owners, fromLake, reach, line, start - 1);
            double best = Double.POSITIVE_INFINITY;
            int at = -1;
            for (int i = 0; i < window.size(); i++) {
                int u = window.x(i), v = window.z(i);
                double d = Math.hypot(u - x, v - z);
                if (d < best && d <= searchReach && column(u, v) != null) {
                    if (incoming != null) {
                        double[][] link = {{line[0][start - 1], u}, {line[1][start - 1], v}};
                        if (!legalExistingApproach(link, 0, (fx, fz, tx, tz) -> incoming.column(tx, tz) != null, true)) continue;
                    }
                    best = d;
                    at = i;
                }
            }
            return at;
        }

        private Map<Long, Contact> contacts(BlockWindow window) {
            var candidates = new HashMap<Long, Contact>();
            double remaining = Math.min(2 * state.lattice.spacing, searchReach);
            for (int q = tributary.joinStation; q + 1 < trunk.x.length && remaining >= 0; q++) {
                double ax = trunk.x[q], az = trunk.z[q], dx = trunk.x[q + 1] - ax, dz = trunk.z[q + 1] - az;
                double len = Math.hypot(dx, dz);
                if (len == 0) continue;
                double limit = Math.min(remaining / len, 1);
                double radius = Math.max(trunk.width[q], trunk.width[q + 1]) * 0.5;
                int left = (int) Math.floor(Math.min(ax, ax + limit * dx) - radius);
                int right = (int) Math.ceil(Math.max(ax, ax + limit * dx) + radius);
                int top = (int) Math.floor(Math.min(az, az + limit * dz) - radius);
                int bottom = (int) Math.ceil(Math.max(az, az + limit * dz) + radius);
                for (int z = top; z <= bottom; z++) for (int x = left; x <= right; x++) {
                    if (window.at(x, z) < 0) continue;
                    double t = Math.clamp(((x - ax) * dx + (z - az) * dz) / (dx * dx + dz * dz), 0, limit);
                    double px = ax + t * dx, pz = az + t * dz;
                    double width = EpochPlanformCorridor.lerp(trunk.width[q], trunk.width[q + 1], t);
                    double water = EpochPlanformCorridor.lerp(trunk.water[q], trunk.water[q + 1], t);
                    if (Math.hypot(x - px, z - pz) >= 0.5 * width || !Double.isFinite(water) || water > line[2][start]) continue;
                    int node = nearestNode(x, z);
                    if (node < 0 || !state.sameEpochBasin(node, tributary.endNode)) continue;
                    double[][] link = {{x, px}, {z, pz}};
                    var pixels = new ArrayList<Long>();
                    if (!walkApproach(link, 0, (fx, fz, tx, tz) -> column(tx, tz) != null, true,
                            (tx, tz) -> pixels.add(BlockWindow.key(tx, tz)))) continue;
                    candidates.putIfAbsent(BlockWindow.key(x, z), new Contact(q, t, pixels));
                }
                remaining -= len;
            }
            return candidates;
        }

        /** Keep only the continuous hard-legal prefix. No chord may skip a failed
         * pixel, and the clipped mouth must not advertise the old receiver. */
        private void stopAtLastLegalPixel() {
            if (!Double.isFinite(tributary.joinWater)) {
                throw uncertifiedTerminal(stream, tributary, "no descending receiver contact");
            }
            int first = start;
            if (column((int) Math.round(line[0][start]), (int) Math.round(line[1][start])) == null) {
                if (fixedStart() || start == 0) throw uncertifiedTerminal(stream, tributary, "unavailable approach anchor");
                first--;
            }
            Approach prefix = first == start ? this : new Approach(stream, owners, fromLake, reach, line, first);
            var pixels = new ArrayList<Long>();
            walkApproach(line, first, (fx, fz, x, z) -> prefix.column(x, z) != null, true,
                (x, z) -> pixels.add(BlockWindow.key(x, z)));
            if (pixels.isEmpty() || first + pixels.size() < 2) {
                throw uncertifiedTerminal(stream, tributary, "no continuous wet interval before the obstruction");
            }
            double[][] clipped = new double[line.length][first + pixels.size()];
            for (int r = 0; r < line.length; r++) System.arraycopy(line[r], 0, clipped[r], 0, first + 1);
            for (int i = 1; i < pixels.size(); i++) {
                int x = BlockWindow.x(pixels.get(i)), z = BlockWindow.z(pixels.get(i));
                Projection p = project(line, first, x, z);
                int q = first + i;
                clipped[0][q] = x;
                clipped[1][q] = z;
                for (int r = 2; r < line.length; r++) clipped[r][q] = p.at(line[r]);
            }
            if (state.q4Placement != null && !ensureQuantizedWaterOverlap(clipped, first,
                    state.q4Placement.gate().quantizer(), WidthLaw.MAX_DEPTH_BLOCKS, state.epochRead, outletLevel(fromLake))) {
                throw uncertifiedTerminal(stream, tributary, "no continuous wet layer on the clipped approach");
            }
            int end = clipped[0].length - 1;
            setProfile(tributary, clipped);
            tributary.terminalRepairStart = line[6][first];
            tributary.mouthVertex = end;
            tributary.length = arc(clipped)[end];
            tributary.approachRefused = true;
            tributary.approachRepaired = false;
            tributary.receivingStream = -1;
            tributary.joinStation = -1;
            tributary.joinWater = Double.NaN;
        }
    }

    private record Contact(int segment, double fraction, List<Long> pixels) {}

    // ExactProfileAssembly matches identical vector endpoints. Insert a collinear knot
    // into the receiving chord without changing its water, bed, or upstream stations.
    private int pinContact(Stream trunk, Contact contact) {
        int q = contact.segment;
        if (contact.fraction == 0) return q;
        if (contact.fraction == 1) return q + 1;
        double[][] rows = profile(trunk);
        for (int i = 0; i < rows.length; i++) {
            double[] row = rows[i];
            double[] split = Arrays.copyOf(row, row.length + 1);
            System.arraycopy(row, q + 1, split, q + 2, row.length - q - 1);
            split[q + 1] = EpochPlanformCorridor.lerp(row[q], row[q + 1], contact.fraction);
            rows[i] = split;
        }
        setProfile(trunk, rows);
        if (trunk.mouthVertex > q) trunk.mouthVertex++;
        for (Stream s : streams) {
            if (s.receivingStream >= 0 && streams.get(s.receivingStream) == trunk && s.joinStation > q) s.joinStation++;
        }
        return q + 1;
    }

    private static boolean outsideWetBand(Stream sibling, int x, int z) {
        for (int i = 1; i < sibling.x.length; i++) {
            double ax = (float) sibling.x[i - 1], az = (float) sibling.z[i - 1];
            double dx = (float) sibling.x[i] - ax, dz = (float) sibling.z[i] - az;
            double squared = dx * dx + dz * dz;
            double t = squared == 0 ? 0 : clamp01(((x - ax) * dx + (z - az) * dz) / squared);
            // Stored chords may move the centre and change the width within these codec tolerances.
            double width = Math.max((float) sibling.width[i - 1], (float) sibling.width[i]) + ChannelVectors.THIN_WIDTH;
            if (!(Math.hypot(x - ax - t * dx, z - az - t * dz) > width * 0.5 + ChannelVectors.THIN_POSITION)) return false;
        }
        return true;
    }

    // A column outside the join disk may already carry both wetted sections on the
    // receiver link that actually ends at the pin. The trunk and its pin stay in place.
    private boolean overlapsPinnedLink(Stream tributary, int node, int x, int z,
                                       double distance, double width, double water, double bed) {
        Stream trunk = streams.get(tributary.receivingStream);
        int join = tributary.joinStation;
        int at = (int) trunk.param[join];
        if (at <= 0 || at >= trunk.nodes.length || trunk.param[join] != at || trunk.nodes[at] != tributary.endNode
                || node != trunk.nodes[at] && node != trunk.nodes[at - 1]) return false;
        if (distance >= 0.5 * Math.min(width, trunk.width[join]) || state.q4Placement == null) return false;
        var quantizer = state.q4Placement.gate().quantizer();
        int layer = quantizer.waterTopY(water);
        if (!carriesLayer(quantizer, layer, water, bed)) return false;

        for (int q = join - 1; q >= 0 && trunk.param[q + 1] > at - 1; q--) {
            double span = trunk.param[q + 1] - trunk.param[q];
            double dx = trunk.x[q + 1] - trunk.x[q], dz = trunk.z[q + 1] - trunk.z[q];
            double squared = dx * dx + dz * dz;
            if (span <= 0 || squared == 0) continue;
            double t = clamp01(((x - trunk.x[q]) * dx + (z - trunk.z[q]) * dz) / squared);
            t = Math.max(t, (at - 1 - trunk.param[q]) / span);
            double fullWidth = EpochPlanformCorridor.lerp(trunk.width[q], trunk.width[q + 1], t);
            if (Math.hypot(x - trunk.x[q] - t * dx, z - trunk.z[q] - t * dz) >= 0.5 * fullWidth) continue;
            double level = EpochPlanformCorridor.lerp(trunk.water[q], trunk.water[q + 1], t);
            double floor = EpochPlanformCorridor.lerp(trunk.bed[q], trunk.bed[q + 1], t);
            if (level <= water && carriesLayer(quantizer, layer, level, floor)) return true;
        }
        return false;
    }

    private boolean carriesLayer(Round6Contracts.Quantizer quantizer, int layer, double water, double bed) {
        // Even at the wetted edge the section is at least min(edgeDepth, centre depth) deep.
        double highestBed = Math.max(bed, water - state.epochRead.edgeDepth);
        return quantizer.waterTopY(water) == layer && quantizer.solidTopY(highestBed) < layer;
    }

    /** Enforce water depth on the quantized four-connected spine, including the
     * intervening pixel of a diagonal step. Drops of two or more are waterfalls. */
    static boolean ensureQuantizedWaterOverlap(double[][] rows, int start, Round6Contracts.Quantizer quantizer,
                                               double maxDepth, ReadParameters read) {
        return ensureQuantizedWaterOverlap(rows, start, quantizer, maxDepth, read, Float.NaN);
    }

    static boolean ensureQuantizedWaterOverlap(double[][] rows, int start, Round6Contracts.Quantizer quantizer,
                                               double maxDepth, ReadParameters read, float outletLevel) {
        return ensureQuantizedWaterOverlap(rows, start, quantizer, maxDepth, read, outletLevel, (fx, fz, x, z) -> true);
    }

    // The source reach knows the lake even when another lake has exactly the same level.
    private float outletLevel(int fromLake) {
        return fromLake < 0 ? Float.NaN : state.lakeLevel[fromLake];
    }

    private static boolean ensureQuantizedWaterOverlap(double[][] rows, int start, Round6Contracts.Quantizer quantizer,
                                                      double maxDepth, ReadParameters read, float outletLevel,
                                                      TerminalApproach.LegalStep legal) {
        int n = rows[0].length;
        if (start + 1 >= n) return true;
        // An incoming bend can merge into a run on the pinned terminal interval. Build the reader's
        // bounds once over the whole stream, with its lake outlet lip. Bed cuts change only depth,
        // never the runs or their levels.
        float[] sx = new float[n], sz = new float[n], water = new float[n], width = new float[n];
        ChannelVectors.storeActive(rows, 0, sx, sz, water, null, width);
        var runs = FluvialReader.bendRuns(read, new int[] {0, n}, sx, sz, water, width,
            FluvialReader.lip(read, water[0], outletLevel) ? new boolean[]{true} : null);
        record Section(int segment, double t, double water, double centreWeight) {}
        class Spine {
            int x, z, top;
            Section previous;
            boolean connected = true;

            void visit(int u, int v) {
                if (!connected || previous != null && u == x && v == z) return;
                Section p = section(u, v);
                if (p == null) {
                    connected = false;
                    return;
                }
                int level = quantizer.waterTopY(p.water);
                boolean shared = previous != null && Math.abs(level - top) <= 1;
                if (shared && level < top) lower(previous, level);
                lower(p, shared ? Math.min(level, top) : level);
                previous = p;
                top = level;
                x = u;
                z = v;
            }

            // Match the reader's normalized distance and the float vertices pinned by ChannelVectors.
            Section section(int u, int v) {
                double best = 1.0, fraction = 0;
                int segment = -1;
                for (int q = start; q + 1 < n; q++) {
                    double x0 = sx[q], z0 = sz[q];
                    double dx = sx[q + 1] - x0, dz = sz[q + 1] - z0;
                    double length = dx * dx + dz * dz;
                    double t = length == 0 ? 0 : clamp01(((u - x0) * dx + (v - z0) * dz) / length);
                    double px = x0 + t * dx - u, pz = z0 + t * dz - v;
                    double w = width[q] + t * (width[q + 1] - width[q]);
                    double half = Math.max(0.5 * w, read.minHalfWidth);
                    double distance = Math.sqrt(px * px + pz * pz) / half;
                    if (distance >= best) continue;
                    best = distance;
                    segment = q;
                    fraction = t;
                }
                if (segment < 0) return null;
                double r2 = best * best;
                return new Section(segment, fraction, runs.effectiveLevel(0, segment, fraction), 1.0 - r2 * r2);
            }

            double bed(int q, double correction) {
                return Math.min(rows[3][q], Math.max(rows[2][q] - maxDepth, rows[3][q] - correction));
            }

            boolean carries(Section p, int level, double correction) {
                int q = p.segment;
                float a = (float) (rows[2][q] - bed(q, p.t == 1 ? 0 : correction));
                float b = (float) (rows[2][q + 1] - bed(q + 1, p.t == 0 ? 0 : correction));
                double depth = a + p.t * (b - a);
                double edge = Math.min(read.edgeDepth, depth);
                double floor = p.water - (edge + (depth - edge) * p.centreWeight);
                return quantizer.solidTopY(floor) < level;
            }

            void lower(Section p, int level) {
                if (carries(p, level, 0)) return;
                // Find the least cut after float rounding, even if only one endpoint has depth left.
                double lo = 0, hi = maxDepth;
                if (!carries(p, level, hi)) {
                    connected = false;
                    return;
                }
                for (int i = 0; i < 32; i++) {
                    double mid = (lo + hi) * 0.5;
                    if (carries(p, level, mid)) hi = mid;
                    else lo = mid;
                }
                int q = p.segment;
                if (p.t < 1) rows[3][q] = bed(q, hi);
                if (p.t > 0) rows[3][q + 1] = bed(q + 1, hi);
            }
        }
        Spine spine = new Spine();
        return walkApproach(rows, start, legal, true, spine::visit) && spine.connected;
    }

    private double workingGround(double x, double z, double raw) {
        Lattice lat = state.lattice;
        double u = (x - gridX) / lat.spacing, v = (z - gridZ) / lat.spacing;
        int left = (int) Math.floor(u), top = (int) Math.floor(v);
        int a = top * lat.width + left, b = a + 1, c = a + lat.width, d = c + 1;
        double topDelta = EpochPlanformCorridor.lerp(terrain[a] - state.z0[a], terrain[b] - state.z0[b], u - left);
        double bottomDelta = EpochPlanformCorridor.lerp(terrain[c] - state.z0[c], terrain[d] - state.z0[d], u - left);
        return ErosionSolver.baseAt((float) raw, state.seaLevel, state.adaptiveDatumScale)
            + EpochPlanformCorridor.lerp(topDelta, bottomDelta, v - top);
    }

    @FunctionalInterface
    private interface Pixel {
        void visit(int x, int z);
    }

    static boolean legalExistingApproach(double[][] line, int start, TerminalApproach.LegalStep legal, boolean cardinal) {
        return walkApproach(line, start, legal, cardinal, (x, z) -> {});
    }

    private static boolean walkApproach(double[][] line, int start, TerminalApproach.LegalStep legal, boolean cardinal, Pixel pixel) {
        int lastX = (int) Math.round(line[0][start]), lastZ = (int) Math.round(line[1][start]);
        if (!legal.permits(lastX, lastZ, lastX, lastZ)) return false;
        pixel.visit(lastX, lastZ);
        for (int i = start; i + 1 < line[0].length; i++) {
            double x = line[0][i], z = line[1][i], dx = line[0][i + 1] - x, dz = line[1][i + 1] - z;
            int count = Math.max(1, (int) Math.ceil(2.0 * Math.hypot(dx, dz)));
            for (int q = 1; q <= count; q++) {
                int ix = (int) Math.round(x + q * dx / count), iz = (int) Math.round(z + q * dz / count);
                if (ix == lastX && iz == lastZ) continue;
                if (!legal.permits(lastX, lastZ, ix, iz)) return false;
                if (cardinal && ix != lastX && iz != lastZ) {
                    if (legal.permits(lastX, lastZ, ix, lastZ)) pixel.visit(ix, lastZ);
                    else if (legal.permits(lastX, lastZ, lastX, iz)) pixel.visit(lastX, iz);
                    else return false;
                }
                pixel.visit(ix, iz);
                lastX = ix;
                lastZ = iz;
            }
        }
        return true;
    }

    private TerminalApproach.Path repairApproach(double[][] line, int start, int jx, int jz, double radius,
                                                 TerminalApproach.LegalStep legal) {
        int sx = (int) Math.round(line[0][start]), sz = (int) Math.round(line[1][start]);
        if (sx == jx && sz == jz || !legal.permits(sx, sz, sx, sz) || !legal.permits(jx, jz, jx, jz)) return null;
        int x0 = Math.min(sx, jx), x1 = Math.max(sx, jx), z0 = Math.min(sz, jz), z1 = Math.max(sz, jz);
        for (int q = start + 1; q < line[0].length; q++) {
            x0 = Math.min(x0, (int) Math.floor(line[0][q]));
            x1 = Math.max(x1, (int) Math.ceil(line[0][q]));
            z0 = Math.min(z0, (int) Math.floor(line[1][q]));
            z1 = Math.max(z1, (int) Math.ceil(line[1][q]));
        }
        int margin = (int) Math.ceil(epochAxes ? radius + 1 : Math.hypot((double) x1 - x0, (double) z1 - z0) * 0.25 + 1);
        long width = (long) x1 - x0 + 2L * margin + 1, height = (long) z1 - z0 + 2L * margin + 1;
        if (width * height > 131_072 || (long) x0 - margin < Integer.MIN_VALUE || (long) x1 + margin > Integer.MAX_VALUE
                || (long) z0 - margin < Integer.MIN_VALUE || (long) z1 + margin > Integer.MAX_VALUE) return null;
        return TerminalApproach.shortest(x0 - margin, z0 - margin, (int) width, (int) height, 131_072,
            sx, sz, jx, jz, legal, approachControl);
    }

    private static double[][] detour(double[][] source, double[] distance, int start, TerminalApproach.Path path) {
        // Two different anchors can round to the same pixel. Never overwrite the first with the contact.
        int last = distance.length - 1, count = start + 1 + Math.max(1, path.length());
        double[][] out = new double[source.length][count];
        for (int row = 0; row < out.length; row++) {
            System.arraycopy(source[row], 0, out[row], 0, start + 1);
            for (int i = 1; i <= path.length(); i++) {
                double at = distance[start] + (distance[last] - distance[start]) * i / path.length();
                out[row][start + i] = valueAt(source[row], distance, at);
            }
        }
        for (int i = 1; i < path.length(); i++) {
            out[0][start + i] = path.x()[i];
            out[1][start + i] = path.z()[i];
        }
        for (int row = 0; row < out.length; row++) out[row][out[row].length - 1] = source[row][last];
        return out;
    }

    private static double[][] distinctApproachStations(double[][] source, double[] distance) {
        int count = 0;
        for (int i = 0; i < distance.length; i++) if (i + 1 == distance.length || distance[i] != distance[i + 1]) count++;
        if (count == distance.length) return source;
        double[][] out = new double[source.length][count];
        for (int i = 0, at = 0; i < distance.length; i++) {
            if (i + 1 < distance.length && distance[i] == distance[i + 1]) continue;
            for (int row = 0; row < out.length; row++) out[row][at] = source[row][i];
            at++;
        }
        return out;
    }

    private static int receiverStation(Stream recv, double from, double x, double z, double terminal,
                                       boolean sameStoredPlane) {
        int best = -1;
        double bestD = Double.POSITIVE_INFINITY;
        for (int t = 0; t < recv.x.length; t++) {
            if (recv.param[t] < from || recv.param[t] > from + 2.0) continue;
            if (sameStoredPlane && t >= recv.mouthVertex) break;
            double level = recv.water[t];
            if (sameStoredPlane ? (float) level != (float) terminal : level > terminal) continue;
            double dx = recv.x[t] - x;
            double dz = recv.z[t] - z;
            double d = dx * dx + dz * dz;
            if (d < bestD) {
                bestD = d;
                best = t;
            }
        }
        return best;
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
        int noiseSeed = noiseSeed(p, sm);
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
        double wEnd = p.baseWidth(v[3][m - 1]);
        int back = atOrBefore(arc, arc[m - 1] - Math.min(wEnd, 0.5 * arc[m - 1]));
        double dx = v[0][m - 1] - v[0][back];
        double dz = v[1][m - 1] - v[1][back];
        double dl = Math.sqrt(dx * dx + dz * dz);
        boolean exactLake = p.c4Hydraulics && lake >= 0 && exactApproachBase != null;
        double length = exactLake ? Math.min(48.0, 3.0 * wEnd) : p.mouthExtensionWidths * wEnd;
        if (!(dl > 0.0) || !(length > 0.0)) return v;
        // The widest the band can be on the extension (width variation and flare): the whole band must lie over the water.
        double hw = 0.5 * Math.min(p.mouthFlare * p.baseWidthLimit(), wEnd * (1.0 + p.widthVariation) * p.mouthFlare);
        if (exactLake) {
            double bed = state.lakeLevel[lake] - p.baseDepth(v[3][m - 1], wEnd);
            length = exactLakeExtension(v[0][m - 1], v[1][m - 1], dx / dl, dz / dl, length, hw, lake, bed);
        }
        if (length < 1.0 && exactLake) return v;
        int steps = Math.max(1, (int) Math.ceil(length / 3.0));
        int accepted = 0;
        for (int i = 1; i <= steps; i++) {
            double t = length * i / steps;
            if (!exactLake) {
                if (!receivingWater(v[0][m - 1] + dx / dl * t, v[1][m - 1] + dz / dl * t, lake)) break;
                if (!bandOverWater(v[0][m - 1], v[1][m - 1], dx / dl, dz / dl, length * (i - 1) / steps, t, hw, lake)) break;
            }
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

    private double exactLakeExtension(double x, double z, double ux, double uz, double length, double halfWidth, int lake,
                                       double bed) {
        double radius = halfWidth + Math.sqrt(0.5), radius2 = radius * radius;
        double bx = x + ux * length, bz = z + uz * length;
        double cap = length;
        int fromZ = (int) Math.ceil(Math.min(z, bz) - radius), toZ = (int) Math.floor(Math.max(z, bz) + radius);
        int fromX = (int) Math.ceil(Math.min(x, bx) - radius), toX = (int) Math.floor(Math.max(x, bx) + radius);
        for (int pz = fromZ; pz <= toZ; pz++) {
            approachControl.check();
            for (int px = fromX; px <= toX; px++) {
                double dx = px - x, dz = pz - z;
                if (dx * dx + dz * dz <= radius2) continue;
                double along = dx * ux + dz * uz, across = dx * uz - dz * ux;
                if (along <= 0 || across * across > radius2) continue;
                double contact = along - Math.sqrt(radius2 - across * across);
                if (contact > cap || exactLakeColumn(px, pz, lake, bed)) continue;
                cap = Math.max(0.0, Math.nextDown(contact));
            }
        }
        return cap;
    }

    private boolean exactLakeColumn(int x, int z, int lake, double bed) {
        Lattice lat = state.lattice;
        double u = (x - gridX) / lat.spacing, v = (z - gridZ) / lat.spacing;
        int col = (int) Math.floor(u), row = (int) Math.floor(v);
        if (col < 1 || col + 1 >= lat.width - 1 || row < 1 || row + 1 >= lat.height - 1) return false;
        int nearest = nearestNode(x, z);
        if (state.lakeId.get(nearest) != lake) return false;
        double plane = state.lakeLevel[lake];
        double sign = 0;
        for (int dz = 0; dz <= 1; dz++) {
            double wz = dz == 0 ? 1 - (v - row) : v - row;
            for (int dx = 0; dx <= 1; dx++) {
                double weight = wz * (dx == 0 ? 1 - (u - col) : u - col);
                if (weight == 0) continue;
                int node = (row + dz) * lat.width + col + dx;
                int id = state.lakeId.get(node);
                if (id != lake && (id >= 0 || heldDry(node))) return false;
                double h = terrain[node] - plane;
                sign += weight * (id == lake ? h : Math.max(0.0, h));
            }
        }
        if (sign > bed - plane) return false;
        double raw = exactApproachBase.height(x, z);
        return Double.isFinite(raw) && workingGround(x, z, raw) <= bed;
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
            boolean water = lake >= 0 ? (f & NodeFlags.LAKE) != 0 && state.lakeId.get(node) == lake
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
            if (!p.hydraulicLaw() && !(widest[q] > w0[q])) {
                cap[q] = w0[q];
                continue;
            }
            boolean atTerminal = mouth && v[2][q] <= terminal;
            int allowLake = atTerminal ? lake : -1;
            boolean allowSea = atTerminal && ocean;
            double probe = 0.5 * widest[q] + ROOM_STEP;
            double left = room(v[0][q], v[1][q], nrm[0][q], nrm[1][q], v[2][q], probe, allowLake, allowSea);
            double right = room(v[0][q], v[1][q], -nrm[0][q], -nrm[1][q], v[2][q], probe, allowLake, allowSea);
            double inherited = p.hydraulicLaw() ? WidthLaw.coefficientWidth(p, v[3][q]) : w0[q];
            cap[q] = Math.max(inherited, 2.0 * Math.min(left, right));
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
        if (p.hydraulicLaw()) taperWidthVariationAtJunctions(v, sm, arc, w0, f);
        double[] w = new double[m];
        for (int q = 0; q < m; q++) {
            double want = w0[q] * f[q] * flare[q];
            if (p.hydraulicLaw()) want = Math.min(want, cap[q]);
            else if (want > w0[q]) want = Math.max(w0[q], Math.min(want, cap[q]));
            w[q] = Math.max(p.minWidth, want);
        }
        if (state.gorges != null) state.gorges.finish(sm, w, arc, state, gridX, gridZ);
        return w;
    }

    private static void taperWidthVariationAtJunctions(double[][] rows, Stream stream, double[] arc, double[] width,
                                                       double[] variation) {
        for (int node = stream.junctions.nextSetBit(0); node >= 0; node = stream.junctions.nextSetBit(node + 1)) {
            int pin = Arrays.binarySearch(rows[5], node);
            if (pin < 0) continue;
            double length = Math.clamp(2.0 * width[pin], 12.0, 64.0);
            int start = atOrAfter(arc, arc[pin] - length);
            int end = atOrBefore(arc, arc[pin] + length);
            for (int q = start; q <= end; q++) {
                double t = Math.abs(arc[q] - arc[pin]) / length;
                variation[q] = 1 + (variation[q] - 1) * Planform.smooth(t);
            }
        }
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
        if ((f & NodeFlags.LAKE) != 0) return lake >= 0 && state.lakeId.get(node) == lake;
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
        int c0 = Math.max(0, Math.min(lat.width - 1, iu - 1));
        int c1 = Math.max(0, Math.min(lat.width - 1, iu));
        int c2 = Math.max(0, Math.min(lat.width - 1, iu + 1));
        int c3 = Math.max(0, Math.min(lat.width - 1, iu + 2));
        double sum = 0.0;
        for (int k = 0; k < 4; k++) {
            double wk = k == 0 ? rb * rb * rb / 6.0 : k == 1 ? (3.0 * b2 * b - 6.0 * b2 + 4.0) / 6.0
                : k == 2 ? (-3.0 * b2 * b + 3.0 * b2 + 3.0 * b + 1.0) / 6.0 : b2 * b / 6.0;
            int row = Math.max(0, Math.min(lat.height - 1, iv - 1 + k)) * lat.width;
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
