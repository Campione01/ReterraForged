package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import java.util.List;

/** Fixtures for the D7 drainage repair and 5d stages 3 to 5. */
public final class GorgeFixtures {
    private static int passed;
    private static int failed;

    public static void main(String[] args) throws Exception {
        drainage();
        alluvial();
        deferredRelicts();
        oldPlanform();
        physicalBelt();
        bands();
        storedWall();
        System.out.println(passed + " passed, " + failed + " failed");
        if (failed != 0) System.exit(1);
    }

    private static void check(String name, boolean ok, String detail) {
        System.out.println((ok ? "PASS " : "FAIL ") + name + (detail.isEmpty() ? "" : "  [" + detail + "]"));
        if (ok) passed++;
        else failed++;
    }

    private static boolean close(double a, double b) { return Math.abs(a - b) < 1.0e-6; }

    private static void drainage() throws Exception {
        var old = new SpillCases.Terrain(new RegionalSpill.Grid(0, 0, 512, 1, 1), 110);
        for (int p = 0; p < old.type.length; p++) {
            int x = p % old.grid.width(), z = p / old.grid.width();
            if (x < 2 || x > 6 || z < 2 || z > 6) old.missing(p);
        }
        for (int x = 2; x <= 5; x++) old.dry(old.at(x, 4), 90);
        int saddle = old.at(3, 4), hollow = old.at(5, 4);
        var now = old.copy();
        now.dry(saddle, 95);
        float[] a = SpillCases.oracle(old), b = SpillCases.oracle(now);
        check("terrace lift dams the fixture's old dry exit", close(a[hollow] - old.ground[hollow], 0)
            && close(b[hollow] - now.ground[hollow], 5), "");
        var caps = SpillCases.caps(old, now, null, SpillClosure.CLOSED_DEPTH);
        check("drainage restores the old exit without cutting its floor",
            caps.limits().equals(java.util.Map.of(DrainageJoins.key(3, 4), 90.0f)) && caps.unresolved() == 0
            && close(TerraceDrainage.blend(90, 95, 0), 90), "");
        now.dry(saddle, (float) TerraceDrainage.blend(90, 95, 0));
        b = SpillCases.oracle(now);
        check("restored escape leaves the fixture open", close(b[hollow] - now.ground[hollow], 0), "");

        StoredForm plain = GateFixtures.flatForm(0, null, 0, 0);
        StoredForm unavailable = TerraceDrainage.certify(plain, null, SolveControl.NONE);
        check("missing block base disables geometric lift", unavailable.header.terraceDrainage != null
            && unavailable.header.terraceDrainage.strength(200, 200) == 0.0 && !ContentHash.of(plain).equals(ContentHash.of(unavailable)), "");
    }

    private static final class TestValley {
        final Lattice grid = new Lattice(32, 24, 8);
        final float[] base = new float[grid.size], drivers = new float[grid.size];
        final byte[] land = new byte[grid.size];
        final ErosionState state;
        final FlowRouting routing = new FlowRouting(grid);
        final ErosionSolver.Result result = new ErosionSolver.Result();
        final ErosionParameters erosion = ErosionParameters.builder().set("beltPlaneMax", "4").build();
        final ChannelNetwork network;

        TestValley() {
            Arrays.fill(drivers, 1f);
            Arrays.fill(land, (byte) 1);
            for (int i = 0; i < grid.size; i++) base[i] = 120.0f + 0.125f * (i % grid.width);
            state = new ErosionState(grid, base, land, drivers, drivers, 63.0);
            state.floorRecord = new FloorRecord(grid.size, 30, 31);
            Arrays.fill(routing.receiver, -1);
            for (int x = 1; x < grid.width - 1; x++) {
                int i = at(x, 8);
                state.z[i] = 100.0f + 0.125f * x;
                routing.receiver[i] = i - 1;
                routing.direction[i] = 4;
                routing.area[i] = 225.0f;
                routing.stack[routing.stackSize++] = i;
            }
            int left = at(9, 9);
            state.flags[left] |= NodeFlags.FLOODPLAIN;
            state.floorRecord.put(left, state.z[left], at(9, 8), 10);
            for (int x = 1; x < grid.width - 1; x++) {
                int i = at(x, 9);
                routing.receiver[i] = at(x, 8);
                routing.direction[i] = 6;
                routing.stack[routing.stackSize++] = i;
            }
            result.routing = routing;
            result.state = state;
            var nc = new ChannelNetwork.Parameters();
            nc.areaChannel = 100;
            nc.widthCoefficient = 1;
            network = ChannelNetwork.extract(state, routing, nc, 0, 0, 1, null, true);
            int[] owner = new int[grid.size];
            float[] clear = new float[grid.size];
            Arrays.fill(clear, 60f);
            network.planformRun = new Planform.Run(PlanformFixtures.on(), nc, grid.width, grid.height, grid.spacing, 0.0, 0.0,
                state.finalElevation(), state.flags, drivers, drivers, new Planform.Field(owner, clear), new double[1][0]);
        }

        int at(int x, int z) { return z * grid.width + x; }

        HydrologyInput input() {
            return new HydrologyInput(0, 0, grid.spacing, grid.width, grid.height, 63.0, base, land, land, drivers, drivers,
                erosion, network.params, new ReadParameters(), SolveControl.NONE);
        }
    }

    private static void alluvial() {
        TestValley v = new TestValley();
        ErosionState st = v.state;
        int cut = v.at(5, 9), dry = v.at(6, 9), noOwner = v.at(7, 9), left = v.at(9, 9), stream = v.at(10, 8);
        int outlet = v.at(12, 9), lakeMargin = v.at(14, 9), lake = v.at(14, 8);
        st.flags[outlet] |= NodeFlags.LAKE_OUTLET;
        st.flags[lake] |= NodeFlags.LAKE;
        st.alluvium = new float[v.grid.size];
        st.deposited = new SparseColumn(v.grid.size, 0f);
        st.alluvium[cut] = 2f;
        st.deposited.set(cut, 1.5f);
        // The network has already pinned this exposed point of its bed.
        st.z[stream] += 2f;
        float[] prior = st.z.clone();
        Planform.Run run = v.network.planformRun;
        for (int i : new int[]{cut, noOwner, left, stream, outlet, lakeMargin, lake}) run.swept[i] = 1;
        run.owner[noOwner] = -1;
        BeltPlaning.Report r = BeltPlaning.apply(st, v.result, v.network, v.erosion, 0, 0, SolveControl.NONE);
        check("belt cut is limited to four blocks", close(prior[cut] - st.z[cut], 4), "drop " + (prior[cut] - st.z[cut]));
        check("belt skips unswept and unowned nodes", st.z[dry] == prior[dry] && st.z[noOwner] == prior[noOwner], "");
        check("belt keeps a candidate too small to become a visible tread", st.z[left] == prior[left], "");
        check("belt never planes a channel", st.z[stream] == prior[stream], "");
        check("belt protects outlet lake and lake neighbours", st.z[outlet] == prior[outlet]
            && st.z[lake] == prior[lake] && st.z[lakeMargin] == prior[lakeMargin], "");
        check("planing books cut and exported cover and lay", close(r.cut, 4) && close(r.exported, 4) && close(r.cover, 2)
            && close(r.bed, 2) && close(r.laid, 1.5) && st.alluvium[cut] == 0 && st.deposited.get(cut) == 0, "");
        check("new planed floor carries the present river and step", st.floorRecord.step(cut) == 31
            && st.floorRecord.source(cut) == v.network.streams.get(0).nodes[0], "");
        ChannelNetwork.Stream line = new ChannelNetwork.Stream();
        line.x = new double[]{0, 80}; line.z = new double[]{0, 0}; line.water = new double[]{99, 99}; line.baseWidth = new double[]{15, 15};
        check("planation grade continues beyond the wetted band", close(BeltPlaning.target(line, 40, 20, 1, .01), 100.125), "");
    }

    private static double[][] mildDrawn(double width) {
        return PlanformFixtures.rows(PlanformFixtures.wave(80.0, 1040.0, 2400.0, width, 0.6), width, 100.0, 0.001);
    }

    private static void deferredRelicts() {
        double[][] d = loop();
        PlanformFixtures.Ground g = new PlanformFixtures.Ground(131, 60, 101f).open();
        var run = g.run(PlanformFixtures.on("rate", "0", "iterations", "40", "relictLife", "4", "openAge", "0"), 1, null);
        run.deferRelicts = true;
        run.evolve(0, 1, d, d);
        var stream = run.results[0];
        check("relict geometry waits for the final planed ground", !stream.cutoffs.isEmpty() && stream.relicts.isEmpty()
            && stream.relictWidths != null, "cutoffs " + stream.cutoffs.size());
        Arrays.fill(g.terrain, 96f);
        PlanformRelicts.finishRelicts(run, 0, stream);
        List<Planform.Relict> closed = stream.relicts.stream().filter(r -> r.kind != Planform.OPEN_BRANCH).toList();
        check("closed relict water follows the planed bank", !closed.isEmpty()
            && closed.stream().allMatch(r -> r.level <= 95.000001), "closed " + closed.size());
    }

    private static double[][] loop() {
        return PlanformFixtures.rows(PlanformFixtures.loopLine(11.0, PlanformFixtures.LOOP_11), 10, 100, .001);
    }

    private static Planform.Run old(PlanformFixtures.Ground g, int length) {
        var run = g.run(PlanformFixtures.on("iterations", "960", "minWidth", "5"), 1, null);
        run.oldSurface = true;
        byte[] gate = new byte[length];
        Arrays.fill(gate, (byte) 1);
        run.eligible = new byte[][]{gate};
        return run;
    }

    private static void oldPlanform() {
        double[][] d = mildDrawn(12);
        var g = new PlanformFixtures.Ground(320, 261, 103f).open();
        Arrays.fill(d[4], 0);
        Arrays.fill(g.rock, .01f);
        var cut = old(g, d[0].length);
        double[][] axis = PlanformFixtures.straightAxis(d, 1040);
        double[][] shaped = cut.evolve(0, 1, axis, d);
        var r = cut.results[0];
        double sine = PlanformFixtures.length(shaped[0], shaped[1]) / 2400.0;
        check("old surface develops loops despite soft-stage rock and no alluvium", shaped != d && !r.reverted && sine > 1.3,
            "sinuosity " + sine);
        double[][] l = loop();
        var quietCut = new PlanformFixtures.Ground(131, 60, 101f).open()
            .run(PlanformFixtures.on("rate", "0", "iterations", "40", "relictLife", "4"), 1, null);
        quietCut.oldSurface = true;
        double[][] shortcut = quietCut.evolve(0, 1, l, l);
        var ancient = quietCut.results[0];
        check("old loops retain no cutoff or relict records", shortcut != l && ancient.cutoffs.isEmpty() && ancient.relicts.isEmpty(), "");
        double[][] narrow = mildDrawn(7.5);
        check("old windows exclude width below eight", old(g, narrow[0].length).evolve(0, 1,
            PlanformFixtures.straightAxis(narrow, 1040), narrow) == narrow, "");
        Arrays.fill(g.field.clear, 0f);
        check("old windows still need room in the old ground", old(g, d[0].length).evolve(0, 1, axis, d) == d, "");
        g.open();
        Arrays.fill(g.rock, 1f);
        Arrays.fill(d[4], 1.0);
        var active = g.run(PlanformFixtures.on("iterations", "960"), 1, null);
        var pinned = g.run(PlanformFixtures.on("iterations", "960"), 1, null);
        pinned.pinnedVertices = new boolean[][]{new boolean[d[0].length]};
        Arrays.fill(pinned.pinnedVertices[0], true);
        check("alluvial evolution keeps the handed-on gorge vertices pinned", active.evolve(0, 1, axis, d) != d
            && pinned.evolve(0, 1, axis, d) == d, "");
    }

    private static void physicalBelt() {
        TestValley v = new TestValley();
        ErosionState st = v.state;
        ChannelNetwork net = v.network;
        ChannelNetwork.Stream line = net.streams.get(0);
        int m = line.nodes.length;
        double[] water = new double[m];
        for (int i = 0; i < m; i++) water[i] = st.z[line.nodes[i]] - 1;
        net.entrenched = EntrenchedPlanform.start(st, net.planformRun, new int[][]{line.nodes}, new double[][]{water}, v.routing.area, net.params);
        net.entrenched.windows[0] = new EntrenchedPlanform.Window[]{new EntrenchedPlanform.Window(0, m - 1, 10, 240)};
        net.entrenched.shoulders(0, line, net.params.freeboard);
        int node = v.at(15, 9), lake = v.at(11, 9), outside = v.at(15, 10);
        st.z[node] -= 6;
        st.flags[lake] |= NodeFlags.LAKE_OUTLET;
        st.z[lake] -= 3;
        st.z[outside] -= 5;
        st.alluvium = new float[v.grid.size];
        st.deposited = new SparseColumn(v.grid.size, 0f);
        st.alluvium[node] = 2f;
        st.deposited.set(node, 1f);
        float prior = st.z[node];
        BeltRestoration b = BeltRestoration.apply(v.input(), st, v.result, net);
        check("catchment restoration takes selected ground back to the RTF surface", b != null
            && b.changed[node] == BeltRestoration.RESTORED && close(b.surface[node], st.z0[node]), b == null ? "absent" : "surface " + b.surface[node]);
        check("catchment restoration keeps the hydraulic grade and layer thickness", b != null
            && st.z[node] == prior && st.alluvium[node] == 2f && st.deposited.get(node) == 1f, "");
        check("catchment restoration leaves outlets and other drainage alone", b != null
            && b.changed[lake] == 0 && b.changed[outside] == 0, "");
        check("restoration reports positive booked ground with zero residual", b != null && b.restored > 0
            && close(b.source, b.heightChange), "");
        for (int i : line.nodes) v.routing.area[i] = 56.25f;
        check("entrenched selection requires a river eight or more blocks wide",
            EntrenchedPlanform.start(st, net.planformRun, new int[][]{line.nodes}, new double[][]{water}, v.routing.area, net.params) == null, "");
    }

    private static void bands() {
        ReadParameters rp = new ReadParameters();
        double k = CliffBands.phase(rp, 231, 617);
        double expected = rp.layerThickness / 4 * (2 * ValueNoise.at(5197, 231 / 512.0, 617 / 512.0) - 1);
        check("cliff-band phase is fixed in the world", k == expected && Math.abs(k) <= rp.layerThickness / 4, "");
        check("rock zero is talus and rock one is wall", !CliffBands.hard(101, k, 6, 0)
            && CliffBands.hard(101, k, 6, 1), "");
        rp.cliffBands = 1;
        int hard = 0;
        for (int i = 0; i < 100; i++) if (CliffBands.hard(6.0 * i + k + 1, k, 6, 0.5)) hard++;
        check("intermediate rock alternates hard and soft world layers", hard > 0 && hard < 100, "hard layers " + hard);
        double strip = CliffBands.line(rp, 100, 140, 1, 20, 1, k, true, 0);
        check("gorge starts with the bank strip before its wall", close(strip, 100 + rp.sideBankSlope), "");
        double soft = CliffBands.line(rp, 100, 140, 10, 20, 0, k, false, 0);
        double wall = CliffBands.line(rp, 100, 140, 10, 20, 1, k, false, 0);
        check("hard layer rises faster than talus", soft < wall && wall <= 140, "soft " + soft + ", hard " + wall);
    }

    private static void storedWall() {
        StoredForm form = GateFixtures.flatForm(0, null, 0.0, 0.0f);
        var drawn = new GateFixtures.Drawn().at(200, 500, 100.0, 12).to(800, 500, 99.0, 12, 4);
        ChannelVectors v = GateFixtures.drawnVectors(form, drawn);
        float[] shoulder = new float[v.x.length];
        Arrays.fill(shoulder, 132f);
        ChannelVectors cut = new ChannelVectors(v.start, v.x, v.z, v.water, v.depth, v.width, v.order, v.receiving, v.end,
            v.kind, v.parent, v.age, v.lakeLevel, v.lakeNodes, v.indexOriginX, v.indexOriginZ, v.cellsX, v.cellsZ, v.cellStart, v.cellSegment, shoulder);
        var off = new FluvialReader(form.header, form.source(), v);
        StoredForm.Header h = form.header;
        StoredForm.Header banded = new StoredForm.Header(h.originX, h.originZ, h.spacing, h.width, h.height, h.seaLevel,
            h.read.copy().set("cliffBands", "1"));
        var on = new FluvialReader(banded, form.source(), cut);
        BlockSample a = new BlockSample(), b = new BlockSample();
        off.sample(400, 500, 145, a);
        on.sample(400, 500, 145, b);
        check("gorge changes neither water nor its floor bed", close(a.water, b.water) && close(a.bed, b.bed)
            && b.entrenched == 0, "");
        boolean pastEdge = false, hard = false, sealed = true;
        for (int z = 506; z < 550; z++) {
            on.sample(400, z, 145, b);
            pastEdge |= b.entrenched == 0 && b.height < 145;
            hard |= b.cliffBand;
            sealed &= !Double.isNaN(b.water) || b.height > 99.0;
        }
        check("gorge bands stand even on the soft rock raster", pastEdge && hard && sealed, "");
        var soft = new FluvialReader(banded, form.source(), v);
        off.sample(400, 510, 145, a);
        soft.sample(400, 510, 145, b);
        check("ordinary soft rock keeps the existing valley side", close(a.height, b.height), "");

        var partlySoft = GateFixtures.flatForm(64, null, 0.0, 0.0f,
            "cliffBands", "1", "layerThickness", "40", "sideClimb", "0");
        var levelReach = new GateFixtures.Drawn().at(200, 500, 98.0, 12).to(800, 500, 98.0, 12, 4);
        var partlySoftRead = new FluvialReader(partlySoft.header, partlySoft.source(), GateFixtures.drawnVectors(partlySoft, levelReach));
        partlySoftRead.sample(400, 510, 145, b);
        // D203, design sections 4.4 and 8. Hard share 64/255 is above 0.25 and below 0.5.
        // No bench at width 12. Far = 10 - 6 = 4 and reach = 16.
        // At the end of the bank strip, y = 98 + 1 + 3 * 0.5 = 100.5.
        // Thickness 40 and phase in [-10,10] keep y and both one-block slope outcomes in layer 2.
        // The layer-2 hash is 0x75856f745165f252, so (hash >>> 11) / 2^53 = 0.45906731214326846.
        // It is soft at 64/255, hence profile = 100.5 + (4 - 3) * 0.7 = 101.2.
        // Full band strength and fade 1 - 4/16 give height = 145 - (145 - 101.2) * 0.75 = 112.15.
        // Raising the share to 0.5 would use slope 4, profile 104.5 and height 114.625.
        check("ordinary soft rock keeps its raster hardness in bands", b.entrenched == -1 && close(b.height, 112.15),
            "height " + b.height + ", expected 112.15");
        StoredForm.Tile t = form.tiles[0];
        short[] delta = new short[t.dz.length];
        Arrays.fill(delta, (short) 32);
        StoredForm.Tile moved = new StoredForm.Tile(t.tx, t.tz, t.dz, t.zFinal, t.flags, t.lake, t.rock,
            t.alluvium, t.flags2, t.landLaid, delta);
        StoredForm lowered = new StoredForm(form.header, form.tiles, form.vectors);
        StoredForm raised = new StoredForm(form.header, new StoredForm.Tile[]{moved}, form.vectors);
        off = new FluvialReader(lowered.header, lowered.source(), lowered.vectors);
        var movedRead = new FluvialReader(raised.header, raised.source(), raised.vectors);
        off.sample(350, 360, 145, a);
        movedRead.sample(350, 360, 145, b);
        check("optional belt correction changes stored hash and composed ground by one", !ContentHash.of(lowered).equals(ContentHash.of(raised))
            && close(b.height - a.height, 1), "");
    }
}
