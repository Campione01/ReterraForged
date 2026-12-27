package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.ArrayList;
import java.util.List;

/**
 * Increment 5c: planform evolution of the drawn channel lines. A vector stage inside stage 6, after revision 4's meander
 * drawing of a stream and before its mouth, width and depth rules. Where a reach is gentle, wide enough, alluvial, in
 * erodible rock and has room, its line migrates for a fixed number of iterations by the linear bend model (Ikeda, Parker
 * and Sawai 1981 as discretised by Howard and Knutson 1984): the rate at a point is a negative share of the local
 * curvature plus a larger share of the curvature upstream weighted with a decaying memory, so bends grow, lean and travel
 * downstream and differ from each other; loops end by neck cutoff, and the bypassed loop is kept as a relict.
 * Arithmetic: + - * / and Math.sqrt only. Every stream is evolved on its own from static inputs, so the order of streams
 * and the number of threads cannot change a result.
 */
public final class Planform {
    private Planform() {
    }

    public static final byte ACTIVE = 0;
    public static final byte OPEN_BRANCH = 1;
    public static final byte OXBOW = 2;
    public static final byte WETLAND = 3;
    public static final byte PALEOCHANNEL = 4;
    public static final String[] KIND_NAMES = { "active", "open branch", "oxbow", "wetland", "paleochannel" };

    public static final class Parameters {
        /** Landscape age of the planform: 0 = revision 4 drawing (the off value), 1 = {@link #iterations} iterations. */
        public double migration = 0.0;
        public int iterations = 480;
        /** Migration per iteration, in widths, per unit of dimensionless excess. */
        public double rate = 0.1;
        /** Shares of the local curvature and of the upstream-weighted curvature in the rate (Howard and Knutson: -1, 2.5). */
        public double local = -1.0;
        public double lagged = 2.5;
        /** Decay length of the upstream memory, widths. */
        public double lagWidths = 2.0;
        /** Curvature x width above which the driving term falls again (bends tighter than 1 / this widths stop growing). */
        public double sharpBend = 100.0;
        /** Bends tighter than this (curvature x width) are opened: tightPenalty times the excess, as a straightening move. */
        public double tightBend = 0.34;
        public double tightPenalty = 12.0;
        /** Share of a vertex own curvature beyond that of its neighbours that is straightened per unit of rate. */
        public double zigzag = 1.0;
        /** Vertex spacing of the evolving line, widths, and its floor in blocks. */
        public double meshWidths = 0.8;
        public double minMesh = 2.0;
        /** Largest move of a vertex per iteration, widths. */
        public double maxStepWidths = 0.08;
        /** Neck search and re-mesh every this many iterations. */
        public int searchEvery = 4;
        /** A neck cuts when two points of one line come closer than max(neckWidths x width, width + neckGap). */
        public double neckWidths = 1.2;
        public double neckGap = 2.5;
        /** ... with at least this many times their distance, and this many widths, of line between them. */
        public double neckArcRatio = 1.5;
        public double neckArcWidths = 2.5;
        /** A cutoff may not gather more fall than this into the shortcut, blocks. */
        public double cutoffMaxDrop = 1.5;
        /** Points are held (not moved) while closer than the neck distance + this many widths to a part they cannot cut to. */
        public double holdWidths = 0.8;
        /** Activity fades in from 0.75 to 1.25 times this base width. */
        public double minWidth = 5.0;
        /** Share of FLOODPLAIN nodes around a vertex from which the reach counts as alluvial (none at half of it). */
        public double alluvialShare = 0.6;
        /** Bank erodibility by rock: none at rockHard, full from rockSoft (the erodibility driver). */
        public double rockHard = 0.25;
        public double rockSoft = 1.0;
        /** Floor of a stream: ground at most this far above level + freeboard (the height of bank a river cuts) ... */
        public double roomSoft = 3.0;
        /** ... and at most this far below it (no channel perched above its floor). */
        public double roomLow = 0.75;
        /** The rate falls smoothly to zero over this many widths of clear floor beyond the bank zone of the moving bank. */
        public double roomRampWidths = 4.0;
        /** A stream stays within this many widths of its own lattice path and inside the cell of nodes nearest to it. */
        public double corridorWidths = 16.0;
        public double corridorMinBlocks = 80.0;
        public double corridorMaxNodes = 32.0;
        /** Open floor across the valley, in widths, below which a reach stays as drawn and from which it is fully active. */
        public double beltMinWidths = 4.0;
        public double beltFullWidths = 7.0;
        /** Activity tapers to zero over this many widths at stream ends and beside tributary junctions. */
        public double taperWidths = 8.0;
        /** The activity is a smooth lower envelope of its gates over this many meander wavelengths either way. */
        public double gateSmoothWavelengths = 0.5;
        /** Beside an anchor (a stream end, a tributary junction, the end of an active stretch) the line stays within half
         * a width + this times the distance from the anchor along the valley of the unmeandered line. */
        public double funnelSlope = 0.5;
        /** Shortest active stretch, in meander wavelengths. */
        public double minWindowWavelengths = 1.5;
        /** Bank erodibility varies by this share either way, as value noise over heteroWidths widths (fixed in the ground). */
        public double heterogeneity = 0.5;
        public double heteroWidths = 8.0;
        /** Vertex spacing of the evolved line as it is handed on, blocks. */
        public double outSpacing = 2.5;
        /** Relict pieces shorter than this many widths are dropped. */
        public double relictMinWidths = 10.0;
        /** Within this many widths of line from an anchor a window is blended into the drawn line; 0: not. */
        public double joinWidths = 4.0;
        /** A wetland keeps its block of water only when the ground holds it within this of the neck level it was cut at
         * (a closed hollow, Q9); lowered further it is dry ground with a wetland surface. */
        public double wetlandMaxLower = 1.0;
        /** Relict classes. A cut younger than openAge of the run and still at the band is an open branch. Fill = age
         * (share of the run) / relictLife; a relict filled to 1 has no form left and is not kept. Dryness = fill / rain;
         * below oxbowFill a lake, below wetlandFill a wetland, else a dry paleochannel. */
        public double openAge = 0.03;
        public double relictLife = 0.3;
        public double oxbowFill = 0.4;
        public double wetlandFill = 0.7;
        /** Depth of a dry paleochannel groove as a share of the channel depth, within 1 to 2 blocks. */
        public double grooveShare = 0.5;
        /** Keeps per-vertex survey arrays (lab). */
        public boolean survey = false;

        public boolean active() {
            return migration > 0.0 && iterations > 0;
        }

        public java.util.Map<String, Object> asMap() {
            java.util.Map<String, Object> m = new java.util.LinkedHashMap<>();
            m.put("migration", migration);
            m.put("iterations", (double) iterations);
            m.put("rate", rate);
            m.put("local", local);
            m.put("lagged", lagged);
            m.put("lagWidths", lagWidths);
            m.put("sharpBend", sharpBend);
            m.put("tightBend", tightBend);
            m.put("tightPenalty", tightPenalty);
            m.put("zigzag", zigzag);
            m.put("meshWidths", meshWidths);
            m.put("minMesh", minMesh);
            m.put("maxStepWidths", maxStepWidths);
            m.put("searchEvery", (double) searchEvery);
            m.put("neckWidths", neckWidths);
            m.put("neckGap", neckGap);
            m.put("neckArcRatio", neckArcRatio);
            m.put("neckArcWidths", neckArcWidths);
            m.put("cutoffMaxDrop", cutoffMaxDrop);
            m.put("holdWidths", holdWidths);
            m.put("minWidth", minWidth);
            m.put("alluvialShare", alluvialShare);
            m.put("rockHard", rockHard);
            m.put("rockSoft", rockSoft);
            m.put("roomSoft", roomSoft);
            m.put("roomLow", roomLow);
            m.put("roomRampWidths", roomRampWidths);
            m.put("corridorWidths", corridorWidths);
            m.put("corridorMinBlocks", corridorMinBlocks);
            m.put("corridorMaxNodes", corridorMaxNodes);
            m.put("beltMinWidths", beltMinWidths);
            m.put("beltFullWidths", beltFullWidths);
            m.put("taperWidths", taperWidths);
            m.put("gateSmoothWavelengths", gateSmoothWavelengths);
            m.put("funnelSlope", funnelSlope);
            m.put("minWindowWavelengths", minWindowWavelengths);
            m.put("heterogeneity", heterogeneity);
            m.put("heteroWidths", heteroWidths);
            m.put("outSpacing", outSpacing);
            m.put("relictMinWidths", relictMinWidths);
            m.put("joinWidths", joinWidths);
            m.put("wetlandMaxLower", wetlandMaxLower);
            m.put("openAge", openAge);
            m.put("relictLife", relictLife);
            m.put("oxbowFill", oxbowFill);
            m.put("wetlandFill", wetlandFill);
            m.put("grooveShare", grooveShare);
            m.put("survey", survey ? 1.0 : 0.0);
            return m;
        }

        public Parameters set(String name, String value) {
            double v = Double.parseDouble(value);
            switch (name) {
                case "migration" -> migration = v;
                case "iterations" -> iterations = (int) v;
                case "rate" -> rate = v;
                case "local" -> local = v;
                case "lagged" -> lagged = v;
                case "lagWidths" -> lagWidths = v;
                case "sharpBend" -> sharpBend = v;
                case "tightBend" -> tightBend = v;
                case "tightPenalty" -> tightPenalty = v;
                case "zigzag" -> zigzag = v;
                case "meshWidths" -> meshWidths = v;
                case "minMesh" -> minMesh = v;
                case "maxStepWidths" -> maxStepWidths = v;
                case "searchEvery" -> searchEvery = (int) v;
                case "neckWidths" -> neckWidths = v;
                case "neckGap" -> neckGap = v;
                case "neckArcRatio" -> neckArcRatio = v;
                case "neckArcWidths" -> neckArcWidths = v;
                case "cutoffMaxDrop" -> cutoffMaxDrop = v;
                case "holdWidths" -> holdWidths = v;
                case "minWidth" -> minWidth = v;
                case "alluvialShare" -> alluvialShare = v;
                case "rockHard" -> rockHard = v;
                case "rockSoft" -> rockSoft = v;
                case "roomSoft" -> roomSoft = v;
                case "roomLow" -> roomLow = v;
                case "roomRampWidths" -> roomRampWidths = v;
                case "corridorWidths" -> corridorWidths = v;
                case "corridorMinBlocks" -> corridorMinBlocks = v;
                case "corridorMaxNodes" -> corridorMaxNodes = v;
                case "beltMinWidths" -> beltMinWidths = v;
                case "beltFullWidths" -> beltFullWidths = v;
                case "taperWidths" -> taperWidths = v;
                case "gateSmoothWavelengths" -> gateSmoothWavelengths = v;
                case "funnelSlope" -> funnelSlope = v;
                case "minWindowWavelengths" -> minWindowWavelengths = v;
                case "heterogeneity" -> heterogeneity = v;
                case "heteroWidths" -> heteroWidths = v;
                case "outSpacing" -> outSpacing = v;
                case "relictMinWidths" -> relictMinWidths = v;
                case "joinWidths" -> joinWidths = v;
                case "wetlandMaxLower" -> wetlandMaxLower = v;
                case "openAge" -> openAge = v;
                case "relictLife" -> relictLife = v;
                case "oxbowFill" -> oxbowFill = v;
                case "wetlandFill" -> wetlandFill = v;
                case "grooveShare" -> grooveShare = v;
                case "survey" -> survey = v != 0.0;
                default -> throw new IllegalArgumentException("unknown planform parameter " + name);
            }
            return this;
        }

        public Parameters copy() {
            Parameters c = new Parameters();
            for (java.util.Map.Entry<String, Object> e : asMap().entrySet()) c.set(e.getKey(), String.valueOf(e.getValue()));
            return c;
        }
    }

    /** One neck cutoff as it happened. */
    public static final class Cutoff {
        public int stream;
        /** Order of the cutoff within its stream. */
        public int index;
        public int iteration;
        /** The two neck points, upstream then downstream, and their distance at the cut. */
        public double x0, z0, x1, z1, neck;
        /** Length of line bypassed and the fall across the shortcut, blocks. */
        public double bypassed, drop;
        /** Level of the downstream neck point at the cut: the level a relict of this loop starts from. */
        public double level;
        /** Width at the neck. */
        public double width;
        /** The whole bypassed loop, neck point to neck point, as cut (coarse vertices) with its position along the stream. */
        public double[] loopX, loopZ, loopT;
    }

    /** A relict reach: the part of a bypassed loop that is left when the run ends. Flat level; vertices upstream to downstream. */
    public static final class Relict {
        public int stream;
        /** Index into the stream cutoffs: the record every relict must have. */
        public int cutoff;
        public byte kind;
        /** Age as a share of the run, 0 = cut in the last iteration. */
        public double age;
        public double fill;
        public double level;
        public double[] x, z, width, depth;
        /** OPEN_BRANCH: the vertex of the stream line its last vertex is a copy of; -1 otherwise. */
        public int joinVertex = -1;
        public double length;
    }

    /** What the stage did on one stream. */
    public static final class StreamResult {
        public boolean evolved;
        public boolean reverted;
        /** Where the check that reverted the stream found two of its segments crossing. */
        public String crossing;
        public int windows;
        /** Length of drawn line inside active windows before the stage, and of the same stretches after it. */
        public double activeBefore, activeAfter;
        /** Coarse vertices that ended more than a quarter width from the drawn line: the line length they stand for, the
         * sum of their distances times that length, and the largest distance. */
        public double movedLength, movedSum, movedMax;
        public int held;
        /** Windows that ended shorter than drawn without a cutoff and were handed on as drawn. */
        public int keptAsDrawn;
        /** Per window: drawn vertices a and b, first and last new vertex of the handed-on line, reference width, length of
         * the unmeandered line, of the drawn line and of the evolved line between the anchors, cutoffs. */
        public final List<double[]> windowInfo = new ArrayList<>();
        public final List<Cutoff> cutoffs = new ArrayList<>();
        public final List<Relict> relicts = new ArrayList<>();
        /** Hand-over to 5d: the rows this stream hands on when the stage changed its line (x, z, level, drainage area,
         * floodplain share, position along the stream's node chain; the arrays the network goes on with, not a copy);
         * null when the stream keeps its drawing. */
        public double[][] line;
        double[] relictWidths;
        double[] oldVertex;
        /** Lab survey (parameters.survey): per vertex of the drawn line. */
        public double[] surveyActivity, surveyBelt, surveySlope, surveyRock, surveyAlluvial;
        /** The drawn line before the stage (kept only with parameters.survey). */
        public double[] beforeX, beforeZ;
    }

    /** The static inputs of a run and the per-stream results. */
    public static final class Run {
        final Parameters p;
        final ChannelNetwork.Parameters np;
        final int width, height;
        final double spacing, gridX, gridZ;
        final float[] terrain;
        final byte[] flags;
        final float[] rock;
        final float[] rain;
        /** Stream whose lattice path is nearest to the node, within that stream corridor; -1 none. */
        final int[] owner;
        /** Blocks from the node to the nearest node that is not floor of its owner (0 on such a node). */
        final float[] clear;
        /** Per stream: positions along its node chain (the param row) where tributaries join. */
        final double[][] junctions;
        public final StreamResult[] results;
        /** Hand-over to 5d, the swept belt: 1 on every lattice node of a stream's own cell that lay within half the band's
         * width plus half a lattice spacing of the coarse line of one of its windows, at a neck search of the run or as the
         * window is handed on. Windows handed on as drawn and reverted streams leave no mark. A stream writes only nodes
         * it owns, so the array is the same for any thread count. */
        public final byte[] swept;
        final int iterations;
        boolean deferRelicts;
        boolean oldSurface;
        byte[][] eligible;
        boolean[][] pinnedVertices;

        public Run(Parameters p, ChannelNetwork.Parameters np, int width, int height, double spacing, double gridX, double gridZ,
                   float[] terrain, byte[] flags, float[] rock, float[] rain, Field field, double[][] junctions) {
            this(p, np, width, height, spacing, gridX, gridZ, terrain, flags, rock, rain, field, junctions, true);
        }

        Run(Parameters p, ChannelNetwork.Parameters np, int width, int height, double spacing, double gridX, double gridZ,
            float[] terrain, byte[] flags, float[] rock, float[] rain, Field field, double[][] junctions, boolean trackSweep) {
            this.p = p;
            this.np = np;
            this.width = width;
            this.height = height;
            this.spacing = spacing;
            this.gridX = gridX;
            this.gridZ = gridZ;
            this.terrain = terrain;
            this.flags = flags;
            this.rock = rock;
            this.rain = rain;
            this.owner = field.owner;
            this.clear = field.clear;
            this.junctions = junctions;
            this.results = new StreamResult[junctions.length];
            this.swept = trackSweep ? new byte[width * height] : null;
            this.iterations = (int) Math.round(p.iterations * p.migration);
        }

        /** The evolved rows (x, z, water, area, floodplain, param) of stream k from its drawn rows; the same array when nothing moved. */
        public double[][] evolve(int k, int seedNode, double[][] axis, double[][] drawn) {
            StreamResult res = new StreamResult();
            results[k] = res;
            return new PlanformStream(this, k, seedNode, axis, drawn, res).run();
        }

        int nodeAt(double x, double z) {
            double u = (x - gridX) / spacing;
            double v = (z - gridZ) / spacing;
            if (!(u >= 1.0 && v >= 1.0 && u <= width - 2.0 && v <= height - 2.0)) return -1;
            return (int) Math.floor(v + 0.5) * width + (int) Math.floor(u + 0.5);
        }

        /** Bilinear final terrain at a block position inside the lattice. */
        double ground(double x, double z) {
            double u = (x - gridX) / spacing;
            double v = (z - gridZ) / spacing;
            int iu = (int) Math.floor(u);
            int iv = (int) Math.floor(v);
            double a = u - iu;
            double b = v - iv;
            int n = iv * width + iu;
            double top = terrain[n] + a * (terrain[n + 1] - terrain[n]);
            double bottom = terrain[n + width] + a * (terrain[n + width + 1] - terrain[n + width]);
            return top + b * (bottom - top);
        }

        /** Blocks of floor of stream k around (x, z): the clearance field, bilinear, nodes of other owners counting 0. */
        double clearance(int k, double x, double z) {
            double u = (x - gridX) / spacing;
            double v = (z - gridZ) / spacing;
            if (!(u >= 1.0 && v >= 1.0 && u <= width - 2.0 && v <= height - 2.0)) return 0.0;
            int iu = (int) u;
            int iv = (int) v;
            double a = u - iu;
            double b = v - iv;
            int n = iv * width + iu;
            double c00 = owner[n] == k ? clear[n] : 0.0;
            double c10 = owner[n + 1] == k ? clear[n + 1] : 0.0;
            double c01 = owner[n + width] == k ? clear[n + width] : 0.0;
            double c11 = owner[n + width + 1] == k ? clear[n + width + 1] : 0.0;
            double top = c00 + a * (c10 - c00);
            double bottom = c01 + a * (c11 - c01);
            return top + b * (bottom - top);
        }

        double bankZone(double w) {
            return Math.max(np.bankBlendWidths * w, np.minBankBlocks);
        }

        /**
         * Room for the bank of a band of width w at (x, z) to move along the unit direction (ux, uz), 0 .. 1: the clear
         * floor at the outer edge of that bank zone, as a smooth step over roomRampWidths widths. A bank slows down long
         * before it reaches a wall, a lake or the ground of another stream, and stops at it.
         */
        double room(int k, double x, double z, double ux, double uz, double w) {
            double near = 0.5 * w + bankZone(w);
            return smooth(clearance(k, x + ux * near, z + uz * near) / (p.roomRampWidths * w));
        }

        /** Floor of stream k from (x, z) along (ux, uz), blocks, probed every half node spacing up to max. */
        double reach(int k, double x, double z, double ux, double uz, double max) {
            double step = 0.5 * spacing;
            double good = 0.0;
            for (double t = step; t <= max; t += step) {
                int node = nodeAt(x + ux * t, z + uz * t);
                if (node < 0 || owner[node] != k || !(clear[node] > 0f)) return good;
                good = t;
            }
            return good;
        }

        double baseWidth(double area) {
            return Math.max(np.minWidth, Math.min(np.maxWidth, np.widthCoefficient * Math.sqrt(area)));
        }

        double depthOf(double w) {
            return Math.max(1.0, Math.min(np.maxDepth, np.depthBase + np.depthCoefficient * Math.sqrt(w)));
        }
    }

    /** The static fields of a run over the lattice. */
    public static final class Field {
        public final int[] owner;
        public final float[] clear;

        public Field(int[] owner, float[] clear) {
            this.owner = owner;
            this.clear = clear;
        }
    }

    /**
     * The corridor and floor of every stream. Owner: per node the stream whose lattice path is nearest, within
     * corridorWidths base widths of that path (ties to the lower stream index), -1 elsewhere; a minimum with a fixed
     * tie-break, so the order of the streams does not matter. A node is floor of its owner when it is no wall, lake or
     * base node and its final terrain lies between level + freeboard - roomLow - 0.5 and level + freeboard +
     * ROOM_TOLERANCE + roomSoft, the level being that of the nearest path node. Clear: the distance in blocks from a
     * floor node to the nearest node that is not floor or has another owner, by a two-pass chamfer over the lattice
     * (link lengths 1 and sqrt 2 node spacings; rows in order, sequential).
     */
    public static Field field(int[][] streamNodes, double[][] nodeLevel, int width, int height, double spacing, float[] area,
                              float[] terrain, byte[] flags, Parameters p, ChannelNetwork.Parameters np) {
        int n = width * height;
        int[] owner = new int[n];
        float[] best = new float[n];
        float[] level = new float[n];
        java.util.Arrays.fill(owner, -1);
        java.util.Arrays.fill(best, Float.MAX_VALUE);
        for (int k = 0; k < streamNodes.length; k++) {
            int[] nodes = streamNodes[k];
            for (int q = 0; q < nodes.length; q++) {
                int node = nodes[q];
                double w = Math.max(np.minWidth, Math.min(np.maxWidth, np.widthCoefficient * Math.sqrt(area[node])));
                double r = Math.min(p.corridorMaxNodes, Math.max(p.corridorMinBlocks, p.corridorWidths * w) / spacing);
                int ri = (int) r;
                int cx = node % width;
                int cz = node / width;
                double r2 = r * r;
                float lv = (float) nodeLevel[k][q];
                for (int dz = -ri; dz <= ri; dz++) {
                    int zz = cz + dz;
                    if (zz < 0 || zz >= height) continue;
                    for (int dx = -ri; dx <= ri; dx++) {
                        int xx = cx + dx;
                        if (xx < 0 || xx >= width) continue;
                        float d2 = dx * dx + dz * dz;
                        if (d2 > r2) continue;
                        int j = zz * width + xx;
                        if (d2 < best[j] || (d2 == best[j] && (k < owner[j] || (k == owner[j] && lv < level[j])))) {
                            best[j] = d2;
                            owner[j] = k;
                            level[j] = lv;
                        }
                    }
                }
            }
        }
        float far = (float) ((width + height) * spacing);
        float[] clear = best;
        double high = np.freeboard + ChannelNetwork.ROOM_TOLERANCE + p.roomSoft;
        double low = np.freeboard - p.roomLow - 0.5;
        for (int j = 0; j < n; j++) {
            int x = j % width;
            int z = j / width;
            boolean floor = owner[j] >= 0 && x > 0 && z > 0 && x < width - 1 && z < height - 1
                && (flags[j] & (NodeFlags.WALL | NodeFlags.LAKE | NodeFlags.BASE)) == 0
                && terrain[j] <= level[j] + high && terrain[j] >= level[j] + low;
            clear[j] = floor ? far : 0f;
        }
        float axial = (float) spacing;
        float diagonal = (float) (spacing * Math.sqrt(2.0));
        for (int z = 1; z < height - 1; z++) {
            for (int x = 1; x < width - 1; x++) {
                int j = z * width + x;
                float c = clear[j];
                if (c == 0f) continue;
                int o = owner[j];
                c = Math.min(c, owner[j - 1] == o ? clear[j - 1] + axial : axial);
                c = Math.min(c, owner[j - width] == o ? clear[j - width] + axial : axial);
                c = Math.min(c, owner[j - width - 1] == o ? clear[j - width - 1] + diagonal : diagonal);
                c = Math.min(c, owner[j - width + 1] == o ? clear[j - width + 1] + diagonal : diagonal);
                clear[j] = c;
            }
        }
        for (int z = height - 2; z >= 1; z--) {
            for (int x = width - 2; x >= 1; x--) {
                int j = z * width + x;
                float c = clear[j];
                if (c == 0f) continue;
                int o = owner[j];
                c = Math.min(c, owner[j + 1] == o ? clear[j + 1] + axial : axial);
                c = Math.min(c, owner[j + width] == o ? clear[j + width] + axial : axial);
                c = Math.min(c, owner[j + width + 1] == o ? clear[j + width + 1] + diagonal : diagonal);
                c = Math.min(c, owner[j + width - 1] == o ? clear[j + width - 1] + diagonal : diagonal);
                clear[j] = c;
            }
        }
        return new Field(owner, clear);
    }

    static double lerp(double[] a, double t) {
        int i = (int) t;
        if (i >= a.length - 1) return a[a.length - 1];
        if (t <= 0.0) return a[0];
        double f = t - i;
        return a[i] + f * (a[i + 1] - a[i]);
    }

    static double smooth(double t) {
        return t <= 0.0 ? 0.0 : t >= 1.0 ? 1.0 : t * t * (3.0 - 2.0 * t);
    }

    /** A checked eligible corridor from one epoch. Station coordinates and morphology are immutable. */
    static final class EpochReach implements Round6Contracts.Span {
        final long reach, basin;
        private final double[] east, north, bed, level, width, cover, resistance, along;
        private final long[] anchor;

        EpochReach(long reach, long basin, double[] east, double[] north, double[] bed, double[] level,
                double[] width, double[] cover, double[] resistance, long[] anchor) {
            this(reach, basin, east, north, bed, level, width, cover, resistance, anchor, evenStations(east.length));
        }

        EpochReach(long reach, long basin, double[] east, double[] north, double[] bed, double[] level,
                double[] width, double[] cover, double[] resistance, long[] anchor, double[] along) {
            int n = east.length;
            if (reach < 0 || basin < 0 || n < 2 || north.length != n || bed.length != n || level.length != n ||
                width.length != n || cover.length != n || resistance.length != n || anchor.length != n ||
                along.length != n || along[0] != 0 || along[n - 1] != 1 || anchor[0] < 0 || anchor[n - 1] < 0) {
                throw new IllegalArgumentException("Invalid epoch reach");
            }
            for (int i = 0; i < n; i++) {
                // The native ground survey may be above the working water grade at an existing bank.
                if (!Double.isFinite(east[i]) || !Double.isFinite(north[i]) || !Double.isFinite(bed[i]) ||
                    !Double.isFinite(level[i]) || !(width[i] > 0) || !Double.isFinite(width[i]) ||
                    !(cover[i] >= 0) || !Double.isFinite(cover[i]) || !(resistance[i] >= 0 && resistance[i] <= 1) ||
                    anchor[i] < Round6Contracts.NO_KEY || (i > 0 && (level[i] > level[i - 1] ||
                        !(along[i] > along[i - 1]) || east[i] == east[i - 1] && north[i] == north[i - 1]))) {
                    throw new IllegalArgumentException("Invalid station " + i);
                }
            }
            this.reach = reach;
            this.basin = basin;
            this.east = east.clone();
            this.north = north.clone();
            this.bed = bed.clone();
            this.level = level.clone();
            this.width = width.clone();
            this.cover = cover.clone();
            this.resistance = resistance.clone();
            this.anchor = anchor.clone();
            this.along = along.clone();
        }

        private static double[] evenStations(int size) {
            var along = new double[size];
            for (int i = 0; i < size; i++) along[i] = (double) i / (size - 1);
            return along;
        }

        private EpochReach(EpochReach before, double[] east, double[] north) {
            this.reach = before.reach;
            this.basin = before.basin;
            this.east = east;
            this.north = north;
            this.bed = before.bed;
            this.level = before.level;
            this.width = before.width;
            this.cover = before.cover;
            this.resistance = before.resistance;
            this.anchor = before.anchor;
            this.along = before.along;
        }

        @Override public int size() { return east.length; }
        @Override public double x(int i) { return east[i]; }
        @Override public double z(int i) { return north[i]; }
        @Override public double ground(int i) { return bed[i]; }
        @Override public double water(int i) { return level[i]; }
        double fullWidth(int i) { return width[i]; }
        double looseCover(int i) { return cover[i]; }
        double bankResistance(int i) { return resistance[i]; }
        long anchor(int i) { return anchor[i]; }
        double along(int i) { return along[i]; }
        double segmentLength(int at) { return Math.hypot(east[at + 1] - east[at], north[at + 1] - north[at]); }

        double length() {
            double total = 0;
            for (int i = 0; i + 1 < size(); i++) total += segmentLength(i);
            return total;
        }

        EpochReach moved(double[] east, double[] north) {
            return new EpochReach(this, east.clone(), north.clone());
        }

        EpochReach withoutBend(int first, int last) {
            int size = size() - (last - first - 1);
            double[][] values = new double[8][size];
            long[] anchors = new long[size];
            double[][] fields = {east, north, bed, level, width, cover, resistance, along};
            for (int i = 0; i < size; i++) {
                int at = i <= first ? i : i + last - first - 1;
                for (int j = 0; j < fields.length; j++) values[j][i] = fields[j][at];
                anchors[i] = anchor[at];
            }
            return new EpochReach(reach, basin, values[0], values[1], values[2], values[3],
                values[4], values[5], values[6], anchors, values[7]);
        }

        Round6Contracts.Span formerBend(int first, int last) {
            // The full geometry owns its original station values even when the physical clip is shorter.
            double[] x = java.util.Arrays.copyOfRange(east, first, last + 1);
            double[] z = java.util.Arrays.copyOfRange(north, first, last + 1);
            double[] ground = java.util.Arrays.copyOfRange(bed, first, last + 1);
            double[] water = java.util.Arrays.copyOfRange(level, first, last + 1);
            return new Round6Contracts.Span() {
                @Override public int size() { return x.length; }
                @Override public double x(int i) { return x[i]; }
                @Override public double z(int i) { return z[i]; }
                @Override public double ground(int i) { return ground[i]; }
                @Override public double water(int i) { return water[i]; }
            };
        }
    }

    interface EpochCorridor {
        double permittedMove(long reach, int station, double x, double z, double dx, double dz);
        boolean permitsSegment(EpochReach reach, int first, int last,
                               double ax, double az, double bx, double bz);
    }

    record EpochMigration(Round6Contracts.EpochKey key, EpochReach entry, EpochReach reach, int movedStations,
                          double maximumStep, double maximumFraction, boolean rejected) {}

    static EpochMigration migrateEpoch(Round6Contracts.EpochKey key, EpochReach reach, Parameters p,
            Round6Contracts.Settings settings, EpochCorridor corridor) {
        if (key.epoch() < 1 || key.age() != settings.landscapeAge()) throw new IllegalArgumentException("Invalid migration epoch");
        int start = (int) ((long) p.iterations * (key.epoch() - 1) / key.age());
        int end = (int) ((long) p.iterations * key.epoch() / key.age());
        return EpochPlanformMotion.migrateEpoch(key, reach, p, settings.meander(), end - start, corridor);
    }

    static java.util.List<EpochReach> orderedEligible(java.util.List<EpochReach> eligible) {
        var ordered = new java.util.ArrayList<>(eligible);
        ordered.sort(java.util.Comparator.comparingLong(reach -> reach.reach));
        long prior = -1;
        for (EpochReach reach : ordered) {
            if (reach.reach <= prior) throw new IllegalArgumentException("Duplicate eligible reach key");
            prior = reach.reach;
        }
        return ordered;
    }

    static double eligibleLength(java.util.List<EpochReach> eligible) {
        double length = 0;
        for (EpochReach reach : orderedEligible(eligible)) length += reach.length();
        return length;
    }
}
