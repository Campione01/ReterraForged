package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels;
import raccoonman.reterraforged.world.worldgen.hydrology.rill.RillPlanner;
import raccoonman.reterraforged.world.worldgen.surface.fluvial.WaterSurfaceResolver;

class SlopeRetreatWaterTest {
    private static final int WIDTH = 16, HEIGHT = 11, SPACING = 8, SEA = 62;
    private static final int ROW = 5, Z = ROW * SPACING, HEAD = 8 * SPACING;
    private static final int LAKE = node(10, 7);

    @Test
    void extendingSupportCutsDryBanksButKeepsWetColumnsLakeAndSpring() {
        var scene = springBesideLake();
        var mask = new EpochWriteMask(WIDTH * HEIGHT);
        mask.admitDrainage(LAKE);
        for (int x = 8; x < WIDTH - 1; x++) mask.admitDrainage(node(x, ROW));
        var original = scene.store(mask);
        mask.begin(WIDTH * HEIGHT);
        // A dry bank beside open water is already graded to its contact ramp without support. A single
        // admitted node cannot deepen it (its certificate stays above the ramp), the passage with its
        // flanking nodes can.
        for (int z = ROW - 1; z <= ROW + 1; z++) mask.admitRetreat(node(7, z), EpochWriteMask.Retreat.PASSAGE);
        mask.commit();
        mask.admitRetreat(node(10, 6), EpochWriteMask.Retreat.TRANSITION);
        var extended = scene.store(mask);

        try (var before = new FluvialReader(original); var after = new FluvialReader(extended)) {
            // One surveyed spring bank and the strip between the stream and the lake.
            assertContactBank(before, 56, Z + 1);
            assertDryCut(before, after, 56, Z + 1);
            assertLakeShore(before, after, 80, 48);
            assertSameWater(before, after);
            var prior = scene.rills(before);
            var current = scene.rills(after);
            assertEquals(1, prior.metrics().fittedSources());
            assertEquals(12, prior.plan().columns().size());
            assertEquals(prior.plan().columns(), current.plan().columns());
            assertEquals(prior.witnesses(), current.witnesses());
        }
    }

    private static void assertDryCut(FluvialReader before, FluvialReader after, int x, int z) {
        var a = new BlockSample();
        var b = new BlockSample();
        before.sample(x, z, base(x, z), a);
        after.sample(x, z, base(x, z), b);
        assertTrue(a.owned && b.owned && Double.isNaN(a.water) && Double.isNaN(b.water));
        assertTrue(b.sideCut > a.sideCut && b.height < a.height, "dry bank at " + x + "," + z);
    }

    // Unsupported, the bank stands on the stream's contact ramp: its top plus the side-wall slope per block.
    private static void assertContactBank(FluvialReader reader, int x, int z) {
        var a = new BlockSample();
        reader.sample(x, z, base(x, z), a);
        assertTrue(a.owned && Double.isNaN(a.water) && a.sideCut > 0, "contact bank at " + x + "," + z);
        assertEquals(a.highTop + new ReadParameters().sideWallSlope * a.highEdge, a.height, 1e-9);
    }

    // Both reads grade the strip beside the lake to the lake level plus freeboard.
    private static void assertLakeShore(FluvialReader before, FluvialReader after, int x, int z) {
        var a = new BlockSample();
        var b = new BlockSample();
        before.sample(x, z, base(x, z), a);
        after.sample(x, z, base(x, z), b);
        assertTrue(a.owned && b.owned && Double.isNaN(a.water) && Double.isNaN(b.water), "lake shore at " + x + "," + z);
        assertEquals(86 + new ReadParameters().freeboard, a.height);
        assertEquals(a.height, b.height);
    }

    private static void assertSameWater(FluvialReader before, FluvialReader after) {
        var a = new BlockSample();
        var b = new BlockSample();
        boolean channelEdge = false, lakeEdge = false;
        for (int z = 0; z <= (HEIGHT - 1) * SPACING; z++) {
            for (int x = 0; x <= (WIDTH - 1) * SPACING; x++) {
                before.sample(x, z, base(x, z), a);
                after.sample(x, z, base(x, z), b);
                if (Double.isNaN(a.water) && Double.isNaN(b.water)) continue;
                String at = "wet column at " + x + "," + z;
                assertTrue(a.owned && b.owned, at);
                assertEquals(a.landform, b.landform, at);
                assertEquals(a.water, b.water, at);
                assertEquals(a.bed, b.bed, at);
                assertEquals(a.height, b.height, at);
                assertEquals(a.stream, b.stream, at);
                assertEquals(a.lake, b.lake, at);
                assertEquals(a.channelWidth, b.channelWidth, at);
                // Both edges touch the newly supported strip in the reader's interpolation.
                if (x == 80 && z == 41) channelEdge = a.landform == BlockSample.CHANNEL && a.stream == 0;
                if (x == 80 && z == 49) lakeEdge = a.landform == BlockSample.LAKE && a.lake == 0 && a.water == 86;
            }
        }
        assertTrue(channelEdge && lakeEdge, "expected both wetted edges beside the retreat");
    }

    // Adapted from RillPlannerTest's single-lane spring. The two surveys read their own
    // terrain, banks and receiving water, with only the route reservation held fixed.
    private static double base(int x, int z) {
        if (z != Z || x < 52) return 100;
        if (x >= HEAD) return 82;
        return x >= 56 ? 80 : x == 55 ? 86 : 84;
    }

    private static int node(int x, int z) {
        return z * WIDTH + x;
    }

    private static Scene springBesideLake() {
        var grid = new Lattice(WIDTH, HEIGHT, SPACING);
        float[] ground = new float[grid.size], driver = new float[grid.size];
        byte[] kind = new byte[grid.size], owned = new byte[grid.size];
        Arrays.fill(ground, 100);
        Arrays.fill(driver, 1);
        Arrays.fill(kind, HydrologyInput.LAND);
        Arrays.fill(owned, (byte) 1);
        ground[LAKE] = 82;
        ground[node(10, 6)] = 86;
        var flow = new FlowRouting(grid);
        Arrays.fill(flow.receiver, -1);
        Arrays.fill(flow.direction, (byte) -1);
        for (int x = 1; x < WIDTH - 1; x++) {
            int i = node(x, ROW);
            ground[i] = 81 + (8 - x) * 2;
            flow.area[i] = x < 8 ? 180 + x * 20 : 400 + x * 20;
            flow.receiver[i] = i + 1;
            flow.direction[i] = 0;
        }
        ground[node(10, ROW)] += 2;
        var state = new ErosionState(grid, ground, owned, driver, driver, SEA);
        state.z[node(10, ROW)] -= 2;
        state.makeFixedOutlet(node(WIDTH - 1, ROW), SEA);
        state.lakeId.set(LAKE, state.addLake(86, -1));
        state.flags[LAKE] |= NodeFlags.LAKE;
        try (var rows = new RowParallel(1)) {
            flow.buildStack(state, rows);
        }
        var params = new ChannelNetwork.Parameters().set("areaChannel", "400");
        params.wiggle = 0;
        var network = ChannelNetwork.extract(state, flow, params, 0, 0);
        // Pin a shallow receiving head and a wider reach alongside the lake.
        ChannelNetwork.setProfile(network.streams.getFirst(), new double[][] {
            {HEAD, 80, 120}, {Z, Z, Z}, {80, 80, SEA}, {78, 78, SEA - 2},
            {1.5, 4, 4}, {1.5, 4, 4}, {0, 2, 7}
        });
        var read = new ReadParameters();
        read.confinedTerrainWrites = true;
        read.c4Hydraulics = true;
        var input = new HydrologyInput(0, 0, SPACING, WIDTH, HEIGHT, SEA, ground, kind, owned, driver, driver,
            ErosionParameters.builder().build(), params, read, SolveControl.NONE);
        return new Scene(input, state, flow, network);
    }

    private record Scene(HydrologyInput input, ErosionState state, FlowRouting flow, ChannelNetwork network) {
        StoredForm store(EpochWriteMask mask) {
            var header = new StoredForm.Header(StoredForm.VERSION, 0, 0, SPACING, WIDTH, HEIGHT, SEA, input.read);
            int n = state.lattice.size;
            byte[] flags = new byte[n], flags2 = new byte[n];
            short[] lakes = new short[n];
            float[] dz = new float[n];
            Arrays.fill(flags, (byte) StoredForm.OWNED);
            flags[LAKE] |= StoredForm.LAKE;
            lakes[LAKE] = 1;
            for (int i = 0; i < n; i++) {
                if (!state.active(i)) continue;
                dz[i] = state.z[i] - state.z0[i];
                if (network.nodeOrder[i] != 0) flags[i] |= StoredForm.CHANNEL;
                if (mask.supportsRead(i)) flags2[i] |= StoredForm.WRITE_SUPPORT;
            }
            var tiles = StoredForm.buildTiles(header, dz, state.finalElevation(), flags, lakes, new byte[n], null, flags2);
            return new StoredForm(header, tiles, ChannelVectors.build(network, state, input.read, 0, 0));
        }

        RillPlanner.Result rills(FluvialReader reader) {
            var column = new BlockSample();
            var levels = new Levels(256, SEA + 1);
            return RillPlanner.planForPreparation(input, state, flow, network, (x, z) -> {
                reader.sample(x, z, base(x, z), column);
                int bed = levels.scale((float) (column.height / levels.worldHeight));
                int water = Double.isFinite(column.water)
                    ? WaterSurfaceResolver.topBlock((float) (column.water / levels.worldHeight), levels)
                    : RillPlanner.Site.NO_WATER;
                boolean eligible = column.owned && z == Z && x >= 52 && x <= HEAD;
                return new RillPlanner.Site(bed, water > bed ? water : RillPlanner.Site.NO_WATER,
                    column.landform == BlockSample.LAKE ? column.lake : -1,
                    column.landform == BlockSample.CHANNEL ? column.stream : -1, eligible);
            }, bytes -> {});
        }
    }
}
