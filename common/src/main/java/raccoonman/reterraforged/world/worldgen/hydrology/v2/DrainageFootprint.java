package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/** Support on which the two forms can differ in the block reads used by drainage certification. */
final class DrainageFootprint {
    static final int FRAME = 512;
    static final int CELL = 32;
    private static final int MASK_EDGE = FRAME / CELL + 1;
    private static final int RASTER = 1, VECTOR = 2, BAND = 4;
    private static final int DIRECT = 1, FINAL_CHANGED = 2, FINAL_USED = 4, LAKE_CHANGED = 8, LAKE_CORNER = 16;
    private static final int NODE_FLAGS =
        StoredForm.OWNED | StoredForm.LAKE | StoredForm.FLOODPLAIN | StoredForm.FILLED | StoredForm.WALL | StoredForm.OCEAN;
    private static final int SECOND_FLAGS =
        StoredForm.TERRACE_MASK | StoredForm.DEPOSIT | StoredForm.RAISED | StoredForm.WRITE_SUPPORT;
    /** A section of c blocks looks c / 3 + spacing / 2 + 0.5 blocks far for a node that is not admitted: enough for c = 350. */
    private static final int SUPPORT_BLOCKS = 128;

    /** The last cell of each axis contains only the shared edge sample. A null mask covers the entire frame. */
    record Frame(long key, boolean[] affected) {
        boolean includes(int x, int z) {
            return affected == null || affected[(z / CELL) * MASK_EDGE + x / CELL];
        }
    }
    record Selection(List<Frame> frames, int rasterFrames, int vectorFrames, int bandFrames) {}

    /** Independent frame counts for the two packs of one solve. Creeks are drawn after certification. */
    record RiverFrames(int neutralRows, int rows, int oldReach, int starts) {}

    static RiverFrames riverFrames(StoredForm before, StoredForm after, TerraceDrainage.BlockBase base) {
        var grid = Grid.lattice(after.header);
        var marks = new Marks(base, grid.domain(), null);
        var a = before.vectors;
        var b = after.vectors;
        int halo = vectorHalo(before.header.read, after.header.read);
        double freeboard = after.header.read.freeboard;
        markRiverCauses(b, a, halo, freeboard, marks, true);
        if (a.table != b.table || a.tableIndex != b.tableIndex) markRiverCauses(a, b, halo, freeboard, marks, false);
        int edge = StoredForm.EDGE, apron = StoredForm.APRON_LO;
        for (int i = 0; i < after.tiles.length; i++) {
            var old = before.tiles[i];
            var now = after.tiles[i];
            if (old == now || old != null && now != null && old.flags == now.flags) continue;
            int ix = i % after.header.tilesX * StoredForm.TILE, iz = i / after.header.tilesX * StoredForm.TILE;
            for (int z = iz; z < Math.min(iz + StoredForm.TILE, after.header.height); z++) {
                for (int x = ix; x < Math.min(ix + StoredForm.TILE, after.header.width); x++) {
                    int q = (z - iz + apron) * edge + x - ix + apron;
                    int diff = (old == null ? 0 : old.flags[q]) ^ (now == null ? 0 : now.flags[q]);
                    if ((diff & StoredForm.CHANNEL) != 0) marks.add(grid.nodes(x, z, x, z), START, true);
                }
            }
        }
        return new RiverFrames(marks.count(NEUTRAL), marks.count(ROWS), marks.count(REACH), marks.count(START));
    }

    private static final int NEUTRAL = 1, ROWS = 2, REACH = 4, START = 8;

    private static void markRiverCauses(ChannelVectors v, ChannelVectors other, int halo, double freeboard, Marks marks,
                                        boolean formed) {
        var neutral = v.withTable(null);
        byte[] causes = new byte[v.streamCount];
        for (int s = 0; s < causes.length; s++) {
            if (formed && !RiverTable.sameShape(neutral, s, v, s, freeboard)) causes[s] |= NEUTRAL;
            if (s < other.streamCount && !RiverTable.sameShape(v, s, other, s, freeboard)) causes[s] |= ROWS;
            if (v.tableIndex != other.tableIndex && ChannelVectors.oldChannel(true, kind(v, s))) causes[s] |= REACH;
        }
        var grid = Grid.vectors(v);
        for (int c = 0; c + 1 < v.cellStart.length; c++) {
            int cause = 0;
            for (int k = v.cellStart[c]; k < v.cellStart[c + 1]; k++) cause |= causes[v.streamOf(v.cellSegment[k])];
            if (cause == 0) continue;
            int x = c % v.cellsX, z = c / v.cellsX;
            marks.add(grid.cells(x, z, x + 1, z + 1).grow(halo), cause, true);
        }
    }

    private DrainageFootprint() {}

    static Selection select(StoredForm before, StoredForm after, TerraceDrainage.BlockBase base) {
        return select(before, after, base, Set.of(), null);
    }

    static Selection select(StoredForm before, StoredForm after, TerraceDrainage.BlockBase base, Set<Long> finishing,
                            Set<Long> pending) {
        StoredForm.Header a = before.header, b = after.header;
        boolean sameLattice = a.width == b.width && a.height == b.height && same(a.originX, b.originX)
            && same(a.originZ, b.originZ) && same(a.spacing, b.spacing);
        Grid older = Grid.lattice(a);
        Grid newer = sameLattice ? older : Grid.lattice(b);
        var marks = new Marks(base, older.domain().union(newer.domain()), pending);
        if (!sameLattice || !same(a.seaLevel, b.seaLevel) || !sameGeneralRead(a.read, b.read) || a.drainageJoins != b.drainageJoins) {
            // The reference and formed products normally differ only in local shaping and the band controls.
            // If their general read rules differ, every frame intersecting a present tile needs both reads.
            markWholeTiles(before, older, marks);
            markWholeTiles(after, newer, marks);
        } else {
            markRasters(before, after, older, marks);
            markVectors(before, after, marks);
            markBands(before, after, older, marks);
        }
        // Earlier layout repairs participate in paired reads at their exact columns.
        for (long column : finishing) {
            int x = (int) column, z = (int) (column >> 32);
            marks.add(new Box(x, z, x, z), RASTER, false);
        }
        return marks.selection();
    }

    private static boolean sameGeneralRead(ReadParameters a, ReadParameters b) {
        var old = a.asMap();
        var now = b.asMap();
        for (String name : List.of("cliffBands", "layerThickness", "cliffSlope", "talusSlope", "riserWidth", "lakeMinWeight")) {
            old.remove(name);
            now.remove(name);
        }
        if (a.c4Hydraulics) {
            // Index geometry and row shapes are compared with the streams they can affect.
            old.remove("riverTable");
            now.remove("riverTable");
        }
        return old.equals(now);
    }

    private static void markWholeTiles(StoredForm form, Grid grid, Marks marks) {
        for (int i = 0; i < form.tiles.length; i++) {
            if (form.tiles[i] != null) marks.add(grid.tile(form.header, i), RASTER, true);
        }
    }

    private static void markRasters(StoredForm before, StoredForm after, Grid grid, Marks marks) {
        float[] olderLevels = before.vectors.lakeLevel, newerLevels = after.vectors.lakeLevel;
        boolean levelsChanged = !Arrays.equals(olderLevels, newerLevels);
        boolean terraceChanged = before.header.terraceDrainage != after.header.terraceDrainage
            || !same(before.header.read.riserWidth, after.header.read.riserWidth);
        // lakeAt is a separate raster read. Shore floors ask it up to 16 blocks away, and rings ask at distance one.
        int shore = Math.max(1, (int) Math.min(16.0, Math.max(before.header.read.lakeShoreReach, after.header.read.lakeShoreReach)));
        for (int i = 0; i < after.tiles.length; i++) {
            StoredForm.Tile a = before.tiles[i], b = after.tiles[i];
            int ix = i % after.header.tilesX * StoredForm.TILE, iz = i / after.header.tilesX * StoredForm.TILE;
            int sx = Math.min(StoredForm.TILE, after.header.width - ix);
            int sz = Math.min(StoredForm.TILE, after.header.height - iz);
            // Both forms agree on this rule here, it is part of the general read.
            if (after.header.read.confinedTerrainWrites && a != b) markAdmission(a, b, grid, marks, ix, iz, sx, sz);
            if (a == null || b == null) {
                StoredForm.Tile present = a == null ? b : a;
                if (present != null) {
                    Box tile = grid.tile(after.header, i);
                    marks.add(tile, RASTER, false);
                    if (present.lake != null && !tile.empty()) marks.add(tile.grow(shore), RASTER, false);
                }
                continue;
            }
            boolean checkLevels = levelsChanged && (a.lake != null || b.lake != null);
            boolean checkTerraces = terraceChanged && (a.flags2 != null || b.flags2 != null);
            if (!checkLevels && !checkTerraces && sameTile(a, b)) continue;
            markRasterTile(a, b, olderLevels, newerLevels, checkLevels, checkTerraces, shore, grid, marks, ix, iz, sx, sz);
        }
    }

    /** A node that only one form admits changes the depth of sections far outside the cells that take its height. */
    private static void markAdmission(StoredForm.Tile a, StoredForm.Tile b, Grid grid, Marks marks, int ix, int iz, int sx, int sz) {
        for (int z = 0; z < sz; z++) {
            int row = (z + StoredForm.APRON_LO) * StoredForm.EDGE + StoredForm.APRON_LO, start = -1;
            for (int x = 0; x <= sx; x++) {
                boolean changed = x < sx && admitted(a, row + x) != admitted(b, row + x);
                if (changed && start < 0) start = x;
                if (changed || start < 0) continue;
                marks.add(grid.nodes(ix + start, iz + z, ix + x - 1, iz + z).grow(SUPPORT_BLOCKS), RASTER, false);
                start = -1;
            }
        }
    }

    private static boolean admitted(StoredForm.Tile tile, int q) {
        return tile != null && DryBankCut.admitted(tile, q);
    }

    private static boolean sameTile(StoredForm.Tile a, StoredForm.Tile b) {
        return a == b || Arrays.equals(a.dz, b.dz) && Arrays.equals(a.zFinal, b.zFinal) && Arrays.equals(a.flags, b.flags)
            && Arrays.equals(a.flags2, b.flags2) && Arrays.equals(a.lake, b.lake) && Arrays.equals(a.rock, b.rock)
            && Arrays.equals(a.alluvium, b.alluvium) && Arrays.equals(a.landLaid, b.landLaid)
            && Arrays.equals(a.beltCorrection, b.beltCorrection);
    }

    private static void markRasterTile(StoredForm.Tile a, StoredForm.Tile b, float[] olderLevels, float[] newerLevels,
                                       boolean checkLevels, boolean checkTerraces, int shore, Grid grid, Marks marks,
                                       int ix, int iz, int sx, int sz) {
        int edge = StoredForm.EDGE, apron = StoredForm.APRON_LO;
        byte[] changes = new byte[edge * edge];
        for (int q = 0; q < changes.length; q++) {
            int af = a.flags[q], bf = b.flags[q];
            int ag = value(a.flags2, q), bg = value(b.flags2, q);
            int oldLake = value(a.lake, q), newLake = value(b.lake, q);
            boolean lakeLevel = checkLevels && (oldLake > 0 && newLake > 0
                && !same(olderLevels[oldLake - 1], newerLevels[newLake - 1]));
            boolean finalHeight = value(a.zFinal, q) != value(b.zFinal, q);
            boolean terrace = ((ag | bg) & StoredForm.TERRACE_MASK) != 0;
            int bits = 0;
            if (((af ^ bf) & NODE_FLAGS) != 0 || ((ag ^ bg) & SECOND_FLAGS) != 0 || a.dz[q] != b.dz[q]
                || value(a.beltCorrection, q) != value(b.beltCorrection, q) || value(a.rock, q) != value(b.rock, q)
                || value(a.alluvium, q) != value(b.alluvium, q) || !same(value(a.landLaid, q), value(b.landLaid, q))
                || oldLake != newLake || lakeLevel || (checkTerraces && terrace)) bits |= DIRECT;
            if (finalHeight) bits |= FINAL_CHANGED;
            if (((af | bf) & (StoredForm.LAKE | StoredForm.FLOODPLAIN | StoredForm.FILLED)) != 0
                || ((ag | bg) & StoredForm.DEPOSIT) != 0 || terrace) bits |= FINAL_USED;
            if (((af ^ bf) & (StoredForm.OWNED | StoredForm.LAKE | StoredForm.FILLED)) != 0
                || oldLake != newLake || lakeLevel || finalHeight) bits |= LAKE_CHANGED;
            if ((af & StoredForm.LAKE) != 0 && oldLake != 0 || (bf & StoredForm.LAKE) != 0 && newLake != 0) bits |= LAKE_CORNER;
            changes[q] = (byte) bits;

            // lakeDistance has a separate 6 x 6 apron. It is local and reads only the lake flag and array presence.
            boolean oldDistance = a.lake != null && (af & StoredForm.LAKE) != 0;
            boolean newDistance = b.lake != null && (bf & StoredForm.LAKE) != 0;
            if (oldDistance != newDistance) {
                int x = q % edge - apron, z = q / edge - apron;
                int x0 = Math.max(0, x - 3), x1 = Math.min(sx, x + 3);
                int z0 = Math.max(0, z - 3), z1 = Math.min(sz, z + 3);
                if (x0 < x1 && z0 < z1) marks.add(grid.cells(ix + x0, iz + z0, ix + x1, iz + z1), RASTER, false);
            }
        }
        byte[] support = StoredForm.supportOr(changes);
        for (int z = 0; z < sz; z++) {
            int start = 0, halo = -1;
            for (int x = 0; x <= sx; x++) {
                int next = -1;
                if (x < sx) {
                    int q = (z + apron) * edge + x + apron;
                    if (ownedCorner(a, q) || ownedCorner(b, q)) {
                        if ((corners(changes, q) & (LAKE_CHANGED | LAKE_CORNER)) == (LAKE_CHANGED | LAKE_CORNER)) next = shore;
                        else {
                            int bits = support[q - edge - 1];
                            if ((bits & DIRECT) != 0 || (bits & (FINAL_CHANGED | FINAL_USED)) == (FINAL_CHANGED | FINAL_USED)) next = 0;
                        }
                    }
                }
                if (next == halo) continue;
                if (halo >= 0) {
                    Box changed = grid.cells(ix + start, iz + z, ix + x, iz + z + 1);
                    if (!changed.empty()) marks.add(changed.grow(halo), RASTER, false);
                }
                start = x;
                halo = next;
            }
        }
    }

    private static int value(byte[] array, int q) {
        return array == null ? 0 : array[q];
    }

    private static int value(short[] array, int q) {
        return array == null ? 0 : array[q];
    }

    private static float value(float[] array, int q) {
        return array == null ? 0f : array[q];
    }

    private static int corners(byte[] values, int q) {
        int edge = StoredForm.EDGE;
        return values[q] | values[q + 1] | values[q + edge] | values[q + edge + 1];
    }

    private static boolean ownedCorner(StoredForm.Tile tile, int q) {
        return (corners(tile.flags, q) & StoredForm.OWNED) != 0;
    }

    private static int vectorHalo(ReadParameters ar, ReadParameters br) {
        // lowerChannelNear reads the neighbours' own vector cells. A crowded channel ring does the same at distance one.
        return Math.max(ar.sideReach > 0.0 || br.sideReach > 0.0 ? 1 : 0, (int) Math.max(ar.lakeStrip, br.lakeStrip));
    }

    private static void markVectors(StoredForm before, StoredForm after, Marks marks) {
        ChannelVectors a = before.vectors, b = after.vectors;
        if (a == b) return;
        ReadParameters ar = before.header.read, br = after.header.read;
        int halo = vectorHalo(ar, br);
        if (a.cellsX != b.cellsX || a.cellsZ != b.cellsZ || !same(a.indexOriginX, b.indexOriginX) || !same(a.indexOriginZ, b.indexOriginZ)) {
            markOccupiedCells(a, halo, marks);
            markOccupiedCells(b, halo, marks);
            return;
        }
        Grid grid = Grid.vectors(a);
        var profilePairs = new HashMap<Long, Boolean>();
        for (int c = 0; c + 1 < a.cellStart.length; c++) {
            if (sameCell(a, b, c, profilePairs, br.freeboard)) continue;
            markVectorCell(grid, a, c, halo, marks);
        }
    }

    private static void markOccupiedCells(ChannelVectors v, int halo, Marks marks) {
        Grid grid = Grid.vectors(v);
        for (int c = 0; c + 1 < v.cellStart.length; c++) {
            if (v.cellStart[c] != v.cellStart[c + 1]) markVectorCell(grid, v, c, halo, marks);
        }
    }

    private static void markVectorCell(Grid grid, ChannelVectors v, int c, int halo, Marks marks) {
        int x = c % v.cellsX, z = c / v.cellsX;
        Box cell = grid.cells(x, z, x + 1, z + 1);
        if (!cell.empty()) marks.add(cell.grow(halo), VECTOR, false);
    }

    private static boolean sameCell(ChannelVectors a, ChannelVectors b, int c, Map<Long, Boolean> profilePairs, double freeboard) {
        int old = a.cellStart[c], now = b.cellStart[c], length = a.cellStart[c + 1] - old;
        if (length != b.cellStart[c + 1] - now) return false;
        int lastA = -1, lastB = -1;
        for (int i = 0; i < length; i++) {
            int aq = a.cellSegment[old + i], bq = b.cellSegment[now + i];
            int as = a.streamOf(aq), bs = b.streamOf(bq);
            // Even identical cell lists can cover different tapers at a relict shore.
            if (a.tableIndex != b.tableIndex && ChannelVectors.oldChannel(true, kind(a, as))) return false;
            if ((as != lastA) != (bs != lastB) || kind(a, as) != kind(b, bs) || a.isDry(as) != b.isDry(bs)
                || aq - a.start[as] != bq - b.start[bs] || !sameEndpoint(a, b, aq, bq) || !sameEndpoint(a, b, aq + 1, bq + 1)) return false;
            if (as != lastA && !profilePairs.computeIfAbsent(key(as, bs),
                k -> (a.isDry(as) || sameProfile(a, b, as, bs)) && RiverTable.sameShape(a, as, b, bs, freeboard))) return false;
            lastA = as;
            lastB = bs;
        }
        return true;
    }

    private static boolean sameEndpoint(ChannelVectors a, ChannelVectors b, int aq, int bq) {
        return same(a.x[aq], b.x[bq]) && same(a.z[aq], b.z[bq]) && same(a.depth[aq], b.depth[bq])
            && same(a.width[aq], b.width[bq]) && same(a.water[aq], b.water[bq]) && same(shoulder(a, aq), shoulder(b, bq));
    }

    /** Arc, bend bounds and side integrals can depend on vertices outside the current cell. */
    private static boolean sameProfile(ChannelVectors a, ChannelVectors b, int as, int bs) {
        int a0 = a.start[as], a1 = a.start[as + 1], b0 = b.start[bs], b1 = b.start[bs + 1];
        return Arrays.equals(a.x, a0, a1, b.x, b0, b1) && Arrays.equals(a.z, a0, a1, b.z, b0, b1)
            && Arrays.equals(a.width, a0, a1, b.width, b0, b1) && Arrays.equals(a.water, a0, a1, b.water, b0, b1);
    }

    private static float shoulder(ChannelVectors v, int q) {
        return v.shoulder == null ? Float.NaN : v.shoulder[q];
    }

    private static byte kind(ChannelVectors v, int stream) {
        return v.kind == null ? ChannelVectors.KIND_ACTIVE : v.kind[stream];
    }

    private static void markBands(StoredForm before, StoredForm after, Grid grid, Marks marks) {
        ReadParameters a = before.header.read, b = after.header.read;
        // A section fixes the height of a wall before its bands are read. They only choose its material.
        boolean amount = !same(a.cliffBands, b.cliffBands)
            && !(a.cut(before.vectors) == DryBankCut.SECTION && b.cut(after.vectors) == DryBankCut.SECTION);
        boolean slopes = !same(a.cliffSlope, b.cliffSlope) || !same(a.talusSlope, b.talusSlope);
        boolean layers = !same(a.layerThickness, b.layerThickness);
        boolean gorge = slopes || layers;
        if (!amount && !gorge) return;
        markBandSide(before, grid, marks, a.cliffBands > 0.0, gorge);
        markBandSide(after, grid, marks, b.cliffBands > 0.0, gorge);
    }

    private static void markBandSide(StoredForm form, Grid lattice, Marks marks, boolean ordinary, boolean gorge) {
        ReadParameters read = form.header.read;
        ChannelVectors v = form.vectors;
        if (!(read.sideReach > 0.0) || !ordinary && (!gorge || v.shoulder == null)) return;
        Grid grid = Grid.vectors(v);
        Box domain = lattice.domain();
        for (int c = 0; c + 1 < v.cellStart.length; c++) {
            if (v.cellStart[c] == v.cellStart[c + 1]) continue;
            int x = c % v.cellsX, z = c / v.cellsX;
            Box cell = grid.cells(x, z, x + 1, z + 1).intersect(domain);
            if (cell.empty()) continue;
            for (int k = v.cellStart[c]; k < v.cellStart[c + 1]; k++) {
                int q = v.cellSegment[k];
                boolean entrenched = Float.isFinite(shoulder(v, q)) && Float.isFinite(shoulder(v, q + 1));
                if ((entrenched ? !gorge : !ordinary) || v.isDry(v.streamOf(q))) continue;
                double widest = Math.max(v.width[q], RiverSection.width(v, q, 1.0));
                // segmentSide is reached only inside the streamSide cap. Keep the index's one-block rounding guard.
                double radius = RiverSection.halfWidth(widest, read.minHalfWidth) + RiverSection.bankZone(read, widest) + read.sideReach + 1.0;
                if (near(v, q, cell, radius) && hasBandSupport(form, lattice, cell, q, radius, !entrenched)) {
                    marks.add(cell, BAND, false);
                    break;
                }
            }
        }
    }

    private static boolean near(ChannelVectors v, int q, Box box, double radius) {
        return FluvialReader.segmentToBox(v.x[q], v.z[q], v.x[q + 1], v.z[q + 1], box.x0, box.z0, box.x1, box.z1) <= radius;
    }

    private static boolean hasBandSupport(StoredForm form, Grid lattice, Box cell, int segment, double radius, boolean needRock) {
        StoredForm.Header h = form.header;
        double inv = 1.0 / h.spacing;
        int x0 = (int) Math.floor((cell.x0 - h.originX) * inv), x1 = (int) Math.floor((cell.x1 - h.originX) * inv);
        int z0 = (int) Math.floor((cell.z0 - h.originZ) * inv), z1 = (int) Math.floor((cell.z1 - h.originZ) * inv);
        int tileSize = StoredForm.TILE, edge = StoredForm.EDGE, apron = StoredForm.APRON_LO;
        for (int tz = z0 / tileSize; tz <= z1 / tileSize; tz++) {
            int oz = tz * tileSize;
            for (int tx = x0 / tileSize; tx <= x1 / tileSize; tx++) {
                int ox = tx * tileSize;
                StoredForm.Tile tile = form.tiles[tz * h.tilesX + tx];
                if (tile == null || needRock && tile.rock == null) continue;
                for (int z = Math.max(z0, oz); z <= Math.min(z1, oz + tileSize - 1); z++) {
                    for (int x = Math.max(x0, ox); x <= Math.min(x1, ox + tileSize - 1); x++) {
                        int q = (z - oz + apron) * edge + x - ox + apron;
                        if (!ownedCorner(tile, q) || needRock && !rockSupport(tile.rock, q - edge - 1)) continue;
                        Box support = lattice.cells(x, z, x + 1, z + 1).intersect(cell);
                        if (!support.empty() && near(form.vectors, segment, support, radius)) return true;
                    }
                }
            }
        }
        return false;
    }

    private static boolean rockSupport(byte[] rock, int first) {
        for (int z = 0; z < 4; z++) {
            int row = first + z * StoredForm.EDGE;
            if ((rock[row] | rock[row + 1] | rock[row + 2] | rock[row + 3]) != 0) return true;
        }
        return false;
    }

    private static boolean same(float a, float b) {
        return Float.floatToIntBits(a) == Float.floatToIntBits(b);
    }

    private static boolean same(double a, double b) {
        return Double.doubleToLongBits(a) == Double.doubleToLongBits(b);
    }

    private static long key(int tx, int tz) {
        return ((long) tz << 32) | (tx & 0xffffffffL);
    }

    /** Inclusive world block bounds. */
    private record Box(long x0, long z0, long x1, long z1) {
        boolean empty() { return x0 > x1 || z0 > z1; }

        Box grow(int pad) { return new Box(x0 - pad, z0 - pad, x1 + pad, z1 + pad); }

        Box intersect(Box other) {
            return new Box(Math.max(x0, other.x0), Math.max(z0, other.z0), Math.min(x1, other.x1), Math.min(z1, other.z1));
        }

        Box union(Box other) {
            return new Box(Math.min(x0, other.x0), Math.min(z0, other.z0), Math.max(x1, other.x1), Math.max(z1, other.z1));
        }
    }

    /** The first integer world block of each lattice or index cell, plus the past-the-end boundary. */
    private record Grid(long[] x, long[] z) {
        static Grid lattice(StoredForm.Header h) {
            return new Grid(axis(h.originX, 1.0 / h.spacing, h.width), axis(h.originZ, 1.0 / h.spacing, h.height));
        }

        static Grid vectors(ChannelVectors v) {
            double inv = 1.0 / ChannelVectors.INDEX_CELL;
            return new Grid(axis(v.indexOriginX, inv, v.cellsX), axis(v.indexOriginZ, inv, v.cellsZ));
        }

        private static long[] axis(double origin, double inv, int count) {
            var blocks = new long[count + 1];
            for (int i = 0; i <= count; i++) {
                // Match the reader's lookup even at a fractional origin or an exactly shared integer boundary.
                long lo = Integer.MIN_VALUE, hi = 1L + Integer.MAX_VALUE;
                while (lo < hi) {
                    long mid = (lo + hi) >> 1;
                    if ((mid - origin) * inv < i) lo = mid + 1;
                    else hi = mid;
                }
                blocks[i] = lo;
            }
            return blocks;
        }

        Box cells(int x0, int z0, int x1, int z1) {
            return new Box(x[x0], z[z0], x[x1] - 1, z[z1] - 1);
        }

        /** From the first node to the last one, both included. */
        Box nodes(int x0, int z0, int x1, int z1) {
            return new Box(x[x0], z[z0], x[x1], z[z1]);
        }

        Box tile(StoredForm.Header h, int i) {
            int ix = i % h.tilesX * StoredForm.TILE, iz = i / h.tilesX * StoredForm.TILE;
            return cells(ix, iz, Math.min(h.width, ix + StoredForm.TILE), Math.min(h.height, iz + StoredForm.TILE));
        }

        Box domain() { return cells(0, 0, x.length - 1, z.length - 1); }
    }

    private static final class Mark {
        int causes;
        boolean[] mask = new boolean[MASK_EDGE * MASK_EDGE];

        boolean full() {
            if (mask == null) return true;
            for (boolean bit : mask) if (!bit) return false;
            return true;
        }
    }

    private static final class Marks {
        final TerraceDrainage.BlockBase base;
        final Box domain;
        final Set<Long> pending;
        final TreeMap<Long, Mark> frames = new TreeMap<>();

        Marks(TerraceDrainage.BlockBase base, Box domain, Set<Long> pending) {
            this.base = base;
            this.domain = domain;
            this.pending = pending;
        }

        void add(Box box, int cause, boolean whole) {
            Box clipped = box.intersect(domain);
            if (clipped.empty()) return;
            long x0 = clipped.x0 - base.originX(), x1 = clipped.x1 - base.originX();
            long z0 = clipped.z0 - base.originZ(), z1 = clipped.z1 - base.originZ();
            int a = (int) Math.floorDiv(x0 - 1, FRAME), b = (int) Math.floorDiv(x1, FRAME);
            int c = (int) Math.floorDiv(z0 - 1, FRAME), d = (int) Math.floorDiv(z1, FRAME);
            for (int tz = c; tz <= d; tz++) {
                int top = (int) Math.max(0L, z0 - (long) tz * FRAME) / CELL;
                int bottom = (int) Math.min(FRAME, z1 - (long) tz * FRAME) / CELL;
                for (int tx = a; tx <= b; tx++) {
                    long frame = key(tx, tz);
                    if (pending != null && !pending.contains(frame)) continue;
                    Mark mark = frames.computeIfAbsent(frame, k -> new Mark());
                    mark.causes |= cause;
                    if (whole) mark.mask = null;
                    if (mark.mask == null) continue;
                    int left = (int) Math.max(0L, x0 - (long) tx * FRAME) / CELL;
                    int right = (int) Math.min(FRAME, x1 - (long) tx * FRAME) / CELL;
                    for (int z = top; z <= bottom; z++) {
                        Arrays.fill(mark.mask, z * MASK_EDGE + left, z * MASK_EDGE + right + 1, true);
                    }
                }
            }
        }

        int count(int cause) {
            int count = 0;
            for (var mark : frames.values()) if ((mark.causes & cause) != 0) count++;
            return count;
        }

        Selection selection() {
            int raster = 0, vector = 0, band = 0;
            var selected = new ArrayList<Frame>(frames.size());
            for (var entry : frames.entrySet()) {
                Mark mark = entry.getValue();
                if ((mark.causes & RASTER) != 0) raster++;
                if ((mark.causes & VECTOR) != 0) vector++;
                if ((mark.causes & BAND) != 0) band++;
                selected.add(new Frame(entry.getKey(), mark.full() ? null : mark.mask));
            }
            return new Selection(List.copyOf(selected), raster, vector, band);
        }
    }
}
