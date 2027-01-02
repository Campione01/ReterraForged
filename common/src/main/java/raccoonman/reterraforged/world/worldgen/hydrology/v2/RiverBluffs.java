package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import java.util.BitSet;

import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;
import raccoonman.reterraforged.world.worldgen.hydrology.rill.RillPlan;
import raccoonman.reterraforged.world.worldgen.surface.fluvial.WaterSurfaceResolver;

/** Retreat the exposed side of a river bluff into the dry ground, keeping every wet column. */
final class RiverBluffs {
    private static final int RUN = 9, HALO = RUN + 2;
    private static final int FIXED = 0, LAND = 1, SNOW = 2, RIVER = 3, WATER = 4;
    private static final int UNREAD = Integer.MIN_VALUE; // of kind FIXED
    private final int size;
    private final int[] ground;
    private final short[] cap;
    private BitSet softBanks;
    private int left, north, units;
    // Only for single columns. The window round the asked column holds what this answer has read, the squares what was ever read.
    private Heightmap terrain;
    private Cell cell;
    private BlockSample sample;
    private byte[] faced;
    private Squares squares;

    /** Columns that were read once, by squares of 8 x 8. Each square has its place in an area of 128 x 128. */
    private static final class Squares {
        static final int ACROSS = 16;
        final long[] keys = new long[ACROSS * ACROSS], read = new long[keys.length], soft = new long[keys.length];
        final int[] ground = new int[keys.length * Long.SIZE];
    }

    private RiverBluffs(int size) {
        this.size = size;
        ground = new int[size * size];
        cap = new short[ground.length];
    }

    static boolean bank(BlockSample out, Cell c, boolean cover) {
        return out.owned && c.fluvialRill == null && !Double.isFinite(out.water) && eligible(out)
            && (cover || !SideSteps.snowy(c))
            && (out.distanceToWater <= SideSteps.BANK || out.creekSide() || out.landform == BlockSample.BANK);
    }

    private static boolean eligible(BlockSample out) {
        var row = out.exactColumn;
        if (row != null && row.overridesPlacement()) {
            if (row.section() != null || row.wet() != Round6Contracts.WetKind.DRY) return false;
            switch (row.material()) {
                case TERRACE_GRAVEL, DRY_PALEOCHANNEL, OXBOW_WETLAND, WETLAND_MUD -> { return false; }
                default -> { }
            }
        }
        return out.relict < 0 && out.terraceLevel == 0 && out.landform != BlockSample.DELTA
            && out.landform != BlockSample.WETLAND && out.landform != BlockSample.SEA
            && ColumnClass.place(out.columnClass) != ColumnClass.PLACE_LEVEE;
    }

    private static int height(int value) { return value >> 3; }
    private static int kind(int value) { return value & 7; }
    private static int column(int top, int kind) { return (top << 3) | kind; }

    private static int rill(RillPlan.Column rill) {
        return rill.isWet() ? column(rill.waterY(), RIVER) : column(rill.bedY(), FIXED);
    }

    private static int oppositeHeight(Cell c, int units) {
        return c.fluvialRill != null && !c.fluvialRill.isWet() ? c.fluvialRill.bedY() : (int) (c.height * units);
    }

    // Both readers use visible integer tops. The cut is computed from the complete
    // incoming profile, never from a neighbour that has already been lowered.
    private int fromCell(Cell c, boolean land) {
        if (c.fluvialRill != null) return rill(c.fluvialRill);
        int y = (int) (c.height * units);
        int form = c.fluvialLandform;
        if (form == FluvialLandform.CHANNEL || form == FluvialLandform.LAKE || form == FluvialLandform.SEA) {
            int water = WaterSurfaceResolver.publishedTop(c, units);
            var row = c.fluvialBlock;
            if (row != null && row.overridesPlacement() && row.solidTopY() == y) water = row.waterTopY();
            if (water > y) return column(water, form == FluvialLandform.CHANNEL ? RIVER : WATER);
            return column(y, FIXED);
        }
        return column(y, land ? bankKind(c) : FIXED);
    }

    // Snow protects the height on both read paths. Only the dirt below it can change.
    private static int bankKind(Cell c) {
        return SideSteps.snowy(c) ? SNOW : LAND;
    }

    static void tile(Cell[] cells, BitSet banks, BitSet softBanks, boolean cover, int size, int left, int north, int units) {
        tile(cells, banks, softBanks, cover, size, left, north, units, null);
    }

    static void tile(Cell[] cells, BitSet banks, BitSet softBanks, boolean cover, int size, int left, int north, int units,
                     SideSteps steps) {
        RiverBluffs bluff = null;
        for (int p = banks.nextSetBit(0); p >= 0; p = banks.nextSetBit(p + 1)) {
            int x = p % size, z = p / size;
            if (x == 0 || z == 0 || x + 1 == size || z + 1 == size) continue;
            Cell c = cells[p];
            int y = (int) (c.height * units);
            for (int k = 0; k < 4; k++) {
                int dx = FluvialReader.OFFSET_X[k], dz = FluvialReader.OFFSET_Z[k];
                Cell wet = cells[p + dx + size * dz];
                if (wet.fluvialLandform != FluvialLandform.CHANNEL && wet.fluvialRill == null) continue;
                if (wet.fluvialRill != null && !wet.fluvialRill.isWet()) continue;
                int level = wet.fluvialRill != null ? wet.fluvialRill.waterY() : WaterSurfaceResolver.publishedTop(wet, units);
                if (wet.fluvialBlock != null && wet.fluvialBlock.overridesPlacement()) level = wet.fluvialBlock.waterTopY();
                boolean snow = SideSteps.snowy(c);
                if (y - level <= 4 || snow) {
                    if (cover && y - level >= 3 && (snow || oppositeHeight(cells[p - dx - size * dz], units) > y)) {
                        int drop = y - level;
                        if ((c.fluvialFlags & Cell.BLUFF) != 0) drop = Math.max(drop, ColumnClass.bluffDepth(c.fluvialClass));
                        dress(c, ColumnClass.earthFace(drop));
                    }
                    continue;
                }
                if (bluff == null) {
                    bluff = new RiverBluffs(size);
                    bluff.softBanks = softBanks;
                    bluff.left = left;
                    bluff.north = north;
                    bluff.units = units;
                    for (int j = 0; j < bluff.ground.length; j++) bluff.ground[j] = bluff.fromCell(cells[j], banks.get(j));
                }
                bluff.face(p, x, z, -dx, -dz);
            }
        }
        if (bluff == null) return;
        bluff.seal();
        for (int p = banks.nextSetBit(0); p >= 0; p = banks.nextSetBit(p + 1)) {
            int x = p % size, z = p / size;
            if (x == 0 || z == 0 || x + 1 == size || z + 1 == size) continue;
            int result = bluff.result(p, false);
            if (result == 0) continue;
            float before = cells[p].height;
            bluff.apply(cells[p], result);
            if (cells[p].height < before && steps != null && softBanks != null && softBanks.get(p)) steps.recordChange(p);
        }
    }

    static RiverBluffs points(Heightmap terrain) {
        RiverBluffs bluffs = new RiverBluffs(2 * HALO + 1);
        bluffs.terrain = terrain;
        bluffs.softBanks = new BitSet(bluffs.ground.length);
        bluffs.units = terrain.levels().worldHeight;
        bluffs.cell = new Cell();
        bluffs.sample = new BlockSample();
        bluffs.faced = new byte[bluffs.ground.length];
        bluffs.squares = new Squares();
        return bluffs;
    }

    boolean place(SideSteps.Columns source, Cell c, int x, int z, BlockSample out) {
        int result = at(source, c, x, z);
        if (result == 0 || result >> 16 > (int) (c.height * units)) return false;
        apply(c, result);
        double cut = Math.max(0, out.height - c.height * (double) units);
        out.height -= cut;
        out.correction -= cut;
        out.relative -= cut;
        out.sideCut += cut;
        if (out.floor > out.height) out.floor = out.height;
        out.exactColumn = c.fluvialBlock;
        out.columnClass = c.fluvialClass;
        return true;
    }

    // The answer of one column takes its own cut, those of its four neighbours and the ground beside these.
    private int at(SideSteps.Columns source, Cell c, int x, int z) {
        boolean cover = terrain.levels().riverFaceCover;
        int p = HALO * size + HALO;
        left = x - HALO;
        north = z - HALO;
        Arrays.fill(ground, UNREAD);
        Arrays.fill(cap, (short) 0);
        Arrays.fill(faced, (byte) 0);
        read(source, p);
        // A point may already carry a filtered height. Its own face can change the cut even on adjacent columns.
        if (terrain.levels().bankProfiles) ground[p] = fromCell(c, true);
        boolean land = kind(ground[p]) == LAND;
        if (!land && !(cover && kind(ground[p]) == SNOW)) return 0;
        for (int k = 0; k < 4; k++) read(source, p + FluvialReader.OFFSET_X[k] + size * FluvialReader.OFFSET_Z[k]);
        if (land) {
            feet(source, p);
            for (int k = 0; k < 4; k++) feet(source, p + FluvialReader.OFFSET_X[k] + size * FluvialReader.OFFSET_Z[k]);
            // A face compares columns beside its run, so all of them are read before the first one cuts.
            for (int foot = 0; foot < faced.length; foot++) for (int k = 0; faced[foot] >> k != 0; k++) {
                if ((faced[foot] >> k & 1) != 0) {
                    face(foot, foot % size, foot / size, FluvialReader.OFFSET_X[k], FluvialReader.OFFSET_Z[k]);
                }
            }
            for (int j = 0; j < 5; j++) {
                int q = j == 4 ? p : p + FluvialReader.OFFSET_X[j] + size * FluvialReader.OFFSET_Z[j];
                if (cap[q] == 0) continue;
                for (int k = 0; k < 8; k++) read(source, q + FluvialReader.OFFSET_X[k] + size * FluvialReader.OFFSET_Z[k]);
            }
            seal();
        }
        return result(p, cover);
    }

    // Finds the foot of every face that can cut q. A cut spans less than RUN columns, uphill and sideways together, and its
    // way uphill is bank throughout. So walk down from each column it can turn aside at, no farther than the bank goes.
    private void feet(SideSteps.Columns source, int q) {
        if (kind(ground[q]) != LAND) return;
        for (int k = 0; k < 4; k++) {
            int dx = FluvialReader.OFFSET_X[k], dz = FluvialReader.OFFSET_Z[k];
            int stride = dx + dz * size, side = dz + dx * size;
            for (int lateral = 1 - RUN; lateral < RUN; lateral++) {
                int run = RUN - Math.abs(lateral), below = q - lateral * side, d = 0;
                while (d < run && kind(read(source, below)) == LAND) {
                    below -= stride;
                    d++;
                }
                if (d == 0 || kind(read(source, below)) != RIVER) continue;
                int foot = below + stride;
                if ((faced[foot] >> k & 1) != 0) continue;
                faced[foot] |= (byte) (1 << k);
                // The face asks whether it goes on to either side.
                if (kind(read(source, foot - side)) == LAND) read(source, foot - side - stride);
                if (kind(read(source, foot + side)) == LAND) read(source, foot + side - stride);
            }
        }
    }

    private int read(SideSteps.Columns source, int p) {
        if (ground[p] != UNREAD) return ground[p];
        int x = left + p % size, z = north + p / size;
        int square = (x >> 3 & Squares.ACROSS - 1) + Squares.ACROSS * (z >> 3 & Squares.ACROSS - 1), at = (x & 7) + 8 * (z & 7);
        long key = (long) (x >> 3) << 32 | Integer.toUnsignedLong(z >> 3), bit = 1L << at;
        if (squares.keys[square] != key) {
            squares.read[square] = 0;
            squares.keys[square] = key;
        }
        if ((squares.read[square] & bit) == 0) {
            var owner = source.sample(terrain, cell, x, z, sample);
            squares.ground[square * Long.SIZE + at] = sampled(owner);
            if (owner != null && owner.rp.softWaters) squares.soft[square] |= bit;
            else squares.soft[square] &= ~bit;
            // A column whose sample fails stays unread.
            squares.read[square] |= bit;
        }
        softBanks.set(p, (squares.soft[square] & bit) != 0);
        return ground[p] = squares.ground[square * Long.SIZE + at];
    }

    private int sampled(FluvialReader owner) {
        if (owner == null) return column((int) (cell.height * units), FIXED);
        int top = (int) (WaterSurfaceResolver.encodedBed(sample.height, sample.water, units, owner.rp.gradedFills) * units);
        int level = owner.rp.gradedFills ? WaterSurfaceResolver.storedTop(sample.water, terrain.levels(), true)
            : (int) (WaterSurfaceResolver.encodedWater(sample.water, units, false) * units);
        if (sample.exactColumn != null && sample.exactColumn.overridesPlacement()) {
            top = sample.exactColumn.solidTopY();
            level = sample.exactColumn.waterTopY();
        }
        if (!sample.owned) return column(top, FIXED);
        if (Double.isFinite(sample.water) && level > top) {
            int kind = sample.landform == BlockSample.CHANNEL || sample.landform == BlockSample.OPEN_BRANCH
                || sample.landform == BlockSample.DELTA_ARM ? RIVER : WATER;
            return column(level, kind);
        }
        return cell.fluvialRill != null ? rill(cell.fluvialRill)
            : column(top, owner.rp.valleySides && bank(sample, cell, terrain.levels().riverFaceCover) ? bankKind(cell) : FIXED);
    }

    private static int mix(int i) {
        i ^= i >>> 16;
        i *= 0x7feb352d;
        i ^= i >>> 15;
        return i * 0x846ca68b;
    }

    // A ledge wanders by two across the slope. Consecutive ledges are offset
    // along the bank so their widths vary between one and three columns.
    private static int front(int along, int band, int seed) {
        int span = 12 + (seed & 3);
        // Move faces between changes in bed height, so a turn in the edge
        // and a vertical step never compound at the same column.
        int station = Math.floorDiv(along + 2, 4) * 4;
        int at = Math.floorMod(station + 3 * band + (seed >>> 9 & 63), 2 * span);
        int bend = Math.min(2, (3 * Math.abs(at - span)) / span) - 1;
        return 2 * (band + 1) + bend;
    }

    // Shift the ends of the beds one block either way. Even a level reach
    // has a new rim height after at most six blocks.
    private static int bed(int along, int seed) {
        int group = Math.floorDiv(along, 4);
        if (along < 4 * group + (mix(group ^ seed) >>> 30) % 3 - 1) return group - 1;
        if (along >= 4 * (group + 1) + (mix((group + 1) ^ seed) >>> 30) % 3 - 1) return group + 1;
        return group;
    }

    private boolean continues(int p, int stride) {
        int wet = ground[p - stride];
        return kind(ground[p]) == LAND && kind(wet) == RIVER && height(ground[p]) - height(wet) > 4;
    }

    private void face(int p, int x, int z, int dx, int dz) {
        int stride = dx + dz * size;
        int wet = ground[p - stride];
        if (kind(wet) != RIVER) return;
        int water = height(wet), relief = height(ground[p]) - water;
        if (relief <= 4) return;
        int along = dx == 0 ? left + x : north + z;
        int seed = mix(731 + dx * 17 + dz * 37);
        along += seed & 255;
        int group = bed(along, seed);
        int band = 0;
        int side = dz + dx * size;
        boolean alone = softBanks != null && !continues(p - side, stride) && !continues(p + side, stride);
        for (int d = 0; d < RUN; d++) {
            int a = x + d * dx, b = z + d * dz;
            if (a <= 0 || b <= 0 || a >= size - 1 || b >= size - 1) break;
            int center = p + stride * d;
            if (kind(ground[center]) != LAND) break;
            if (d >= front(along, band, seed)) band++;
            int phase = group + (band + 1) / 2;
            int reliefChange = (phase & 1) == 0 ? 0 : mix(phase ^ seed) < 0 ? -1 : 1;
            int rise = 2 + 3 * band + reliefChange;
            // End the cut sideways at bends as well as uphill. The lowest
            // overlapping section owns a corner, independent of traversal order.
            int span = Math.min(RUN - d - 1, (relief - 1) / 4);
            for (int lateral = -span; lateral <= span; lateral++) {
                int u = a + lateral * dz, v = b + lateral * dx;
                if (u <= 0 || u >= size - 1 || v <= 0 || v >= size - 1) continue;
                int q = v * size + u;
                if (kind(ground[q]) != LAND) continue;
                int top = height(ground[q]);
                int room = Math.min(relief - 1, 4 * (RUN - d)) - 4 * Math.abs(lateral);
                int target = Math.max(water + rise + 4 * Math.abs(lateral), top - room);
                // At a waterfall one exposed column can cast a nine-block
                // trench inland. End that isolated cut against the lower
                // flank. A ledge on a continuous face keeps its whole run.
                if (alone && d > 0 && softBanks.get(q)) {
                    target = Math.max(target, Math.min(height(ground[q - side]), height(ground[q + side])));
                }
                if (target < top && (cap[q] == 0 || target < cap[q])) cap[q] = (short) target;
            }
        }
    }

    private void seal() {
        for (int p = 0; p < cap.length; p++) {
            if (cap[p] == 0) continue;
            int y = cap[p];
            for (int k = 0; k < 8; k++) {
                int q = p + FluvialReader.OFFSET_X[k] + size * FluvialReader.OFFSET_Z[k];
                if (kind(ground[q]) >= RIVER) y = Math.max(y, height(ground[q]) + 1);
            }
            cap[p] = y < height(ground[p]) ? (short) y : 0;
        }
    }

    private int result(int p, boolean point) {
        boolean snow = kind(ground[p]) == SNOW;
        if (kind(ground[p]) != LAND && !(point && snow)) return 0;
        int y = cap[p] == 0 ? height(ground[p]) : cap[p], low = y;
        boolean foot = false, exposed = false;
        int dirt = 0;
        for (int k = 0; k < 4; k++) {
            int q = p + FluvialReader.OFFSET_X[k] + size * FluvialReader.OFFSET_Z[k];
            int y2 = cap[q] == 0 ? height(ground[q]) : cap[q];
            low = Math.min(low, y2);
            exposed |= cap[q] != 0 && y - y2 > 1 || kind(ground[q]) == RIVER && y - y2 > 4;
            foot |= kind(ground[q]) == RIVER && y <= y2 + 2;
            if (point && kind(ground[q]) == RIVER && y - y2 >= 3 && (snow || height(ground[p + (p - q)]) > y)) {
                dirt = Math.max(dirt, y - y2);
            }
        }
        if (snow || cap[p] == 0 && !exposed) return dirt == 0 ? 0 : y << 16 | ColumnClass.earthFace(dirt);
        int x = left + p % size, z = north + p / size;
        boolean scree = foot && y - low <= 2 && ValueNoise.at(983, x / 5.0, z / 5.0) > 0.49;
        int drop = Math.min(ColumnClass.STRENGTH_MAX, y - low);
        int cover = scree ? ColumnClass.of(0, ColumnClass.PLACE_SCREE, 0, drop) : drop > 1
            ? ColumnClass.of(ColumnClass.GRAIN_ROCK, ColumnClass.PLACE_ROCK, 0, drop) : ColumnClass.LEDGE;
        return y << 16 | cover;
    }

    private void apply(Cell c, int result) {
        int y = result >> 16;
        if (y < (int) (c.height * units)) {
            c.height = (float) ((y + 0.25) / units);
            c.fluvialBlock = null;
        }
        dress(c, result);
    }

    private static void dress(Cell c, int result) {
        c.fluvialFlags |= Cell.BLUFF;
        c.fluvialClass = (short) (ColumnClass.SIDE | ColumnClass.HARD_SIDE | result);
    }
}
