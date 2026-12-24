package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.*;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.Terminal;

class AdaptiveLeafStorageTest {
    private static final int FIRST = ((Integer.MAX_VALUE - 1) & -256) - 16 * 256, Z = Integer.MIN_VALUE;
    private static final Bounds FRAME = new Bounds(FIRST + 5, Z, Integer.MAX_VALUE, Z + 256);
    private static final Bounds MIXED = new Bounds(FIRST + 8, Z + 16, FIRST + 16, Z + 24);
    private static final Profile PROFILE = new Profile(256, 64, 8);
    private static final int LIMIT = 400;

    @Test
    void aCompletedHierarchyKeepsItsOriginalAdmissionsWithALargerVisitLimit() {
        try (var rows = new RowParallel(1)) {
            var source = new Census(rows, new Exact(false));
            source.initialLimit = 97;
            var oldAdmissions = new ArrayList<Long>();
            var original = AdaptiveSurfaceSampling.sample(new Domain(FRAME, PROFILE, source, 97, oldAdmissions::add), SolveControl.NONE);
            var admissions = new ArrayList<Long>();
            var extended = AdaptiveSurfaceSampling.sample(new Domain(FRAME, PROFILE, source, LIMIT, admissions::add), SolveControl.NONE);
            assertEquals(97, extended.sampledNodes());
            assertEquals(oldAdmissions, admissions);
            for (int i = 0; i < original.leaves().size(); i++) assertEquals(original.leaves().get(i), extended.leaves().get(i));
        }
    }

    @Test
    void packsBothInclusiveOffsetsAndKeepsFullCoordinatesWhenEitherAxisIsWider() {
        checkSiteStorage(new Bounds(Integer.MAX_VALUE - 65_536, Z, Integer.MAX_VALUE, Z + 65_536), 3);
        checkSiteStorage(new Bounds(-40_000, -1, 25_537, 0), 4);
        checkSiteStorage(new Bounds(-32_000, -33_000, 32_000, 32_537), 4);
        checkSiteStorage(new Bounds(Integer.MIN_VALUE, -1, Integer.MAX_VALUE, 0), 4);
    }

    private static void checkSiteStorage(Bounds frame, int wordColumns) {
        int slots = 2049;
        var leaves = new AdaptiveLeaves(frame, PROFILE, slots);
        long fixed = leaves.retainedBytes();
        var admissions = new ArrayList<Long>();
        for (int i = 0; i < slots; i++) {
            boolean last = i == slots - 1;
            int x = last ? frame.x1() - 1 : frame.x0() + i;
            int z = last ? frame.z1() - 1 : frame.z0();
            var box = new Bounds(x, z, x + 1, z + 1);
            var site = i == 0 || last
                ? new Site(x, z, new Sample(-0.0f, 0.0), Kind.SEA, Terminal.SEA, last ? Long.MAX_VALUE : 0L)
                : new Site(x, z, new Sample(i, Math.nextUp(1.0)), Kind.OWNED, Terminal.NONE, Round6Contracts.NO_KEY);
            var area = site.kind() == Kind.SEA ? new Coverage(0, 1, 0, 0) : new Coverage(1, 0, 0, 0);
            leaves.append(3, box, area, site, admissions::add);
            assertEquals(x, leaves.siteX(i));
            assertEquals(z, leaves.siteZ(i));
            assertEquals(new Leaf(box, 1, area, site), leaves.get(i));
            assertEquals(site.outletId(), leaves.outletId(i));
            assertEquals(site.base().runoff(), leaves.baseRunoff(i));
        }
        long first = 80 + wordColumns * AdaptiveLeaves.arrayBytes(4L * 2048) + AdaptiveLeaves.arrayBytes(8L * 2048);
        long tail = 80 + wordColumns * AdaptiveLeaves.arrayBytes(4) + AdaptiveLeaves.arrayBytes(8);
        long directory = AdaptiveLeaves.arrayBytes(2 * Long.BYTES);
        assertEquals(List.of(first + AdaptiveLeaves.arrayBytes(Long.BYTES), tail + directory), admissions);
        assertEquals((4L * wordColumns + 8L) * slots, leaves.payloadBytes());
        assertEquals(fixed + first + tail + directory, leaves.retainedBytes());
        assertEquals(leaves.retainedBytes(), AdaptiveLeaves.minimumBytes(frame, slots, slots));
    }

    @Test
    void projectionFollowsTheClippedInitialDirectoryThroughItsLastReplacement() {
        int page = 2048, initial = 5 * page, maximum = 13 * page - 7;
        var frame = new Bounds(0, 0, maximum, 1);
        var leaves = new AdaptiveLeaves(frame, PROFILE, initial, maximum);
        var requests = new ArrayList<Long>();
        var area = new Coverage(1, 0, 0, 0);
        var sample = new Sample(1f, 1.0);
        long overlap = 0;
        for (int i = 0; i < maximum; i++) {
            var site = new Site(i, 0, sample, Kind.OWNED, Terminal.NONE, Round6Contracts.NO_KEY);
            leaves.append(3, new Bounds(i, 0, i + 1, 1), area, site, bytes -> requests.add(leaves.retainedBytes() + bytes));
            if (i % page != 0) continue;
            // The last growth retained both the old and new directories until the copy completed.
            overlap = Math.max(overlap, requests.getLast() - leaves.retainedBytes());
            assertEquals(leaves.retainedBytes(), AdaptiveLeaves.projectedBytes(frame, initial, maximum, i + 1, 0));
            assertEquals(overlap, AdaptiveLeaves.growthOverlap(frame, initial, maximum, i + 1));
        }
        assertEquals(AdaptiveLeaves.arrayBytes(10L * Long.BYTES), overlap);
        assertEquals(leaves.retainedBytes(), AdaptiveLeaves.projectedBytes(frame, initial, maximum, maximum, 0));
    }

    @Test
    void sixteenHundredLeafPagesGrowFrom1536DirectorySlotsTo3072() {
        var frame = new Bounds(0, 0, 4096, 2048);
        int initial = 3 << 20, maximum = 8 << 20, count = 1600 * 2048;
        long page = 80 + 3 * AdaptiveLeaves.arrayBytes(4L * 2048) + AdaptiveLeaves.arrayBytes(8L * 2048);
        long fixed = new AdaptiveLeaves(frame, PROFILE, initial, maximum).retainedBytes();
        assertEquals(fixed + 1600 * page + AdaptiveLeaves.arrayBytes(8L * 3072),
            AdaptiveLeaves.projectedBytes(frame, initial, maximum, count, 0));
        assertEquals(AdaptiveLeaves.arrayBytes(8L * 1536), AdaptiveLeaves.growthOverlap(frame, initial, maximum, count));
    }

    @Test
    void onlyNonDefaultTerminalRunoffNeedsAnExtraColumnAndRefusalPrecedesAllocation() {
        var frame = new Bounds(0, 0, 4, 1);
        var leaves = new AdaptiveLeaves(frame, PROFILE, 4);
        var sea = new Coverage(0, 1, 0, 0);
        var positive = new Site(0, 0, new Sample(1f, +0.0), Kind.SEA, Terminal.SEA, Long.MAX_VALUE);
        leaves.append(3, new Bounds(0, 0, 1, 1), sea, positive, ignored -> {});
        long initial = leaves.retainedBytes();
        assertEquals(4 * 20L, leaves.payloadBytes());
        long column = AdaptiveLeaves.arrayBytes(4 * Double.BYTES);
        var negative = new Site(1, 0, new Sample(2f, -0.0), Kind.SEA, Terminal.SEA, 0);
        var box = new Bounds(1, 0, 2, 1);
        assertThrows(IllegalStateException.class, () -> leaves.append(3, box, sea, negative, bytes -> {
            assertEquals(column, bytes);
            throw new IllegalStateException("terminal runoff does not fit");
        }));
        assertEquals(1, leaves.size());
        assertEquals(initial, leaves.retainedBytes());
        assertEquals(4 * 20L, leaves.payloadBytes());
        var admissions = new ArrayList<Long>();
        leaves.append(3, box, sea, negative, admissions::add);
        var custom = new Site(2, 0, new Sample(3f, Math.nextUp(1.0)), Kind.SEA, Terminal.SEA, 1L << 56);
        leaves.append(3, new Bounds(2, 0, 3, 1), sea, custom, admissions::add);
        var owned = new Site(3, 0, new Sample(4f, -0.0), Kind.OWNED, Terminal.NONE, Round6Contracts.NO_KEY);
        leaves.append(3, new Bounds(3, 0, 4, 1), new Coverage(1, 0, 0, 0), owned, admissions::add);
        assertEquals(List.of(column), admissions);
        assertEquals(initial + column, leaves.retainedBytes());
        assertEquals(4 * 28L, leaves.payloadBytes());
        var expected = List.of(positive, negative, custom, owned);
        for (int i = 0; i < expected.size(); i++) {
            Site site = expected.get(i);
            assertEquals(site, leaves.get(i).site());
            assertEquals(site.outletId(), leaves.outletId(i));
            assertEquals(Double.doubleToRawLongBits(site.base().runoff()), Double.doubleToRawLongBits(leaves.baseRunoff(i)));
        }
    }

    @Test
    void growingAPartialLeafPageAdmitsTheWholeReplacementBeforeCopyingItsOutlets() {
        int initial = 3, maximum = 7;
        var frame = new Bounds(-3, -1, 4, 0);
        var leaves = new AdaptiveLeaves(frame, PROFILE, initial, maximum);
        var original = new AdaptiveLeaves(frame, PROFILE, initial);
        var reference = new AdaptiveLeaves(frame, PROFILE, maximum);
        long fixed = reference.retainedBytes();
        var admissions = new ArrayList<Long>();
        var oldAdmissions = new ArrayList<Long>();
        for (int i = 0; i < maximum; i++) {
            int x = frame.x0() + i;
            var box = new Bounds(x, -1, x + 1, 0);
            var area = new Coverage(0, 1, 0, 0);
            var site = new Site(x, -1, new Sample(-0.0f, i == 1 ? -0.0 : 0.0), Kind.SEA, Terminal.SEA, Long.MAX_VALUE - i);
            reference.append(3, box, area, site, ignored -> {});
            if (i == initial) {
                assertEquals(oldAdmissions, admissions);
                assertEquals(original.retainedBytes(), leaves.retainedBytes());
                assertEquals(original.retainedBytes(), AdaptiveLeaves.projectedBytes(frame, initial, maximum, initial, 0)
                    + AdaptiveLeaves.arrayBytes(8L * initial));
                assertEquals(0L, AdaptiveLeaves.growthOverlap(frame, initial, maximum, initial));
                assertEquals(original.retainedBytes() - fixed - AdaptiveLeaves.arrayBytes(Long.BYTES),
                    AdaptiveLeaves.growthOverlap(frame, initial, maximum, initial + 1));
                long replacement = reference.retainedBytes() - fixed - AdaptiveLeaves.arrayBytes(Long.BYTES);
                assertThrows(IllegalStateException.class, () -> leaves.append(3, box, area, site, bytes -> {
                    assertEquals(replacement, bytes);
                    throw new IllegalStateException("replacement does not fit alongside the old page");
                }));
                assertEquals(initial, leaves.size());
                assertEquals(original.retainedBytes(), leaves.retainedBytes());
                admissions.clear();
                leaves.append(3, box, area, site, admissions::add);
                assertEquals(List.of(replacement), admissions);
            } else {
                if (i < initial) original.append(3, box, area, site, oldAdmissions::add);
                leaves.append(3, box, area, site, admissions::add);
            }
        }
        assertEquals(reference.retainedBytes(), leaves.retainedBytes());
        assertEquals(reference.payloadBytes(), leaves.payloadBytes());
        assertEquals(28L * maximum, leaves.payloadBytes());
        assertEquals(Long.MIN_VALUE, Double.doubleToRawLongBits(leaves.baseRunoff(1)));
        for (int i = 0; i < maximum; i++) assertEquals(reference.get(i), leaves.get(i));
    }

    @Test
    void preservesClippedAndFullSupportsAndRejectsReusedTerminalClass() {
        var admissions = new ArrayList<long[]>();
        GraphAdmission budget = (total, resident) -> admissions.add(new long[]{total, resident});
        var source = new Exact(false);
        var tree = AdaptiveSurfaceSampling.sample(new Domain(FRAME, PROFILE, source, LIMIT, budget), SolveControl.NONE);
        assertEquals(97, tree.sampledNodes());
        assertEquals(95, tree.leaves().size());

        var mixed = tree.leaves().get(tree.locator().find(MIXED.x0(), MIXED.z0()));
        assertEquals(new Leaf(MIXED, 8, new Coverage(1, 0, 0, 63),
            source.exactSample(MIXED.x1() - 1, MIXED.z0())), mixed);
        var full = tree.leaves().get(tree.locator().find(FIRST + 256, Z));
        assertEquals(new Coverage(0, 0, 65_536, 0), full.coverage());
        assertEquals(256, full.spacing());
        var right = tree.leaves().get(tree.leaves().size() - 1);
        assertEquals(new Bounds(FIRST + 16 * 256, Z, Integer.MAX_VALUE, Z + 256), right.bounds());
        assertEquals(source.exactSample(Integer.MAX_VALUE - 1, Z + 255), right.site());
        assertEquals(Long.MAX_VALUE, right.site().outletId());
        assertEquals(-1, tree.locator().find(Integer.MAX_VALUE, Z));

        assertEquals(AdaptiveDrainage.minimumSamplingBytes(FRAME, PROFILE, LIMIT), admissions.getFirst()[0]);
        assertEquals(0L, admissions.getFirst()[1]);
        assertEquals(tree.leaves().payloadBytes(), admissions.getLast()[1]);
        assertTrue(tree.leaves().payloadBytes() > 0 && admissions.stream().allMatch(a -> a[0] >= a[1]));
        assertEquals(4L * tree.sampledNodes(), tree.locator().payloadBytes());

        var bad = new Domain(FRAME, PROFILE, new Exact(true), LIMIT);
        assertEquals(Reason.UNCERTIFIED_TERMINAL,
            assertThrows(Refusal.class, () -> AdaptiveSurfaceSampling.sample(bad, SolveControl.NONE)).reason());
    }

    @Test
    void parallelRunCountsKeepClippedDepthFirstLeavesAndTerminalRefusals() {
        long[] scalarPeak = {0};
        var scalar = AdaptiveSurfaceSampling.sample(new Domain(FRAME, PROFILE, new Exact(false), LIMIT,
            total -> scalarPeak[0] = Math.max(total, scalarPeak[0])), SolveControl.NONE);
        try (var rows = new RowParallel(3)) {
            var source = new Census(rows, new Exact(false));
            var parallel = AdaptiveSurfaceSampling.sample(new Domain(FRAME, PROFILE, source, LIMIT), SolveControl.NONE);
            assertTrue(source.worker.get());
            assertEquals(1, source.scalarCoverageCalls);
            assertEquals(scalar.sampledNodes(), parallel.sampledNodes());
            assertEquals(scalar.coverage(), parallel.coverage());
            assertEquals(scalar.leaves().size(), parallel.leaves().size());
            for (int i = 0; i < scalar.leaves().size(); i++) {
                Leaf leaf = scalar.leaves().get(i);
                assertEquals(leaf, parallel.leaves().get(i));
                assertEquals(i, parallel.locator().find(leaf.bounds().x0(), leaf.bounds().z0()));
                assertEquals(i, parallel.locator().find(leaf.bounds().x1() - 1, leaf.bounds().z1() - 1));
            }
            var bad = new Census(rows, new Exact(true));
            assertEquals(Reason.UNCERTIFIED_TERMINAL, assertThrows(Refusal.class, () ->
                AdaptiveSurfaceSampling.sample(new Domain(FRAME, PROFILE, bad, LIMIT), SolveControl.NONE)).reason());
            assertEquals(Reason.NODE_LIMIT, assertThrows(Refusal.class, () ->
                AdaptiveSurfaceSampling.sample(new Domain(FRAME, PROFILE, bad, scalar.sampledNodes() - 1), SolveControl.NONE)).reason());
            var limited = new Census(rows, new Exact(false));
            AdaptiveDrainage.AllocationAdmission budget = (total, resident, material, allocation) -> {
                if (total > scalarPeak[0]) {
                    assertEquals(AdaptiveDrainage.Allocation.OPTIONAL, allocation);
                    throw new IllegalStateException("optional root batches exceed the scalar budget");
                }
            };
            var fallback = AdaptiveSurfaceSampling.sample(new Domain(FRAME, PROFILE, limited, LIMIT, budget), SolveControl.NONE);
            assertTrue(limited.scalarCoverageCalls > 1);
            assertEquals(scalar.sampledNodes(), fallback.sampledNodes());
            for (int i = 0; i < scalar.leaves().size(); i++) assertEquals(scalar.leaves().get(i), fallback.leaves().get(i));
        }
    }

    private static final class Census implements Source, AdaptiveSamplingRows {
        final Thread owner = Thread.currentThread();
        final AtomicBoolean worker = new AtomicBoolean();
        final RowParallel rows;
        final Exact scalar;
        int scalarCoverageCalls;
        int initialLimit = Integer.MAX_VALUE;

        Census(RowParallel rows, Exact scalar) { this.rows = rows; this.scalar = scalar; }

        @Override public RowParallel samplingRows() { return rows; }
        @Override public int initialSamplingLimit(int nodeLimit) { return Math.min(initialLimit, nodeLimit); }

        @Override public void samplingRuns(Bounds box, RunVisitor visitor) {
            if (Thread.currentThread() != owner) worker.set(true);
            for (int z = box.z0(); z < box.z1(); z++) {
                for (int first = box.x0(); first < box.x1();) {
                    Kind kind = kind(first, z);
                    int end = first + 1;
                    while (end < box.x1() && kind(end, z) == kind) end++;
                    visitor.accept(z, first, end, kind);
                    first = end;
                }
            }
        }

        private Kind kind(int x, int z) {
            if (!MIXED.contains(x, z)) return Kind.FOREIGN;
            return x == MIXED.x1() - 1 && z == MIXED.z0() ? Kind.OWNED : Kind.GUARD;
        }

        @Override public Coverage coverage(Bounds box) {
            assertEquals(owner, Thread.currentThread());
            scalarCoverageCalls++;
            return scalar.coverage(box);
        }

        @Override public Site exactSample(int x, int z) { return scalar.exactSample(x, z); }
        @Override public Site leafSite(Bounds box, Coverage coverage) {
            assertEquals(owner, Thread.currentThread());
            return scalar.leafSite(box, coverage);
        }
        @Override public Crossing crossing(Leaf from, Leaf to) { return null; }
    }

    /** Seventeen coarse supports. Distinct outlets share their low 32 bits and the last repeats the first. */
    private record Exact(boolean conflictingLast) implements Source {
        @Override public Coverage coverage(Bounds box) {
            int width = Math.max(0, Math.min(box.x1(), MIXED.x1()) - Math.max(box.x0(), MIXED.x0()));
            int depth = Math.max(0, Math.min(box.z1(), MIXED.z1()) - Math.max(box.z0(), MIXED.z0()));
            long patch = (long) width * depth, owned = box.contains(MIXED.x1() - 1, MIXED.z0()) ? 1 : 0;
            return new Coverage(owned, 0, box.area() - patch, patch - owned);
        }

        @Override public Site exactSample(int x, int z) {
            var sample = new Sample(-0.0f, Math.nextUp(1.0));
            if (MIXED.contains(x, z)) {
                Kind kind = x == MIXED.x1() - 1 && z == MIXED.z0() ? Kind.OWNED : Kind.GUARD;
                return new Site(x, z, sample, kind, Terminal.NONE, Round6Contracts.NO_KEY);
            }
            int band = (x - FIRST) / 256;
            boolean alternate = (band & 1) != 0 || (band == 16 && conflictingLast);
            long id = Long.MAX_VALUE - ((long) (band % 16) << 32);
            return new Site(x, z, sample, Kind.FOREIGN, alternate ? Terminal.UNOWNED_FIXED : Terminal.FOREIGN_FIXED, id);
        }

        @Override public Site leafSite(Bounds box, Coverage coverage) {
            return coverage.owned() == 0 ? exactSample(box.x1() - 1, box.z1() - 1) : exactSample(MIXED.x1() - 1, MIXED.z0());
        }

        @Override public Crossing crossing(Leaf from, Leaf to) { return null; }
    }
}
