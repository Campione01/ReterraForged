package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.function.Consumer;

/** Runs stages 0 to 5 for N steps, then a final routing, the outlet settling and (unless skipped) the pit check. */
public final class ErosionSolver {
    public static final class Result {
        public ErosionState state;
        public FlowRouting routing;
        public StageTimer timer;
        public HydrologicalConditioner.Report conditioning;
        public StreamPowerIncision.Report incision = new StreamPowerIncision.Report();
        public LateralPlanation.Report planation = new LateralPlanation.Report();
        /** 5b: the sediment ledger over the run (all zero with sediment transport off). */
        public SedimentTransport.Report sediment = new SedimentTransport.Report();
        public long repairRaised;
        public int lakeUpdates;
        /** Outlet settling after the last lake update: rounds that lowered a node, nodes lowered, lakes re-flooded. */
        public int settleRounds;
        public int settleLowered;
        public int settleLakeUpdates;
        public PitCheck.Report pits;
        /** Forcing B: nodes whose height was ever changed by a process (the valley zone); null with forcing A. */
        public boolean[] upliftTouched;
        /** Forcing B: rescalings applied and active nodes outside the zone that do not end bit-equal to RTF (must be 0). */
        public int upliftRescales;
        public long upliftOutsideNotEqual;
        /** Lattice indices outside the independent c1 mask that end different from RTF. */
        public java.util.List<Integer> upliftOutsideNodes = java.util.List.of();
        /** Forcing B: nodes raised by epsilon after a rescale because rounding left them without a strictly lower neighbour. */
        public long upliftPitFixes;
        /** Forcing B: lakes re-flooded at their sill because it rose above their level (LakeEvolution.relevel). */
        public int upliftRelevels;
        /** Forcing B: lake nodes whose bed a rescale lifted above their lake's level; they left the lake at re-levelling. */
        public int upliftLakeNodesDropped;
        /** Forcing B: re-levellings that changed nothing (level, outlet and surface as before); expected 0. */
        public int upliftRelevelNoOps;
        /** 5e: committed captures and what each capture step saw (empty with captureBudget 0). */
        public RiverCapture.Report captures = new RiverCapture.Report();
        /** 5e, with stepReport: per step the largest change of z, receivers changed against the step before, captures. */
        public final java.util.List<java.util.Map<String, Object>> stepReport = new java.util.ArrayList<>();
    }

    private ErosionSolver() {
    }

    public static Result run(ErosionState st, ErosionParameters p, Consumer<String> log) {
        return run(st, p, log, SolveControl.NONE);
    }

    public static Result run(ErosionState st, ErosionParameters p, Consumer<String> log, SolveControl control) {
        return run(st, p, log, control, null);
    }

    /** Runs the solve on {@code p.threads} workers made by {@code threads} (null: default daemon threads). */
    public static Result run(ErosionState st, ErosionParameters p, Consumer<String> log, SolveControl control,
                             java.util.concurrent.ThreadFactory threads) {
        return run(st, p, log, control, threads, true);
    }

    /**
     * As above; {@code pitCheck} false skips the final pit check ({@link Result#pits} stays null). It cannot find anything:
     * the final routing throws when an active node has no strictly lower neighbour and when an active node does not drain
     * to a base node, and a Priority-Flood from the base raises no node that has a strictly descending path to it.
     */
    public static Result run(ErosionState st, ErosionParameters p, Consumer<String> log, SolveControl control,
                             java.util.concurrent.ThreadFactory threads, boolean pitCheck) {
        return run(st, p, log, control, threads, pitCheck, 0);
    }

    static Result run(ErosionState st, ErosionParameters p, Consumer<String> log, SolveControl control,
                      java.util.concurrent.ThreadFactory threads, boolean pitCheck, int stepOffset) {
        ClimatePulse pulse = p.climatePulse == 0.0 ? null : new ClimatePulse(p);
        Result result = new Result();
        StageTimer timer = new StageTimer();
        result.state = st;
        result.timer = timer;
        Lattice lat = st.lattice;
        int rows = lat.height;
        float[] rtf = null;
        float[] outletRtf = null;
        boolean[] touched = null;
        boolean[] c1Zone = null;
        double scale = 1.0;
        if (p.uplift()) {
            if (st.initialSurface != null) throw new IllegalArgumentException("forcing B does not continue a coarser level");
            rtf = st.z0.clone();
            // Base outlets above sea (RTF's ocean kind above sea level) are relief too: they scale like land, or a coastal
            // node scaled below one would lose its only lower neighbour.
            outletRtf = st.z.clone();
            touched = new boolean[lat.size];
            scale = p.upliftFactor;
            for (int i = 0; i < lat.size; i++) {
                if (!st.active(i)) {
                    if (!st.wall(i) && outletRtf[i] > st.seaLevel) st.z[i] = baseAt(outletRtf[i], st.seaLevel, scale);
                    continue;
                }
                st.z0[i] = baseAt(rtf[i], st.seaLevel, scale);
                st.z[i] = st.z0[i];
            }
            result.upliftTouched = touched;
        }
        try (RowParallel parallel = new RowParallel(p.threads, threads, control)) {
            control.check();
            control.progress("conditioning", 0.0);
            timer.start("conditioning");
            ErosionParameters lakeP = lakeParams(p, scale);
            result.conditioning = HydrologicalConditioner.condition(st, lakeP, control);
            control.progress("conditioning", 1.0);
            st.initSlopeLimits(p);
            LakeEvolution.initFloors(st, lakeP);
            SedimentTransport.init(st, p, parallel);
            timer.start("allocation");
            LakeEvolution lakes = new LakeEvolution(lat);
            FlowRouting routing = new FlowRouting(lat);
            CorrectionDiffusion diffusion = new CorrectionDiffusion(lat);
            diffusion.prepare(st, p);
            st.floorRecord = p.terraces || p.beltPlaneMax > 0
                ? new FloorRecord(lat.size, p.steps, Math.addExact(p.steps, p.beltPlaneMax > 0 ? 1 : 0)) : null;
            LateralPlanation planation = new LateralPlanation(lat, st.floorRecord != null);
            SedimentTransport sediment = p.sediment ? new SedimentTransport(lat) : null;
            RiverCapture capture = p.captureBudget > 0 ? new RiverCapture(lat) : null;
            float[] zPrev = p.stepReport ? st.z.clone() : null;
            int[] recvPrev = p.stepReport ? new int[lat.size] : null;
            timer.stop();
            result.routing = routing;
            byte[] lakeBefore = null;

            for (int step = 0; step < p.steps; step++) {
                control.check();
                control.progress("erosion", step / (double) p.steps);
                if (rtf != null && step > 0) {
                    double next = scaleAt(p, step);
                    if (next != scale) {
                        timer.start("upliftRescale");
                        scale = rescale(st, p, rtf, outletRtf, touched, scale, next, result);
                        timer.start("upliftUnpit");
                        result.upliftPitFixes += unpit(st, p, parallel, touched);
                    }
                }
                ClimatePulse.Step climate = pulse == null ? null : pulse.at(stepOffset + step + 1);
                double rainMultiplier = climate == null ? 1.0 : climate.rain();
                ErosionParameters stepErosion = climate == null ? p : climate.erosion();
                route(st, p, routing, parallel, timer, step == 0, rainMultiplier);
                int receiversChanged = recvPrev == null ? 0 : receiversChanged(routing, recvPrev, step == 0);
                timer.start("incision");
                StreamPowerIncision.apply(st, routing, stepErosion, result.incision, parallel);
                if (p.diffusion > 0.0) {
                    timer.start("diffusion");
                    diffusion.markZone(st, routing, p);
                    parallel.forRows(rows, (a, b) -> diffusion.proposeRows(st, routing, p, a, b));
                    parallel.forRows(rows, (a, b) -> diffusion.applyRows(st, routing, p, a, b));
                }
                timer.start("planation");
                planation.apply(st, routing, p, result.planation, parallel, step + 1);
                if (sediment != null) {
                    timer.start("sediment");
                    sediment.apply(st, routing, p, result.sediment, parallel);
                }
                timer.start("repair");
                result.repairRaised += DescentRepair.apply(st, routing, p, parallel);
                if (rtf != null && p.upliftAdditive) {
                    timer.start("upliftRelevel");
                    result.upliftRelevels += relevel(st, p, lakes, parallel, touched, result);
                }
                int eventsBefore = result.captures.events.size();
                if (capture != null && (step + 1) % p.lakeUpdateInterval == 0 && step < p.steps - 1 && step + 1 >= p.captureFromStep
                    && eventsBefore < p.captureBudget) {
                    timer.start("capture");
                    double after = rtf == null ? Double.NaN : scaleAt(p, step + 1);
                    double next = rtf != null && after != scale ? after : Double.NaN;
                    capture.apply(st, routing, stepErosion, step, scale, next, rtf, outletRtf, touched,
                        Math.min(p.capturesPerStep, p.captureBudget - eventsBefore), result.captures, parallel);
                }
                if ((step + 1) % p.lakeUpdateInterval == 0 || step == p.steps - 1) {
                    timer.start("lakes");
                    control.check();
                    if (step == p.steps - 1 && p.lakeSettleRounds > 0) lakeBefore = lakeBits(st);
                    result.lakeUpdates += lakes.update(st, lakeParams(p, scale));
                }
                if (zPrev != null) {
                    java.util.Map<String, Object> row = new java.util.LinkedHashMap<>();
                    row.put("step", step + 1);
                    row.put("largestChange", largestChange(st, zPrev));
                    row.put("receiversChanged", receiversChanged);
                    row.put("captures", result.captures.events.size() - eventsBefore);
                    result.stepReport.add(row);
                    System.arraycopy(st.z, 0, zPrev, 0, zPrev.length);
                }
                timer.stop();
                if (log != null && (step == 0 || (step + 1) % 10 == 0 || step == p.steps - 1)) {
                    log.accept(String.format("step %d/%d  maxDrop %.2f  limited %d  floodplain sources %d",
                        step + 1, p.steps, result.incision.maxDrop, result.incision.limitedNodes, result.planation.sources));
                }
            }
            if (touched != null) {
                boolean[] stepZone = touched.clone();
                parallel.forRows(rows, (a, b) -> markTouched(st, stepZone, a, b));
                c1Zone = stepZone;
            }
            control.check();
            control.progress("erosion", 1.0);
            if (rtf != null && scale != 1.0) {
                // Rescale must restore RTF outside the step zone, except for its lake-fill cap writes.
                if (st.lakeBedFill != null && st.supply != null) {
                    for (int i = 0; i < st.lattice.size; i++) {
                        if ((st.flags[i] & NodeFlags.LAKE) != 0) c1Zone[i] = true;
                    }
                }
                scale = rescale(st, p, rtf, outletRtf, touched, scale, 1.0, result);
                result.upliftPitFixes += unpit(st, p, parallel, touched, c1Zone);
                if (p.upliftAdditive) result.upliftRelevels += relevel(st, p, lakes, parallel, touched, result, c1Zone);
            }
            route(st, p, routing, parallel, timer, false);
            if (lakeBefore != null) settle(st, p, lakes, routing, parallel, timer, lakeBefore, result, control, c1Zone);
            if (st.supply != null) {
                double loose = 0.0;
                for (float v : st.supply) loose += v;
                result.sediment.looseAtEnd = loose;
            }
            if (touched != null) {
                boolean[] marks = touched;
                parallel.forRows(rows, (a, b) -> markTouched(st, marks, a, b));
            }
            if (!result.captures.events.isEmpty()) RiverCapture.finish(st, routing, result.captures);
            if (pitCheck) {
                timer.start("pitCheck");
                result.pits = PitCheck.check(st, control);
                timer.stop();
            }
        }
        if (rtf != null) {
            float[] zf = st.finalElevation();
            for (int i = 0; i < lat.size; i++) {
                if (st.active(i) && !c1Zone[i] && Float.floatToRawIntBits(zf[i]) != Float.floatToRawIntBits(rtf[i])) {
                    if (result.upliftOutsideNotEqual++ == 0) result.upliftOutsideNodes = new java.util.ArrayList<>();
                    result.upliftOutsideNodes.add(i);
                }
            }
        }
        return result;
    }

    /**
     * Forcing B: a rescale keeps every order of heights only up to rounding. Two heights of RTF's own ground one ulp apart
     * can round to one value when the relief shrinks them below the ulp of the result, and the one-ulp chains of a lake's
     * routing surface merge where the growing relief carries them into the next binade; a node can then be left without a
     * strictly lower neighbour. When the parallel scan finds such a node, a minimal epsilon fill (priority flood from the
     * base nodes, ties by node index) raises every node that is not strictly above the node it is reached from to the next
     * float above it; nothing else moves. Raised nodes join the zone. Returns the number of raised nodes.
     */
    static long unpit(ErosionState st, ErosionParameters p, RowParallel parallel, boolean[] touched) {
        return unpit(st, p, parallel, touched, null);
    }

    private static long unpit(ErosionState st, ErosionParameters p, RowParallel parallel, boolean[] touched,
                              boolean[] footprint) {
        Lattice lat = st.lattice;
        int w = lat.width;
        int rows = lat.height;
        float[] z = st.z;
        int[] off = lat.offset;
        int[] pits = new int[rows];
        parallel.forRows(rows, (a, b) -> {
            for (int row = a; row < b; row++) {
                int c = 0;
                for (int i = row * w, e = (row + 1) * w; i < e; i++) {
                    if (!st.active(i)) continue;
                    float zi = z[i];
                    boolean lower = false;
                    for (int k = 0; k < 8 && !lower; k++) lower = z[i + off[k]] < zi;
                    if (!lower) c++;
                }
                pits[row] = c;
            }
        });
        long found = 0;
        for (int c : pits) found += c;
        if (found == 0) return 0;
        int n = lat.size;
        // The flood pops in strictly increasing (height, index) order (every key it pushes is above the one popped), so a
        // node's result depends only on its neighbours' results: a node with a strictly descending path of such nodes to a
        // base node keeps its height. Only the others (those draining into a pit) are flooded, from the kept nodes around
        // them; the result is the whole-lattice flood's, bit for bit.
        byte[] seen = new byte[n];
        int[] queue = new int[n];
        int tail = 0;
        for (int i = 0; i < n; i++) {
            if (st.active(i) || st.wall(i)) continue;
            seen[i] = 1;
            queue[tail++] = i;
        }
        for (int head = 0; head < tail; head++) {
            int c = queue[head];
            int cx = c % w;
            int cz = c / w;
            float zc = z[c];
            for (int k = 0; k < 8; k++) {
                int xx = cx + Lattice.DX[k];
                int zz = cz + Lattice.DZ[k];
                if (xx < 0 || zz < 0 || xx >= w || zz >= rows) continue;
                int j = zz * w + xx;
                if (seen[j] != 0 || !st.active(j) || !(z[j] > zc)) continue;
                seen[j] = 1;
                queue[tail++] = j;
            }
        }
        if (footprint != null) {
            // Inputs with a strictly descending route to base were already reached by the scan.
            for (int i = 0; i < n; i++) if (seen[i] == 0 && st.active(i)) footprint[i] = true;
        }
        int[] heapNode = new int[n];
        float[] heapKey = new float[n];
        int size = 0;
        for (int q = 0; q < tail; q++) {
            int c = queue[q];
            int cx = c % w;
            int cz = c / w;
            boolean border = false;
            for (int k = 0; k < 8 && !border; k++) {
                int xx = cx + Lattice.DX[k];
                int zz = cz + Lattice.DZ[k];
                if (xx < 0 || zz < 0 || xx >= w || zz >= rows) continue;
                int j = zz * w + xx;
                border = seen[j] == 0 && st.active(j);
            }
            if (border) size = push(heapNode, heapKey, size, c, z[c]);
        }
        long raised = 0;
        // 5b: what the fill raises is fill above the rescaled ground, alluvium like the fill of conditioning's basins.
        float[] alluvium = st.alluvium;
        while (size > 0) {
            int c = heapNode[0];
            float zc = heapKey[0];
            size = pop(heapNode, heapKey, size);
            int cx = c % w;
            int cz = c / w;
            for (int k = 0; k < 8; k++) {
                int xx = cx + Lattice.DX[k];
                int zz = cz + Lattice.DZ[k];
                if (xx < 0 || zz < 0 || xx >= w || zz >= rows) continue;
                int j = zz * w + xx;
                if (seen[j] != 0 || !st.active(j)) continue;
                seen[j] = 1;
                if (!(z[j] > zc)) {
                    float before = z[j];
                    z[j] = Math.nextUp(zc);
                    if (alluvium != null && (st.flags[j] & NodeFlags.LAKE) == 0) alluvium[j] += (float) ((double) z[j] - before);
                    touched[j] = true;
                    raised++;
                }
                size = push(heapNode, heapKey, size, j, z[j]);
            }
        }
        return raised;
    }

    /**
     * Forcing B, additive form: re-floods the lakes whose outflow stands above their level ({@link LakeEvolution#relevel}), at the end of every
     * step (the rescale, its pit fill and the step's repair, which re-grades the epsilon chains the pit fill flattened, all
     * lift outlets) and after a rescale that follows the last step. A raised lake surface can leave an inflow a few ulps
     * below it: the pit fill runs again when a lake was re-flooded. Returns the number of re-flooded lakes.
     */
    static int relevel(ErosionState st, ErosionParameters p, LakeEvolution lakes, RowParallel parallel, boolean[] touched,
                               Result result) {
        return relevel(st, p, lakes, parallel, touched, result, null);
    }

    private static int relevel(ErosionState st, ErosionParameters p, LakeEvolution lakes, RowParallel parallel, boolean[] touched,
                                Result result, boolean[] footprint) {
        int relevels = lakes.relevel(st, footprint);
        result.upliftLakeNodesDropped += lakes.lastDropped;
        result.upliftRelevelNoOps += lakes.lastNoOps;
        if (relevels > 0 || lakes.lastDropped > 0) result.upliftPitFixes += unpit(st, p, parallel, touched, footprint);
        return relevels;
    }

    /** 5e step report: receivers that differ from the step before (0 at the first step), then the copy for the next. */
    private static int receiversChanged(FlowRouting routing, int[] previous, boolean first) {
        int changed = 0;
        int[] recv = routing.receiver;
        for (int i = 0; i < recv.length; i++) {
            if (!first && recv[i] != previous[i]) changed++;
            previous[i] = recv[i];
        }
        return changed;
    }

    /** 5e step report: the largest change of z over active nodes since the copy. */
    private static double largestChange(ErosionState st, float[] previous) {
        double largest = 0.0;
        float[] z = st.z;
        for (int i = 0; i < z.length; i++) {
            if (st.active(i)) largest = Math.max(largest, Math.abs((double) z[i] - previous[i]));
        }
        return largest;
    }

    private static int push(int[] node, float[] key, int size, int i, float k) {
        int c = size++;
        while (c > 0) {
            int q = (c - 1) >> 1;
            if (key[q] < k || (key[q] == k && node[q] < i)) break;
            node[c] = node[q];
            key[c] = key[q];
            c = q;
        }
        node[c] = i;
        key[c] = k;
        return size;
    }

    private static int pop(int[] node, float[] key, int size) {
        size--;
        int last = node[size];
        float lk = key[size];
        int c = 0;
        while (true) {
            int l = 2 * c + 1;
            if (l >= size) break;
            int r = l + 1;
            int m = r < size && (key[r] < key[l] || (key[r] == key[l] && node[r] < node[l])) ? r : l;
            if (lk < key[m] || (lk == key[m] && last < node[m])) break;
            node[c] = node[m];
            key[c] = key[m];
            c = m;
        }
        node[c] = last;
        key[c] = lk;
        return size;
    }

    /** Forcing B: marks the active nodes of rows [a, b) whose height differs from their current base (the valley zone). */
    private static void markTouched(ErosionState st, boolean[] touched, int rowFrom, int rowTo) {
        int w = st.lattice.width;
        float[] z = st.z;
        float[] z0 = st.z0;
        for (int i = rowFrom * w, e = rowTo * w; i < e; i++) {
            if (!touched[i] && st.active(i) && Float.floatToRawIntBits(z[i]) != Float.floatToRawIntBits(z0[i])) touched[i] = true;
        }
    }

    /**
     * Forcing B: the lake rules judge depressions by RTF's depths, so the parameters that are depths (lakeMinDepth,
     * tarnMinDepth, breachMaxDepth, lakeDrainMax) are scaled with the relief; scale 1 returns p itself.
     */
    static ErosionParameters lakeParams(ErosionParameters p, double s) {
        if (s == 1.0) return p;
        return p.toBuilder().set("lakeMinDepth", Double.toString(p.lakeMinDepth * s)).set("tarnMinDepth", Double.toString(p.tarnMinDepth * s))
            .set("breachMaxDepth", Double.toString(p.breachMaxDepth * s)).set("lakeDrainMax", Double.toString(p.lakeDrainMax * s)).build();
    }

    /** Forcing B: the share of RTF's height above sea at the start of step k (k = upliftSteps and later: 1). */
    static double scaleAt(ErosionParameters p, int step) {
        if (step >= p.upliftSteps) return 1.0;
        return p.upliftFactor + (1.0 - p.upliftFactor) * step / p.upliftSteps;
    }

    /** Both the rescale and the capture preview use this formula for changed nodes. */
    static float rescaledHeight(float z, float previousBase, float nextBase, double sea, double ratio, boolean additive) {
        return additive ? (float) ((double) z + ((double) nextBase - previousBase))
                        : (float) (sea + ratio * ((double) z - sea));
    }

    /** RTF's height scaled about sea level by s; s = 1 returns RTF's value itself. */
    static float baseAt(float rtf, double sea, double s) {
        return s == 1.0 ? rtf : (float) (sea + s * ((double) rtf - sea));
    }

    /**
     * Forcing B, the relief grows from scale {@code from} to {@code to}: the base of every active node moves to its new
     * value (sea + scale x (RTF - sea), RTF's own at scale 1); a node no process has changed (z equal to its base, bit for
     * bit, and never changed) stays on it. Every other node: scaled form (default), its height above sea, the lake levels
     * and the incision floors are scaled by to / from, which keeps every order of heights (an erosion correction grows by
     * the same factor); additive form, it rises by its own base's rise, so its correction is kept, a lake level rises with
     * its outlet and an incision floor with its node, and uplift that differs along a link can dam a channel. Pits either
     * form leaves (rounding; damming) are filled by {@link #unpit}; lakes whose sill ends a step above their level are
     * re-flooded at it ({@link #relevel}).
     */
    static double rescale(ErosionState st, ErosionParameters p, float[] rtf, float[] outletRtf, boolean[] touched, double from, double to,
                                  Result result) {
        if (to == from) return from;
        double sea = st.seaLevel;
        double r = to / from;
        float[] z = st.z;
        float[] z0 = st.z0;
        FloorRecord floorRecord = st.floorRecord;
        for (int i = 0; i < z.length; i++) {
            if (!st.active(i)) {
                if (!st.wall(i) && outletRtf[i] > sea) z[i] = baseAt(outletRtf[i], sea, to);
                continue;
            }
            float next = baseAt(rtf[i], sea, to);
            if (!touched[i] && Float.floatToRawIntBits(z[i]) == Float.floatToRawIntBits(z0[i])) {
                z[i] = next;
            } else {
                touched[i] = true;
                // Additive: the node rises by its own base's rise (its erosion correction kept). Scaled: its height above
                // sea is scaled with the relief (order-preserving; an erosion correction grows with it).
                z[i] = rescaledHeight(z[i], z0[i], next, sea, r, p.upliftAdditive);
            }
            if (floorRecord != null) floorRecord.rescale(i, p.upliftAdditive, (double) next - z0[i], sea, r);
            z0[i] = next;
        }
        for (int k = 0; k < st.lakeCount; k++) {
            float level = st.lakeLevel[k];
            int o = st.lakeOutlet[k];
            if (Float.isNaN(level)) continue;
            if (!p.upliftAdditive) {
                st.lakeLevel[k] = (float) (sea + r * ((double) level - sea));
                continue;
            }
            if (o < 0) continue;
            float src = st.active(o) ? rtf[o] : (outletRtf[o] > sea ? outletRtf[o] : Float.NaN);
            if (Float.isNaN(src)) continue;
            st.lakeLevel[k] = (float) ((double) level + ((double) baseAt(src, sea, to) - baseAt(src, sea, from)));
        }
        if (st.minElevation != null) {
            float[] floor = st.minElevation;
            for (int i = 0; i < floor.length; i++) {
                if (floor[i] == Float.NEGATIVE_INFINITY || Float.isNaN(floor[i]) || !st.active(i)) continue;
                if (!p.upliftAdditive) {
                    floor[i] = (float) (sea + r * ((double) floor[i] - sea));
                    continue;
                }
                floor[i] = (float) ((double) floor[i] + ((double) baseAt(rtf[i], sea, to) - baseAt(rtf[i], sea, from)));
            }
        }
        if (st.lakeCount > 0) rescaleLakes(st, p, result);
        result.upliftRescales++;
        return to;
    }

    /**
     * 5b, after a rescale moved lake levels and beds: the sediment pass measures the lakes' volumes and caps again, and fill
     * a level now leaves less than lakeFillDepth under water, or over a cap at the new volume, passes on from the outlet.
     */
    static void rescaleLakes(ErosionState st, ErosionParameters p, Result result) {
        st.lakesChanged = true;
        if (st.lakeBedFill != null && st.supply != null) result.sediment.rescaleCutBack += cutBackLakeFill(st, p);
    }

    /**
     * 5b, after a rescale: every lake node keeps at most {@code level - lakeFillDepth - bed} of its fill, the rest set loose
     * at its lake's outlet; then every lake over its cap at its new volume keeps the share cap / fill on each node, the
     * excess set loose at its outlet ({@link SedimentTransport#capLakes}), as after a re-flood. Returns the fill removed.
     */
    static double cutBackLakeFill(ErosionState st, ErosionParameters p) {
        float[] fill = st.lakeBedFill;
        float[] bed = st.bed();
        int n = st.lattice.size;
        int[] nodes = new int[64];
        int count = 0;
        double before = 0.0;
        double after = 0.0;
        for (int i = 0; i < n; i++) {
            int id = st.lakeId[i];
            if (id < 0 || (st.flags[i] & NodeFlags.LAKE) == 0) continue;
            if (count == nodes.length) nodes = java.util.Arrays.copyOf(nodes, count * 2);
            nodes[count++] = i;
            float f = fill[i];
            if (f == 0f) continue;
            before += f;
            float keep = (float) Math.max(0.0, Math.min(f, (double) st.lakeLevel[id] - p.lakeFillDepth - bed[i]));
            if (keep < f) {
                st.supply[SedimentTransport.passOn(st, i)] += f - keep;
                fill[i] = keep;
            }
        }
        if (before == 0.0) return 0.0;
        SedimentTransport.capLakes(st, p, nodes, count);
        for (int q = 0; q < count; q++) after += fill[nodes[q]];
        return before - after;
    }

    /**
     * The last lake update can turn lake nodes into land at their bed with no erosion step after it, while the node below
     * kept incising: a drop beyond any slope limit at the new outlet. Each round applies the threshold hillslope collapse of
     * the incision stage ({@code z <= z_r + Slim d}, downstream first) to the nodes lake updates exposed since the last one,
     * then re-floods the lakes whose rim fell below their level; it stops when a round lowers nothing.
     */
    private static void settle(ErosionState st, ErosionParameters p, LakeEvolution lakes, FlowRouting routing, RowParallel parallel,
                               StageTimer timer, byte[] lakeBefore, Result result, SolveControl control, boolean[] footprint) {
        timer.start("settle");
        int n = st.lattice.size;
        boolean[] exposed = new boolean[n];
        markExposed(st, lakeBefore, exposed, footprint);
        for (int round = 0; round < p.lakeSettleRounds; round++) {
            control.check();
            int lowered = collapse(st, routing, p, exposed, result.sediment);
            if (lowered == 0) break;
            result.settleRounds++;
            result.settleLowered += lowered;
            byte[] before = lakeBits(st);
            result.settleLakeUpdates += lakes.update(st, p, footprint);
            markExposed(st, before, exposed, footprint);
            timer.stop();
            route(st, p, routing, parallel, timer, false);
            timer.start("settle");
        }
        timer.stop();
    }

    private static byte[] lakeBits(ErosionState st) {
        byte[] bits = new byte[st.lattice.size];
        for (int i = 0; i < bits.length; i++) bits[i] = (byte) (st.flags[i] & NodeFlags.LAKE);
        return bits;
    }

    private static void markExposed(ErosionState st, byte[] lakeBefore, boolean[] exposed, boolean[] footprint) {
        for (int i = 0; i < exposed.length; i++) {
            if (lakeBefore[i] != 0 && (st.flags[i] & NodeFlags.LAKE) == 0 && st.active(i)) {
                exposed[i] = true;
                if (footprint != null) footprint[i] = true;
            }
        }
    }

    /** Slope-wall collapse of the marked nodes in stack order (downstream first); returns the number lowered. */
    private static int collapse(ErosionState st, FlowRouting routing, ErosionParameters p, boolean[] marked, SedimentTransport.Report books) {
        float[] z = st.z;
        double[] dist = st.lattice.distance;
        int lowered = 0;
        for (int q = 0; q < routing.stackSize; q++) {
            int i = routing.stack[q];
            if (!marked[i] || (st.flags[i] & NodeFlags.FIXED) != 0) continue;
            int r = routing.receiver[i];
            if (r < 0) continue;
            double d = dist[routing.direction[i]];
            double wall = z[r] + st.slopeLimit(i, r, d, p) * d;
            if (z[i] > wall) {
                float zf = (float) wall;
                if (zf <= z[r]) zf = Math.min(z[i], z[r] + p.epsilon);
                if (zf < z[i]) {
                    double drop = (double) z[i] - zf;
                    z[i] = zf;
                    lowered++;
                    // 5b: what the collapse lowers is set loose where it lies and leaves the layers, as in the incision stage.
                    if (st.supply != null) {
                        st.supply[i] += (float) drop;
                        books.settleCollapse += drop;
                        st.takeAlluvium(i, drop);
                    }
                }
            }
        }
        return lowered;
    }

    static void routeAfterBelt(Result result, ErosionParameters p, HydrologyInput in, boolean pitCheck) {
        try (var parallel = new RowParallel(p.threads, in.threadFactory, in.control)) {
            route(result.state, p, result.routing, parallel, result.timer, false);
        }
        if (pitCheck) result.pits = PitCheck.check(result.state, in.control);
    }

    private static void route(ErosionState st, ErosionParameters p, FlowRouting routing, RowParallel parallel,
                              StageTimer timer, boolean first) {
        route(st, p, routing, parallel, timer, first, 1.0);
    }

    private static void route(ErosionState st, ErosionParameters p, FlowRouting routing, RowParallel parallel,
                              StageTimer timer, boolean first, double rainMultiplier) {
        timer.start("receivers");
        float[] previous = first ? null : routing.area;
        parallel.forRows(st.lattice.height, (a, b) -> routing.computeReceivers(st, p, previous, a, b));
        timer.start("stack");
        routing.buildStack(st, parallel);
        timer.start("area");
        routing.accumulateArea(st, parallel, rainMultiplier);
        timer.stop();
        int inStack = routing.stackSize - routing.outletCount;
        if (inStack != st.activeCount) {
            throw new IllegalStateException("stack holds " + inStack + " active nodes of " + st.activeCount);
        }
    }
}
