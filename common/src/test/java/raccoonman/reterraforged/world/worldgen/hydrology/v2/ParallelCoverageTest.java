package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import static org.junit.jupiter.api.Assertions.*;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.*;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.EpochKey;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.Terminal;

/** The worker publication against {@link RegularCoverage} on a coast with ponds, foreign land and corridor anchors. */
class ParallelCoverageTest {
    private static final int SPACING = 16, NODES = 65, SIDE = SPACING * NODES;
    private static final double CUT = 0.125;

    @ParameterizedTest @ValueSource(ints = {1, 16})
    void publishesTheScalarProduct(int workers) throws IOException {
        try (var rows = new RowParallel(workers, null, SolveControl.NONE)) {
            var coast = new Coast(rows, 0, 0);
            var flow = coast.flow();
            sameProduct(flow, List.of(), coast);
            sameProduct(flow, spans(flow, false), coast);
        }
    }

    @Test void negativeBlocksAndSpansOfTwoIntervalsKeepTheScalarProduct() throws IOException {
        try (var rows = new RowParallel(16, null, SolveControl.NONE)) {
            // The coarse cells of 128 blocks are cut by every side of this frame.
            var coast = new Coast(rows, -33 * SPACING, -17 * SPACING);
            var flow = coast.flow();
            var mapped = sameProduct(flow, spans(flow, true), coast);
            assertTrue(mapped.stream().anyMatch(span -> span.x(0) < 0 && span.z(0) < 0 && span.area(0) > 0 && span.area(1) > 0));
        }
    }

    private static List<FineCorridor.Span> sameProduct(RegularFlow flow, List<FineCorridor.Span> spans, Coast coast) throws IOException {
        coast.grants.clear();
        var expected = RegularCoverage.publish(flow, spans);
        var scalar = List.copyOf(coast.grants);
        coast.grants.clear();
        coast.probed.set(0);
        coast.published = 0;
        var actual = ParallelCoverage.publish(flow, spans, coast);
        boolean parallel = coast.rows.threads() > 1;
        assertEquals(parallel, coast.probed.get() > 0, "one worker keeps the scalar path");
        assertEquals(parallel ? actual.coverage().size() : 0, coast.published);

        assertArrayEquals(bytes(expected.coverage()), bytes(actual.coverage()));
        assertEquals(expected.coverage().sampledNodeCount(), actual.coverage().sampledNodeCount());
        assertEquals(expected.coverage().bytes(), actual.coverage().bytes());
        assertEquals(expected.corridors().size(), actual.corridors().size());
        for (int i = 0; i < spans.size(); i++) {
            var a = expected.corridors().get(i);
            var b = actual.corridors().get(i);
            assertEquals(List.of(a.reach(), a.from(), a.to(), a.size()), List.of(b.reach(), b.from(), b.to(), b.size()));
            for (int part = 0; part < a.size() - 1; part++) assertEquals(a.area(part), b.area(part));
        }
        if (parallel) {
            // The lanes fit the lease the route left behind, and the publication itself asks for the same bytes.
            assertEquals(scalar.size(), coast.grants.size());
            assertTrue(coast.grants.getFirst() <= flow.publication.total());
            assertEquals(scalar.getLast(), coast.grants.getLast());
        } else {
            assertEquals(scalar, coast.grants, "one worker asks for what the scalar path asks for");
        }
        return actual.corridors();
    }

    @Test void meetsTheFirstRefusalInCanonicalOrder() {
        try (var rows = new RowParallel(16, null, SolveControl.NONE)) {
            var coast = new Coast(rows, 0, 0);
            var flow = coast.flow();
            var spans = spans(flow, false);
            var published = RegularCoverage.publish(flow, spans).coverage();

            int size = published.size();
            coast.broken = Set.of(coast.key(published.leaf(size / 3)), coast.key(published.leaf(size / 2)), coast.key(published.leaf(size - 1)));
            var first = published.leaf(size / 3);
            assertEquals("no surface at " + first.x() + ", " + first.z(), sameRefusal(flow, spans, coast));
            coast.broken = Set.of();

            var intact = flow.publication;
            flow.publication = new RegularDrainage.Publication(
                new Domain(coast.frame, intact.domain().profile(), coast, published.sampledNodeCount() - 1, coast),
                intact.control(), intact.total(), intact.payload(), intact.material(), intact.census());
            assertEquals("regular coverage reached " + (published.sampledNodeCount() - 1) + " supports", sameRefusal(flow, spans, coast));
            flow.publication = intact;

            var stale = new ArrayList<>(spans);
            var span = spans.get(7);
            stale.set(7, FineCorridor.Span.restore(span.reach() + 1, span.from(), span.to(), 0, stations(span), new double[] {1}));
            assertEquals("stale coverage endpoint for reach " + (span.reach() + 1), sameRefusal(flow, stale, coast));
        }
    }

    private static String sameRefusal(RegularFlow flow, List<FineCorridor.Span> spans, Coast coast) {
        var expected = assertThrows(Refusal.class, () -> RegularCoverage.publish(flow, spans));
        var actual = assertThrows(Refusal.class, () -> ParallelCoverage.publish(flow, spans, coast));
        assertEquals(expected.reason(), actual.reason());
        assertEquals(expected.getMessage(), actual.getMessage());
        return actual.getMessage();
    }

    private static byte[] bytes(AdaptiveCoverage coverage) throws IOException {
        var out = new ByteArrayOutputStream();
        var all = new AdaptiveFacts.Range(out, 0, Long.MAX_VALUE);
        coverage.write(new DataOutputStream(all), all);
        return out.toByteArray();
    }

    private static double[] stations(FineCorridor.Span span) {
        return new double[] {span.x(0), span.z(0), 12, 12, 1, 0, span.x(1), span.z(1), 12, 12, 1, 1};
    }

    /** One reach from every fifth owned node to its owned receiver, neighbours included. A split one has a station inside the support of its start. */
    private static List<FineCorridor.Span> spans(RegularFlow flow, boolean split) {
        var spans = new ArrayList<FineCorridor.Span>();
        for (int i = 0; i < flow.nodeCount(); i++) {
            int to = flow.receiver(i);
            if (!flow.owned(i) || to < 0 || !flow.owned(to) || i % 5 != 0 && i % 7 != 0) continue;
            double x = flow.x(i) + (flow.x(to) - flow.x(i)) * CUT, z = flow.z(i) + (flow.z(to) - flow.z(i)) * CUT;
            spans.add(split
                ? FineCorridor.Span.restore(flow.nodeKey(i), flow.nodeKey(i), flow.nodeKey(to), 8, new double[] {flow.x(i), flow.z(i), 12, 12, 1, 0,
                    x, z, 12, 12, 1, CUT, flow.x(to), flow.z(to), 12, 12, 1, 1}, new double[] {1, 1})
                : FineCorridor.Span.restore(flow.nodeKey(i), flow.nodeKey(i), flow.nodeKey(to), 0,
                    new double[] {flow.x(i), flow.z(i), 12, 12, 1, 0, flow.x(to), flow.z(to), 12, 12, 1, 1}, new double[] {1}));
        }
        assertTrue(spans.size() > 100);
        return spans;
    }

    private static final class Coast implements Source, AdaptiveSamplingRows, CoverageProbes, MaterialAdmission {
        final RowParallel rows;
        final Bounds frame;
        final Thread owner = Thread.currentThread();
        final List<Long> grants = new ArrayList<>();
        final AtomicInteger probed = new AtomicInteger();
        volatile Set<Long> broken = Set.of();
        int published;

        Coast(RowParallel rows, int x0, int z0) {
            this.rows = rows;
            frame = new Bounds(x0, z0, x0 + SIDE, z0 + SIDE);
        }

        private long key(int x, int z) { return (long) (z - frame.z0()) * SIDE + x - frame.x0(); }

        long key(AdaptiveCoverage.Leaf leaf) { return key(leaf.x(), leaf.z()); }

        RegularFlow flow() {
            var lattice = new Lattice(NODES, NODES, SPACING);
            var land = new byte[lattice.size];
            var height = new float[lattice.size];
            var rain = new float[lattice.size];
            Arrays.fill(rain, 1f);
            for (int i = 0; i < land.length; i++) {
                if (lattice.onBorder(i) || kindAt(frame.x0() + i % NODES * SPACING, frame.z0() + i / NODES * SPACING) != Kind.OWNED) continue;
                land[i] = 1;
                height[i] = 12 + (i * 31 % 17) / 4f;
            }
            var state = new ErosionState(lattice, height, land, rain, rain, rain, 0);
            state.epochOriginX = frame.x0();
            state.epochOriginZ = frame.z0();
            var domain = new Domain(frame, new Profile(128, 32, 4), this, 1 << 20, this);
            var input = new AdaptiveEpochInput("coast", domain, (st, flow) -> leaf -> leaf.site().base(), null, 16);
            var material = new EpochDrainage(state, new FlowRouting(lattice));
            var engine = new RegularDrainage(input, 0, state, material, height, rows, SolveControl.NONE);
            return (RegularFlow) engine.solveBase(new EpochKey("coast", 30, 0), rows, 0);
        }

        private Kind kindAt(int blockX, int blockZ) {
            int x = blockX - frame.x0(), z = blockZ - frame.z0();
            if (x < SPACING || z < SPACING || x >= SIDE - SPACING || z >= SIDE - SPACING) return Kind.GUARD;
            if (x + z + 24 * Math.sin(x / 23.0) >= 1500) return Kind.SEA;
            if (x < 200 + 9 * Math.cos(z / 11.0) && z > 800) return Kind.FOREIGN;
            int dx = x % SPACING - 8, dz = z % SPACING - 8;
            boolean pond = (x / SPACING * 7 + z / SPACING * 3) % 11 == 0 && dx * dx + dz * dz < 30;
            return pond ? Kind.SEA : Kind.OWNED;
        }

        private boolean pinned(int x, int z, Kind kind) {
            if (kind == Kind.OWNED) return false;
            if (kind == Kind.GUARD || x % SPACING == 0 && z % SPACING == 0) return true;
            if (kind == Kind.FOREIGN) return false;
            for (int d = 0; d < 9; d++) if (kindAt(x + d % 3 - 1, z + d / 3 - 1) == Kind.OWNED) return true;
            return false;
        }

        @Override public Coverage coverage(Bounds box) {
            assertSame(owner, Thread.currentThread());
            long[] n = new long[4];
            samplingRuns(box, (z, x0, x1, kind) -> n[kind.ordinal()] += x1 - x0);
            return new Coverage(n[0], n[1], n[2], n[3]);
        }

        @Override public Site exactSample(int x, int z) {
            assertSame(owner, Thread.currentThread());
            if (broken.contains(key(x, z))) throw new Refusal(Reason.MISSING_SURFACE, "no surface at " + x + ", " + z);
            var kind = kindAt(x, z);
            if (!pinned(x, z, kind)) return new Site(x, z, new Sample(12, 1), kind, Terminal.NONE, Round6Contracts.NO_KEY);
            var terminal = kind == Kind.SEA ? Terminal.SEA : kind == Kind.GUARD ? Terminal.AUTHORIZED_PARTITION : Terminal.FOREIGN_FIXED;
            return new Site(x, z, new Sample(0, 0), kind, terminal, key(x, z));
        }

        @Override public Crossing crossing(Leaf from, Leaf to) { throw new AssertionError("regular routing requested a native pass"); }

        @Override public RowParallel samplingRows() { return rows; }

        @Override public void samplingRuns(Bounds root, RunVisitor visitor) {
            for (int z = root.z0(); z < root.z1(); z++) {
                for (int x = root.x0(); x < root.x1();) {
                    var kind = kindAt(x, z);
                    int end = x + 1;
                    while (end < root.x1() && kindAt(end, z) == kind) end++;
                    visitor.accept(z, x, end, kind);
                    x = end;
                }
            }
        }

        @Override public long probeBytes() { return 64; }

        @Override public int workers() { return rows.threads(); }

        @Override public void published(int leaves) {
            assertSame(owner, Thread.currentThread());
            published += leaves;
        }

        @Override public Probe open() {
            return (x, z, kind) -> {
                probed.incrementAndGet();
                assertEquals(kindAt(x, z), kind);
                // Either answer has to end at the source, in its canonical place.
                if (broken.contains(key(x, z)) && x % 2 == 0) throw new IllegalStateException("worker failure");
                return !broken.contains(key(x, z)) && !pinned(x, z, kind);
            };
        }

        @Override public void admit(long total, long payload, long material, boolean resume) { grants.add(total); }
    }
}
