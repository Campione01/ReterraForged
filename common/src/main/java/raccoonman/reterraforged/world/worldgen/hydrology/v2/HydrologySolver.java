package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Entry point: input to result. Order: exclusion of basins that drain through OUTSIDE, the solve (stages 0 to 5), the
 * network (stage 6), the statistics (section 6), the stored form (stage 7 data) and its content hash.
 * <p>
 * Legacy cut exclusion: LAND on the lattice border counts as OUTSIDE. When any OUTSIDE node exists, land is conditioned with
 * OCEAN and OUTSIDE nodes as outlets and routed (the solver's first routing); every LAND node whose flow path ends in an
 * OUTSIDE node becomes OUTSIDE. LAND within Chebyshev distance 2 of OUTSIDE (the B-spline support of the seam) is frozen.
 * OUTSIDE and frozen nodes are walls during the solve: not solved, never a receiver, correction exactly zero. What stays is
 * the union of complete basins that reach the sea inside the lattice.
 * FOREIGN_LAND instead forms a fixed, receiving divide at its base elevation, with a frozen support on owned land that
 * spreads only through nodes that are not OCEAN.
 * Drainage to that divide is retained; only drainage through a cut is excluded.
 * OWNED_DIVIDE also retains border LAND and its frozen support as fixed receiving outlets, with no preliminary exclusion.
 * UNOWNED_LAND (land not contiguous with this landmass) is a fixed receiving base at its own elevation with no frozen support:
 * it freezes and excludes nothing.
 */
public final class HydrologySolver {
    /** Chebyshev radius of the frozen LAND support around a cut, foreign divide or owned lattice edge. */
    public static final int FROZEN_BAND = 2;

    private HydrologySolver() {
    }

    /** Everything a solve produced, for the lab and the fixtures; the mod needs only {@link #result}. */
    public static final class Detailed {
        /** Transient reference, released after the block drainage check unless the caller asked to keep it. */
        StoredForm joinReference;
        /** Wall time of the finishing stages, reported as statistic 17_finishing. */
        private final StageTimer finishing = new StageTimer();
        /** Perimeter plates handed from one finishing stage to the next. */
        private StitchedJoinInputs.Carry carry;
        private Map<String, Object> statistics;
        public HydrologyResult result;
        public ErosionState state;
        /** Packed physical relief when the gorge surface is restored apart from the hydraulic grade. */
        public float[] restoredSurface;
        public ErosionSolver.Result solve;
        public ChannelNetwork network;
        /** Node kinds after exclusion (frozen land stays LAND here; see frozen). */
        public byte[] kinds;
        public boolean[] frozen;
        /** LAND in the foreign divide's frozen support, or null for legacy inputs without FOREIGN_LAND. */
        public boolean[] foreignFrozen;
        /** LAND in the lattice edge's frozen support; null in LEGACY_CUT. Overlap with foreignFrozen is retained. */
        public boolean[] edgeFrozen;
        /** Ownership diagnostics; null only for LEGACY_CUT inputs without FOREIGN_LAND. */
        public PartitionDiagnostics partition;
    }

    /** A drawn reach ending at the edge support or any physical border node, including open water. */
    public record EdgeEndingChannel(int reach, int stream, int upstreamNode, int outletNode,
                                    double upstreamX, double upstreamZ, double outletX, double outletZ, double drainageArea,
                                    boolean onLatticeBorder, boolean foreignDivide) {
        private Map<String, Object> asMap() {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("reach", reach);
            out.put("stream", stream);
            out.put("upstreamNode", upstreamNode);
            out.put("outletNode", outletNode);
            out.put("upstreamX", upstreamX);
            out.put("upstreamZ", upstreamZ);
            out.put("outletX", outletX);
            out.put("outletZ", outletZ);
            out.put("drainageArea", drainageArea);
            out.put("onLatticeBorder", onLatticeBorder);
            out.put("foreignDivide", foreignDivide);
            return out;
        }
    }

    /** A drawn reach whose last receiver is foreign land or its fixed owned band. Area is rain-weighted blocks squared. */
    public record ForeignEndingChannel(int reach, int stream, int upstreamNode, int outletNode,
                                       double upstreamX, double upstreamZ, double outletX, double outletZ,
                                       double drainageArea) {
        private Map<String, Object> asMap() {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("reach", reach);
            out.put("stream", stream);
            out.put("upstreamNode", upstreamNode);
            out.put("outletNode", outletNode);
            out.put("upstreamX", upstreamX);
            out.put("upstreamZ", upstreamZ);
            out.put("outletX", outletX);
            out.put("outletZ", outletZ);
            out.put("drainageArea", drainageArea);
            return out;
        }
    }

    /** A drawn reach whose last receiver is unowned land. Area is rain-weighted blocks squared. */
    public record UnownedEndingChannel(int reach, int stream, int upstreamNode, int outletNode,
                                       double upstreamX, double upstreamZ, double outletX, double outletZ,
                                       double drainageArea) {
        private Map<String, Object> asMap() {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("reach", reach);
            out.put("stream", stream);
            out.put("upstreamNode", upstreamNode);
            out.put("outletNode", outletNode);
            out.put("upstreamX", upstreamX);
            out.put("upstreamZ", upstreamZ);
            out.put("outletX", outletX);
            out.put("outletZ", outletZ);
            out.put("drainageArea", drainageArea);
            return out;
        }
    }

    /**
     * Geographic areas count owned LAND nodes, not rain-weighted drainage. Foreign/edge totals overlap; their intersection is
     * separate. foreignLandNodes counts only FOREIGN_LAND within FROZEN_BAND of LAND: farther nodes are never resolved by the
     * canonical pipeline, keep FOREIGN_LAND unchecked and cannot affect the solve.
     */
    public record PartitionDiagnostics(int foreignLandNodes, int ownedLandExcludedNodes,
                                       int activeOwnedLandDrainingToForeignNodes, int frozenOwnedLandNodes,
                                       double activeOwnedLandDrainingToForeignArea, double frozenOwnedLandArea,
                                       List<ForeignEndingChannel> foreignEndingChannels,
                                       int edgeLandNodes, int activeOwnedLandDrainingToEdgeNodes, int edgeFrozenOwnedLandNodes,
                                       double activeOwnedLandDrainingToEdgeArea, double edgeFrozenOwnedLandArea,
                                       int activeOwnedLandDrainingToForeignAndEdgeNodes, int foreignAndEdgeFrozenOwnedLandNodes,
                                       double activeOwnedLandDrainingToForeignAndEdgeArea, double foreignAndEdgeFrozenOwnedLandArea,
                                       List<EdgeEndingChannel> edgeEndingChannels,
                                       int unownedLandNodes, List<UnownedEndingChannel> unownedEndingChannels,
                                       int foreignBandAcrossWaterNodes, int activeOwnedLandDrainingToUnownedNodes) {
        public int ownedLandDrainingToForeignNodes() {
            return activeOwnedLandDrainingToForeignNodes + frozenOwnedLandNodes;
        }

        /** Includes the fixed owned band as the receiving part of the divide. */
        public double ownedLandDrainingToForeignArea() {
            return activeOwnedLandDrainingToForeignArea + frozenOwnedLandArea;
        }

        public int ownedLandDrainingToEdgeNodes() {
            return activeOwnedLandDrainingToEdgeNodes + edgeFrozenOwnedLandNodes;
        }

        public double ownedLandDrainingToEdgeArea() {
            return activeOwnedLandDrainingToEdgeArea + edgeFrozenOwnedLandArea;
        }

        public int ownedLandDrainingToForeignAndEdgeNodes() {
            return activeOwnedLandDrainingToForeignAndEdgeNodes + foreignAndEdgeFrozenOwnedLandNodes;
        }

        public double ownedLandDrainingToForeignAndEdgeArea() {
            return activeOwnedLandDrainingToForeignAndEdgeArea + foreignAndEdgeFrozenOwnedLandArea;
        }

        private Map<String, Object> asMap() {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("foreignLandNodes", foreignLandNodes);
            out.put("ownedLandExcludedNodes", ownedLandExcludedNodes);
            out.put("activeOwnedLandDrainingToForeignNodes", activeOwnedLandDrainingToForeignNodes);
            out.put("activeOwnedLandDrainingToForeignArea", activeOwnedLandDrainingToForeignArea);
            out.put("frozenOwnedLandNodes", frozenOwnedLandNodes);
            out.put("frozenOwnedLandArea", frozenOwnedLandArea);
            out.put("ownedLandDrainingToForeignNodes", ownedLandDrainingToForeignNodes());
            out.put("ownedLandDrainingToForeignArea", ownedLandDrainingToForeignArea());
            out.put("foreignEndingChannelCount", foreignEndingChannels.size());
            out.put("foreignEndingChannels", foreignEndingChannels.stream().map(ForeignEndingChannel::asMap).toList());
            out.put("edgeLandNodes", edgeLandNodes);
            out.put("activeOwnedLandDrainingToEdgeNodes", activeOwnedLandDrainingToEdgeNodes);
            out.put("activeOwnedLandDrainingToEdgeArea", activeOwnedLandDrainingToEdgeArea);
            out.put("edgeFrozenOwnedLandNodes", edgeFrozenOwnedLandNodes);
            out.put("edgeFrozenOwnedLandArea", edgeFrozenOwnedLandArea);
            out.put("ownedLandDrainingToEdgeNodes", ownedLandDrainingToEdgeNodes());
            out.put("ownedLandDrainingToEdgeArea", ownedLandDrainingToEdgeArea());
            out.put("activeOwnedLandDrainingToForeignAndEdgeNodes", activeOwnedLandDrainingToForeignAndEdgeNodes);
            out.put("activeOwnedLandDrainingToForeignAndEdgeArea", activeOwnedLandDrainingToForeignAndEdgeArea);
            out.put("foreignAndEdgeFrozenOwnedLandNodes", foreignAndEdgeFrozenOwnedLandNodes);
            out.put("foreignAndEdgeFrozenOwnedLandArea", foreignAndEdgeFrozenOwnedLandArea);
            out.put("ownedLandDrainingToForeignAndEdgeNodes", ownedLandDrainingToForeignAndEdgeNodes());
            out.put("ownedLandDrainingToForeignAndEdgeArea", ownedLandDrainingToForeignAndEdgeArea());
            out.put("edgeEndingChannelCount", edgeEndingChannels.size());
            out.put("edgeEndingChannels", edgeEndingChannels.stream().map(EdgeEndingChannel::asMap).toList());
            out.put("foreignAndEdgeEndingChannelCount", edgeEndingChannels.stream().filter(EdgeEndingChannel::foreignDivide).count());
            out.put("unownedLandNodes", unownedLandNodes);
            out.put("unownedEndingChannelCount", unownedEndingChannels.size());
            out.put("unownedEndingChannels", unownedEndingChannels.stream().map(UnownedEndingChannel::asMap).toList());
            out.put("foreignBandAcrossWaterNodes", foreignBandAcrossWaterNodes);
            out.put("activeOwnedLandDrainingToUnownedNodes", activeOwnedLandDrainingToUnownedNodes);
            return out;
        }
    }

    /**
     * The solve for the game: without the section-6 statistics (the result's statistics hold the stage timings only) and
     * without the final pit check, which the final routing makes redundant (see {@link ErosionSolver#run}).
     */
    public static HydrologyResult solve(HydrologyInput in) {
        return solve(in, false, false).result;
    }

    /** The solve; the section-6 statistics (checks 1 to 11, seconds on a large island) and the pit check only when asked for. */
    public static HydrologyResult solve(HydrologyInput in, boolean statistics) {
        return solve(in, statistics, statistics).result;
    }

    /** Everything a solve produced, with the statistics (lab and fixtures). */
    public static Detailed solveDetailed(HydrologyInput in) {
        return solveDetailed(in, true);
    }

    /** Everything a solve produced; the pit check always runs here. */
    public static Detailed solveDetailed(HydrologyInput in, boolean statistics) {
        return solve(in, statistics, true);
    }

    /**
     * The solve of {@link #solve(HydrologyInput, boolean)} that also keeps the join reference, so an
     * independent recount can compare the result with the surface the joins were certified against.
     */
    static Detailed solveKeepingReference(HydrologyInput in, boolean statistics) {
        return solve(in, statistics, statistics, true);
    }

    private static Detailed solve(HydrologyInput in, boolean statistics, boolean pitCheck) {
        return solve(in, statistics, pitCheck, false);
    }

    private static Detailed solve(HydrologyInput in, boolean statistics, boolean pitCheck, boolean keepReference) {
        Detailed out = in.erosion.stepSchedule.isEmpty() ? solveLevel(in, statistics, pitCheck, null, false, 0)
            : solveScheduled(in, statistics, pitCheck);
        StoredForm before = out.joinReference;
        if (!keepReference) out.joinReference = null;
        if (before != null && !out.result.empty) {
            HydrologyResult result = out.result;
            out.finishing.start("drainageJoins");
            StoredForm joined = DrainageJoins.certify(before, result.stored, in, out.finishing, out.carry);
            out.finishing.stop();
            if (joined != result.stored)
                out.result = new HydrologyResult(false, null, joined, result.statistics, result.excludedNodes);
        }
        out.carry = null;
        if (out.statistics != null) out.statistics.put("17_finishing", out.finishing.seconds());
        return out;
    }

    /** One level of a 5b-study step schedule: lattice factor (1 = the input's), steps, share of the landscape age. */
    record Level(int factor, int steps, double share) {
    }

    /** Parses and checks {@link ErosionParameters#stepSchedule}: coarse first, each factor a multiple of the next, last 1. */
    static java.util.List<Level> levels(String schedule) {
        java.util.List<Level> out = new java.util.ArrayList<>();
        double total = 0.0;
        for (String part : schedule.split(",")) {
            String[] f = part.trim().split(":");
            if (f.length != 3) throw new IllegalArgumentException("stepSchedule level '" + part + "' is not factor:steps:share");
            Level l = new Level(Integer.parseInt(f[0].trim()), Integer.parseInt(f[1].trim()), Double.parseDouble(f[2].trim()));
            if (l.factor < 1 || l.steps < 1 || !(l.share > 0.0)) throw new IllegalArgumentException("stepSchedule level '" + part + "' out of range");
            if (!out.isEmpty() && out.get(out.size() - 1).factor % l.factor != 0) {
                throw new IllegalArgumentException("stepSchedule factors must each divide the previous one");
            }
            if (!out.isEmpty() && out.get(out.size() - 1).factor == l.factor) throw new IllegalArgumentException("stepSchedule factors must fall");
            total += l.share;
            out.add(l);
        }
        if (out.get(out.size() - 1).factor != 1) throw new IllegalArgumentException("stepSchedule must end on factor 1");
        if (Math.abs(total - 1.0) > 1e-9) throw new IllegalArgumentException("stepSchedule shares must sum to 1, not " + total);
        return out;
    }

    /**
     * 5b study, coarse to fine: each level solves the input injected onto a lattice F times coarser (node (F i, F j), same
     * origin) for its steps with its share of K T; per step the diffusion, lateral planation and graded drop follow the
     * step's share of the age ({@code dt / dt of the fine 30-step run}), the diffusion also 1 / F^2 and the bluff margin
     * 1 / F (both counted in nodes). The cuts of a level (min(dz, 0); fills are redone by the next conditioning) are
     * prolonged bilinearly to the next level's lattice and become its starting surface ({@link ErosionState#initialSurface});
     * where all four cuts are 0 the node starts at RTF's height bit for bit. The last level is the input's lattice and
     * gives the result.
     */
    private static Detailed solveScheduled(HydrologyInput in, boolean statistics, boolean pitCheck) {
        ErosionParameters p = in.erosion;
        if (p.uplift()) throw new IllegalArgumentException("stepSchedule with forcing B is not part of the study");
        java.util.List<Level> levels = levels(p.stepSchedule);
        if (levels.size() > 1 && p.captureBudget > 0)
            throw new IllegalArgumentException("captureBudget must be zero in a multilevel stepSchedule");
        float[] prevDz = null;
        int prevFactor = 0;
        Detailed last = null;
        int stepOffset = 0;
        for (int k = 0; k < levels.size(); k++) {
            Level l = levels.get(k);
            HydrologyInput li = levelInput(in, l);
            float[] start = prevDz == null ? null : prolong(prevDz, in, prevFactor, l.factor);
            boolean coarse = k < levels.size() - 1;
            last = solveLevel(li, statistics && !coarse, pitCheck && !coarse, start, coarse, stepOffset);
            if (p.climatePulse > 0.0) stepOffset = Math.addExact(stepOffset, l.steps);
            if (coarse) {
                ErosionState st = last.state;
                float[] zf = st.finalElevation();
                float[] dz = new float[zf.length];
                for (int i = 0; i < dz.length; i++) dz[i] = st.active(i) ? Math.min(0f, zf[i] - st.z0[i]) : 0f;
                prevDz = dz;
                prevFactor = l.factor;
            }
        }
        return last;
    }

    /** The input on the level's lattice with the level's erosion parameters. */
    static HydrologyInput levelInput(HydrologyInput in, Level l) {
        ErosionParameters p = in.erosion;
        double dtRatio = l.share * p.steps / l.steps;
        ErosionParameters.Builder b = p.toBuilder();
        b.set("stepSchedule", "");
        b.set("steps", Integer.toString(l.steps));
        b.set("strength", Double.toString(p.strength * l.share));
        b.set("diffusion", Double.toString(p.diffusion * dtRatio / ((double) l.factor * l.factor)));
        b.set("lateralPerStep", Double.toString(p.lateralPerStep * dtRatio));
        b.set("gradedDrop", Double.toString(p.gradedDrop * dtRatio));
        b.set("bluffMarginNodes", Double.toString(p.bluffMarginNodes / l.factor));
        if (p.terraces && l.factor != 1) b.set("terraces", "false");
        if (p.beltPlaneMax > 0 && l.factor != 1) b.set("beltPlaneMax", "0");
        ErosionParameters lp = b.build();
        int f = l.factor;
        if (f == 1) {
            return new HydrologyInput(in.originX, in.originZ, in.spacing, in.width, in.height, in.seaLevel, in.baseElevation, in.nodeKind,
                in.owned, in.erodibility, in.rain, lp, in.network, in.read, in.control, in.threadFactory, in.boundaryMode)
                .withBlockBase(in.blockBase);
        }
        int w = (in.width - 1) / f + 1;
        int h = (in.height - 1) / f + 1;
        float[] base = new float[w * h];
        byte[] kind = new byte[w * h];
        byte[] owned = new byte[w * h];
        float[] erod = new float[w * h];
        float[] rain = new float[w * h];
        for (int j = 0; j < h; j++) {
            for (int i = 0; i < w; i++) {
                int c = j * w + i;
                int s = (j * f) * in.width + i * f;
                base[c] = in.baseElevation[s];
                kind[c] = in.nodeKind[s];
                owned[c] = in.owned[s];
                erod[c] = in.erodibility[s];
                rain[c] = in.rain[s];
            }
        }
        return new HydrologyInput(in.originX, in.originZ, in.spacing * f, w, h, in.seaLevel, base, kind, owned, erod, rain, lp,
            in.network, in.read, in.control, in.threadFactory, in.boundaryMode);
    }

    /** Bilinear prolongation of a correction from the lattice {@code from} times coarser to the one {@code to} times coarser. */
    static float[] prolong(float[] dz, HydrologyInput in, int from, int to) {
        int wf = (in.width - 1) / from + 1;
        int hf = (in.height - 1) / from + 1;
        int wt = (in.width - 1) / to + 1;
        int ht = (in.height - 1) / to + 1;
        int q = from / to;
        float[] out = new float[wt * ht];
        for (int j = 0; j < ht; j++) {
            int cj = Math.min(j / q, hf - 1);
            int cj1 = Math.min(cj + 1, hf - 1);
            double tz = cj1 == cj ? 0.0 : (j - cj * q) / (double) q;
            for (int i = 0; i < wt; i++) {
                int ci = Math.min(i / q, wf - 1);
                int ci1 = Math.min(ci + 1, wf - 1);
                double tx = ci1 == ci ? 0.0 : (i - ci * q) / (double) q;
                float a = dz[cj * wf + ci];
                float b = dz[cj * wf + ci1];
                float c = dz[cj1 * wf + ci];
                float d = dz[cj1 * wf + ci1];
                if (a == 0f && b == 0f && c == 0f && d == 0f) continue;
                out[j * wt + i] = (float) ((1 - tz) * ((1 - tx) * a + tx * b) + tz * ((1 - tx) * c + tx * d));
            }
        }
        return out;
    }

    private static Detailed solveLevel(HydrologyInput in, boolean statistics, boolean pitCheck,
                                       float[] startDz, boolean coarse, int stepOffset) {
        Detailed out = new Detailed();
        SolveControl control = in.control;
        ErosionParameters p = in.erosion;
        Lattice lat = new Lattice(in.width, in.height, in.spacing);
        int n = lat.size;
        byte[] kind = in.nodeKind.clone();
        boolean ownedDivide = in.boundaryMode == HydrologyInput.BoundaryMode.OWNED_DIVIDE;
        if (!ownedDivide) {
            for (int i = 0; i < n; i++) if (kind[i] == HydrologyInput.LAND && lat.onBorder(i)) kind[i] = HydrologyInput.OUTSIDE;
        }
        int givenOutside = 0;
        boolean partitioned = ownedDivide;
        for (int i = 0; i < n; i++) {
            if (kind[i] == HydrologyInput.OUTSIDE) givenOutside++;
            if (kind[i] == HydrologyInput.FOREIGN_LAND) partitioned = true;
        }

        control.check();
        control.progress("exclusion", 0.0);
        int excluded = !ownedDivide && givenOutside > 0 ? exclude(in, lat, kind, partitioned) : 0;
        control.progress("exclusion", 1.0);
        boolean[] cutFrozen = frozenBand(lat, kind);
        boolean[] foreignFrozen = partitioned ? foreignBand(lat, kind) : null;
        int acrossWater = partitioned ? acrossWater(lat, kind, foreignFrozen) : 0;
        boolean[] edgeFrozen = ownedDivide ? edgeFrozenBand(lat, kind) : null;
        boolean[] frozen = cutFrozen;
        if (partitioned) {
            frozen = cutFrozen.clone();
            for (int i = 0; i < n; i++) {
                foreignFrozen[i] &= !cutFrozen[i];
                frozen[i] |= foreignFrozen[i] || edgeFrozen != null && edgeFrozen[i];
            }
        }
        out.kinds = kind;
        out.frozen = frozen;
        out.foreignFrozen = foreignFrozen;
        out.edgeFrozen = edgeFrozen;
        int solvable = 0;
        for (int i = 0; i < n; i++) if (kind[i] == HydrologyInput.LAND && !frozen[i]) solvable++;

        ReadParameters read = in.read.copy();
        if (!p.terraces || solvable == 0) read.riserWidth = ReadParameters.DEFAULT_RISER_WIDTH;
        StoredForm.Header header = new StoredForm.Header(in.originX, in.originZ, in.spacing, in.width, in.height, in.seaLevel, read);
        if (solvable == 0) {
            if (partitioned && hasOwnedLand(in, kind)) {
                return fixedPartition(in, lat, header, kind, cutFrozen, foreignFrozen, edgeFrozen, frozen, excluded, acrossWater, out);
            }
            Map<String, Object> stats = new LinkedHashMap<>();
            String reason = "no land drains to the sea inside the lattice (" + excluded + " land nodes drain through OUTSIDE)";
            stats.put("empty", reason);
            if (partitioned) {
                out.partition = partitionDiagnostics(in, kind, foreignFrozen, edgeFrozen, null, null, null, acrossWater);
                stats.put("12_partition", out.partition.asMap());
            }
            ChannelVectors none = new ChannelVectors(new int[1], new float[0], new float[0], new float[0], new float[0], new float[0],
                new int[0], new int[0], new byte[0], new float[0], new int[0], in.originX, in.originZ, 1, 1, new int[2], new int[0]);
            out.result = new HydrologyResult(true, reason, new StoredForm(header, new StoredForm.Tile[header.tilesX * header.tilesZ], none),
                stats, excluded);
            return out;
        }

        byte[] land = new byte[n];
        for (int i = 0; i < n; i++) land[i] = (byte) (kind[i] == HydrologyInput.LAND && !frozen[i] ? 1 : 0);
        ErosionState st = new ErosionState(lat, in.baseElevation.clone(), land, in.erodibility, in.rain, in.seaLevel);
        for (int i = 0; i < n; i++) if (kind[i] == HydrologyInput.OUTSIDE || cutFrozen[i]) st.makeWall(i);
        if (partitioned) partitionOutlets(st, kind, foreignFrozen, edgeFrozen);
        if (startDz != null) {
            float[] surface = new float[n];
            for (int i = 0; i < n; i++) {
                if (st.active(i)) {
                    surface[i] = st.z0[i] + startDz[i];
                    st.z[i] = surface[i];
                } else {
                    surface[i] = st.z0[i];
                }
            }
            st.initialSurface = surface;
        }
        // 5b: the hillslope flux reads the stored rock value (Drivers.rockValue) as the cliff share of each node, so the lattice
        // and the reader agree on where valley sides stand as cliffs; the values are computed once for both.
        byte[] rock = null;
        if (p.hillslopeRhoMax > 0.0) {
            rock = rockValues(in, n, p.threads);
            float[] cliff = new float[n];
            for (int i = 0; i < n; i++) if (st.active(i)) cliff[i] = (rock[i] & 0xff) / 255f;
            st.cliff = cliff;
        }
        ErosionSolver.Result solved = ErosionSolver.run(st, p, null, control, in.threadFactory, pitCheck, stepOffset);
        out.state = st;
        out.solve = solved;
        if (coarse) return out;

        control.check();
        if (in.blockBase != null) out.carry = new StitchedJoinInputs.Carry();
        if (DrainageJoins.wanted(in)) {
            out.finishing.start("joinReference");
            out.joinReference = joinReference(in, st, solved, kind, frozen, rock);
        }
        out.finishing.start("network");
        control.progress("network", 0.0);
        boolean planeBelt = p.beltPlaneMax > 0;
        ChannelNetwork net = ChannelNetwork.extract(st, solved.routing, in.network, in.originX, in.originZ, p.threads,
            in.threadFactory, planeBelt);
        BeltPlaning.Report beltPlaning = null;
        if (planeBelt) {
            control.progress("belt planing", 0.0);
            beltPlaning = BeltPlaning.apply(st, solved, net, p, in.originX, in.originZ, control);
            if (beltPlaning.lowered > 0) ErosionSolver.routeAfterBelt(solved, p, in, pitCheck);
            control.progress("belt planing", 1.0);
        }
        BeltRestoration restoration = BeltRestoration.apply(in, st, solved, net);
        StoredForm packedBefore = out.joinReference;
        if (restoration != null && in.blockBase != null) {
            out.finishing.start("beltOutlets");
            control.progress("belt outlets", 0.0);
            // Each pack keeps the arrays it has in common with the pack before it.
            var under = pack(in, previewHeader(header), st, solved, net, kind, frozen, rock,
                in.read, planeBelt, false, null, false).stored.sharing(out.joinReference);
            boolean[] held = frozen;
            byte[] rocks = rock;
            // The restored ground as the readers see it now. Each call packs the current lattice.
            java.util.function.Supplier<StoredForm> restored = () -> pack(in, previewHeader(header), st, solved, net,
                kind, held, rocks, in.read, planeBelt, false, restoration, false).stored.sharing(under);
            packedBefore = restoration.limitOutlets(under, restored, in, st, net, out.finishing, out.carry);
            control.progress("belt outlets", 1.0);
        }
        out.finishing.start("network");
        net.finishBeltRelicts();
        out.network = net;
        if (partitioned) out.partition = partitionDiagnostics(in, kind, foreignFrozen, edgeFrozen, st, solved.routing, net, acrossWater);
        control.progress("network", 1.0);
        out.finishing.stop();

        control.check();
        control.progress("statistics", 0.0);
        Map<String, Object> stats;
        if (statistics) {
            long s0 = System.nanoTime();
            stats = Checks.run(solved, net, p);
            long s1 = System.nanoTime();
            control.check();
            stats.put("9_lakeShapes", LakeAudit.summary(LakeAudit.measure(st, in.originX, in.originZ), 0.1, p.lakeMaxArms > 0 ? p.lakeMaxArms : 3));
            long s2 = System.nanoTime();
            control.check();
            stats.put("10_shapeAudit", ShapeAudit.run(st, solved.routing, net, p, in.originX, in.originZ));
            long s3 = System.nanoTime();
            stats.put("13_lakeExits", Checks.lakeExits(solved));
            stats.put("14_lakeBeds", Checks.lakeBeds(solved));
            stats.put("15_lakePieces", Checks.lakePieces(solved));
            @SuppressWarnings("unchecked")
            Map<String, Object> cost = (Map<String, Object>) stats.get("statisticsSeconds");
            cost.put("checks1to8", (s1 - s0) / 1e9);
            cost.put("lakeShapes", (s2 - s1) / 1e9);
            cost.put("shapeAudit", (s3 - s2) / 1e9);
        } else {
            stats = new LinkedHashMap<>();
            stats.put("statistics", "not requested");
            stats.put("8_timing", Checks.timing(solved, p));
        }
        if (partitioned) stats.put("12_partition", out.partition.asMap());
        if (solved.sediment.steps > 0 || beltPlaning != null || restoration != null) {
            Map<String, Object> sediment = solved.sediment.asMap(lat.cellArea());
            if (beltPlaning != null) sediment.put("beltPlaning", beltPlaning.asMap(lat.cellArea(), lat, in.originX, in.originZ));
            if (restoration != null) sediment.put("beltRestoration", restoration.asMap(lat.cellArea()));
            stats.put("13_sediment", sediment);
        }
        if (p.captureBudget > 0) {
            Map<String, Object> cm = new java.util.LinkedHashMap<>(RiverCapture.asMap(solved.captures, lat, in.originX, in.originZ, lat.cellArea()));
            int committed = solved.captures.events.size();
            cm.put("captureBudget", p.captureBudget);
            cm.put("committed", committed);
            cm.put("budgetBinds", committed >= p.captureBudget);
            cm.put("pass", committed < p.captureBudget);
            stats.put("16_captures", cm);
        }
        if (p.stepReport) stats.put("16_stepReport", solved.stepReport);
        control.progress("statistics", 1.0);

        control.check();
        control.progress("stored form", 0.0);
        out.finishing.start("storedForm");
        var packed = pack(in, header, st, solved, net, kind, frozen, rock, in.read, planeBelt, p.terraces, restoration, statistics);
        packed = new Packed(packed.stored.sharing(packedBefore), packed.delta);
        if (restoration != null) out.restoredSurface = restoration.surface;
        StoredForm stored = packed.stored;
        if (p.terraces && net.terraces != null) {
            out.finishing.start("terraceDrainage");
            var rounds = new LinkedHashMap<String, Object>();
            stored = TerraceDrainage.certify(stored, in.blockBase, p.threads, in.threadFactory, control, out.finishing,
                out.carry, rounds);
            if (!rounds.isEmpty()) stats.put("18_terraceDrainage", rounds);
        }
        out.finishing.stop();
        if (statistics) stats.put("11_outside", outsideCheck(lat, kind, cutFrozen, packed.delta, net, givenOutside, excluded));
        control.progress("stored form", 1.0);
        out.statistics = stats;
        out.result = new HydrologyResult(false, null, stored, stats, excluded);
        return out;
    }

    private static StoredForm.Header previewHeader(StoredForm.Header h) {
        return new StoredForm.Header(h.originX, h.originZ, h.spacing, h.width, h.height, h.seaLevel, h.read.copy());
    }

    private record Packed(StoredForm stored, float[] delta) {}

    /** The same hydraulic terrain, before either belt manipulation or the terrace reader. */
    private static StoredForm joinReference(HydrologyInput in, ErosionState st, ErosionSolver.Result solved,
                                             byte[] kind, boolean[] frozen, byte[] rock) {
        var parameters = new ChannelNetwork.Parameters();
        in.network.asMap().forEach((name, value) -> parameters.set(name, value.toString()));
        parameters.set("entrenched", "0");
        var read = in.read.copy().set("cliffBands", "0");
        var header = new StoredForm.Header(in.originX, in.originZ, in.spacing, in.width, in.height, in.seaLevel, read);
        var network = ChannelNetwork.extract(st, solved.routing, parameters, in.originX, in.originZ,
            in.erosion.threads, in.threadFactory, false, false);
        return pack(in, header, st, solved, network, kind, frozen, rock, read, false, false, null, false).stored;
    }

    private static Packed pack(HydrologyInput in, StoredForm.Header header, ErosionState st, ErosionSolver.Result solved,
                               ChannelNetwork net, byte[] kind, boolean[] frozen, byte[] rock, ReadParameters vectorRead,
                               boolean planeBelt, boolean terraceEnabled, BeltRestoration restoration, boolean keepDelta) {
        int n = st.lattice.size;
        SolveControl control = in.control;
        float[] zFinal = restoration == null ? st.finalElevation() : restoration.surface;
        float[] dz = new float[n];
        byte[] flags = new byte[n];
        short[] lake = new short[n];
        boolean rockKnown = rock != null;
        if (!rockKnown) rock = new byte[n];
        float[] seaFill = st.seaFill;
        byte[] alluvium = st.alluvium == null ? null : new byte[n];
        byte[] terraces = !terraceEnabled || net.terraces == null ? null : net.terraces.levels;
        if (terraces == null) header.read.riserWidth = ReadParameters.DEFAULT_RISER_WIDTH;
        byte[] flags2 = st.deposited == null && st.corridor == null && terraces == null && restoration == null ? null : new byte[n];
        float areaChannel = (float) in.network.areaChannel;
        for (int i = 0; i < n; i++) {
            boolean active = st.active(i);
            if (!active) zFinal[i] = seaFill == null ? st.z0[i] : st.z0[i] + seaFill[i];
            byte restored = restoration == null ? 0 : restoration.changed[i];
            float oldGround = restored == 0 ? zFinal[i] : st.z[i];
            dz[i] = active ? oldGround - st.z0[i] : (seaFill == null ? 0f : seaFill[i]);
            int f = 0;
            boolean outside = notOwnable(kind[i]) || frozen[i];
            if (in.owned[i] != 0 && !notOwnable(kind[i])) f |= StoredForm.OWNED;
            byte sf = st.flags[i];
            if ((sf & NodeFlags.LAKE) != 0) {
                f |= StoredForm.LAKE;
                if (st.lakeId[i] + 1 > Short.MAX_VALUE) throw new IllegalStateException("more than 32767 lakes");
                lake[i] = (short) (st.lakeId[i] + 1);
            }
            if ((sf & NodeFlags.FLOODPLAIN) != 0) f |= StoredForm.FLOODPLAIN;
            if ((sf & NodeFlags.FILLED) != 0) f |= StoredForm.FILLED;
            boolean channel = planeBelt ? net.nodeOrder[i] != 0
                : active && (sf & NodeFlags.LAKE) == 0 && solved.routing.area[i] >= areaChannel;
            if (channel) f |= StoredForm.CHANNEL;
            if (active && !channel && (sf & (NodeFlags.LAKE | NodeFlags.FLOODPLAIN | NodeFlags.FILLED)) == 0 && dz[i] < -1f) {
                f |= StoredForm.WALL;
            }
            if (kind[i] == HydrologyInput.OCEAN) f |= StoredForm.OCEAN;
            if (outside) f |= StoredForm.OUTSIDE;
            if (restored != 0) f = BeltRestoration.flags(f, restored);
            flags[i] = (byte) f;
            if (!rockKnown) rock[i] = (byte) Drivers.rockValue(in.baseElevation, in.erodibility, in.rain, in.width, in.height, in.spacing, i);
            if (alluvium != null) {
                float h = !active ? (seaFill == null ? 0f : seaFill[i])
                    : (sf & NodeFlags.LAKE) != 0 ? (st.lakeBedFill == null ? 0f : st.lakeBedFill[i]) : st.alluvium[i];
                alluvium[i] = (byte) Math.min(255L, Math.round(h / StoredForm.ALLUVIUM_QUANTUM));
            }
            if (flags2 != null) {
                float laid = st.deposited == null ? 0f : !active ? (seaFill == null ? 0f : seaFill[i])
                    : (sf & NodeFlags.LAKE) != 0 ? st.lakeBedFill[i] : st.deposited[i];
                int g = 0;
                if (laid > 0f) g |= StoredForm.RAISED;
                if (laid >= 1f && active && (sf & NodeFlags.LAKE) == 0) g |= StoredForm.DEPOSIT;
                if (st.corridor != null && st.corridor[i] != 0) g |= StoredForm.CORRIDOR;
                if (terraces != null && restored == 0) g |= terraces[i];
                if (restored != 0) g |= StoredForm.ENTRENCHED;
                flags2[i] = (byte) g;
            }
        }
        control.check();
        StoredForm.Tile[] tiles = StoredForm.buildTiles(header, dz, zFinal, flags, lake, rock, alluvium, flags2, st.deposited,
            restoration == null ? null : st.z0);
        ChannelVectors vectors = ChannelVectors.build(net, st, vectorRead, in.originX, in.originZ);
        var stored = new StoredForm(header, tiles, vectors, StoredForm.CaptureTable.of(solved.captures));
        return new Packed(stored, keepDelta ? dz : null);
    }

    /** The stored rock value of every node (Drivers.rockValue). */
    private static byte[] rockValues(HydrologyInput in, int n, int threads) {
        byte[] rock = new byte[n];
        int w = in.width;
        // A pure function per node: rows on the solve's workers give the same bytes as the serial loop.
        try (RowParallel parallel = new RowParallel(threads, in.threadFactory, in.control)) {
            parallel.forRows(in.height, (a, b) -> {
                for (int i = a * w, e = b * w; i < e; i++) {
                    rock[i] = (byte) Drivers.rockValue(in.baseElevation, in.erodibility, in.rain, in.width, in.height, in.spacing, i);
                }
            });
        }
        return rock;
    }

    /** Marks LAND draining through OUTSIDE as OUTSIDE; returns their number. */
    private static int exclude(HydrologyInput in, Lattice lat, byte[] kind, boolean partitioned) {
        int n = lat.size;
        ErosionParameters p = in.erosion;
        byte[] land = new byte[n];
        for (int i = 0; i < n; i++) land[i] = (byte) (kind[i] == HydrologyInput.LAND ? 1 : 0);
        ErosionState pre = new ErosionState(lat, in.baseElevation.clone(), land, in.erodibility, in.rain, in.seaLevel);
        if (partitioned) partitionOutlets(pre, kind, null, null);
        HydrologicalConditioner.condition(pre, p, pre.z0, p.breachMaxDepth > 0.0, null, in.control);
        in.control.check();
        FlowRouting fr = new FlowRouting(lat);
        try (RowParallel parallel = new RowParallel(p.threads, in.threadFactory, in.control)) {
            parallel.forRows(lat.height, (a, b) -> fr.computeReceivers(pre, p, null, a, b));
            fr.buildStack(pre, parallel);
        }
        boolean[] drainsOut = new boolean[n];
        int excluded = 0;
        for (int q = 0; q < fr.stackSize; q++) {
            int i = fr.stack[q];
            int r = fr.receiver[i];
            drainsOut[i] = r < 0 ? kind[i] == HydrologyInput.OUTSIDE : drainsOut[r];
        }
        for (int i = 0; i < n; i++) {
            if (kind[i] == HydrologyInput.LAND && drainsOut[i]) {
                kind[i] = HydrologyInput.OUTSIDE;
                excluded++;
            }
        }
        return excluded;
    }

    private static boolean[] frozenBand(Lattice lat, byte[] kind) {
        return frozenBand(lat, kind, HydrologyInput.OUTSIDE);
    }

    private static boolean[] frozenBand(Lattice lat, byte[] kind, byte boundaryKind) {
        int w = lat.width;
        int h = lat.height;
        boolean[] frozen = new boolean[lat.size];
        for (int i = 0; i < lat.size; i++) {
            if (kind[i] != boundaryKind) continue;
            int x = i % w;
            int z = i / w;
            for (int dz = -FROZEN_BAND; dz <= FROZEN_BAND; dz++) {
                for (int dx = -FROZEN_BAND; dx <= FROZEN_BAND; dx++) {
                    int xx = x + dx;
                    int zz = z + dz;
                    if (xx < 0 || zz < 0 || xx >= w || zz >= h) continue;
                    int j = zz * w + xx;
                    if (kind[j] == HydrologyInput.LAND) frozen[j] = true;
                }
            }
        }
        return frozen;
    }

    /**
     * LAND reached from FOREIGN_LAND within FROZEN_BAND 8-neighbour steps along land: OCEAN and UNOWNED_LAND (land not
     * contiguous with this landmass) stop the band, and a diagonal step needs one of the two cardinal nodes it passes between
     * to be land that does not stop it. Foreign land across a strait therefore freezes nothing, while land contiguous at the
     * lattice's resolution does.
     */
    private static boolean[] foreignBand(Lattice lat, byte[] kind) {
        return landBand(lat, kind, i -> kind[i] == HydrologyInput.FOREIGN_LAND);
    }

    private static boolean stopsBand(byte kind) {
        return kind == HydrologyInput.OCEAN || kind == HydrologyInput.UNOWNED_LAND;
    }

    /** LAND within FROZEN_BAND steps of a seed along land, seeds included; see {@link #foreignBand}. */
    private static boolean[] landBand(Lattice lat, byte[] kind, java.util.function.IntPredicate seed) {
        int w = lat.width;
        int h = lat.height;
        boolean[] frozen = new boolean[lat.size];
        byte[] steps = new byte[lat.size];
        java.util.Arrays.fill(steps, Byte.MAX_VALUE);
        int[] queue = new int[lat.size];
        int tail = 0;
        for (int i = 0; i < lat.size; i++) {
            if (seed.test(i)) {
                steps[i] = 0;
                queue[tail++] = i;
                if (kind[i] == HydrologyInput.LAND) frozen[i] = true;
            }
        }
        for (int head = 0; head < tail; head++) {
            int i = queue[head];
            if (steps[i] >= FROZEN_BAND) continue;
            int x = i % w;
            int z = i / w;
            for (int k = 0; k < 8; k++) {
                int xx = x + Lattice.DX[k];
                int zz = z + Lattice.DZ[k];
                if (xx < 0 || zz < 0 || xx >= w || zz >= h) continue;
                int j = zz * w + xx;
                if (stopsBand(kind[j]) || steps[j] <= steps[i] + 1) continue;
                if (Lattice.DX[k] != 0 && Lattice.DZ[k] != 0 && stopsBand(kind[z * w + xx]) && stopsBand(kind[zz * w + x])) continue;
                steps[j] = (byte) (steps[i] + 1);
                queue[tail++] = j;
                if (kind[j] == HydrologyInput.LAND) frozen[j] = true;
            }
        }
        return frozen;
    }

    /** Owned LAND the square band of the same radius would have frozen across open water (diagnostics only). */
    private static int acrossWater(Lattice lat, byte[] kind, boolean[] band) {
        boolean[] square = frozenBand(lat, kind, HydrologyInput.FOREIGN_LAND);
        int count = 0;
        for (int i = 0; i < lat.size; i++) if (square[i] && !band[i]) count++;
        return count;
    }

    /**
     * Border land and border land of another kind freeze the LAND support along land, as the foreign band does; border ocean
     * remains an open sea-level outlet and border UNOWNED_LAND seeds nothing.
     */
    private static boolean[] edgeFrozenBand(Lattice lat, byte[] kind) {
        return landBand(lat, kind, i -> lat.onBorder(i) && !stopsBand(kind[i]));
    }

    private static void partitionOutlets(ErosionState st, byte[] kind, boolean[] foreignFrozen, boolean[] edgeFrozen) {
        for (int i = 0; i < kind.length; i++) {
            if (kind[i] == HydrologyInput.OCEAN) st.makeFixedOutlet(i, (float) st.seaLevel);
            else if (kind[i] == HydrologyInput.FOREIGN_LAND || kind[i] == HydrologyInput.UNOWNED_LAND
                || foreignFrozen != null && foreignFrozen[i] || edgeFrozen != null && edgeFrozen[i]) {
                st.makeFixedOutlet(i, st.z0[i]);
                // 5e: a band outlet is no sea outlet: no capture with it as either catchment's outlet.
                if (st.bandBase == null) st.bandBase = new boolean[kind.length];
                st.bandBase[i] = true;
            }
        }
    }

    /** LAND within FROZEN_BAND (Chebyshev) of node i: where a pipeline resolves a non-owned node's owner. */
    private static boolean nearLand(byte[] kind, int w, int h, int i) {
        int x = i % w, z = i / w;
        for (int zz = Math.max(0, z - FROZEN_BAND); zz <= Math.min(h - 1, z + FROZEN_BAND); zz++) {
            for (int xx = Math.max(0, x - FROZEN_BAND); xx <= Math.min(w - 1, x + FROZEN_BAND); xx++) {
                if (kind[zz * w + xx] == HydrologyInput.LAND) return true;
            }
        }
        return false;
    }

    private static boolean notOwnable(byte kind) {
        return kind == HydrologyInput.OUTSIDE || kind == HydrologyInput.FOREIGN_LAND || kind == HydrologyInput.UNOWNED_LAND;
    }

    private static boolean hasOwnedLand(HydrologyInput in, byte[] kind) {
        for (int i = 0; i < kind.length; i++) if (kind[i] == HydrologyInput.LAND && in.owned[i] != 0) return true;
        return false;
    }

    private static Detailed fixedPartition(HydrologyInput in, Lattice lat, StoredForm.Header header, byte[] kind,
                                           boolean[] cutFrozen, boolean[] foreignFrozen, boolean[] edgeFrozen, boolean[] frozen, int excluded,
                                           int acrossWater, Detailed out) {
        in.control.check();
        in.control.progress("stored form", 0.0);
        int n = lat.size;
        ErosionState st = new ErosionState(lat, in.baseElevation.clone(), new byte[n], in.erodibility, in.rain, in.seaLevel);
        for (int i = 0; i < n; i++) if (kind[i] == HydrologyInput.OUTSIDE || cutFrozen[i]) st.makeWall(i);
        partitionOutlets(st, kind, foreignFrozen, edgeFrozen);
        out.state = st;
        byte[] flags = new byte[n];
        for (int i = 0; i < n; i++) {
            int f = 0;
            if (in.owned[i] != 0 && !notOwnable(kind[i])) f |= StoredForm.OWNED;
            if (kind[i] == HydrologyInput.OCEAN) f |= StoredForm.OCEAN;
            if (notOwnable(kind[i]) || frozen[i]) f |= StoredForm.OUTSIDE;
            flags[i] = (byte) f;
        }
        byte[] rock = new byte[n];
        for (int i = 0; i < n; i++) rock[i] = (byte) Drivers.rockValue(in.baseElevation, in.erodibility, in.rain, in.width, in.height, in.spacing, i);
        StoredForm.Tile[] tiles = StoredForm.buildTiles(header, new float[n], st.z0, flags, new short[n], rock);
        ChannelVectors none = new ChannelVectors(new int[1], new float[0], new float[0], new float[0], new float[0], new float[0],
            new int[0], new int[0], new byte[0], new float[0], new int[0], in.originX, in.originZ, 1, 1, new int[2], new int[0]);
        out.partition = partitionDiagnostics(in, kind, foreignFrozen, edgeFrozen, st, null, null, acrossWater);
        Map<String, Object> stats = new LinkedHashMap<>();
        stats.put("fixed", "all retained owned land lies in the frozen boundary support");
        stats.put("12_partition", out.partition.asMap());
        in.control.check();
        in.control.progress("stored form", 1.0);
        out.result = new HydrologyResult(false, null, new StoredForm(header, tiles, none), stats, excluded);
        return out;
    }

    private static PartitionDiagnostics partitionDiagnostics(HydrologyInput in, byte[] kind, boolean[] foreignFrozen, boolean[] edgeFrozen,
                                                             ErosionState st, FlowRouting routing, ChannelNetwork net, int acrossWater) {
        // Two independent outlet bits retain intersections instead of making edge and foreign mutually exclusive.
        byte[] drainage = new byte[kind.length];
        int foreign = 0;
        int excluded = 0;
        int frozenOwned = 0;
        int edgeLand = 0;
        int frozenEdgeOwned = 0;
        int frozenBothOwned = 0;
        int unownedLand = 0;
        for (int i = 0; i < kind.length; i++) {
            boolean border = i < in.width || i >= kind.length - in.width || i % in.width == 0 || i % in.width == in.width - 1;
            if (kind[i] == HydrologyInput.FOREIGN_LAND || foreignFrozen[i]) drainage[i] |= 1;
            if (edgeFrozen != null && (edgeFrozen[i] || border)) drainage[i] |= 2;
            if (kind[i] == HydrologyInput.UNOWNED_LAND) {
                drainage[i] |= 4;
                unownedLand++;
            }
            if (kind[i] == HydrologyInput.FOREIGN_LAND && nearLand(kind, in.width, in.height, i)) foreign++;
            if (edgeFrozen != null && border && kind[i] == HydrologyInput.LAND) edgeLand++;
            if (in.nodeKind[i] == HydrologyInput.LAND && in.owned[i] != 0) {
                if (kind[i] == HydrologyInput.OUTSIDE) excluded++;
                if (foreignFrozen[i]) frozenOwned++;
                if (edgeFrozen != null && edgeFrozen[i]) {
                    frozenEdgeOwned++;
                    if (foreignFrozen[i]) frozenBothOwned++;
                }
            }
        }
        int activeOwned = 0;
        int activeEdgeOwned = 0;
        int activeBothOwned = 0;
        int activeUnownedOwned = 0;
        if (routing != null) {
            for (int q = 0; q < routing.stackSize; q++) {
                int i = routing.stack[q];
                int r = routing.receiver[i];
                if (r >= 0) drainage[i] = drainage[r];
                if (st.active(i) && in.owned[i] != 0) {
                    if ((drainage[i] & 1) != 0) activeOwned++;
                    if ((drainage[i] & 2) != 0) activeEdgeOwned++;
                    if ((drainage[i] & 3) == 3) activeBothOwned++;
                    if ((drainage[i] & 4) != 0) activeUnownedOwned++;
                }
            }
        }
        List<ForeignEndingChannel> channels = new ArrayList<>();
        List<EdgeEndingChannel> edgeChannels = new ArrayList<>();
        List<UnownedEndingChannel> unownedChannels = new ArrayList<>();
        if (net != null) {
            for (int r = 0; r < net.reaches.size(); r++) {
                ChannelNetwork.Reach reach = net.reaches.get(r);
                int end = reach.endNode;
                if (st.active(end) || drainage[end] == 0) continue;
                int upstream = reach.nodes[reach.nodes.length - 1];
                double upstreamX = in.originX + (upstream % in.width) * in.spacing;
                double upstreamZ = in.originZ + (upstream / in.width) * in.spacing;
                double outletX = in.originX + (end % in.width) * in.spacing;
                double outletZ = in.originZ + (end / in.width) * in.spacing;
                if ((drainage[end] & 1) != 0) {
                    channels.add(new ForeignEndingChannel(r, reach.stream, upstream, end, upstreamX, upstreamZ, outletX, outletZ,
                        routing.area[upstream]));
                }
                if ((drainage[end] & 2) != 0) {
                    edgeChannels.add(new EdgeEndingChannel(r, reach.stream, upstream, end, upstreamX, upstreamZ, outletX, outletZ,
                        routing.area[upstream], st.lattice.onBorder(end), (drainage[end] & 1) != 0));
                }
                if ((drainage[end] & 4) != 0) {
                    unownedChannels.add(new UnownedEndingChannel(r, reach.stream, upstream, end, upstreamX, upstreamZ, outletX, outletZ,
                        routing.area[upstream]));
                }
            }
        }
        double cell = in.spacing * in.spacing;
        return new PartitionDiagnostics(foreign, excluded, activeOwned, frozenOwned, activeOwned * cell, frozenOwned * cell,
            List.copyOf(channels), edgeLand, activeEdgeOwned, frozenEdgeOwned, activeEdgeOwned * cell, frozenEdgeOwned * cell,
            activeBothOwned, frozenBothOwned, activeBothOwned * cell, frozenBothOwned * cell, List.copyOf(edgeChannels),
            unownedLand, List.copyOf(unownedChannels), acrossWater, activeUnownedOwned);
    }

    private static Map<String, Object> outsideCheck(Lattice lat, byte[] kind, boolean[] frozen, float[] dz, ChannelNetwork net,
                                                    int given, int excluded) {
        int w = lat.width;
        int h = lat.height;
        int frozenCount = 0;
        float maxDz = 0f;
        for (int i = 0; i < lat.size; i++) {
            if (frozen[i]) frozenCount++;
            boolean near = false;
            int x = i % w;
            int z = i / w;
            for (int dz2 = -FROZEN_BAND; dz2 <= FROZEN_BAND && !near; dz2++) {
                for (int dx = -FROZEN_BAND; dx <= FROZEN_BAND && !near; dx++) {
                    int xx = x + dx;
                    int zz = z + dz2;
                    if (xx >= 0 && zz >= 0 && xx < w && zz < h) near = kind[zz * w + xx] == HydrologyInput.OUTSIDE;
                }
            }
            if (near) maxDz = Math.max(maxDz, Math.abs(dz[i]));
        }
        int touching = 0;
        for (ChannelNetwork.Reach r : net.reaches) {
            boolean t = kind[r.endNode] == HydrologyInput.OUTSIDE || frozen[r.endNode];
            for (int node : r.nodes) if (kind[node] == HydrologyInput.OUTSIDE || frozen[node]) t = true;
            if (t) touching++;
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("givenOutsideNodes", given);
        m.put("excludedNodes", excluded);
        m.put("frozenNodes", frozenCount);
        m.put("maxAbsDzInOutsideSupport", maxDz);
        m.put("channelsTouchingOutside", touching);
        m.put("pass", maxDz == 0f && touching == 0);
        return m;
    }
}
