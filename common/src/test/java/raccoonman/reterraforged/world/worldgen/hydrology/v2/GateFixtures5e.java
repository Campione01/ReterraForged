package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;

/**
 * Revision 5e fixtures (river capture, SPEC-V2-REV5E-DESIGN.md section 5). Called from {@link GateFixtures#main}; lines go
 * through {@link GateFixtures#report}. The hand-made terrain is two basins with a low saddle: a victim river along row YV
 * falling east to the east border, a ridge (row YR) with a saddle 1 above the river at each saddle column, and north of it
 * an aggressor valley per saddle falling to the north border.
 */
final class GateFixtures5e {
    static final int W = 40;
    static final int H = 20;
    static final int XS = 20;
    static final int YR = 7;
    static final int YV = 9;
    /** Fixture island under forcing B additive 0.85 with captures (captureBudget 5, captureVictimArea 3e4), any thread count. */
    /** At the chosen setting (D180, D181; victim area ISLAND_AREA): one capture after step 20. */
    static final String PINNED_ISLAND_5E_B85A = "7d4d30f35576fc5429a13b8b1d432188204467953a1bed4616e180daf54f549c";

    /** The victim area of the chosen setting on the fixture island (its rivers are smaller than the islands'). */
    static final String ISLAND_AREA = "30000";

    private GateFixtures5e() {
    }

    static void report(String name, boolean ok, String detail) {
        GateFixtures.report(name, ok, detail);
    }

    static ErosionParameters params(String... overrides) {
        ErosionParameters.Builder b = ErosionParameters.builder().set("captureBudget", "1").set("captureVictimArea", "20000")
            .set("captureHeadArea", "2000").set("captureFromStep", "0");
        for (int q = 0; q + 1 < overrides.length; q += 2) b.set(overrides[q], overrides[q + 1]);
        return b.build();
    }

    static ErosionState saddle(double drop, double slope) {
        return saddles(W, new int[] { XS }, drop, slope);
    }

    /**
     * Width w, saddles at the given columns; each aggressor's top row stands {@code drop} below the river at its saddle and
     * falls {@code slope} per node to the north border, its sides rising 6 per node away from the saddle column.
     */
    static ErosionState saddles(int w, int[] columns, double drop, double slope) {
        return saddles(w, columns, drop, slope, 0.25);
    }

    /** As above with the victim river falling {@code grade} per node to the east. */
    static ErosionState saddles(int w, int[] columns, double drop, double slope, double grade) {
        Lattice lat = new Lattice(w, H, 12.0);
        float[] z0 = new float[lat.size];
        byte[] land = new byte[lat.size];
        float[] k = new float[lat.size];
        float[] rain = new float[lat.size];
        Arrays.fill(k, 1f);
        Arrays.fill(rain, 1f);
        Arrays.fill(land, (byte) 1);
        for (int y = 0; y < H; y++) {
            for (int x = 0; x < w; x++) {
                double zv = 150.0 + grade * (w - 1 - x);
                int near = columns[0];
                for (int c : columns) if (Math.abs(x - c) < Math.abs(x - near)) near = c;
                double top = 150.0 + grade * (w - 1 - near) - drop;
                double h;
                if (y >= YV) h = zv + 2.0 * (y - YV);
                else if (y == YV - 1) h = zv + 0.5;
                else if (y == YR) h = zv + 1.0 + 3.0 * Math.abs(x - near);
                else h = top - slope * (YR - 1 - y) + 6.0 * Math.abs(x - near);
                z0[y * w + x] = (float) h;
            }
        }
        return new ErosionState(lat, z0, land, k, rain, 63.0);
    }

    static FlowRouting route(ErosionState st, ErosionParameters p, RowParallel par) {
        FlowRouting fr = new FlowRouting(st.lattice);
        fr.computeReceivers(st, p, null, 0, st.lattice.height);
        fr.buildStack(st, par);
        fr.accumulateArea(st, par);
        return fr;
    }

    static int outletOf(FlowRouting fr, int i) {
        int u = i;
        while (fr.receiver[u] >= 0) u = fr.receiver[u];
        return u;
    }

    static int at(int x, int y) {
        return y * W + x;
    }

    static String xy(ErosionState st, int i) {
        return (i % st.lattice.width) + "," + (i / st.lattice.width);
    }

    /** One capture step at step index 4 on st (routed first); forcing B's view when rtf is given. */
    static RiverCapture.Report step(ErosionState st, ErosionParameters p, int threads, int allowed, double scale, double next, float[] rtf,
                                    boolean[] touched) {
        try (RowParallel par = new RowParallel(threads)) {
            st.initSlopeLimits(p);
            FlowRouting fr = route(st, p, par);
            RiverCapture.Report r = new RiverCapture.Report();
            new RiverCapture(st.lattice).apply(st, fr, p, 4, scale, next, rtf, rtf, touched, allowed, r, par);
            return r;
        }
    }

    static RiverCapture.Report step(ErosionState st, ErosionParameters p) {
        return step(st, p, 1, 1, 1.0, Double.NaN, null, null);
    }

    static boolean sameBits(float[] a, float[] b) {
        for (int i = 0; i < a.length; i++) if (Float.floatToRawIntBits(a[i]) != Float.floatToRawIntBits(b[i])) return false;
        return true;
    }

    static String counts(RiverCapture.Report r) {
        RiverCapture.StepCount c = r.steps.get(0);
        return "candidates " + c.candidates + ", drop " + c.rejectedDrop + ", incision " + c.rejectedIncision + ", steepness " + c.rejectedSteepness
            + ", floor victims " + c.floorVictims + ", path " + c.rejectedPath
            + ", gates passed " + c.gatesPassed + ", cut " + c.rejectedCut + ", length " + c.rejectedLength + ", examined " + c.examined
            + ", verify " + c.rejectedVerify + "/" + c.rejectedVerifyRescale + ", shared " + c.skippedShared + ", committed " + c.committed;
    }

    static void run(SyntheticIsland island, HydrologySolver.Detailed one) {
        commit();
        noAdvantage();
        steeperVictim();
        floorVictim();
        caps();
        rollback();
        rescaleView();
        lakeRim();
        band();
        threads();
        shared();
        fullSolve();
        budget();
        bandOutlets();
        receiverRule(one);
        parity(island);
        forcingB(island);
        productionWindow();
        budgetGate(island);
        fixRound3(island);
        captureTableFactory();
    }

    private static void captureTableFactory() {
        int latticeNodes = 8;
        RiverCapture.Report committed = new RiverCapture.Report();
        for (int i = 0; i < 3; i++) {
            RiverCapture.Event event = new RiverCapture.Event();
            event.step = i / 2;
            event.capturePoint = i;
            event.head = i + 1;
            event.passVictim = i + 2;
            event.passAggressor = i + 3;
            event.areaMoved = 200123.5 + i;
            event.oldOutlet = i + 4;
            event.newOutlet = i + 5;
            committed.events.add(event);
        }
        StoredForm.CaptureTable original = StoredForm.CaptureTable.of(committed);
        int[][] nodes = captureNodeColumns(original);
        StoredForm.CaptureTable decoded = captureFromColumns(latticeNodes, original.step, nodes, original.areaMoved);
        int[][] decodedNodes = captureNodeColumns(decoded);
        boolean copied = decoded.step != original.step && decoded.areaMoved != original.areaMoved;
        for (int i = 0; i < nodes.length; i++) copied &= decodedNodes[i] != nodes[i];
        boolean equal = Arrays.equals(original.step, decoded.step) && Arrays.equals(original.areaMoved, decoded.areaMoved)
            && Arrays.deepEquals(nodes, decodedNodes);
        report("5e capture factory: eight-column round trip", equal && copied, "rows " + decoded.size() + ", copies " + copied);

        int[][] empty = new int[nodes.length][0];
        report("5e capture factory: empty table refused", captureColumnsRefused(latticeNodes, new int[0], empty, new float[0]), "");
        boolean unequalArea = captureColumnsRefused(latticeNodes, original.step, nodes, Arrays.copyOf(original.areaMoved, 4))
            && captureColumnsRefused(latticeNodes, original.step, nodes, Arrays.copyOf(original.areaMoved, 2));
        report("5e capture factory: unequal area length refused", unequalArea, "");

        boolean unequalNode = true;
        boolean negativeNode = true;
        boolean highNode = true;
        for (int i = 0; i < nodes.length; i++) {
            int[][] invalid = nodes.clone();
            invalid[i] = Arrays.copyOf(nodes[i], 4);
            unequalNode &= captureColumnsRefused(latticeNodes, original.step, invalid, original.areaMoved);
            invalid[i] = Arrays.copyOf(nodes[i], 2);
            unequalNode &= captureColumnsRefused(latticeNodes, original.step, invalid, original.areaMoved);
            invalid[i] = nodes[i].clone();
            invalid[i][2] = -1;
            negativeNode &= captureColumnsRefused(latticeNodes, original.step, invalid, original.areaMoved);
            invalid[i][2] = latticeNodes;
            highNode &= captureColumnsRefused(latticeNodes, original.step, invalid, original.areaMoved);
        }
        report("5e capture factory: unequal node length refused", unequalNode, "each node column");
        report("5e capture factory: negative node refused", negativeNode, "each node column");
        report("5e capture factory: node at lattice size refused", highNode, "each node column");
        report("5e capture factory: step below one refused",
            captureColumnsRefused(latticeNodes, new int[] { 0, 1, 2 }, nodes, original.areaMoved), "");
        report("5e capture factory: decreasing step refused",
            captureColumnsRefused(latticeNodes, new int[] { 1, 3, 2 }, nodes, original.areaMoved), "");

        float[] areas = original.areaMoved.clone();
        boolean finite = true;
        for (float invalid : new float[] { Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY }) {
            areas[2] = invalid;
            finite &= captureColumnsRefused(latticeNodes, original.step, nodes, areas);
        }
        report("5e capture factory: nonfinite area refused", finite, "NaN and both infinities");
        areas[2] = 0f;
        boolean positive = captureColumnsRefused(latticeNodes, original.step, nodes, areas);
        areas[2] = -1f;
        positive &= captureColumnsRefused(latticeNodes, original.step, nodes, areas);
        report("5e capture factory: nonpositive area refused", positive, "zero and negative");
    }

    private static int[][] captureNodeColumns(StoredForm.CaptureTable table) {
        return new int[][] { table.capturePoint, table.aggressorHead, table.passVictim, table.passAggressor,
            table.oldOutlet, table.newOutlet };
    }

    private static StoredForm.CaptureTable captureFromColumns(int latticeNodes, int[] step, int[][] nodes, float[] areas) {
        return StoredForm.CaptureTable.fromColumns(latticeNodes, step, nodes[0], nodes[1], nodes[2], nodes[3], areas, nodes[4], nodes[5]);
    }

    private static boolean captureColumnsRefused(int latticeNodes, int[] step, int[][] nodes, float[] areas) {
        try {
            captureFromColumns(latticeNodes, step, nodes, areas);
            return false;
        } catch (IllegalArgumentException invalid) {
            return true;
        } catch (IndexOutOfBoundsException wrongFailure) {
            return false;
        }
    }

    /**
     * With the advantage (the aggressor's top 6 below the river at the saddle, falling 10 per node): one capture. The
     * event's fields; the capture point's area moves to the aggressor's outlet at the next routing; only the cut nodes
     * change, each marked as corridor; each lowering is set loose at its node and taken from its alluvium first.
     */
    static void commit() {
        ErosionParameters p = params();
        ErosionState st = saddle(6, 10);
        int n = st.lattice.size;
        st.supply = new SparseColumn(n, 0f);
        st.alluvium = new float[n];
        Arrays.fill(st.alluvium, 2f);
        float[] before = st.z.clone();
        float[] areaBefore;
        try (RowParallel par = new RowParallel(1)) {
            st.initSlopeLimits(p);
            areaBefore = route(st, p, par).area.clone();
        }
        RiverCapture.Report r = step(st, p);
        boolean ok = r.events.size() == 1;
        String detail = counts(r);
        if (ok) {
            RiverCapture.Event e = r.events.get(0);
            int c = e.capturePoint;
            ok = c == at(20, 9) && e.head == at(20, 3) && e.passVictim == at(19, 8) && e.passAggressor == at(20, 7)
                && e.areaMoved == areaBefore[c] && e.oldOutlet == at(39, 9) && e.newOutlet == at(20, 0) && e.cutNodes == 2
                && e.deepestCut <= p.captureMaxCut && e.step == 4;
            java.util.Set<Integer> cor = new java.util.HashSet<>();
            for (int u : e.corridor) cor.add(u);
            int wrong = 0;
            for (int i = 0; i < n; i++) {
                boolean changed = Float.floatToRawIntBits(st.z[i]) != Float.floatToRawIntBits(before[i]);
                boolean in = cor.contains(i);
                if (changed != in || (st.corridor[i] != 0) != in) wrong++;
                double lowered = (double) before[i] - st.z[i];
                float supply = in ? (float) lowered : 0f;
                float alluvium = in ? (lowered >= 2.0 ? 0f : (float) (2.0 - lowered)) : 2f;
                if (st.supply.get(i) != supply || st.alluvium[i] != alluvium) wrong++;
            }
            int outlet;
            try (RowParallel par = new RowParallel(1)) {
                outlet = outletOf(route(st, p, par), c);
            }
            ok &= wrong == 0 && outlet == e.newOutlet;
            detail += "; capture point " + xy(st, c) + ", head " + xy(st, e.head) + ", pass " + xy(st, e.passVictim) + "/" + xy(st, e.passAggressor)
                + ", area " + e.areaMoved + ", outlet " + xy(st, e.oldOutlet) + " -> " + xy(st, e.newOutlet) + " (routed: " + xy(st, outlet)
                + "), cut " + e.deepestCut + " over " + e.cutNodes + " nodes, wrong nodes " + wrong;
        }
        report("5e capture, two basins with a low saddle: with the advantage one capture, the victim's upper basin moves to the aggressor's outlet, the event recorded; only the cut nodes change (corridor), their lowering set loose, alluvium first",
            ok, detail);
    }

    /** Without the advantage none: (a) a head not lower (captureHeadArea 100: the head is the pass node); (b) a head lower whose reach does not incise (falling 0.25 per node: S sqrt(A) far below the incision threshold). */
    static void noAdvantage() {
        ErosionState a = saddle(6, 10);
        float[] za = a.z.clone();
        RiverCapture.Report ra = step(a, params("captureHeadArea", "100"));
        ErosionState b = saddle(6, 0.25);
        float[] zb = b.z.clone();
        RiverCapture.Report rb = step(b, params());
        RiverCapture.StepCount ca = ra.steps.get(0);
        RiverCapture.StepCount cb = rb.steps.get(0);
        report("5e capture without the advantage: none (a head not lower; a head lower that does not incise)",
            ra.events.isEmpty() && rb.events.isEmpty() && ca.rejectedDrop > 0 && ca.gatesPassed == 0 && cb.rejectedIncision > 0
                && cb.gatesPassed == 0 && sameBits(a.z, za) && sameBits(b.z, zb) && a.corridor == null && b.corridor == null,
            "(a) " + counts(ra) + "; (b) " + counts(rb));
    }

    /**
     * The repaired steepness gate (D176, D177): an aggressor falling 6 per node (it incises at its head) against a victim river
     * falling 3 per node for 8 nodes east of the saddle (its reach S sqrt(A) about twice the aggressor's, not a floor): no
     * capture, rejected by the steepness rule, though the aggressor's head stands far lower.
     */
    static void steeperVictim() {
        ErosionState base = saddle(6, 6);
        Lattice lat = base.lattice;
        float[] z0 = base.z0.clone();
        for (int y = YV - 1; y < H; y++) {
            for (int x = XS + 1; x < W; x++) z0[y * W + x] -= (float) (3.0 * Math.min(x - XS, 8));
        }
        byte[] land = new byte[lat.size];
        float[] k = new float[lat.size];
        float[] rain = new float[lat.size];
        Arrays.fill(land, (byte) 1);
        Arrays.fill(k, 1f);
        Arrays.fill(rain, 1f);
        ErosionState st = new ErosionState(lat, z0, land, k, rain, 63.0);
        float[] before = st.z.clone();
        RiverCapture.Report r = step(st, params());
        RiverCapture.StepCount c = r.steps.get(0);
        report("5e capture, repaired gate: a victim river steeper over its reach than an incising aggressor (not a floor) is not captured, by the steepness rule",
            r.events.isEmpty() && c.rejectedSteepness > 0 && c.gatesPassed == 0 && c.floorVictims == 0 && sameBits(st.z, before), counts(r));
    }

    /**
     * A floor victim is legitimate (D177): the victim river falls 0.001 per node (reach slope 8e-5, an epsilon floor) beside
     * the incising, 36 blocks lower aggressor of the commit line: one capture, recorded as a floor victim; the steepness term
     * of its score is the aggressor's over the incision threshold, not over the near-zero victim.
     */
    static void floorVictim() {
        ErosionState st = saddles(W, new int[] { XS }, 6, 10, 0.001);
        RiverCapture.Report r = step(st, params());
        boolean ok = r.events.size() == 1 && r.events.get(0).floorVictim && r.steps.get(0).floorVictims > 0
            && r.events.get(0).capturePoint == at(19, 9) && r.events.get(0).score <= 0.55 + 0.30 + 0.15;
        report("5e capture, repaired gate: a victim on an epsilon floor beside an incising, lower aggressor is captured (a floor victim; the score bounded)",
            ok, counts(r) + (r.events.isEmpty() ? "" : "; capture point " + xy(st, r.events.get(0).capturePoint) + ", floor victim " + r.events.get(0).floorVictim + ", score " + r.events.get(0).score + ", ksn victim " + r.events.get(0).ksnVictim
                + ", aggressor " + r.events.get(0).ksnAggressor + ", threshold " + r.events.get(0).ksThreshold));
    }

    /** The cut cap (captureMaxCut below the 5.0 the cut needs) and the length cap (captureMaxLength 24 blocks = 2 nodes): none. */
    static void caps() {
        ErosionState a = saddle(6, 10);
        float[] za = a.z.clone();
        RiverCapture.Report ra = step(a, params("captureMaxCut", "4.9"));
        ErosionState b = saddle(6, 10);
        float[] zb = b.z.clone();
        RiverCapture.Report rb = step(b, params("captureMaxLength", "24"));
        report("5e capture caps: a cut deeper than captureMaxCut and a path longer than captureMaxLength commit nothing",
            ra.events.isEmpty() && ra.steps.get(0).rejectedCut > 0 && rb.events.isEmpty() && sameBits(a.z, za) && sameBits(b.z, zb),
            "(cut 4.9) " + counts(ra) + "; (length 24) " + counts(rb));
    }

    /**
     * A candidate the local verification refuses is rolled back to the bit: the aggressor's nodes beside the saddle column
     * stand 1 lower than the column, so after the cut the pass node drains diagonally past the corridor's next node.
     */
    static void rollback() {
        ErosionState st = saddle(6, 10);
        for (int dx = -1; dx <= 1; dx += 2) {
            int i = at(XS + dx, YR - 1);
            st.z0[i] -= 7f;
            st.z[i] = st.z0[i];
        }
        st.supply = new SparseColumn(st.lattice.size, 0f);
        float[] before = st.z.clone();
        RiverCapture.Report r = step(st, params());
        RiverCapture.StepCount c = r.steps.get(0);
        boolean noSupply = true;
        for (float s : SparseColumns.plain(st.supply)) noSupply &= s == 0f;
        report("5e capture rollback: a candidate whose cut fails the local verification is restored bit for bit, nothing committed or set loose",
            r.events.isEmpty() && c.examined == 1 && c.rejectedVerify == 1 && sameBits(st.z, before) && st.corridor == null && noSupply, counts(r));
    }

    /**
     * Forcing B: the verification also judges the surface the next rescale makes. (a) The pass node's RTF stands 10 above
     * its base, so the rescale to scale 1 would lift it over the capture point: refused, restored bit for bit, the zone
     * marks undone. (b) Every RTF = base: committed, the cut nodes in the zone by record and nothing else.
     */
    static void rescaleView() {
        ErosionState a = saddle(6, 10);
        float[] rtf = a.z0.clone();
        rtf[at(20, 7)] += 10f;
        boolean[] ta = new boolean[a.lattice.size];
        float[] za = a.z.clone();
        RiverCapture.Report ra = step(a, params("upliftAdditive", "true"), 1, 1, 0.9925, 1.0, rtf, ta);
        boolean noneTouched = true;
        for (boolean t : ta) noneTouched &= !t;
        ErosionState b = saddle(6, 10);
        boolean[] tb = new boolean[b.lattice.size];
        RiverCapture.Report rb = step(b, params("upliftAdditive", "true"), 1, 1, 0.9925, 1.0, b.z0.clone(), tb);
        int wrong = 0;
        for (int i = 0; i < tb.length; i++) if (tb[i] != (b.corridor != null && b.corridor[i] != 0)) wrong++;
        // (c) captureMinDrop 50 against the drop of 36: at scale 0.5 it is judged as 25 (the relief is half grown).
        RiverCapture.Report rc = step(saddle(6, 10), params("captureMinDrop", "50"), 1, 1, 0.5, Double.NaN, null, null);
        RiverCapture.Report rd = step(saddle(6, 10), params("captureMinDrop", "50"));
        report("5e capture under forcing B: the verification judges the next rescale's surface too (a pass that would rise over the capture point is refused and restored); a committed corridor is zone by record, nothing else; captureMinDrop scales with the relief",
            ra.events.isEmpty() && ra.steps.get(0).rejectedVerifyRescale == 1 && sameBits(a.z, za) && noneTouched
                && rb.events.size() == 1 && wrong == 0 && rc.events.size() == 1 && rd.events.isEmpty(),
            "(a) " + counts(ra) + "; (b) " + counts(rb) + ", zone marks off the corridor " + wrong + "; (c) scale 0.5: " + counts(rc) + "; scale 1: " + counts(rd));
    }

    /** No cut through a lake rim: (a) two lake nodes beside the pass; (b) an incision floor (a base lake's rim) on the pass node. */
    static void lakeRim() {
        ErosionState a = saddle(6, 10);
        int id = a.addLake(160f, at(23, 8));
        for (int x = 21; x <= 22; x++) {
            a.flags[at(x, 8)] |= NodeFlags.LAKE;
            a.lakeId.set(at(x, 8), id);
        }
        float[] za = a.z.clone();
        RiverCapture.Report ra = step(a, params());
        ErosionState b = saddle(6, 10);
        b.minElevation = new SparseColumn(b.lattice.size, Float.NEGATIVE_INFINITY);
        b.minElevation.set(at(20, 7), 140f);
        float[] zb = b.z.clone();
        RiverCapture.Report rb = step(b, params());
        ErosionState c = saddle(6, 10);
        c.flags[at(20, 9)] |= NodeFlags.LAKE_OUTLET;
        RiverCapture.Report rc = step(c, params());
        report("5e capture never cuts a lake rim (lake nodes beside the corridor) or a node with an incision floor, and never turns a lake outlet",
            ra.events.isEmpty() && rb.events.isEmpty() && rc.events.isEmpty() && sameBits(a.z, za) && sameBits(b.z, zb)
                && ra.steps.get(0).rejectedPath > 0 && rb.steps.get(0).rejectedPath > 0 && rc.steps.get(0).rejectedPath > 0,
            "(rim) " + counts(ra) + "; (floor) " + counts(rb) + "; (outlet as capture point) " + counts(rc));
    }

    /** No capture across a band: (a) the aggressor's outlet is a band base; (b) a band base beside the corridor. */
    static void band() {
        ErosionState a = saddle(6, 10);
        a.bandBase = new boolean[a.lattice.size];
        a.bandBase[at(20, 0)] = true;
        float[] za = a.z.clone();
        RiverCapture.Report ra = step(a, params());
        ErosionState b = saddle(6, 10);
        b.bandBase = new boolean[b.lattice.size];
        int i = at(21, 6);
        b.makeFixedOutlet(i, b.z0[i]);
        b.bandBase[i] = true;
        float[] zb = b.z.clone();
        RiverCapture.Report rb = step(b, params());
        report("5e capture never across a band: no band outlet as aggressor or victim, no corridor beside a band base",
            ra.events.isEmpty() && rb.events.isEmpty() && sameBits(a.z, za) && sameBits(b.z, zb),
            "(band outlet) " + counts(ra) + "; (band beside) " + counts(rb));
    }

    /** 8 threads = 1 thread: the same capture, bit for bit. */
    static void threads() {
        ErosionState a = saddle(6, 10);
        RiverCapture.Report ra = step(a, params(), 1, 1, 1.0, Double.NaN, null, null);
        ErosionState b = saddle(6, 10);
        RiverCapture.Report rb = step(b, params(), 8, 1, 1.0, Double.NaN, null, null);
        boolean same = ra.events.size() == 1 && rb.events.size() == 1 && sameBits(a.z, b.z)
            && Arrays.equals(ra.events.get(0).corridor, rb.events.get(0).corridor);
        report("5e capture: 8 threads = 1 thread (the same corridor, z bit for bit)", same, counts(ra) + " / " + counts(rb));
    }

    /**
     * Two saddles on one victim river (width 60, saddles at 15 and 45), two captures allowed in the step: the second shares
     * the victim's catchment and waits (labels are stale after a commit); the next capture step commits it.
     */
    static void shared() {
        ErosionParameters p = params("captureBudget", "2", "capturesPerStep", "2");
        ErosionState st = saddles(60, new int[] { 15, 45 }, 6, 10);
        RiverCapture.Report r1 = step(st, p, 1, 2, 1.0, Double.NaN, null, null);
        RiverCapture.Report r2 = step(st, p, 1, 2, 1.0, Double.NaN, null, null);
        RiverCapture.StepCount c1 = r1.steps.get(0);
        boolean ok = r1.events.size() == 1 && c1.skippedShared == 1 && r2.events.size() == 1;
        String first = ok ? xy(st, r1.events.get(0).capturePoint) + " (score " + r1.events.get(0).score + ")" : "-";
        String second = ok ? xy(st, r2.events.get(0).capturePoint) + " (score " + r2.events.get(0).score + ")" : "-";
        report("5e capture: candidates by score; a second candidate sharing a catchment with one committed in the same step waits for the next capture step",
            ok && first.startsWith(SHARED_FIRST + " ") && second.startsWith(SHARED_SECOND + " "),
            "first step " + counts(r1) + ", committed " + first + "; second step " + counts(r2) + ", committed " + second);
    }

    /** The shared case's capture points in order (pinned from the first run). */
    static final String SHARED_FIRST = "44,9";
    static final String SHARED_SECOND = "14,9";

    /** The budget in the solve: two saddles, captureBudget 1 commits one capture, 2 commits both. */
    static void budget() {
        ErosionSolver.Result one = ErosionSolver.run(saddles(60, new int[] { 15, 45 }, 6, 10), params("captureBudget", "1"), null);
        ErosionSolver.Result two = ErosionSolver.run(saddles(60, new int[] { 15, 45 }, 6, 10), params("captureBudget", "2"), null);
        StringBuilder steps = new StringBuilder();
        for (RiverCapture.Event e : two.captures.events) steps.append(" ").append(e.step + 1);
        report("5e capture budget: two saddles, captureBudget 1 commits one capture in the run, 2 both",
            one.captures.events.size() == 1 && two.captures.events.size() == 2, "budget 1: " + one.captures.events.size() + ", budget 2: "
                + two.captures.events.size() + " at steps" + steps);
    }

    /**
     * HydrologySolver marks band outlets: on the core 4.1 unowned-land layout (OWNED_DIVIDE) every UNOWNED_LAND node and
     * every node of the lattice edge's frozen band is a band base, no sea node is.
     */
    static void bandOutlets() {
        int w = 40;
        int h = 24;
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
                if (x < 2 || z < 2 || x >= w - 2 || z >= h - 2 || x >= 24) continue;
                if (x < 20) {
                    kind[i] = HydrologyInput.LAND;
                    owned[i] = 1;
                    base[i] = 64f + 3f * (20 - x) + 2f * Math.abs(z - h / 2);
                } else {
                    kind[i] = HydrologyInput.UNOWNED_LAND;
                    base[i] = z < h / 2 ? 60f + 0.5f * (x - 20) : 64f + 0.5f * (24 - x);
                }
            }
        }
        ErosionParameters p = ErosionParameters.builder().set("steps", "2").set("captureBudget", "1").build();
        ChannelNetwork.Parameters np = new ChannelNetwork.Parameters();
        HydrologyInput in = new HydrologyInput(0.0, 0.0, GateFixtures.SPACING, w, h, GateFixtures.SEA, base, kind, owned, rock, rain, p, np,
            new ReadParameters(), null, null, HydrologyInput.BoundaryMode.OWNED_DIVIDE);
        HydrologySolver.Detailed d = HydrologySolver.solveDetailed(in);
        int wrong = 0;
        int bands = 0;
        for (int i = 0; i < n; i++) {
            boolean want = d.kinds[i] == HydrologyInput.UNOWNED_LAND || d.kinds[i] == HydrologyInput.FOREIGN_LAND
                || d.foreignFrozen != null && d.foreignFrozen.get(i) || d.edgeFrozen != null && d.edgeFrozen.get(i);
            boolean got = d.state.inBand(i);
            if (want) bands++;
            if (want != got || (got && d.kinds[i] == HydrologyInput.OCEAN)) wrong++;
        }
        report("5e band outlets: HydrologySolver marks every unowned, foreign and frozen-band base node, no sea node",
            wrong == 0 && bands > 0, bands + " band nodes, " + wrong + " wrong");
    }

    static ErosionSolver.Result solve(String... overrides) {
        return ErosionSolver.run(saddle(6, 10), params(overrides), null);
    }

    /**
     * The whole solve: the capture at the first capture step (step 5; captureFromStep 20: after step 20; 21: after step 25),
     * none at the last lake update (captureFromStep 26), none with captureBudget 0; under forcing B with captureFromStep 20
     * the capture after step 20 runs at scale below 1 (the rescale to RTF starts step 21); at step 30 the victim's river node drains to the
     * aggressor's outlet. Forcing B additive 0.85: the same capture, every untouched active node ends bit-equal to RTF, the
     * corridor in the zone.
     */
    static void fullSolve() {
        int c = at(20, 9);
        ErosionSolver.Result a = solve("captureBudget", "5");
        ErosionSolver.Result f20 = solve("captureBudget", "5", "captureFromStep", "20");
        ErosionSolver.Result f25 = solve("captureBudget", "5", "captureFromStep", "21");
        ErosionSolver.Result f30 = solve("captureBudget", "5", "captureFromStep", "26");
        ErosionSolver.Result bp = solve("captureBudget", "5", "captureFromStep", "20", "upliftFactor", "0.85", "upliftSteps", "20",
            "upliftAdditive", "true");
        ErosionSolver.Result off = solve("captureBudget", "0");
        ErosionSolver.Result b = solve("captureBudget", "5", "upliftFactor", "0.85", "upliftSteps", "20", "upliftAdditive", "true");
        boolean zone = b.captures.events.size() == 1;
        if (zone) for (int u : b.captures.events.get(0).corridor) zone &= b.upliftTouched[u];
        boolean ok = a.captures.events.size() == 1 && a.captures.events.get(0).step == 4 && outletOf(a.routing, c) == at(20, 0)
            && f20.captures.events.size() == 1 && f20.captures.events.get(0).step == 19 && f25.captures.events.size() == 1
            && f25.captures.events.get(0).step == 24 && f30.captures.events.isEmpty() && bp.captures.events.size() == 1
            && bp.captures.events.get(0).step == 19 && bp.captures.events.get(0).scale < 1.0
            && off.captures.events.isEmpty() && off.captures.steps.isEmpty() && outletOf(off.routing, c) == at(39, 9)
            && zone && b.captures.events.get(0).step == 4 && b.upliftOutsideNotEqual == 0 && outletOf(b.routing, c) == at(20, 0);
        report("5e capture in the solve: at the first capture step (5; captureFromStep 20: 20, 21: 25), never at the last lake update, none at captureBudget 0; forcing B from step 20: after step 20 at scale below 1; the victim's river ends at the aggressor's outlet; forcing B: outside the zone bit-equal to RTF, the corridor in the zone",
            ok, "A events " + a.captures.events.size() + " at step " + (a.captures.events.isEmpty() ? -1 : a.captures.events.get(0).step + 1)
                + ", from 20: " + stepsOf(f20) + ", from 21: " + stepsOf(f25) + ", from 26: " + stepsOf(f30) + ", B from 20: " + stepsOf(bp)
                + (bp.captures.events.isEmpty() ? "" : " at scale " + bp.captures.events.get(0).scale) + ", off " + off.captures.events.size()
                + " (outlet " + xy(off.state, outletOf(off.routing, c)) + "), B events " + b.captures.events.size() + ", outside not equal "
                + b.upliftOutsideNotEqual);
    }

    static String stepsOf(ErosionSolver.Result r) {
        StringBuilder b = new StringBuilder("[");
        for (RiverCapture.Event e : r.captures.events) b.append(b.length() > 1 ? " " : "").append(e.step + 1);
        return b.append("]").toString();
    }

    /**
     * Production's window (D180, D181): for the production parameters (forcing B additive 0.85 over 20 steps) captures start
     * at or after the last rescale step (captureFromStep >= upliftSteps), at a capture step before the last lake update; the
     * defaults: captureBudget 5, captureVictimArea 2e5, captureFromStep 20, captureMaxCut 6.
     */
    static void productionWindow() {
        ErosionParameters d = ErosionParameters.builder().build();
        ErosionParameters prod = ErosionParameters.builder().set("upliftFactor", "0.85").set("upliftSteps", "20")
            .set("upliftAdditive", "true").build();
        boolean ok = prod.captureFromStep >= prod.upliftSteps && prod.captureFromStep % prod.lakeUpdateInterval == 0
            && prod.captureFromStep < prod.steps && d.captureBudget == 5 && d.captureVictimArea == 2.0e5 && d.captureFromStep == 20
            && d.captureMaxCut == 6.0;
        report("5e production window: captureFromStep >= upliftSteps for the production forcing, at a capture step before the last lake update; defaults budget 5, victim area 2e5, from step 20, cut 6",
            ok, "captureFromStep " + prod.captureFromStep + ", upliftSteps " + prod.upliftSteps + ", lakeUpdateInterval " + prod.lakeUpdateInterval
                + ", steps " + prod.steps + "; defaults budget " + d.captureBudget + ", victim area " + d.captureVictimArea + ", cut " + d.captureMaxCut);
    }

    /** Gate 16 fails where the budget binds: the fixture island at the chosen setting with captureBudget 1. */
    static void budgetGate(SyntheticIsland island) {
        String[][] o = chosen("1");
        HydrologySolver.Detailed d = HydrologySolver.solveDetailed(GateFixtures5b.input(island, 1, o));
        java.util.Map<String, Object> m = GateFixtures.map(d.result.statistics, "16_captures");
        report("5e gate 16: where the budget binds (captureBudget 1 and a capture committed) the gate fails",
            d.solve.captures.events.size() == 1 && Boolean.TRUE.equals(m.get("budgetBinds")) && Boolean.FALSE.equals(m.get("pass")),
            "events " + d.solve.captures.events.size() + ", budgetBinds " + m.get("budgetBinds") + ", pass " + m.get("pass"));
    }

    /** The chosen setting on the fixture island under B85a: production defaults, the victim area scaled to its rivers. */
    static String[][] chosen(String budget) {
        return new String[][] { { "upliftFactor", "0.85" }, { "upliftSteps", "20" }, { "upliftAdditive", "true" }, { "captureBudget", budget },
            { "captureFromStep", "20" }, { "captureMaxCut", "6" }, { "captureVictimArea", ISLAND_AREA } };
    }

    /** The verification's receiver rule is the routing's: equal on every active node of the solved fixture island. */
    static void receiverRule(HydrologySolver.Detailed one) {
        ErosionState st = one.state;
        FlowRouting fr = one.solve.routing;
        ErosionParameters p = ErosionParameters.builder().build();
        int wrong = 0;
        int checked = 0;
        for (int i = 0; i < st.lattice.size; i++) {
            if (!st.active(i)) continue;
            checked++;
            if (RiverCapture.receiverOf(st.lattice, p, st.z, null, i) != fr.receiver[i]) wrong++;
        }
        report("5e capture verification uses the routing's receiver rule (steepest link and dither): equal on every active node of the fixture island",
            wrong == 0 && checked > 0, wrong + " of " + checked + " differ");
    }

    /**
     * captureBudget 0 is revision 5b: the fixture island's 5b pins under forcing A and B additive 0.85; captures on where no
     * candidate passes the gates (captureBudget 5) and the step report leave the hashes too.
     */
    static void parity(SyntheticIsland island) {
        String[][] b = { { "upliftFactor", "0.85" }, { "upliftSteps", "20" }, { "upliftAdditive", "true" } };
        String a0 = GateFixtures.legacyHash(HydrologySolver.solve(GateFixtures5b.input(island, 1, new String[][] { { "captureBudget", "0" } })).stored);
        String[][] b0 = Arrays.copyOf(b, 4);
        b0[3] = new String[] { "captureBudget", "0" };
        String h0 = GateFixtures.legacyHash(HydrologySolver.solve(GateFixtures5b.input(island, 1, b0)).stored);
        String a5 = GateFixtures.legacyHash(HydrologySolver.solve(GateFixtures5b.input(island, 1, new String[][] { { "captureBudget", "5" }, { "stepReport", "true" } })).stored);
        String[][] b5 = Arrays.copyOf(b, 5);
        b5[3] = new String[] { "captureBudget", "5" };
        b5[4] = new String[] { "stepReport", "true" };
        String h5 = GateFixtures.legacyHash(HydrologySolver.solve(GateFixtures5b.input(island, 1, b5)).stored);
        report("5e captureBudget 0 = revision 5b (the island's 5b pins, forcing A and B85a); captureBudget 5 with no candidate through the gates and the step report change nothing",
            a0.equals(GateFixtures5b.PINNED_ISLAND_5B) && h0.equals(GateFixtures5b.PINNED_ISLAND_5B_B85A) && a5.equals(GateFixtures5b.PINNED_ISLAND_5B)
                && h5.equals(GateFixtures5b.PINNED_ISLAND_5B_B85A),
            a0.substring(0, 8) + " " + h0.substring(0, 8) + " " + a5.substring(0, 8) + " " + h5.substring(0, 8));
    }

    /**
     * Forcing B additive 0.85 on the fixture island with captures (captureVictimArea 3e4): pinned hash, 8 threads = 1 thread;
     * every untouched active node bit-equal to RTF; every corridor node in the zone and stored with the CORRIDOR bit; gates 1,
     * 2 and 13 pass.
     */
    static void forcingB(SyntheticIsland island) {
        String[][] o = chosen("5");
        HydrologySolver.Detailed d = HydrologySolver.solveDetailed(GateFixtures5b.input(island, 1, o));
        String h8 = HydrologySolver.solve(GateFixtures5b.input(island, 8, o)).contentHash;
        ErosionState st = d.state;
        Lattice lat = st.lattice;
        int w = lat.width;
        int corridor = 0;
        int wrong = 0;
        for (int i = 0; i < lat.size; i++) {
            boolean in = st.corridor != null && st.corridor[i] != 0;
            if (in) {
                corridor++;
                if (!d.solve.upliftTouched[i]) wrong++;
            }
            int x = i % w;
            int z = i / w;
            StoredForm.Tile t = d.result.stored.source().tile(x / StoredForm.TILE, z / StoredForm.TILE);
            if (t == null) continue;
            int e = (z % StoredForm.TILE + StoredForm.APRON_LO) * StoredForm.EDGE + x % StoredForm.TILE + StoredForm.APRON_LO;
            boolean bit = t.flags2 != null && (t.flags2[e] & StoredForm.CORRIDOR) != 0;
            if (bit != in) wrong++;
        }
        String h = d.result.contentHash;
        java.util.Map<String, Object> s = d.result.statistics;
        boolean gates = GateFixtures.passFlag(s, "1_pits") && GateFixtures.passFlag(s, "2_waterMonotonicity") && GateFixtures.passFlag(s, "13_lakeExits")
            && GateFixtures.passFlag(s, "16_captures");
        StoredForm.CaptureTable t = d.result.stored.captures;
        java.util.List<RiverCapture.Event> ev = d.solve.captures.events;
        boolean table = t != null && t.size() == ev.size();
        for (int k = 0; table && k < ev.size(); k++) {
            RiverCapture.Event e = ev.get(k);
            table = t.step[k] == e.step + 1 && t.capturePoint[k] == e.capturePoint && t.aggressorHead[k] == e.head
                && t.passVictim[k] == e.passVictim && t.passAggressor[k] == e.passAggressor && t.areaMoved[k] == (float) e.areaMoved
                && t.oldOutlet[k] == e.oldOutlet && t.newOutlet[k] == e.newOutlet && e.step + 1 >= 20;
        }
        report("5e capture under forcing B additive 0.85 on the fixture island at the chosen setting (from step 20, cut 6, budget 5, victim area " + ISLAND_AREA + "): hash pinned, 8 threads = 1; outside the zone bit-equal to RTF; every corridor node in the zone and stored with the CORRIDOR bit; the stored capture table equals the events; gates 1, 2, 13, 16 pass",
            GateFixtures.legacyHash(d.result.stored).equals(PINNED_ISLAND_5E_B85A) && h8.equals(h) && d.solve.upliftOutsideNotEqual == 0 && !d.solve.captures.events.isEmpty()
                && corridor > 0 && wrong == 0 && gates && table,
            h + ", table " + table + ", events " + d.solve.captures.events.size() + ", corridor nodes " + corridor + ", wrong " + wrong + ", outside not equal "
                + d.solve.upliftOutsideNotEqual + ", gates " + gates);
    }

    static void fixRound3(SyntheticIsland island) {
        staleOutlet();
        scaledPreview();
        multilevelCapture(island);
        priorZoneMark();
        oppositeRoles();
        lakeApproach();
        sedimentOffSolve();
        coverWithoutSupply();
    }

    /** D184: exercise an admissible stale fork and one whose live successor is a band. */
    static void staleOutlet() {
        StringBuilder detail = new StringBuilder();
        boolean sea = staleFork(false, detail);
        boolean band = staleFork(true, detail);
        report("5e destination verification: stale fork uses live sea outlet and refuses a live band outlet",
            sea && band, detail.toString());
    }

    private static boolean staleFork(boolean band, StringBuilder detail) {
        ErosionState st = saddle(6, 10);
        ErosionParameters p = params("dither", "0");
        int victim = at(20, 9), head = at(20, 3), newOutlet = at(21, 0);
        st.makeFixedOutlet(at(20, 0), 63f);
        st.makeFixedOutlet(newOutlet, 63f);
        if (band) {
            st.bandBase = new boolean[st.lattice.size];
            st.bandBase[newOutlet] = true;
        }
        st.alluvium = new float[st.lattice.size];
        Arrays.fill(st.alluvium, 2f);
        st.supply = new SparseColumn(st.lattice.size, 0f);
        try (RowParallel par = new RowParallel(1)) {
            FlowRouting stale = route(st, p, par);
            st.z[at(21, 1)] = 92f;
            float[] before = st.z.clone(), cover = st.alluvium.clone(), supply = SparseColumns.plain(st.supply);
            FlowRouting pre = route(st, p, par);
            RiverCapture.Report r = new RiverCapture.Report();
            new RiverCapture(st.lattice).apply(st, stale, p, 19, 1.0, Double.NaN, null, null, null, 1, r, par);
            FlowRouting next = route(st, p, par);
            RiverCapture.StepCount count = r.steps.get(0);
            boolean moved = outletOf(stale, head) == at(20, 0) && outletOf(pre, head) == newOutlet && count.snapshotStale > 0;
            detail.append(band ? " band " : " sea ").append(xy(st, outletOf(stale, head))).append(" -> ")
                .append(xy(st, outletOf(pre, head))).append(", next victim ").append(xy(st, outletOf(next, victim)))
                .append(", events ").append(r.events.size()).append(", snapshotStale ").append(count.snapshotStale);
            if (band) return moved && r.events.isEmpty() && count.rejectedOutlet > 0 && st.corridor == null
                && outletOf(next, victim) == outletOf(pre, victim) && sameBits(before, st.z)
                && sameBits(cover, st.alluvium) && sameBits(supply, SparseColumns.plain(st.supply));
            if (!moved || r.events.size() != 1) return false;
            RiverCapture.Event e = r.events.get(0);
            detail.append(", recorded ").append(xy(st, e.newOutlet));
            boolean throughHead = false;
            for (int u = victim; u >= 0; u = next.receiver[u]) throughHead |= u == head;
            return e.capturePoint == victim && e.head == head && e.oldOutlet == outletOf(pre, victim)
                && e.newOutlet == newOutlet && outletOf(next, victim) == newOutlet && throughHead;
        }
    }

    /** Review F02: the nonadditive and additive projections use the actual selected rescale. */
    static void scaledPreview() {
        Lattice l = new Lattice(6, 6, 12.0);
        int c = 2 + 2 * l.width, u = c + 1;
        double from = 0.9925;
        float[] rtf = new float[l.size], k = new float[l.size];
        byte[] land = new byte[l.size];
        Arrays.fill(rtf, 110f);
        Arrays.fill(k, 1f);
        Arrays.fill(land, (byte) 1);
        rtf[c] = 98f;
        rtf[u] = 108f;
        boolean exact = true;
        StringBuilder detail = new StringBuilder();
        for (boolean additive : new boolean[] { false, true }) {
            float[] base = new float[l.size];
            for (int i = 0; i < l.size; i++) base[i] = ErosionSolver.baseAt(rtf[i], 63, from);
            ErosionState st = new ErosionState(l, base, land, k, k, 63);
            st.z[c] = 100.01f;
            st.z[u] = 100f;
            boolean[] marks = new boolean[l.size];
            marks[c] = marks[u] = true;
            ErosionParameters p = params("upliftFactor", "0.85", "upliftSteps", "20",
                "upliftAdditive", Boolean.toString(additive));
            RiverCapture.Rescaled view = new RiverCapture.Rescaled(st, rtf, rtf, marks, from, 1.0, additive);
            float pc = view.at(c), pu = view.at(u);
            ErosionSolver.rescale(st, p, rtf, rtf, marks, from, 1.0, new ErosionSolver.Result());
            exact &= Float.floatToRawIntBits(pc) == Float.floatToRawIntBits(st.z[c])
                && Float.floatToRawIntBits(pu) == Float.floatToRawIntBits(st.z[u])
                && (additive ? pc < pu : pc > pu);
            detail.append(additive ? " additive " : " scaled ").append(pc).append('/').append(pu);
        }
        report("5e preview: selected scaled and additive rescale agree bit for bit", exact, detail.toString());
    }

    /** Review F03: a multilevel study may run with captures off. */
    static void multilevelCapture(SyntheticIsland island) {
        String schedule = "2:24:0.8,1:6:0.2";
        boolean refused;
        try {
            HydrologySolver.solveDetailed(GateFixtures5b.input(island, 1,
                new String[][] { {"stepSchedule", schedule}, {"captureBudget", "5"} }));
            refused = false;
        } catch (IllegalArgumentException e) {
            refused = "captureBudget must be zero in a multilevel stepSchedule".equals(e.getMessage());
        }
        HydrologySolver.Detailed off = HydrologySolver.solveDetailed(GateFixtures5b.input(island, 1,
            new String[][] { {"stepSchedule", schedule}, {"captureBudget", "0"} }));
        report("5e multilevel solve refuses captures and still runs with budget zero",
            refused && off.solve.captures.events.isEmpty() && off.result.stored.captures == null,
            "captures refused " + refused + ", off stored " + off.result.contentHash);
    }

    /** Review F04: preserve a true mark that was set before the speculative cut. */
    static void priorZoneMark() {
        ErosionState st = saddle(6, 10);
        float[] rtf = st.z0.clone();
        rtf[at(20, 7)] += 10f;
        boolean[] mark = new boolean[st.lattice.size];
        mark[at(20, 7)] = true;
        boolean[] earlier = mark.clone();
        st.alluvium = new float[st.lattice.size];
        st.supply = new SparseColumn(st.lattice.size, 0f);
        Arrays.fill(st.alluvium, 2f);
        float[] before = st.z.clone(), cover = st.alluvium.clone(), supply = SparseColumns.plain(st.supply);
        RiverCapture.Report r = step(st, params("upliftAdditive", "true"), 1, 1, 0.9925, 1.0, rtf, mark);
        report("5e capture under forcing B: refusal preserves prior zone mark and cover",
            r.events.isEmpty() && r.steps.get(0).rejectedVerifyRescale > 0 && Arrays.equals(mark, earlier)
                && sameBits(st.z, before) && sameBits(st.alluvium, cover) && sameBits(SparseColumns.plain(st.supply), supply) && st.corridor == null,
            counts(r) + ", prior mark " + mark[at(20, 7)]);
    }

    /** Review F05: two independent saddles meet only at the shared fixed outlet. */
    static void oppositeRoles() {
        Lattice l = new Lattice(96, 72, 12.0);
        int baseX = 50, baseZ = 45, shared = baseZ * l.width + baseX;
        float[] z = new float[l.size], k = new float[l.size];
        byte[] land = new byte[l.size];
        Arrays.fill(z, Float.POSITIVE_INFINITY);
        Arrays.fill(k, 1f);
        ErosionState a = saddle(6, 10);
        for (int module = 0; module < 2; module++) {
            for (int y = 0; y < H; y++) for (int x = 0; x < W; x++) {
                int bx = module == 0 ? baseX + x - XS : baseX + y - YV;
                int bz = module == 0 ? baseZ + y : baseZ + x - (W - 1);
                int old = at(x, y), i = bz * l.width + bx;
                z[i] = Math.min(z[i], a.z0[old]);
                if (a.active(old)) land[i] = 1;
            }
        }
        ErosionState st = new ErosionState(l, z, land, k, k, 63.0);
        for (int i = 0; i < z.length; i++) if (!Float.isFinite(z[i])) st.makeWall(i);
        ErosionParameters p = params("captureBudget", "2", "capturesPerStep", "2", "dither", "0");
        RiverCapture.Report first = step(st, p, 1, 2, 1.0, Double.NaN, null, null);
        RiverCapture.Report second = step(st, p, 1, 1, 1.0, Double.NaN, null, null);
        boolean reversed = false;
        if (first.events.size() == 1 && second.events.size() == 1) {
            RiverCapture.Event m = first.events.get(0), n = second.events.get(0);
            reversed = (m.oldOutlet == shared && n.newOutlet == shared)
                || (m.newOutlet == shared && n.oldOutlet == shared);
        }
        report("5e opposite roles: shared outlet as victim and aggressor cannot commit twice in a step",
            reversed && first.steps.get(0).skippedShared == 1,
            "first " + counts(first) + ", next " + counts(second) + ", reversed " + reversed);
    }

    /** Review F06: the forbidden lake is at the head, beyond the cut. */
    static void lakeApproach() {
        ErosionState st = saddle(6, 10);
        int head = at(20, 3), outlet = at(20, 2);
        st.lakeId.set(head, st.addLake(st.z[head], outlet));
        st.flags[head] |= NodeFlags.LAKE;
        st.flags[outlet] |= NodeFlags.LAKE_OUTLET;
        float[] before = st.z.clone();
        RiverCapture.Report r = step(st, params());
        report("5e aggressor approach: lake at the head beyond the cut refuses the capture",
            r.events.isEmpty() && r.steps.get(0).rejectedPath > 0 && sameBits(st.z, before) && st.corridor == null,
            counts(r));
    }

    /** Review F07: capture remains active independently of sediment supply. */
    static void sedimentOffSolve() {
        ErosionSolver.Result r = solve("sediment", "false", "captureBudget", "5", "captureFromStep", "20");
        report("5e forcing A with sediment off: capture at step 20 and no supply array",
            r.captures.events.size() == 1 && r.captures.events.get(0).step == 19 && r.state.supply == null
                && outletOf(r.routing, at(20, 9)) == at(20, 0),
            "steps " + stepsOf(r) + ", outlet " + xy(r.state, outletOf(r.routing, at(20, 9))));
    }

    /** Review F08: whole cover array is checked with no supply payload. */
    static void coverWithoutSupply() {
        ErosionState st = saddle(6, 10);
        st.alluvium = new float[st.lattice.size];
        Arrays.fill(st.alluvium, 2f);
        float[] before = st.z.clone();
        RiverCapture.Report r = step(st, params("sediment", "false"));
        int changed = 0, wrong = 0;
        for (int i = 0; i < before.length; i++) {
            double cut = Math.max(0.0, (double) before[i] - st.z[i]);
            if (st.alluvium[i] != 2f) changed++;
            if (st.alluvium[i] != (float) Math.max(0.0, 2.0 - cut)) wrong++;
        }
        report("5e cover without supply: every cut takes cover with the supply array absent",
            r.events.size() == 1 && st.supply == null && wrong == 0 && changed == r.events.get(0).cutNodes,
            changed + " cover nodes changed, " + wrong + " wrong");
    }
}
