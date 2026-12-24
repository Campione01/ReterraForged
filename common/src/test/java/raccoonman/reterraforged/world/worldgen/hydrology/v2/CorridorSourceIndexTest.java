package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;

import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.GraphAdmissionFixture;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.*;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.EpochPlanformCorridor.Segment;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.Terminal;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.NO_KEY;

class CorridorSourceIndexTest {
    // The preparation fixture freezes strata through the vanilla registries.
    @BeforeAll
    static void bootstrapMinecraft() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    void originalLinesUseLogicalOwnersAndExactEndpointAnchors() {
        var lines = new Lines();
        lines.check(false, 3, across(-129, -65)); // Below the active-area threshold.
        lines.check(true, 3, across(-1, -65));    // Exactly at the threshold.
        lines.check(false, 2, across(-1, -65));
        lines.check(true, 2, across(255, -65));   // Last link into the terminal.

        // The end of 2 and start of 3 meet at the same anchor. Neither forbids a branch.
        lines.check(false, 4, new Segment(63, -90, 63, -65, NO_KEY, 3));
        lines.check(true, 4, new Segment(63, -90, 63, -65, NO_KEY, (1L << 40) + 3));
        lines.check(false, 4, new Segment(-65, -65, -90, -65, 2, NO_KEY));
        lines.check(true, 4, new Segment(-65, -65, -40, -65, 2, NO_KEY)); // Same anchor, overlapping line.
        double near = Math.nextUp(-65.0);
        lines.check(true, 4, new Segment(near, -65, near, -90, 2, NO_KEY));
    }

    @Test
    void firstAcceptedLineForABelowThresholdSourceCanAlsoBeReplaced() {
        var lines = new Lines();
        var bank = across(-128, -192);
        lines.check(false, 3, bank);
        lines.put(1, -193, -192, -65, -192);
        lines.check(true, 3, bank);
        lines.check(false, 1, bank);
        lines.check(false, 3, across(-128, -65));
        lines.put(1);
        lines.check(false, 3, bank);
        lines.check(true, 3, across(-128, -65));
    }

    @Test
    void replacementsImmediatelyRetireEarlierSegmentsAcrossDistantBins() {
        var lines = new Lines();
        var original = across(-1, -65);
        double north = -257.12500001;
        var bend = new Segment(-1, north - 1e-9, -1, north + 1e-9, NO_KEY, NO_KEY);
        lines.put(2, -65, north, 63, north);
        lines.check(false, 3, original);
        lines.check(true, 3, bend);
        lines.check(false, 2, bend);
        lines.check(true, 4, new Segment(-65, north, -66, north, NO_KEY, NO_KEY));
        lines.check(false, 4, new Segment(-65, -65, -40, -65, 2, NO_KEY));

        // The conflicting proposal from 3 was only queried. Its prior line remains until put.
        lines.check(true, 4, across(127, -65));
        lines.put(3, 63, 192.5, 191, 192.5);
        var south = across(127, 192.5);
        lines.check(false, 4, across(127, -65));
        lines.check(true, 2, south);
        lines.check(true, 3, bend);

        var west = new Segment(-2113, -161, -2111, -161, NO_KEY, NO_KEY);
        lines.put(2, -65, -130, -2112.25, -130, -2112.25, -192.5, 63, -192.5);
        lines.check(false, 3, bend);
        lines.check(true, 3, west);
        lines.check(false, 2, west);
        lines.check(true, 2, south);

        var east = new Segment(3071, -487, 3073, -487, NO_KEY, NO_KEY);
        lines.put(2, -65, -513, 3072.125, -513, 3072.125, -450, 63, -450);
        lines.check(true, 3, east);
        lines.check(false, 4, west);
        lines.check(false, 4, original);
        lines.put(2); // A cutoff can shorten the accepted line to its two anchors.
        lines.check(false, 3, east);
        lines.check(true, 3, original);
        lines.check(true, 2, south);
    }

    @Test
    void sparseCellsRecycleLinksAndPreserveAcceptedRoutesAcrossPromotion() {
        for (int borrowed : new int[]{0, 1, 400}) {
            var lines = new Lines(512, 507, borrowed);
            double ax = lines.flow.x(507), bx = lines.flow.x(508);
            double mid = ax + 64;
            lines.check(true, 508, across(mid, -65));
            lines.check(false, 507, across(mid, -65));
            lines.check(false, 509, new Segment(bx, -90, bx, -65, NO_KEY, 508));
            lines.check(true, 509, new Segment(bx, -90, bx, -65, NO_KEY, 508 + (1L << 40)));
            for (int version = 0; version < 64; version++) {
                double z = version % 2 == 0 ? -192 : -96;
                lines.put(507, ax, z, bx, z);
                lines.check(true, 508, across(mid, z));
                lines.check(false, 508, across(mid, z == -192 ? -96 : -192));
                lines.check(false, 508, across(mid, -65));
            }
            assertEquals(1, lines.live.size(), "replacing a line must recycle its previous cell links");
            // This rectangle will not fit, even if all prior links were free.
            lines.put(508, bx, -1537, bx + 128, -1537);
            lines.checkPromotion(borrowed);
            lines.check(true, 509, across(bx + 64, -1537));
            lines.check(false, 509, across(bx + 64, -65));
            lines.check(true, 509, across(mid, -96));
            lines.check(false, 509, across(mid, -65));
            lines.check(true, 508, across(lines.flow.x(512) + 64, -65));
        }
    }

    @Test
    void oneVisitPerAcceptedRouteAcrossAllOverlappingSparseCells() {
        var lines = new Lines(512, 507, 400);
        double left = lines.flow.x(507), right = lines.flow.x(508);
        lines.put(507, left, -192, right, -192);
        assertEquals(1, lines.live.size());
        var visits = new ArrayList<Integer>();
        // Both misses are inside the bend. They share three cells and six cells respectively.
        for (var miss : List.of(new Segment(left + .5, -160, right - .5, -160, NO_KEY, NO_KEY),
                                new Segment(right - .5, -80, left + .5, -160, NO_KEY, NO_KEY))) {
            assertFalse(lines.index.intersects(508, miss, visits::add));
            assertEquals(List.of(507), visits);
            visits.clear();
        }
        // The query clips the source's lower x and z bounds. Its only hit is in the last cell.
        var hit = new Segment(left + 32, -100, right + .5, -100, NO_KEY, NO_KEY);
        assertTrue(lines.index.intersects(508, hit, visits::add));
        assertEquals(List.of(507), visits);
        visits.clear();
        assertFalse(lines.index.intersects(507, hit, visits::add));
        assertTrue(visits.isEmpty());
    }

    @Test
    void promotionDuringInitialScanKeepsBothEarlierAndLaterSources() {
        var lines = new Lines(512, 480, 400);
        lines.checkPromotion(400);
        for (int from = 479; from <= 512; from++) {
            var crossing = across(lines.flow.x(from) + 64, -65);
            lines.check(from >= 480, 1, crossing);
            lines.check(false, from, crossing);
        }
    }

    @Test
    void promotionCreditsTheOldColumnsOnlyDuringRebuildAtTheIdleBoundary() throws Exception {
        var lines = new Lines(512, 480, 400);
        lines.checkPromotion(400);
        var overlap = lines.live.get(1);
        var dense = lines.live.getLast();
        var vm = java.lang.management.ManagementFactory.getPlatformMXBean(com.sun.management.HotSpotDiagnosticMXBean.class);
        int reference = "false".equals(vm.getVMOption("UseCompressedOops").getValue()) ? 8 : 4;
        long denseBytes = 4L * (dense.head.length + ((int[]) dense.columns[0]).length)
            + (long) reference * ((Object[]) dense.columns[1]).length;
        try (var fixture = GraphAdmissionFixture.idleEpoch()) {
            // The synthetic grant leaves exactly one more byte pending than dense alone can credit.
            fixture.corridorWindow(denseBytes + 1, 0, denseBytes + 1);
            fixture.pendingWithoutRetiredIndex();
            fixture.liveIndex(overlap.head, overlap.columns);
            assertFalse(fixture.reservations.underPressureFor(Thread.currentThread()));
            assertTrue(fixture.reservations.underPressure(), "peers never use the owner's overlap");
            fixture.liveIndex(dense.head, dense.columns);
            assertTrue(fixture.reservations.underPressureFor(Thread.currentThread()));
        }
    }

    @Test
    void denseTiersUseInclusive64And256OnBothAxes() {
        for (boolean vertical : new boolean[]{false, true}) {
            for (int span : new int[]{64, 65, 256, 257}) {
                var flow = new Outlets(span, vertical).snapshot(1);
                var columns = new DenseColumns();
                var index = new EpochPlanformCorridor.Index(flow, 0, columns, null);
                assertEquals(span, Math.max(Math.abs(flow.x(1) - flow.x(2)), Math.abs(flow.z(1) - flow.z(2))));
                // All three tiers can return the right geometry. Check the actual occupied
                // partition as well, so moving a boundary by one block cannot pass silently.
                int tier = switch (span) { case 64 -> 0; case 65, 256 -> 1; default -> 2; };
                assertEquals(16, columns.head.length);
                assertEquals(2, Arrays.stream(columns.head).sum());
                int[] offsets = {0, 8, 12, 16};
                assertEquals(2, Arrays.stream(columns.head, offsets[tier], offsets[tier + 1]).sum(), "span " + span);
                double x = (flow.x(1) + flow.x(2)) / 2, z = (flow.z(1) + flow.z(2)) / 2;
                Segment query = vertical ? new Segment(x - 1, z, x + 1, z, NO_KEY, NO_KEY) : across(x, z);
                assertTrue(index.intersects(2, query));
                assertEquals(false, index.intersects(1, query));
            }
        }
    }

    @Test
    void denseCollisionChainTraversesTailThenBorrowedPrefixByActiveSlot() {
        var domain = new Domain(new Bounds(-384, -128, 384, 0), new Profile(128, 32, 4), new Strip(256), 6);
        var flow = new AdaptiveDrainage(domain, SolveControl.NONE).solveBase(new Round6Contracts.EpochKey("collision", 15, 0));
        int[] prefix = {-1, -1};
        var columns = new DenseColumns();
        var index = new EpochPlanformCorridor.Index(flow, 0, columns, new EpochPlanformCorridor.Workspace(prefix));
        // Logical owners 1..4 have active slots 0..3. Both signed x bins collide.
        // The chain stores owner + 1, with zero as the end marker.
        assertEquals(1, Arrays.stream(columns.head).filter(v -> v != 0).count());
        assertEquals(5, Arrays.stream(columns.head).sum());
        assertArrayEquals(new int[]{3, 4, 0}, columns.tail);
        assertArrayEquals(new int[]{0, 2}, prefix);
        for (int from = 1; from <= 4; from++) {
            var query = across(flow.x(from) + 64, flow.z(from));
            assertTrue(index.intersects(5, query), "owner " + from);
            assertEquals(false, index.intersects(from, query));
        }
    }

    @Test
    void compactSourceScanMatchesLogicalOrderAcrossInactiveGapsAndBitmapWords() {
        record Edge(int from, int to) {}
        // Three gaps use a sorted hole list. Forty gaps span two bitmap words.
        for (int rows : new int[]{3, 40}) {
            var flow = new Outlets(65, false).snapshot(rows);
            assertEquals(3 * rows, flow.nodeCount());
            assertEquals(2 * rows, flow.orderedCount());
            double threshold = 2 * 256 * 256;
            var expected = new ArrayList<Edge>();
            for (int from = 0; from < flow.nodeCount(); from++) {
                int to = flow.receiver(from);
                if (to >= 0 && flow.owned(from) && flow.weightedArea(from) >= threshold) expected.add(new Edge(from, to));
            }
            assertEquals(List.of(new Edge(1, 2), new Edge(7, 8)), expected.subList(0, 2));
            var scanned = new ArrayList<Edge>();
            flow.corridorSources(threshold, SolveControl.NONE, (from, to) -> scanned.add(new Edge(from, to)));
            assertEquals(expected, scanned);
        }
    }

    @Test
    void cancellationStillReachesLogicalLeaf1024WithNoSelectedSources() {
        var flow = new Lines(1023, 1024, 0).flow;
        assertEquals(1025, flow.nodeCount());
        assertEquals(1024, flow.orderedCount());
        var stop = new SolveControl() {
            int checks;
            @Override public boolean cancelled() { return ++checks == 2; }
            @Override public void progress(String stage, double fraction) {}
        };
        assertThrows(CancellationException.class,
            () -> new EpochPlanformCorridor.Index(flow, Double.MAX_VALUE, stop, null));
        assertEquals(2, stop.checks);
    }

    @Test
    void logicalCheckpointsBracketTheSameSourcesWithoutExtraPromotionChecks() {
        // The three interior boundaries hit an owned source, an outlet and a hole.
        var flow = new Outlets(65, false).snapshot(1100);
        var expected = new ArrayList<Integer>();
        for (int node = 0; node < flow.nodeCount(); node++) {
            if ((node & 1023) == 0) expected.add(-1);
            if (flow.receiver(node) >= 0 && flow.owned(node)) expected.add(node);
        }
        var observed = new ArrayList<Integer>();
        var control = new SolveControl() {
            int reports;
            @Override public boolean cancelled() { observed.add(-1); return false; }
            @Override public void progress(String stage, double fraction) {}
            @Override public void liveIndex(int[] head, Object... columns) { reports++; }
        };
        flow.corridorSources(0, control, (from, to) -> observed.add(from));
        assertEquals(expected, observed);
        observed.clear();
        new EpochPlanformCorridor.Index(flow, 0, control, null);
        assertEquals(3, control.reports, "sparse, overlap, dense");
        assertEquals(List.of(-1, -1, -1, -1), observed);
    }

    private static final class DenseColumns implements SolveControl {
        int[] head, tail;
        @Override public boolean cancelled() { return false; }
        @Override public void progress(String stage, double fraction) {}
        @Override public void liveIndex(int[] head, Object... columns) {
            this.head = head;
            this.tail = (int[]) columns[0];
        }
    }

    /** Parallel rows of one foreign, one owned and one outlet leaf, optionally transposed. */
    private record Outlets(int span, boolean vertical) implements Source {
        Snapshot snapshot(int rows) {
            int end = (rows - 1) * 256;
            Bounds box = vertical ? new Bounds(-256, -512, end, 256) : new Bounds(-512, -256, 256, end);
            var domain = new Domain(box, new Profile(256, 64, 8), this, 3 * rows);
            return new AdaptiveDrainage(domain, SolveControl.NONE).solveBase(new Round6Contracts.EpochKey("outlets", 15, 0));
        }

        @Override public Coverage coverage(Bounds box) {
            int low = vertical ? box.z0() : box.x0(), high = vertical ? box.z1() : box.x1();
            long width = box.area() / (high - low);
            long foreign = Math.max(0, Math.min(-256, high) - low) * width;
            long sea = Math.max(0, high - Math.max(0, low)) * width;
            return new Coverage(box.area() - foreign - sea, sea, foreign, 0);
        }

        @Override public Site leafSite(Bounds box, Coverage coverage) {
            int low = vertical ? box.z0() : box.x0();
            int along = low < -256 ? -385 : low < 0 ? -Math.min(span, 256) : Math.max(span - 256, 0);
            return vertical ? exactSample(box.centerX(), along) : exactSample(along, box.centerZ());
        }

        @Override public Site exactSample(int x, int z) {
            int along = vertical ? z : x, row = Math.floorDiv(vertical ? x : z, 256);
            if (along < -256) return new Site(x, z, new Sample(0, 0), Kind.FOREIGN, Terminal.NONE, NO_KEY);
            if (along >= 0) return new Site(x, z, new Sample(0, 0), Kind.SEA, Terminal.SEA, 7);
            return new Site(x, z, new Sample(1, 1 + Math.floorMod(row, 3)), Kind.OWNED, Terminal.NONE, NO_KEY);
        }

        @Override public Crossing crossing(Leaf from, Leaf to) {
            if (to.site().kind() != Kind.SEA) return null;
            int at = vertical ? from.site().x() : from.site().z();
            if (at != (vertical ? to.site().x() : to.site().z())) return null;
            return vertical ? new Crossing(at, -1, at, 0, 1, true) : new Crossing(-1, at, 0, at, 1, true);
        }
    }

    private static Segment across(double x, double z) {
        return new Segment(x, z - 1, x, z + 1, NO_KEY, NO_KEY);
    }

    /** Direct reference keeps only current segments per source, with no spatial filtering. */
    private static final class Lines {
        private final Snapshot flow;
        private final EpochPlanformCorridor.Index index;
        private final Map<Integer, List<Segment>> current = new LinkedHashMap<>();
        private record Layout(int[] head, Object[] columns, long addedBytes) {}
        private final List<Layout> live = new ArrayList<>();

        void checkPromotion(int borrowed) {
            assertEquals(3, live.size());
            var old = live.getFirst();
            var overlap = live.get(1);
            var dense = live.getLast();
            assertEquals(5, overlap.columns.length);
            assertEquals(2, dense.columns.length);
            assertSame(dense.head, overlap.head);
            assertSame(dense.columns[0], overlap.columns[0]);
            assertSame(dense.columns[1], overlap.columns[1]);
            assertSame(old.head, overlap.columns[2]);
            assertSame(old.columns[0], overlap.columns[3]);
            assertSame(old.columns[1], overlap.columns[4]);
            if (((int[]) old.columns[2]).length != 0) assertSame(old.columns[2], overlap.columns[0]);
            assertEquals(0, dense.addedBytes);
            assertTrue(old.addedBytes + overlap.addedBytes <= EpochPlanformCorridor.Workspace.bytes(flow.orderedCount(), borrowed));
        }

        Lines() {
            this(4, 2, 0);
        }

        Lines(int owned, int first, int borrowed) {
            int sea = -256 + 128 * owned;
            var domain = new Domain(new Bounds(-384, -128, sea + 128, 0), new Profile(128, 32, 4), new Strip(sea), owned + 2);
            flow = new AdaptiveDrainage(domain, SolveControl.NONE).solveBase(new Round6Contracts.EpochKey("strip", 15, 0));
            assertEquals(owned + 2, flow.nodeCount());
            assertEquals(owned + 1, flow.orderedCount());
            var control = new SolveControl() {
                // Hold both layouts to measure their overlap, counting shared arrays only once.
                private final IdentityHashMap<Object, Boolean> retained = new IdentityHashMap<>();
                @Override public boolean cancelled() { return false; }
                @Override public void progress(String stage, double fraction) {}
                @Override public void liveIndex(int[] head, Object... columns) {
                    long bytes = retain(head);
                    for (Object column : columns) bytes += retain(column);
                    live.add(new Layout(head, columns, bytes));
                }
                private long retain(Object column) {
                    if (retained.put(column, true) != null) return 0;
                    long payload = column instanceof int[] a ? 4L * a.length : 8L * ((Object[]) column).length;
                    return AdaptiveLeaves.arrayBytes(payload);
                }
            };
            int[] prefix = new int[borrowed];
            Arrays.fill(prefix, -1);
            var workspace = borrowed == 0 ? null : new EpochPlanformCorridor.Workspace(prefix);
            index = new EpochPlanformCorridor.Index(flow, first * 128 * 128, control, workspace);
            for (int from = first; from <= owned; from++) {
                int to = from + 1;
                assertEquals(to, flow.receiver(from));
                current.put(from, List.of(new Segment(flow.x(from), flow.z(from), flow.x(to), flow.z(to), from, to)));
            }
        }

        void put(int from, double... bends) {
            int to = flow.receiver(from), last = 1 + bends.length / 2;
            double[] x = new double[last + 1], z = new double[last + 1], zero = new double[last + 1];
            double[] width = new double[last + 1];
            long[] keys = new long[last + 1];
            Arrays.fill(width, 1);
            Arrays.fill(keys, NO_KEY);
            x[0] = flow.x(from);
            z[0] = flow.z(from);
            keys[0] = flow.nodeKey(from);
            x[last] = flow.x(to);
            z[last] = flow.z(to);
            keys[last] = flow.nodeKey(to);
            for (int i = 1; i < last; i++) {
                x[i] = bends[2 * i - 2];
                z[i] = bends[2 * i - 1];
            }
            index.put(from, new Planform.EpochReach(from, flow.basinKey(from), x, z, zero, zero, width, zero, zero, keys));
            var accepted = new ArrayList<Segment>();
            for (int i = 0; i < last; i++) accepted.add(new Segment(x[i], z[i], x[i + 1], z[i + 1], keys[i], keys[i + 1]));
            current.put(from, accepted);
        }

        void check(boolean expected, int owner, Segment query) {
            boolean direct = current.entrySet().stream().filter(line -> line.getKey() != owner)
                .flatMap(line -> line.getValue().stream()).anyMatch(query::conflicts);
            assertEquals(expected, direct, "fixture " + query);
            assertEquals(direct, index.intersects(owner, query), "owner " + owner + " testing " + query);
        }
    }

    /** One inactive leaf, an owned strip descending east and one sea outlet. */
    private record Strip(int seaStart) implements Source {
        @Override public Coverage coverage(Bounds box) {
            long inactive = Math.max(0, Math.min(-256, box.x1()) - box.x0()) * (long) (box.z1() - box.z0());
            long sea = Math.max(0, box.x1() - Math.max(seaStart, box.x0())) * (long) (box.z1() - box.z0());
            return new Coverage(box.area() - inactive - sea, sea, inactive, 0);
        }

        @Override public Site exactSample(int x, int z) {
            if (x < -256) return new Site(x, z, new Sample(0f, 0), Kind.FOREIGN, Terminal.NONE, NO_KEY);
            if (x >= seaStart) return new Site(x, z, new Sample(0f, 0), Kind.SEA, Terminal.SEA, 7);
            return new Site(x, z, new Sample(1 + seaStart / 128 - Math.floorDiv(x, 128), 1), Kind.OWNED, Terminal.NONE, NO_KEY);
        }

        @Override public Crossing crossing(Leaf from, Leaf to) {
            if (from.site().x() > to.site().x()) return null;
            return new Crossing(from.bounds().x1() - 1, -65, to.bounds().x0(), -65, from.site().base().elevation(), true);
        }
    }
}
