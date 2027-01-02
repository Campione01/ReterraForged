package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Comparator;
import java.util.List;

/** The certified lake columns that landmasses of older versions store beside their lattice. The shore of a new one asks the ground itself. */
public final class LakeShoreRefinement {
    public record WetColumn(int x, int z, double base, double bed, double level, int lake) {
        public WetColumn {
            if (!Double.isFinite(base) || !Double.isFinite(bed) || !Double.isFinite(level)
                    || !(bed <= base && base < level) || lake < 0) {
                throw new IllegalArgumentException("invalid certified lake column");
            }
        }
    }

    static final Comparator<WetColumn> COLUMN_ORDER = Comparator.comparingInt(WetColumn::x).thenComparingInt(WetColumn::z);
    private final List<WetColumn> columns;
    // Low 31 bits: row + 1 in the signed (x,z) list, zero ends a probe. The sign bit is free
    // even at the largest index because the slot count (at least the row count) fits in an int.
    // Use those bits as a negative filter for 512-block pages without allocating another directory.
    private final int[] wetColumns;

    LakeShoreRefinement(List<WetColumn> columns) {
        this.columns = List.copyOf(columns);
        int count = this.columns.size();
        wetColumns = new int[indexSlots(count)];
        WetColumn previous = null;
        for (int i = 0; i < count; i++) {
            var column = this.columns.get(i);
            if (previous != null && COLUMN_ORDER.compare(previous, column) >= 0) {
                throw new IllegalArgumentException("certified lake columns must be sorted and unique");
            }
            wetColumns[slot(column.x, column.z)] |= i + 1;
            wetColumns[pageSlot(column.x, column.z)] |= Integer.MIN_VALUE;
            previous = column;
        }
    }

    private static int indexSlots(int count) {
        return Math.toIntExact(Math.addExact((long) count, Math.ceilDiv((long) count, 2)));
    }

    public static long actualShoreBytes(LakeShoreRefinement shore) {
        return shore == null ? 0 : shore.bytes();
    }

    long bytes() { return shoreBytes(size(), wetColumns.length); }

    private static long shoreBytes(int count, int slots) {
        long rows = Math.addExact(AdaptiveFacts.listBytes(count), Math.multiplyExact(64L, count));
        long index = AdaptiveLeaves.arrayBytes(Math.multiplyExact((long) slots, Integer.BYTES));
        return Math.addExact(32L, Math.addExact(rows, index));
    }

    private int pageSlot(int x, int z) {
        // Fold eight pages per row onto the largest power of two that fits. Aliases only send
        // extra pages to the exact lookup. Use the same signed shifts on both sides of zero.
        int page = ((z >> 9) << 3) | ((x >> 9) & 7);
        return page & (Integer.highestOneBit(wetColumns.length) - 1);
    }

    private int slot(int x, int z) {
        // Mix both signed coordinates before reducing to the table size. Hash arithmetic wraps.
        int hash = x * 0x9e3779b9 + z;
        int pos = Math.floorMod(hash ^ (hash >>> 16), wetColumns.length);
        int index;
        while ((index = wetColumns[pos] & Integer.MAX_VALUE) != 0) {
            WetColumn row = columns.get(index - 1);
            if (row.x == x && row.z == z) break;
            if (++pos == wetColumns.length) pos = 0;
        }
        return pos;
    }

    public int size() {
        return columns.size();
    }

    public List<WetColumn> columns() {
        return columns;
    }

    WetColumn at(int x, int z) {
        if (wetColumns.length == 0 || wetColumns[pageSlot(x, z)] >= 0) return null;
        int row = wetColumns[slot(x, z)] & Integer.MAX_VALUE;
        return row == 0 ? null : columns.get(row - 1);
    }

    WetColumn at(int x, int z, double base) {
        var wet = at(x, z);
        if (wet != null && Double.doubleToRawLongBits(wet.base) != Double.doubleToRawLongBits(base)) {
            return null;
        }
        return wet;
    }

    WetColumn nearest(int minX, int minZ, int maxX, int maxZ, double centerX, double centerZ) {
        int lo = 0, hi = columns.size();
        while (lo < hi) {
            int mid = (lo + hi) >>> 1;
            if (columns.get(mid).x < minX) lo = mid + 1;
            else hi = mid;
        }
        WetColumn nearest = null;
        double best = Double.POSITIVE_INFINITY;
        for (int i = lo; i < columns.size(); i++) {
            var column = columns.get(i);
            if (column.x > maxX) break;
            if (column.z < minZ || column.z > maxZ) continue;
            double dx = column.x - centerX, dz = column.z - centerZ;
            double distance = dx * dx + dz * dz;
            if (distance < best) {
                best = distance;
                nearest = column;
            }
        }
        return nearest;
    }
}
