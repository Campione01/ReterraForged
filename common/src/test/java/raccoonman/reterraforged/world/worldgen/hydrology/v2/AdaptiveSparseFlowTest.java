package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.IntConsumer;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Bounds;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Coverage;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Crossing;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Domain;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Kind;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Leaf;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.MaterialAdmission;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Profile;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Reason;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Refusal;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Sample;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Site;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Source;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Surface;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.EpochKey;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.Terminal;

class AdaptiveSparseFlowTest {
    private static final EpochKey KEY = new EpochKey("active-flow", 15, 0);
    private static final int INACTIVE_HEIGHT = 0x7fc01234;

    @Test
    void nearDenseIndicesAllocateOnlyTheScatteredHoleOrdinals() {
        int nodes = 8192;
        int[][] cases = {{}, {0}, {64}, {nodes - 1}, {0, 1, 2}, {nodes - 2, nodes - 1},
            {0, 63, 64, 65, 4000, nodes - 1}};
        long identityBytes = 0;
        for (int[] holes : cases) {
            var leaves = new AdaptiveLeaves(new Bounds(0, 0, nodes, 1), new Profile(128, 32, 4), nodes);
            for (int node = 0; node < nodes; node++) {
                boolean missing = Arrays.binarySearch(holes, node) >= 0;
                var site = new Site(node, 0, new Sample(0.0f, 1.0), missing ? Kind.FOREIGN : Kind.OWNED, Terminal.NONE,
                    Round6Contracts.NO_KEY);
                leaves.append(3, new Bounds(node, 0, node + 1, 1),
                    new Coverage(missing ? 0 : 1, 0, missing ? 1 : 0, 0), site, bytes -> {});
            }
            List<Long> admissions = new ArrayList<>();
            var index = AdaptiveFlowIndex.build(leaves, SolveControl.NONE, admissions::add);
            assertEquals(List.of(index.retainedBytes()), admissions);
            if (holes.length == 0) identityBytes = index.retainedBytes();
            boolean singleGap = holes.length == 0 || holes[holes.length - 1] - holes[0] + 1 == holes.length;
            long expectedPayload = singleGap ? 0 : 4L * holes.length;
            assertEquals(expectedPayload, index.payloadBytes());
            assertEquals(identityBytes + (singleGap ? 0 : AdaptiveFlowStorage.arrayBytes(expectedPayload)), index.retainedBytes());
            assertEquals(nodes - holes.length, index.size);
            int next = index.node(0), slot = 0;
            for (int logical = 0; logical < nodes; logical++) {
                if (Arrays.binarySearch(holes, logical) >= 0) {
                    assertEquals(-1, index.slot(logical));
                } else {
                    assertEquals(slot, index.slot(logical));
                    assertEquals(logical, index.node(slot++));
                    assertEquals(logical, next);
                    next = index.next(next);
                }
            }
            assertEquals(nodes, next);
            int previous = index.node(index.size - 1);
            for (slot = index.size - 1; slot >= 0; slot--) {
                assertEquals(index.node(slot), previous);
                previous = index.previous(previous);
            }
            assertEquals(-1, previous);
        }
    }

    @Test
    void inactiveLeavesRetainTheirLogicalFieldsAndOnlyActiveColumnsAreCharged() {
        int[] outlets = {0, 63, 64, 191, 192, 255};
        var grid = new Grid(256, 1) {
            @Override Kind kind(int x, int z) { return Arrays.binarySearch(outlets, x) >= 0 ? Kind.SEA : Kind.FOREIGN; }
        };
        var resident = new ArrayList<Long>();
        var graph = grid.drainage((upper, payload, material, resume) -> {
            assertTrue(upper >= payload);
            if (resume) resident.add(payload);
        });
        var base = graph.solveBase(KEY);
        List<Integer> calls = new ArrayList<>();
        var working = graph.solve(KEY, new Surface() {
            @Override public Sample sample(Leaf leaf) { throw new AssertionError("no owned samples"); }
            @Override public Sample terminal(Leaf leaf) {
                calls.add(leaf.site().x() / 4);
                return new Sample(-4.0f, 0.0);
            }
        }, base);
        assertEquals(Arrays.stream(outlets).boxed().toList(), calls);
        assertEquals(3, resident.size());
        // The graph has no arcs, ports or saddles. The index belongs to geometry once. No solve scratch survives.
        assertEquals(32L * outlets.length, resident.get(1) - resident.get(0));
        assertEquals(36L * outlets.length, resident.get(2) - resident.get(1));
        assertEquals(256, working.nodeCount());
        assertEquals(outlets.length, working.orderedCount());
        for (int i = 0; i < working.nodeCount(); i++) {
            int which = Arrays.binarySearch(outlets, i);
            assertEquals(i, working.nodeKey(i));
            assertEquals(-1, working.receiver(i));
            assertEquals(0, working.exactGeometricArea(i));
            assertEquals(0L, Double.doubleToRawLongBits(working.weightedArea(i)));
            if (which >= 0) {
                assertEquals(i, working.downstreamFirst(which));
                assertEquals(grid.outlet(i, 0), working.outletId(i));
                assertEquals(-4.0f, working.spill(i));
                assertEquals(0, working.flatRank(i));
                assertEquals(0.0f, base.elevation(i));
            } else {
                assertEquals(INACTIVE_HEIGHT, Float.floatToRawIntBits(working.elevation(i)));
                assertEquals(INACTIVE_HEIGHT, Float.floatToRawIntBits(base.elevation(i)));
                assertEquals(Round6Contracts.NO_KEY, working.outletId(i));
                assertEquals(Float.POSITIVE_INFINITY, working.spill(i));
                assertEquals(-1, working.flatRank(i));
            }
        }
    }

    @Test
    void wideFlatFrontiersPreserveTheReferenceBfsAndReverseScatterBits() {
        // Each independent 3x3 flat has a west-centre terminal. An inactive column separates neighbouring flats.
        // Multiple parents claim several east-side leaves in the same rank wave.
        var grid = new Grid(4 * 521, 3) {
            @Override Kind kind(int x, int z) {
                if ((x & 3) == 3) return Kind.FOREIGN;
                return (x & 3) == 0 && z == 1 ? Kind.SEA : Kind.OWNED;
            }
            @Override double runoff(int x, int z) { return (x & 3) == 0 && z == 0 ? 0x1.0p51 : 0.0625; }
        };
        var admissions = new ArrayList<List<Long>>();
        var graph = grid.drainage((upper, payload, material, resume) -> admissions.add(List.of(upper, payload)));
        List<List<Long>> serialAdmissions = null;
        for (int workers : new int[]{1, 4}) {
            admissions.clear();
            try (var rows = new RowParallel(workers, null, SolveControl.NONE)) {
                assertReference(graph.solveBase(KEY, rows, 0), grid);
            }
            if (workers == 1) serialAdmissions = List.copyOf(admissions);
            else assertEquals(serialAdmissions, admissions);
        }
    }

    private static void assertReference(AdaptiveDrainage.Snapshot result, Grid grid) {
        int n = result.nodeCount();
        int[][] ids = new int[grid.height][grid.width];
        int[] ranks = new int[n], receiver = new int[n], queue = new int[n];
        Arrays.fill(receiver, -1);
        double[] weighted = new double[n];
        long[] geometric = new long[n];
        List<List<Integer>> children = new ArrayList<>(n);
        int end = 0;
        for (int i = 0; i < n; i++) {
            int x = (int) result.x(i) / 4, z = (int) result.z(i) / 4;
            ids[z][x] = i;
            children.add(new ArrayList<>());
            ranks[i] = grid.kind(x, z) == Kind.FOREIGN ? -1 : Math.max(x & 3, Math.abs(z - 1));
            if (ranks[i] == 0) queue[end++] = i;
            if (ranks[i] > 0) {
                geometric[i] = 16;
                weighted[i] = 16 * grid.runoff(x, z);
            }
        }
        for (int i = 0; i < n; i++) {
            if (ranks[i] <= 0) continue;
            int x = (int) result.x(i) / 4, z = (int) result.z(i) / 4, best = Integer.MAX_VALUE;
            for (int row = Math.max(0, z - 1); row <= Math.min(grid.height - 1, z + 1); row++) {
                for (int col = Math.max(0, x - 1); col <= Math.min(grid.width - 1, x + 1); col++) {
                    int id = ids[row][col];
                    if (ranks[id] == ranks[i] - 1) best = Math.min(best, id);
                }
            }
            receiver[i] = best;
            children.get(best).add(i);
        }
        for (int at = 0; at < end; at++) {
            for (int child : children.get(queue[at])) queue[end++] = child;
        }
        assertEquals(end, result.orderedCount());
        for (int at = end - 1; at >= 0; at--) {
            int id = queue[at];
            assertEquals(id, result.downstreamFirst(at));
            if (receiver[id] >= 0) {
                geometric[receiver[id]] += geometric[id];
                weighted[receiver[id]] += weighted[id];
            }
        }
        for (int id = 0; id < n; id++) {
            int x = (int) result.x(id) / 4;
            assertEquals(ranks[id] < 0 ? Round6Contracts.NO_KEY : grid.outlet(x & ~3, 1), result.outletId(id));
            assertEquals(ranks[id], result.flatRank(id));
            assertEquals(receiver[id], result.receiver(id));
            assertEquals(geometric[id], result.exactGeometricArea(id));
            assertEquals(Double.doubleToRawLongBits(weighted[id]), Double.doubleToRawLongBits(result.weightedArea(id)));
        }
    }

    @Test
    void reversedWorkerCompletionReportsTheFirstUnroutableLogicalLeaf() {
        var grid = new Grid(1300, 1) {
            @Override Kind kind(int x, int z) { return x == 0 ? Kind.SEA : Kind.OWNED; }
            @Override public Crossing crossing(Leaf from, Leaf to) { return null; }
        };
        var graph = grid.drainage((upper, payload, material, resume) -> {});
        var reverse = new RowParallel.BatchFactory() {
            @Override public Thread newThread(Runnable task) { throw new AssertionError(); }
            @Override public RowParallel.BatchExecutor batches(int workers, SolveControl control) {
                return new RowParallel.BatchExecutor() {
                    @Override public void forRows(int rows, RowParallel.RowTask task) { task.run(0, rows); }
                    @Override public void forTasks(int count, IntConsumer task) {
                        for (int band = count - 1; band >= 0; band--) task.accept(band);
                    }
                    @Override public void forLanes(int lanes, int count, RowParallel.LaneTask task) {
                        forTasks(count, index -> task.run(0, index));
                    }
                    @Override public void close() {}
                };
            }
        };
        try (var rows = new RowParallel(4, reverse, SolveControl.NONE)) {
            Refusal refused = assertThrows(Refusal.class, () -> graph.solveBase(KEY, rows, 0));
            assertEquals(Reason.NO_LEGAL_ROUTE, refused.reason());
            assertEquals("no legal outlet for " + new Bounds(4, 0, 8, 4), refused.getMessage());
        }
    }

    @Test
    void anAllInactiveSolveObservesCancellationAfterGeometryConstruction() {
        var cancelled = new AtomicBoolean();
        var control = new SolveControl() {
            @Override public boolean cancelled() { return cancelled.get(); }
            @Override public void progress(String stage, double fraction) {}
        };
        var grid = new Grid(256, 1) {
            @Override Kind kind(int x, int z) { return Kind.FOREIGN; }
        };
        var graph = new AdaptiveDrainage(grid.domain((upper, payload, material, resume) -> {}), control);
        cancelled.set(true);
        assertThrows(CancellationException.class, () -> graph.solveBase(KEY));
    }

    @Test
    void equalTerminalLevelsRetainTheFirstLogicalNodesRawZero() {
        // Compare the small heap and the radix path with inactive holes and >1024 live terminals.
        for (int width : new int[]{3, 1104}) {
            var grid = new Grid(width, 1) {
                @Override Kind kind(int x, int z) {
                    return x == 1 ? Kind.OWNED : x == 3 || x == 5 ? Kind.FOREIGN : Kind.SEA;
                }
                @Override public Site exactSample(int x, int z) {
                    Site site = super.exactSample(x, z);
                    return new Site(x, z, new Sample(x / 4 == 0 ? +0f : -0f, 1.0), site.kind(), site.terminal(), site.outletId());
                }
                @Override public Crossing crossing(Leaf from, Leaf to) {
                    Crossing crossing = super.crossing(from, to);
                    return new Crossing(crossing.fromX(), crossing.fromZ(), crossing.toX(), crossing.toZ(), -0.0f, true);
                }
            };
            var drainage = grid.drainage((upper, payload, material, resume) -> {});
            var base = drainage.solveBase(KEY);
            var reversed = drainage.solve(KEY, new Surface() {
                @Override public Sample sample(Leaf leaf) { return leaf.site().base(); }
                @Override public Sample terminal(Leaf leaf) { return new Sample(leaf.site().x() / 4 == 0 ? -0f : +0f, 1.0); }
            });
            assertEquals(1, (int) base.x(1) / 4);
            assertEquals(0, Float.floatToRawIntBits(base.spill(1)));
            assertEquals(Integer.MIN_VALUE, Float.floatToRawIntBits(reversed.spill(1)));
        }
    }

    private abstract static class Grid implements Source {
        final int width, height;
        Grid(int width, int height) { this.width = width; this.height = height; }
        abstract Kind kind(int x, int z);
        long outlet(int x, int z) { return (1L << 55) + (long) z * width + x; }
        double runoff(int x, int z) { return 1.0; }
        AdaptiveDrainage drainage(MaterialAdmission admission) {
            return new AdaptiveDrainage(domain(admission), SolveControl.NONE);
        }
        Domain domain(MaterialAdmission admission) {
            return new Domain(new Bounds(0, 0, 4 * width, 4 * height),
                new Profile(128, 32, 4), this, 4 * width * height, admission);
        }
        @Override public Coverage coverage(Bounds b) {
            long[] area = new long[Kind.values().length];
            for (int z = b.z0(); z < b.z1(); z++) {
                for (int x = b.x0(); x < b.x1(); x++) area[kind(x / 4, z / 4).ordinal()]++;
            }
            return new Coverage(area[Kind.OWNED.ordinal()], area[Kind.SEA.ordinal()], area[Kind.FOREIGN.ordinal()], 0);
        }
        @Override public boolean needsRefinement(Bounds b, int spacing, Coverage cover) { return spacing > 4; }
        @Override public Site exactSample(int x, int z) {
            int col = x / 4, row = z / 4;
            Kind kind = kind(col, row);
            Terminal terminal = kind == Kind.SEA ? Terminal.SEA : Terminal.NONE;
            float height = kind == Kind.FOREIGN ? Float.intBitsToFloat(INACTIVE_HEIGHT) : 0.0f;
            return new Site(x, z, new Sample(height, runoff(col, row)), kind, terminal,
                terminal == Terminal.NONE ? Round6Contracts.NO_KEY : outlet(col, row));
        }
        @Override public Crossing crossing(Leaf from, Leaf to) {
            Bounds a = from.bounds(), b = to.bounds();
            int x = Math.clamp(to.site().x(), a.x0(), a.x1() - 1), z = Math.clamp(to.site().z(), a.z0(), a.z1() - 1);
            return new Crossing(x, z, Math.clamp(x, b.x0(), b.x1() - 1), Math.clamp(z, b.z0(), b.z1() - 1),
                0.0f, to.site().terminal() != Terminal.NONE);
        }
    }
}
