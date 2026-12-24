package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Objects;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveLakeShore.Verdict;

/** Exact subgrid lake recovery within a bounded, certified preparation window. */
public final class LakeShoreRefinement {
    static final int[] DX = {1, -1, 0, 0};
    static final int[] DZ = {0, 0, 1, -1};

    public record Window(int minX, int minZ, int width, int depth) {
        public Window {
            if (width < 3 || depth < 3) throw new IllegalArgumentException("shore window needs a sampled apron");
            Math.multiplyExact(width, depth);
            Math.addExact(minX, width - 1);
            Math.addExact(minZ, depth - 1);
        }
    }

    /** Recovery lake is the exact supported basin membership, or -1. Holds include legal dry spill and sill columns. */
    public record Site(double base, int recoveryLake, boolean protectedDry) {
        public Site {
            if (!Double.isFinite(base) || recoveryLake < -1) throw new IllegalArgumentException("invalid exact shore site");
        }
    }

    @FunctionalInterface
    public interface ExactShore {
        /** Null if the producer cannot certify the local data. */
        Site sample(int x, int z);
    }

    @FunctionalInterface
    interface SampledShore {
        /** Supplies an exact site and its baseline reader sample, or null for unavailable support. */
        Site sample(int x, int z, BlockSample out);
    }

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

    /** An empty survey still owns its directory until AdaptiveFacts normalizes it to null. */
    public static long aprioriShoreBytes(long owned, long columnLimit) {
        if (owned < 0 || columnLimit < 1) throw new IllegalArgumentException("invalid shore limits");
        // The existing integer directory must hold count + ceil(count / 2) slots.
        int count = Math.toIntExact(Math.min(Math.min(owned, columnLimit), 2L * Integer.MAX_VALUE / 3));
        return shoreBytes(count, indexSlots(count));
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

    /**
     * Recover dry membership only from exact support, and only when a complete four-neighbor component
     * has the lake's original water as an anchor and a safe perimeter at that same plane.
     */
    public static LakeShoreRefinement recover(FluvialReader baseline, Window window, ExactShore shore, SolveControl control) {
        Objects.requireNonNull(shore, "shore");
        int maxX = window.minX + (window.width - 1), maxZ = window.minZ + (window.depth - 1);
        var survey = new Survey(baseline, (x, z, out) -> {
            if (x < window.minX || x > maxX || z < window.minZ || z > maxZ) return null;
            var site = shore.sample(x, z);
            if (site == null) return null;
            baseline.sample(x, z, site.base, out);
            if (x == window.minX || x == maxX || z == window.minZ || z == maxZ) {
                return new Site(site.base, -1, site.protectedDry);
            }
            return site;
        }, Long.MAX_VALUE, control);
        for (int z = window.minZ + 1; z < maxZ; z++) {
            control.check();
            for (int x = window.minX + 1; x < maxX; x++) {
                survey.include(x, z, -1);
            }
        }
        return survey.finish();
    }

    private record Column(Site site, double height, double relative, double water, int lake, int recoveryLake) {
        boolean wetAt(int id, double plane) {
            return lake == id && water == plane;
        }

        boolean safePerimeter(double plane) {
            return Double.isNaN(water) && height >= plane
                && (site.base >= plane || relative >= plane || site.protectedDry);
        }
    }

    /** Follows connected candidates across lattice-cell boundaries, charging each sampled column to the survey. */
    static final class Survey {
        private final SampledShore shore;
        private final SolveControl control;
        private final AdaptiveLakeShore.Witness witness;
        private final double edgeDepth;
        private final double strip;
        private final int radius;
        private final BlockSample sampled = new BlockSample();
        private final LongOpenHashSet seen = new LongOpenHashSet();
        private Long2ObjectOpenHashMap<Column> columns;
        private final LongArrayList component = new LongArrayList();
        private final ArrayList<WetColumn> result = new ArrayList<>();
        private long remaining;

        Survey(FluvialReader baseline, SampledShore shore, long columnLimit, SolveControl control) {
            if (baseline.hasRefinedShore()) throw new IllegalArgumentException("shore recovery needs an unrefined reader");
            if (columnLimit < 1) throw new IllegalArgumentException("invalid shore column limit");
            this.shore = shore;
            this.control = control;
            this.witness = control instanceof AdaptiveLakeShore.Witness sink ? sink : null;
            this.remaining = columnLimit;
            this.edgeDepth = baseline.header().read.edgeDepth;
            this.strip = baseline.header().read.lakeStrip;
            this.radius = (int) Math.ceil(strip);
        }

        void include(int x, int z, int expectedLake) {
            long start = key(x, z);
            boolean visited = seen.contains(start);
            if (witness != null) witness.candidate(x, z, expectedLake, visited, remaining);
            if (visited) return;
            columns = new Long2ObjectOpenHashMap<>();
            component.clear();
            Column first = column(x, z);
            if (first == null || first.recoveryLake < 0 || (expectedLake >= 0 && first.recoveryLake != expectedLake)) return;
            int id = first.recoveryLake;
            seen.add(start);
            component.add(start);
            double plane = Double.NaN;
            boolean valid = true;
            for (int next = 0; next < component.size(); next++) {
                if ((next & 0xfff) == 0) control.check();
                long point = component.getLong(next);
                for (int dir = 0; dir < 4; dir++) {
                    long nx = (long) blockX(point) + DX[dir], nz = (long) blockZ(point) + DZ[dir];
                    Column adjacent = column(nx, nz);
                    if (adjacent == null) continue;
                    if (adjacent.recoveryLake == id) {
                        long nextKey = key((int) nx, (int) nz);
                        if (seen.add(nextKey)) component.add(nextKey);
                    } else if (adjacent.lake == id && Double.isFinite(adjacent.water)) {
                        if (Double.isNaN(plane)) plane = adjacent.water;
                        else if (plane != adjacent.water) valid = false;
                    }
                }
            }
            if (!valid || !Double.isFinite(plane)) {
                rejected(id, plane, valid ? Verdict.NO_ANCHOR : Verdict.MIXED_LEVELS);
                return;
            }
            boolean closed = true;
            boolean dryPerimeter = false;
            for (int n = 0; n < component.size(); n++) {
                if ((n & 0xfff) == 0) control.check();
                long point = component.getLong(n);
                int bx = blockX(point), bz = blockZ(point);
                if (!(columns.get(point).site.base < plane) || !clearLowerWater(bx, bz, plane)) closed = false;
                for (int dir = 0; dir < 4; dir++) {
                    Column adjacent = column((long) bx + DX[dir], (long) bz + DZ[dir]);
                    if (adjacent == null) {
                        closed = false;
                    } else if (adjacent.recoveryLake != id && !adjacent.wetAt(id, plane)) {
                        dryPerimeter |= Double.isNaN(adjacent.water);
                        closed &= adjacent.safePerimeter(plane);
                    }
                }
            }
            if (!dryPerimeter) {
                rejected(id, plane, Verdict.NO_DRY_PERIMETER);
                return;
            }
            for (int n = 0; n < component.size(); n++) {
                long point = component.getLong(n);
                boolean keep = closed || retainedCorner(point, id, plane);
                if (keep) wet(point, id, plane);
                if (witness != null) witness.member(blockX(point), blockZ(point), id, plane, component.size(),
                    closed ? Verdict.CLOSED : keep ? Verdict.CORNER : Verdict.OPEN);
            }
        }

        private void rejected(int id, double plane, Verdict verdict) {
            if (witness == null) return;
            for (int n = 0; n < component.size(); n++) {
                long point = component.getLong(n);
                witness.member(blockX(point), blockZ(point), id, plane, component.size(), verdict);
            }
        }

        /**
         * A concave wetline corner can close against the two existing solid banks without claiming the
         * entire lower pocket behind them. Only the corner changes; both other neighbour tops stay put.
         */
        private boolean retainedCorner(long point, int id, double plane) {
            int x = blockX(point), z = blockZ(point);
            if (!(columns.get(point).site.base < plane) || !clearLowerWater(x, z, plane)) return false;
            int wetAxes = 0;
            int wetNeighbors = 0;
            for (int dir = 0; dir < 4; dir++) {
                Column adjacent = column((long) x + DX[dir], (long) z + DZ[dir]);
                if (adjacent == null) return false;
                if (adjacent.wetAt(id, plane)) {
                    wetAxes |= DX[dir] == 0 ? 2 : 1;
                    wetNeighbors++;
                } else if (!Double.isNaN(adjacent.water) || !(adjacent.height >= plane)) {
                    return false;
                }
            }
            return wetAxes == 3 && wetNeighbors == 2;
        }

        private void wet(long point, int lake, double plane) {
            double base = columns.get(point).site.base;
            result.add(new WetColumn(blockX(point), blockZ(point), base, Math.min(base, plane - edgeDepth), plane, lake));
        }

        private Column column(long x, long z) {
            if (x < Integer.MIN_VALUE || x > Integer.MAX_VALUE || z < Integer.MIN_VALUE || z > Integer.MAX_VALUE) return null;
            long key = key((int) x, (int) z);
            Column known = columns.get(key);
            // An unavailable column is kept as null, so that it is charged once.
            if (known != null || columns.containsKey(key)) return known;
            if (witness != null) witness.request((int) x, (int) z, remaining);
            if (remaining-- == 0) {
                throw new AdaptiveDrainage.Refusal(AdaptiveDrainage.Reason.NODE_LIMIT, "shore survey exceeds admitted column limit");
            }
            var site = shore.sample((int) x, (int) z, sampled);
            Column value = null;
            if (site != null && sampled.owned) {
                int wetLake = sampled.landform == BlockSample.LAKE ? sampled.lake : -1;
                int recoveryLake = Double.isNaN(sampled.water) && !site.protectedDry ? site.recoveryLake : -1;
                value = new Column(site, sampled.height, sampled.relative, sampled.water, wetLake, recoveryLake);
            }
            if (witness != null) witness.observed((int) x, (int) z, site, site == null ? null : sampled);
            columns.put(key, value);
            return value;
        }

        private boolean clearLowerWater(int x, int z, double plane) {
            if (radius == 0) return true;
            for (int dz = -radius; dz <= radius; dz++) {
                for (int dx = -radius; dx <= radius; dx++) {
                    if ((double) dx * dx + (double) dz * dz > strip * strip) continue;
                    Column adjacent = column((long) x + dx, (long) z + dz);
                    if (adjacent == null || adjacent.water < plane - FluvialReader.LAKE_STRIP_DROP) return false;
                }
            }
            return true;
        }

        LakeShoreRefinement finish() {
            result.sort(COLUMN_ORDER);
            return new LakeShoreRefinement(result);
        }
    }

    public int size() {
        return columns.size();
    }

    public List<WetColumn> columns() {
        return columns;
    }

    public static LakeShoreRefinement combine(List<LakeShoreRefinement> windows) {
        var columns = new HashMap<Long, WetColumn>();
        for (var window : windows) {
            for (var column : window.columns) {
                var previous = columns.putIfAbsent(key(column.x, column.z), column);
                if (previous != null && !previous.equals(column)) {
                    throw new IllegalArgumentException("conflicting certified lake columns at " + column.x + ", " + column.z);
                }
            }
        }
        return new LakeShoreRefinement(columns.values().stream().sorted(COLUMN_ORDER).toList());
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

    private static long key(int x, int z) {
        return ((long) x << 32) | (z & 0xffffffffL);
    }

    private static int blockX(long key) {
        return (int) (key >> 32);
    }

    private static int blockZ(long key) {
        return (int) key;
    }
}
