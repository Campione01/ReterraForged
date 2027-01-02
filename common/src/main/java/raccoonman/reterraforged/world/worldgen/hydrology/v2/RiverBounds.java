package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/** A dry answer needs no raster tile. The same line index as placement covers every possible wet segment. */
public final class RiverBounds {
    private RiverBounds() {}

    /** Whether a rill can meet a wet stream here before the rill plan exists. A lake or sea arm
     * alone has no stream number. An exact block survey can supply one independently of the chords. */
    public static boolean mayReceive(FluvialReader reader, int x, int z) {
        if (!reader.rp.softWaters || !reader.adaptiveFacts.blockFacts().columns.isEmpty()) return true;
        var v = reader.v;
        int cell = ColumnComposer.channelCell(v, x, z);
        if (cell < 0) return false;
        for (int i = v.cellStart[cell]; i < v.cellStart[cell + 1]; i++) {
            int q = v.cellSegment[i];
            if (reader.dryAt != null && reader.dryAt[q]) continue;
            // Bound the swing and a cut on either bank without visiting station rows.
            // Keep a whole neighbouring face for the shore vote.
            double width = RiverSection.widest(v, q);
            double reach = RiverSection.halfWidth(width, reader.rp.minHalfWidth)
                + RiverEdges.pad(reader, q) + RiverSection.limit(width) + 1;
            if (x < Math.min(v.x[q], v.x[q + 1]) - reach || x > Math.max(v.x[q], v.x[q + 1]) + reach
                    || z < Math.min(v.z[q], v.z[q + 1]) - reach || z > Math.max(v.z[q], v.z[q + 1]) + reach) continue;
            double dx = x - (double) v.x[q], dz = z - (double) v.z[q];
            double ex = (double) v.x[q + 1] - v.x[q], ez = (double) v.z[q + 1] - v.z[q];
            double t = ColumnComposer.projectionT(dx, dz, ex, ez, ex * ex + ez * ez);
            dx -= t * ex;
            dz -= t * ez;
            if (dx * dx + dz * dz <= reach * reach) return true;
        }
        return false;
    }

    public static boolean mayWet(FluvialReader reader, int x0, int z0, int x1, int z1) {
        ChannelVectors v = reader.v;
        int cell = ChannelVectors.INDEX_CELL;
        int left = Math.max(0, (int) Math.floor((x0 - v.indexOriginX) / cell));
        int right = Math.min(v.cellsX - 1, (int) Math.floor((x1 - v.indexOriginX) / cell));
        int top = Math.max(0, (int) Math.floor((z0 - v.indexOriginZ) / cell));
        int bottom = Math.min(v.cellsZ - 1, (int) Math.floor((z1 - v.indexOriginZ) / cell));
        for (int z = top; z <= bottom; z++) {
            for (int x = left; x <= right; x++) {
                int c = z * v.cellsX + x;
                for (int i = v.cellStart[c]; i < v.cellStart[c + 1]; i++) {
                    if (mayWet(reader, v.cellSegment[i], x0, z0, x1, z1)) return true;
                }
            }
        }
        if (v.deltas != null && v.deltas.armWidth(x0, z0, x1, z1) > 0) return true;
        return overrides(reader.adaptiveFacts.blockFacts().columns, x0, z0, x1, z1);
    }

    /**
     * The highest level, in blocks, that the water of rivers and of the arms of deltas can have in an inclusive block rectangle, or
     * NEGATIVE_INFINITY where none can stand. A bend, a lip, a sill or a front of steps gives a column the level of its own station or of
     * one further down the stream, and a front also of one further up in its own flight. So a segment counts with the level one
     * flight above its upper end. The old branches and wet hollows that only an exact block survey knows do not count. Ground as high as
     * their water, or a river on the same level, stands on every side of them.
     *
     * @param broad only the rivers whose columns carry {@link RiverDeposit#LARGE} and {@link ColumnClass#CHANNEL_FLOOR}
     */
    public static double highest(FluvialReader reader, int x0, int z0, int x1, int z1, boolean broad) {
        double highest = Double.NEGATIVE_INFINITY;
        if (broad && !(reader.rp.riverSurface && reader.rp.softWaters)) return highest;
        ChannelVectors v = reader.v;
        if (!broad && v.deltas != null && v.deltas.armWidth(x0, z0, x1, z1) > 0) highest = reader.h.seaLevel;
        int cell = ChannelVectors.INDEX_CELL;
        int left = Math.max(0, (int) Math.floor((x0 - v.indexOriginX) / cell));
        int right = Math.min(v.cellsX - 1, (int) Math.floor((x1 - v.indexOriginX) / cell));
        int top = Math.max(0, (int) Math.floor((z0 - v.indexOriginZ) / cell));
        int bottom = Math.min(v.cellsZ - 1, (int) Math.floor((z1 - v.indexOriginZ) / cell));
        // The index lists an active river in each cell within its reach, along either axis at least in so many in a row.
        int stride = broad ? 1 + (int) (2 * ChannelVectors.reach(reader.rp, 0) / cell) : 1;
        for (int z = top - top % stride; z < bottom + stride; z += stride) {
            for (int x = left - left % stride; x < right + stride; x += stride) {
                int c = Math.min(z, v.cellsZ - 1) * v.cellsX + Math.min(x, v.cellsX - 1);
                for (int i = v.cellStart[c]; i < v.cellStart[c + 1]; i++) {
                    int q = v.cellSegment[i];
                    if (broad && !broad(reader, q)) continue;
                    double level = level(reader, q);
                    if (level > highest && mayWet(reader, q, x0, z0, x1, z1)) highest = level;
                }
            }
        }
        return highest;
    }

    /** The highest level that a column on segment q can have. */
    private static double level(FluvialReader reader, int q) {
        float[] water = reader.v.water;
        int head = reader.v.start[reader.streamOf(q)];
        double level = Math.max(water[q], water[q + 1]), flight = reader.arcAt[q] - StepFront.ROWS * RiverTable.ROW_BLOCKS;
        while (q > head && reader.arcAt[q] > flight) level = Math.max(level, water[--q]);
        return level;
    }

    private static boolean broad(FluvialReader reader, int q) {
        return (reader.kindAt == null || reader.kindAt[q] == ChannelVectors.KIND_ACTIVE)
            && RiverDeposit.size(RiverSection.widest(reader.v, q)) == RiverDeposit.LARGE;
    }

    private static boolean mayWet(FluvialReader reader, int q, int x0, int z0, int x1, int z1) {
        if (reader.dryAt != null && reader.dryAt[q]) return false;
        ChannelVectors v = reader.v;
        double width = RiverSection.widest(v, q);
        // A recess can start at the outer edge of the swing.
        double bank = reader.rp.softWaters ? RiverEdges.radius(reader, q)
            : RiverSection.halfWidth(width, reader.rp.minHalfWidth);
        double radius = bank + (v.table == null ? 0 : RiverSection.limit(width));
        return Math.min(v.x[q], v.x[q + 1]) <= x1 + radius && Math.max(v.x[q], v.x[q + 1]) >= x0 - radius
            && Math.min(v.z[q], v.z[q + 1]) <= z1 + radius && Math.max(v.z[q], v.z[q + 1]) >= z0 - radius;
    }

    private static boolean overrides(BlockFacts.Packed rows, int x0, int z0, int x1, int z1) {
        if (rows.isEmpty()) return false;
        if (rows instanceof BlockPages pages) return pages.anyInBox(x0, z0, x1, z1);
        // Only the plain packed table has constant-time keys. Never walk or open a strip for a negative test.
        if (rows.getClass() != BlockFacts.Packed.class) return true;
        int n = rows.size();
        long last = BlockWindow.key(x1, z1);
        for (int i = lower(rows, 0, BlockWindow.key(x0, z0)); i < n;) {
            long key = rows.key(i);
            if (key > last) break;
            int x = BlockWindow.x(key);
            if (x < x0 || x > x1) {
                int z = BlockWindow.z(key);
                i = lower(rows, i + 1, BlockWindow.key(x0, x > x1 ? z + 1 : z));
            } else if (rows.overridesPlacement(i++)) return true;
        }
        return false;
    }

    private static int lower(BlockFacts.Packed rows, int lo, long first) {
        int hi = rows.size();
        while (lo < hi) {
            int mid = (lo + hi) >>> 1;
            if (rows.key(mid) < first) lo = mid + 1;
            else hi = mid;
        }
        return lo;
    }
}
