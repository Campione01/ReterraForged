package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import static raccoonman.reterraforged.world.worldgen.hydrology.v2.LakeBasin.SIDE;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.FluvialReader.OFFSET_D;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.FluvialReader.OFFSET_X;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.FluvialReader.OFFSET_Z;

/** The lakes of the stored raster as one block column sees them: its own water, the shore around it and the distance. */
final class LakeColumns {
    private LakeColumns() {}

    /**
     * Lake of a wetted lake cell at the fractions (fu, fv) of the lattice cell whose first node is e00, or -1. The lake is that of the nearest lake corner of the
     * cell (first in row order on ties). The cell is wet below the zero crossing of the four shore heights.
     */
    static int lakeWet(FluvialReader r, StoredForm.Tile t, int e00, double fu, double fv) {
        return lakeWet(r.v, t, e00, fu, fv, r.rp.floorShore);
    }

    private static int lakeWet(ChannelVectors v, StoredForm.Tile t, int e00, double fu, double fv, boolean floorShore) {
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
        double g00 = ShoreCurve.corner(t, e00, best, level, floorShore);
        double g10 = ShoreCurve.corner(t, e00 + 1, best, level, floorShore);
        double g01 = ShoreCurve.corner(t, e00 + StoredForm.EDGE, best, level, floorShore);
        double g11 = ShoreCurve.corner(t, e00 + StoredForm.EDGE + 1, best, level, floorShore);
        return wet(g00, g10, g01, g11, fu, fv) ? best : -1;
    }

    private static boolean wet(double a, double b, double c, double d, double u, double v) {
        return (a * (1.0 - u) + b * u) * (1.0 - v) + (c * (1.0 - u) + d * u) * v < 0;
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
        return lakeAt(r.h, r.v, r.tiles, r.invSpacing, x, z, hint);
    }

    static int lakeAt(StoredForm.Header h, ChannelVectors v, TileSource tiles, double invSpacing, int x, int z, StoredForm.Tile hint) {
        double u = (x - h.originX) * invSpacing;
        double v0 = (z - h.originZ) * invSpacing;
        int iu = (int) Math.floor(u);
        int iv = (int) Math.floor(v0);
        if (iu < 0 || iv < 0 || iu >= h.width || iv >= h.height) return -1;
        int tx = iu / StoredForm.TILE;
        int tz = iv / StoredForm.TILE;
        StoredForm.Tile t = hint != null && hint.tx == tx && hint.tz == tz ? hint : tiles.tile(tx, tz);
        if (t == null) return -1;
        int ox = tx * StoredForm.TILE - StoredForm.APRON_LO;
        int oz = tz * StoredForm.TILE - StoredForm.APRON_LO;
        int nearest = ((int) Math.floor(v0 + 0.5) - oz) * StoredForm.EDGE + ((int) Math.floor(u + 0.5) - ox);
        if ((t.flags[nearest] & StoredForm.OWNED) == 0) return -1;
        return lakeWet(v, t, (iv - oz) * StoredForm.EDGE + (iu - ox), u - iu, v0 - iv, h.read.floorShore);
    }

    private static final int SCALAR_SHORE = -2;

    // The placement pass has the last word on a dry survey row. Fit the
    // exposed edge to it now, before the distance to shore sets the bed.
    static void dryBank(LakeBasin b, BlockFacts facts) {
        if (facts.columns.isEmpty() || facts.columns instanceof BlockPages pages
                && !pages.anyInBox(b.left, b.top, b.left + SIDE - 1, b.top + SIDE - 1)) return;
        for (int z = 3; z < SIDE - 3; z++) {
            for (int x = 3; x < SIDE - 3; x++) {
                int p = z * SIDE + x;
                if (b.lake[p] == 0 && !b.leads(p)) continue;
                var row = facts.column(b.left + x, b.top + z);
                if (row != null && row.overridesPlacement() && row.wet() == Round6Contracts.WetKind.DRY) b.bank(p);
            }
        }
    }

    // Where the whole support is water or land there is no shore to displace.
    // The falloff uses the same upper slope as the ground-controlled crossing.
    static double flatShore(FluvialReader r, StoredForm.Tile hint, int x, int z) {
        int i = (int) Math.floor((x - r.h.originX) * r.invSpacing);
        int j = (int) Math.floor((z - r.h.originZ) * r.invSpacing);
        if (i < 0 || j < 0 || i >= r.h.width || j >= r.h.height) return 0;
        int tx = i / StoredForm.TILE, tz = j / StoredForm.TILE;
        var tile = hint.tx == tx && hint.tz == tz ? hint : r.tiles.tile(tx, tz);
        if (tile == null || tile.lake == null) return 0;
        int first = (j % StoredForm.TILE + StoredForm.APRON_LO - 1) * StoredForm.EDGE + i % StoredForm.TILE + StoredForm.APRON_LO - 1;
        int id = 0;
        double rim = Double.NEGATIVE_INFINITY;
        for (int b = 0; b < 4; b++) {
            int row = first + b * StoredForm.EDGE;
            for (int a = row; a < row + 4; a++) {
                int lake = tile.lake[a];
                if (lake == 0) rim = Math.max(rim, tile.zFinal[a] * StoredForm.Z_QUANTUM);
                else if (id == 0) id = lake;
                else if (lake != id) return 0;
            }
        }
        if (id == 0 || !Double.isFinite(rim)) return 0;
        double slope = (rim - r.v.lakeLevel[id - 1]) * r.invSpacing;
        return contourShare(r, id - 1) * Planform.smooth((0.28 - slope) / 0.20);
    }

    static double contourShare(FluvialReader r, int lake) {
        double span = Math.sqrt(r.v.lakeNodes[lake]) * r.h.spacing;
        return Planform.smooth((span - LakeMargin.POND) / 192);
    }

    static boolean steep(FluvialReader r, int x, int z, StoredForm.Tile hint, int lake) {
        int i = (int) Math.floor((x - r.h.originX) * r.invSpacing);
        int j = (int) Math.floor((z - r.h.originZ) * r.invSpacing);
        if (i < 0 || j < 0 || i >= r.h.width || j >= r.h.height) return true;
        int tx = i / StoredForm.TILE, tz = j / StoredForm.TILE;
        var t = hint.tx == tx && hint.tz == tz ? hint : r.tiles.tile(tx, tz);
        if (t == null || t.lake == null) return true;
        int at = (j % StoredForm.TILE + StoredForm.APRON_LO) * StoredForm.EDGE + i % StoredForm.TILE + StoredForm.APRON_LO;
        double level = r.v.lakeLevel[lake];
        for (int k = 0; k < 4; k++) {
            int e = at + (k & 1) + (k >> 1) * StoredForm.EDGE;
            if (t.lake[e] != 0 && t.lake[e] != lake + 1) return true;
            if (ShoreCurve.corner(t, e, lake, level, r.rp.floorShore) >= 0.28 * r.h.spacing) return true;
        }
        return false;
    }
    private static final int OFFSET_MASK = 1023;

    // At a seam even a speculative probe past the first hit could decode
    // a damaged tile. Batch only if the entire halo belongs to the hint.
    private static boolean contains(StoredForm.Header h, int i, int j, StoredForm.Tile tile) {
        return i >= 0 && j >= 0 && i < h.width && j < h.height
            && i / StoredForm.TILE == tile.tx && j / StoredForm.TILE == tile.tz;
    }

    private static boolean localShore(FluvialReader r, int x, int z, StoredForm.Tile tile) {
        return contains(r.h, (int) Math.floor((x - r.h.originX) * r.invSpacing),
            (int) Math.floor((z - r.h.originZ) * r.invSpacing), tile);
    }

    private static int nearestShore(FluvialReader r, int x, int z, StoredForm.Tile tile, BlockSample out) {
        ReadParameters rp = r.rp;
        ShorePatch[] shorePatches = r.shorePatches;
        double reach = Math.clamp(rp.lakeShoreReach, 1.0, 16.0);
        if (shorePatches == null) return localSearch(r, tile, x, z, reach);
        int left = x & ~15, top = z & ~15;
        int hash = (x >> 4) * 0x9e3779b9 + (z >> 4) * 0x85ebca6b;
        ShorePatch patch = shorePatches[(hash >>> 26) & (shorePatches.length - 1)];
        synchronized (patch) {
            if (patch.x != left || patch.z != top || patch.reach != reach) {
                int halo = (int) reach;
                if (left < Integer.MIN_VALUE + halo || top < Integer.MIN_VALUE + halo
                        || left > Integer.MAX_VALUE - 15 - halo || top > Integer.MAX_VALUE - 15 - halo
                        || !localShore(r, left - halo, top - halo, tile) || !localShore(r, left + 15 + halo, top + 15 + halo, tile)) {
                    return SCALAR_SHORE;
                }
                patch.reach = 0;
                fillShore(r, patch, left, top, halo, reach, tile, out);
                patch.x = left;
                patch.z = top;
                patch.reach = reach;
            }
            return patch.nearest[(z & 15) * 16 + (x & 15)];
        }
    }

    // A route fitter owns the raster but has no chunk cache. Visit the few
    // lattice cells in the search box once, dropping dry cells as a whole.
    // Each wet cell can improve only on the earliest offset already found.
    private static int localSearch(FluvialReader r, StoredForm.Tile t, int x, int z, double reach) {
        int d = (int) reach;
        if (x < Integer.MIN_VALUE + d || z < Integer.MIN_VALUE + d || x > Integer.MAX_VALUE - d || z > Integer.MAX_VALUE - d) {
            return SCALAR_SHORE;
        }
        double inv = r.invSpacing;
        int x0 = (int) Math.floor((x - d - r.h.originX) * inv), x1 = (int) Math.floor((x + d - r.h.originX) * inv);
        int z0 = (int) Math.floor((z - d - r.h.originZ) * inv), z1 = (int) Math.floor((z + d - r.h.originZ) * inv);
        if (!contains(r.h, x0, z0, t) || !contains(r.h, x1, z1, t)) return SCALAR_SHORE;
        if (t.lake == null) return -1;
        // For a finer grid it costs less to walk the offsets only once.
        if (x1 - x0 > 2 || z1 - z0 > 2) return SCALAR_SHORE;
        int ox = t.tx * StoredForm.TILE - StoredForm.APRON_LO;
        int oz = t.tz * StoredForm.TILE - StoredForm.APRON_LO;
        int best = OFFSET_D.length, answer = -1;
        for (int j = z0; j <= z1; j++) {
            for (int i = x0; i <= x1; i++) {
                int e = (j - oz) * StoredForm.EDGE + i - ox;
                int id = 0;
                for (int c = 0; c < 4; c++) {
                    int p = e + (c & 1) + (c >> 1) * StoredForm.EDGE;
                    if ((t.flags[p] & StoredForm.LAKE) == 0 || t.lake[p] == 0) continue;
                    // With two lakes the closest corner can change inside this cell.
                    if (id != 0 && t.lake[p] != id) return SCALAR_SHORE;
                    id = t.lake[p];
                }
                if (id == 0) continue;
                int lake = id - 1;
                double level = r.v.lakeLevel[lake];
                if (Double.isNaN(level)) continue;
                boolean floor = r.h.read.floorShore;
                double a = ShoreCurve.corner(t, e, lake, level, floor);
                double b = ShoreCurve.corner(t, e + 1, lake, level, floor);
                double c = ShoreCurve.corner(t, e + StoredForm.EDGE, lake, level, floor);
                double f = ShoreCurve.corner(t, e + StoredForm.EDGE + 1, lake, level, floor);
                if (a >= 0 && b >= 0 && c >= 0 && f >= 0) continue;
                for (int k = 0; k < best && OFFSET_D[k] <= reach; k++) {
                    double u = (x + OFFSET_X[k] - r.h.originX) * inv;
                    if (u < i || u >= i + 1) continue;
                    double v = (z + OFFSET_Z[k] - r.h.originZ) * inv;
                    if (v < j || v >= j + 1) continue;
                    if (!wet(a, b, c, f, u - i, v - j)) continue;
                    int nearest = ((int) Math.floor(v + 0.5) - oz) * StoredForm.EDGE + (int) Math.floor(u + 0.5) - ox;
                    if ((t.flags[nearest] & StoredForm.OWNED) == 0) continue;
                    answer = (lake << 10) | k;
                    best = k;
                    if (best == 0) return answer;
                    break;
                }
            }
        }
        return answer;
    }

    private static void fillShore(FluvialReader r, ShorePatch patch, int left, int top, int halo, double reach, StoredForm.Tile tile,
                                  BlockSample out) {
        int span = 16 + 2 * halo;
        LakeBasin.Surface basin = r.rp.lakeEnds ? LakeBasin.raster(r, left, top, out) : null;
        long any = 0;
        for (int row = 0; row < span; row++) {
            long wet = 0;
            for (int col = 0; col < span; col++) {
                if (shoreLake(r, left - halo + col, top - halo + row, tile, basin) >= 0) wet |= 1L << col;
            }
            patch.wet[row] = wet;
            any |= wet;
        }
        java.util.Arrays.fill(patch.nearest, -1);
        if (any == 0) return;
        for (int row = 0; row < 16; row++) {
            int remaining = 0xffff;
            // Match 16 searches at once, in the original distance, z, x
            // order. Never replace an earlier hit, even for a higher lake.
            for (int k = 0; remaining != 0 && k < OFFSET_D.length && OFFSET_D[k] <= reach; k++) {
                int hit = remaining & (int) (patch.wet[row + halo + OFFSET_Z[k]] >>> (halo + OFFSET_X[k]));
                remaining ^= hit;
                for (; hit != 0; hit &= hit - 1) {
                    int col = Integer.numberOfTrailingZeros(hit);
                    int lake = shoreLake(r, left + col + OFFSET_X[k], top + row + OFFSET_Z[k], tile, basin);
                    patch.nearest[16 * row + col] = (lake << 10) | k;
                }
            }
        }
    }

    private static int shoreLake(FluvialReader r, int x, int z, StoredForm.Tile tile, LakeBasin.Surface basin) {
        if (basin != null) {
            int value = basin.raster[(z - basin.top) * LakeBasin.SIDE + x - basin.left];
            if (value >= 0) return value - 1;
        }
        return lakeAt(r, x, z, tile);
    }

    // Use the same wetted columns as the lower shore constraint. A lake at
    // another elevation never gets to cut through the closest shore.
    static double shoreCut(FluvialReader r, int x, int z, double surface, StoredForm.Tile t) {
        return shoreCut(r, x, z, surface, t, null);
    }

    static double shoreCut(FluvialReader r, int x, int z, double surface, StoredForm.Tile t, BlockSample out) {
        ChannelVectors v = r.v;
        ReadParameters rp = r.rp;
        int first = nearestShore(r, x, z, t, out);
        if (first == -1) return 0;
        int from = first == SCALAR_SHORE ? 0 : first & OFFSET_MASK;
        for (int k = from; k < OFFSET_D.length && OFFSET_D[k] <= rp.lakeShoreReach; k++) {
            int id = first == SCALAR_SHORE ? lakeAt(r, x + OFFSET_X[k], z + OFFSET_Z[k], t) : first >>> 10;
            if (id < 0) continue;
            return DryBankCut.contact(surface, v.lakeLevel[id] + (rp.lakeEnds ? 0.0 : rp.freeboard),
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
        int first = nearestShore(r, x, z, t, out);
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
    static double lakeDistance(FluvialReader r, StoredForm.Tile t, double u, double v0, int iu, int iv, int ox, int oz, BlockSample out) {
        StoredForm.Header h = r.h;
        ReadParameters rp = r.rp;
        if (t.lake == null) return rp.waterSearch;
        int node = -1;
        double best = Double.POSITIVE_INFINITY;
        for (int j = iv - 2; j <= iv + 3; j++) {
            for (int i = iu - 2; i <= iu + 3; i++) {
                int e = (j - oz) * StoredForm.EDGE + (i - ox);
                if ((t.flags[e] & StoredForm.LAKE) == 0) continue;
                double d = (i - u) * (i - u) + (j - v0) * (j - v0);
                if (d < best) {
                    best = d;
                    node = e;
                }
            }
        }
        double gap = node < 0 ? Double.POSITIVE_INFINITY : Math.max(0.0, (Math.sqrt(best) - 0.5) * h.spacing);
        out.benchLake = node < 0 ? -1 : t.lake[node] - 1;
        out.benchLakeGap = gap;
        return Math.min(rp.waterSearch, gap);
    }

    /**
     * Revision 5c, the lake strip. True when a channel wets block (x, z) or a block within lakeStrip of it at a level more
     * than LAKE_STRIP_DROP below {@code level}: the lake cell is then not drawn as lake.
     */
    static boolean lowerChannelNear(FluvialReader r, int x, int z, double level, BlockSample out) {
        ReadParameters rp = r.rp;
        double limit = level - FluvialReader.LAKE_STRIP_DROP;
        if (!channelBandNear(r, x, z, rp.lakeStrip, limit)) return false;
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
        return sameLakeInletBed(r, x, z, lake, level, bed, tile, new BlockSample());
    }

    static double sameLakeInletBed(FluvialReader r, int x, int z, int lake, double level, double bed, StoredForm.Tile tile,
                                   BlockSample scratch) {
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
            if (rp.softWaters && RiverSection.point(v, q)) continue;
            int last = v.start[stream + 1] - 1;
            double rx = (double) x - v.x[last], rz = (double) z - v.z[last];
            double reach = Math.max(v.width[last], 2.0 * rp.minHalfWidth);
            if (v.water[last] != level || !rp.c4Hydraulics && rx * rx + rz * rz > reach * reach) continue;
            double t = ChannelBanks.parameterOn(r.v, q, x, z);
            // A repeated pin must not hide the next chord and extend the upstream cap past it.
            if (rp.lakeEnds && t == 1) {
                int next = q + 1;
                while (rp.softWaters && next < last && v.water[next + 1] == level && RiverSection.point(v, next)) next++;
                if (next < last && ChannelBanks.parameterOn(v, next, x, z) > 0) continue;
            }
            if (rp.c4Hydraulics && arcAt[last] - (arcAt[q] + t * (arcAt[q + 1] - arcAt[q])) > 48.0 + reach) continue;
            double dx = v.x[q] + t * (v.x[q + 1] - v.x[q]) - x;
            double dz = v.z[q] + t * (v.z[q + 1] - v.z[q]) - z;
            double half = RiverSection.halfWidth(RiverSection.width(v, q, t), rp.minHalfWidth);
            double r2 = (dx * dx + dz * dz) / (half * half);
            if (r2 >= 1.0 && (v.table == null || Math.sqrt(dx * dx + dz * dz) - half
                >= RiverSection.recess(r, q, t, x, z, RiverSection.width(v, q, t)))) continue;
            if (RiverSection.landAt(r, q, t, x, z, scratch) || r.effectiveLevel(q, t) != level
                    || lakeAt(r, Math.round(v.x[last]), Math.round(v.z[last]), tile) != lake
                    || LakeEnds.drowned(r, stream)) continue;
            double incoming = r2 >= 1.0 ? level - 1 : RiverSection.bed(r, q, t, level, r2, x, z, scratch);
            bed = Math.min(bed, LakeEnds.arrival(r, q, t, r2, level, incoming, bed, x, z, null));
        }
        return bed;
    }

    /** A lower channel may be indexed only in a cell reached by a neighbouring strip sample. */
    static boolean channelBandNear(FluvialReader r, int x, int z, double strip) {
        return channelBandNear(r, x, z, strip, Double.POSITIVE_INFINITY);
    }

    private static boolean channelBandNear(FluvialReader r, int x, int z, double strip, double limit) {
        ChannelVectors v = r.v;
        ReadParameters rp = r.rp;
        boolean[] dryAt = r.dryAt;
        // The geometric gate and the lower water need not come from the same segment.
        // Every winning chord (including a recess) belongs to one of these cells.
        boolean near = false, lower = false;
        double dx = x - v.indexOriginX;
        double dz = z - v.indexOriginZ;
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
                    if (!lower) lower = r.lowestSectionLevel(q) < limit;
                    if (near) {
                        if (lower) return true;
                        continue;
                    }
                    double x0 = v.x[q];
                    double z0 = v.z[q];
                    double ex = v.x[q + 1] - x0;
                    double ez = v.z[q + 1] - z0;
                    double len2 = ex * ex + ez * ez;
                    double t = len2 > 0.0 ? Math.max(0.0, Math.min(1.0, ((x - x0) * ex + (z - z0) * ez) / len2)) : 0.0;
                    double px = x0 + t * ex - x;
                    double pz = z0 + t * ez - z;
                    double halfWidth = RiverSection.halfWidth(RiverSection.widest(v, q), rp.minHalfWidth);
                    near = Math.sqrt(px * px + pz * pz) - halfWidth < strip + 1.0 + (v.table != null ? 3 : 0);
                    if (near && lower) return true;
                }
            }
        }
        return false;
    }
}
