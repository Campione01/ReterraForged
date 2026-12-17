package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.function.LongConsumer;

/** Solve-local primitive storage. Published tables retain their pages, never the admission callback. */
final class AdaptiveFlowStorage {
    // Covers the solve, result, list views, counters and short-lived record materializations.
    static final long FIXED_BYTES = 4096;

    static long arrayBytes(long payload) { return AdaptiveLeaves.arrayBytes(payload); }

    static final class Budget {
        private final LongConsumer admission;
        private long bytes;
        private long payload;

        Budget(LongConsumer admission) {
            this.admission = admission;
            add(FIXED_BYTES, 0);
        }

        void add(long upper, long primitivePayload) {
            AdaptiveDrainage.GraphAdmission.reserve(admission, bytes + upper, payload);
            bytes += upper;
            payload += primitivePayload;
        }

        void checkScratch(long upper) {
            AdaptiveDrainage.AllocationAdmission.optional(admission, bytes + upper, payload);
        }

        void release(long upper, long primitivePayload) {
            bytes -= upper;
            payload -= primitivePayload;
        }

        long bytes() { return bytes; }
        long payload() { return payload; }
    }

    /** Fixed-width primitive rows. Growth allocates only the next page, with no old/new row copies. */
    static final class Rows {
        private static final int SHIFT = 12, PAGE = 1 << SHIFT, MASK = PAGE - 1;
        private final int width;
        private final int limit;
        private int[][] pages;
        private long bytes;
        private long payload;

        Rows(int width, int limit) {
            this.width = width;
            this.limit = limit;
        }

        private long directoryBytes() { return arrayBytes(8L * Math.ceilDiv(limit, PAGE)); }

        long bytesFor(int used) {
            if (used == 0) return 0;
            long slots = Math.min(limit, (long) Math.ceilDiv(used, PAGE) * PAGE);
            return directoryBytes() + slots / PAGE * arrayBytes(4L * width * PAGE)
                + (slots % PAGE == 0 ? 0L : arrayBytes(4L * width * (slots % PAGE)));
        }

        void ensure(int row, Budget budget) {
            int page = row >>> SHIFT;
            if (pages == null) {
                int length = Math.ceilDiv(limit, PAGE);
                long directoryBytes = directoryBytes();
                budget.add(directoryBytes, 0);
                pages = new int[length][];
                bytes += directoryBytes;
            }
            if (pages[page] == null) {
                int length = width * Math.min(PAGE, limit - (page << SHIFT));
                long pagePayload = 4L * length;
                long pageBytes = arrayBytes(pagePayload);
                budget.add(pageBytes, pagePayload);
                pages[page] = new int[length];
                bytes += pageBytes;
                payload += pagePayload;
            }
        }

        int get(int row, int column) { return pages[row >>> SHIFT][(row & MASK) * width + column]; }
        void set(int row, int column, int value) { pages[row >>> SHIFT][(row & MASK) * width + column] = value; }

        void release(Budget budget) {
            pages = null;
            budget.release(bytes, payload);
            bytes = payload = 0;
        }
    }

    /** Only proposals differing from the certified value are appended, in increasing edge order. */
    static final class Changes {
        private final int edges;
        private final Rows values;
        private final boolean shareValues;
        private long[] marked, starts;
        private int[] first;
        private int count, previous;

        Changes(int edges) {
            this(edges, false);
        }

        Changes(int edges, boolean shareValues) {
            this.edges = edges;
            this.values = new Rows(1, edges);
            // Even a single run pays for the first value page and its directory. Only
            // subsequent pages can repay the second mask, including headers and padding.
            this.shareValues = shareValues && edges > Rows.PAGE
                && values.bytesFor(edges) - values.bytesFor(1) > arrayBytes(8L * Math.ceilDiv(edges, Long.SIZE));
        }

        private long maskBytes(int length) {
            return (shareValues ? 2 : 1) * arrayBytes(8L * length) + arrayBytes(4L * length);
        }

        long bytesFor(int rows) {
            return rows == 0 ? 0 : maskBytes(Math.ceilDiv(edges, Long.SIZE)) + values.bytesFor(rows);
        }

        void append(int edge, int value, Budget budget) {
            int group = edge >>> 6;
            if (marked == null) {
                int length = Math.ceilDiv(edges, 64);
                budget.add(maskBytes(length), (shareValues ? 20L : 12L) * length);
                marked = new long[length];
                starts = shareValues ? new long[length] : marked;
                first = new int[length];
            }
            // Reciprocal passes frequently have identical raw levels. Keep presence per
            // directed edge, but only store the first value of each run in a 64-edge word.
            boolean initial = marked[group] == 0;
            marked[group] |= 1L << edge;
            if (initial) first[group] = count;
            else if (shareValues && previous == value) return;
            if (shareValues) starts[group] |= 1L << edge;
            previous = value;
            values.ensure(count, budget);
            values.set(count++, 0, value);
        }

        int get(int edge, int certified) {
            if (marked == null) return certified;
            int group = edge >>> 6;
            long bit = 1L << edge;
            long mask = marked[group];
            if ((mask & bit) == 0) return certified;
            return values.get(first[group] + Long.bitCount(starts[group] & (bit | (bit - 1))) - 1, 0);
        }

        void release(Budget budget) {
            if (marked != null) {
                int length = marked.length;
                marked = starts = null;
                first = null;
                budget.release(maskBytes(length), (shareValues ? 20L : 12L) * length);
            }
            values.release(budget);
        }
    }
}
