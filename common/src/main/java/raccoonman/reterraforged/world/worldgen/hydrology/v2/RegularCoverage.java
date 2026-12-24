package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.LongConsumer;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Bounds;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Coverage;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Domain;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Kind;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Reason;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Refusal;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Site;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.Terminal;

import static raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveLeaves.arrayBytes;

/** Encode the final census and adopted anchors in the existing world-aligned coverage format.
 * No drainage graph, routing or cross-epoch geometry is rebuilt here. */
final class RegularCoverage {
    record Product(AdaptiveCoverage coverage, List<FineCorridor.Span> corridors) {}

    private final RegularFlow flow;
    private final Domain domain;
    private final Bounds frame;
    private final SolveControl control;
    private final int[] tiers;
    private final long across;
    private final long[] anchors;
    // Before emission each entry names a regular slot. Once visited it holds a coverage ordinal.
    private final int[] slots;
    private int distinct, cursor, visits, count, expectedLeaves;
    private AdaptiveLeaves leaves;
    private LongConsumer beforeGrowth;

    static Product publish(RegularFlow flow, List<FineCorridor.Span> spans) {
        try {
            int ends = Math.multiplyExact(2, spans.size());
            long directory = 8192L + arrayBytes(8L * ends) + arrayBytes(4L * ends);
            // Both publication sorts run in place in the admitted directory.
            RegularDrainage.reserveCoverage(flow, directory, 0L);
            return new RegularCoverage(flow, ends).build(spans, directory);
        } catch (ArithmeticException overflow) {
            throw new Refusal(Reason.NODE_LIMIT, "regular publication exceeds supported coverage dimensions");
        }
    }

    private RegularCoverage(RegularFlow flow, int ends) {
        this.flow = flow;
        domain = RegularDrainage.coverageDomain(flow);
        control = RegularDrainage.coverageControl(flow);
        control.check();
        frame = domain.bounds();
        var profile = domain.profile();
        if (!frame.equals(flow.bounds()) || !profile.equals(flow.profile())) {
            throw invalid("regular coverage domain changed");
        }
        tiers = new int[] {profile.coarse(), profile.middle(), profile.thalweg(), 1};
        int side = tiers[0];
        across = 1L + Math.floorDiv(frame.x1() - 1, side) - Math.floorDiv(frame.x0(), side);
        long rows = 1L + Math.floorDiv(frame.z1() - 1, side) - Math.floorDiv(frame.z0(), side);
        Math.multiplyExact(Math.multiplyExact(rows, across), (long) side * side);
        anchors = new long[ends];
        slots = new int[ends];
    }

    private Product build(List<FineCorridor.Span> spans, long directory) {
        index(spans);
        var expected = checked(frame);
        if (!expected.equals(flow.coverage())) throw invalid("regular census changed before publication");
        traverse(expected);
        int measured = count, nodes = visits;
        if (measured == 0 || AdaptiveCoverage.encodedBytes(measured) > AdaptiveFacts.aprioriEncodedBytes()) {
            throw new Refusal(Reason.NODE_LIMIT, "regular coverage exceeds the stored frame");
        }

        // The provisional store has an exact tail and may grow an exceptional runoff column
        // on each 2048-entry page. The frozen directory borrows its coordinates and counts.
        long store = AdaptiveLeaves.projectedBytes(frame, measured, measured, measured, Math.ceilDiv(measured, 2048))
            + AdaptiveLeaves.growthOverlap(frame, measured, measured, measured);
        long view = AdaptiveCoverage.aprioriLeafViewBytes(measured, frame, true);
        // Reuse the station arrays. Allow for ordinal copies, lists and the ownership set.
        long result = 512L * spans.size();
        for (var span : spans) result = Math.addExact(result, arrayBytes(8L * (span.size() - 1)));
        RegularDrainage.reserveCoverage(flow, directory + store + view + result, 12L * anchors.length);
        expectedLeaves = measured;
        leaves = new AdaptiveLeaves(frame, domain.profile(), measured);
        beforeGrowth = bytes -> {
            if (leaves.retainedBytes() + bytes > store) {
                throw new Refusal(Reason.INVALID_ACCOUNTING, "regular coverage exceeded its admitted pages");
            }
        };
        traverse(expected);
        if (visits != nodes || count != measured || leaves.size() != measured) {
            throw invalid("regular publication census changed between passes");
        }
        var coverage = new AdaptiveCoverage(frame, domain.profile(), visits, expected, leaves.frozenView());
        leaves = null;
        var mapped = new ArrayList<FineCorridor.Span>(spans.size());
        for (var span : spans) {
            control.check();
            int from = ordinal(span, 0), to = ordinal(span, span.size() - 1);
            if (from == to) throw invalid("coincident coverage anchors for reach " + span.reach());
            var support = coverage.leaf(from);
            var area = project(span, support);
            mapped.add(span.withCoverage(from, to, area));
        }
        // All endpoint lookups are complete. Reuse their slots for stable reach ordering.
        RegularSort.spans(mapped, slots, control);
        return new Product(coverage, List.copyOf(mapped));
    }

    private void index(List<FineCorridor.Span> spans) {
        int end = 0;
        for (var span : spans) {
            if ((end & 1023) == 0) control.check();
            anchors[end++] = address(span, 0);
            anchors[end++] = address(span, span.size() - 1);
        }
        distinct = RegularSort.anchors(anchors, slots, control);
        for (var span : spans) {
            control.check();
            register(span, 0, span.from());
            register(span, span.size() - 1, span.to());
        }
    }

    private void register(FineCorridor.Span span, int i, long key) {
        // C4 publishes network slots. The direct, non-C4 path still carries spatial keys.
        int slot = key >= 0 && key < flow.nodeCount() ? (int) key : -1;
        if (!matches(slot, span, i)) slot = flow.slot(key);
        if (!matches(slot, span, i)) throw invalid("stale coverage endpoint for reach " + span.reach());
        int at = Arrays.binarySearch(anchors, 0, distinct, address(span, i));
        if (at < 0 || slots[at] >= 0 && slots[at] != slot) throw invalid("conflicting regular endpoint");
        slots[at] = slot;
    }

    private boolean matches(int slot, FineCorridor.Span span, int i) {
        return slot >= 0 && slot < flow.nodeCount() && flow.owned(slot)
            && flow.x(slot) == span.x(i) && flow.z(slot) == span.z(i)
            && (i != 0 || flow.nodeKey(slot) == span.reach());
    }

    private int ordinal(FineCorridor.Span span, int i) {
        int at = Arrays.binarySearch(anchors, 0, distinct, address(span, i));
        if (at < 0) throw invalid("missing published endpoint for reach " + span.reach());
        return slots[at];
    }

    // Rank in the complete four-tier traversal. Padding outside a clipped root contributes
    // gaps only, so the same key order holds for negative origins and clipped edge cells.
    private long address(FineCorridor.Span span, int i) {
        int x = (int) span.x(i), z = (int) span.z(i);
        if (x != span.x(i) || z != span.z(i) || !frame.contains(x, z)) {
            throw invalid("off-grid corridor endpoint for reach " + span.reach());
        }
        int side = tiers[0];
        long row = Math.floorDiv(z, side) - Math.floorDiv(frame.z0(), side);
        long col = Math.floorDiv(x, side) - Math.floorDiv(frame.x0(), side);
        long key = row * across + col;
        for (int level = 1; level < tiers.length; level++) {
            int step = tiers[level], width = side / step;
            key = (key * width + Math.floorMod(z, side) / step) * width + Math.floorMod(x, side) / step;
            side = step;
        }
        return key;
    }

    private void traverse(Coverage expected) {
        cursor = visits = count = 0;
        if (!children(frame, 0).equals(expected) || cursor != distinct) {
            throw invalid("regular coverage did not exhaust its census and anchors");
        }
    }

    private Coverage children(Bounds parent, int level) {
        int step = tiers[level];
        long left = (long) Math.floorDiv(parent.x0(), step) * step;
        long top = (long) Math.floorDiv(parent.z0(), step) * step;
        var sum = new Coverage(0, 0, 0, 0);
        for (long z = top; z < parent.z1(); z += step) {
            for (long x = left; x < parent.x1(); x += step) {
                if ((visits & 1023) == 0) control.check();
                if (visits == domain.nodeLimit()) {
                    throw new Refusal(Reason.NODE_LIMIT, "regular coverage reached " + visits + " supports");
                }
                visits++;
                var box = new Bounds((int) Math.max(x, parent.x0()), (int) Math.max(z, parent.z0()),
                    (int) Math.min(x + step, parent.x1()), (int) Math.min(z + step, parent.z1()));
                var area = checked(box);
                long size = box.area();
                boolean mixed = area.owned() != size && area.sea() != size && area.foreign() != size && area.guard() != size;
                boolean pinned = contains(box, cursor);
                // Mixed counts fit the existing six-bit fields only at thalweg resolution.
                // A pinned leaf must start at its own anchor and stay in its original support.
                boolean split = level < 2 && mixed || pinned && !fits(box);
                if (split) {
                    if (level + 1 == tiers.length || !children(box, level + 1).equals(area)) {
                        throw invalid("inconsistent regular subcoverage at " + box);
                    }
                } else {
                    if (leaves != null) {
                        if (count >= expectedLeaves) throw invalid("regular coverage grew during emission");
                        leaves.append(level, box, area, representative(box, area, pinned), beforeGrowth);
                        if (pinned) slots[cursor] = count;
                    }
                    if (pinned) cursor++;
                    count++;
                }
                sum = sum.plus(area);
            }
        }
        return sum;
    }

    private boolean contains(Bounds box, int at) {
        if (at >= distinct) return false;
        var site = flow.leaf(slots[at]).site();
        return box.contains(site.x(), site.z());
    }

    private boolean fits(Bounds box) {
        var original = flow.leaf(slots[cursor]);
        var support = original.bounds();
        return !contains(box, cursor + 1) && box.x0() == original.site().x() && box.z0() == original.site().z()
            && support.contains(box.x0(), box.z0()) && support.contains(box.x1() - 1, box.z1() - 1);
    }

    private Coverage checked(Bounds box) {
        var area = domain.source().coverage(box);
        if (area == null || area.area() != box.area()) throw invalid("invalid native counts at " + box);
        return area;
    }

    private boolean owned(int x, int z) {
        return checked(new Bounds(x, z, x + 1, z + 1)).owned() == 1;
    }

    private Site representative(Bounds box, Coverage area, boolean pinned) {
        int x = box.x0(), z = box.z0();
        if (!pinned && area.owned() > 0 && area.owned() < box.area()) {
            // This is a mixed thalweg, at most 8 by 8 native columns.
            search: for (; z < box.z1(); z++) {
                for (x = box.x0(); x < box.x1(); x++) if (owned(x, z)) break search;
            }
            if (z == box.z1()) throw invalid("missing owned column at " + box);
        }
        var site = domain.source().exactSample(x, z);
        if (site == null || site.x() != x || site.z() != z || area.area(site.kind()) == 0
                || (pinned || area.owned() > 0) && site.kind() != Kind.OWNED
                || (site.kind() == Kind.OWNED || site.terminal() != Terminal.NONE) && !Float.isFinite(site.base().elevation())) {
            throw invalid("uncertified regular representative at " + x + ", " + z);
        }
        return site;
    }

    private double[] project(FineCorridor.Span span, AdaptiveCoverage.Leaf support) {
        int last = span.size() - 1;
        double ax = span.x(0), az = span.z(0), dx = span.x(last) - ax, dz = span.z(last) - az;
        double length2 = dx * dx + dz * dz;
        if (!(length2 > 0) || !Double.isFinite(length2)) throw invalid("invalid regular anchor distance");
        var area = new double[last];
        var box = support.bounds();
        long expected = support.coverage().owned(), total = 0;
        boolean full = expected == box.area();
        for (int z = box.z0(); z < box.z1(); z++) {
            control.check();
            for (int x = box.x0(); x < box.x1(); x++) {
                if (!full && !owned(x, z)) continue;
                double at = Math.clamp(((x - ax) * dx + (z - az) * dz) / length2, 0.0, 1.0);
                // The downstream interval owns an exact cut. The last interval includes one.
                int lo = 0, hi = last;
                while (hi - lo > 1) {
                    int mid = (lo + hi) >>> 1;
                    if (at < span.along(mid)) hi = mid;
                    else lo = mid;
                }
                area[lo]++;
                total++;
            }
        }
        if (total <= 0 || total != expected) throw invalid("regular span lost native area for reach " + span.reach());
        return area;
    }

    private static Refusal invalid(String message) {
        return new Refusal(Reason.UNCERTIFIED_COVERAGE, message);
    }
}
