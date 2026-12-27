package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/** A dry answer needs no raster tile. The same line index as placement covers every possible wet segment. */
public final class RiverBounds {
    private RiverBounds() {}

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
                    int q = v.cellSegment[i];
                    if (reader.dryAt != null && reader.dryAt[q]) continue;
                    double width = RiverSection.widest(v, q);
                    // A recessed bank can carry water outside the nominal half-width.
                    double radius = RiverSection.halfWidth(width, reader.rp.minHalfWidth)
                        + (v.table == null ? 0 : RiverSection.limit(width));
                    if (Math.min(v.x[q], v.x[q + 1]) <= x1 + radius && Math.max(v.x[q], v.x[q + 1]) >= x0 - radius
                            && Math.min(v.z[q], v.z[q + 1]) <= z1 + radius && Math.max(v.z[q], v.z[q + 1]) >= z0 - radius) {
                        return true;
                    }
                }
            }
        }
        if (v.deltas != null && v.deltas.armWidth(x0, z0, x1, z1) > 0) return true;
        return overrides(reader.adaptiveFacts.blockFacts().columns, x0, z0, x1, z1);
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
