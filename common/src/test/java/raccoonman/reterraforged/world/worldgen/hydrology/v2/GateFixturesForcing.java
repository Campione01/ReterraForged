package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import java.util.Map;

/**
 * Forcing B fixtures added after the forcing review of prod-r5ag (coordinator 2026-11-19, prod-r5ah): each rule of the
 * additive rescale and of the lake rules under a scaled relief gets a line that names it. Called from GateFixtures.main.
 */
final class GateFixturesForcing {
    private GateFixturesForcing() {
    }

    static void report(String name, boolean ok, String detail) {
        GateFixtures.report(name, ok, detail);
    }

    static ErosionParameters additive() {
        return ErosionParameters.builder().set("upliftFactor", "0.85").set("upliftSteps", "20").set("upliftAdditive", "true").build();
    }

    static void run(SyntheticIsland island) {
        rescaleByHand();
        lakeParamsScaled();
        thresholdsInTheSolve();
        coreKindsUnderB();
        exitIntoBase();
        otherLakeAsSill();
        lakeNodeAboveLevel();
        pitScanEqual();
        checkThreeAndThreeB(island);
        nearestChannelBound();
        heldAtLevel();
        hairpinLegAcross();
        beyondBankZone();
        noOpRelevel();
        lakePiecesGate();
    }

    /**
     * The additive rescale by hand (ErosionSolver.rescale, 0.85 -> 0.9): a lake on a land outlet rises by that outlet's base
     * rise; a lake on a base outlet above sea by that node's rise; a lake on a sea outlet (below sea, RTF's ocean floor) keeps
     * its level; an incision floor rises by its node's base rise; a base outlet above sea moves to its new scaled height.
     */
    static void rescaleByHand() {
        int w = 12;
        Lattice lat = new Lattice(w, 5, 12.0);
        float[] z0 = new float[lat.size];
        byte[] land = new byte[lat.size];
        float[] k = new float[lat.size];
        float[] rain = new float[lat.size];
        Arrays.fill(k, 1f);
        Arrays.fill(rain, 1f);
        Arrays.fill(z0, 40f);
        for (int x = 1; x < w - 1; x++) {
            land[2 * w + x] = 1;
            z0[2 * w + x] = 100f + 7f * x;
        }
        int baseAbove = w + 5;
        z0[baseAbove] = 90f;
        int sea = 4 * w + 3;
        ErosionState st = new ErosionState(lat, z0, land, k, rain, 63.0);
        ErosionParameters p = additive();
        float[] rtf = st.z0.clone();
        float[] outletRtf = st.z.clone();
        double from = 0.85;
        double to = 0.9;
        for (int i = 0; i < lat.size; i++) {
            if (st.active(i)) {
                st.z0[i] = ErosionSolver.baseAt(rtf[i], 63.0, from);
                st.z[i] = st.z0[i];
            } else if (!st.wall(i) && outletRtf[i] > 63.0) {
                st.z[i] = ErosionSolver.baseAt(outletRtf[i], 63.0, from);
            }
        }
        int landOutlet = 2 * w + 6;
        int l0 = st.addLake(150f, landOutlet);
        int l1 = st.addLake(120f, baseAbove);
        int l2 = st.addLake(70f, sea);
        int floorNode = 2 * w + 8;
        st.minElevation = new SparseColumn(lat.size, Float.NEGATIVE_INFINITY);
        st.minElevation.set(floorNode, 140f);
        boolean[] touched = new boolean[lat.size];
        ErosionSolver.rescale(st, p, rtf, outletRtf, touched, from, to, new ErosionSolver.Result());
        float want0 = (float) (150.0 + ((double) ErosionSolver.baseAt(rtf[landOutlet], 63.0, to) - ErosionSolver.baseAt(rtf[landOutlet], 63.0, from)));
        float want1 = (float) (120.0 + ((double) ErosionSolver.baseAt(outletRtf[baseAbove], 63.0, to) - ErosionSolver.baseAt(outletRtf[baseAbove], 63.0, from)));
        float wantFloor = (float) (140.0 + ((double) ErosionSolver.baseAt(rtf[floorNode], 63.0, to) - ErosionSolver.baseAt(rtf[floorNode], 63.0, from)));
        float wantBase = ErosionSolver.baseAt(outletRtf[baseAbove], 63.0, to);
        report("forcing B rescale by hand: a lake's level rises by its outlet's base rise (land outlet; base outlet above sea), a lake on a sea outlet keeps its level",
            st.lakeLevel[l0] == want0 && want0 > 150f && st.lakeLevel[l1] == want1 && want1 > 120f && st.lakeLevel[l2] == 70f,
            "land outlet " + st.lakeLevel[l0] + " (want " + want0 + "), base outlet " + st.lakeLevel[l1] + " (want " + want1 + "), sea outlet "
                + st.lakeLevel[l2] + " (want 70)");
        report("forcing B rescale by hand: an incision floor rises by its node's base rise",
            st.minElevation.get(floorNode) == wantFloor && wantFloor > 140f, st.minElevation.get(floorNode) + " (want " + wantFloor + ")");
        report("forcing B rescale by hand: a base outlet above sea moves to its RTF height scaled to the new relief",
            st.z[baseAbove] == wantBase && st.z[sea] == 63f, st.z[baseAbove] + " (want " + wantBase + "), sea outlet " + st.z[sea]);
    }

    /** The lake rules see RTF's depths: lakeParams scales lakeMinDepth, tarnMinDepth, breachMaxDepth and lakeDrainMax, and returns p at scale 1. */
    static void lakeParamsScaled() {
        ErosionParameters p = ErosionParameters.builder().build();
        ErosionParameters q = ErosionSolver.lakeParams(p, 0.85);
        boolean ok = q.lakeMinDepth == p.lakeMinDepth * 0.85 && q.tarnMinDepth == p.tarnMinDepth * 0.85 && q.breachMaxDepth == p.breachMaxDepth * 0.85
            && q.lakeDrainMax == p.lakeDrainMax * 0.85 && ErosionSolver.lakeParams(p, 1.0) == p && q.lakeMinArea == p.lakeMinArea;
        report("forcing B lake rules: lakeMinDepth, tarnMinDepth, breachMaxDepth and lakeDrainMax scaled with the relief (0.85), area thresholds not; scale 1 is p itself",
            ok, "lakeMinDepth " + q.lakeMinDepth + ", tarnMinDepth " + q.tarnMinDepth + ", breachMaxDepth " + q.breachMaxDepth + ", lakeDrainMax " + q.lakeDrainMax);
    }

    /** A tarn on a river: the lake whose outlet the river cuts and the solve re-floods (hand-made, the probe's terrain). */
    static ErosionState riverTarn(float depth, float wet, float fall) {
        int w = 34;
        int h = 7;
        Lattice lat = new Lattice(w, h, 12.0);
        float[] z0 = new float[lat.size];
        byte[] land = new byte[lat.size];
        float[] k = new float[lat.size];
        float[] rain = new float[lat.size];
        Arrays.fill(k, 1f);
        Arrays.fill(rain, wet);
        for (int z = 0; z < h; z++) {
            for (int x = 0; x < w; x++) {
                int i = z * w + x;
                float m;
                if (x < 10) m = 300f - 4f * x;
                else if (x < 16) m = 262f - depth;
                else if (x == 16) m = 262f;
                else m = 262f - fall * (x - 16);
                z0[i] = m + 30f * Math.abs(z - 3);
                land[i] = (byte) (x > 0 && x < w - 1 && z > 0 && z < h - 1 ? 1 : 0);
            }
        }
        z0[3 * w + w - 1] = 40f;
        return new ErosionState(lat, z0, land, k, rain, 63.0);
    }

    /**
     * The lake rules judge the scaled relief by RTF's depths, at conditioning and at every lake update: a tarn of RTF depth
     * 21.5 (tarnMinDepth 20) on a river that lowers its outlet slowly (strength 0.02, rain 4), so it is re-flooded at every
     * lake update, three of them before the relief is back (scales 0.88 to 0.955: depth about 19, tarn threshold about 17.6).
     * Under forcing B it is a lake after conditioning and stays one to the end, as under A.
     */
    static void thresholdsInTheSolve() {
        int[] nodes = new int[2];
        int[] conditioned = new int[2];
        int[] updates = new int[2];
        for (int c = 0; c < 2; c++) {
            ErosionParameters.Builder pb = ErosionParameters.builder().set("breachMaxDepth", "5").set("strength", "0.02");
            if (c == 1) pb.set("upliftFactor", "0.85").set("upliftSteps", "20").set("upliftAdditive", "true");
            ErosionState st = riverTarn(21.5f, 4f, 2f);
            ErosionSolver.Result r = ErosionSolver.run(st, pb.build(), null);
            for (byte f : st.flags) if ((f & NodeFlags.LAKE) != 0) nodes[c]++;
            conditioned[c] = r.conditioning.lakes;
            updates[c] = r.lakeUpdates;
        }
        report("forcing B lake rules in the solve: a tarn of RTF depth 21.5 is a lake after conditioning and after every re-flood (scaled thresholds), as under A",
            conditioned[1] == 1 && nodes[1] == 6 && updates[1] >= 4 && conditioned[0] == 1 && nodes[0] == 6,
            "A: conditioning lakes " + conditioned[0] + ", re-floods " + updates[0] + ", lake nodes " + nodes[0] + "; B: " + conditioned[1] + ", "
                + updates[1] + ", " + nodes[1]);
    }

    /**
     * Core 4.1 kinds under forcing B (OWNED_DIVIDE): owned land between foreign land (base 90, above sea), an unowned strip
     * partly above sea and the owned lattice edge. Every base node ends where forcing A leaves it (its start height: the
     * rescale after the last step brings base outlets above sea back to RTF's); 1 thread = 3 threads.
     */
    static void coreKindsUnderB() {
        HydrologySolver.Detailed a = coreKinds(1, false);
        HydrologySolver.Detailed b1 = coreKinds(1, true);
        HydrologySolver.Detailed b3 = coreKinds(3, true);
        int moved = 0;
        int aboveSea = 0;
        for (int i = 0; i < a.state.lattice.size; i++) {
            if (a.state.active(i) || a.state.wall(i)) continue;
            if (a.state.z[i] > 63f) aboveSea++;
            if (Float.floatToRawIntBits(a.state.z[i]) != Float.floatToRawIntBits(b1.state.z[i])) moved++;
        }
        report("forcing B with the core 4.1 kinds (foreign, unowned, edge band): every base node ends at its start height, 1 thread = 3 threads",
            moved == 0 && aboveSea > 0 && b1.result.contentHash.equals(b3.result.contentHash) && !a.result.contentHash.equals(b1.result.contentHash),
            aboveSea + " base nodes above sea, " + moved + " away from their start; 3 threads " + b1.result.contentHash.equals(b3.result.contentHash));
    }

    static HydrologySolver.Detailed coreKinds(int threads, boolean forcingB) {
        int w = 40;
        int h = 28;
        int n = w * h;
        float[] base = new float[n];
        byte[] kind = new byte[n];
        byte[] owned = new byte[n];
        float[] rock = new float[n];
        float[] rain = new float[n];
        Arrays.fill(rock, 1f);
        Arrays.fill(rain, 2f);
        for (int z = 0; z < h; z++) {
            for (int x = 0; x < w; x++) {
                int i = z * w + x;
                base[i] = 40f;
                if (x < 2 || z < 2 || x >= w - 2 || z >= h - 2) continue;
                if (x >= 24) {
                    if (x < 28) {
                        kind[i] = HydrologyInput.UNOWNED_LAND;
                        base[i] = z < h / 2 ? 60f + 0.5f * (x - 20) : 64f + 0.5f * (28 - x);
                    }
                    continue;
                }
                if (z < 6) {
                    kind[i] = HydrologyInput.FOREIGN_LAND;
                    base[i] = 90f + 2f * x;
                    continue;
                }
                kind[i] = HydrologyInput.LAND;
                owned[i] = 1;
                base[i] = 64f + 3f * (24 - x) + 2f * Math.abs(z - 16);
            }
        }
        ErosionParameters.Builder pb = ErosionParameters.builder().set("threads", String.valueOf(threads));
        if (forcingB) pb.set("upliftFactor", "0.85").set("upliftSteps", "20").set("upliftAdditive", "true");
        ChannelNetwork.Parameters np = new ChannelNetwork.Parameters();
        np.areaChannel = GateFixtures.SPACING * GateFixtures.SPACING * 4;
        HydrologyInput in = new HydrologyInput(0.0, 0.0, GateFixtures.SPACING, w, h, GateFixtures.SEA, base, kind, owned, rock, rain, pb.build(), np,
            new ReadParameters(), null, null, HydrologyInput.BoundaryMode.OWNED_DIVIDE);
        return HydrologySolver.solveDetailed(in);
    }

    /** Check 13 counts an exit straight into a base node: a lake node draining into a base node 1 above the level fails it. */
    static void exitIntoBase() {
        int w = 8;
        Lattice lat = new Lattice(w, 3, 12.0);
        float[] z0 = new float[lat.size];
        byte[] land = new byte[lat.size];
        float[] k = new float[lat.size];
        float[] rain = new float[lat.size];
        Arrays.fill(k, 1f);
        Arrays.fill(rain, 1f);
        Arrays.fill(z0, 300f);
        for (int x = 1; x < w - 1; x++) {
            land[w + x] = 1;
            z0[w + x] = 150f;
        }
        z0[w + w - 1] = 101f;
        ErosionState st = new ErosionState(lat, z0, land, k, rain, 63.0);
        int id = st.addLake(100f, w + w - 1);
        for (int x = 1; x < w - 1; x++) {
            int i = w + x;
            st.flags[i] |= NodeFlags.LAKE;
            st.lakeId.set(i, id);
            st.z[i] = 110f - x;
        }
        ErosionSolver.Result r = new ErosionSolver.Result();
        r.state = st;
        try (RowParallel par = new RowParallel(1)) {
            ErosionParameters q = ErosionParameters.builder().set("dither", "0").build();
            FlowRouting fr = new FlowRouting(lat);
            fr.computeReceivers(st, q, null, 0, lat.height);
            fr.buildStack(st, par);
            fr.accumulateArea(st, par);
            r.routing = fr;
        }
        Map<String, Object> m = Checks.lakeExits(r);
        report("check 13 counts an exit straight into a base node: a lake draining into a base node 1 above its level fails",
            Integer.valueOf(1).equals(m.get("lakesAbove")) && Boolean.FALSE.equals(m.get("pass")), String.valueOf(m));
    }

    /**
     * Re-levelling takes another lake's node as sill: lake A (level 170) whose lowest rim node is lake B's node at 170.4
     * (its own land rims at 175) is re-levelled to 170.4 with that node as outlet.
     */
    static void otherLakeAsSill() {
        int w = 14;
        Lattice lat = new Lattice(w, 5, 12.0);
        float[] z0 = new float[lat.size];
        byte[] land = new byte[lat.size];
        float[] k = new float[lat.size];
        float[] rain = new float[lat.size];
        Arrays.fill(k, 1f);
        Arrays.fill(rain, 1f);
        Arrays.fill(z0, 300f);
        for (int z = 1; z < 4; z++) for (int x = 1; x < w - 1; x++) {
            land[z * w + x] = 1;
            z0[z * w + x] = 175f;
        }
        ErosionState st = new ErosionState(lat, z0, land, k, rain, 63.0);
        int a = st.addLake(170f, -1);
        int b = st.addLake(171f, -1);
        for (int x = 2; x <= 5; x++) {
            int i = 2 * w + x;
            st.flags[i] |= NodeFlags.LAKE;
            st.lakeId.set(i, a);
            st.z0[i] = 150f;
            st.z[i] = 170f + 1e-4f * x;
        }
        int bNode = 2 * w + 6;
        for (int x = 6; x <= 9; x++) {
            int i = 2 * w + x;
            st.flags[i] |= NodeFlags.LAKE;
            st.lakeId.set(i, b);
            st.z0[i] = 150f;
            st.z[i] = x == 6 ? 170.4f : 171.5f;
        }
        st.lakeOutlet[a] = 2 * w + 1;
        st.z[2 * w + 1] = 175f;
        int relevelled = new LakeEvolution(lat).relevel(st);
        report("forcing B re-levelling takes another lake's node as sill: the lake is re-levelled to that node's height with it as outlet",
            st.lakeLevel[a] == 170.4f && st.lakeOutlet[a] == bNode && relevelled >= 1,
            "level " + st.lakeLevel[a] + ", outlet " + st.lakeOutlet[a] + " (lake B's node " + bNode + "), re-levelled " + relevelled);
    }

    /**
     * A lake node a rescale lifted above its water leaves the lake at re-levelling (its bed, the ground it had as lake bed):
     * a 6-node lake (level 170) whose node 3 has its bed at 170.3 and its routing surface at 170.6. After relevel the node is
     * land at its bed 170.3 (not its old surface), gate 14 passes,
     * and a second relevel changes nothing (no re-levelling with nothing to repair).
     */
    static void lakeNodeAboveLevel() {
        lakeNodeAboveLevel(GateFixturesForcing::report);
    }

    @FunctionalInterface
    interface CheckReport {
        void report(String name, boolean ok, String detail);
    }

    static void lakeNodeAboveLevel(CheckReport check) {
        int w = 12;
        Lattice lat = new Lattice(w, 5, 12.0);
        float[] z0 = new float[lat.size];
        byte[] land = new byte[lat.size];
        float[] k = new float[lat.size];
        float[] rain = new float[lat.size];
        Arrays.fill(k, 1f);
        Arrays.fill(rain, 1f);
        Arrays.fill(z0, 300f);
        for (int x = 1; x < w - 1; x++) {
            land[2 * w + x] = 1;
            z0[2 * w + x] = x < 8 ? 160f : 180f - x;
        }
        int high = 2 * w + 3;
        z0[high] = 170.3f;
        ErosionState st = new ErosionState(lat, z0, land, k, rain, 63.0);
        int outlet = 2 * w + 8;
        int id = st.addLake(170f, outlet);
        for (int x = 2; x < 8; x++) {
            int i = 2 * w + x;
            st.flags[i] |= NodeFlags.LAKE;
            st.lakeId.set(i, id);
            st.z[i] = Math.max(st.z0[i], 170f + 1e-4f * (8 - x));
        }
        st.flags[outlet] |= NodeFlags.LAKE_OUTLET;
        st.z[outlet] = 170f;
        st.z[high] = 170.6f;
        LakeEvolution lakes = new LakeEvolution(lat);
        int first = lakes.relevel(st);
        int dropped = lakes.lastDropped;
        ErosionSolver.Result r = new ErosionSolver.Result();
        r.state = st;
        Map<String, Object> gate = Checks.lakeBeds(r);
        int second = lakes.relevel(st);
        boolean out = (st.flags[high] & NodeFlags.LAKE) == 0 && st.lakeId.get(high) == -1 && st.z[high] == 170.3f;
        check.report("forcing B: a lake node whose bed a rescale lifted above its level leaves the lake at re-levelling; gate 14 (no lake node above its level) passes; no re-levelling with nothing to repair",
            dropped == 1 && out && Boolean.TRUE.equals(gate.get("pass")) && second == 0 && lakes.lastNoOps == 0,
            "dropped " + dropped + ", out of the lake " + out + ", gate " + gate + ", re-levelled " + first + " then " + second + " (no-ops " + lakes.lastNoOps + ")");
        // A bed a hair above the level: the node leaves the lake below its lake neighbours' surface (a pit), and the solver's
        // re-levelling runs the rounding-pit fill after it, so every node still drains.
        ErosionState hair = new ErosionState(lat, z0, land, k, rain, 63.0);
        hair.z0[high] = Math.nextUp(170f);
        int hid = hair.addLake(170f, outlet);
        for (int x = 2; x < 8; x++) {
            int i = 2 * w + x;
            hair.flags[i] |= NodeFlags.LAKE;
            hair.lakeId.set(i, hid);
            hair.z[i] = Math.max(hair.z0[i], 170f + 1e-4f * (8 - x));
        }
        hair.flags[outlet] |= NodeFlags.LAKE_OUTLET;
        hair.z[outlet] = 170f;
        ErosionParameters hp = ErosionParameters.builder().build();
        hair.initSlopeLimits(hp);
        ErosionSolver.Result hr = new ErosionSolver.Result();
        boolean routes;
        try (RowParallel par = new RowParallel(1)) {
            ErosionSolver.relevel(hair, hp, new LakeEvolution(lat), par, new boolean[lat.size], hr);
            new FlowRouting(lat).computeReceivers(hair, hp, null, 0, lat.height);
            routes = true;
        } catch (IllegalStateException e) {
            routes = false;
        }
        check.report("forcing B: a lake node leaving its lake below its neighbours' surface is given a lower neighbour by the rounding-pit fill (every node drains)",
            hr.upliftLakeNodesDropped == 1 && hr.upliftPitFixes > 0 && routes,
            "dropped " + hr.upliftLakeNodesDropped + ", pit raises " + hr.upliftPitFixes + ", routes " + routes);
        // Gate 14 itself: the same lake with the node kept above its water fails it.
        ErosionState bad = new ErosionState(lat, z0, land, k, rain, 63.0);
        int bid = bad.addLake(170f, outlet);
        for (int x = 2; x < 8; x++) {
            bad.flags[2 * w + x] |= NodeFlags.LAKE;
            bad.lakeId.set(2 * w + x, bid);
        }
        ErosionSolver.Result rb = new ErosionSolver.Result();
        rb.state = bad;
        Map<String, Object> gb = Checks.lakeBeds(rb);
        check.report("gate 14 finds a lake node above its level (bed 0.3 above the water)",
            Long.valueOf(1).equals(gb.get("lakeNodesAbove")) && Boolean.FALSE.equals(gb.get("pass")), String.valueOf(gb));
    }

    /**
     * The rounding-pit fill's scan: a node whose lowest neighbour is only equal to it is a pit (no strictly lower
     * neighbour); the fill raises it and afterwards every active node has a strictly lower neighbour.
     */
    static void pitScanEqual() {
        int w = 8;
        Lattice lat = new Lattice(w, 3, 12.0);
        float[] z0 = new float[lat.size];
        byte[] land = new byte[lat.size];
        float[] k = new float[lat.size];
        float[] rain = new float[lat.size];
        Arrays.fill(k, 1f);
        Arrays.fill(rain, 1f);
        Arrays.fill(z0, 300f);
        for (int x = 1; x < w - 1; x++) {
            land[w + x] = 1;
            z0[w + x] = 200f - 10f * x;
        }
        z0[w + w - 1] = 100f;
        ErosionState st = new ErosionState(lat, z0, land, k, rain, 63.0);
        st.z[w + 3] = st.z[w + 4];
        boolean[] touched = new boolean[lat.size];
        long raised;
        try (RowParallel par = new RowParallel(1)) {
            raised = ErosionSolver.unpit(st, ErosionParameters.builder().build(), par, touched);
        }
        int pits = 0;
        for (int i = 0; i < lat.size; i++) {
            if (!st.active(i)) continue;
            boolean lower = false;
            for (int q = 0; q < 8; q++) lower |= st.z[i + lat.offset[q]] < st.z[i];
            if (!lower) pits++;
        }
        report("forcing B's rounding-pit fill: a node whose lowest neighbour is only equal is found and raised; no pit left",
            raised > 0 && pits == 0 && touched[w + 4] || raised > 0 && pits == 0 && touched[w + 3], "raised " + raised + ", pits after " + pits);
    }

    /**
     * Check 3 (information) keeps the floors and the breach cuts that gate 3b leaves out: on the fixture island under forcing B
     * check 3's nodes = 3b's nodes + its floor nodes + its breached nodes; 3b reports the floor share (floors / (nodes + floors)).
     */
    static void checkThreeAndThreeB(SyntheticIsland island) {
        HydrologyInput in = GateFixtures.input(island, 1, false, null, null);
        ErosionParameters.Builder b = in.erosion.toBuilder().set("upliftFactor", "0.85").set("upliftSteps", "20").set("upliftAdditive", "true");
        HydrologySolver.Detailed d = HydrologySolver.solveDetailed(new HydrologyInput(in.originX, in.originZ, in.spacing, in.width, in.height,
            in.seaLevel, in.baseElevation, in.nodeKind, in.owned, in.erodibility, in.rain, b.build(), in.network, in.read, SolveControl.NONE, null));
        Map<String, Object> s3 = GateFixtures.map(d.result.statistics, "3_slopeArea");
        Map<String, Object> g = GateFixtures.map(d.result.statistics, "3b_slopeAreaWithoutBreachCuts");
        long n3 = ((Number) s3.get("nodes")).longValue();
        long nb = ((Number) g.get("nodes")).longValue();
        long fl = ((Number) g.get("floorNodes")).longValue();
        long br = ((Number) g.get("breachedNodes")).longValue();
        double share = ((Number) g.get("floorShare")).doubleValue();
        report("check 3 keeps the floors and breach cuts gate 3b leaves out (B on the fixture island: check 3 = 3b + floors + breached); 3b reports the floor share",
            n3 == nb + fl + br && fl > 0 && Math.abs(share - fl / (double) (nb + fl)) < 1e-12,
            "check 3 " + n3 + ", 3b " + nb + ", floors " + fl + ", breached " + br + ", floor share " + share);
        Map<String, Object> pieces = GateFixtures.map(d.result.statistics, "15_lakePieces");
        report("gate 15 (no lake in two pieces, no lake with a level but no nodes) on the fixture island under forcing B",
            GateFixtures.passFlag(d.result.statistics, "15_lakePieces") && ((Number) pieces.get("lakesWithLevel")).intValue() > 0, String.valueOf(pieces));
        Map<String, Object> beds = GateFixtures.map(d.result.statistics, "14_lakeBeds");
        report("gate 14 (no lake node above its level) on the fixture island under forcing B; no re-levelling with nothing to repair",
            GateFixtures.passFlag(d.result.statistics, "14_lakeBeds") && d.solve.upliftRelevelNoOps == 0, String.valueOf(beds));
    }

    /**
     * D65 under forcing B (owner 6777-6783, 9652-9665): a dry block beside a reach falling 3 per block (faster than leveeSlope)
     * just below a tributary's junction takes the tributary's bank floor (the highest); the floor's bound must keep the
     * reach's own protection (its points along or beyond the block's projection bound it no lower than the reach's level
     * there). No dry block within 2 blocks of the reach (its nearest channel) stands more than 1 below that level, the gate's
     * measure (b).
     */
    static void nearestChannelBound() {
        int[] r = nearestChannelCount();
        report("forcing B read, D65: beside a steep reach whose blocks take a tributary's bank floor, no dry block within 2 blocks of the reach (its nearest channel) stands more than 1 below the reach's level at its projection",
            r[0] > 40 && r[1] == 0, r[1] + " of " + r[0] + " blocks more than 1 below, deepest " + (r[2] / 100.0));
    }

    static GateFixtures.Drawn drawn() {
        return new GateFixtures.Drawn();
    }

    /**
     * D65, the upper side (FD-7): beside the steep reach of nearestChannelBound, beyond the tributary's grade (x 121 to 150),
     * the blocks the nearest channel's bound holds (z 507, not ring blocks) end at the reach's level at their projection, not
     * above it (the bound is the level, not level + freeboard).
     */
    static void heldAtLevel() {
        GateFixtures.Drawn[] s = { drawn().at(100, 500, 260, 11).to(160, 500, 80, 11, 3).to(400, 500, 70, 11, 3),
            drawn().at(112, 545, 236, 6).to(112, 500, 224, 6, 3) };
        int n = 0;
        int off = 0;
        double worst = 0.0;
        for (double[] r : readBlocks(s, 121, 150, 507, 507)) {
            if (r[4] != 0 || r[5] > 2.0 || r[6] != 0) continue;
            n++;
            double d = Math.abs(r[2] - r[3]);
            if (d > 1e-3) off++;
            worst = Math.max(worst, d);
        }
        report("forcing B read, D65 upper side: the blocks the nearest channel's bound holds end at the reach's level at their projection, not above it",
            n >= 25 && off == 0, off + " of " + n + " blocks off the level, largest |height - level| " + worst);
    }

    /**
     * The bound comes only from the nearest channel's points along or beyond the block's projection (FD-5): the same reach
     * drawn as a hairpin, its lower leg 20 blocks south at level 70 to 74, the tributary's floor over the blocks between the
     * legs. The leg across the block does not hold it at the upper leg's level (as the floor's own stream does not, D67):
     * every block between the legs (x 117 to 130, z 507 to 509) whose nearest channel is the upper leg stands more than 1
     * below that leg's level at its projection; held at that level it would stand 100 above the lower leg's water 6 to 8
     * blocks away.
     */
    static void hairpinLegAcross() {
        GateFixtures.Drawn[] s = { drawn().at(100, 500, 260, 11).to(160, 500, 80, 11, 3).to(200, 500, 75, 11, 3).to(200, 520, 74, 11, 3)
            .to(100, 520, 70, 11, 3), drawn().at(112, 545, 236, 6).to(112, 500, 224, 6, 3) };
        int n = 0;
        int held = 0;
        double closest = Double.POSITIVE_INFINITY;
        for (double[] r : readBlocks(s, 117, 130, 507, 509)) {
            if (r[4] != 0 || r[6] != 0 || r[1] > 512) continue;
            n++;
            if (r[2] >= r[3] - 1.0) held++;
            closest = Math.min(closest, r[3] - r[2]);
        }
        report("forcing B read, D65: the nearest channel's leg across the block (a hairpin) does not hold the block at the near leg's level",
            n >= 30 && held == 0, held + " of " + n + " blocks between the legs within 1 of the near leg's level (closest " + closest + " below)");
    }

    /**
     * The bound acts within the nearest channel's bank zone only, as the floor's own stream's does (FD-6): a higher stream
     * 30 blocks north of the steep reach gives the bank floor 8.5 to 9.5 blocks from the reach's edge (beyond its bank zone
     * of 8.25); there every block stands more than 1 below the reach's level at its projection, as with the reach's own
     * floor alone.
     */
    static void beyondBankZone() {
        GateFixtures.Drawn reach = drawn().at(100, 500, 260, 11).to(160, 500, 80, 11, 3).to(400, 500, 70, 11, 3);
        GateFixtures.Drawn[] two = { reach, drawn().at(100, 530, 275, 6).to(160, 530, 95, 6, 3).to(400, 530, 85, 6, 3) };
        GateFixtures.Drawn[] one = { drawn().at(100, 500, 260, 11).to(160, 500, 80, 11, 3).to(400, 500, 70, 11, 3) };
        int n = 0;
        int held = 0;
        double closest = Double.POSITIVE_INFINITY;
        for (double[] r : readBlocks(two, 114, 150, 514, 515)) {
            if (r[4] != 0) continue;
            n++;
            if (r[2] >= r[3] - 1.0) held++;
            closest = Math.min(closest, r[3] - r[2]);
        }
        double ownClosest = Double.POSITIVE_INFINITY;
        for (double[] r : readBlocks(one, 114, 150, 514, 515)) if (r[4] == 0) ownClosest = Math.min(ownClosest, r[3] - r[2]);
        report("forcing B read, D65: beyond the nearest channel's bank zone its level does not hold the floor (as for the floor's own stream)",
            n >= 60 && held == 0 && ownClosest > 1.0, held + " of " + n + " blocks within 1 of the reach's level (closest " + closest
                + " below; with the reach's own floor alone " + ownClosest + ")");
    }

    /**
     * The no-op counter (FD-9): a lake 39 nodes long at level 1000 whose surface is laid from its sill at the east end (each
     * node the next float above the one before, so the west end stands 38 ulps, about 0.0023, above the level) and a rim
     * node beside its west end at 1000.0015, above level + RISE and below the lake node next to it: relevel finds the lake
     * (an outflow over the side) and lays exactly the same level, outlet and surface: one re-levelling, counted as a no-op.
     */
    static void noOpRelevel() {
        int w = 46;
        Lattice lat = new Lattice(w, 5, 12.0);
        float[] z0 = new float[lat.size];
        byte[] land = new byte[lat.size];
        float[] k = new float[lat.size];
        float[] rain = new float[lat.size];
        Arrays.fill(k, 1f);
        Arrays.fill(rain, 1f);
        Arrays.fill(z0, 1100f);
        for (int x = 1; x < w - 1; x++) land[2 * w + x] = 1;
        for (int x = 2; x <= 40; x++) z0[2 * w + x] = 950f;
        int sill = 2 * w + 41;
        z0[sill] = 1000f;
        for (int x = 42; x < w; x++) z0[2 * w + x] = 990f - x;
        z0[w + 3] = 1000.0015f;
        ErosionState st = new ErosionState(lat, z0, land, k, rain, 63.0);
        int id = st.addLake(1000f, sill);
        st.flags[sill] |= NodeFlags.LAKE_OUTLET;
        float v = 1000f;
        for (int x = 40; x >= 2; x--) {
            int i = 2 * w + x;
            v = Math.nextUp(v);
            st.flags[i] |= NodeFlags.LAKE;
            st.lakeId.set(i, id);
            st.z[i] = v;
        }
        float[] before = st.z.clone();
        LakeEvolution lakes = new LakeEvolution(lat);
        int relevelled = lakes.relevel(st);
        boolean same = true;
        for (int i = 0; i < before.length; i++) same &= Float.floatToRawIntBits(before[i]) == Float.floatToRawIntBits(st.z[i]);
        report("forcing B re-levelling: a re-levelling that lays the same level, outlet and surface is counted as a no-op",
            relevelled == 1 && lakes.lastNoOps == 1 && same && st.lakeLevel[id] == 1000f && st.lakeOutlet[id] == sill,
            "re-levelled " + relevelled + ", no-ops " + lakes.lastNoOps + ", surface unchanged " + same);
    }

    /** Gate 15 on hand-made lakes: two pieces of one lake fail it, a lake with a level but no nodes fails it, one piece passes. */
    static void lakePiecesGate() {
        String[] names = { "two pieces", "no nodes", "one piece" };
        boolean[] pass = new boolean[3];
        String detail = "";
        for (int c = 0; c < 3; c++) {
            int w = 12;
            Lattice lat = new Lattice(w, 5, 12.0);
            float[] z0 = new float[lat.size];
            byte[] land = new byte[lat.size];
            float[] k = new float[lat.size];
            float[] rain = new float[lat.size];
            Arrays.fill(k, 1f);
            Arrays.fill(rain, 1f);
            Arrays.fill(z0, 300f);
            for (int x = 1; x < w - 1; x++) {
                land[2 * w + x] = 1;
                z0[2 * w + x] = 140f;
            }
            ErosionState st = new ErosionState(lat, z0, land, k, rain, 63.0);
            int id = st.addLake(150f, 2 * w + 9);
            for (int x = 2; x <= 7; x++) {
                if (c == 0 && (x == 4 || x == 5)) continue;
                if (c == 1) continue;
                st.flags[2 * w + x] |= NodeFlags.LAKE;
                st.lakeId.set(2 * w + x, id);
            }
            if (c == 1) {
                int other = st.addLake(150f, 2 * w + 9);
                for (int x = 2; x <= 7; x++) {
                    st.flags[2 * w + x] |= NodeFlags.LAKE;
                    st.lakeId.set(2 * w + x, other);
                }
            }
            ErosionSolver.Result r = new ErosionSolver.Result();
            r.state = st;
            Map<String, Object> m = Checks.lakePieces(r);
            pass[c] = Boolean.TRUE.equals(m.get("pass"));
            detail += names[c] + " " + m + "; ";
        }
        report("gate 15 finds a lake in two pieces and a lake with a level but no nodes; a lake in one piece passes",
            !pass[0] && !pass[1] && pass[2], detail);
    }

    static int[] nearestChannelCount() {
        return nearestChannelCount(3.0, 12.0);
    }

    /**
     * A reach 11 wide along z = 500 falling {@code fall} per block from x = 100 (260) down to 80, then gently; a tributary 6
     * wide joining it from the north at x = 112 (its end at the reach's level there), {@code rise} higher 45 blocks up. The
     * measured blocks: the reach's north bank, z 506 to 507, x 114 to 150, ground 70.
     */
    static int[] nearestChannelCount(double fall, double rise) {
        StoredForm f = GateFixtures.flatForm(0, null, 0.0, 0f);
        double bottom = 260.0 - fall * 60.0 < 80.0 ? 80.0 : 260.0 - fall * 60.0;
        double xBottom = 100.0 + (260.0 - bottom) / fall;
        GateFixtures.Drawn reach = new GateFixtures.Drawn().at(100, 500, 260, 11).to(xBottom, 500, bottom, 11, 3).to(400, 500, bottom - 10, 11, 3);
        double junction = 260.0 - fall * 12.0;
        GateFixtures.Drawn trib = new GateFixtures.Drawn().at(112, 545, junction + rise, 6).to(112, 500, junction, 6, 3);
        FluvialReader on = new FluvialReader(f.header, f.source(), GateFixtures.drawnVectors(f, reach, trib));
        java.lang.reflect.Method eff;
        try {
            eff = FluvialReader.class.getDeclaredMethod("effectiveLevel", int.class, double.class);
            eff.setAccessible(true);
        } catch (ReflectiveOperationException e) {
            throw new RuntimeException(e);
        }
        ChannelVectors v = on.vectors();
        BlockSample s = new BlockSample();
        int count = 0;
        int bad = 0;
        double worst = 0.0;
        for (int x = 114; x <= 150; x++) {
            for (int z = 506; z <= 507; z++) {
                on.sample(x, z, 70.0, s);
                if (!Double.isNaN(s.water)) continue;
                double best = Double.POSITIVE_INFINITY;
                int bq = -1;
                double bt = 0.0;
                for (int q = 0; q + 1 < v.x.length; q++) {
                    if (v.streamOf(q) != v.streamOf(q + 1) || q + 1 >= v.start[v.streamOf(q) + 1]) continue;
                    double x0 = v.x[q], z0 = v.z[q], ex = v.x[q + 1] - x0, ez = v.z[q + 1] - z0;
                    double len2 = ex * ex + ez * ez;
                    double tt = len2 > 0 ? Math.max(0, Math.min(1, ((x - x0) * ex + (z - z0) * ez) / len2)) : 0;
                    double d = Math.hypot(x0 + tt * ex - x, z0 + tt * ez - z);
                    double w = v.width[q] + tt * (v.width[q + 1] - v.width[q]);
                    double e = Math.max(0, d - Math.max(0.5 * w, f.header.read.minHalfWidth));
                    if (e < best) {
                        best = e;
                        bq = q;
                        bt = tt;
                    }
                }
                // The rule's domain: blocks whose nearest channel is the reach (beside the tributary's end D54's even grade applies).
                if (best > 2.0 || v.streamOf(bq) != 0) continue;
                double level;
                try {
                    level = (Double) eff.invoke(on, bq, bt);
                } catch (ReflectiveOperationException e) {
                    throw new RuntimeException(e);
                }
                count++;
                if (s.height < level - 1.0) bad++;
                worst = Math.max(worst, level - s.height);
            }
        }
        return new int[] { count, bad, (int) Math.round(worst * 100) };
    }

    /**
     * Reader probe for the D65 lines: every dry block of the window x0..x1, z0..z1 over ground 70, with its nearest channel
     * by wetted edge (stream, distance e from the edge) and that channel's effective level at the block's projection:
     * rows {x, z, height, level, stream, e, ring (1 when a 4-neighbour is wetted)}.
     */
    static java.util.List<double[]> readBlocks(GateFixtures.Drawn[] streams, int x0, int x1, int z0, int z1) {
        StoredForm f = GateFixtures.flatForm(0, null, 0.0, 0f);
        FluvialReader on = new FluvialReader(f.header, f.source(), GateFixtures.drawnVectors(f, streams));
        java.lang.reflect.Method eff;
        try {
            eff = FluvialReader.class.getDeclaredMethod("effectiveLevel", int.class, double.class);
            eff.setAccessible(true);
        } catch (ReflectiveOperationException e) {
            throw new RuntimeException(e);
        }
        ChannelVectors v = on.vectors();
        BlockSample s = new BlockSample();
        java.util.List<double[]> rows = new java.util.ArrayList<>();
        for (int x = x0; x <= x1; x++) {
            for (int z = z0; z <= z1; z++) {
                on.sample(x, z, 70.0, s);
                if (!Double.isNaN(s.water)) continue;
                double height = s.height;
                boolean ring = false;
                for (int k = 0; k < 4; k++) {
                    on.sample(x + (k == 0 ? 1 : k == 1 ? -1 : 0), z + (k == 2 ? 1 : k == 3 ? -1 : 0), 70.0, s);
                    if (!Double.isNaN(s.water)) ring = true;
                }
                double best = Double.POSITIVE_INFINITY;
                int bq = -1;
                double bt = 0.0;
                for (int q = 0; q + 1 < v.x.length; q++) {
                    if (q + 1 >= v.start[v.streamOf(q) + 1]) continue;
                    double ax = v.x[q], az = v.z[q], ex = v.x[q + 1] - ax, ez = v.z[q + 1] - az;
                    double len2 = ex * ex + ez * ez;
                    double tt = len2 > 0 ? Math.max(0, Math.min(1, ((x - ax) * ex + (z - az) * ez) / len2)) : 0;
                    double d = Math.hypot(ax + tt * ex - x, az + tt * ez - z);
                    double w = v.width[q] + tt * (v.width[q + 1] - v.width[q]);
                    double e = Math.max(0, d - Math.max(0.5 * w, f.header.read.minHalfWidth));
                    if (e < best) {
                        best = e;
                        bq = q;
                        bt = tt;
                    }
                }
                double level;
                try {
                    level = (Double) eff.invoke(on, bq, bt);
                } catch (ReflectiveOperationException e) {
                    throw new RuntimeException(e);
                }
                rows.add(new double[] { x, z, height, level, v.streamOf(bq), best, ring ? 1 : 0 });
            }
        }
        return rows;
    }
}
