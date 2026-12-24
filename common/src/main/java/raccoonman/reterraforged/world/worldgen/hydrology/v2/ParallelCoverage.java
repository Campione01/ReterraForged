package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import static raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveLeaves.arrayBytes;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentLinkedQueue;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Bounds;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Coverage;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Domain;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Kind;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.Terminal;

/**
 * The product of {@link RegularCoverage} with the coarse cells evaluated by the source's workers. The first pass counts the
 * leaves of every coarse cell, so the second one writes each leaf at its final ordinal. This class never words a refusal of
 * its own: a column its worker cannot certify goes back to the solving thread, and a census that does not fit the anchors
 * goes back to the scalar publication, which meets the first failure in canonical order.
 */
final class ParallelCoverage {
    // Counters and the clipped box in flight of one lane, and the shared queues and headers.
    private static final long LANE_BYTES = 1024, SHARED_BYTES = 12288;
    // The admitted store counts a height and a runoff word per leaf, which the frozen columns do not have.
    private static final long SPARE_LEAF_BYTES = Float.BYTES + Long.BYTES;

    private final RegularFlow flow;
    private final Domain domain;
    private final Bounds frame;
    private final SolveControl control;
    private final AdaptiveSamplingRows census;
    private final CoverageProbes probes;
    private final int[] tiers;
    private final int across, roots;
    private final long rootColumns;
    private final long[] anchors;
    // Before emission each entry names a regular slot. Once visited it holds a coverage ordinal.
    private final int[] slots;
    // First leaf ordinal of every coarse cell in row-major order. The last entry is the leaf count.
    private final int[] starts;
    private final ConcurrentLinkedQueue<Lane> idle = new ConcurrentLinkedQueue<>();
    private int distinct;
    private AdaptiveLeaves.Columns leaves;

    /** Solving thread only. Null probes keep the scalar path. Path and worker count never show in the result. */
    static RegularCoverage.Product publish(RegularFlow flow, List<FineCorridor.Span> spans, CoverageProbes probes) {
        var product = probes == null ? null : attempt(flow, spans, probes);
        return product != null ? product : RegularCoverage.publish(flow, spans);
    }

    private static RegularCoverage.Product attempt(RegularFlow flow, List<FineCorridor.Span> spans, CoverageProbes probes) {
        var domain = RegularDrainage.coverageDomain(flow);
        if (!(domain.source() instanceof AdaptiveSamplingRows census) || census.samplingRows().threads() <= 1
                || !domain.bounds().equals(flow.bounds()) || !domain.profile().equals(flow.profile())) return null;
        var frame = domain.bounds();
        int side = domain.profile().coarse();
        long across = 1L + Math.floorDiv(frame.x1() - 1, side) - Math.floorDiv(frame.x0(), side);
        long roots = across * (1L + Math.floorDiv(frame.z1() - 1, side) - Math.floorDiv(frame.z0(), side));
        long ends = 2L * spans.size();
        if (roots >= Integer.MAX_VALUE || ends > Integer.MAX_VALUE) return null;

        long directory = 8192L + arrayBytes(8L * ends) + arrayBytes(4L * ends);
        long scratch = SHARED_BYTES + arrayBytes(4L * (roots + 1))
            + probes.workers() * (LANE_BYTES + probes.probeBytes());
        // The lease still holds the masks of the last route. Lanes that fit there cannot make this request grow, so it
        // cannot refuse. The second share of the scratch stands for the object allowances of both requests.
        if (directory + 2 * scratch > flow.publication.total() - flow.publication.payload()) return null;
        RegularDrainage.reserveCoverage(flow, directory + scratch, 0L);
        return new ParallelCoverage(flow, domain, census, probes, (int) across, (int) roots, (int) ends)
            .build(spans, directory, scratch);
    }

    private ParallelCoverage(RegularFlow flow, Domain domain, AdaptiveSamplingRows census, CoverageProbes probes,
                             int across, int roots, int ends) {
        this.flow = flow;
        this.domain = domain;
        this.census = census;
        this.probes = probes;
        this.across = across;
        this.roots = roots;
        frame = domain.bounds();
        control = RegularDrainage.coverageControl(flow);
        var profile = domain.profile();
        tiers = new int[] {profile.coarse(), profile.middle(), profile.thalweg(), 1};
        rootColumns = (long) tiers[0] * tiers[0];
        anchors = new long[ends];
        slots = new int[ends];
        starts = new int[roots + 1];
    }

    /** Null when the scalar publication has to decide. */
    private RegularCoverage.Product build(List<FineCorridor.Span> spans, long directory, long scratch) {
        control.check();
        if (!index(spans)) return null;
        var expected = domain.source().coverage(frame);
        if (!flow.coverage().equals(expected)) return null;
        long visits = traverse(expected);
        if (visits < 0) return null;
        for (int root = 0; root < roots; root++) starts[root + 1] += starts[root];
        int measured = starts[roots];
        if (measured == 0 || AdaptiveCoverage.encodedBytes(measured) > AdaptiveFacts.aprioriEncodedBytes()
                || scratch > SPARE_LEAF_BYTES * measured) return null;

        // The same grant as the scalar publication, whose provisional columns pay for the lanes here.
        long store = AdaptiveLeaves.projectedBytes(frame, measured, measured, measured, Math.ceilDiv(measured, 2048))
            + AdaptiveLeaves.growthOverlap(frame, measured, measured, measured);
        long view = AdaptiveCoverage.aprioriLeafViewBytes(measured, frame, true);
        long result = 512L * spans.size();
        for (var span : spans) result = Math.addExact(result, arrayBytes(8L * (span.size() - 1)));
        RegularDrainage.reserveCoverage(flow, directory + store + view + result, 12L * anchors.length);
        leaves = new AdaptiveLeaves.Columns(frame, domain.profile(), measured);
        if (traverse(expected) != visits || !leaves.settle(control, this::terminal)) return null;

        var coverage = new AdaptiveCoverage(frame, domain.profile(), (int) visits, expected, leaves.seal());
        leaves = null;
        idle.clear();
        var mapped = new ArrayList<FineCorridor.Span>(spans.size());
        for (var span : spans) {
            control.check();
            int from = ordinal(span, 0), to = ordinal(span, span.size() - 1);
            if (from == to) return null;
            var area = project(span, coverage.leaf(from));
            if (area == null) return null;
            mapped.add(span.withCoverage(from, to, area));
        }
        // All endpoint lookups are complete. Reuse their slots for stable reach ordering.
        RegularSort.spans(mapped, slots, control);
        probes.published(coverage.size());
        return new RegularCoverage.Product(coverage, List.copyOf(mapped));
    }

    private boolean index(List<FineCorridor.Span> spans) {
        int end = 0;
        for (var span : spans) {
            if ((end & 1023) == 0) control.check();
            anchors[end++] = address(span, 0);
            anchors[end++] = address(span, span.size() - 1);
            if (anchors[end - 2] < 0 || anchors[end - 1] < 0) return false;
        }
        distinct = RegularSort.anchors(anchors, slots, control);
        for (var span : spans) {
            control.check();
            if (!register(span, 0, span.from()) || !register(span, span.size() - 1, span.to())) return false;
        }
        return true;
    }

    private boolean register(FineCorridor.Span span, int i, long key) {
        // C4 publishes network slots. The direct, non-C4 path still carries spatial keys.
        int slot = key >= 0 && key < flow.nodeCount() ? (int) key : -1;
        if (!matches(slot, span, i)) slot = flow.slot(key);
        if (!matches(slot, span, i)) return false;
        int at = Arrays.binarySearch(anchors, 0, distinct, address(span, i));
        if (at < 0 || slots[at] >= 0 && slots[at] != slot) return false;
        slots[at] = slot;
        return true;
    }

    private boolean matches(int slot, FineCorridor.Span span, int i) {
        return slot >= 0 && slot < flow.nodeCount() && flow.owned(slot)
            && flow.x(slot) == span.x(i) && flow.z(slot) == span.z(i)
            && (i != 0 || flow.nodeKey(slot) == span.reach());
    }

    private int ordinal(FineCorridor.Span span, int i) {
        return slots[Arrays.binarySearch(anchors, 0, distinct, address(span, i))];
    }

    /** Rank of an endpoint in the complete four-tier traversal, or -1 off the grid. A coarse cell owns rootColumns ranks. */
    private long address(FineCorridor.Span span, int i) {
        int x = (int) span.x(i), z = (int) span.z(i);
        if (x != span.x(i) || z != span.z(i) || !frame.contains(x, z)) return -1;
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

    private int firstAnchor(int root) {
        int at = Arrays.binarySearch(anchors, 0, distinct, root * rootColumns);
        return at < 0 ? -1 - at : at;
    }

    /** Counts into {@link #starts} without leaves, writes them otherwise. Returns the supports visited, or -1. */
    private long traverse(Coverage expected) {
        idle.forEach(Lane::reset);
        census.samplingRows().forTasks(roots, root -> {
            var lane = idle.poll();
            if (lane == null) lane = new Lane();
            lane.visitRoot(root);
            idle.add(lane);
        });
        control.check();
        long visits = 0;
        long[] area = new long[Kind.values().length];
        for (var lane : idle) {
            if (lane.irregular) return -1;
            visits += lane.visits;
            for (int i = 0; i < area.length; i++) area[i] += lane.total[i];
        }
        boolean complete = new Coverage(area[0], area[1], area[2], area[3]).equals(expected);
        return complete && visits <= domain.nodeLimit() ? visits : -1;
    }

    /** Null when the source disagrees with its own census. */
    private Terminal terminal(AdaptiveCoverage.Leaf leaf, Kind kind) {
        var site = domain.source().exactSample(leaf.x(), leaf.z());
        if (site == null || site.x() != leaf.x() || site.z() != leaf.z() || site.kind() != kind
                || (kind == Kind.OWNED || site.terminal() != Terminal.NONE) && !Float.isFinite(site.base().elevation())) return null;
        return site.terminal();
    }

    private double[] project(FineCorridor.Span span, AdaptiveCoverage.Leaf support) {
        int last = span.size() - 1;
        double ax = span.x(0), az = span.z(0), dx = span.x(last) - ax, dz = span.z(last) - az;
        double length2 = dx * dx + dz * dz;
        if (!(length2 > 0) || !Double.isFinite(length2)) return null;
        var area = new double[last];
        var box = support.bounds();
        long expected = support.coverage().owned(), total = 0;
        boolean full = expected == box.area();
        for (int z = box.z0(); z < box.z1(); z++) {
            control.check();
            for (int x = box.x0(); x < box.x1(); x++) {
                if (!full && domain.source().coverage(new Bounds(x, z, x + 1, z + 1)).owned() != 1) continue;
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
        return total <= 0 || total != expected ? null : area;
    }

    /** One worker at a time. The anchors of a coarse cell are the consecutive ones that share its address prefix. */
    private final class Lane implements AdaptiveSamplingRows.RunVisitor {
        private final CoverageProbes.Probe probe = probes.open();
        private final long[] total = new long[Kind.values().length];
        private long visits;
        private boolean irregular;
        private int cursor, end, count;
        // The support read last: columns by kind, the kind of its first column and its first owned column.
        private int owned, sea, foreign, guard, ownedX, ownedZ;
        private Kind first;

        void reset() {
            Arrays.fill(total, 0);
            visits = 0;
        }

        void visitRoot(int root) {
            int side = tiers[0];
            long x = ((long) Math.floorDiv(frame.x0(), side) + root % across) * side;
            long z = ((long) Math.floorDiv(frame.z0(), side) + root / across) * side;
            cursor = firstAnchor(root);
            end = firstAnchor(root + 1);
            count = leaves == null ? 0 : starts[root];
            visit((int) Math.max(x, frame.x0()), (int) Math.max(z, frame.z0()),
                (int) Math.min(x + side, frame.x1()), (int) Math.min(z + side, frame.z1()), 0);
            if (cursor != end) irregular = true;
            if (leaves == null) starts[root + 1] = count;
            else if (count != starts[root + 1]) irregular = true;
        }

        @Override public void accept(int z, int x0, int x1, Kind kind) {
            if (first == null) first = kind;
            int columns = x1 - x0;
            switch (kind) {
                case OWNED -> {
                    if (owned == 0) {
                        ownedX = x0;
                        ownedZ = z;
                    }
                    owned += columns;
                }
                case SEA -> sea += columns;
                case FOREIGN -> foreign += columns;
                case GUARD -> guard += columns;
            }
        }

        private void visit(int x0, int z0, int x1, int z1, int level) {
            if (irregular) return;
            visits++;
            owned = sea = foreign = guard = 0;
            first = null;
            census.samplingRuns(new Bounds(x0, z0, x1, z1), this);
            int size = (x1 - x0) * (z1 - z0);
            if (owned + sea + foreign + guard != size) {
                irregular = true;
                return;
            }
            boolean mixed = owned != size && sea != size && foreign != size && guard != size;
            boolean pinned = contains(x0, z0, x1, z1, cursor);
            // The rule of RegularCoverage: mixed counts fit a leaf only at thalweg resolution, and a pinned leaf starts at
            // its own anchor inside its original support.
            if (level < 2 && mixed || pinned && !fits(x0, z0, x1, z1)) split(x0, z0, x1, z1, level + 1);
            else leaf(x0, z0, size, level, pinned);
        }

        private void split(int x0, int z0, int x1, int z1, int level) {
            if (level == tiers.length) {
                irregular = true;
                return;
            }
            int step = tiers[level];
            for (long z = (long) Math.floorDiv(z0, step) * step; z < z1; z += step) {
                for (long x = (long) Math.floorDiv(x0, step) * step; x < x1; x += step) {
                    visit((int) Math.max(x, x0), (int) Math.max(z, z0), (int) Math.min(x + step, x1), (int) Math.min(z + step, z1), level);
                }
            }
        }

        private void leaf(int x0, int z0, int size, int level, boolean pinned) {
            if (pinned && first != Kind.OWNED) {
                irregular = true;
                return;
            }
            total[Kind.OWNED.ordinal()] += owned;
            total[Kind.SEA.ordinal()] += sea;
            total[Kind.FOREIGN.ordinal()] += foreign;
            total[Kind.GUARD.ordinal()] += guard;
            if (leaves != null) {
                boolean inner = !pinned && owned > 0;
                int x = inner ? ownedX : x0, z = inner ? ownedZ : z0;
                var kind = inner ? Kind.OWNED : first;
                leaves.put(count, level, size, new Coverage(owned, sea, foreign, guard), x, z, kind, plain(x, z, kind));
                if (pinned) slots[cursor] = count;
            }
            if (pinned) cursor++;
            count++;
        }

        private boolean plain(int x, int z, Kind kind) {
            try {
                return probe.plain(x, z, kind);
            } catch (CancellationException stopped) {
                throw stopped;
            } catch (RuntimeException failed) {
                // The solving thread samples this column again in its canonical place and meets the same failure there.
                return false;
            }
        }

        private boolean contains(int x0, int z0, int x1, int z1, int at) {
            if (at >= end) return false;
            double x = flow.x(slots[at]), z = flow.z(slots[at]);
            return x >= x0 && x < x1 && z >= z0 && z < z1;
        }

        private boolean fits(int x0, int z0, int x1, int z1) {
            int slot = slots[cursor];
            var support = flow.leaf(slot).bounds();
            return !contains(x0, z0, x1, z1, cursor + 1) && x0 == flow.x(slot) && z0 == flow.z(slot)
                && support.contains(x0, z0) && support.contains(x1 - 1, z1 - 1);
        }
    }
}
