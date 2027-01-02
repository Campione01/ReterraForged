package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;

/**
 * Revision 5b fixtures (sediment, cover, hillslope flux, lake fill, sea shoals, the stored rasters and the reader's deposit
 * rules). Called from {@link GateFixtures#main}; lines go through {@link GateFixtures#report}.
 */
final class GateFixtures5b {
    /** Content hash of the fixture island with 5b on (every 5b parameter at its default), any thread count. */
    static final String PINNED_ISLAND_5B = "0b22edf53ad08712d2b5b3f4627d3e38a2873625ef03e14d8e80499b58c14963";
    /** The off set: with it (and every other 5b parameter at its default) a solve is revision 5a's bit for bit. */
    static final String[][] OFF = { { "sediment", "false" }, { "alluviumMax", "0" }, { "hillslopeRhoMax", "0" }, { "lakeKeepMargin", "0" } };
    /** 5b's parameters at their defaults. */
    static final String[] KEYS = { "sediment", "alluviumMax", "coverRatio", "transportCoefficient", "depositionLength",
        "sedimentTolerance", "lakeFillDepth", "lakeDeltaLength", "lakeFillShare", "lakeKeepDepth", "lakeKeepDepthShare", "lakeKeepMargin", "seaDepositShare", "seaShoalDepth", "seaShoalNodes", "seaShoalSlope", "hillslopeRhoMax", "hillslopeCliffSlope",
        "hillslopeZoneMargin" };

    private GateFixtures5b() {
    }


    /** A short delta holds all 400 units upstream although its cap ultimately refuses most of them. */
    static void heldLakeExit() {
        int w = 64;
        Lattice lat = new Lattice(w, 3, 12.0);
        float[] z0 = new float[lat.size];
        byte[] land = new byte[lat.size];
        float[] rock = new float[lat.size], rain = new float[lat.size];
        Arrays.fill(rock, 1f);
        Arrays.fill(rain, 1f);
        for (int x = 0; x < w; x++) {
            float z = x == 0 ? 60f : x < 10 ? 100f + 6f * x : x < 40 ? 150f : 170.5f + 2f * (x - 40);
            if (x == 9) z = 169.5f;
            // Give the first two lake taps exactly 200 blocks of room each.
            // The working lake levels and the land and border routes are as in lakeExit.
            z0[w + x] = x >= 10 && x < 40 ? -30f : z;
            z0[x] = z0[2 * w + x] = z + 80f;
            land[w + x] = (byte) (x > 0 && x < w - 1 ? 1 : 0);
        }
        z0[2 * w - 1] = 400f;
        ErosionState st = new ErosionState(lat, z0, land, rock, rain, 63.0);
        ErosionParameters p = ErosionParameters.builder().set("transportCoefficient", "1e9")
            .set("seaDepositShare", "0").set("lakeDeltaLength", "0.001")
            .set("lakeFillDepth", "0").set("lakeFillShare", "0.025").build();
        st.initSlopeLimits(p);
        int outlet = w + 40, exit = w + 9;
        int id = st.addLake(170f, outlet);
        for (int x = 10; x < 40; x++) {
            int i = w + x;
            st.flags[i] |= NodeFlags.LAKE;
            st.lakeId.set(i, id);
            st.z[i] = 170f + (x - 9) * 1e-3f;
        }
        st.flags[outlet] |= NodeFlags.LAKE_OUTLET;
        SedimentTransport.init(st, p);
        st.supply.set(w + 50, 400f);
        SedimentTransport.Report r = new SedimentTransport.Report();
        boolean routed;
        try (RowParallel par = new RowParallel(1, null, SolveControl.NONE)) {
            FlowRouting fr = route(st, p, par);
            routed = fr.receiver[w + 10] == exit && st.active(exit) && fr.receiver[outlet] == w + 39;
            new SedimentTransport(lat).apply(st, fr, p, r, par);
        }
        double ordinary = r.released - r.deposited - r.lakeFill - r.passedThrough;
        report("5b lake exit held upstream: the refusal follows the first held proposal to the routed land exit",
            routed && r.steps == 1 && r.lakesCapped == 1 && r.lakesUnresolved == 1 && r.lakesUnresolvedExported == 0
                && ordinary == 0.0 && r.lakeFill == 150.0 && r.passedThrough == 250.0
                && st.supply.get(exit) == 250f && r.unresolvedCarried == 250.0 && r.exported == 0.0,
            String.format(java.util.Locale.ROOT, "routed %b, ordinary %.6f, fill %.6f, refusal %.6f, exit %.6f, carried %.6f, exported %.6f",
                routed, ordinary, r.lakeFill, r.passedThrough, st.supply.get(exit), r.unresolvedCarried, r.exported));
    }

    /** Two land exits ultimately reach the same base. Only the second branch has flow over its rim. */
    static void observedLakeExit() {
        int w = 8;
        Lattice lat = new Lattice(w, 6, 1.0);
        int root = w + 4, left = 2 * w + 3, right = 2 * w + 5;
        int west = 3 * w + 3, east = 3 * w + 4, first = 4 * w + 3;
        float[] z0 = new float[lat.size];
        byte[] land = new byte[lat.size];
        float[] rock = new float[lat.size], rain = new float[lat.size];
        Arrays.fill(z0, 200f);
        Arrays.fill(rock, 1f);
        Arrays.fill(rain, 1f);
        z0[root] = 100f;
        z0[left] = z0[right] = 165f;
        z0[west] = z0[east] = z0[first] = 150f;
        for (int i : new int[] { left, right, west, east, first }) land[i] = 1;
        ErosionState st = new ErosionState(lat, z0, land, rock, rain, 63.0);
        ErosionParameters p = ErosionParameters.builder().set("transportCoefficient", "1e9")
            .set("seaDepositShare", "0").set("lakeDeltaLength", "0.001").build();
        int id = st.addLake(170f, -1);
        for (int i : new int[] { west, east, first }) {
            st.flags[i] |= NodeFlags.LAKE;
            st.lakeId.set(i, id);
            st.z[i] = i == first ? 170.002f : 170.001f;
        }
        SedimentTransport.init(st, p);
        st.supply.set(first, 30f);
        st.supply.set(east, 50f);
        FlowRouting fr = new FlowRouting(lat);
        int[] stack = { root, right, east, left, west, first };
        int[] receivers = { -1, root, right, root, left, west };
        for (int k = 0; k < stack.length; k++) {
            int i = stack[k], r = receivers[k];
            fr.stack[k] = i;
            fr.receiver[i] = r;
            if (r >= 0) {
                for (int d = 0; d < 8; d++) if (lat.offset[d] == r - i) fr.direction[i] = (byte) d;
            }
        }
        fr.stackSize = fr.chunkStart[1] = stack.length;
        fr.chunkCount = fr.outletCount = 1;
        SedimentTransport.Report r = new SedimentTransport.Report();
        try (RowParallel par = new RowParallel(1, null, SolveControl.NONE)) {
            fr.accumulateArea(st, par);
            new SedimentTransport(lat).apply(st, fr, p, r, par);
        }
        report("5b lake exit observed flow: a recorded flowing exit takes precedence over the first held proposal",
            r.lakesUnresolved == 1 && r.lakesUnresolvedExported == 0 && r.lakeFill == 15.0 && r.passedThrough == 42.0
                && r.exported == 23.0 && st.supply.get(left) == 0f && st.supply.get(right) == 42f,
            String.format(java.util.Locale.ROOT, "fill %.6f, refusal %.6f, left %.6f, right %.6f, ordinary export %.6f",
                r.lakeFill, r.passedThrough, st.supply.get(left), st.supply.get(right), r.exported));
    }

    static void lateZoneWrite() {
        int w = 32, node = w + 15;
        Lattice lat = new Lattice(w, 3, 12.0);
        float[] z0 = new float[lat.size];
        byte[] land = new byte[lat.size];
        float[] rock = new float[lat.size], rain = new float[lat.size];
        Arrays.fill(rock, 1f);
        Arrays.fill(rain, 1f);
        for (int x = 0; x < w; x++) {
            float z = 62f + 2f * x;
            z0[w + x] = z;
            z0[x] = z0[2 * w + x] = z + 50f;
            if (x > 0 && x < w - 1) land[w + x] = 1;
        }
        ErosionState st = new ErosionState(lat, z0, land, rock, rain, 62.0);
        ErosionParameters p = ErosionParameters.builder().set("threads", "1").set("steps", "2")
            .set("upliftFactor", "0.85").set("upliftSteps", "1").set("upliftAdditive", "true")
            .set("strength", "0").set("diffusion", "0").set("lateralPerStep", "0")
            .set("sediment", "false").set("alluviumMax", "0").set("lakeSettleRounds", "0").build();
        final class LateWrite implements SolveControl {
            int calls;
            float before;
            @Override public boolean cancelled() { return false; }
            @Override public void progress(String stage, double fraction) {
                if ("erosion".equals(stage) && fraction == 1.0) {
                    before = st.z[node];
                    st.z[node] += 0.25f;
                    calls++;
                }
            }
        }
        LateWrite hook = new LateWrite();
        ErosionSolver.Result result = ErosionSolver.run(st, p, null, hook);
        float end = st.finalElevation()[node];
        report("5b c1 independent step scope: a terminal off-zone write cannot add its own exemption",
            hook.calls == 1 && hook.before == 92f && end == 92.25f && result.upliftTouched[node]
                && result.upliftOutsideNotEqual == 1 && result.upliftOutsideNodes.equals(java.util.List.of(node)),
            "node " + node + ", before " + hook.before + ", final " + end + ", observed outside " + result.upliftOutsideNotEqual
                + ", sites " + result.upliftOutsideNodes);
    }

    static void shoreHeightWitnesses() {
        final double sea = 40.0, raw = 39.95;
        // At x = 18 the first tap is ocean and has weight (1 - 0.25)^3 / 6.
        final double oceanWeight = 0.0703125;
        BlockSample normal = new BlockSample(), bare = new BlockSample(), control = new BlockSample();
        FluvialReader.ShoreTrace trace = new FluvialReader.ShoreTrace();
        FluvialReader base = precisionCoast(0f, 0f, false);
        FluvialReader subQuantum = precisionCoast(0.09375f, 0f, false);
        base.sample(18, 18, raw, control);
        subQuantum.sampleWithShoreTrace(18, 18, raw, normal, trace);
        subQuantum.sampleBare(18, 18, raw, bare);
        report("5b bare precision: exact sub-quantum coastal deposit takes the sea cap",
            trace.coastal && trace.tile.landLaid != null && trace.tile.landLaid[trace.firstRow + 1] == 0.09375f
                && control.landform == BlockSample.SEA && Math.abs(control.height - raw) < 1e-10
                && trace.dz > sea - raw && normal.landform == BlockSample.SEA && bare.landform == BlockSample.SEA
                && Math.abs(normal.height - raw) < 1e-10 && Math.abs(bare.height - raw) < 1e-10,
            String.format(java.util.Locale.ROOT, "no deposit %.9f, final %.9f, bare %.9f, uncapped relative %.9f",
                control.height, normal.height, bare.height, raw + trace.dz));

        FluvialReader thick = precisionCoast(32f, 0f, false);
        thick.sampleWithShoreTrace(26, 18, 42.0, normal, trace);
        thick.sampleBare(26, 18, 42.0, bare);
        float laid = trace.tile.landLaid == null ? Float.NaN : trace.tile.landLaid[trace.firstRow];
        report("5b bare read: exact 32-block laid thickness",
            !trace.coastal && laid == 32f && Math.abs(normal.height - 74.0) < 1e-10 && Math.abs(bare.height - 42.0) < 1e-10,
            "stored " + laid + ", final " + normal.height + ", bare " + bare.height);

        FluvialReader shoal = precisionCoast(0f, 2f, false);
        shoal.sample(18, 18, raw, normal);
        double preliminary = raw + oceanWeight * 2.0;
        report("5b F1 raw base: a shoal-lifted preliminary read does not exclude its own OCEAN dz",
            raw < sea && preliminary > sea && Math.abs(normal.relative - preliminary) < 1e-10
                && normal.landform == BlockSample.SEA && Math.abs(normal.height - raw) < 1e-10,
            "base " + raw + ", relative " + normal.relative + ", expected " + preliminary + ", capped " + normal.height);

        FluvialReader floor = precisionCoast(0f, 1f, true);
        floor.sampleWithShoreTrace(18, 18, 41.0, normal, trace);
        double unshoaledFloor = 42.0 - (42.0 - 38.0) * oceanWeight;
        report("5b F1 absolute floor: the normal read removes the packed OCEAN shoal",
            trace.oceanExcluded && trace.floorUsed && Math.abs(normal.height - unshoaledFloor) < 1e-10,
            "read " + normal.height + ", unshoaled floor " + unshoaledFloor + ", with shoal " + (unshoaledFloor + oceanWeight));
    }

    private static FluvialReader precisionCoast(float laid, float shoal, boolean floor) {
        int width = 6, n = width * width;
        ReadParameters rp = new ReadParameters();
        rp.set("floorDetailKeep", "0");
        StoredForm.Header h = new StoredForm.Header(0, 0, 8, width, width, 40.0, rp);
        float[] dz = new float[n], zf = new float[n];
        float[] deposited = new float[n];
        byte[] flags = new byte[n], flags2 = new byte[n], alluvium = new byte[n];
        for (int i = 0; i < n; i++) {
            if (i % width < 2) {
                flags[i] = StoredForm.OCEAN;
                if (shoal > 0f) flags2[i] = StoredForm.RAISED;
                dz[i] = shoal;
                zf[i] = 38f + shoal;
            } else {
                flags[i] = (byte) (StoredForm.OWNED | (floor ? StoredForm.FLOODPLAIN : 0));
                if (laid > 0f) flags2[i] = (byte) (StoredForm.RAISED | (laid >= 1f ? StoredForm.DEPOSIT : 0));
                dz[i] = laid;
                zf[i] = 42f + laid;
                deposited[i] = laid;
                alluvium[i] = (byte) Math.round((1f + laid) / StoredForm.ALLUVIUM_QUANTUM);
            }
        }
        StoredForm.Tile[] tiles = StoredForm.buildTiles(h, dz, zf, flags, new short[n], new byte[n], alluvium, flags2, SparseColumns.of(0f, deposited));
        ChannelVectors none = ChannelVectors.of(new int[1], new float[0], new float[0], new float[0], new float[0], new float[0],
            new int[0], new int[0], new byte[0], new float[0], new int[0], 0, 0, 1, 1, new int[2], new int[0]);
        StoredForm sf = new StoredForm(h, tiles, none);
        return new FluvialReader(h, sf.source(), none);
    }

    static void report(String name, boolean ok, String detail) {
        GateFixtures.report(name, ok, detail);
    }

    /** The fixture island's input with 5b's parameters at their builder defaults, then the given overrides. */
    static HydrologyInput input(SyntheticIsland island, int threads, String[][] overrides) {
        HydrologyInput in = GateFixtures.input(island, threads, false, null, null);
        ErosionParameters defaults = ErosionParameters.builder().build();
        ErosionParameters.Builder b = in.erosion.toBuilder();
        for (String k : KEYS) b.set(k, String.valueOf(defaults.asMap().get(k)));
        for (String[] o : overrides) b.set(o[0], o[1]);
        return new HydrologyInput(in.originX, in.originZ, in.spacing, in.width, in.height, in.seaLevel, in.baseElevation, in.nodeKind,
            in.owned, in.erodibility, in.rain, b.build(), in.network, in.read, in.control, in.threadFactory, in.boundaryMode);
    }

    static void run(SyntheticIsland island, HydrologySolver.Detailed off) {
        HydrologySolver.Detailed offSet = HydrologySolver.solveDetailed(input(island, 1, OFF));
        report("5b off set (sediment false, alluviumMax 0, hillslopeRhoMax 0, lakeKeepMargin 0; the rest at defaults) = revision 5a: pinned island hash, no 5b raster",
            GateFixtures.legacyHash(offSet.result.stored).equals(GateFixtures.PINNED_ISLAND) && noRasters(offSet.result.stored), offSet.result.contentHash);
        HydrologySolver.Detailed on = HydrologySolver.solveDetailed(input(island, 1, new String[0][]));
        HydrologySolver.Detailed on8 = HydrologySolver.solveDetailed(input(island, 8, new String[0][]));
        String h = on.result.contentHash;
        report("5b on: island hash 1 thread = pinned", GateFixtures.legacyHash(on.result.stored).equals(PINNED_ISLAND_5B), h);
        report("5b on: island hash 8 threads = 1 thread", on8.result.contentHash.equals(h), on8.result.contentHash);
        ledger(on);
        layer(on);
        stored(on);
        laidFloatRaster();
        limited(on, off);
        lakes(on, off);
        lakeCaps(on);
        coast(on, off, island);
        cover();
        descent();
        front();
        plain();
        lakeDelta();
        lakeCutBack();
        lakeRefloodCap();
        supportSummary();
        forcingB(island);
        rescaleCutBack();
        pitFillAlluvium();
        lakeKeepMargin();
        lakeKeepMarginStar();
        dropMarksLakes();
        lakeExit();
        heldLakeExit();
        observedLakeExit();
        lateZoneWrite();
        coastRead();
        shoreHeightWitnesses();
        settleBooks();
        fluxConfined();
        reviewSurvivors();
    }

    /** 5b on under forcing B additive 0.85 (revision 5's production forcing) on the fixture island, any thread count. */
    static final String PINNED_ISLAND_5B_B85A = "fc477a34a83a7d494099aa0bef551bb7282f4558cb849228c54ce4ac39c78239";
    /** Lakes re-levelled at their sill (lake-exit fix, LakeEvolution.relevel) in that solve. */
    static final int RELEVELS_5B_B85A = 58;

    /**
     * 5b on under forcing B additive 0.85 on the fixture island: pinned hash, 8 threads = 1 thread; the ledger closes; every
     * active node outside the zone ends bit-equal to RTF; after the rescales every lake fill keeps lakeFillDepth of water and
     * every lake is within its caps (rules 1 and 2: the rescale re-measures the lakes and cuts their fill back).
     */
    static void forcingB(SyntheticIsland island) {
        String[][] b = { { "upliftFactor", "0.85" }, { "upliftSteps", "20" }, { "upliftAdditive", "true" } };
        HydrologySolver.Detailed d = HydrologySolver.solveDetailed(input(island, 1, b));
        HydrologyResult d8 = HydrologySolver.solve(input(island, 8, b));
        String h = d.result.contentHash;
        ErosionState st = d.state;
        ErosionParameters p = ErosionParameters.builder().build();
        SedimentTransport.Report r = d.solve.sediment;
        boolean ledger = r.steps == 30 && r.largestResidual <= 1e-3 && r.deposited > 0.0 && r.lakeFill > 0.0
            && Math.abs(r.released - r.deposited - r.lakeFill - r.exported - r.unresolvedCarried) <= 1e-3 * r.released
            && r.lakesUnresolved > 0 && r.lakesUnresolvedExported == 0 && r.unresolvedCarried > 0.0
            && (d.solve.settleLowered > 0) == (r.settleCollapse > 0.0) && r.looseAtEnd >= r.settleCollapse;
        int lakes = st.lakeCount;
        int[] n = new int[lakes];
        double[] volume = new double[lakes];
        double[] filled = new double[lakes];
        float[] bed = st.bed();
        int high = 0;
        for (int i = 0; i < st.lattice.size; i++) {
            int id = st.lakeId.get(i);
            if (id < 0 || (st.flags[i] & NodeFlags.LAKE) == 0) continue;
            n[id]++;
            volume[id] += Math.max(0.0, (double) st.lakeLevel[id] - bed[i]);
            filled[id] += st.lakeBedFill.get(i);
            if (st.lakeBedFill.get(i) > 0f && bed[i] + st.lakeBedFill.get(i) > st.lakeLevel[id] - p.lakeFillDepth + 1e-3) high++;
        }
        int over = 0;
        int withFill = 0;
        for (int id = 0; id < lakes; id++) {
            if (n[id] == 0) continue;
            if (filled[id] > 0.0) withFill++;
            if (filled[id] > SedimentTransport.lakeCap(p, n[id], volume[id]) * (1.0 + 1e-5) + 1e-6) over++;
        }
        boolean ok = GateFixtures.legacyHash(d.result.stored).equals(PINNED_ISLAND_5B_B85A) && d8.contentHash.equals(h) && ledger && d.solve.upliftOutsideNotEqual == 0
            && high == 0 && over == 0 && withFill > 0 && GateFixtures.passFlag(d.result.statistics, "13_lakeExits") && d.solve.upliftRelevels == RELEVELS_5B_B85A;
        report("5b under forcing B additive 0.85: hash pinned, 8 threads = 1; ledger closed (unresolved lakes' refusals carried to their exits, none exported); outside the zone bit-equal to RTF; every lake fill keeps "
            + "lakeFillDepth of water and every lake within its caps after the rescales; no lake's outflow above its level (" + RELEVELS_5B_B85A + " re-levellings)", ok,
            String.format(java.util.Locale.ROOT, "hash %s, 8 threads %b, ledger %b (residual %.2g; unresolved lakes %d, their refusals exported %d, carried to the exits %.2f; settling lowered %d nodes, collapse booked %.3f, loose at the end %.2f), outside not equal %d, fills too high %d, lakes over cap %d of %d with fill, rescale cut back %.3f, pit raises %d, re-levellings %d, %s",
                h, d8.contentHash.equals(h), ledger, r.largestResidual, r.lakesUnresolved, r.lakesUnresolvedExported, r.unresolvedCarried, d.solve.settleLowered, r.settleCollapse, r.looseAtEnd, d.solve.upliftOutsideNotEqual, high, over, withFill, r.rescaleCutBack, d.solve.upliftPitFixes,
                d.solve.upliftRelevels, d.result.statistics.get("13_lakeExits")));
        relevelMarksLakes();
    }

    /**
     * The 5b line of the lake-exit fix: LakeEvolution.relevel raises a lake's level, so the sediment pass must measure the
     * lakes' volumes and caps again. A tarn (10 nodes, bed 150, level 170) whose sill stands 0.4 above its level: relevel
     * re-levels it and marks the lakes changed; with the sill 0.0005 above (rounding) nothing is re-levelled and the mark
     * stays unset.
     */
    /**
     * 5b on the base's lake-node rule: a 6-node lake (level 170) whose node 3 has its bed at 170.3 after a rescale (no fill
     * on it: the rescale cut it; 0.5 on the others). At re-levelling the node leaves the lake at its bed, the others keep
     * their fill, nothing is set loose, and the lakes are marked changed (their volumes and caps are measured again).
     */
    static void dropMarksLakes() {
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
        st.lakeBedFill = new SparseColumn(lat.size, 0f);
        st.supply = new SparseColumn(lat.size, 0f);
        int outlet = 2 * w + 8;
        int id = st.addLake(170f, outlet);
        for (int x = 2; x < 8; x++) {
            int i = 2 * w + x;
            st.flags[i] |= NodeFlags.LAKE;
            st.lakeId.set(i, id);
            st.z[i] = Math.max(st.z0[i], 170f + 1e-4f * (8 - x));
            st.lakeBedFill.set(i, i == high ? 0f : 0.5f);
        }
        st.flags[outlet] |= NodeFlags.LAKE_OUTLET;
        st.z[outlet] = 170f;
        st.lakesChanged = false;
        LakeEvolution lakes = new LakeEvolution(lat);
        lakes.relevel(st);
        boolean others = true;
        for (int x = 2; x < 8; x++) if (2 * w + x != high) others &= st.lakeBedFill.get(2 * w + x) == 0.5f && st.supply.get(2 * w + x) == 0f;
        boolean ok = lakes.lastDropped == 1 && (st.flags[high] & NodeFlags.LAKE) == 0 && st.lakeBedFill.get(high) == 0f && st.supply.get(high) == 0f
            && others && st.lakesChanged;
        report("5b on the base's lake-node rule: a lake node lifted above its water leaves the lake, the others keep their fill, the lakes marked changed",
            ok, "dropped " + lakes.lastDropped + ", fill left " + st.lakeBedFill.get(high) + ", set loose " + st.supply.get(high) + ", others kept " + others
                + ", lakes changed " + st.lakesChanged);
    }

    /**
     * A lake whose recorded outlet is not where it drains (between lake updates): one row, lake nodes 10 .. 39 at level 170
     * falling to the west, the west rim node 9 below the level and land below it falling to a base node at 0; the
     * recorded outlet, node 40, stands above the level and drains into the lake, so the pass reaches it first. One pass
     * with supply 400 at node 50 (land east of the outlet, draining through it into the lake), capacity so large that
     * land lays nothing: the lake lays within its cap and what the cap refuses is set loose at node 9, its actual exit,
     * not exported; the ledger closes with it.
     */
    static void lakeExit() {
        int w = 64;
        Lattice lat = new Lattice(w, 3, 12.0);
        float[] z0 = new float[lat.size];
        byte[] land = new byte[lat.size];
        float[] k = new float[lat.size];
        float[] rain = new float[lat.size];
        Arrays.fill(k, 1f);
        Arrays.fill(rain, 1f);
        for (int x = 0; x < w; x++) {
            float m = x == 0 ? 60f : x < 10 ? 100f + 6f * x : x < 40 ? 150f : 170.5f + 2f * (x - 40);
            if (x == 9) m = 169.5f;
            z0[w + x] = m;
            z0[x] = m + 80f;
            z0[2 * w + x] = m + 80f;
            land[w + x] = (byte) (x > 0 && x < w - 1 ? 1 : 0);
        }
        z0[w + w - 1] = 400f;
        ErosionState st = new ErosionState(lat, z0, land, k, rain, 63.0);
        ErosionParameters p = ErosionParameters.builder().set("transportCoefficient", "1e9").set("seaDepositShare", "0").build();
        st.initSlopeLimits(p);
        int outlet = w + 40;
        int id = st.addLake(170f, outlet);
        for (int x = 10; x < 40; x++) {
            int i = w + x;
            st.flags[i] |= NodeFlags.LAKE;
            st.lakeId.set(i, id);
            st.z[i] = 170f + (x - 9) * 1e-3f;
        }
        st.flags[outlet] |= NodeFlags.LAKE_OUTLET;
        SedimentTransport.init(st, p);
        st.supply.set(w + 50, 400f);
        SedimentTransport.Report r = new SedimentTransport.Report();
        try (RowParallel par = new RowParallel(1, null, SolveControl.NONE)) {
            FlowRouting fr = route(st, p, par);
            boolean west = fr.receiver[w + 10] == w + 9;
            new SedimentTransport(lat).apply(st, fr, p, r, par);
            double fill = 0.0;
            for (int x = 10; x < 40; x++) fill += st.lakeBedFill.get(w + x);
            double cap = SedimentTransport.lakeCap(p, 30, 30 * 20.0);
            float atExit = st.supply.get(w + 9);
            boolean ok = west && r.lakesUnresolved == 1 && r.lakesUnresolvedExported == 0 && r.lakesCapped == 1 && fill <= cap * (1.0 + 1e-5)
                && atExit > 100f && Math.abs(atExit - r.unresolvedCarried) <= 1e-3
                && Math.abs(r.released - r.deposited - r.lakeFill - r.exported - r.unresolvedCarried) <= 1e-4 * r.released;
            report("5b lake exit: a lake drained over another rim than its recorded outlet sets what its cap refuses loose at that exit, not exported",
                ok, String.format(java.util.Locale.ROOT, "drains west %b, unresolved %d (exported %d), capped %d, fill %.1f of cap %.1f, set loose at the exit %.2f (carried %.2f), exported %.3f, set loose %.1f",
                    west, r.lakesUnresolved, r.lakesUnresolvedExported, r.lakesCapped, fill, cap, atExit, r.unresolvedCarried, r.exported, r.released));
        }
    }

    /**
     * The reader at a coast with sediment (hand-made stored form, sea nodes west of column 64, sea level 40): a beach block
     * takes no sea node's shoal; land the land nodes make stays land next to a shoal; a shoal builds no land; a hollow below
     * sea level inland stays land next to raised land nodes.
     */
    static void coastRead() {
        ReadParameters rp = new ReadParameters();
        for (String[] q : GateFixtures.READ) rp.set(q[0], q[1]);
        int nn = GateFixtures.FLAT_N;
        StoredForm.Header h = new StoredForm.Header(0.0, 0.0, GateFixtures.FLAT_SPACING, nn, nn, GateFixtures.FLAT_SEA, rp);
        int n = nn * nn;
        float[] dz = new float[n];
        float[] zf = new float[n];
        byte[] flags = new byte[n];
        short[] lake = new short[n];
        byte[] rk = new byte[n];
        byte[] alluvium = new byte[n];
        byte[] flags2 = new byte[n];
        float[] landLaid = new float[n];
        for (int j = 0; j < nn; j++) {
            for (int i = 0; i < nn; i++) {
                int q = j * nn + i;
                float shoal = j < 42 ? 30f : j < 85 ? 1f : 4f;
                if (i < 64) {
                    flags[q] = StoredForm.OCEAN;
                    dz[q] = shoal;
                    zf[q] = 20f + shoal;
                    flags2[q] = StoredForm.RAISED;
                    alluvium[q] = (byte) Math.round(shoal / StoredForm.ALLUVIUM_QUANTUM);
                } else {
                    flags[q] = StoredForm.OWNED;
                    if (j >= 42 && j < 85) {
                        dz[q] = 3f;
                        alluvium[q] = (byte) (j < 60 ? 16 : 17);
                        landLaid[q] = j < 60 ? 1.1875f : 0.109375f;
                        flags2[q] = (byte) (StoredForm.RAISED | (j < 60 ? StoredForm.DEPOSIT : 0));
                        if (j < 50) flags[q] |= StoredForm.FLOODPLAIN;
                    }
                    if (j >= 90 && i >= 82 && i < 94) {
                        dz[q] = 0.75f;
                        alluvium[q] = 4;
                        landLaid[q] = 0.75f;
                        flags2[q] = StoredForm.RAISED;
                    }
                    if (j >= 85 && i >= 100) {
                        dz[q] = 5f;
                        flags2[q] = StoredForm.RAISED;
                    }
                    zf[q] = 45f + dz[q];
                }
            }
        }
        StoredForm.Tile[] tiles = StoredForm.buildTiles(h, dz, zf, flags, lake, rk, alluvium, flags2, SparseColumns.of(0f, landLaid));
        ChannelVectors none = ChannelVectors.of(new int[] { 0 }, new float[0], new float[0], new float[0], new float[0], new float[0],
            new int[0], new int[0], new byte[0], new float[0], new int[0], 0.0, 0.0, 1, 1, new int[2], new int[0]);
        StoredForm form = new StoredForm(h, tiles, none);
        FluvialReader r = new FluvialReader(h, form.source(), none);
        BlockSample a = new BlockSample();
        BlockSample b = new BlockSample();
        BlockSample c = new BlockSample();
        BlockSample d = new BlockSample();
        r.sample(514, 160, 45.0, a);
        r.sample(514, 500, 39.5, b);
        r.sample(510, 850, 39.5, c);
        r.sample(884, 850, 38.0, d);
        boolean beach = a.owned && a.height == 45.0 && a.landform != BlockSample.SEA;
        boolean kept = b.owned && b.landform != BlockSample.SEA && b.height > 41.0;
        boolean none2 = c.owned && c.landform == BlockSample.SEA && c.height < 40.0;
        boolean inland = d.owned && d.landform != BlockSample.SEA && d.height > 42.0;
        report("5b coast read: a beach block takes no sea node's shoal; land the land nodes make stays land beside a shoal; a shoal builds no land; an inland hollow below sea level stays land",
            beach && kept && none2 && inland, String.format(java.util.Locale.ROOT, "beach %.3f (base 45), land beside a shoal %.3f lf %d, shoal-lifted %.3f lf %d, inland hollow %.3f lf %d",
                a.height, b.height, b.landform, c.height, c.landform, d.height, d.landform));

        // The 4 x 4 support at (704, 800) contains only inland land.
        BlockSample inlandLaid = new BlockSample(), inlandBare = new BlockSample();
        r.sample(704, 800, 39.5, inlandLaid);
        r.sampleBare(704, 800, 39.5, inlandBare);
        boolean inlandDeposit = inlandLaid.owned && inlandLaid.landform != BlockSample.SEA
            && Math.abs(inlandLaid.height - 40.25) < 1e-10
            && inlandBare.owned && inlandBare.landform == BlockSample.SEA
            && Math.abs(inlandBare.height - 39.5) < 1e-10;
        report("5b coast read inland laid: final stays dry where bare is sea and the support has no ocean",
            inlandDeposit, String.format(java.util.Locale.ROOT, "final %.6f lf %d, bare %.6f lf %d",
                inlandLaid.height, inlandLaid.landform, inlandBare.height, inlandBare.landform));

        BlockSample depositFloor = new BlockSample(), floodplain = new BlockSample();
        r.sample(514, 440, 38.0, depositFloor);
        r.sample(514, 368, 38.0, floodplain);
        // At x = 514, the first tap is over the ocean and has weight (1 - 0.25)^3 / 6.
        double seaWeight = 0.0703125, landWeight = 1.0 - seaWeight;
        double bareWithCover = 39.5 + landWeight * (3.0 - 0.109375);
        double bareGround = 38.0 + landWeight * (3.0 - 1.1875);
        double bareFloor = seaWeight * 20.0 + landWeight * (48.0 - 1.1875);
        double expectedFloodplain = Math.max(bareGround + (1.0 - rp.floorDetailKeep) * (bareFloor - bareGround),
            bareFloor - rp.floorHollowDepth);
        boolean exact = b.bare != null && Math.abs(b.bare.height - bareWithCover) < 1e-10
            && depositFloor.bare != null && Math.abs(depositFloor.bare.height - bareGround) < 1e-10
            && depositFloor.landform == BlockSample.SEA && floodplain.bare != null
            && Math.abs(floodplain.bare.height - expectedFloodplain) < 1e-10 && floodplain.landform != BlockSample.SEA;
        report("5b bare coast: keep cover, remove the deposit floor, and subtract laid thickness from a real floor",
            exact, String.format(java.util.Locale.ROOT, "cover %.6f, deposit %.6f (landform %d), floodplain %.6f",
                b.bare == null ? Double.NaN : b.bare.height, depositFloor.bare == null ? Double.NaN : depositFloor.bare.height,
                depositFloor.landform, floodplain.bare == null ? Double.NaN : floodplain.bare.height));
    }

    /**
     * The base's outlet fixture (one erosion step, the tarn's rim collapses at the outlet settling) with 5b on: what the
     * settling lowers is booked and set loose, and it is part of the loose sediment reported at the end of the run.
     */
    static void settleBooks() {
        HydrologyInput in = GateFixtures.outletInput("32", 1);
        ErosionParameters defaults = ErosionParameters.builder().build();
        ErosionParameters.Builder b = in.erosion.toBuilder();
        for (String k : KEYS) b.set(k, String.valueOf(defaults.asMap().get(k)));
        HydrologyInput on = new HydrologyInput(in.originX, in.originZ, in.spacing, in.width, in.height, in.seaLevel, in.baseElevation, in.nodeKind,
            in.owned, in.erodibility, in.rain, b.build(), in.network, in.read, in.control, in.threadFactory, in.boundaryMode);
        HydrologySolver.Detailed d = HydrologySolver.solveDetailed(on);
        SedimentTransport.Report r = d.solve.sediment;
        boolean ok = d.solve.settleLowered > 0 && r.settleCollapse > 0.0 && r.looseAtEnd >= r.settleCollapse - 1e-4;
        report("5b settling books: the outlet settling's collapse is booked, set loose and reported with the loose sediment at the end",
            ok, String.format(java.util.Locale.ROOT, "settling lowered %d nodes in %d rounds, collapse %.3f, loose at the end %.3f, %s",
                d.solve.settleLowered, d.solve.settleRounds, r.settleCollapse, r.looseAtEnd, d.result.statistics.get("13_sediment")));
    }

    /**
     * The hillslope flux on a plane (z0 = 300 + 2 x - 3 j per node, draining south) with a cut in column 5 (rows 4 .. 7 the river) (correction -20, lowered by the
     * incision stage) and corrections -10 / -5 / -2 left in columns 6 .. 8 by earlier steps: within the margin (columns 3 .. 7)
     * the flux lowers more than the linear diffusion; column 8, three nodes from the zone, takes exactly the linear diffusion.
     */
    static void fluxConfined() {
        float[] nl = fluxRow("0.85");
        float[] lin = fluxRow("0");
        boolean inside = nl[6] < lin[6] - 1e-3f && nl[7] < lin[7] - 1e-3f;
        boolean outside = Math.abs(nl[8] - lin[8]) <= 1e-4f && Math.abs(nl[9] - lin[9]) <= 1e-4f && lin[8] < -2f - 1e-3f;
        report("5b flux confined: the hillslope flux amplifies only within hillslopeZoneMargin of the valley zone; farther out it is the linear diffusion",
            inside && outside, String.format(java.util.Locale.ROOT, "corrections of columns 6 .. 9 nonlinear %.3f %.3f %.3f %.3f, linear %.3f %.3f %.3f %.3f",
                nl[6], nl[7], nl[8], nl[9], lin[6], lin[7], lin[8], lin[9]));
    }

    /** One diffusion pass of the fluxConfined plane; returns the correction z - z0 of the middle row by column. */
    static float[] fluxRow(String rhoMax) {
        int w = 16;
        int hh = 9;
        Lattice lat = new Lattice(w, hh, 12.0);
        float[] z0 = new float[lat.size];
        byte[] land = new byte[lat.size];
        float[] k = new float[lat.size];
        float[] rain = new float[lat.size];
        Arrays.fill(k, 1f);
        Arrays.fill(rain, 1f);
        float[] cut = { 0f, 0f, 0f, 0f, 0f, -20f, -10f, -5f, -2f, 0f, 0f, 0f, 0f, 0f, 0f, 0f };
        for (int j = 0; j < hh; j++) {
            for (int x = 0; x < w; x++) {
                int i = j * w + x;
                z0[i] = j == hh - 1 ? 50f : 300f + 2f * x - 3f * j;
                land[i] = (byte) (x > 0 && x < w - 1 && j > 0 && j < hh - 1 ? 1 : 0);
            }
        }
        ErosionParameters p0 = ErosionParameters.builder().set("hillslopeRhoMax", rhoMax).set("diffusion", "0.05").build();
        ErosionState st = new ErosionState(lat, z0, land, k, rain, 63.0);
        st.initSlopeLimits(p0);
        for (int j = 1; j < hh - 1; j++) {
            for (int x = 1; x < w - 1; x++) {
                int i = j * w + x;
                st.z[i] = z0[i] + cut[x];
                if (x == 5 && j >= 4) st.lastDrop.set(i, 20f);
            }
        }
        try (RowParallel par = new RowParallel(1, null, SolveControl.NONE)) {
            FlowRouting fr = route(st, p0, par);
            // The cut column is the river (area at least areaHillslopeMax), the slopes beside it are hillslope.
            float river = Float.POSITIVE_INFINITY;
            float slope = 0f;
            for (int j = 4; j < hh - 1; j++) river = Math.min(river, fr.area[j * w + 5]);
            for (int x = 6; x < 10; x++) slope = Math.max(slope, fr.area[4 * w + x]);
            if (!(slope < river)) throw new IllegalStateException("fluxConfined: slopes drain " + slope + ", the river only " + river);
            ErosionParameters p = p0.toBuilder().set("areaHillslopeMax", String.valueOf(river)).build();
            CorrectionDiffusion diffusion = new CorrectionDiffusion(lat);
            diffusion.prepare(st, p);
            diffusion.markZone(st, fr, p);
            diffusion.proposeRows(st, fr, p, 0, hh);
            diffusion.applyRows(st, fr, p, 0, hh);
        }
        float[] c = new float[w];
        for (int x = 0; x < w; x++) c[x] = st.z[4 * w + x] - z0[4 * w + x];
        return c;
    }

    /** The review's surviving mutants (5b review, F6): one line per rule. */
    static void reviewSurvivors() {
        // SD-1: the keep margin divides every threshold by 1 - m (m 0.5: a depression 4.5 deep over 64 nodes stays lake).
        ErosionParameters km = ErosionParameters.builder().set("lakeKeepMargin", "0.5").set("lakeMinDepth", "8").set("lakeMinArea", "9216")
            .set("tarnMinDepth", "20").set("shallowLakeAreaFactor", "4").build();
        boolean kept = km.isLakeKept(4.5, 64, 144.0) && !km.isLakeKept(3.9, 64, 144.0) && !km.isLake(4.5, 64, 144.0);
        report("5b keep margin: a former lake keeps every threshold divided by 1 - lakeKeepMargin", kept,
            "4.5 deep kept " + km.isLakeKept(4.5, 64, 144.0) + ", 3.9 deep kept " + km.isLakeKept(3.9, 64, 144.0) + ", 4.5 deep new " + km.isLake(4.5, 64, 144.0));
        // SD-15, SD-16: parameter guards.
        boolean margin1 = rejects("lakeKeepMargin", "1") && !rejects("lakeKeepMargin", "0.99");
        boolean unstable = rejects2("hillslopeRhoMax", "0.95", "diffusion", "0.08") && !rejects2("hillslopeRhoMax", "0.85", "diffusion", "0.08");
        report("5b parameter guards: lakeKeepMargin 1 rejected; a hillslope flux beyond the explicit step's bound rejected", margin1 && unstable,
            "margin 1 rejected " + margin1 + ", rhoMax 0.95 at diffusion 0.08 rejected " + unstable);
        // SD-20: a lake at or under its kept depth takes nothing (cap 0, never negative).
        ErosionParameters dp = ErosionParameters.builder().build();
        double shallow = SedimentTransport.lakeCap(dp, 10, 25.0);
        double deep = SedimentTransport.lakeCap(dp, 10, 200.0);
        report("5b lake cap: a lake whose mean depth is at or under the kept depth has cap 0", shallow == 0.0 && deep > 0.0,
            "mean 2.5: " + shallow + ", mean 20: " + deep);
        // SD-3, SD-4: the ledger stops the solve when it does not close (a negative supply) or is not finite (NaN).
        report("5b ledger fail-stop: an unbalanced pass and a NaN in the books stop the solve", ledgerStops(-5f) && ledgerStops(Float.NaN),
            "unbalanced " + ledgerStops(-5f) + ", NaN " + ledgerStops(Float.NaN));
        // SD-6: no shoal within FROZEN_BAND of a wall node.
        report("5b shoals: a sea floor node within the frozen band of a wall takes no shoal", seaFloorBand(false) && !seaFloorBand(true),
            "without wall " + seaFloorBand(false) + ", with wall " + seaFloorBand(true));
        // SD-21: at a re-flood, fill on nodes that leave the lake is set loose where they lie.
        report("5b re-flood: nodes that leave a lake at a re-flood keep no fill; it is set loose where they lie", refloodLeaves(), "");
        // SD-7, SD-9, SD-11: reader on hand-made forms.
        readerSurvivors();
    }

    static boolean rejects(String k, String v) {
        try {
            ErosionParameters.builder().set(k, v).build();
            return false;
        } catch (IllegalArgumentException e) {
            return true;
        }
    }

    static boolean rejects2(String k, String v, String k2, String v2) {
        try {
            ErosionParameters.builder().set(k, v).set(k2, v2).build();
            return false;
        } catch (IllegalArgumentException e) {
            return true;
        }
    }

    /** One pass on a land slope (one row falling to a base node) with supply 5 at node 6 and the given supply at node 9 (upstream). */
    static boolean ledgerStops(float bad) {
        int w = 12;
        Lattice lat = new Lattice(w, 3, 12.0);
        float[] z0 = new float[lat.size];
        byte[] land = new byte[lat.size];
        float[] k = new float[lat.size];
        float[] rain = new float[lat.size];
        Arrays.fill(k, 1f);
        Arrays.fill(rain, 1f);
        for (int x = 0; x < w; x++) {
            z0[w + x] = x == 0 ? 60f : 100f + 10f * x;
            z0[x] = z0[w + x] + 80f;
            z0[2 * w + x] = z0[w + x] + 80f;
            land[w + x] = (byte) (x > 0 && x < w - 1 ? 1 : 0);
        }
        ErosionParameters p = ErosionParameters.builder().set("transportCoefficient", "1e9").set("seaDepositShare", "0").build();
        ErosionState st = new ErosionState(lat, z0, land, k, rain, 63.0);
        st.initSlopeLimits(p);
        SedimentTransport.init(st, p);
        st.supply.set(w + 6, 5f);
        st.supply.set(w + 9, bad);
        try (RowParallel par = new RowParallel(1, null, SolveControl.NONE)) {
            FlowRouting fr = route(st, p, par);
            new SedimentTransport(lat).apply(st, fr, p, new SedimentTransport.Report(), par);
            return false;
        } catch (IllegalStateException e) {
            return e.getMessage() != null && e.getMessage().contains("ledger");
        }
    }

    /** A sea floor node (base node held at sea level over ground below it), with or without a wall node two nodes off. */
    static boolean seaFloorBand(boolean wall) {
        int w = 9;
        Lattice lat = new Lattice(w, 9, 12.0);
        float[] z0 = new float[lat.size];
        byte[] land = new byte[lat.size];
        float[] k = new float[lat.size];
        float[] rain = new float[lat.size];
        Arrays.fill(k, 1f);
        Arrays.fill(rain, 1f);
        Arrays.fill(z0, 50f);
        ErosionState st = new ErosionState(lat, z0, land, k, rain, 63.0);
        int c = 4 * w + 4;
        st.z[c] = 63f;
        if (wall) st.flags[4 * w + 6] |= NodeFlags.WALL;
        return SedimentTransport.seaFloor(st, c);
    }

    /**
     * A lake of 30 nodes (level 170) whose five west nodes have their bed at 168 (fill 0.5 each), the rest at 140 (fill 2);
     * its outlet is cut to 165: at the re-flood the five nodes leave the lake, their fill is set loose where they lie.
     */
    static boolean refloodLeaves() {
        ErosionParameters p = ErosionParameters.builder().build();
        int w = 40;
        Lattice lat = new Lattice(w, 5, 12.0);
        float[] z0 = new float[lat.size];
        byte[] land = new byte[lat.size];
        float[] k = new float[lat.size];
        float[] rain = new float[lat.size];
        Arrays.fill(k, 1f);
        Arrays.fill(rain, 1f);
        for (int x = 0; x < w; x++) {
            float m = x < 5 ? 200f : x < 10 ? 168f : x < 35 ? 140f : x == 35 ? 169.9f : 160f - x;
            for (int r = 0; r < 5; r++) z0[r * w + x] = r == 2 ? m : m + 80f;
            land[2 * w + x] = (byte) (x > 0 && x < w - 1 ? 1 : 0);
        }
        ErosionState st = new ErosionState(lat, z0, land, k, rain, 63.0);
        int outlet = 2 * w + 35;
        int id = st.addLake(170f, outlet);
        for (int x = 5; x < 35; x++) {
            int i = 2 * w + x;
            st.flags[i] |= NodeFlags.LAKE;
            st.lakeId.set(i, id);
            st.z[i] = 170f + (35 - x) * 1e-3f;
        }
        st.flags[outlet] |= NodeFlags.LAKE_OUTLET;
        st.initSlopeLimits(p);
        SedimentTransport.init(st, p);
        for (int x = 5; x < 35; x++) st.lakeBedFill.set(2 * w + x, x < 10 ? 0.5f : 2f);
        st.z[outlet] = 165f;
        new LakeEvolution(lat).update(st, p);
        boolean ok = true;
        int left = 0;
        for (int x = 5; x < 10; x++) {
            int i = 2 * w + x;
            if ((st.flags[i] & NodeFlags.LAKE) != 0) continue;
            left++;
            ok &= st.lakeBedFill.get(i) == 0f && st.supply.get(i) == 0.5f;
        }
        return ok && left == 5;
    }

    /**
     * The reader on hand-made forms (sea level 40): a node raised a block or more (DEPOSIT) takes the floor rule (SD-7) and
     * the reader reports the alluvium at the nearest node (SD-9); a deep sea block the shoal lifts to just under sea level is
     * held at sea level - edgeDepth (SD-11).
     */
    static void readerSurvivors() {
        ReadParameters rp = new ReadParameters();
        for (String[] q : GateFixtures.READ) rp.set(q[0], q[1]);
        int nn = GateFixtures.FLAT_N;
        StoredForm.Header h = new StoredForm.Header(0.0, 0.0, GateFixtures.FLAT_SPACING, nn, nn, GateFixtures.FLAT_SEA, rp);
        int n = nn * nn;
        float[] dz = new float[n];
        float[] zf = new float[n];
        byte[] flags = new byte[n];
        short[] lake = new short[n];
        byte[] rk = new byte[n];
        byte[] alluvium = new byte[n];
        byte[] flags2 = new byte[n];
        for (int j = 0; j < nn; j++) {
            for (int i = 0; i < nn; i++) {
                int q = j * nn + i;
                if (i < 64) {
                    flags[q] = StoredForm.OCEAN;
                    dz[q] = 30f;
                    zf[q] = 30f;
                    flags2[q] = StoredForm.RAISED;
                    alluvium[q] = (byte) 120;
                } else {
                    flags[q] = StoredForm.OWNED;
                    zf[q] = 45f;
                    if (i >= 96) {
                        flags2[q] = (byte) (StoredForm.DEPOSIT | StoredForm.RAISED);
                        alluvium[q] = 8;
                        zf[q] = 50f;
                    }
                }
            }
        }
        StoredForm.Tile[] tiles = StoredForm.buildTiles(h, dz, zf, flags, lake, rk, alluvium, flags2);
        ChannelVectors none = ChannelVectors.of(new int[] { 0 }, new float[0], new float[0], new float[0], new float[0], new float[0],
            new int[0], new int[0], new byte[0], new float[0], new int[0], 0.0, 0.0, 1, 1, new int[2], new int[0]);
        StoredForm form = new StoredForm(h, tiles, none);
        FluvialReader r = new FluvialReader(h, form.source(), none);
        BlockSample a = new BlockSample();
        BlockSample c = new BlockSample();
        r.sample(800, 500, 45.0, a);
        r.sample(510, 500, 30.0, c);
        boolean floor = a.height > 46.0 && a.landform == BlockSample.DEPOSIT;
        report("5b reader deposit floor: a block among deposit nodes takes the floor rule toward their planed surface", floor,
            String.format(java.util.Locale.ROOT, "base 45, deposit surface 50: %.3f lf %d", a.height, a.landform));
        report("5b reader alluvium: the alluvium of the nearest node in blocks", a.alluvium == 2.0, "alluvium " + a.alluvium);
        double held = GateFixtures.FLAT_SEA - rp.edgeDepth;
        report("5b sea stays sea, deep: a sea block the shoal lifts toward sea level is held at sea level - edgeDepth", c.height == held && c.landform == BlockSample.SEA,
            String.format(java.util.Locale.ROOT, "base 30: %.3f lf %d (held %.1f)", c.height, c.landform, held));
    }

    static void relevelMarksLakes() {
        float[] sills = { 170.4f, 170.0005f };
        int[] relevelled = new int[2];
        boolean[] changed = new boolean[2];
        int w = 22;
        for (int c = 0; c < 2; c++) {
            ErosionParameters p = ErosionParameters.builder().build();
            Lattice lat = new Lattice(w, 5, 12.0);
            float[] z0 = new float[lat.size];
            byte[] land = new byte[lat.size];
            float[] k = new float[lat.size];
            float[] rain = new float[lat.size];
            java.util.Arrays.fill(k, 1f);
            java.util.Arrays.fill(rain, 1f);
            for (int x = 0; x < w; x++) {
                float m = x < 5 ? 210f - x : x < 15 ? 150f : x == 15 ? 170f : 160f - x;
                for (int r = 0; r < 5; r++) z0[r * w + x] = r == 2 ? m : m + 80f;
                land[2 * w + x] = (byte) (x > 0 && x < w - 1 ? 1 : 0);
            }
            ErosionState st = new ErosionState(lat, z0, land, k, rain, 63.0);
            int outlet = 2 * w + 15;
            int id = st.addLake(170f, outlet);
            for (int x = 5; x < 15; x++) {
                int i = 2 * w + x;
                st.flags[i] |= NodeFlags.LAKE;
                st.lakeId.set(i, id);
                st.z[i] = sills[c] + (15 - x) * 1e-4f;
            }
            st.flags[outlet] |= NodeFlags.LAKE_OUTLET;
            st.z[outlet] = sills[c];
            st.initSlopeLimits(p);
            st.lakesChanged = false;
            relevelled[c] = new LakeEvolution(lat).relevel(st);
            changed[c] = st.lakesChanged;
        }
        report("5b re-levelling marks the lakes changed: a tarn whose sill stands 0.4 above its level is re-levelled and the lakes are marked changed; at 0.0005 above neither",
            relevelled[0] == 1 && changed[0] && relevelled[1] == 0 && !changed[1],
            "0.4: re-levelled " + relevelled[0] + ", changed " + changed[0] + "; 0.0005: re-levelled " + relevelled[1] + ", changed " + changed[1]);
    }

    /**
     * Rules 1 and 2 by hand ({@link ErosionSolver#rescaleLakes}; the lakes are marked changed): a lake of 30 nodes (bed 150, level 170, outlet 35) after a rescale. (a) One node's fill reaches 0.5
     * above level - lakeFillDepth: it keeps exactly level - lakeFillDepth - bed, the 0.5 is set loose at the outlet, the
     * others keep theirs. (b) The rescale raised the beds by 10 (volume 300, cap 75) under fill 19.5 + 29 x 3: the high node
     * is cut to 9, then the lake to its cap; all that is removed is set loose at the outlet, nothing at the lake's nodes.
     */
    static void rescaleCutBack() {
        ErosionParameters p = ErosionParameters.builder().build();
        double[] removed = new double[2];
        double[] atOutlet = new double[2];
        double[] atNodes = new double[2];
        double[] total = new double[2];
        double[] highest = new double[2];
        float[] first = new float[2];
        float[] other = new float[2];
        boolean[] marked = new boolean[2];
        for (int c = 0; c < 2; c++) {
            int w = 40;
            Lattice lat = new Lattice(w, 3, 12.0);
            float[] z0 = new float[lat.size];
            byte[] land = new byte[lat.size];
            float[] k = new float[lat.size];
            float[] rain = new float[lat.size];
            Arrays.fill(k, 1f);
            Arrays.fill(rain, 1f);
            for (int x = 0; x < w; x++) {
                z0[w + x] = x < 5 ? 200f : x < 35 ? 150f : x == 35 ? 169.9f : 160f - x;
                z0[x] = z0[w + x] + 80f;
                z0[2 * w + x] = z0[w + x] + 80f;
                land[w + x] = (byte) (x > 0 && x < w - 1 ? 1 : 0);
            }
            ErosionState st = new ErosionState(lat, z0, land, k, rain, 63.0);
            int outlet = w + 35;
            int id = st.addLake(170f, outlet);
            for (int x = 5; x < 35; x++) {
                st.flags[w + x] |= NodeFlags.LAKE;
                st.lakeId.set(w + x, id);
            }
            st.flags[outlet] |= NodeFlags.LAKE_OUTLET;
            st.initSlopeLimits(p);
            SedimentTransport.init(st, p);
            if (c == 1) for (int x = 5; x < 35; x++) st.z0[w + x] += 10f;
            for (int x = 5; x < 35; x++) st.lakeBedFill.set(w + x, c == 0 ? 2f : 3f);
            st.lakeBedFill.set(w + 5, 19.5f);
            st.lakesChanged = false;
            ErosionSolver.Result result = new ErosionSolver.Result();
            ErosionSolver.rescaleLakes(st, p, result);
            removed[c] = result.sediment.rescaleCutBack;
            marked[c] = st.lakesChanged;
            atOutlet[c] = st.supply.get(outlet);
            double hi = Double.NEGATIVE_INFINITY;
            for (int x = 5; x < 35; x++) {
                atNodes[c] += st.supply.get(w + x);
                total[c] += st.lakeBedFill.get(w + x);
                hi = Math.max(hi, st.z0[w + x] + st.lakeBedFill.get(w + x));
            }
            highest[c] = hi;
            first[c] = st.lakeBedFill.get(w + 5);
            other[c] = st.lakeBedFill.get(w + 6);
        }
        boolean a = marked[0] && marked[1] && first[0] == 19f && other[0] == 2f && Math.abs(removed[0] - 0.5) <= 1e-6 && atOutlet[0] == 0.5f && atNodes[0] == 0.0;
        boolean b = Math.abs(total[1] - 75.0) <= 1e-3 && Math.abs(removed[1] - (19.5 + 87.0 - total[1])) <= 1e-3
            && Math.abs(atOutlet[1] - removed[1]) <= 1e-3 && atNodes[1] == 0.0 && highest[1] <= 169.0 + 1e-4;
        report("5b rescale of lakes: marks the lakes changed; fill above level - lakeFillDepth is cut to it, then a lake over its cap at the new volume to the cap; all removed is set loose at the outlet",
            a && b, String.format(java.util.Locale.ROOT, "lakes marked changed %b %b; (a) high node %.3f, other %.3f, removed %.3f, at the outlet %.3f, at the nodes %.3f; (b) fill %.3f (cap 75), removed %.3f, at the outlet %.3f, at the nodes %.3f, highest fill top %.3f",
                marked[0], marked[1], first[0], other[0], removed[0], atOutlet[0], atNodes[0], total[1], removed[1], atOutlet[1], atNodes[1], highest[1]));
    }

    /**
     * Rule 3 by hand: the rounding-pit fill on a slope with a three-node pit and a lake node beside it (alluvium 0.5 on every
     * node): every raised node that is not lake gains its raise in alluvium, exactly; the lake node and every node not
     * raised keep 0.5.
     */
    static void pitFillAlluvium() {
        int w = 9;
        int h = 7;
        Lattice lat = new Lattice(w, h, 8.0);
        float[] z0 = new float[w * h];
        byte[] land = new byte[w * h];
        float[] one = new float[w * h];
        Arrays.fill(one, 1f);
        for (int j = 0; j < h; j++) {
            for (int i = 0; i < w; i++) {
                z0[j * w + i] = 70f + 2f * i;
                land[j * w + i] = 1;
            }
        }
        ErosionState st = new ErosionState(lat, z0, land, one, one, 63.0);
        int[] pit = { 2 * w + 3, 2 * w + 4, 3 * w + 3 };
        for (int i : pit) st.z[i] = 60f;
        int lake = 3 * w + 4;
        st.z[lake] = 60f;
        st.flags[lake] |= NodeFlags.LAKE;
        st.alluvium = new float[w * h];
        Arrays.fill(st.alluvium, 0.5f);
        float[] before = st.z.clone();
        boolean[] touched = new boolean[w * h];
        long raised;
        try (RowParallel parallel = new RowParallel(1)) {
            raised = ErosionSolver.unpit(st, ErosionParameters.builder().build(), parallel, touched);
        }
        int wrong = 0;
        int gained = 0;
        boolean lakeRaised = st.z[lake] != before[lake];
        for (int i = 0; i < w * h; i++) {
            float expect = st.z[i] != before[i] && i != lake ? 0.5f + (float) ((double) st.z[i] - before[i]) : 0.5f;
            if (st.alluvium[i] != expect) wrong++;
            if (st.alluvium[i] > 0.5f) gained++;
        }
        report("5b rounding-pit fill under forcing B: a raised node that is not lake gains its raise in alluvium, exactly; lake nodes and the rest keep theirs",
            wrong == 0 && gained == 3 && lakeRaised && raised == 4, "raised " + raised + ", alluvium gained on " + gained + ", lake node raised " + lakeRaised + ", wrong " + wrong);
    }

    /**
     * The keep margin on a hand-made tarn (10 nodes, bed 150, level 170.5: 20.5 deep against tarnMinDepth 20) whose outlet is
     * cut, so the lake update re-floods it lower. Margin 0.1: cut 1.5 (19 deep) it stays a lake at the new level; cut 3 (17.5
     * deep, under 20 - 2) it becomes a filled basin. Margin 0 (revision 5a): cut 1.5 already fills it. A basin 19 deep that
     * was never a lake is no lake at conditioning with the margin on, which gives margin 0's result (no new lake by it).
     */
    static void lakeKeepMargin() {
        double[][] cases = { { 0.1, 1.5 }, { 0.1, 3.0 }, { 0.0, 1.5 } };
        boolean[] lake = new boolean[cases.length];
        float[] level = new float[cases.length];
        int[] lakeNodes = new int[cases.length];
        int[] filledNodes = new int[cases.length];
        int[] dirty = new int[cases.length];
        int w = 22;
        for (int c = 0; c < cases.length; c++) {
            ErosionParameters p = ErosionParameters.builder().set("lakeKeepMargin", Double.toString(cases[c][0])).build();
            Lattice lat = new Lattice(w, 5, 12.0);
            float[] z0 = new float[lat.size];
            byte[] land = new byte[lat.size];
            float[] k = new float[lat.size];
            float[] rain = new float[lat.size];
            Arrays.fill(k, 1f);
            Arrays.fill(rain, 1f);
            for (int x = 0; x < w; x++) {
                float m = x < 5 ? 200f : x < 15 ? 150f : x == 15 ? 170.4f : 160f - x;
                for (int r = 0; r < 5; r++) z0[r * w + x] = r == 2 ? m : m + 80f;
                land[2 * w + x] = (byte) (x > 0 && x < w - 1 ? 1 : 0);
            }
            ErosionState st = new ErosionState(lat, z0, land, k, rain, 63.0);
            int outlet = 2 * w + 15;
            int id = st.addLake(170.5f, outlet);
            for (int x = 5; x < 15; x++) {
                int i = 2 * w + x;
                st.flags[i] |= NodeFlags.LAKE;
                st.lakeId.set(i, id);
                st.z[i] = 170.5f + (15 - x) * 1e-3f;
            }
            st.flags[outlet] |= NodeFlags.LAKE_OUTLET;
            st.initSlopeLimits(p);
            st.z[outlet] = (float) (170.5 - cases[c][1]);
            dirty[c] = new LakeEvolution(lat).update(st, p);
            for (int x = 5; x < 15; x++) {
                int i = 2 * w + x;
                if ((st.flags[i] & NodeFlags.LAKE) != 0) lakeNodes[c]++;
                if ((st.flags[i] & NodeFlags.FILLED) != 0) filledNodes[c]++;
            }
            lake[c] = lakeNodes[c] == 10;
            level[c] = lakeNodes[c] > 0 ? st.lakeLevel[st.lakeId.get(2 * w + 10)] : Float.NaN;
        }
        boolean kept = lake[0] && Math.abs(level[0] - 169.0f) < 0.01f && filledNodes[0] == 0;
        boolean cut3 = !lake[1] && lakeNodes[1] == 0 && filledNodes[1] == 10;
        boolean today = !lake[2] && lakeNodes[2] == 0 && filledNodes[2] == 10;
        boolean allDirty = dirty[0] == 1 && dirty[1] == 1 && dirty[2] == 1;
        // A basin 19 deep that never was a lake: conditioning with the margin on makes no lake and gives margin 0's result.
        ErosionState[] fresh = new ErosionState[2];
        for (int c = 0; c < 2; c++) {
            ErosionParameters p = ErosionParameters.builder().set("lakeKeepMargin", c == 0 ? "0.1" : "0").build();
            Lattice lat = new Lattice(w, 5, 12.0);
            float[] z0 = new float[lat.size];
            byte[] land = new byte[lat.size];
            float[] k = new float[lat.size];
            float[] rain = new float[lat.size];
            Arrays.fill(k, 1f);
            Arrays.fill(rain, 1f);
            for (int x = 0; x < w; x++) {
                float m = x < 5 ? 200f : x < 15 ? 150f : x == 15 ? 169.0f : 160f - x;
                for (int r = 0; r < 5; r++) z0[r * w + x] = r == 2 ? m : m + 80f;
                land[2 * w + x] = (byte) (x > 0 && x < w - 1 ? 1 : 0);
            }
            fresh[c] = new ErosionState(lat, z0, land, k, rain, 63.0);
            fresh[c].initSlopeLimits(p);
            HydrologicalConditioner.condition(fresh[c], p, SolveControl.NONE);
        }
        int freshLake = 0;
        for (int x = 5; x < 15; x++) if ((fresh[0].flags[2 * w + x] & NodeFlags.LAKE) != 0) freshLake++;
        boolean noNew = freshLake == 0 && Arrays.equals(fresh[0].flags, fresh[1].flags) && Arrays.equals(fresh[0].z, fresh[1].z);
        report("5b lake keep margin (default 0.1): a tarn 20.5 deep cut by 1.5 stays a lake at margin 0.1, cut by 3 becomes a filled basin; margin 0 fills it at 1.5 (5a); "
            + "a basin 19 deep that never was a lake is no lake at conditioning with the margin on (margin 0's result)",
            kept && cut3 && today && allDirty && noNew && ErosionParameters.builder().build().lakeKeepMargin == 0.1,
            String.format(java.util.Locale.ROOT, "re-flooded %d %d %d; margin 0.1 cut 1.5: %d lake / %d filled, level %.3f; cut 3: %d / %d; margin 0 cut 1.5: %d / %d; never a lake, 19 deep: %d lake nodes, conditioning equal to margin 0 %b",
                dirty[0], dirty[1], dirty[2], lakeNodes[0], filledNodes[0], level[0], lakeNodes[1], filledNodes[1], lakeNodes[2], filledNodes[2], freshLake, noNew));
    }

    /**
     * The keep margin where a re-flooded lake has more than lakeMaxArms arms and is trimmed: a plus-shaped lake (centre 5 x 5,
     * four arms 5 wide and 11 long, 245 nodes at spacing 12: larger than starFillMaxArea, under the shallow-lake area), level
     * 150, its deepest node 7.6 deep, arms 3 deep, the west arm 2 deep. Its outlet at the east end is cut by 0.1, so the
     * update re-floods it at 149.9 (deepest 7.5, under lakeMinDepth 8, over 8 less 10 %) and trims its shallowest arm. With
     * margin 0.1 the trimmed lake stays a lake (centre and east tip lake, west tip filled); with margin 0 it is filled whole.
     */
    static void lakeKeepMarginStar() {
        double[] margins = { 0.1, 0.0 };
        boolean[] centreLake = new boolean[2];
        boolean[] eastLake = new boolean[2];
        boolean[] westFilled = new boolean[2];
        int[] lakeNodes = new int[2];
        int n = 41;
        int c0 = 20;
        // Each arm has 7 rows of 5 beyond half the radius, enough to count in the trim.
        int radius = 13;
        for (int c = 0; c < 2; c++) {
            ErosionParameters p = ErosionParameters.builder().set("lakeKeepMargin", Double.toString(margins[c])).build();
            Lattice lat = new Lattice(n, n, 12.0);
            float[] z0 = new float[lat.size];
            byte[] land = new byte[lat.size];
            float[] k = new float[lat.size];
            float[] rain = new float[lat.size];
            Arrays.fill(k, 1f);
            Arrays.fill(rain, 1f);
            Arrays.fill(z0, 200f);
            for (int z = 1; z < n - 1; z++) for (int x = 1; x < n - 1; x++) land[z * n + x] = 1;
            boolean[] plus = new boolean[lat.size];
            for (int z = 0; z < n; z++) {
                for (int x = 0; x < n; x++) {
                    boolean centre = Math.abs(x - c0) <= 2 && Math.abs(z - c0) <= 2;
                    boolean armX = Math.abs(z - c0) <= 2 && Math.abs(x - c0) <= radius;
                    boolean armZ = Math.abs(x - c0) <= 2 && Math.abs(z - c0) <= radius;
                    if (!centre && !armX && !armZ) continue;
                    int i = z * n + x;
                    plus[i] = true;
                    z0[i] = centre ? 146f : x < c0 - 2 ? 148f : 147f;
                }
            }
            z0[c0 * n + c0] = 142.4f;
            int exitX = c0 + radius + 1;
            int outlet = c0 * n + exitX;
            z0[outlet] = 149.95f;
            for (int x = exitX + 1; x < n; x++) z0[c0 * n + x] = 140f - (x - exitX - 1);
            ErosionState st = new ErosionState(lat, z0, land, k, rain, 63.0);
            int id = st.addLake(150f, outlet);
            for (int i = 0; i < lat.size; i++) {
                if (!plus[i]) continue;
                st.flags[i] |= NodeFlags.LAKE;
                st.lakeId.set(i, id);
                st.z[i] = 150f + (Math.abs(i % n - exitX) + Math.abs(i / n - c0)) * 1e-4f;
            }
            st.flags[outlet] |= NodeFlags.LAKE_OUTLET;
            st.initSlopeLimits(p);
            st.z[outlet] = 149.9f;
            new LakeEvolution(lat).update(st, p);
            for (int i = 0; i < lat.size; i++) if (plus[i] && (st.flags[i] & NodeFlags.LAKE) != 0) lakeNodes[c]++;
            centreLake[c] = (st.flags[c0 * n + c0] & NodeFlags.LAKE) != 0;
            eastLake[c] = (st.flags[c0 * n + c0 + radius] & NodeFlags.LAKE) != 0;
            westFilled[c] = (st.flags[c0 * n + c0 - radius] & NodeFlags.FILLED) != 0;
        }
        boolean ok = centreLake[0] && eastLake[0] && westFilled[0] && lakeNodes[0] > 0 && lakeNodes[0] < 245
            && !centreLake[1] && lakeNodes[1] == 0;
        report("5b lake keep margin, star lake: a re-flooded lake with 4 arms 7.5 deep (lakeMinDepth 8) is trimmed to 3 and kept by margin 0.1; margin 0 fills it",
            ok, String.format(java.util.Locale.ROOT, "margin 0.1: %d lake nodes, centre lake %b, east tip lake %b, west tip filled %b; margin 0: %d lake nodes, centre lake %b",
                lakeNodes[0], centreLake[0], eastLake[0], westFilled[0], lakeNodes[1], centreLake[1]));
    }

    static boolean noRasters(StoredForm sf) {
        for (StoredForm.Tile t : sf.tiles) if (t != null && (t.alluvium != null || t.flags2 != null || t.landLaid != null)) return false;
        return true;
    }

    /** The sediment ledger closes every step and every term is in use. */
    static void ledger(HydrologySolver.Detailed d) {
        SedimentTransport.Report r = d.solve.sediment;
        boolean ok = r.steps == 30 && r.released > 0.0 && r.deposited > 0.0 && r.exported > 0.0 && r.largestResidual <= 1e-3
            && Math.abs(r.released - r.deposited - r.lakeFill - r.exported) <= 1e-3 * r.released && r.seaShoal <= r.exported;
        report("5b ledger: set loose = laid + lake fill + exported every step (largest residual <= 0.001), all terms used", ok,
            String.format(java.util.Locale.ROOT, "steps %d, set loose %.1f, laid %.1f, lake fill %.1f, exported %.1f (shoals %.1f), residual %.2g",
                r.steps, r.released, r.deposited, r.lakeFill, r.exported, r.seaShoal, r.largestResidual));
    }

    /** Alluvium, deposits, lake fills and shoals are finite and never negative; fills and shoals keep their water. */
    static void layer(HydrologySolver.Detailed d) {
        ErosionState st = d.state;
        ErosionParameters p = ErosionParameters.builder().build();
        int bad = 0;
        int lakeHigh = 0;
        int shoalHigh = 0;
        int filled = 0;
        int shoals = 0;
        float[] bed = st.bed();
        for (int i = 0; i < st.lattice.size; i++) {
            if (!(st.alluvium[i] >= 0f) || !(st.deposited.get(i) >= 0f) || !(st.lakeBedFill.get(i) >= 0f) || !(st.seaFill.get(i) >= 0f)) bad++;
            if ((st.flags[i] & NodeFlags.LAKE) != 0 && st.lakeBedFill.get(i) > 0f) {
                filled++;
                if (bed[i] + st.lakeBedFill.get(i) > st.lakeLevel[st.lakeId.get(i)] - p.lakeFillDepth + 1e-3) lakeHigh++;
            }
            if (st.seaFill.get(i) > 0f) {
                shoals++;
                if (st.z0[i] + st.seaFill.get(i) > st.seaLevel - p.seaShoalDepth + 1e-3) shoalHigh++;
            }
            if (st.lakeBedFill.get(i) > 0f && (st.flags[i] & NodeFlags.LAKE) == 0) bad++;
        }
        report("5b layer: alluvium, deposits, lake fills and shoals finite and >= 0; fills <= level - lakeFillDepth; shoals <= sea - seaShoalDepth",
            bad == 0 && lakeHigh == 0 && shoalHigh == 0 && filled > 0 && shoals > 0,
            bad + " bad, " + filled + " lake nodes filled (" + lakeHigh + " too high), " + shoals + " shoal nodes (" + shoalHigh + " too high)");
    }

    /** The stored rasters: alluvium quantised from the layer, DEPOSIT exactly where a block or more was laid, RAISED where any. */
    static void stored(HydrologySolver.Detailed d) {
        ErosionState st = d.state;
        Lattice lat = st.lattice;
        int w = lat.width;
        int wrong = 0;
        int deposits = 0;
        int checked = 0;
        for (int i = 0; i < lat.size; i++) {
            int x = i % w;
            int z = i / w;
            StoredForm.Tile t = d.result.stored.source().tile(x / StoredForm.TILE, z / StoredForm.TILE);
            if (t == null) continue;
            int e = (z % StoredForm.TILE + StoredForm.APRON_LO) * StoredForm.EDGE + x % StoredForm.TILE + StoredForm.APRON_LO;
            boolean active = st.active(i);
            boolean lake = (st.flags[i] & NodeFlags.LAKE) != 0;
            float h = !active ? st.seaFill.get(i) : lake ? st.lakeBedFill.get(i) : st.alluvium[i];
            float laid = !active ? st.seaFill.get(i) : lake ? st.lakeBedFill.get(i) : st.deposited.get(i);
            int q = (int) Math.min(255L, Math.round(h / StoredForm.ALLUVIUM_QUANTUM));
            int a = t.alluvium == null ? 0 : t.alluvium[e] & 0xff;
            int g = t.flags2 == null ? 0 : t.flags2[e];
            boolean dep = laid >= 1f && active && !lake;
            if (dep) deposits++;
            if (a != q || ((g & StoredForm.DEPOSIT) != 0) != dep || ((g & StoredForm.RAISED) != 0) != (laid > 0f)) wrong++;
            if (dep && t.zFinal == null) wrong++;
            float storedLaid = t.landLaid == null ? 0f : t.landLaid[e];
            float expectedLaid = (t.flags[e] & (StoredForm.OCEAN | StoredForm.LAKE | StoredForm.OUTSIDE)) == 0
                ? st.deposited.get(i) : 0f;
            if (Float.floatToRawIntBits(storedLaid) != Float.floatToRawIntBits(expectedLaid)) wrong++;
            checked++;
        }
        report("5b stored: alluvium raster = layer in quarter blocks, DEPOSIT = laid >= 1 block on a land node (zFinal present), RAISED = laid > 0, and landLaid is the exact surviving land thickness",
            wrong == 0 && deposits > 0, wrong + " wrong of " + checked + " stored nodes, " + deposits + " deposit nodes");
    }

    /** Exercise the float independently of the quarter-block cover, including an apron-only tile. */
    static void laidFloatRaster() {
        int width = 2 * StoredForm.TILE + 1, start = StoredForm.TILE;
        StoredForm.Header h = new StoredForm.Header(0, 0, 1, width, 1, 0, new ReadParameters());
        float[] zero = new float[width], deposited = new float[width];
        byte[] flags = new byte[width], rock = new byte[width], packedCover = new byte[width];
        Arrays.fill(flags, (byte) StoredForm.OWNED);
        short[] lake = new short[width];
        // Equal total cover in the first two entries comes from different histories.
        float[] remaining = {1f, 0f, 1.1875f, 1.0625f, 1.125f, 63f, 64f, 1f};
        float[] laid = {1f, 2f, 0.1875f, 0.0625f, 0.125f, 2f, 1f, 64.0625f};
        for (int c = 0; c < laid.length; c++) {
            deposited[start + c] = laid[c];
            packedCover[start + c] = (byte) Math.min(255L, Math.round((remaining[c] + laid[c]) / StoredForm.ALLUVIUM_QUANTUM));
        }
        int k = start + laid.length;
        flags[k] |= StoredForm.OCEAN;
        flags[k + 1] |= StoredForm.LAKE;
        flags[k + 2] |= (byte) StoredForm.OUTSIDE;
        deposited[k] = deposited[k + 1] = deposited[k + 2] = 0.375f;
        StoredForm.Tile[] on = StoredForm.buildTiles(h, zero, zero, flags, lake, rock, packedCover, null, SparseColumns.of(0f, deposited));
        int first = StoredForm.APRON_LO * StoredForm.EDGE + StoredForm.APRON_LO;
        boolean exact = on[1].landLaid != null && on[0].landLaid != null && on[2].landLaid == null;
        for (int c = 0; c < laid.length && exact; c++) {
            int entry = first + c;
            exact &= on[1].landLaid[entry] == laid[c] && on[1].alluvium[entry] == packedCover[start + c];
            if (c < StoredForm.APRON_HI) exact &= on[0].landLaid[entry + StoredForm.TILE] == laid[c];
        }
        if (exact) {
            for (int c = laid.length; c < laid.length + 3; c++) exact &= on[1].landLaid[first + c] == 0f;
            exact &= on[1].alluvium[first] == on[1].alluvium[first + 1];
        }
        report("5b exact laid float: solver thickness, apron copy, and absence", exact,
            "apron present " + (on[0].landLaid != null) + ", empty tile absent " + (on[2].landLaid == null));

        ChannelVectors none = ChannelVectors.of(new int[1], new float[0], new float[0], new float[0], new float[0], new float[0],
            new int[0], new int[0], new byte[0], new float[0], new int[0], 0, 0, 1, 1, new int[2], new int[0]);
        String hash = ContentHash.of(new StoredForm(h, on, none));
        deposited[start + 3] = Math.nextUp(deposited[start + 3]);
        StoredForm.Tile[] shifted = StoredForm.buildTiles(h, zero, zero, flags, lake, rock, packedCover, null, SparseColumns.of(0f, deposited));
        String changed = ContentHash.of(new StoredForm(h, shifted, none));
        report("5b exact laid hash: one float ulp moves content", !hash.equals(changed), hash + " -> " + changed);
    }

    /** The limited gate on the fixture island: what 5b changes lies in 5a's valley zone, widened by two nodes. */
    static void limited(HydrologySolver.Detailed on, HydrologySolver.Detailed off) {
        ErosionState a = off.state;
        ErosionState b = on.state;
        Lattice lat = a.lattice;
        int w = lat.width;
        int h = lat.height;
        float[] za = a.finalElevation();
        float[] zb = b.finalElevation();
        boolean[] zone = new boolean[lat.size];
        long changedA = 0;
        long changedB = 0;
        long active = 0;
        for (int i = 0; i < lat.size; i++) {
            if (!a.active(i)) continue;
            active++;
            if (Math.abs(za[i] - a.z0[i]) >= 0.5f) changedA++;
            if (Math.abs(zb[i] - b.z0[i]) >= 0.5f) changedB++;
            if (za[i] == a.z0[i] && (a.flags[i] & NodeFlags.LAKE) == 0 && (b.flags[i] & NodeFlags.LAKE) == 0) continue;
            int x = i % w;
            int z = i / w;
            for (int dz = -2; dz <= 2; dz++) {
                for (int dx = -2; dx <= 2; dx++) {
                    int xx = x + dx;
                    int zz = z + dz;
                    if (xx >= 0 && zz >= 0 && xx < w && zz < h) zone[zz * w + xx] = true;
                }
            }
        }
        long outside = 0;
        long raised = 0;
        long onChannel = 0;
        long lakeNodes = 0;
        for (int i = 0; i < lat.size; i++) {
            if (!b.active(i) || zone[i] || zb[i] == b.z0[i]) continue;
            outside++;
            if (zb[i] > b.z0[i]) raised++;
            if (on.solve.routing.area[i] >= 3.0e4) onChannel++;
            if ((b.flags[i] & NodeFlags.LAKE) != 0) lakeNodes++;
        }
        report("5b limited: no node changed outside 5a's valley zone (its changed nodes and lakes) widened by 2 nodes; share changed >= 0.5 within 2 points of 5a's",
            outside == 0 && Math.abs(changedB - changedA) <= 0.02 * active,
            String.format(java.util.Locale.ROOT, "%d outside (%d raised, %d on a channel, %d lake nodes); changed >= 0.5: 5a %.2f %%, 5b %.2f %%",
                outside, raised, onChannel, lakeNodes, 100.0 * changedA / active, 100.0 * changedB / active));
    }

    /** Lakes keep their outline (lake fill makes them shallower only). */
    static void lakes(HydrologySolver.Detailed on, HydrologySolver.Detailed off) {
        int differ = 0;
        int lakesA = 0;
        for (int i = 0; i < on.state.lattice.size; i++) {
            boolean la = (off.state.flags[i] & NodeFlags.LAKE) != 0;
            boolean lb = (on.state.flags[i] & NodeFlags.LAKE) != 0;
            if (la) lakesA++;
            if (la != lb) differ++;
        }
        report("5b lakes: the same lake nodes as 5a on the fixture island, lake count equal", differ == 0
            && on.state.lakeCount == off.state.lakeCount, differ + " of " + lakesA + " lake nodes differ; lakes " + off.state.lakeCount + " / " + on.state.lakeCount);
    }

    /** Every lake of the island holds at most its cap: lakeFillShare of its unfilled volume, mean depth kept. */
    static void lakeCaps(HydrologySolver.Detailed d) {
        ErosionState st = d.state;
        ErosionParameters p = ErosionParameters.builder().build();
        int lakes = st.lakeCount;
        int[] n = new int[lakes];
        double[] volume = new double[lakes];
        double[] filled = new double[lakes];
        float[] bed = st.bed();
        for (int i = 0; i < st.lattice.size; i++) {
            int id = st.lakeId.get(i);
            if (id < 0 || (st.flags[i] & NodeFlags.LAKE) == 0) continue;
            n[id]++;
            volume[id] += Math.max(0.0, (double) st.lakeLevel[id] - bed[i]);
            filled[id] += st.lakeBedFill.get(i);
        }
        int over = 0;
        int withFill = 0;
        StringBuilder b = new StringBuilder();
        for (int id = 0; id < lakes; id++) {
            if (n[id] == 0) continue;
            double cap = SedimentTransport.lakeCap(p, n[id], volume[id]);
            if (filled[id] > 0.0) withFill++;
            if (filled[id] > cap * (1.0 + 1e-5) + 1e-6) over++;
            b.append(String.format(java.util.Locale.ROOT, " [lake %d: %d nodes, mean depth %.2f -> %.2f, filled %.1f %% (cap %.1f %%)]", id, n[id],
                volume[id] / n[id], (volume[id] - filled[id]) / n[id], 100.0 * filled[id] / volume[id], 100.0 * cap / volume[id]));
        }
        SedimentTransport.Report r = d.solve.sediment;
        report("5b lake caps: every lake of the island holds at most lakeFillShare of its unfilled volume and keeps max(lakeKeepDepth, half) mean depth",
            over == 0 && withFill > 0 && r.lakesUnresolved == 0, over + " over, " + withFill + " with fill, unresolved " + r.lakesUnresolved
                + String.format(java.util.Locale.ROOT, ", passed through %.1f, resolutions capped %d;", r.passedThrough, r.lakesCapped) + b);
    }

    /**
     * Two hand-made lakes in a row: lake 1 (nodes 10 .. 39, bed bed1, level 170, outlet 40) below a land slope from the
     * west, lake 2 (nodes 44 .. 55, bed 100, level 140, outlet 56), land between and beyond falling to a base node;
     * transport capacity so large that land lays nothing. One sediment pass with supply a at land node 2 (an inflow from
     * the west) and b at lake node 20 (an inflow in the middle of lake 1). Returns the bed fill of the middle row.
     */
    static float[] lakeRun(ErosionParameters p, float bed1, float a, float b, SedimentTransport.Report report, float[] outletDeposit) {
        int w = 64;
        Lattice lat = new Lattice(w, 3, 12.0);
        float[] z0 = new float[lat.size];
        byte[] land = new byte[lat.size];
        float[] k = new float[lat.size];
        float[] rain = new float[lat.size];
        Arrays.fill(k, 1f);
        Arrays.fill(rain, 1f);
        for (int x = 0; x < w; x++) {
            float m = x < 10 ? 200f - 2f * x : x < 40 ? bed1 : x == 40 ? 169.9f : x < 44 ? 166f - 6f * (x - 41) : x < 56 ? 100f
                : x == 56 ? 139.9f : 136f - 6f * (x - 57);
            if (x == w - 1) m = 60f;
            z0[w + x] = m;
            z0[x] = m + 80f;
            z0[2 * w + x] = m + 80f;
            land[w + x] = (byte) (x > 0 && x < w - 1 ? 1 : 0);
        }
        ErosionState st = new ErosionState(lat, z0, land, k, rain, 63.0);
        st.initSlopeLimits(p);
        int[][] lakes = { { 10, 40, 170 }, { 44, 56, 140 } };
        for (int[] l : lakes) {
            int outlet = w + l[1];
            int id = st.addLake(l[2], outlet);
            for (int x = l[0]; x < l[1]; x++) {
                int i = w + x;
                st.flags[i] |= NodeFlags.LAKE;
                st.lakeId.set(i, id);
                st.z[i] = l[2] + (l[1] - x) * 1e-3f;
            }
            st.flags[outlet] |= NodeFlags.LAKE_OUTLET;
        }
        SedimentTransport.init(st, p);
        st.supply.set(w + 2, a);
        st.supply.set(w + 20, b);
        try (RowParallel par = new RowParallel(1, null, SolveControl.NONE)) {
            FlowRouting fr = route(st, p, par);
            new SedimentTransport(lat).apply(st, fr, p, report, par);
        }
        outletDeposit[0] = st.deposited.get(w + 40) + st.deposited.get(w + 56);
        return Arrays.copyOfRange(SparseColumns.plain(st.lakeBedFill), w, 2 * w);
    }

    /**
     * The lake rule on two hand-made lakes: a delta from each inflow, thinning with distance along the lake; proposals
     * linear in what arrives (two inflows lay the sum of each alone, so their order cannot matter); over its cap a lake lays
     * the same share of every node's proposal, keeps its mean depth and passes the rest on from its outlet, where it reaches
     * the next lake; a lake already shallower than lakeKeepDepth takes nothing and passes everything on.
     */
    static void lakeDelta() {
        ErosionParameters open = ErosionParameters.builder().set("transportCoefficient", "1e9").set("seaDepositShare", "0")
            .set("lakeFillShare", "1").set("lakeKeepDepth", "0").set("lakeKeepDepthShare", "0").build();
        ErosionParameters capped = ErosionParameters.builder().set("transportCoefficient", "1e9").set("seaDepositShare", "0").build();
        float[] o = new float[1];
        SedimentTransport.Report ra = new SedimentTransport.Report();
        float[] fa = lakeRun(open, 150f, 20f, 0f, ra, o);
        float[] fb = lakeRun(open, 150f, 0f, 20f, new SedimentTransport.Report(), o);
        float[] fab = lakeRun(open, 150f, 20f, 20f, new SedimentTransport.Report(), o);
        double[] third = new double[3];
        for (int x = 10; x < 40; x++) third[(x - 10) / 10] += fa[x];
        boolean thins = third[0] > third[1] && third[1] >= third[2] && third[2] < 0.01 * third[0] && third[0] > 0.0;
        double linear = 0.0;
        for (int x = 0; x < 64; x++) linear = Math.max(linear, Math.abs(fab[x] - fa[x] - fb[x]));
        boolean additive = linear <= 1e-4 && ra.passedThrough == 0.0;
        SedimentTransport.Report rc = new SedimentTransport.Report();
        float[] uncapped = lakeRun(open, 150f, 400f, 0f, new SedimentTransport.Report(), o);
        float[] fc = lakeRun(capped, 150f, 400f, 0f, rc, o);
        float outletLaid = o[0];
        double cap1 = SedimentTransport.lakeCap(capped, 30, 30 * 20.0);
        double cap2 = SedimentTransport.lakeCap(capped, 12, 12 * 40.0);
        double filled1 = 0.0;
        double filled2 = 0.0;
        double lo = Double.POSITIVE_INFINITY;
        double hi = Double.NEGATIVE_INFINITY;
        for (int x = 10; x < 40; x++) {
            filled1 += fc[x];
            if (uncapped[x] > 1e-3f) {
                double share = fc[x] / uncapped[x];
                lo = Math.min(lo, share);
                hi = Math.max(hi, share);
            }
        }
        for (int x = 44; x < 56; x++) filled2 += fc[x];
        boolean held = cap1 == 150.0 && filled1 <= cap1 * (1.0 + 1e-5) && filled1 >= 0.99 * cap1 && hi - lo <= 1e-4
            && (30 * 20.0 - filled1) / 30 >= 10.0 - 1e-4 && cap2 == 120.0 && filled2 >= 0.99 * cap2 && filled2 <= cap2 * (1.0 + 1e-5)
            && rc.lakesCapped == 2 && rc.passedThrough > 350.0 && outletLaid == 0f
            && Math.abs(rc.released - rc.deposited - rc.lakeFill - rc.exported) <= 1e-3 * rc.released;
        SedimentTransport.Report rs = new SedimentTransport.Report();
        float[] fs = lakeRun(capped, 167.5f, 50f, 50f, rs, o);
        double shallow = 0.0;
        double below = 0.0;
        for (int x = 10; x < 40; x++) shallow += fs[x];
        for (int x = 44; x < 56; x++) below += fs[x];
        boolean none = shallow == 0.0 && below > 99.0 && rs.lakesUnresolved == 0;
        report("5b lake delta: thinning from each inflow; two inflows lay the sum of each alone; over its cap one share of every proposal, mean depth kept, the rest passed on from the outlet into the next lake; a lake under lakeKeepDepth takes nothing",
            thins && additive && held && none, String.format(java.util.Locale.ROOT,
                "lake 1 fill by third from the inflow %.2f / %.2f / %.3f; two inflows vs the sum %.2g; capped: lake 1 %.1f of cap %.1f (share %.4f .. %.4f), lake 2 %.1f of cap %.1f, passed on %.1f, exported %.1f; shallow lake 1 fill %.2f, lake 2 below it %.1f",
                third[0], third[1], third[2], linear, filled1, cap1, lo, hi, filled2, cap2, rc.passedThrough, rc.exported, shallow, below));
    }

    /**
     * After a re-flood a lake over its cap at the new level (here: a lake of 30 nodes 20 deep holding 210, its cap 150)
     * keeps its cap, the same share on every node; the excess is set loose at the lake's outlet, none at its own nodes.
     */
    static void lakeCutBack() {
        ErosionParameters p = ErosionParameters.builder().build();
        int w = 40;
        Lattice lat = new Lattice(w, 3, 12.0);
        float[] z0 = new float[lat.size];
        byte[] land = new byte[lat.size];
        float[] k = new float[lat.size];
        float[] rain = new float[lat.size];
        Arrays.fill(k, 1f);
        Arrays.fill(rain, 1f);
        for (int x = 0; x < w; x++) {
            z0[w + x] = x < 5 ? 200f : x < 35 ? 150f : x == 35 ? 169.9f : 160f - x;
            z0[x] = z0[w + x] + 80f;
            z0[2 * w + x] = z0[w + x] + 80f;
            land[w + x] = (byte) (x > 0 && x < w - 1 ? 1 : 0);
        }
        ErosionState st = new ErosionState(lat, z0, land, k, rain, 63.0);
        int outlet = w + 35;
        int id = st.addLake(170f, outlet);
        int[] nodes = new int[30];
        for (int x = 5; x < 35; x++) {
            int i = w + x;
            st.flags[i] |= NodeFlags.LAKE;
            st.lakeId.set(i, id);
            nodes[x - 5] = i;
        }
        st.flags[outlet] |= NodeFlags.LAKE_OUTLET;
        st.initSlopeLimits(p);
        SedimentTransport.init(st, p);
        for (int q = 0; q < 30; q++) st.lakeBedFill.set(nodes[q], 4f + (q % 3) * 3f);
        double before = 0.0;
        for (int i : nodes) before += st.lakeBedFill.get(i);
        float[] was = SparseColumns.plain(st.lakeBedFill);
        SedimentTransport.capLakes(st, p, nodes, nodes.length);
        double after = 0.0;
        double own = 0.0;
        double lo = Double.POSITIVE_INFINITY;
        double hi = Double.NEGATIVE_INFINITY;
        for (int i : nodes) {
            after += st.lakeBedFill.get(i);
            own += st.supply.get(i);
            double share = st.lakeBedFill.get(i) / was[i];
            lo = Math.min(lo, share);
            hi = Math.max(hi, share);
        }
        double cap = SedimentTransport.lakeCap(p, 30, 30 * 20.0);
        boolean ok = before == 210.0 && cap == 150.0 && Math.abs(after - cap) <= 1e-3 && hi - lo <= 1e-6 && own == 0.0
            && Math.abs(st.supply.get(outlet) - (before - after)) <= 1e-3;
        report("5b lake cut back: a lake over its cap after a re-flood keeps its cap (one share on every node), the excess set loose at its outlet",
            ok, String.format(java.util.Locale.ROOT, "fill %.1f -> %.3f (cap %.1f), share %.6f .. %.6f, set loose at the outlet %.3f, at the lake's nodes %.3f",
                before, after, cap, lo, hi, st.supply.get(outlet), own));
    }

    /**
     * A lake of 30 nodes (bed 140, level 170; a 5-row lattice so the rim is not on the border) filled to its cap (225); its
     * outlet is cut to 165, so the lake update re-floods it at about 165, a tarn 25 deep (cap then 187.5): it keeps at most
     * its new cap and the excess is set loose at its outlet.
     */
    static void lakeRefloodCap() {
        ErosionParameters p = ErosionParameters.builder().build();
        int w = 40;
        Lattice lat = new Lattice(w, 5, 12.0);
        float[] z0 = new float[lat.size];
        byte[] land = new byte[lat.size];
        float[] k = new float[lat.size];
        float[] rain = new float[lat.size];
        Arrays.fill(k, 1f);
        Arrays.fill(rain, 1f);
        for (int x = 0; x < w; x++) {
            float m = x < 5 ? 200f : x < 35 ? 140f : x == 35 ? 169.9f : 160f - x;
            for (int r = 0; r < 5; r++) z0[r * w + x] = r == 2 ? m : m + 80f;
            land[2 * w + x] = (byte) (x > 0 && x < w - 1 ? 1 : 0);
        }
        ErosionState st = new ErosionState(lat, z0, land, k, rain, 63.0);
        int outlet = 2 * w + 35;
        int id = st.addLake(170f, outlet);
        for (int x = 5; x < 35; x++) {
            int i = 2 * w + x;
            st.flags[i] |= NodeFlags.LAKE;
            st.lakeId.set(i, id);
            st.z[i] = 170f + (35 - x) * 1e-3f;
        }
        st.flags[outlet] |= NodeFlags.LAKE_OUTLET;
        st.initSlopeLimits(p);
        SedimentTransport.init(st, p);
        for (int x = 5; x < 35; x++) st.lakeBedFill.set(2 * w + x, 7.5f);
        st.z[outlet] = 165f;
        int dirty = new LakeEvolution(lat).update(st, p);
        int n = 0;
        double volume = 0.0;
        double filled = 0.0;
        double atNodes = 0.0;
        for (int x = 5; x < 35; x++) {
            int i = 2 * w + x;
            atNodes += st.supply.get(i);
            if ((st.flags[i] & NodeFlags.LAKE) == 0) continue;
            n++;
            volume += Math.max(0.0, (double) st.lakeLevel[st.lakeId.get(i)] - z0[i]);
            filled += st.lakeBedFill.get(i);
        }
        double cap = SedimentTransport.lakeCap(p, n, volume);
        double out = 0.0;
        for (int i = 0; i < lat.size; i++) if ((st.flags[i] & NodeFlags.LAKE) == 0 && st.lakeBedFill.get(i) == 0f) out += st.supply.get(i);
        boolean ok = dirty == 1 && n > 0 && volume < 900.0 && filled <= cap * (1.0 + 1e-5) + 1e-6 && filled >= 0.99 * cap
            && atNodes == 0.0 && Math.abs(out - (225.0 - filled)) <= 1e-3;
        report("5b lake re-flood cap: a lake filled to its cap whose outlet is cut re-floods lower and keeps at most its new cap, the excess set loose at its outlet",
            ok, String.format(java.util.Locale.ROOT, "re-flooded %d, %d lake nodes, volume %.1f, fill 225.0 -> %.3f (cap %.3f), set loose off the lake %.3f, at lake nodes %.3f",
                dirty, n, volume, filled, cap, out, atNodes));
    }

    /** The reader's support summary: for every support start of a random flags2 raster, the OR of its 4 x 4 nodes. */
    static void supportSummary() {
        java.util.Random rnd = new java.util.Random(5);
        int edge = StoredForm.EDGE;
        byte[] f2 = new byte[edge * edge];
        for (int i = 0; i < f2.length; i++) {
            int r = rnd.nextInt(200);
            f2[i] = (byte) (r == 0 ? StoredForm.DEPOSIT | StoredForm.RAISED : r < 3 ? StoredForm.RAISED : 0);
        }
        StoredForm.Tile t = new StoredForm.Tile(0, 0, new short[edge * edge], null, new byte[edge * edge], null, null, null, f2);
        int wrong = 0;
        int set = 0;
        for (int b = 0; b + 3 < edge; b++) {
            for (int a = 0; a + 3 < edge; a++) {
                int or = 0;
                for (int y = 0; y < 4; y++) for (int x = 0; x < 4; x++) or |= f2[(b + y) * edge + a + x];
                int e = b * edge + a;
                if (t.support2[e] != (byte) or) wrong++;
                if (or != 0) set++;
            }
        }
        report("5b support summary: support2 is the OR of flags2 over every 4 x 4 support (random raster)", wrong == 0 && set > 0,
            wrong + " wrong of " + (edge - 3) * (edge - 3) + " supports, " + set + " not 0");
    }

    /**
     * Reader: next to sediment no block whose base is below sea level reads land where 5a reads sea (no new land at sea),
     * and no land block reads sea where 5a reads land.
     */
    static void coast(HydrologySolver.Detailed d, HydrologySolver.Detailed off, SyntheticIsland island) {
        FluvialReader r = d.result.reader();
        FluvialReader r0 = off.result.reader();
        StoredForm sf = d.result.stored;
        BlockSample s = new BlockSample();
        BlockSample s0 = new BlockSample();
        long seaBlocks = 0;
        long newLand = 0;
        long lostLand = 0;
        long deposits = 0;
        StringBuilder example = new StringBuilder();
        double spacing = sf.header.spacing;
        for (StoredForm.Tile t : sf.tiles) {
            if (t == null || t.flags2 == null) continue;
            for (int b = StoredForm.APRON_LO; b < StoredForm.APRON_LO + StoredForm.TILE; b++) {
                for (int a = StoredForm.APRON_LO; a < StoredForm.APRON_LO + StoredForm.TILE; a++) {
                    if ((t.flags2[b * StoredForm.EDGE + a] & StoredForm.RAISED) == 0) continue;
                    int ni = t.tx * StoredForm.TILE - StoredForm.APRON_LO + a;
                    int nj = t.tz * StoredForm.TILE - StoredForm.APRON_LO + b;
                    for (int dz = -12; dz <= 12; dz += 3) {
                        for (int dx = -12; dx <= 12; dx += 3) {
                            int x = (int) Math.round(ni * spacing) + dx;
                            int z = (int) Math.round(nj * spacing) + dz;
                            double base = GateFixtures.height(island, x, z);
                            r.sample(x, z, base, s);
                            if (!s.owned) continue;
                            r0.sample(x, z, base, s0);
                            if (s.landform == BlockSample.DEPOSIT) deposits++;
                            boolean wet = s.landform == BlockSample.SEA || s.landform == BlockSample.CHANNEL || s.landform == BlockSample.LAKE;
                            boolean wet0 = s0.landform == BlockSample.SEA || s0.landform == BlockSample.CHANNEL || s0.landform == BlockSample.LAKE;
                            if (base < sf.header.seaLevel) {
                                seaBlocks++;
                                if (s0.landform == BlockSample.SEA && (!wet || (s.landform == BlockSample.SEA && !(s.height < sf.header.seaLevel)))) {
                                    if (newLand < 4) example.append(String.format(java.util.Locale.ROOT, " [%d,%d base %.2f: 5a %d %.2f, 5b %d %.2f corr %.2f]",
                                        x, z, base, s0.landform, s0.height, s.landform, s.height, s.correction));
                                    newLand++;
                                }
                            } else if (!wet0 && s.landform == BlockSample.SEA) {
                                lostLand++;
                            }
                        }
                    }
                }
            }
        }
        report("5b reader: next to sediment no block with its base below sea level reads dry where 5a reads sea, no land reads sea, DEPOSIT read",
            newLand == 0 && lostLand == 0 && seaBlocks > 0 && deposits > 0,
            newLand + " new land and " + lostLand + " lost land of " + seaBlocks + " sea blocks sampled; " + deposits + " DEPOSIT blocks" + example);
    }

    /**
     * The off value of the hillslope flux: with hillslopeRhoMax 0 one diffusion step on a hand-made row with a cut in it is
     * 5a's linear 9-point step bit for bit (the formula restated here), and it lowers the cut's shoulders.
     */
    static void fluxOff() {
        String detail;
        boolean ok;
        try {
            ErosionParameters p = ErosionParameters.builder().set("hillslopeRhoMax", "0").set("sediment", "false").set("alluviumMax", "0").build();
            ErosionState st = row(24, 200f, 0.2f);
            st.initSlopeLimits(p);
            int w = st.lattice.width;
            for (int x = 8; x <= 12; x++) st.z[w + x] = st.z0[w + x] - (3 - Math.abs(x - 10));
            float[] before = st.z.clone();
            int[] off = st.lattice.offset;
            float[] want = before.clone();
            try (RowParallel par = new RowParallel(1, null, SolveControl.NONE)) {
                FlowRouting fr = route(st, p, par);
                double c = p.diffusion / 6.0;
                for (int i = 0; i < st.lattice.size; i++) {
                    int f = st.flags[i];
                    if ((f & (NodeFlags.FIXED | NodeFlags.LAKE_OUTLET | NodeFlags.FLOODPLAIN | NodeFlags.FILLED)) != 0
                        || !(fr.area[i] < p.areaHillslopeMax)) continue;
                    double[] cn = new double[9];
                    for (int k = -1; k < 8; k++) {
                        int j = k < 0 ? i : i + off[k];
                        cn[k + 1] = (st.flags[j] & (NodeFlags.BASE | NodeFlags.LAKE | NodeFlags.FILLED)) != 0 ? 0.0 : (double) before[j] - st.z0[j];
                    }
                    double axis = cn[1] + cn[3] + cn[5] + cn[7];
                    double diag = cn[2] + cn[4] + cn[6] + cn[8];
                    float proposed = (float) ((double) st.z0[i] + (float) (cn[0] + c * (4.0 * axis + diag - 20.0 * cn[0])));
                    if (proposed < before[i]) want[i] = proposed;
                }
                CorrectionDiffusion diffusion = new CorrectionDiffusion(st.lattice);
                diffusion.prepare(st, p);
                diffusion.proposeRows(st, fr, p, 0, st.lattice.height);
                diffusion.applyRows(st, fr, p, 0, st.lattice.height);
            }
            int differ = 0;
            int lowered = 0;
            for (int i = 0; i < st.lattice.size; i++) {
                if (Float.floatToRawIntBits(st.z[i]) != Float.floatToRawIntBits(want[i])) differ++;
                if (st.z[i] < before[i]) lowered++;
            }
            ok = differ == 0 && lowered >= 2;
            detail = differ + " nodes differ from the linear step, " + lowered + " lowered";
        } catch (RuntimeException e) {
            ok = false;
            detail = e.toString();
        }
        report("5b flux off: hillslopeRhoMax 0 is 5a's linear 9-point step bit for bit (hand-made row with a cut)", ok, detail);
    }

    /** A small hand-made state: a row of active nodes falling east to a base node, borders base. */
    static ErosionState row(int width, float top, float slope) {
        Lattice lat = new Lattice(width, 3, 12.0);
        float[] z0 = new float[lat.size];
        byte[] land = new byte[lat.size];
        float[] k = new float[lat.size];
        float[] rain = new float[lat.size];
        Arrays.fill(k, 1f);
        Arrays.fill(rain, 1f);
        for (int x = 0; x < width; x++) {
            for (int z = 0; z < 3; z++) z0[z * width + x] = top - slope * 12f * x + (z == 1 ? 0f : 50f);
            land[width + x] = (byte) (x > 0 && x < width - 1 ? 1 : 0);
        }
        z0[width + width - 1] = 60f;
        return new ErosionState(lat, z0, land, k, rain, 63.0);
    }

    static FlowRouting route(ErosionState st, ErosionParameters p, RowParallel par) {
        FlowRouting fr = new FlowRouting(st.lattice);
        fr.computeReceivers(st, p, null, 0, st.lattice.height);
        fr.buildStack(st, par);
        fr.accumulateArea(st, par);
        return fr;
    }

    /** Cover: thick alluvium takes the whole cut (no bedrock lost); thin alluvium is used up, then the rock is cut more slowly. */
    static void cover() {
        ErosionParameters p = ErosionParameters.builder().set("channelHeadArea", "0").set("streamPowerThreshold", "0").set("strength", "3")
            .set("steps", "1").build();
        double[] drops = new double[3];
        float[] left = new float[3];
        float[] given = { 0f, 50f, 0.2f };
        int node = 0;
        try (RowParallel par = new RowParallel(1, null, SolveControl.NONE)) {
            for (int c = 0; c < 3; c++) {
                ErosionState st = row(20, 200f, 0.2f);
                st.initSlopeLimits(p);
                st.alluvium = new float[st.lattice.size];
                node = st.lattice.width + 3;
                st.alluvium[node] = given[c];
                FlowRouting fr = route(st, p, par);
                float before = st.z[node];
                StreamPowerIncision.apply(st, fr, p, new StreamPowerIncision.Report(), par);
                drops[c] = before - st.z[node];
                left[c] = st.alluvium[node];
            }
        }
        boolean thick = drops[1] > drops[0] && drops[1] <= given[1] && Math.abs(left[1] - (given[1] - drops[1])) < 1e-3;
        boolean thin = drops[2] > given[2] && left[2] == 0f && drops[2] > drops[0] && drops[2] < drops[1];
        report("5b cover: thick alluvium is cut at coverRatio x K and loses only cover; thin cover is used up, then rock at K", thick && thin,
            String.format(java.util.Locale.ROOT, "drops rock %.3f, thick cover %.3f (left %.3f), thin cover %.3f (left %.3f)", drops[0], drops[1], left[1], drops[2], left[2]));
    }

    /** The sediment pass alone: strict descent along every link right after it, the ledger closed, nothing on a lake outlet. */
    static void descent() {
        ErosionParameters p = ErosionParameters.builder().set("transportCoefficient", "0.01").set("seaDepositShare", "0").build();
        try (RowParallel par = new RowParallel(1, null, SolveControl.NONE)) {
            ErosionState st = row(40, 120f, 0.05f);
            st.initSlopeLimits(p);
            SedimentTransport.init(st, p);
            FlowRouting fr = route(st, p, par);
            int w = st.lattice.width;
            int outlet = w + 25;
            st.flags[outlet] |= NodeFlags.LAKE_OUTLET;
            st.supply.set(w + 1, 400f);
            st.supply.set(w + 10, 50f);
            SedimentTransport sed = new SedimentTransport(st.lattice);
            SedimentTransport.Report r = new SedimentTransport.Report();
            sed.apply(st, fr, p, r, par);
            int broken = 0;
            int raised = 0;
            for (int x = 1; x < w - 1; x++) {
                int i = w + x;
                if (!(st.z[i] > st.z[fr.receiver[i]])) broken++;
                if (st.deposited.get(i) > 0f) raised++;
            }
            boolean ok = broken == 0 && raised > 5 && st.deposited.get(outlet) == 0f && Math.abs(r.released - 450.0) < 1e-3
                && Math.abs(r.released - r.deposited - r.exported) < 1e-3 * r.released;
            report("5b sediment pass: every link strictly descending right after it (before the repair), ledger closed, no deposit on a lake outlet",
                ok, broken + " links not descending, " + raised + " nodes raised, laid " + String.format(java.util.Locale.ROOT, "%.2f, exported %.2f", r.deposited, r.exported));
        }
    }

    /**
     * Mountain front: a steep catchment (one V valley) onto a gentle plain that falls to the sea. A fan forms where the
     * valley leaves the mountain: deposits on the plain, thickest near the apex and thinner farther out.
     */
    static void front() {
        int w = 120;
        int h = 80;
        double s = 12.0;
        float[] base = new float[w * h];
        byte[] kind = new byte[w * h];
        byte[] owned = new byte[w * h];
        float[] rock = new float[w * h];
        float[] rain = new float[w * h];
        Arrays.fill(rock, 1f);
        Arrays.fill(rain, 1.5f);
        int apexX = 50;
        int apexZ = h / 2;
        for (int z = 0; z < h; z++) {
            for (int x = 0; x < w; x++) {
                int i = z * w + x;
                double plain = 64.0 + 0.004 * (110 - x) * s;
                double mountain = x < apexX ? 0.25 * (apexX - x) * s + 0.18 * Math.abs(z - apexZ) * s : 0.0;
                base[i] = (float) (x >= 110 ? 50.0 : plain + mountain);
                kind[i] = x >= 110 ? HydrologyInput.OCEAN : HydrologyInput.LAND;
                owned[i] = 1;
            }
        }
        ErosionParameters.Builder b = ErosionParameters.builder().set("threads", "1");
        HydrologyInput in = new HydrologyInput(0.0, 0.0, s, w, h, 63.0, base, kind, owned, rock, rain, b.build(),
            new ChannelNetwork.Parameters(), new ReadParameters(), null);
        HydrologySolver.Detailed d = HydrologySolver.solveDetailed(in);
        ErosionState st = d.state;
        double[] ring = new double[3];
        int[] count = new int[3];
        double plainLaid = 0.0;
        for (int z = 1; z < h - 1; z++) {
            for (int x = apexX; x < 110; x++) {
                int i = z * w + x;
                double r = Math.hypot(x - apexX, z - apexZ);
                int c = r <= 4 ? 0 : r <= 10 ? 1 : r <= 20 ? 2 : -1;
                plainLaid += st.deposited.get(i);
                if (c < 0) continue;
                ring[c] += st.deposited.get(i);
                count[c]++;
            }
        }
        for (int c = 0; c < 3; c++) ring[c] /= Math.max(1, count[c]);
        boolean ok = plainLaid > 0.0 && ring[0] > ring[1] && ring[1] > ring[2] && ring[0] > 0.25;
        report("5b mountain front: a fan where the valley leaves the mountain, thickest at the apex, thinner outward", ok,
            String.format(java.util.Locale.ROOT, "mean deposit within 4 / 10 / 20 nodes of the apex %.3f / %.3f / %.3f blocks; laid on the plain %.1f",
                ring[0], ring[1], ring[2], plainLaid));
    }

    /** A gentle plain with no stream that can cut: nothing is set loose, nothing laid; the tiles equal the off run's. */
    static void plain() {
        int w = 64;
        int h = 48;
        double s = 12.0;
        float[] base = new float[w * h];
        byte[] kind = new byte[w * h];
        byte[] owned = new byte[w * h];
        float[] rock = new float[w * h];
        float[] rain = new float[w * h];
        Arrays.fill(rock, 1f);
        Arrays.fill(rain, 1f);
        for (int z = 0; z < h; z++) {
            for (int x = 0; x < w; x++) {
                int i = z * w + x;
                base[i] = (float) (x >= 60 ? 50.0 : 63.0 + 0.002 * (61 - x) * s + 0.001 * Math.abs(z - h / 2) * s);
                kind[i] = x >= 60 ? HydrologyInput.OCEAN : HydrologyInput.LAND;
                owned[i] = 1;
            }
        }
        HydrologySolver.Detailed[] d = new HydrologySolver.Detailed[2];
        for (int v = 0; v < 2; v++) {
            ErosionParameters.Builder b = ErosionParameters.builder().set("threads", "1");
            if (v == 1) for (String[] o : OFF) b.set(o[0], o[1]);
            d[v] = HydrologySolver.solveDetailed(new HydrologyInput(0.0, 0.0, s, w, h, 63.0, base, kind, owned, rock, rain, b.build(),
                new ChannelNetwork.Parameters(), new ReadParameters(), null));
        }
        boolean same = true;
        StoredForm a = d[0].result.stored;
        StoredForm c = d[1].result.stored;
        for (int t = 0; t < a.tiles.length; t++) {
            StoredForm.Tile x = a.tiles[t];
            StoredForm.Tile y = c.tiles[t];
            if (x == null || y == null) {
                same &= x == y;
                continue;
            }
            same &= Arrays.equals(x.dz, y.dz) && Arrays.equals(x.flags, y.flags) && Arrays.equals(x.zFinal, y.zFinal) && y.flags2 == null;
        }
        SedimentTransport.Report r = d[0].solve.sediment;
        report("5b graded plain without supply: nothing set loose or laid; dz, flags and zFinal equal the off run's", same
            && r.released == 0.0 && r.deposited == 0.0, String.format(java.util.Locale.ROOT, "set loose %.3g, laid %.3g, tiles equal %b", r.released, r.deposited, same));
    }
}
