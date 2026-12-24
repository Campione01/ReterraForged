package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;

/**
 * Revision 5e: river capture at a lake-update step (SPEC-V2-REV5E-DESIGN.md). Catchment labels and the links to the nearest
 * drawn river and stream-power head per node (one downstream-first pass per stack chunk); a divide scan by rows keeps the
 * lowest pass of every pair of sea-draining catchments; each pass gives a candidate in both directions, held to two hard
 * gates (the aggressor's head steeper in S sqrt(A) than the victim's river, and lower by captureMinDrop) and scored. The
 * best are cut with the breach routine's linear grade from the victim's river node across the pass to below it on the
 * aggressor's side, verified with the routing's own receiver rule (on the next rescale's surface too) and rolled back to
 * the bit when the capture would not happen. Committed cuts are zone by record (corridor, upliftTouched) and their lowering
 * is sediment (5b).
 */
public final class RiverCapture {
    /** Reference area of chi in blocks^2 (chi = sum d sqrt(A0 / A)); only ratios of chi are used. */
    static final double CHI_AREA = 1.0e6;
    private static final int NONE = 255;

    /** One committed capture (node indices; HydrologySolver gives them in blocks). */
    public static final class Event {
        public int step;
        public double scale;
        /** The victim's river node whose upper basin moves. */
        public int capturePoint;
        public int head;
        public int passVictim;
        public int passAggressor;
        /** Area moved in blocks squared. Revision 5e reports the former weighted area at the capture point. */
        public double areaMoved;
        public int oldOutlet;
        public int newOutlet;
        public double deepestCut;
        public int cutNodes;
        public double score;
        public double drop;
        public double ksnVictim;
        public double ksnAggressor;
        /** The aggressor head's incision threshold and whether the victim stood on an epsilon floor (D177). */
        public double ksThreshold;
        public boolean floorVictim;
        /** The capture point's receiver before the cut (the head of the beheaded reach). */
        public int oldReceiver;
        public int[] corridor;
        EpochEvidence epochEvidence;
        /** At the end of the run (D179): the outlet the capture point drains to, its area, the old receiver's area, the final
         * height of the pass nodes and their RTF base, and the deepest final lowering below RTF on the corridor. */
        public int endOutlet = -1;
        public double endArea = Double.NaN;
        public double endAreaOldReceiver = Double.NaN;
        public double endPassVictim = Double.NaN;
        public double endPassAggressor = Double.NaN;
        public double basePassVictim = Double.NaN;
        public double endDeepestBelowBase = Double.NaN;
    }

    /** What one capture step saw: the candidate distribution and why candidates were not committed. */
    public static final class StepCount {
        public int step;
        public int dividePairs;
        public int catchmentPairs;
        public int candidates;
        public int rejectedPath;
        public int rejectedSteepness;
        /** Rejected because the aggressor does not incise at its head (D177). */
        public int rejectedIncision;
        /** Candidates whose victim stands on an epsilon floor (reach slope <= FLOOR_SLOPE). */
        public int floorVictims;
        public int rejectedDrop;
        /** Passed both hard gates. */
        public int gatesPassed;
        public int rejectedLength;
        public int rejectedCut;
        /** Passed the gates, the length and the cut cap: what the budget alone would limit. */
        public int feasible;
        public int examined;
        public int rejectedVerify;
        public int rejectedVerifyRescale;
        public int rejectedOutlet;
        public int snapshotStale;
        public int skippedShared;
        public int committed;
        public double seconds;
        boolean epochTransaction;
        double cutCap;
        int reverted;
        int exactChecks;
        int rollbackChecks;
        int rejectedMouth;
        int rejectedOutletArea;
        int rejectedMaterial;

        /** Adds what another part of the same step saw while it ranked its saddles. */
        void addRanking(StepCount part) {
            candidates += part.candidates;
            rejectedPath += part.rejectedPath;
            rejectedSteepness += part.rejectedSteepness;
            rejectedIncision += part.rejectedIncision;
            floorVictims += part.floorVictims;
            rejectedDrop += part.rejectedDrop;
            gatesPassed += part.gatesPassed;
            rejectedLength += part.rejectedLength;
            rejectedCut += part.rejectedCut;
            feasible += part.feasible;
            rejectedOutlet += part.rejectedOutlet;
            rejectedMouth += part.rejectedMouth;
        }
    }

    public static final class Report {
        public final List<Event> events = new ArrayList<>();
        public final List<StepCount> steps = new ArrayList<>();
        public double seconds;
    }

    record EpochEvidence(float oldMouthBed, float newMouthBed, double totalGeometric, double totalWeighted,
                         double outletMovedGeometric, double outletMovedWeighted) {}

    record EpochResult(StepCount count, Event event, CaptureTerrainTrial.Receipt receipt) {
        void publish(Report report) {
            report.steps.add(count);
            report.seconds += count.seconds;
            if (event != null) report.events.add(event);
        }
    }

    private final Lattice lattice;
    private int[] label;
    private byte[] hopVictim;
    private byte[] hopHead;

    public RiverCapture(Lattice lattice) {
        this.lattice = lattice;
    }

    /** Revision 6 uses the exact epoch Flow and keeps the accepted event private until the enclosing epoch commits. */
    EpochResult applyEpoch(ErosionState state, FlowRouting routing, EpochDrainage topology, ErosionParameters parameters,
                           double scale, boolean[] touched, RowParallel workers, SolveControl control, StageTimer timer,
                           BooleanSupplier recordAttempt, Predicate<CaptureTerrainTrial.Receipt> reserveEvent) {
        return CaptureEpoch.apply(state, routing, topology, parameters, scale, touched, workers, control, timer,
            recordAttempt, reserveEvent);
    }

    /** The surface a node has when a rescale to {@code next} follows (ErosionSolver.rescale's formula); null view = z. */
    static final class Rescaled {
        final ErosionState st;
        final float[] rtf;
        final float[] outletRtf;
        final boolean[] touched;
        final double next;
        final double ratio;
        final boolean additive;

        Rescaled(ErosionState st, float[] rtf, float[] outletRtf, boolean[] touched, double from, double next, boolean additive) {
            this.st = st;
            this.rtf = rtf;
            this.outletRtf = outletRtf;
            this.touched = touched;
            this.next = next;
            this.ratio = next / from;
            this.additive = additive;
        }

        float at(int i) {
            float[] z = st.z;
            double sea = st.seaLevel;
            if (!st.active(i)) {
                if (!st.wall(i) && outletRtf[i] > sea) return ErosionSolver.baseAt(outletRtf[i], sea, next);
                return z[i];
            }
            float b = ErosionSolver.baseAt(rtf[i], sea, next);
            if (!touched[i] && Float.floatToRawIntBits(z[i]) == Float.floatToRawIntBits(st.z0[i])) return b;
            return ErosionSolver.rescaledHeight(z[i], st.z0[i], b, sea, ratio, additive);
        }
    }

    /**
     * FlowRouting.computeReceivers for one node (steepest link, then the dither toward the steeper 45-degree neighbour with
     * the node's fixed hash), on z or on the surface a rescale makes. The fixed outlet rule (base: none) is the caller's.
     */
    static int receiverOf(Lattice lat, ErosionParameters p, float[] z, Rescaled view, int i) {
        int[] off = lat.offset;
        double[] inv = lat.inverseDistance;
        float zi = view == null ? z[i] : view.at(i);
        int best = -1;
        double bestSlope = 0.0;
        for (int k = 0; k < 8; k++) {
            float zk = view == null ? z[i + off[k]] : view.at(i + off[k]);
            double s = (zi - zk) * inv[k];
            if (s > bestSlope) {
                bestSlope = s;
                best = k;
            }
        }
        if (best < 0) return -1;
        // areaStable is part of the rule; the capture runs only where it is infinite (checked in apply).
        if (p.dither > 0.0) {
            int left = (best + 7) & 7;
            int right = (best + 1) & 7;
            float zl = view == null ? z[i + off[left]] : view.at(i + off[left]);
            float zr = view == null ? z[i + off[right]] : view.at(i + off[right]);
            double sl = (zi - zl) * inv[left];
            double sr = (zi - zr) * inv[right];
            int side = sl >= sr ? left : right;
            double sideSlope = Math.max(sl, sr);
            if (sideSlope > 0.0) {
                double pSide = sideSlope / (bestSlope + sideSlope);
                if (FlowRouting.ditherHash(p.seed, i) < pSide * p.dither) best = side;
            }
        }
        return i + off[best];
    }

    private record Pass(int i, int j, float height) {
    }

    private record Candidate(int passVictim, int passAggressor, int capturePoint, int head, int[] path, int pathLength,
                             double score, float passHeight, int order, double drop, double ksnVictim, double ksnAggressor, double ks, boolean floorVictim,
                             int cutLength, double deepest) {
    }

    /**
     * One capture step. {@code next} is the scale of the step after it when a rescale follows before the next routing
     * (forcing B), else NaN. Returns the number of committed captures.
     */
    public int apply(ErosionState st, FlowRouting routing, ErosionParameters p, int step, double scale, double next, float[] rtf,
                     float[] outletRtf, boolean[] touched, int allowed, Report report, RowParallel parallel) {
        if (allowed <= 0) return 0;
        if (p.areaStable != Double.POSITIVE_INFINITY) throw new IllegalArgumentException("capture needs areaStable = Infinity");
        long t0 = System.nanoTime();
        StepCount count = new StepCount();
        count.step = step;
        Lattice lat = lattice;
        int n = lat.size;
        if (label == null) {
            label = new int[n];
            hopVictim = new byte[n];
            hopHead = new byte[n];
        }
        int maxLength = (int) Math.min(254.0, Math.floor(p.captureMaxLength / lat.spacing));
        labels(st, routing, p, parallel);
        Map<Long, Pass> passes = scan(st, p, maxLength, parallel, count);
        count.catchmentPairs = passes.size();
        Rescaled view = Double.isNaN(next) || rtf == null ? null : new Rescaled(st, rtf, outletRtf, touched, scale, next, p.upliftAdditive);
        List<Candidate> candidates = new ArrayList<>();
        Long[] keys = passes.keySet().toArray(new Long[0]);
        java.util.Arrays.sort(keys);
        int order = 0;
        for (Long key : keys) {
            Pass ps = passes.get(key);
            for (int dir = 0; dir < 2; dir++) {
                int v = dir == 0 ? ps.i : ps.j;
                int a = dir == 0 ? ps.j : ps.i;
                Candidate c = candidate(st, routing, p, v, a, ps.height, scale, maxLength, order++, count);
                if (c != null) candidates.add(c);
            }
        }
        candidates.sort((x, y) -> {
            int s = Double.compare(y.score, x.score);
            if (s != 0) return s;
            s = Float.compare(x.passHeight, y.passHeight);
            if (s != 0) return s;
            s = Integer.compare(Math.min(x.passVictim, x.passAggressor), Math.min(y.passVictim, y.passAggressor));
            return s != 0 ? s : Integer.compare(x.order, y.order);
        });
        count.feasible = candidates.size();
        int committed = 0;
        java.util.Set<Integer> used = new java.util.HashSet<>();
        int[] off = lat.offset;
        for (int q = 0; q < candidates.size() && q < p.captureCandidates && committed < allowed; q++) {
            Candidate c = candidates.get(q);
            // Snapshot labels select passes. Commit decisions use the live roots.
            int oldOutlet = liveOutlet(st, p, c.capturePoint, null);
            int newOutlet = liveOutlet(st, p, c.head, null);
            if (oldOutlet != label[c.capturePoint] || newOutlet != label[c.head]) count.snapshotStale++;
            if (oldOutlet < 0 || newOutlet < 0 || oldOutlet == newOutlet || bandLabel(st, oldOutlet) || bandLabel(st, newOutlet)) {
                count.rejectedOutlet++;
                continue;
            }
            if (used.contains(oldOutlet) || used.contains(newOutlet)) {
                count.skippedShared++;
                continue;
            }
            count.examined++;
            float[] z = st.z;
            int len = c.cutLength;
            float[] saved = new float[len];
            for (int k = 0; k < len; k++) saved[k] = z[c.path[k]];
            float start = z[c.capturePoint];
            HydrologicalConditioner.gradeLinear(z, c.path, len, start, z[c.path[len]]);
            int failed = verify(st, p, c, len, null) ? 0 : 1;
            if (failed == 0 && !throughHeadToOutlet(st, p, c, len, newOutlet)) {
                count.rejectedOutlet++;
                failed = 1;
            }
            if (failed == 0 && view != null) {
                // The corridor is zone by record before the rescale's surface is judged (a cut node is a changed node).
                boolean[] was = new boolean[len];
                for (int k = 0; k < len; k++) {
                    was[k] = touched[c.path[k]];
                    touched[c.path[k]] = true;
                }
                if (!verify(st, p, c, len, view)) failed = 2;
                if (failed != 0) for (int k = 0; k < len; k++) touched[c.path[k]] = was[k];
            }
            if (failed != 0) {
                for (int k = 0; k < len; k++) z[c.path[k]] = saved[k];
                if (failed == 1) count.rejectedVerify++;
                else count.rejectedVerifyRescale++;
                continue;
            }
            if (st.corridor == null) st.corridor = new byte[n];
            double deepest = 0.0;
            for (int k = 0; k < len; k++) {
                int u = c.path[k];
                double lowered = (double) saved[k] - z[u];
                deepest = Math.max(deepest, lowered);
                st.corridor[u] = 1;
                if (touched != null) touched[u] = true;
                if (st.supply != null && lowered > 0.0) st.supply.add(u, (float) lowered);
                st.takeAlluvium(u, lowered);
            }
            Event e = new Event();
            e.step = step;
            e.scale = scale;
            e.capturePoint = c.capturePoint;
            e.head = c.head;
            e.passVictim = c.passVictim;
            e.passAggressor = c.passAggressor;
            e.areaMoved = routing.area[c.capturePoint];
            e.oldOutlet = oldOutlet;
            e.newOutlet = newOutlet;
            e.deepestCut = deepest;
            e.cutNodes = len;
            e.score = c.score;
            e.drop = c.drop;
            e.ksnVictim = c.ksnVictim;
            e.ksnAggressor = c.ksnAggressor;
            e.ksThreshold = c.ks;
            e.floorVictim = c.floorVictim;
            e.oldReceiver = routing.receiver[c.capturePoint];
            e.corridor = java.util.Arrays.copyOf(c.path, len);
            report.events.add(e);
            used.add(oldOutlet);
            used.add(newOutlet);
            committed++;
        }
        count.committed = committed;
        count.seconds = (System.nanoTime() - t0) / 1e9;
        report.steps.add(count);
        report.seconds += count.seconds;
        return committed;
    }

    /** Walk freshly computed receiver links through the entire basin, including beyond the cut.
     * Each selected link strictly descends, so the walk ends at a base unless it meets a pit. */
    private int liveOutlet(ErosionState st, ErosionParameters p, int u, Rescaled view) {
        while (st.active(u)) {
            u = receiverOf(lattice, p, st.z, view, u);
            if (u < 0) return -1;
        }
        return u;
    }

    /** The local check has verified the corridor through path[len]. Follow its live tail. */
    private boolean throughHeadToOutlet(ErosionState st, ErosionParameters p, Candidate c, int len, int outlet) {
        boolean throughHead = false;
        for (int k = 0; k < len; k++) throughHead |= c.path[k] == c.head;
        int u = c.path[len];
        while (u >= 0) {
            throughHead |= u == c.head;
            if (!st.active(u)) return throughHead && u == outlet;
            u = receiverOf(lattice, p, st.z, null, u);
        }
        return false;
    }

    /** The capture point's receiver is the first cut node and every cut node's receiver the next path node. */
    private boolean verify(ErosionState st, ErosionParameters p, Candidate c, int len, Rescaled view) {
        float[] z = st.z;
        if (receiverOf(lattice, p, z, view, c.capturePoint) != c.path[0]) return false;
        for (int k = 0; k < len; k++) {
            if (receiverOf(lattice, p, z, view, c.path[k]) != c.path[k + 1]) return false;
        }
        return true;
    }

    /** Labels (outlet of each node's basin) and links to the nearest drawn river and stream-power head, per chunk. */
    private void labels(ErosionState st, FlowRouting routing, ErosionParameters p, RowParallel parallel) {
        int[] stack = routing.stack;
        int[] recv = routing.receiver;
        float[] area = routing.area;
        double victimArea = p.captureVictimArea;
        double headArea = p.captureHeadArea;
        int[] lab = label;
        byte[] hv = hopVictim;
        byte[] hh = hopHead;
        parallel.forTasks(routing.chunkCount, c -> {
            for (int q = routing.chunkStart[c], e = routing.chunkStart[c + 1]; q < e; q++) {
                int i = stack[q];
                int r = recv[i];
                if (r < 0) {
                    lab[i] = i;
                    hv[i] = (byte) NONE;
                    hh[i] = (byte) NONE;
                    continue;
                }
                lab[i] = lab[r];
                hv[i] = (byte) (area[i] >= victimArea ? 0 : Math.min(NONE, (hv[r] & 0xff) + 1));
                hh[i] = (byte) (area[i] >= headArea ? 0 : Math.min(NONE, (hh[r] & 0xff) + 1));
            }
        });
    }

    private boolean bandLabel(ErosionState st, int l) {
        return st.inBand(l);
    }

    /** Lowest pass per pair of sea-draining catchments; rows scanned in parallel, reduced by a total order. */
    private Map<Long, Pass> scan(ErosionState st, ErosionParameters p, int maxLength, RowParallel parallel, StepCount count) {
        Lattice lat = lattice;
        int w = lat.width;
        int rows = lat.height;
        int[] off = lat.offset;
        float[] z = st.z;
        int[] lab = label;
        byte[] hv = hopVictim;
        byte[] hh = hopHead;
        int[][] found = new int[rows][];
        int[] foundCount = new int[rows];
        parallel.forRows(rows, (a, b) -> {
            for (int row = a; row < b; row++) {
                int[] list = null;
                int len = 0;
                for (int i = row * w, e = (row + 1) * w; i < e; i++) {
                    if (!st.active(i)) continue;
                    int li = lab[i];
                    for (int k = 0; k < 4; k++) {
                        int j = i + off[k];
                        if (!st.active(j)) continue;
                        int lj = lab[j];
                        if (li == lj) continue;
                        boolean ij = (hv[i] & 0xff) + (hh[j] & 0xff) + 1 <= maxLength;
                        boolean ji = (hv[j] & 0xff) + (hh[i] & 0xff) + 1 <= maxLength;
                        if (!ij && !ji) continue;
                        if (bandLabel(st, li) || bandLabel(st, lj)) continue;
                        if (list == null) list = new int[16];
                        if (len + 2 > list.length) list = java.util.Arrays.copyOf(list, list.length * 2);
                        list[len++] = i;
                        list[len++] = j;
                    }
                }
                found[row] = list;
                foundCount[row] = len;
            }
        });
        Map<Long, Pass> best = new HashMap<>();
        int pairs = 0;
        for (int row = 0; row < rows; row++) {
            int[] list = found[row];
            for (int q = 0; q < foundCount[row]; q += 2) {
                int i = list[q];
                int j = list[q + 1];
                pairs++;
                int li = lab[i];
                int lj = lab[j];
                long key = ((long) Math.min(li, lj) << 32) | (Math.max(li, lj) & 0xffffffffL);
                float h = Math.max(z[i], z[j]);
                Pass old = best.get(key);
                if (old == null || h < old.height || (h == old.height && (Math.min(i, j) < Math.min(old.i, old.j)
                    || (Math.min(i, j) == Math.min(old.i, old.j) && Math.max(i, j) < Math.max(old.i, old.j))))) {
                    best.put(key, new Pass(Math.min(i, j), Math.max(i, j), h));
                }
            }
        }
        count.dividePairs = pairs;
        return best;
    }

    /** A node no corridor may cut or cross (D165). */
    private static boolean forbidden(ErosionState st, int u) {
        byte f = st.flags[u];
        if ((f & (NodeFlags.BASE | NodeFlags.LAKE | NodeFlags.LAKE_OUTLET)) != 0) return true;
        if (st.minElevation != null && st.minElevation.get(u) != Float.NEGATIVE_INFINITY) return true;
        int[] off = st.lattice.offset;
        for (int k = 0; k < 8; k++) {
            int j = u + off[k];
            if ((st.flags[j] & NodeFlags.LAKE) != 0) return true;
            if (st.inBand(j)) return true;
        }
        return false;
    }

    /** Slope of a node's flow path over at least {@code length} blocks downstream (or to its outlet), D176. */
    static double reachSlope(ErosionState st, FlowRouting routing, int i, double length) {
        double along = 0.0;
        int u = i;
        while (along < length && routing.receiver[u] >= 0) {
            along += st.lattice.distance[routing.direction[u]];
            u = routing.receiver[u];
        }
        return along > 0.0 ? ((double) st.z[i] - st.z[u]) / along : 0.0;
    }

    /** The incision threshold of StreamPowerIncision at node i: sqrt(A) S must exceed it for the node to cut (D177). */
    static double incisionThreshold(ErosionState st, ErosionParameters p, int i) {
        double e = p.thresholdRockExponent;
        double k = st.kRock[i];
        return e == 0.0 ? p.streamPowerThreshold : e == 1.0 ? p.streamPowerThreshold / k : p.streamPowerThreshold / Math.sqrt(k);
    }

    /** D179: what stands at each committed capture at the end of the run (after the final routing). */
    public static void finish(ErosionState st, FlowRouting routing, Report report) {
        float[] zf = st.finalElevation();
        for (Event e : report.events) {
            int u = e.capturePoint;
            while (routing.receiver[u] >= 0) u = routing.receiver[u];
            e.endOutlet = u;
            e.endArea = routing.area[e.capturePoint];
            e.endAreaOldReceiver = e.oldReceiver >= 0 ? routing.area[e.oldReceiver] : Double.NaN;
            e.endPassVictim = zf[e.passVictim];
            e.endPassAggressor = zf[e.passAggressor];
            e.basePassVictim = st.z0[e.passVictim];
            double deepest = 0.0;
            for (int c : e.corridor) deepest = Math.max(deepest, (double) st.z0[c] - zf[c]);
            e.endDeepestBelowBase = deepest;
        }
    }

    private static double chi(ErosionState st, FlowRouting routing, int i) {
        double chi = 0.0;
        int u = i;
        while (routing.receiver[u] >= 0) {
            chi += st.lattice.distance[routing.direction[u]] * Math.sqrt(CHI_AREA / routing.area[u]);
            u = routing.receiver[u];
        }
        return chi;
    }

    /** The candidate with victim side v and aggressor side a, or null with the reason counted. */
    private Candidate candidate(ErosionState st, FlowRouting routing, ErosionParameters p, int v, int a, float passHeight, double scale,
                                int maxLength, int order, StepCount count) {
        int hv = hopVictim[v] & 0xff;
        int ha = hopHead[a] & 0xff;
        if (hv + ha + 1 > maxLength) return null;
        count.candidates++;
        int[] recv = routing.receiver;
        // Path: the victim's flow path from the pass to its river node, reversed, then the aggressor's from the pass on.
        int[] victim = new int[hv + 1];
        victim[0] = v;
        for (int k = 1; k <= hv; k++) victim[k] = recv[victim[k - 1]];
        int capturePoint = victim[hv];
        int[] path = new int[maxLength + 2];
        int len = 0;
        for (int k = hv - 1; k >= 0; k--) path[len++] = victim[k];
        int u = a;
        int head = -1;
        while (len < path.length && u >= 0) {
            path[len++] = u;
            if (head < 0 && (hopHead[u] & 0xff) == 0) head = u;
            u = recv[u];
        }
        if (head < 0) {
            count.rejectedPath++;
            return null;
        }
        if (forbiddenPoint(st, capturePoint)) {
            count.rejectedPath++;
            return null;
        }
        for (int k = 0; k <= hv; k++) {
            if ((st.flags[victim[k]] & NodeFlags.LAKE) != 0) {
                count.rejectedPath++;
                return null;
            }
        }
        for (int k = 0; k < len; k++) {
            int x = path[k];
            if ((st.flags[x] & NodeFlags.LAKE) != 0) {
                count.rejectedPath++;
                return null;
            }
            if (x == head) break;
        }
        double slopeV = reachSlope(st, routing, capturePoint, p.captureReach);
        double ksnV = slopeV * Math.sqrt(routing.area[capturePoint]);
        double ksnA = reachSlope(st, routing, head, p.captureReach) * Math.sqrt(routing.area[head]);
        double ks = incisionThreshold(st, p, head);
        boolean floorVictim = slopeV <= Checks.FLOOR_SLOPE;
        if (floorVictim) count.floorVictims++;
        double drop = (double) st.z[capturePoint] - st.z[head];
        double minDrop = p.captureMinDrop * scale;
        if (!(drop >= minDrop)) {
            count.rejectedDrop++;
            return null;
        }
        // D177, after the drop: the aggressor must incise at its head; a victim off the floors must be less steep.
        if (!(ksnA > ks)) {
            count.rejectedIncision++;
            return null;
        }
        if (!floorVictim && !(ksnA > ksnV)) {
            count.rejectedSteepness++;
            return null;
        }
        count.gatesPassed++;
        // The breach rule: the cut ends at the first path node below the epsilon chain from the capture point.
        float[] z = st.z;
        float eps = p.epsilon;
        float start = z[capturePoint];
        float t = start - eps;
        int cut = 0;
        while (cut < len && z[path[cut]] >= t) {
            if (forbidden(st, path[cut])) {
                count.rejectedPath++;
                return null;
            }
            if (++cut > maxLength) {
                count.rejectedLength++;
                return null;
            }
            t -= eps;
        }
        if (cut >= len || cut == 0) {
            count.rejectedLength++;
            return null;
        }
        double deepest = HydrologicalConditioner.gradeDepth(z, path, cut, start, z[path[cut]]);
        if (deepest > p.captureMaxCut) {
            count.rejectedCut++;
            return null;
        }
        double chiV = chi(st, routing, v);
        double chiA = chi(st, routing, a);
        double chiTerm = Math.max(0.0, chiV - chiA) / Math.max(chiV, chiA);
        double steep = Math.min(1.0, Math.log(ksnA / Math.max(ksnV, ks)) / Math.log(10.0));
        double score = 0.55 * steep + 0.30 * chiTerm + 0.15 * Math.min(1.0, drop / (4.0 * minDrop));
        return new Candidate(v, a, capturePoint, head, path, len, score, passHeight, order, drop, ksnV, ksnA, ks, floorVictim, cut, deepest);
    }

    /** The capture point keeps its height but changes its receiver: never a lake or lake outlet node. */
    private static boolean forbiddenPoint(ErosionState st, int c) {
        return (st.flags[c] & (NodeFlags.BASE | NodeFlags.LAKE | NodeFlags.LAKE_OUTLET)) != 0;
    }

    /** The event table for the statistics, positions in blocks. */
    public static Map<String, Object> asMap(Report r, Lattice lat, double originX, double originZ, double cellArea) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("events", r.events.size());
        m.put("seconds", r.seconds);
        List<Map<String, Object>> ev = new ArrayList<>();
        for (Event e : r.events) {
            Map<String, Object> x = new LinkedHashMap<>();
            x.put("step", e.step + 1);
            x.put("scale", e.scale);
            x.put("capturePoint", blocks(lat, originX, originZ, e.capturePoint));
            x.put("aggressorHead", blocks(lat, originX, originZ, e.head));
            x.put("passVictim", blocks(lat, originX, originZ, e.passVictim));
            x.put("passAggressor", blocks(lat, originX, originZ, e.passAggressor));
            x.put("capturePointNode", e.capturePoint);
            x.put("areaMoved", e.areaMoved);
            x.put("oldOutlet", blocks(lat, originX, originZ, e.oldOutlet));
            x.put("newOutlet", blocks(lat, originX, originZ, e.newOutlet));
            x.put("deepestCut", e.deepestCut);
            x.put("cutNodes", e.cutNodes);
            x.put("drop", e.drop);
            x.put("ksnVictim", e.ksnVictim);
            x.put("ksnAggressor", e.ksnAggressor);
            x.put("score", e.score);
            x.put("ksThreshold", e.ksThreshold);
            x.put("floorVictim", e.floorVictim);
            x.put("endOutlet", e.endOutlet < 0 ? null : blocks(lat, originX, originZ, e.endOutlet));
            x.put("endStillCaptured", e.endOutlet == e.newOutlet);
            x.put("endArea", e.endArea);
            x.put("endAreaOldReceiver", e.endAreaOldReceiver);
            x.put("endPassVictim", e.endPassVictim);
            x.put("basePassVictim", e.basePassVictim);
            x.put("endPassAggressor", e.endPassAggressor);
            x.put("endDeepestBelowBase", e.endDeepestBelowBase);
            if (e.epochEvidence != null) {
                x.put("oldMouthBed", e.epochEvidence.oldMouthBed());
                x.put("newMouthBed", e.epochEvidence.newMouthBed());
                x.put("totalOutletGeometricArea", e.epochEvidence.totalGeometric());
                x.put("totalOutletWeightedArea", e.epochEvidence.totalWeighted());
                x.put("transferredOutletGeometricArea", e.epochEvidence.outletMovedGeometric());
                x.put("transferredOutletWeightedArea", e.epochEvidence.outletMovedWeighted());
            }
            ev.add(x);
        }
        m.put("table", ev);
        List<Map<String, Object>> st = new ArrayList<>();
        for (StepCount c : r.steps) {
            Map<String, Object> x = new LinkedHashMap<>();
            x.put("step", c.step + 1);
            x.put("dividePairs", c.dividePairs);
            x.put("catchmentPairs", c.catchmentPairs);
            x.put("candidates", c.candidates);
            x.put("rejectedPath", c.rejectedPath);
            x.put("rejectedSteepness", c.rejectedSteepness);
            x.put("rejectedIncision", c.rejectedIncision);
            x.put("floorVictims", c.floorVictims);
            x.put("rejectedDrop", c.rejectedDrop);
            x.put("gatesPassed", c.gatesPassed);
            x.put("rejectedLength", c.rejectedLength);
            x.put("rejectedCut", c.rejectedCut);
            x.put("feasible", c.feasible);
            x.put("examined", c.examined);
            x.put("rejectedVerify", c.rejectedVerify);
            x.put("rejectedVerifyRescale", c.rejectedVerifyRescale);
            x.put("rejectedOutlet", c.rejectedOutlet);
            x.put("snapshotStale", c.snapshotStale);
            x.put("skippedShared", c.skippedShared);
            x.put("committed", c.committed);
            x.put("seconds", c.seconds);
            if (c.epochTransaction) {
                x.put("cutCap", c.cutCap);
                x.put("reverted", c.reverted);
                x.put("exactChecks", c.exactChecks);
                x.put("rollbackChecks", c.rollbackChecks);
                x.put("rejectedMouth", c.rejectedMouth);
                x.put("rejectedOutletArea", c.rejectedOutletArea);
                x.put("rejectedMaterial", c.rejectedMaterial);
            }
            st.add(x);
        }
        m.put("perStep", st);
        return m;
    }

    /** Stored layout for a later version of the stored form: per event x, z of capture point, head and victim pass in blocks,
     * the area moved, then step and cut nodes (design section 4: six floats and two ints, the area as a seventh float). */
    public static float[] storedFloats(Report r, Lattice lat, double originX, double originZ) {
        float[] out = new float[7 * r.events.size()];
        int q = 0;
        for (Event e : r.events) {
            for (int node : new int[] { e.capturePoint, e.head, e.passVictim }) {
                out[q++] = (float) (originX + (node % lat.width) * lat.spacing);
                out[q++] = (float) (originZ + (node / lat.width) * lat.spacing);
            }
            out[q++] = (float) e.areaMoved;
        }
        return out;
    }

    public static int[] storedInts(Report r) {
        int[] out = new int[2 * r.events.size()];
        int q = 0;
        for (Event e : r.events) {
            out[q++] = e.step + 1;
            out[q++] = e.cutNodes;
        }
        return out;
    }

    private static List<Double> blocks(Lattice lat, double originX, double originZ, int node) {
        return List.of(originX + (node % lat.width) * lat.spacing, originZ + (node / lat.width) * lat.spacing);
    }
}
