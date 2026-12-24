package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Arrays;
import org.junit.jupiter.api.Test;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Bounds;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Coverage;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Crossing;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Kind;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Leaf;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Sample;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Site;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.Terminal;

class FlowStackPrefixTest {
    private static final Lattice GRID = new Lattice(9, 9, 4);
    private static final Round6Contracts.EpochKey KEY = new Round6Contracts.EpochKey("stack", 15, 0);
    private record Forest(int[] nodes, int[] chunks, int[] areas) {}
    private record Output(String fingerprint, String contentHash) {}

    // Node i contributes (i - 20) / 16 units of runoff on a 16-block cell. Both rows drain west.
    private static final Forest SINGLE = new Forest(new int[]{20, 21}, new int[]{0, 2}, new int[]{1, 1});
    private static final Forest TWO = new Forest(new int[]{20, 21, 22, 23, 56, 57, 58, 59},
        new int[]{0, 4, 8}, new int[]{6, 6, 5, 3, 114, 114, 77, 39});

    @Test
    void oneOutletAfterShrinkingTheStack() {
        verify(SINGLE, TWO, new Output("929b46e76b2eae4f769766e549bbf4ec97b3cdcdddf6ff5e9380708f0fad3817",
            "b67086cfae081398dfe7040c7e9accfab8e2d1fa77e9c43328e12aa4bc9c1a4e"));
    }

    @Test
    void outletsInSeparateBandsStayInIndexOrder() {
        verify(TWO, SINGLE, new Output("f84b61289a63cca5c070ab0793c6e5ec6274ca4f372b0d7df7e908fe949061c5",
            "88c49100159cab89022570db6f366a8b405a5894dd9ae67f3ff5189bdd9b4a48"));
    }

    private static void verify(Forest target, Forest prior, Output original) {
        Output clean;
        try (var serial = new RowParallel(1)) {
            clean = read(target, new FlowRouting(GRID), serial, null);
        }
        assertEquals(original, clean, "original f45bec65 routing and stored content");
        for (int count : new int[]{1, 2, 4, 8, 16}) {
            try (var rows = new RowParallel(count)) {
                var flow = new FlowRouting(GRID);
                // A repeated active donor exposes silent double counting even when every index is legal.
                assertEquals(clean, read(target, flow, rows, 21), "fresh, workers=" + count);
                rebuild(terrain(prior), flow, rows);
                assertEquals(clean, read(target, flow, rows, Integer.MIN_VALUE), "reused, workers=" + count);
            }
        }
    }

    private static ErosionState terrain(Forest forest) {
        var land = new byte[GRID.size];
        var height = new float[GRID.size];
        var runoff = new float[GRID.size];
        for (int i : forest.nodes) {
            if (i % GRID.width == 2) continue;
            land[i] = 1;
            height[i] = i % GRID.width - 2;
            runoff[i] = (i - 20) / 16f;
        }
        var state = new ErosionState(GRID, height, land, runoff, runoff, 0);
        for (int i = 0; i < GRID.size; i++) {
            if (!state.active(i) && i != 20 && (i != 56 || forest == SINGLE)) state.makeWall(i);
        }
        return state;
    }

    private static EpochDrainage rebuild(ErosionState state, FlowRouting flow, RowParallel rows) {
        var topology = new EpochDrainage(state, flow);
        topology.rebuild(KEY, rows, SolveControl.NONE, new StageTimer(), 1.0);
        return topology;
    }

    private static Output read(Forest expected, FlowRouting flow, RowParallel rows, Integer poison) {
        var state = terrain(expected);
        var topology = rebuild(state, flow, rows);
        assertEquals(expected.nodes.length, flow.stackSize);
        assertArrayEquals(expected.nodes, Arrays.copyOf(flow.stack, flow.stackSize));
        assertEquals(expected.chunks.length - 1, flow.outletCount);
        assertEquals(flow.outletCount, flow.chunkCount);
        assertArrayEquals(expected.chunks, Arrays.copyOf(flow.chunkStart, flow.chunkCount + 1));
        if (poison != null) Arrays.fill(flow.stack, flow.stackSize, flow.stack.length, poison);
        assertEquals(state.activeCount, flow.activeInStack(state));
        assertEquals(flow.stackSize, topology.orderedCount());
        var ranks = topology.refundRanks();
        var area = new float[GRID.size];
        for (int at = 0; at < expected.nodes.length; at++) {
            int node = expected.nodes[at];
            assertEquals(node, topology.downstreamFirst(at));
            assertEquals(at, ranks.applyAsInt(node));
            assertEquals(state.active(node) ? node - 1 : -1, topology.receiver(node));
            area[node] = expected.areas[at];
        }
        assertArea(area, flow);
        flow.accumulateArea(state, rows);
        assertArea(area, flow);

        var domain = new AdaptiveDrainage.Domain(new Bounds(0, 0, flow.stackSize * 4, 4),
            new AdaptiveDrainage.Profile(128, 32, 4), new Strip(topology, state), 16);
        var snapshot = new AdaptiveDrainage(domain, SolveControl.NONE).solveBase(KEY, rows, 0);
        assertEquals(flow.stackSize, snapshot.orderedCount());
        for (int at = 0; at < flow.stackSize; at++) {
            int node = flow.stack[at];
            assertEquals(state.active(node) ? at - 1 : -1, snapshot.receiver(at));
            assertEquals(topology.geometricArea(node), snapshot.geometricArea(at));
            assertEquals(topology.weightedArea(node), snapshot.weightedArea(at));
        }
        return new Output(snapshot.fingerprint(SolveControl.NONE), storedHash(state, flow, rows));
    }

    private static void assertArea(float[] expected, FlowRouting flow) {
        for (int i = 0; i < GRID.size; i++) {
            assertEquals(Float.floatToRawIntBits(expected[i]), Float.floatToRawIntBits(flow.area[i]), "area at " + i);
        }
    }

    // Lay the straight basins end to end, one exact 4x4 leaf per valid stack entry.
    private record Strip(EpochDrainage topology, ErosionState state) implements AdaptiveDrainage.Source {
        private int node(int x) { return topology.downstreamFirst(x / 4); }

        @Override public Coverage coverage(Bounds box) {
            int owned = 0;
            for (int x = box.x0(); x < box.x1(); x++) if (topology.owned(node(x))) owned += box.z1() - box.z0();
            return new Coverage(owned, box.area() - owned, 0, 0);
        }

        @Override public boolean needsRefinement(Bounds box, int spacing, Coverage area) { return spacing > 4; }

        @Override public Site exactSample(int x, int z) {
            int i = node(x);
            var sample = new Sample(topology.spill(i), state.runoff[i]);
            return topology.owned(i) ? new Site(x, z, sample, Kind.OWNED, Terminal.NONE, -1)
                : new Site(x, z, sample, Kind.SEA, Terminal.SEA, i);
        }

        @Override public Crossing crossing(Leaf from, Leaf to) {
            int a = node(from.site().x()), b = node(to.site().x());
            if (topology.basinKey(a) != topology.basinKey(b)) return null;
            int direction = Integer.compare(b, a);
            int x = direction > 0 ? from.bounds().x1() - 1 : from.bounds().x0();
            return new Crossing(x, 2, x + direction, 2, 0f, true);
        }
    }

    private static String storedHash(ErosionState state, FlowRouting flow, RowParallel rows) {
        var parameters = new ChannelNetwork.Parameters();
        parameters.areaChannel = 1;
        var network = ChannelNetwork.extract(state, flow, parameters, 0, 0, rows.threads(), null);
        var header = new StoredForm.Header(StoredForm.LEGACY_VERSION, 0, 0, GRID.spacing,
            GRID.width, GRID.height, 0, new ReadParameters());
        var vectors = ChannelVectors.build(network, state, header.read, 0, 0);
        assertEquals(flow.outletCount, vectors.streamCount);
        var flags = new byte[GRID.size];
        for (int i = 0; i < GRID.size; i++) {
            if (network.nodeOrder[i] != 0) flags[i] = StoredForm.OWNED | StoredForm.CHANNEL;
            else if (!state.wall(i)) flags[i] = StoredForm.OCEAN;
        }
        var tiles = StoredForm.buildTiles(header, new float[GRID.size], state.z0, flags, new short[GRID.size], new byte[GRID.size]);
        return ContentHash.of(new StoredForm(header, tiles, vectors));
    }
}
