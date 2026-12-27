package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import java.util.Comparator;
import java.util.List;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockCompositionAssembly.Lease;

import static raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.Membership;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.PointFacts;

/** Immutable sparse memberships. Scalar placement does not consult this detail index. */
final class PointMembershipIndex {
    private static final int EDGE = ChannelVectors.INDEX_CELL;
    private static final int LIMIT = 1 << 24;
    private static final String VALLEY = "profile-valley";

    sealed interface Coverage permits Rectangle, Band {
        int minX();
        int minZ();
        int maxX();
        int maxZ();
        Rectangle bounds();
        double station(int x, int z);
        double signedEdge(int x, int z, double station);
    }

    record Rectangle(int minX, int minZ, int maxX, int maxZ) implements Coverage {
        Rectangle {
            if (minX > maxX || minZ > maxZ) throw new IllegalArgumentException("Empty fact bounds");
        }

        @Override public Rectangle bounds() { return this; }

        @Override
        public double station(int x, int z) {
            return x >= minX && x <= maxX && z >= minZ && z <= maxZ ? 0 : Double.NaN;
        }

        @Override
        public double signedEdge(int x, int z, double station) {
            return -Math.min(Math.min((double) x - minX, (double) maxX - x), Math.min((double) z - minZ, (double) maxZ - z));
        }
    }

    /** Width and position follow the same projected segment parameter, including the endpoint caps. */
    record Band(double x0, double z0, double x1, double z1, double r0, double r1) implements Coverage {
        Band {
            double length = Math.hypot(x1 - x0, z1 - z0);
            if (!Double.isFinite(length) || length <= 0 || !Double.isFinite(r0) || !Double.isFinite(r1)
                    || r0 < 0 || r1 < 0) {
                throw new IllegalArgumentException("Invalid fact band");
            }
        }

        @Override public int minX() { return (int) Math.floor(Math.min(x0, x1) - Math.max(r0, r1)); }
        @Override public int minZ() { return (int) Math.floor(Math.min(z0, z1) - Math.max(r0, r1)); }
        @Override public int maxX() { return (int) Math.ceil(Math.max(x0, x1) + Math.max(r0, r1)); }
        @Override public int maxZ() { return (int) Math.ceil(Math.max(z0, z1) + Math.max(r0, r1)); }
        @Override public Rectangle bounds() { return new Rectangle(minX(), minZ(), maxX(), maxZ()); }

        @Override
        public double station(int x, int z) {
            double t = projection(x, z);
            return signedEdge(x, z, t) <= 0 ? t : Double.NaN;
        }

        private double projection(int x, int z) {
            double dx = x1 - x0, dz = z1 - z0;
            double t = ((x - x0) * dx + (z - z0) * dz) / (dx * dx + dz * dz);
            return Math.max(0, Math.min(1, t));
        }

        // Only nonpositive margins can enter a membership. Allow the last ulp of hypot at the edge.
        private double insideEdge(int x, int z, double t, double radius) {
            double dx = x - (x0 + (x1 - x0) * t), dz = z - (z0 + (z1 - z0) * t);
            double limit = Math.nextUp(radius);
            if (Math.abs(dx) > limit || Math.abs(dz) > limit) return Double.POSITIVE_INFINITY;
            return Math.hypot(dx, dz) - radius;
        }

        @Override
        public double signedEdge(int x, int z, double t) {
            return Math.hypot(x - (x0 + (x1 - x0) * t), z - (z0 + (z1 - z0) * t)) - (r0 + (r1 - r0) * t);
        }
    }

    record Entry(Membership kind, long id, int piece, Coverage coverage) {
        Entry {
            if (kind == null || id < 0 || piece < 0 || coverage == null) throw new IllegalArgumentException("Fact reference");
        }
    }

    /** Optional along and signed edge facts in the same order as the caller's membership pairs. */
    static final class Detail {
        private Lease owner;
        private final String part;
        private Membership[] kinds = new Membership[8];
        private long[] ids = new long[8];
        private double[] fractions = new double[8], edges = new double[8], radii = new double[8];
        private int count;

        Detail() { this(null, null); }

        Detail(Lease owner, String part) {
            this.owner = owner;
            this.part = part;
        }

        private static long columns(int capacity) { return 5 * AdaptiveLeaves.arrayBytes(8L * capacity); }
        static long initialBytes() { return 80 + columns(8); }
        long bytes() { return 80 + columns(ids.length); }

        static long peak(int memberships) {
            int capacity = 8;
            while (capacity < memberships) capacity = Math.multiplyExact(capacity, 2);
            return 80 + columns(capacity) + (capacity == 8 ? 0 : columns(capacity / 2));
        }

        void retire(long fixed) {
            if (owner == null) return;
            owner.retire(part, fixed + bytes());
            owner = null;
        }

        int count() { return count; }
        void reset() { count = 0; }
        Membership kind(int i) { return kinds[java.util.Objects.checkIndex(i, count)]; }
        long id(int i) { return ids[java.util.Objects.checkIndex(i, count)]; }
        double fraction(int i) { return fractions[java.util.Objects.checkIndex(i, count)]; }
        double edge(int i) { return edges[java.util.Objects.checkIndex(i, count)]; }
        double radius(int i) { return radii[java.util.Objects.checkIndex(i, count)]; }

        private void ensureCapacity() {
            if (count < ids.length) return;
            int capacity = Math.multiplyExact(count, 2);
            long added = columns(capacity);
            if (owner != null) owner.reserveRequired(part, added);
            try {
                var nextKinds = Arrays.copyOf(kinds, capacity);
                var nextIds = Arrays.copyOf(ids, capacity);
                var nextFractions = Arrays.copyOf(fractions, capacity);
                var nextEdges = Arrays.copyOf(edges, capacity);
                var nextRadii = Arrays.copyOf(radii, capacity);
                kinds = nextKinds;
                ids = nextIds;
                fractions = nextFractions;
                edges = nextEdges;
                radii = nextRadii;
            } catch (RuntimeException | Error failure) {
                if (owner != null) FluvialReader.settle(owner, part, added, 0);
                throw failure;
            }
            if (owner != null) {
                owner.allocated(part, added);
                owner.retire(part, columns(count));
            }
        }

        private void set(int at, Membership kind, long id, double fraction, double edge, double radius) {
            kinds[at] = kind;
            ids[at] = id;
            fractions[at] = fraction;
            edges[at] = edge;
            radii[at] = radius;
        }

        private void append(Membership kind, long id, double fraction, double edge, double radius) {
            ensureCapacity();
            set(count++, kind, id, fraction, edge, radius);
        }

        /** Merge a certified raster membership into the same canonical order as indexed pieces. */
        void insert(Membership kind, long id) {
            int at = 0;
            while (at < count && (kinds[at].code < kind.code || kinds[at] == kind && ids[at] < id)) at++;
            if (at < count && kinds[at] == kind && ids[at] == id) return;
            ensureCapacity();
            int tail = count - at;
            System.arraycopy(kinds, at, kinds, at + 1, tail);
            System.arraycopy(ids, at, ids, at + 1, tail);
            System.arraycopy(fractions, at, fractions, at + 1, tail);
            System.arraycopy(edges, at, edges, at + 1, tail);
            System.arraycopy(radii, at, radii, at + 1, tail);
            set(at, kind, id, Double.NaN, Double.NaN, Double.NaN);
            count++;
        }

        void writeTo(PointFacts point) { writeTo(point, 0, count); }

        void writeTo(PointFacts point, int from, int to) {
            for (int i = from; i < to; i++) point.add(kinds[i], ids[i]);
        }

        // PointFacts grows both of its private columns on the first add past capacity.
        // Only the paired output created by PointDetail.open follows this path.
        static long factArrays(int capacity) { return 2 * AdaptiveLeaves.arrayBytes(8L * capacity); }
        static long factBytes(int capacity) { return 128 + factArrays(capacity); }

        int growOutput(PointFacts point, int at) {
            int capacity = Math.multiplyExact(at, 2);
            long added = factArrays(capacity);
            owner.reserveRequired(part, added);
            try {
                point.add(kinds[at], ids[at]);
            } catch (RuntimeException | Error failure) {
                FluvialReader.settle(owner, part, added, 0);
                throw failure;
            }
            owner.allocated(part, added);
            owner.retire(part, factArrays(at));
            return capacity;
        }
    }

    private static final Comparator<Entry> ORDER = Comparator.comparingInt((Entry e) -> e.kind.code)
        .thenComparingLong(Entry::id).thenComparingInt(Entry::piece);

    private final Entry[] geometry;
    private final long[] cells;
    private final int[] starts, indices;

    PointMembershipIndex(List<Entry> entries, int maxReferences) {
        this(entries, maxReferences, -1);
    }

    private PointMembershipIndex(List<Entry> entries, int maxReferences, int valleys) {
        if (maxReferences < 0) throw new IllegalArgumentException("Negative membership admission");
        if (valleys < 0) {
            geometry = entries.toArray(Entry[]::new);
        } else {
            // Filter directly into the final array. No stream buffer or filtered list coexists with the sort.
            geometry = new Entry[valleys];
            for (int i = 0, j = 0; i < entries.size(); i++) {
                var entry = entries.get(i);
                if (entry.kind == Membership.VALLEY) geometry[j++] = entry;
            }
        }
        Arrays.sort(geometry, ORDER);

        int n = 0;
        for (int i = 0; i < geometry.length; i++) {
            Entry e = geometry[i];
            if (i > 0 && ORDER.compare(geometry[i - 1], e) == 0) throw new IllegalArgumentException("Duplicate fact piece");
            long refs = references(e);
            if (refs > maxReferences - n) throw new IllegalArgumentException("Membership index exceeds admission");
            n += (int) refs;
        }

        long[] keys = new long[n];
        int at = 0;
        for (Entry entry : geometry) {
            Rectangle b = entry.coverage.bounds();
            int maxX = Math.floorDiv(b.maxX, EDGE), maxZ = Math.floorDiv(b.maxZ, EDGE);
            for (int z = Math.floorDiv(b.minZ, EDGE); z <= maxZ; z++) {
                for (int x = Math.floorDiv(b.minX, EDGE); x <= maxX; x++) keys[at++] = BlockWindow.key(x, z);
            }
        }
        Arrays.sort(keys);
        int distinct = 0;
        for (int i = 0; i < n; i++) if (i == 0 || keys[i] != keys[i - 1]) distinct++;
        cells = new long[distinct];
        starts = new int[Math.addExact(distinct, 1)];
        indices = new int[n];
        int cell = 0;
        for (int i = 0; i < n; i++) {
            if (i == 0 || keys[i] != keys[i - 1]) cells[cell++] = keys[i];
            starts[cell]++;
        }
        for (int i = 1; i <= distinct; i++) starts[i] += starts[i - 1];
        // Walk pieces backwards so equal-margin ties still select the first sorted piece.
        for (int i = geometry.length - 1; i >= 0; i--) {
            Rectangle b = geometry[i].coverage.bounds();
            int maxX = Math.floorDiv(b.maxX, EDGE), maxZ = Math.floorDiv(b.maxZ, EDGE);
            for (int z = Math.floorDiv(b.minZ, EDGE); z <= maxZ; z++) {
                for (int x = Math.floorDiv(b.minX, EDGE); x <= maxX; x++) {
                    int c = Arrays.binarySearch(cells, BlockWindow.key(x, z));
                    indices[--starts[c + 1]] = i;
                }
            }
        }
        System.arraycopy(starts, 1, starts, 0, distinct);
        starts[distinct] = n;
    }

    /** Profile measurements finish before the general detailed point queries begin. */
    static final class Valleys implements AutoCloseable {
        private static final long FIXED = 32;
        final PointMembershipIndex index;
        final Detail detail;

        Valleys(List<Entry> entries, int count, Lease lease) {
            detail = new Detail(lease, VALLEY);
            index = new PointMembershipIndex(entries, LIMIT, count);
        }

        long bytes() { return FIXED + index.bytes() + detail.bytes(); }
        Detail collect(int x, int z) {
            index.collect(x, z, detail);
            return detail;
        }

        // A ray knows the valley it left. One covering piece is enough, usually the one at the last step.
        int covering(int cell, long id, int x, int z, int previous) {
            int start = index.starts[cell], end = index.starts[cell + 1];
            if (previous >= start && previous < end
                    && !Double.isNaN(index.geometry[index.indices[previous]].coverage.station(x, z))) return previous;
            for (int i = start; i < end; i++) {
                Entry e = index.geometry[index.indices[i]];
                if (e.id > id) break;
                if (e.id == id && i != previous && !Double.isNaN(e.coverage.station(x, z))) return i;
            }
            return -1;
        }

        int cell(int x, int z, int previous) {
            long key = BlockWindow.key(Math.floorDiv(x, EDGE), Math.floorDiv(z, EDGE));
            return previous >= 0 && index.cells[previous] == key ? previous : Arrays.binarySearch(index.cells, key);
        }

        @Override public void close() { detail.retire(FIXED + index.bytes()); }
    }

    static Valleys valleys(StoredForm form, Lease lease) {
        var entries = form.landformFacts().entries();
        int count = valleyCount(form);
        if (count == 0) return null;
        int refs = referenceCount(entries, true);
        long reserved = Valleys.FIXED + Detail.initialBytes() + buildBytes(count, refs);
        lease.reserveRequired(VALLEY, reserved);
        Valleys result = null;
        try {
            result = new Valleys(entries, count, lease);
            return result;
        } finally {
            FluvialReader.settle(lease, VALLEY, reserved, result == null ? 0 : result.bytes());
        }
    }

    private static int valleyCount(StoredForm form) {
        if (!form.header.read.c4Hydraulics || form.landformFacts().valleys().isEmpty()) return 0;
        var entries = form.landformFacts().entries();
        int count = 0;
        for (int i = 0; i < entries.size(); i++) if (entries.get(i).kind == Membership.VALLEY) count++;
        return count;
    }

    static long valleyPeak(StoredForm form) {
        int count = valleyCount(form);
        return count == 0 ? 0 : Valleys.FIXED + peak(count, referenceCount(form.landformFacts().entries(), true), 0);
    }

    static long pointPeak(List<Entry> entries) {
        // In addition to indexed memberships, a lake and a retained deposit may be inserted.
        return peak(entries.size(), referenceCount(entries, false), 2);
    }

    private static long peak(int count, int refs, int extra) {
        // The valley-only pass returns Detail directly. Material also owns a
        // PointFacts output, with up to two additional raster memberships.
        long build = Detail.initialBytes() + buildBytes(count, refs);
        if (extra != 0) build += Detail.factBytes(8);
        if (refs < 0) return build;
        int total = count + extra;
        long grow = capacity(count, refs, refs, false) + Detail.peak(total);
        if (extra != 0) {
            int slots = 8;
            while (slots < total) slots = Math.multiplyExact(2, slots);
            // The two sets of columns grow separately. The old five Detail
            // columns outweigh the old two output columns at the same scale.
            grow += Detail.factBytes(slots == 8 ? 8 : slots / 2);
        }
        return Math.max(build, grow);
    }

    static int referenceCount(List<Entry> entries, boolean valleys) {
        int refs = 0;
        for (int i = 0; i < entries.size(); i++) {
            var entry = entries.get(i);
            if (valleys && entry.kind != Membership.VALLEY) continue;
            long added = references(entry);
            if (added > LIMIT - refs) return -1;
            refs += (int) added;
        }
        return refs;
    }

    static long buildBytes(int count, int refs) {
        return refs < 0 ? sortBytes(count) : capacity(count, refs, refs, true);
    }

    static long references(Entry entry) {
        // This pass precedes the first grant. A Band must not allocate even its bounding box here.
        Coverage box = entry.coverage;
        long x = (long) Math.floorDiv(box.maxX(), EDGE) - Math.floorDiv(box.minX(), EDGE) + 1;
        long z = (long) Math.floorDiv(box.maxZ(), EDGE) - Math.floorDiv(box.minZ(), EDGE) + 1;
        return Math.multiplyExact(x, z);
    }

    static long sortBytes(int entries) {
        // The input from LandformFacts is already canonical. JDK 21 TimSort sees one run.
        // Include the sorter, initial buffer, both run stacks and the zero-length toArray seed.
        return 48 + 80 + AdaptiveLeaves.arrayBytes(8L * entries) + AdaptiveLeaves.arrayBytes(0)
            + AdaptiveLeaves.arrayBytes(8L * Math.min(entries / 2, 256)) + 2 * AdaptiveLeaves.arrayBytes(4L * 49);
    }

    static long capacity(int entries, int distinct, int refs, boolean building) {
        if (entries < 0 || distinct < 0 || refs < entries || refs < distinct || refs > (1 << 24)
                || (entries == 0) != (refs == 0) || (distinct == 0) != (refs == 0)) {
            throw new IllegalArgumentException("invalid point index counts");
        }
        if (entries == 0) return 0; // FluvialReader leaves a missing index unallocated.
        long geometry = 48 + AdaptiveLeaves.arrayBytes(8L * entries);
        long retained = geometry + AdaptiveLeaves.arrayBytes(8L * distinct)
            + AdaptiveLeaves.arrayBytes(4L * (distinct + 1L)) + AdaptiveLeaves.arrayBytes(4L * refs);
        if (!building) return retained;
        long keys = AdaptiveLeaves.arrayBytes(8L * refs);
        // Sequential JDK 21 DualPivotQuicksort can merge natural runs. Its index first
        // allocates <=1023 ints, doubles below 5120 runs, and can need a full long copy.
        long runIndex = AdaptiveLeaves.arrayBytes(4L * 5120) + AdaptiveLeaves.arrayBytes(4L * 10240);
        long sorting = geometry + 2 * keys + runIndex;
        // The reverse fill still needs one Band bounding box alongside the completed arrays.
        return Math.max(sortBytes(entries), Math.max(sorting, retained + keys + 32));
    }

    // Entries and their coverage are borrowed from LandformFacts.
    long bytes() {
        return 48 + AdaptiveLeaves.arrayBytes(8L * geometry.length) + AdaptiveLeaves.arrayBytes(8L * cells.length)
            + AdaptiveLeaves.arrayBytes(4L * starts.length) + AdaptiveLeaves.arrayBytes(4L * indices.length);
    }

    long keyBytes() { return AdaptiveLeaves.arrayBytes(8L * indices.length); }

    /** Upper bound of the memberships that collect() finds at one point. */
    int widestCell() {
        int most = 0;
        for (int i = 1; i < starts.length; i++) most = Math.max(most, starts[i] - starts[i - 1]);
        return most;
    }

    void collect(int x, int z, PointFacts point, Detail detail) {
        if (point.count() != 0) throw new IllegalArgumentException("Membership buffer must be reset");
        Detail target = detail == null ? new Detail() : detail;
        collect(x, z, target);
        target.writeTo(point);
    }

    void collect(int x, int z, Detail detail) {
        detail.reset();
        int cell = Arrays.binarySearch(cells, BlockWindow.key(Math.floorDiv(x, EDGE), Math.floorDiv(z, EDGE)));
        if (cell < 0) return;

        int i = starts[cell], end = starts[cell + 1];
        while (i < end) {
            Entry first = geometry[indices[i]];
            double fraction = Double.NaN, edge = Double.POSITIVE_INFINITY;
            double radius = Double.NaN;
            do {
                Entry e = geometry[indices[i]];
                if (e.kind != first.kind || e.id != first.id) break;
                double t, margin, width = Double.NaN;
                if (e.coverage instanceof Band band) {
                    t = band.projection(x, z);
                    width = band.r0 + t * (band.r1 - band.r0);
                    margin = band.insideEdge(x, z, t, width);
                } else {
                    t = e.coverage.station(x, z);
                    margin = Double.isNaN(t) ? Double.POSITIVE_INFINITY : e.coverage.signedEdge(x, z, t);
                }
                if (margin <= 0 && margin < edge) {
                    edge = margin;
                    fraction = t;
                    radius = width;
                }
                i++;
            } while (i < end);
            if (Double.isNaN(fraction)) continue;
            detail.append(first.kind, first.id, fraction, edge, radius);
        }
    }
}

