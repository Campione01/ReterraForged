package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import static org.junit.jupiter.api.Assertions.*;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicIntegerArray;
import org.junit.jupiter.api.Test;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.*;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.Terminal;

class AdaptiveStableSurfaceReadsTest {
    private static final int N = 4 * AdaptiveSurfaceBatch.SIZE - 27, INACTIVE = 77, GUARD = 99;

    @Test
    void aSingleValuePageNeverPaysForASecondMask() {
        for (int edges : new int[] {1, 63, 64, 4095, 4096}) {
            var requests = new ArrayList<Long>();
            var budget = new AdaptiveFlowStorage.Budget(requests::add);
            long initial = budget.bytes();
            var changes = new AdaptiveFlowStorage.Changes(edges, true);
            changes.append(0, Integer.MIN_VALUE, budget);
            assertEquals(12L * Math.ceilDiv(edges, 64) + 4L * edges, budget.payload());
            if (edges == 4096) assertEquals(21_392L, requests.getLast());
            long first = budget.bytes();
            for (int i = 1; i < edges; i++) changes.append(i, Integer.MIN_VALUE, budget);
            assertEquals(first, budget.bytes());
            assertEquals(Integer.MIN_VALUE, changes.get(edges - 1, 0));
            changes.release(budget);
            assertEquals(initial, budget.bytes());
            assertEquals(0, budget.payload());
        }
    }

    @Test
    void shareOnlyWhenTheTailPageCanSaveMoreThanTheExtraMask() {
        // At 4,232 edges the aligned tail and 67-word mask both cost 576 B.
        // One more edge makes the tail cost 592 B, the first profitable size.
        for (int edges : new int[] {4097, 4224, 4225, 4232, 4233}) {
            var budget = new AdaptiveFlowStorage.Budget(ignored -> {});
            long initial = budget.bytes();
            var changes = new AdaptiveFlowStorage.Changes(edges, true);
            var plain = new AdaptiveFlowStorage.Changes(edges);
            boolean shared = edges == 4233;
            int words = Math.ceilDiv(edges, Long.SIZE);
            long mask = shared ? 576L : 0L;
            changes.append(0, Integer.MIN_VALUE, budget);
            assertEquals(plain.bytesFor(1) + mask, budget.bytes() - initial);
            assertEquals(changes.bytesFor(1), budget.bytes() - initial);
            for (int edge = 1; edge < edges; edge++) changes.append(edge, Integer.MIN_VALUE, budget);
            assertEquals(plain.bytesFor(edges) - (shared ? 16 : 0), budget.bytes() - initial);
            assertEquals(changes.bytesFor(shared ? words : edges), budget.bytes() - initial);
            assertEquals(Integer.MIN_VALUE, changes.get(edges - 1, 0));
            changes.release(budget);
            assertEquals(initial, budget.bytes());
            assertEquals(0, budget.payload());
        }
    }

    @Test
    void directedPassRunsCrossThePageBoundaryAndEndInAPartialWord() {
        int edges = 3 * 4096 + 17;
        var budget = new AdaptiveFlowStorage.Budget(ignored -> {});
        var changes = new AdaptiveFlowStorage.Changes(edges, true);
        int certified = Float.floatToRawIntBits(-7f);
        int[] expected = new int[edges];
        for (int edge = 0; edge < edges; edge++) {
            // The first 2,048 reciprocal pairs use distinct signed zeros. The middle
            // pages have repeated levels and gaps, then 17 more independent levels.
            if (edge < 4096 || edge >= 3 * 4096) {
                expected[edge] = Float.floatToRawIntBits((edge & 1) == 0 ? +0f : -0f);
            } else if (edge % 64 == 61) {
                expected[edge] = certified;
                continue;
            } else {
                expected[edge] = Float.floatToRawIntBits(12.5f);
            }
            changes.append(edge, expected[edge], budget);
        }
        assertEquals(20L * Math.ceilDiv(edges, 64) + 2L * 4096 * Integer.BYTES, budget.payload());
        for (int edge = 0; edge < edges; edge++) assertEquals(expected[edge], changes.get(edge, certified), "edge " + edge);
        changes.release(budget);
        assertEquals(0, budget.payload());
    }

    @Test
    void packedBaselinePassesAndOrderedExceptionsShareOnePredicatePerOwnedLeaf() {
        var leaves = new AdaptiveLeaves(new Bounds(0, 0, 4 * N, 4), new Profile(128, 32, 4), N);
        for (int i = 0; i < N; i++) {
            Kind kind = i == 0 ? Kind.SEA : i == GUARD ? Kind.GUARD : i == INACTIVE ? Kind.FOREIGN : Kind.OWNED;
            Terminal terminal = i == 0 ? Terminal.SEA : i == GUARD ? Terminal.AUTHORIZED_PARTITION : Terminal.NONE;
            Coverage area = new Coverage(kind == Kind.OWNED ? 16 : 0, kind == Kind.SEA ? 16 : 0,
                kind == Kind.FOREIGN ? 16 : 0, kind == Kind.GUARD ? 16 : 0);
            var site = new Site(4 * i, 0, new Sample(i == 0 ? +0f : i, 1 + Math.scalb((double) i, -44)), kind, terminal,
                terminal == Terminal.NONE ? Round6Contracts.NO_KEY : i);
            leaves.append(2, new Bounds(4 * i, 0, 4 * i + 4, 4), area, site, ignored -> {});
        }
        var builder = new CompactAdaptiveGraph.Builder(leaves, new AdaptiveIncidenceIndexTest.PackedStore(2048), ignored -> {}, 0, 0);
        for (int i = 0; i < N; i++) {
            builder.beginLeaf(i);
            if (i + 1 == N || i == INACTIVE || i + 1 == INACTIVE) continue;
            for (int dir = 0; dir < 2; dir++) {
                int a = i + dir, b = i + 1 - dir;
                if (leaves.owned(a) == 0) continue;
                int x = 4 * a + (dir == 0 ? 3 : 0);
                builder.add(a, b, leaves.get(a), new Crossing(x, 0, x + (dir == 0 ? 1 : -1), 0,
                    b == 0 ? -0f : i == 1 && dir == 1 ? 4.5f : 3 + i, i == 45), true);
            }
        }
        var graph = builder.finish(SolveControl.NONE);
        var active = AdaptiveFlowIndex.build(leaves, SolveControl.NONE, ignored -> {});
        var budget = new AdaptiveFlowStorage.Budget(ignored -> {});
        var a = new AdaptiveFlowStorage.Changes(graph.edgeCount());
        var b = new AdaptiveFlowStorage.Changes(graph.edgeCount());
        assertTrue(graph.edgeCount() > 4096);
        var c = new AdaptiveFlowStorage.Changes(graph.edgeCount(), true);
        var d = new AdaptiveFlowStorage.Changes(graph.edgeCount());
        var scalar = new Reference();
        var fast = new StableProjection();
        assertTrue(graph.residentContacts() && graph.spilledPayloadBytes() != 0);
        var tree = new AdaptiveSurfaceSampling.Hierarchy(new Profile(128, 32, 4), new Bounds(0, 0, 4 * N, 4), leaves,
            new Coverage(16L * (N - 3), 16, 16, 16), N, null);
        var fields = new AdaptiveLeafFlow.Fields(tree, active, false, budget);
        var state = fields.downstream;
        var expected = new ArrayList<Sample>();
        var current = new ArrayList<Sample>();
        try (var rows = new RowParallel(16)) {
            AdaptiveFlowSurfaceReads.readPasses(fields, graph, scalar, null, a, b, budget, SolveControl.NONE);
            AdaptiveFlowSurfaceReads.samples(leaves, active, scalar, null, budget, SolveControl.NONE, (node, sample) -> expected.add(sample));
            AdaptiveFlowSurfaceReads.readPasses(fields, graph, fast, rows, c, d, budget, SolveControl.NONE);
            assertArrayEquals(new int[active.size], fields.receiver);
            assertArrayEquals(new int[active.size], fields.outlet);
            assertArrayEquals(new int[active.size], fields.smallArea);
            AdaptiveFlowSurfaceReads.samples(leaves, active, state, fast, rows, budget, SolveControl.NONE, (node, sample) -> current.add(sample));
        }
        assertEquals(expected, current);
        for (int i = 0; i < N; i++) assertEquals(leaves.owned(i) > 0 ? 1 : 0, fast.calls.get(i));
        assertEquals(active.size, fast.slots);
        assertEquals(graph.edgeCount() - 2, fast.numeric + fast.detailed);
        assertTrue(fast.numeric > graph.edgeCount() * 0.9);
        assertEquals(List.of(GUARD - 1, GUARD + 1), fast.guards);
        for (int edge = 0; edge < graph.edgeCount(); edge++) {
            int raw = Float.floatToRawIntBits(graph.baseElevation(edge)), packed = graph.packedCrossing(edge);
            assertEquals(a.get(edge, raw), c.get(edge, raw));
            assertEquals(b.get(edge, packed), d.get(edge, packed));
        }
        assertEquals(Float.floatToRawIntBits(-0f), c.get(0, Float.floatToRawIntBits(graph.baseElevation(0))));
        assertEquals(Float.floatToRawIntBits(3f), c.get(1, 0));
        assertEquals(Float.floatToRawIntBits(3.375f), c.get(2, 0));
    }

    private static class Reference implements Surface {
        static boolean changed(int node) { return node > 0 && node % 89 == 0; }
        static int node(Leaf leaf) { return leaf.site().x() / 4; }
        static float datum(float raw) { return raw == 0f ? -0f : raw * 0.75f; }
        @Override public Sample sample(Leaf leaf) {
            var raw = leaf.site().base();
            return new Sample(datum(raw.elevation()) + (changed(node(leaf)) ? 4f : 0f), raw.runoff());
        }
        @Override public Sample terminal(Leaf leaf) {
            return leaf.site().terminal() == Terminal.SEA ? leaf.site().base() : new Sample(170f, 0);
        }
        @Override public Crossing crossing(Leaf a, Leaf b, Crossing base) {
            boolean current = changed(node(a)) || (b.site().terminal() == Terminal.NONE ? changed(node(b))
                : datum(b.site().base().elevation()) != terminal(b).elevation());
            return new Crossing(base.fromX(), current ? 1 : base.fromZ(), base.toX(), current ? 1 : base.toZ(),
                current ? datum(base.elevation()) + 2f : datum(base.elevation()), false);
        }
    }

    private static final class StableProjection extends Reference implements AdaptiveSurfaceBatch.Stable {
        final AtomicIntegerArray calls = new AtomicIntegerArray(N);
        final List<Integer> guards = new ArrayList<>();
        final Thread owner = Thread.currentThread();
        int slots, numeric, detailed;
        @Override public boolean supportsBatches() { return true; }
        @Override public long batchBytes(int count) { return 4096L * count; }
        @Override public boolean changes(Bounds b) { int n = b.x0() / 4; calls.incrementAndGet(n); return changed(n); }
        @Override public float baselineElevation(float raw) { return datum(raw); }
        @Override public void recordReads(int s, int n, int d) { slots += s; numeric += n; detailed += d; }
        @Override public Crossing classifiedCrossing(Leaf a, Leaf b, Crossing base, int mask) {
            if (b.site().terminal() == Terminal.AUTHORIZED_PARTITION) {
                assertSame(owner, Thread.currentThread());
                guards.add(node(a));
            } else {
                assertTrue(changed(node(a)) || changed(node(b)), "unchanged edge was materialized");
            }
            assertEquals(changed(node(a)) ? 0 : 1, mask & 1);
            return super.crossing(a, b, base);
        }
        @Override public Sample classifiedSample(Leaf leaf, int mask) {
            assertTrue(changed(node(leaf)) || leaf.site().terminal() == Terminal.AUTHORIZED_PARTITION);
            return leaf.site().terminal() == Terminal.NONE ? super.sample(leaf) : super.terminal(leaf);
        }
        @Override public void classifiedCrossings(RowParallel rows, Leaf[] a, Leaf[] b, Crossing[] base, Crossing[] current,
                                                  RuntimeException[] errors, int count, byte[] masks) {
            for (int i = 0; i < count; i++) current[i] = classifiedCrossing(a[i], b[i], base[i], masks[i]);
        }
        @Override public void classifiedSamples(RowParallel rows, Leaf[] leaves, Sample[] current, RuntimeException[] errors,
                                                int count, byte[] masks) {
            for (int i = 0; i < count; i++) current[i] = classifiedSample(leaves[i], masks[i]);
        }
        @Override public void crossings(RowParallel r, Leaf[] a, Leaf[] b, Crossing[] c, Crossing[] d, RuntimeException[] e, int n) {
            throw new AssertionError("unclassified batch");
        }
        @Override public void samples(RowParallel r, Leaf[] l, Sample[] s, RuntimeException[] e, int n) {
            throw new AssertionError("unclassified samples");
        }
    }
}
