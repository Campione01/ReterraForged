package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Collections;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.LongConsumer;

/** Read-only block placement check for a paid lake-head proposal, before the epoch can commit it. */
public interface Q4PlacementGate {
    Round6Contracts.Quantizer quantizer();

    /** Solver-space target for the first solid block above the exact lake water top. */
    float dryHeadGround(double lakeWater);

    /** Research gates keep the sampled rectangle. Publication only needs its validation. */
    default boolean retainFrame() { return true; }

    Result verify(TerraceDrainage.BlockBase postFilterBase, Trial trial, SolveControl control);

    default Result verifyNative(FilteredBase before, FilteredBase after, Trial trial, SolveControl control) {
        throw new UnsupportedOperationException("This gate requires a fixed block frame");
    }

    default void verifyFinalNative(FilteredBase placed, Admission admission, SolveControl control) {
        throw new UnsupportedOperationException("This gate requires a fixed block frame");
    }

    /** An admitted native Q4 shelf lost its proof after the solver completed packing. */
    final class PackedRefusal extends IllegalStateException {
        public PackedRefusal(String detail) { super(detail); }
    }

    @FunctionalInterface
    interface FilteredBaseFactory {
        FilteredBase open(FluvialReader reader, boolean epochWindow, SolveControl control);
    }

    /** An exact, coordinator-confined view of the base and composition for this reader. */
    interface FilteredBase extends AutoCloseable {
        double height(int x, int z);

        /** False when the complete padded tile cannot be certified for this reader. */
        boolean sample(int x, int z, BlockSample out);

        @Override void close();
    }

    record Column(int x, int z) {}

    /** Compose from the supplied raw post-filter height. Borrow the output for this call only. */
    @FunctionalInterface
    interface Projection {
        void sample(int x, int z, double rawGround, BlockSample out);
    }

    /** Reproduce the original scan insertion and Set.copyOf traversal in the verification
     * workspace. This keeps the first refusal and cancellation point even on a hash collision. */
    static Set<Column> verificationOrder(Set<Column> columns) {
        if (!(columns instanceof Q4LakePlacement.Page)) return columns;
        var scan = new java.util.HashSet<Column>();
        for (Column point : columns) scan.add(point);
        return Set.copyOf(scan);
    }

    /** The wet anchor is within the retained placed lake. Include the external outlet in protected columns. */
    record Trial(double lakeWater, Projection before, Projection after, Set<Column> paidColumns,
                 Set<Column> retainedWet, Column wetAnchor, Set<Column> protectedColumns) {
        public Trial {
            Objects.requireNonNull(before, "before");
            Objects.requireNonNull(after, "after");
            paidColumns = Set.copyOf(verificationOrder(paidColumns));
            retainedWet = Set.copyOf(verificationOrder(retainedWet));
            protectedColumns = Set.copyOf(protectedColumns);
            if (!Double.isFinite(lakeWater) || paidColumns.isEmpty() || protectedColumns.isEmpty()
                || !retainedWet.contains(wetAnchor) || !Collections.disjoint(paidColumns, retainedWet)
                || !Collections.disjoint(paidColumns, protectedColumns)) {
                throw new IllegalArgumentException("Invalid paid lake-head placement scope");
            }
        }
    }

    /** One fixed 112-byte row and its immutable variable columns. The row travels with its
     * pages from pending to committed. No view holds a transaction, reader or topology. */
    final class Admission {
        private final int[] row = new int[28];
        private final Set<Column> paidBlocks, retainedWet, drySupport;
        private final Map<Column, ProtectedColumn> protectedBlocks;
        private final Frame frame;

        public Admission(int epoch, long lakeKey, Column inlet, Column wetReceiver, Column wetAnchor, Column outlet,
                         double latticeSpacing, double paidArea, int paidColumns, int wetBefore, double paidVolume,
                         double refundedVolume, double lakeWater, Set<Column> paidBlocks, Frame frame,
                         Set<Column> retainedWet, Map<Column, ProtectedColumn> protectedBlocks, Set<Column> drySupport,
                         double minimumMeanDepth) {
            row[0] = epoch;
            put(1, lakeKey);
            put(3, inlet);
            put(5, wetReceiver);
            put(7, wetAnchor);
            put(9, outlet);
            put(11, Double.doubleToRawLongBits(latticeSpacing));
            put(13, Double.doubleToRawLongBits(paidArea));
            row[15] = paidColumns;
            row[16] = wetBefore;
            put(17, Double.doubleToRawLongBits(paidVolume));
            put(19, Double.doubleToRawLongBits(refundedVolume));
            put(21, Double.doubleToRawLongBits(lakeWater));
            put(23, Double.doubleToRawLongBits(minimumMeanDepth));
            row[25] = retainedWet.size();
            row[26] = protectedBlocks.size();
            row[27] = drySupport.size();
            this.paidBlocks = paidBlocks;
            this.frame = frame;
            this.retainedWet = retainedWet;
            this.protectedBlocks = protectedBlocks;
            this.drySupport = drySupport;
        }

        private void put(int at, long bits) { row[at] = (int) bits; row[at + 1] = (int) (bits >>> 32); }
        private void put(int at, Column point) { row[at] = point.x(); row[at + 1] = point.z(); }
        private long bits(int at) { return Integer.toUnsignedLong(row[at]) | ((long) row[at + 1] << 32); }
        private Column point(int at) { return new Column(row[at], row[at + 1]); }
        public int epoch() { return row[0]; }
        public long lakeKey() { return bits(1); }
        public Column inlet() { return point(3); }
        public Column wetReceiver() { return point(5); }
        public Column wetAnchor() { return point(7); }
        public Column outlet() { return point(9); }
        public double latticeSpacing() { return Double.longBitsToDouble(bits(11)); }
        public double paidArea() { return Double.longBitsToDouble(bits(13)); }
        public int paidColumns() { return row[15]; }
        public int wetBefore() { return row[16]; }
        public double paidVolume() { return Double.longBitsToDouble(bits(17)); }
        public double refundedVolume() { return Double.longBitsToDouble(bits(19)); }
        public double lakeWater() { return Double.longBitsToDouble(bits(21)); }
        public double minimumMeanDepth() { return Double.longBitsToDouble(bits(23)); }
        public Set<Column> paidBlocks() { return paidBlocks; }
        public Frame frame() { return frame; }
        public Set<Column> retainedWet() { return retainedWet; }
        public Map<Column, ProtectedColumn> protectedBlocks() { return protectedBlocks; }
        public Set<Column> drySupport() { return drySupport; }

        /** Account for the row and owned pages. External test collections remain caller-owned. */
        public long bytes() {
            return 64 + AdaptiveLeaves.arrayBytes(4L * row.length) + (frame == null ? 0 : 80 + frame.bytes())
                + owned(paidBlocks) + owned(retainedWet) + owned(protectedBlocks) + owned(drySupport);
        }

        private static long owned(Object field) { return field instanceof Q4LakePlacement.Page page ? page.bytes() : 0; }
    }

    record ProtectedColumn(double ground, double water, byte landform) {}

    /**
     * Directory of nonempty 8x8 pages. Borrow a local receipt mask per page. One
     * word covers remote protected sites and any extra masks overlapping that page.
     * No wet evidence or complete receipt has to stay reachable through this index.
     */
    final class RillIndex {
        private long[] keys, extra;
        private Q4LakePlacement.LocalMask[] masks;
        private int pages;

        public RillIndex(java.util.List<?> receipts) {
            this(receipts, ignored -> {});
        }

        /** The caller owns the grant through planning, including failed construction. */
        public RillIndex(java.util.List<?> receipts, LongConsumer grant) {
            grant.accept(bytes());
            for (Object receipt : receipts) {
                if (!(receipt instanceof Admission a) || a.protectedBlocks().isEmpty()) continue;
                add(a.drySupport(), grant);
                add(a.paidBlocks(), grant);
                if (a.protectedBlocks() instanceof Q4LakePlacement.ProtectedPoints points) {
                    for (int i = 0; i < points.size(); i++) add(points.point(i), null, grant);
                } else {
                    add(a.protectedBlocks().keySet(), grant);
                }
            }
        }

        private void add(Set<Column> columns, LongConsumer grant) {
            var mask = columns instanceof Q4LakePlacement.LocalMask local ? local : null;
            for (var point : columns) add(point, mask, grant);
        }

        private static long key(int x, int z) {
            // Unsigned shifts retain all 29 page bits per axis. Leave zero for an unused slot.
            return 1 + (((long) (z >>> 3) << 29) | (x >>> 3));
        }

        private static long bit(int x, int z) { return 1L << ((z & 7) * 8 + (x & 7)); }

        private int slot(long key) {
            int at = (int) ((key * 0x9e3779b97f4a7c15L) >>> Long.numberOfLeadingZeros(keys.length - 1L));
            while (keys[at] != 0 && keys[at] != key) at = (at + 1) & (keys.length - 1);
            return at;
        }

        private void add(Column point, Q4LakePlacement.LocalMask source, LongConsumer grant) {
            int x = point.x(), z = point.z();
            long key = key(x, z);
            if (keys == null) resize(8, grant);
            int at = slot(key);
            if (keys[at] == 0) {
                if (pages * 3L >= 2L * keys.length) {
                    resize(Math.multiplyExact(keys.length, 2), grant);
                    at = slot(key);
                }
                keys[at] = key;
                pages++;
            }
            if (source != null && masks[at] == null) masks[at] = source;
            if (source == null || source != masks[at]) extra[at] |= bit(x, z);
        }

        private void resize(int capacity, LongConsumer grant) {
            grant.accept(Math.addExact(bytes(), 3 * AdaptiveLeaves.arrayBytes(8L * capacity)));
            long[] previous = keys, bits = extra;
            var oldMasks = masks;
            keys = new long[capacity];
            extra = new long[capacity];
            masks = new Q4LakePlacement.LocalMask[capacity];
            if (previous == null) return;
            for (int i = 0; i < previous.length; i++) {
                if (previous[i] == 0) continue;
                int at = slot(previous[i]);
                keys[at] = previous[i];
                extra[at] = bits[i];
                masks[at] = oldMasks[i];
            }
            grant.accept(bytes());
        }

        /** Only the directory is new. Borrowed masks stay charged to the certificates. */
        public long bytes() { return 48 + (keys == null ? 0 : 3 * AdaptiveLeaves.arrayBytes(8L * keys.length)); }

        public boolean contains(int x, int z) {
            if (pages == 0) return false;
            int at = slot(key(x, z));
            return (extra[at] & bit(x, z)) != 0 || masks[at] != null && masks[at].contains(x, z);
        }
        public boolean isEmpty() { return pages == 0; }
    }

    record Frame(int minX, int minZ, int width, int height, float[] raw, float[] beforeGround,
                 float[] beforeWater, float[] afterGround, float[] afterWater) {
        public long bytes() { return raw == null ? 0 : 5 * AdaptiveLeaves.arrayBytes(4L * raw.length); }
    }

    record Result(int lakeTopY, int dryTopY, int sharedHaloColumns, int connectedWetColumns, String rejection) {
        public boolean accepted() { return rejection == null; }
    }
}
