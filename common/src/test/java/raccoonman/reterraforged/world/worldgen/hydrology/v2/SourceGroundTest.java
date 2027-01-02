package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

@org.junit.jupiter.api.extension.ExtendWith(raccoonman.reterraforged.world.worldgen.hydrology.v2.RiverLine.class)
class SourceGroundTest {
    private static final Lattice GRID = new Lattice(60, 31, 12);
    private static final int ROW = 15, SOURCE = 14, OUTLET = 56;

    /** A plain of 120 that falls by an eighth of a block a node to the east, with one drainage path along the middle row. */
    private static final class Plain {
        final float[] base = new float[GRID.size];
        final ErosionState state;
        final FlowRouting flow = new FlowRouting(GRID);
        final HydrologyInput in;

        /** @param slot how deep the path is cut; @param valley how deep the four nodes on either side of it are cut */
        Plain(double slot, double valley) {
            this(slot, valley, ErosionParameters.builder().build());
        }

        Plain(double slot, double valley, ErosionParameters erosion) {
            byte[] land = new byte[GRID.size], kind = new byte[GRID.size];
            float[] ones = new float[GRID.size];
            Arrays.fill(land, (byte) 1);
            Arrays.fill(kind, HydrologyInput.LAND);
            Arrays.fill(ones, 1);
            for (int i = 0; i < GRID.size; i++) base[i] = 120 - i % GRID.width / 8f + Math.abs(i / GRID.width - ROW) / 8f;
            state = new ErosionState(GRID, base.clone(), land, ones, ones, 62);
            for (int i = 0; i < GRID.size; i++) {
                int off = Math.abs(i / GRID.width - ROW);
                state.z[i] = base[i] - (float) (off == 0 ? slot + valley : off <= 4 ? valley : 0);
            }
            int outlet = node(OUTLET);
            state.makeFixedOutlet(outlet, state.z[outlet]);
            Arrays.fill(flow.receiver, -1);
            flow.stack[flow.stackSize++] = outlet;
            for (int x = OUTLET - 1; x >= 2; x--) {
                int i = node(x);
                flow.receiver[i] = i + 1;
                flow.direction[i] = 0;
                flow.area[i] = x < SOURCE ? 1000 : 2_000_000 + 1000 * x;
                flow.stack[flow.stackSize++] = i;
            }
            in = new HydrologyInput(0, 0, GRID.spacing, GRID.width, GRID.height, 62, base, kind, land, ones, ones,
                erosion, new ChannelNetwork.Parameters(), new ReadParameters(), SolveControl.NONE);
        }

        static int node(int x) { return ROW * GRID.width + x; }

        int lift() {
            String old = System.setProperty("rtf.fluvial.starts", "true");
            try {
                ChannelStarts.prepare(in, state, flow);
                return SourceGround.lift(in, state, flow);
            } finally {
                if (old == null) System.clearProperty("rtf.fluvial.starts");
                else System.setProperty("rtf.fluvial.starts", old);
            }
        }

        void falls() {
            for (int x = 2; x < OUTLET; x++) assertTrue(state.z[node(x)] >= state.z[node(x + 1)], "the bed rises at " + x);
        }
    }

    @Test void aSlotBeginsAtItsSourceAndDeepensDownstream() {
        var plain = new Plain(9, 0);
        var before = plain.state.z.clone();
        assertTrue(plain.lift() > 0);
        double last = 0;
        for (int x = SOURCE; x < OUTLET; x++) {
            int i = Plain.node(x);
            double depth = plain.base[i] - plain.state.z[i];
            if (x == SOURCE) assertTrue(depth <= 1, "at the source the bed lies " + depth + " under the plain");
            assertTrue(depth >= last - 1e-3 && depth <= last + 4, "depth " + depth + " after " + last + " at " + x);
            assertTrue(plain.state.z[i] >= before[i]);
            assertTrue(plain.state.z[i] < Math.min(plain.state.z[i - GRID.width], plain.state.z[i + GRID.width]), "above its bank at " + x);
            last = depth;
        }
        assertTrue(last > 5, "the slot has gone altogether: " + last);
        plain.falls();
        // The ground beside is not touched.
        for (int i = 0; i < GRID.size; i++) if (i / GRID.width != ROW) assertEquals(before[i], plain.state.z[i]);
    }

    @Test void aValleyKeepsItsDepth() {
        var plain = new Plain(0.4, 9);
        var before = plain.state.z.clone();
        assertEquals(0, plain.lift());
        assertArrayEquals(before, plain.state.z);
    }

    @Test void theDryPathAboveTheSourceKeepsItsWayOutAndSoDoesAHollowBehindIt() {
        for (boolean hollow : new boolean[]{false, true}) {
            var plain = new Plain(9, 0);
            // Five nodes above the source the plain itself lies at 114, all round.
            if (hollow) for (int x = SOURCE - 6; x <= SOURCE - 4; x++) for (int off = -2; off <= 2; off++) {
                int i = Plain.node(x) + off * GRID.width;
                plain.base[i] = plain.state.z0[i] = 114;
                if (off != 0) plain.state.z[i] = 114;
            }
            plain.lift();
            plain.falls();
            float bed = plain.state.z[Plain.node(SOURCE)];
            if (hollow) assertTrue(bed <= 114.05, "the bed at " + bed + " dams a hollow of 114");
            else assertTrue(bed > 117);
            for (int x = 2; x < SOURCE; x++) assertTrue(plain.state.z[Plain.node(x)] >= bed);
        }
    }

    @Test void aBrookBeginsInTheHollowBehindARiseAndNotInTheCutThroughIt() {
        for (boolean wet : new boolean[]{false, true}) {
            var plain = new Plain(9, 0);
            for (int x = SOURCE - 6; x <= SOURCE - 4; x++) {
                for (int off = -2; off <= 2; off++) {
                    int i = Plain.node(x) + off * GRID.width;
                    plain.base[i] = plain.state.z0[i] = 114;
                    if (off != 0) plain.state.z[i] = 114;
                }
            }
            // Below the limit of a river everywhere above the source, but most of its water comes out of the hollow.
            if (wet) for (int x = SOURCE - 6; x < SOURCE; x++) plain.flow.area[Plain.node(x)] = 1_500_000;
            if (wet) for (int x = SOURCE; x < OUTLET; x++) plain.flow.area[Plain.node(x)] = 2_000_000;
            ChannelStarts.configure(plain.in.network, 0.35, null, null);
            plain.lift();
            plain.falls();
            int first = 2;
            while (!plain.state.starts.drawn(Plain.node(first))) first++;
            if (!wet) {
                assertEquals(SOURCE, first);
                continue;
            }
            assertTrue(first >= SOURCE - 6 && first <= SOURCE - 4, "the brook begins at " + first);
            double bed = plain.state.z[Plain.node(first)];
            assertTrue(bed >= 113 && bed <= 114, "in a hollow of 114 it begins at " + bed);
        }
    }

    @Test void aLiftedBrookStillDrainsWhenItsBeltIsPlaned() {
        var erosion = ErosionParameters.builder().set("beltPlaneMax", "4").set("dither", "0").build();
        var plain = new Plain(9, 0, erosion);
        var state = plain.state;
        var flow = plain.flow;
        // The original ground dips here. The cut bed still falls east, but the lift
        // below the dip will be limited by how high the brook can rise in it.
        int bed = Plain.node(SOURCE + 2), bank = bed + GRID.width;
        plain.base[bed] -= 2;
        state.z0[bed] = plain.base[bed];
        flow.computeReceivers(state, erosion, null, 0, GRID.height);
        try (var rows = new RowParallel(1)) {
            flow.buildStack(state, rows);
        }
        assertEquals(bed + 1, flow.receiver[bed]);
        float before = state.z[bed];
        plain.in.network.set("planform.migration", "1");
        plain.lift();
        assertTrue(state.z[bed] > before);

        var network = ChannelNetwork.extract(state, flow, plain.in.network, 0, 0, 1, null, true);
        network.planformRun.swept[bank] = 1;
        network.planformRun.owner[bank] = 0;
        var solved = new ErosionSolver.Result();
        solved.state = state;
        solved.routing = flow;
        solved.timer = new StageTimer();
        var report = BeltPlaning.apply(state, solved, network, erosion, 0, 0, SolveControl.NONE);
        assertTrue(report.lowered > 0);
        assertTrue((state.flags[bank] & NodeFlags.FLOODPLAIN) != 0);
        ErosionSolver.routeAfterBelt(solved, erosion, plain.in, false);
        assertTrue(state.z[bed] > state.z[bed + 1]);
        assertTrue(state.z[bed] > state.z[flow.receiver[bed]]);
    }

    @Test void aLakeAtTheHeadHoldsTheBrookBelowIt() {
        var plain = new Plain(9, 0);
        plain.state.flags[Plain.node(SOURCE)] |= NodeFlags.LAKE;
        var before = plain.state.z.clone();
        assertEquals(0, plain.lift());
        assertTrue(plain.state.starts.drawn(Plain.node(SOURCE + 1)));
        assertArrayEquals(before, plain.state.z);
    }

    @Test void theDryPathFromALakeToARaisedBrookKeepsItsFall() {
        var plain = new Plain(9, 0);
        int lake = Plain.node(SOURCE - 5), sill = lake + 1, bed = Plain.node(SOURCE);
        plain.state.flags[lake] |= NodeFlags.LAKE;
        plain.state.flags[sill] |= NodeFlags.LAKE_OUTLET;
        float outlet = plain.state.z[sill], before = plain.state.z[bed];
        plain.lift();
        assertTrue(plain.state.z[bed] > before);
        plain.flow.computeReceivers(plain.state, plain.in.erosion, plain.flow.area, ROW, ROW + 1);
        assertEquals(outlet, plain.state.z[sill]);
        for (int i = lake; i < bed; i++) assertTrue(plain.state.z[i] > plain.state.z[i + 1]);
    }

    @Test void theOutletOfALakeStaysAtItsLevel() {
        var plain = new Plain(9, 0);
        plain.state.flags[Plain.node(SOURCE)] |= NodeFlags.LAKE_OUTLET;
        var before = plain.state.z.clone();
        assertEquals(0, plain.lift());
        assertArrayEquals(before, plain.state.z);
    }

    /** The whole solve, from the plain to the drawn river. */
    @Test void aSolvedBrookBeginsAtItsGround() {
        var grid = new Lattice(64, 45, 12);
        float[] base = new float[grid.size], ones = new float[grid.size];
        byte[] kind = new byte[grid.size], owned = new byte[grid.size];
        Arrays.fill(ones, 1);
        Arrays.fill(kind, HydrologyInput.UNOWNED_LAND);
        Arrays.fill(base, 256);
        for (int i = 0; i < grid.size; i++) {
            int x = i % grid.width, z = i / grid.width;
            if (grid.onBorder(i)) continue;
            kind[i] = HydrologyInput.LAND;
            owned[i] = 1;
            base[i] = 100 - 0.05f * x + 0.4f * Math.abs(z - 22);
        }
        int sea = 22 * grid.width + grid.width - 1;
        kind[sea] = HydrologyInput.OCEAN;
        base[sea] = 60;
        var erosion = ErosionParameters.builder().set("steps", "30").set("sediment", "false").set("dither", "0")
            .set("areaFloodplain", "1.0e12").build();
        var network = new ChannelNetwork.Parameters();
        ChannelStarts.configure(network, 4, null, null);
        var in = new HydrologyInput(0, 0, grid.spacing, grid.width, grid.height, 62, base, kind, owned, ones, ones, erosion,
            network, new ReadParameters(), SolveControl.NONE, null, HydrologyInput.BoundaryMode.OWNED_DIVIDE);
        String old = System.setProperty("rtf.fluvial.starts", "true");
        try {
            var solved = HydrologySolver.solveDetailed(in);
            var stream = solved.network.streams.getFirst();
            int source = stream.nodes[0];
            assertTrue(stream.nodes.length > 10, stream.nodes.length + " nodes");
            // The lower of the two banks. The dry path above the source is no measure, it is cut like the river.
            double bank = Math.min(solved.state.z[source - grid.width], solved.state.z[source + grid.width]);
            assertTrue(bank - stream.water[0] <= 3, "the water begins " + (bank - stream.water[0]) + " under its banks");
            for (int i : stream.nodes) {
                assertTrue(solved.state.z[i] <= Math.min(solved.state.z[i - grid.width], solved.state.z[i + grid.width]) + 1e-3);
            }
            for (int q = 1; q < stream.water.length; q++) assertTrue(stream.water[q] <= stream.water[q - 1]);
        } finally {
            if (old == null) System.clearProperty("rtf.fluvial.starts");
            else System.setProperty("rtf.fluvial.starts", old);
        }
    }
}
