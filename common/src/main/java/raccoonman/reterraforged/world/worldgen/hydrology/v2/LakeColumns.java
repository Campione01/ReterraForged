package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import static raccoonman.reterraforged.world.worldgen.hydrology.v2.FluvialReader.OFFSET_D;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.FluvialReader.OFFSET_X;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.FluvialReader.OFFSET_Z;

/** The lakes of the stored raster as one block column sees them: its own water, the shore around it and the distance. */
final class LakeColumns {
    /** A FILLED corner less than this above a lake's level counts as that lake's surface in the outline, blocks. */
    private static final double FLAT_AT_LEVEL = 0.5;

    private LakeColumns() {}

    /**
     * Lake of a wetted lake cell at the fractions (fu, fv) of the lattice cell whose first node is e00, or -1. The lake is that of the nearest lake corner of the
     * cell (first in row order on ties); the cell is wetted where the bilinear interpolation of g over the cell's corners is
     * negative, g = zFinal - level on that lake's corners and max(zFinal - level, 0) on every other corner.
     */
    static int lakeWet(FluvialReader r, StoredForm.Tile t, int e00, double fu, double fv) {
        ChannelVectors v = r.v;
        if (t.lake == null) return -1;
        int best = -1;
        double bestD = Double.POSITIVE_INFINITY;
        for (int c = 0; c < 4; c++) {
            int e = e00 + (c & 1) + (c >> 1) * StoredForm.EDGE;
            if ((t.flags[e] & StoredForm.LAKE) == 0 || t.lake[e] == 0) continue;
            double du = (c & 1) - fu;
            double dv = (c >> 1) - fv;
            double d = du * du + dv * dv;
            if (d < bestD) {
                bestD = d;
                best = t.lake[e] - 1;
            }
        }
        if (best < 0) return -1;
        double level = v.lakeLevel[best];
        if (Double.isNaN(level)) return -1;
        double g00 = cornerG(t, e00, best, level);
        double g10 = cornerG(t, e00 + 1, best, level);
        double g01 = cornerG(t, e00 + StoredForm.EDGE, best, level);
        double g11 = cornerG(t, e00 + StoredForm.EDGE + 1, best, level);
        double g = (g00 * (1.0 - fu) + g10 * fu) * (1.0 - fv) + (g01 * (1.0 - fu) + g11 * fu) * fv;
        return g < 0.0 ? best : -1;
    }

    private static double cornerG(StoredForm.Tile t, int e, int lake, double level) {
        double g = t.zFinal[e] * StoredForm.Z_QUANTUM - level;
        int f = t.flags[e];
        if ((f & StoredForm.LAKE) != 0 && t.lake[e] == lake + 1) return g;
        // A filled flat at the level (for example an epsilon-graded breach path across the lake) is lake surface: without
        // this its nodes, a hair above the level, would stand as single dry blocks in the water.
        if ((f & StoredForm.FILLED) != 0) return g - FLAT_AT_LEVEL;
        return Math.max(g, 0.0);
    }

    /** Highest level of the lakes with a node in the 4 x 4 support, or -infinity. */
    static double maxLakeLevel(FluvialReader r, StoredForm.Tile t, int firstRow) {
        ChannelVectors v = r.v;
        double best = Double.NEGATIVE_INFINITY;
        if (t.lake == null) return best;
        for (int b = 0; b < 4; b++) {
            for (int a = 0; a < 4; a++) {
                int e = firstRow + b * StoredForm.EDGE + a;
                if ((t.flags[e] & StoredForm.LAKE) == 0 || t.lake[e] == 0) continue;
                double level = v.lakeLevel[t.lake[e] - 1];
                if (level > best) best = level;
            }
        }
        return best;
    }

    /** Lattice lake used by neighbouring floor and inlet rules. Certified shore facts affect their own columns. */
    static int lakeAt(FluvialReader r, int x, int z, StoredForm.Tile hint) {
        StoredForm.Header h = r.h;
        TileSource tiles = r.tiles;
        double invSpacing = r.invSpacing;
        double u = (x - h.originX) * invSpacing;
        double v0 = (z - h.originZ) * invSpacing;
        int iu = (int) Math.floor(u);
        int iv = (int) Math.floor(v0);
        if (iu < 0 || iv < 0 || iu >= h.width || iv >= h.height) return -1;
        int tx = iu / StoredForm.TILE;
        int tz = iv / StoredForm.TILE;
        StoredForm.Tile t = hint.tx == tx && hint.tz == tz ? hint : tiles.tile(tx, tz);
        if (t == null) return -1;
        int ox = tx * StoredForm.TILE - StoredForm.APRON_LO;
        int oz = tz * StoredForm.TILE - StoredForm.APRON_LO;
        int nearest = ((int) Math.floor(v0 + 0.5) - oz) * StoredForm.EDGE + ((int) Math.floor(u + 0.5) - ox);
        if ((t.flags[nearest] & StoredForm.OWNED) == 0) return -1;
        return lakeWet(r, t, (iv - oz) * StoredForm.EDGE + (iu - ox), u - iu, v0 - iv);
    }

    private static final int SCALAR_SHORE = -2;
    private static final int OFFSET_MASK = 1023;

    // At a seam even a speculative probe past the first hit could decode
    // a damaged tile. Batch only if the entire halo belongs to the hint.
    private static boolean localShore(FluvialReader r, int x, int z, StoredForm.Tile tile) {
        StoredForm.Header h = r.h;
        double invSpacing = r.invSpacing;
        int i = (int) Math.floor((x - h.originX) * invSpacing);
        int j = (int) Math.floor((z - h.originZ) * invSpacing);
        return i >= 0 && j >= 0 && i < h.width && j < h.height
            && i / StoredForm.TILE == tile.tx && j / StoredForm.TILE == tile.tz;
    }

    private static int nearestShore(FluvialReader r, int x, int z, StoredForm.Tile tile) {
        ReadParameters rp = r.rp;
        ShorePatch[] shorePatches = r.shorePatches;
        if (shorePatches == null) return SCALAR_SHORE;
        int left = x & ~15, top = z & ~15;
        double reach = Math.clamp(rp.lakeShoreReach, 1.0, 16.0);
        int hash = (x >> 4) * 0x9e3779b9 + (z >> 4) * 0x85ebca6b;
        ShorePatch patch = shorePatches[hash >>> 26];
        synchronized (patch) {
            if (patch.x != left || patch.z != top || patch.reach != reach) {
                int halo = (int) reach;
                if (left < Integer.MIN_VALUE + halo || top < Integer.MIN_VALUE + halo
                        || left > Integer.MAX_VALUE - 15 - halo || top > Integer.MAX_VALUE - 15 - halo
                        || !localShore(r, left - halo, top - halo, tile) || !localShore(r, left + 15 + halo, top + 15 + halo, tile)) {
                    return SCALAR_SHORE;
                }
                patch.reach = 0;
                fillShore(r, patch, left, top, halo, reach, tile);
                patch.x = left;
                patch.z = top;
                patch.reach = reach;
            }
            return patch.nearest[(z & 15) * 16 + (x & 15)];
        }
    }

    private static void fillShore(FluvialReader r, ShorePatch patch, int left, int top, int halo, double reach, StoredForm.Tile tile) {
        int span = 16 + 2 * halo;
        for (int row = 0; row < span; row++) {
            long wet = 0;
            for (int col = 0; col < span; col++) {
                if (lakeAt(r, left - halo + col, top - halo + row, tile) >= 0) wet |= 1L << col;
            }
            patch.wet[row] = wet;
        }
        java.util.Arrays.fill(patch.nearest, -1);
        for (int row = 0; row < 16; row++) {
            int remaining = 0xffff;
            // Match 16 searches at once, in the original distance, z, x
            // order. Never replace an earlier hit, even for a higher lake.
            for (int k = 0; remaining != 0 && k < OFFSET_D.length && OFFSET_D[k] <= reach; k++) {
                int hit = remaining & (int) (patch.wet[row + halo + OFFSET_Z[k]] >>> (halo + OFFSET_X[k]));
                remaining ^= hit;
                for (; hit != 0; hit &= hit - 1) {
                    int col = Integer.numberOfTrailingZeros(hit);
                    int lake = lakeAt(r, left + col + OFFSET_X[k], top + row + OFFSET_Z[k], tile);
                    patch.nearest[16 * row + col] = (lake << 10) | k;
                }
            }
        }
    }

    // Use the same wetted columns as the lower shore constraint. A lake at
    // another elevation never gets to cut through the closest shore.
    static double shoreCut(FluvialReader r, int x, int z, double surface, StoredForm.Tile t) {
        ChannelVectors v = r.v;
        ReadParameters rp = r.rp;
        int first = nearestShore(r, x, z, t);
        if (first == -1) return 0;
        int from = first == SCALAR_SHORE ? 0 : first & OFFSET_MASK;
        for (int k = from; k < OFFSET_D.length && OFFSET_D[k] <= rp.lakeShoreReach; k++) {
            int id = first == SCALAR_SHORE ? lakeAt(r, x + OFFSET_X[k], z + OFFSET_Z[k], t) : first >>> 10;
            if (id < 0) continue;
            return DryBankCut.contact(surface, v.lakeLevel[id] + rp.freeboard,
                OFFSET_D[k] - 1, rp.lakeShoreReach, rp.sideWallSlope);
        }
        return 0;
    }

    /**
     * Lake shore floor of a dry block lower than maxLevel: the highest level of a wetted lake 4-neighbour; without one, the
     * level of the nearest wetted lake cell within lakeShoreReach less lakeShoreFall per block beyond the first; else none.
     * Sets out.lake to the lake that gives the floor.
     */
    static double shoreFloor(FluvialReader r, int x, int z, double hgt, double maxLevel, StoredForm.Tile t, BlockSample out) {
        ChannelVectors v = r.v;
        ReadParameters rp = r.rp;
        int first = nearestShore(r, x, z, t);
        if (first == -1) return Double.NEGATIVE_INFINITY;
        int from = first == SCALAR_SHORE ? 0 : first & OFFSET_MASK;
        double best = Double.NEGATIVE_INFINITY;
        int lake = -1;
        for (int k = from; k < 4; k++) {
            int id = first >= 0 && k == from ? first >>> 10 : lakeAt(r, x + OFFSET_X[k], z + OFFSET_Z[k], t);
            if (id >= 0 && v.lakeLevel[id] > best) {
                best = v.lakeLevel[id];
                lake = id;
            }
        }
        if (lake < 0) {
            for (int k = Math.max(4, from); k < OFFSET_D.length && OFFSET_D[k] <= rp.lakeShoreReach; k++) {
                double drop = rp.lakeShoreFall * (OFFSET_D[k] - 1.0);
                if (maxLevel - drop <= hgt) break;
                int id = first >= 0 && k == from ? first >>> 10 : lakeAt(r, x + OFFSET_X[k], z + OFFSET_Z[k], t);
                if (id >= 0) {
                    best = v.lakeLevel[id] - drop;
                    lake = id;
                    break;
                }
            }
        }
        if (lake >= 0) out.lake = lake;
        return best;
    }

    /**
     * Approximate distance to a lake: the distance to the nearest lake node within nodes floor(u) - 2 .. floor(u) + 3 less half
     * a spacing (the lake edge lies about half a spacing beyond its outer nodes), capped at waterSearch. Lakes beyond that
     * window are at least 1.5 spacings away and are not seen.
     */
    static double lakeDistance(FluvialReader r, StoredForm.Tile t, double u, double v0, int iu, int iv, int ox, int oz) {
        StoredForm.Header h = r.h;
        ReadParameters rp = r.rp;
        if (t.lake == null) return rp.waterSearch;
        double best = Double.POSITIVE_INFINITY;
        for (int j = iv - 2; j <= iv + 3; j++) {
            for (int i = iu - 2; i <= iu + 3; i++) {
                int e = (j - oz) * StoredForm.EDGE + (i - ox);
                if ((t.flags[e] & StoredForm.LAKE) == 0) continue;
                double d = (i - u) * (i - u) + (j - v0) * (j - v0);
                if (d < best) best = d;
            }
        }
        if (best == Double.POSITIVE_INFINITY) return rp.waterSearch;
        return Math.min(rp.waterSearch, Math.max(0.0, (Math.sqrt(best) - 0.5) * h.spacing));
    }

    /**
     * Revision 5c, the lake strip. True when a channel wets block (x, z) or a block within lakeStrip of it at a level more
     * than LAKE_STRIP_DROP below {@code level}: the lake cell is then not drawn as lake.
     */
    static boolean lowerChannelNear(FluvialReader r, int x, int z, double level, BlockSample out) {
        ReadParameters rp = r.rp;
        if (!channelBandNear(r, x, z)) return false;
        double limit = level - FluvialReader.LAKE_STRIP_DROP;
        double own = ChannelBanks.channelWater(r, x, z, out, true);
        if (own > Double.NEGATIVE_INFINITY && own < limit) return true;
        for (int k = 0; k < OFFSET_D.length && OFFSET_D[k] <= rp.lakeStrip; k++) {
            double wl = ChannelBanks.channelWater(r, x + OFFSET_X[k], z + OFFSET_Z[k], out, true);
            if (wl > Double.NEGATIVE_INFINITY && wl < limit) return true;
        }
        return false;
    }

    /**
     * The lake still owns its level and mask. Where an admitted same-level inlet overlaps that lake, its
     * existing wetted profile can lower the lake bed. The end cap fades within the original band.
     */
    static double sameLakeInletBed(FluvialReader r, int x, int z, int lake, double level, double bed, StoredForm.Tile tile) {
        ChannelVectors v = r.v;
        ReadParameters rp = r.rp;
        double[] arcAt = r.arcAt;
        int[] streamAt = r.streamAt;
        int cx = (int) Math.floor((x - v.indexOriginX) / ChannelVectors.INDEX_CELL);
        int cz = (int) Math.floor((z - v.indexOriginZ) / ChannelVectors.INDEX_CELL);
        if (cx < 0 || cz < 0 || cx >= v.cellsX || cz >= v.cellsZ) return bed;
        int cell = cz * v.cellsX + cx;
        for (int k = v.cellStart[cell]; k < v.cellStart[cell + 1]; k++) {
            int q = v.cellSegment[k];
            int stream = streamAt[q];
            if (v.end[stream] != ChannelVectors.END_LAKE || v.receiving[stream] >= 0
                    || (v.kind != null && v.kind[stream] != ChannelVectors.KIND_ACTIVE)
                    || v.water[q] != level || v.water[q + 1] != level) continue;
            int last = v.start[stream + 1] - 1;
            double rx = (double) x - v.x[last], rz = (double) z - v.z[last];
            double reach = Math.max(v.width[last], 2.0 * rp.minHalfWidth);
            if (v.water[last] != level || !rp.c4Hydraulics && rx * rx + rz * rz > reach * reach) continue;
            double t = ChannelBanks.parameterOn(r.v, q, x, z);
            if (rp.c4Hydraulics && arcAt[last] - (arcAt[q] + t * (arcAt[q + 1] - arcAt[q])) > 48.0 + reach) continue;
            double dx = v.x[q] + t * (v.x[q + 1] - v.x[q]) - x;
            double dz = v.z[q] + t * (v.z[q + 1] - v.z[q]) - z;
            double width = v.width[q] + t * (v.width[q + 1] - v.width[q]);
            double half = Math.max(rp.minHalfWidth, 0.5 * width);
            double r2 = (dx * dx + dz * dz) / (half * half);
            if (r2 >= 1.0 || r.effectiveLevel(q, t) != level
                    || lakeAt(r, Math.round(v.x[last]), Math.round(v.z[last]), tile) != lake) continue;
            double depth = v.depth[q] + t * (v.depth[q + 1] - v.depth[q]);
            double edge = Math.min(rp.edgeDepth, depth);
            bed = Math.min(bed, level - (edge + (depth - edge) * (1.0 - r2 * r2)));
        }
        return bed;
    }

    /** A lower channel may be indexed only in a cell reached by a neighbouring strip sample. */
    private static boolean channelBandNear(FluvialReader r, int x, int z) {
        ChannelVectors v = r.v;
        ReadParameters rp = r.rp;
        boolean[] dryAt = r.dryAt;
        double dx = x - v.indexOriginX;
        double dz = z - v.indexOriginZ;
        double strip = rp.lakeStrip;
        int cell = ChannelVectors.INDEX_CELL;
        int minX = Math.max(0, (int) Math.floor((dx - strip) / cell));
        int maxX = Math.min(v.cellsX - 1, (int) Math.floor((dx + strip) / cell));
        int minZ = Math.max(0, (int) Math.floor((dz - strip) / cell));
        int maxZ = Math.min(v.cellsZ - 1, (int) Math.floor((dz + strip) / cell));
        for (int cz = minZ; cz <= maxZ; cz++) {
            for (int cx = minX; cx <= maxX; cx++) {
                int c = cz * v.cellsX + cx;
                for (int k = v.cellStart[c], e = v.cellStart[c + 1]; k < e; k++) {
                    int q = v.cellSegment[k];
                    if (dryAt != null && dryAt[q]) continue;
                    double x0 = v.x[q];
                    double z0 = v.z[q];
                    double ex = v.x[q + 1] - x0;
                    double ez = v.z[q + 1] - z0;
                    double len2 = ex * ex + ez * ez;
                    double t = len2 > 0.0 ? Math.max(0.0, Math.min(1.0, ((x - x0) * ex + (z - z0) * ez) / len2)) : 0.0;
                    double px = x0 + t * ex - x;
                    double pz = z0 + t * ez - z;
                    double halfWidth = Math.max(0.5 * Math.max(v.width[q], v.width[q + 1]), rp.minHalfWidth);
                    if (Math.sqrt(px * px + pz * pz) - halfWidth < strip + 1.0) return true;
                }
            }
        }
        return false;
    }
}
