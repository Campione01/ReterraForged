package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.Random;
import java.util.concurrent.CancellationException;
import java.util.function.Predicate;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import raccoonman.reterraforged.test.TestDeadlines;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Bounds;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Coverage;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Crossing;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Leaf;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Site;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.EpochKey;

/** Refinement rounds, the parallel accumulation and the donor order, each against its definition. */
// A split support that does not mark its band makes the refinement rounds of a route endless.
@Timeout(value = 60 * TestDeadlines.WATCHDOG_MULTIPLIER, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class RegularFloodUpdateTest {
    private static final int SPACING = 4;

    /** {@code rule} is null while every node drains to its steepest neighbour. */
    private record Case(int seed, int side, int epoch, boolean zeros, ErosionParameters rule) {
        Case(int seed, int side, int epoch, boolean zeros) { this(seed, side, epoch, zeros, null); }
    }

    @Test void refinementRoundsEndInTheFlowOfOneFloodFromScratch() {
        var natural = EpochReceiversTest.natural(5);
        for (var test : new Case[]{new Case(0, 256, 5, false), new Case(1, 256, 5, false), new Case(0, 256, 15, false),
                new Case(1, 256, 20, false), new Case(0, 512, 30, false),
                // Zeros of both signs. These rounds may not reuse labels.
                new Case(2, 256, 5, true),
                new Case(0, 256, 5, false, natural), new Case(1, 256, 20, false, natural), new Case(1, 256, 30, false, natural)}) {
            var state = terrain(test);
            if (test.rule != null) EpochReceiversTest.stairLakes(state, test.seed);
            int[] epochs = receivers(state, test.rule);
            Object[] expected = null;
            for (int workers : new int[]{1, 16}) {
                String run = test + " workers " + workers;
                var grid = grid(state, test.rule, SolveControl.NONE);
                try (var rows = new RowParallel(workers)) {
                    var key = new EpochKey("carry", 30, test.epoch);
                    var flow = grid.route(key, false, rows);
                    if (test.epoch < 20) {
                        assertTrue(flow.reused > 0, run + " took no second round");
                        if (!test.zeros) assertEquals(owned(flow), flow.reused + flow.unresolved, run + " did not carry its labels");
                    }
                    verify(flow, run);
                    if (test.epoch >= 20) {
                        agreeWithTheEpochs(flow, epochs, run);
                        assertEquals(state.activeCount, owned(flow), run + " has no layout of single nodes");
                        int beside = RegularDrainage.besideSquares(grid);
                        assertTrue(0 < flow.portCount && flow.portCount <= beside && beside < owned(flow), run + " " + flow.portCount + " " + beside);
                    }
                    assertTrue(workers == 1 || flow.strips.length > 3, run + " is one strip");
                    var carried = columns(flow);
                    // The grid keeps the split supports, so this route floods the same final layout from scratch.
                    var again = grid.route(key, false, rows);
                    assertEquals(0, again.reused, run);
                    assertArrayEquals(columns(again), carried, run);
                    // Each round lays out only the bands it has split. A layout from scratch has the same supports.
                    int[] owners = grid.work.mesh.owners.clone();
                    grid.work.mesh.step = 0;
                    var whole = grid.route(key, false, rows);
                    assertArrayEquals(whole.mesh.owners, owners, run);
                    assertArrayEquals(columns(whole), carried, run);
                    assertEquals(again.sampledNodeCount(), whole.sampledNodeCount(), run);
                    if (expected == null) expected = carried;
                    else assertArrayEquals(expected, carried, run);
                }
            }
        }
    }

    @Test void aRoundCancelledWhileItCarriesLabelsLeavesNothingToTheRetry() {
        var test = new Case(0, 256, 5, false);
        var state = terrain(test);
        var key = new EpochKey("carry", 30, test.epoch);
        for (int workers : new int[]{1, 16}) {
            try (var rows = new RowParallel(workers)) {
                var expected = columns(grid(state).route(key, false, rows));
                for (int check : new int[]{1, 6}) {
                    var stop = new Stop(frame -> frame.getClassName().equals(RegularFloodUpdate.class.getName()));
                    var grid = grid(state, stop);
                    grid.begin();
                    stop.left = check;
                    assertThrows(CancellationException.class, () -> grid.route(key, false, rows));
                    assertEquals(0, stop.left);
                    grid.abort();
                    assertArrayEquals(expected, columns(grid.route(key, false, rows)), "workers " + workers + " check " + check);
                }
            }
        }
    }

    @Test void theSearchForSplitSupportsStopsBetweenThem() {
        var state = terrain(new Case(0, 512, 5, false));
        var key = new EpochKey("carry", 30, 5);
        try (var rows = new RowParallel(1)) {
            var expected = columns(grid(state).route(key, false, rows));
            // The pass checks at its first support and after every 4,096 of them. The fifth check is in a round that splits bands.
            for (int check : new int[]{2, 5}) {
                var stop = new Stop(frame -> frame.getMethodName().contains("lambda$needsSplit"));
                var grid = grid(state, stop);
                grid.begin();
                stop.left = check;
                assertThrows(CancellationException.class, () -> grid.route(key, false, rows));
                assertEquals(0, stop.left);
                grid.abort();
                assertArrayEquals(expected, columns(grid.route(key, false, rows)), "check " + check);
            }
        }
    }

    @Test void aFlowOnLentStepColumnsIsTheFlowOnItsOwn() {
        var test = new Case(0, 256, 5, false);
        var key = new EpochKey("carry", 30, test.epoch);
        for (int workers : new int[]{1, 16}) {
            try (var rows = new RowParallel(workers)) {
                var state = terrain(test);
                var expected = columns(grid(state).route(key, false, rows));
                var lent = state.epochColumns = new EpochColumns(state.lattice.size, true);
                var heights = lent.heights();
                Arrays.fill(heights, Float.NaN);
                Arrays.fill(lent.ids(), 7);
                var grid = grid(state);
                assertEquals(RegularFlow.Storage.payload(grid), grid.work.payload());
                for (int epoch = 0; epoch < 2; epoch++) {
                    var flow = grid.route(key, false, rows);
                    assertArrayEquals(expected, columns(flow), "workers " + workers);
                    assertThrows(IllegalStateException.class, lent::heights);
                    lent.reclaim();
                    assertTrue(flow.grid.surface == heights && lent.heights() == heights);
                    assertArrayEquals(new byte[state.lattice.size], lent.marks());
                    Arrays.fill(heights, Float.NaN);
                    Arrays.fill(lent.ids(), 7);
                }
            }
        }
    }

    @Test void theFiguresOfAFlowCountItsArraysAsTheRegionsStoreThem() {
        for (long region : new long[] {0L, 40_000L, 1L << 17, 1L << 19}) {
            var state = terrain(new Case(0, 256, 5, false));
            state.regions = new HeapRegions(region);
            var grid = grid(state);
            var storage = grid.work;
            assertTrue(stored(storage) > 53L * storage.mesh.origin.length, "every support has twelve columns");
            assertEquals(stored(storage), storage.payload() - FIXED);
            assertEquals(RegularFlow.Storage.payload(grid), storage.payload());
            storage.pairs = new long[9_000];
            storage.crests = new float[9_000];
            assertEquals(stored(storage), storage.payload() - FIXED);
            storage.pairs = new long[0];
            storage.crests = new float[0];
            long whole = storage.payload();
            RegularFlow flow;
            try (var rows = new RowParallel(1)) {
                flow = grid.route(new EpochKey("carry", 30, 25), false, rows);
            }
            assertTrue(storage.mesh.missingRootBytes(2 * SPACING) > 0, "the finest layout has no roots");
            for (Runnable release : new Runnable[] {() -> {}, flow::keepRoutes, flow::keepLayout}) {
                release.run();
                assertEquals(stored(storage), storage.payload() - (storage.faces == null ? LinkColumns.Known.PAYLOAD_BYTES : FIXED));
                assertEquals(whole, storage.payload() + storage.missing() + storage.mesh.missingRootBytes(2 * SPACING));
            }
        }
    }

    /** The tables of a storage, whose size does not depend on the lattice. */
    private static final long FIXED = RegularFaces.TABLE_PAYLOAD + LinkColumns.Known.PAYLOAD_BYTES;

    /** What the columns of a storage take from the heap, its short tables aside. */
    private static long stored(RegularFlow.Storage storage) {
        var mesh = storage.mesh;
        var columns = new HeldArrays().from(mesh.owners, mesh.origin, storage.pairs, storage.crests);
        for (String name : new String[] {"kind", "counts", "visits", "pairRoots", "quadRoots"}) take(columns, HeldArrays.field(mesh, name));
        for (Object column : new Object[] {storage.height, storage.level, storage.weight, storage.area, storage.basin, storage.rank, storage.recv,
                storage.order, storage.selected, storage.portNodes}) take(columns, column);
        if (storage.faces != null) for (Object column : new Object[] {storage.faces.surface, storage.faces.closed, storage.faces.hint}) take(columns, column);
        return columns.bytes() + columns.ends((HeapRegions) HeldArrays.field(mesh, "regions"));
    }

    private static void take(HeldArrays columns, Object column) { if (column != null) columns.from(column); }

    /** Cancels once, at the given check made inside one of these frames. */
    private static final class Stop implements SolveControl {
        final Predicate<StackWalker.StackFrame> inside;
        int left;

        Stop(Predicate<StackWalker.StackFrame> inside) { this.inside = inside; }

        @Override public boolean cancelled() {
            return left > 0 && StackWalker.getInstance().walk(frames -> frames.anyMatch(inside)) && --left == 0;
        }
        @Override public void progress(String stage, double fraction) {}
    }

    @Test void aWideOutletLeafKeepsItsDonorsWhenItSplits() {
        var state = islet();
        for (int workers : new int[]{1, 16}) {
            try (var rows = new RowParallel(workers)) {
                var grid = grid(state);
                var key = new EpochKey("carry", 30, 5);
                assertEquals(4, spanAt(grid.route(key, true, rows), CORNER));
                var flow = grid.route(key, false, rows);
                assertTrue(flow.reused > 0);
                assertEquals(1, spanAt(flow, CORNER));
                verify(flow, "islet workers " + workers);
                var carried = columns(flow);
                assertArrayEquals(columns(grid.route(key, false, rows)), carried);
            }
        }
    }

    private static int[] receivers(ErosionState state, ErosionParameters rule) {
        var routed = new FlowRouting(state.lattice);
        try (var rows = new RowParallel(1)) {
            new EpochDrainage(state, routed, EpochDrainage.SaddleLease.NONE, rule)
                .rebuild(new EpochKey("carry", 30, 1), rows, SolveControl.NONE, new StageTimer(), 1);
        }
        return routed.receiver;
    }

    /** Once every support is one node, both flows of an epoch take the same link from every node that is not on a flat. */
    private static void agreeWithTheEpochs(RegularFlow flow, int[] receiver, String run) {
        for (int i = 0; i < flow.n; i++) {
            assertEquals(1, flow.mesh.span(i), run);
            if (!flow.owned(i) || flow.rank[i] != 0) continue;
            assertEquals(receiver[flow.mesh.anchor(i)], flow.mesh.anchor(flow.recv[i]), run + " receiver of " + i);
        }
    }

    private static int spanAt(RegularFlow flow, int node) { return flow.mesh.span(flow.mesh.owners[node]); }

    // Cells of the lattice. The inner sea and the islet end on borders of the widest supports.
    private static final int SEA = 96, SHORE = 176, WEST = 112, EAST = 160, CORNER = EAST * 256 + EAST;

    // The valley of an islet leaves over its corner, to the one sea cell of a wide support that land touches.
    private static ErosionState islet() {
        var lattice = new Lattice(256, 256, SPACING);
        var random = new Random(4);
        var land = new byte[lattice.size];
        var height = new float[lattice.size];
        var rain = new float[lattice.size];
        for (int i = 0; i < lattice.size; i++) {
            rain[i] = 1 + random.nextFloat();
            if (lattice.onBorder(i)) continue;
            int x = i % 256, z = i / 256;
            boolean dry = Math.min(x, z) >= WEST && Math.max(x, z) < EAST;
            land[i] = (byte) (dry || Math.min(x, z) < SEA || Math.max(x, z) >= SHORE ? 1 : 0);
            height[i] = land[i] == 0 ? i == CORNER ? 1 : 9
                : (float) (dry ? 10 + 0.2 * Math.abs(x - z) + 0.1 * (2 * EAST - x - z) + 0.01 * random.nextDouble()
                    : 30 + 5 * Math.sin(x / 21.0) * Math.cos(z / 17.0) + 3 * random.nextDouble());
        }
        return new ErosionState(lattice, height, land, rain, rain, -64);
    }

    private static int owned(RegularFlow flow) {
        int count = 0;
        for (int i = 0; i < flow.n; i++) if (flow.owned(i)) count++;
        return count;
    }

    private static Object[] columns(RegularFlow flow) {
        int n = flow.n;
        return new Object[]{Arrays.copyOf(flow.mesh.origin, n), Arrays.copyOf(flow.height, n), Arrays.copyOf(flow.level, n),
            Arrays.copyOf(flow.rank, n), Arrays.copyOf(flow.recv, n), Arrays.copyOf(flow.basin, n), Arrays.copyOf(flow.area, n),
            Arrays.copyOf(flow.weight, n), order(flow), Arrays.copyOf(flow.portNodes, flow.portCount)};
    }

    private static int[] order(RegularFlow flow) {
        int[] order = new int[flow.orderedCount()];
        for (int p = 0; p < order.length; p++) order[order.length - 1 - p] = flow.downstreamFirst(p);
        return order;
    }

    // Every label is the best offer of its row, which only the right labels satisfy. The order is one plain FIFO.
    private static void verify(RegularFlow flow, String run) {
        int n = flow.n, tail = 0;
        var row = flow.grid.cursor();
        int[] left = new int[n], order = new int[n], basin = new int[n];
        long[] area = new long[n];
        double[] weight = new double[n];
        for (int i = 0; i < n; i++) {
            area[i] = flow.mesh.land(i);
            weight[i] = area[i] * flow.mesh.rain(i);
            if (flow.recv[i] >= 0) left[flow.recv[i]]++;
            if (!flow.owned(i)) {
                assertTrue(flow.level[i] == flow.height[i] && flow.rank[i] == 0 && flow.recv[i] == -1, run + " outlet " + i);
                continue;
            }
            row.read(i);
            float level = Float.POSITIVE_INFINITY;
            int rank = -1;
            for (int k = 0; k < row.size; k++) {
                int j = row.target[k];
                float next = Math.max(flow.level[j], row.pass[k]);
                int steps = next > flow.level[j] ? 0 : flow.rank[j] + 1;
                if (next < level || next == level && steps < rank) {
                    level = next;
                    rank = steps;
                }
            }
            assertTrue(level == flow.level[i] && rank == flow.rank[i], run + " label " + i);
        }
        for (int i = 0; i < n; i++) if (left[i] == 0) order[tail++] = i;
        for (int p = 0; p < tail; p++) {
            int i = order[p], j = flow.recv[i];
            if (j < 0) continue;
            area[j] += area[i];
            weight[j] += weight[i];
            if (--left[j] == 0) order[tail++] = j;
        }
        assertEquals(n, tail, run);
        for (int p = n - 1; p >= 0; p--) {
            int i = order[p], j = flow.recv[i];
            basin[i] = j < 0 ? flow.mesh.anchor(i) : basin[j];
        }
        assertArrayEquals(order, order(flow), run);
        assertArrayEquals(area, Arrays.copyOf(flow.area, n), run);
        assertArrayEquals(weight, Arrays.copyOf(flow.weight, n), run);
        assertArrayEquals(basin, Arrays.copyOf(flow.basin, n), run);
    }

    private static ErosionState terrain(Case test) {
        int side = test.side, seed = test.seed;
        var lattice = new Lattice(side, side, SPACING);
        var random = new Random(seed);
        var land = new byte[lattice.size];
        var height = new float[lattice.size];
        var rain = new float[lattice.size];
        for (int i = 0; i < lattice.size; i++) {
            rain[i] = 1 + random.nextFloat();
            if (lattice.onBorder(i)) continue;
            int x = i % side, z = i / side;
            land[i] = 1;
            double h = 30 + 12 * Math.sin(x / 41.0 + seed) * Math.cos(z / 57.0) + 5 * Math.sin((x + 2 * z) / 13.0) + 3 * random.nextDouble();
            // Steps leave flats, noise leaves pits.
            height[i] = seed % 2 == 0 ? Math.round(2 * h) / 2f : (float) h;
            if (test.zeros) {
                height[i] = Math.max(0, height[i] - 28);
                if (height[i] == 0 && random.nextInt(3) == 0) height[i] = -0f;
            }
        }
        var state = new ErosionState(lattice, height, land, rain, rain, -64);
        for (int i = 0; i < lattice.size; i++) {
            if (lattice.onBorder(i) && (i % side + i / side) % 131 > 2) state.makeWall(i);
        }
        for (int x = 60; x < side - 80; x += 130) {
            int outlet = 200 * side + x - 1;
            int lake = state.addLake(state.z[outlet] + 1, outlet);
            for (int b = 200; b < 209; b++) for (int a = x; a < x + 21; a++) state.lakeId.set(b * side + a, lake);
        }
        return state;
    }

    private static RegularGrid grid(ErosionState state) { return grid(state, SolveControl.NONE); }

    private static RegularGrid grid(ErosionState state, SolveControl control) { return grid(state, null, control); }

    private static RegularGrid grid(ErosionState state, ErosionParameters rule, SolveControl control) {
        int extent = SPACING * state.lattice.width;
        var source = new AdaptiveDrainage.Source() {
            // The grid asks for whole cells and once for the frame.
            @Override public Coverage coverage(Bounds box) {
                long owned = 0;
                for (int z = box.z0() / SPACING; z < box.z1() / SPACING; z++) {
                    for (int x = box.x0() / SPACING; x < box.x1() / SPACING; x++) {
                        if (state.active(z * state.lattice.width + x)) owned += SPACING * SPACING;
                    }
                }
                return new Coverage(owned, 0, 0, box.area() - owned);
            }
            @Override public Site exactSample(int x, int z) { throw new AssertionError(); }
            @Override public Crossing crossing(Leaf from, Leaf to) { throw new AssertionError(); }
        };
        var domain = new AdaptiveDrainage.Domain(new Bounds(0, 0, extent, extent),
            new AdaptiveDrainage.Profile(128, 32, 4), source, 2 * state.lattice.size);
        var input = new AdaptiveEpochInput("carry", domain, (st, flow) -> leaf -> leaf.site().base(), null, 30_000);
        var drainage = new EpochDrainage(state, new FlowRouting(state.lattice), EpochDrainage.SaddleLease.NONE, rule);
        var grid = new RegularGrid(state, drainage, input, control);
        grid.work = new RegularFlow.Storage(grid);
        return grid;
    }
}
