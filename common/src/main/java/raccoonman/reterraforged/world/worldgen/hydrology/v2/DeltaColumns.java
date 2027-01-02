package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.TreeMap;

/**
 * The finished block columns of the river deltas of a landmass, see {@link RiverDeltas}. They lie in cells of {@link #CELL} x
 * {@link #CELL} blocks on the grid of the chunks. A column says what the delta makes of it and how high its ground is.
 * Immutable by convention.
 */
public final class DeltaColumns {
    /** Blocks per side of a cell. */
    public static final int CELL = 16;
    static final int COLUMNS = CELL * CELL;
    private static final int CELL_BITS = 4, CELL_MASK = CELL - 1;

    /** The delta leaves the column alone. */
    static final int NONE = 0;
    /** New land, or its front below the sea. */
    static final int LAND = 1;
    /** An arm of the river between land. */
    static final int ARM = 2;
    /** The bed of an arm out in the open sea. */
    static final int OPEN = 3;
    /** Dry flats use the nonzero NONE codes: cuts are negative, raised marsh is positive. */
    static final int LOWERED = 4;
    static final int RAISED = 5;

    private static final int KIND_BITS = 2, KIND_MASK = 3;
    /** Heights are stored against the sea in this step, blocks. */
    static final double HEIGHT_QUANTUM = 1.0 / 64.0;
    /** The greatest height above the sea, and the greatest depth below it, blocks. */
    static final double HEIGHT_LIMIT = 127.0;
    /** Dry ground of the landmass is raised by no more than this where the new land meets it, blocks. */
    static final double DRY_RISE = 0.6;
    /** A river that stands higher above the sea than this keeps its bed and its banks, blocks. */
    static final double RIVER_ABOVE_SEA = 0.01;

    /** Stands for these columns alone. A scratch can keep it without keeping the columns of a closed world alive. */
    private final Object identity = new Object();
    /** Cell coordinates, x and z in turn, ascending by z, then x. */
    private final int[] cells;
    /** {@link #COLUMNS} per cell, row by row: the height in steps times four, plus the kind. */
    private final short[] columns;
    /** Per cell the width of its widest arm in blocks, unsigned, 0 without one. */
    private final byte[] widths;
    /** Where the rivers of the deltas left their old coast: x and z in blocks in turn. Null in forms that do not name it. */
    private final int[] mouths;
    /** Per cell the number of the mouth whose delta it belongs to. Null together with {@link #mouths}. */
    private final short[] cellMouths;
    private final boolean riverTable;
    /** Per mouth the ridges on its front, null until somebody asks. Whoever makes them comes to the same. Null without mouths. */
    private final FrontSand[] sand;

    private DeltaColumns(int[] cells, short[] columns, byte[] widths, int[] mouths, short[] cellMouths, boolean riverTable) {
        this.cells = cells;
        this.columns = columns;
        this.widths = widths;
        this.mouths = mouths;
        this.cellMouths = cellMouths;
        this.riverTable = riverTable;
        sand = mouths == null ? null : new FrontSand[mouths.length / 2];
    }

    /** The ridges of sand on the front of a mouth, null as long as nobody has made them. Any thread. */
    FrontSand sand(int mouth) { return sand[mouth]; }

    void sand(int mouth, FrontSand ridges) { sand[mouth] = ridges; }

    /**
     * The columns of a stored form. The arrays are taken as they are, not copied. Refuses what no writer makes.
     *
     * @param mouths     x and z in blocks of every mouth, null in a form without them
     * @param cellMouths the number of its mouth for every cell, null exactly when {@code mouths} is
     */
    public static DeltaColumns of(int[] cells, short[] columns, byte[] widths, int[] mouths, short[] cellMouths) {
        return of(cells, columns, widths, mouths, cellMouths, false);
    }

    public static DeltaColumns of(int[] cells, short[] columns, byte[] widths, int[] mouths, short[] cellMouths, boolean flats) {
        int count = cells.length / 2;
        if (count == 0 || cells.length % 2 != 0 || widths.length != count || columns.length != Math.multiplyExact(count, COLUMNS)) {
            throw new IllegalArgumentException("delta columns");
        }
        for (int k = 1; k < count; k++) {
            if (order(cells, k - 1, cells[2 * k], cells[2 * k + 1]) >= 0) throw new IllegalArgumentException("delta cells not ascending");
        }
        for (short column : columns) {
            if ((column & KIND_MASK) == NONE && column != 0
                    && (!flats || mouths == null || aboveSea(column) > HEIGHT_LIMIT)) {
                throw new IllegalArgumentException("delta column without a kind");
            }
        }
        if ((mouths == null) != (cellMouths == null)) throw new IllegalArgumentException("delta mouths without their cells or the reverse");
        if (mouths != null) {
            if (mouths.length == 0 || mouths.length % 2 != 0 || cellMouths.length != count) throw new IllegalArgumentException("delta mouths");
            for (short mouth : cellMouths) {
                if (mouth < 0 || mouth >= mouths.length / 2) throw new IllegalArgumentException("delta cell of an unknown mouth");
            }
        }
        return new DeltaColumns(cells, columns, widths, mouths, cellMouths, flats);
    }

    /** Cell coordinates as stored: x, z of every cell, ascending by z, then x. Not to be written. */
    public int[] cells() { return cells; }

    /** The columns as stored, {@link #CELL} x {@link #CELL} per cell. Not to be written. */
    public short[] columns() { return columns; }

    /** Widest arm per cell in blocks, unsigned, as stored. Not to be written. */
    public byte[] widths() { return widths; }

    public int cellCount() { return widths.length; }

    /** The mouths as stored: x and z in blocks where each river left its old coast, null in a form without them. Not to be written. */
    public int[] mouths() { return mouths; }

    /** The number of its mouth in {@link #mouths} for every cell, as stored, null together with them. Not to be written. */
    public short[] cellMouths() { return cellMouths; }

    /** The number of the mouth whose delta has the cell of a block. -1 where no delta is and in a form without mouths. Any thread. */
    public int mouthAt(int x, int z) {
        if (cellMouths == null) return -1;
        int cell = find(x >> CELL_BITS, z >> CELL_BITS);
        return cell < 0 ? -1 : cellMouths[cell];
    }

    /** Retained bytes with the array headers. */
    public long bytes() {
        return 56 + AdaptiveLeaves.arrayBytes(4L * cells.length) + AdaptiveLeaves.arrayBytes(2L * columns.length) + AdaptiveLeaves.arrayBytes(widths.length)
            + (mouths == null ? 0L : AdaptiveLeaves.arrayBytes(4L * mouths.length) + AdaptiveLeaves.arrayBytes(2L * cellMouths.length)
                + AdaptiveLeaves.arrayBytes(8L * sand.length) + FrontSand.BYTES * sand.length);
    }

    private static int order(int[] cells, int k, int x, int z) {
        int byZ = Integer.compare(cells[2 * k + 1], z);
        return byZ != 0 ? byZ : Integer.compare(cells[2 * k], x);
    }

    /** Number of a cell, or the complement of the insertion point. */
    private int find(int cellX, int cellZ) {
        int from = 0, to = widths.length - 1;
        while (from <= to) {
            int middle = (from + to) >>> 1, order = order(cells, middle, cellX, cellZ);
            if (order == 0) return middle;
            if (order < 0) from = middle + 1;
            else to = middle - 1;
        }
        return ~from;
    }

    private static int inCell(int x, int z) { return (z & CELL_MASK) * CELL + (x & CELL_MASK); }

    static boolean flat(int kind) { return kind == LOWERED || kind == RAISED; }

    static short encode(int kind, double aboveSea) {
        if (flat(kind)) {
            if (!(aboveSea >= 0 && aboveSea <= HEIGHT_LIMIT)) throw new IllegalArgumentException("flat outside the dry shore");
            long units = 1 + Math.round(aboveSea / HEIGHT_QUANTUM);
            return (short) ((kind == LOWERED ? -units : units) << KIND_BITS);
        }
        double height = Math.clamp(aboveSea, -HEIGHT_LIMIT, HEIGHT_LIMIT);
        return (short) (Math.round(height / HEIGHT_QUANTUM) << KIND_BITS | kind);
    }

    static int kind(short column) {
        int kind = column & KIND_MASK;
        if (kind != NONE || column == 0) return kind;
        return column < 0 ? LOWERED : RAISED;
    }

    static double aboveSea(short column) {
        int units = column >> KIND_BITS;
        return (flat(kind(column)) ? Math.abs(units) - 1 : units) * HEIGHT_QUANTUM;
    }

    /** The stored column of a block, 0 where there is none. */
    short at(int x, int z) {
        int cell = find(x >> CELL_BITS, z >> CELL_BITS);
        return column(cell, x, z);
    }

    short column(int cell, int x, int z) {
        return cell < 0 ? 0 : columns[cell * COLUMNS + inCell(x, z)];
    }

    private int neighbor(BlockSample out, int i) {
        if (out.deltaKnown < 0) return -1;
        if ((out.deltaKnown & 1 << i) == 0) {
            if (out.deltaNeighbors == null) out.deltaNeighbors = new int[9];
            out.deltaNeighbors[i] = find(out.deltaCellX + i % 3 - 1, out.deltaCellZ + i / 3 - 1);
            out.deltaKnown |= 1 << i;
        }
        return out.deltaNeighbors[i];
    }

    int cellAt(int x, int z, BlockSample out) {
        int cx = x >> CELL_BITS, cz = z >> CELL_BITS;
        int dx = cx - out.deltaCellX, dz = cz - out.deltaCellZ;
        if (out.deltaSource != identity || Math.abs(dx) > 1 || Math.abs(dz) > 1) return find(cx, cz);
        if ((dx | dz) == 0) return out.deltaCell;
        return neighbor(out, 4 + 3 * dz + dx);
    }

    short at(int x, int z, BlockSample out) {
        int cell = cellAt(x, z, out);
        return cell < 0 ? 0 : columns[cell * COLUMNS + inCell(x, z)];
    }

    // All 256 coast queries of one cell. A row of the four-block halo plus the
    // centre fits in 24 bits. Spread the hits four places either way, then clip.
    int coast(int x, int z, short[] rows) {
        int margin = RiverCoast.WATER_MARGIN;
        int centre = -1;
        Arrays.fill(rows, (short) 0);
        for (int dz = -1; dz <= 1; dz++) {
            for (int dx = -1; dx <= 1; dx++) {
                int cell = find((x >> CELL_BITS) + dx, (z >> CELL_BITS) + dz);
                if (cell < 0) continue;
                if ((dx | dz) == 0) centre = cell;
                boolean wide = (widths[cell] & 255) >= RiverCoast.WIDE;
                int start = Math.max(-margin, dx * CELL);
                int end = Math.min(CELL + margin, dx * CELL + CELL);
                int last = Math.min(CELL + margin, dz * CELL + CELL);
                for (int j = Math.max(-margin, dz * CELL); j < last; j++) {
                    int at = cell * COLUMNS + inCell(start, j);
                    int hits = 0;
                    for (int i = start; i < end; i++) {
                        int kind = columns[at++] & KIND_MASK;
                        if (kind == OPEN || wide && kind == ARM) hits |= 1 << (i + margin);
                    }
                    if (hits == 0) continue;
                    hits |= hits >>> 1;
                    hits |= hits >>> 2;
                    hits |= hits >>> 4;
                    hits |= hits >>> 1;
                    for (int row = Math.max(0, j - margin); row <= Math.min(CELL_MASK, j + margin); row++) {
                        rows[row] |= (short) hits;
                    }
                }
            }
        }
        return centre;
    }

    /** Water in the lagoon and its gaps, including the water-side margin around a wide channel. */
    boolean wideWater(int x, int z, int radius, int width) {
        for (int cz = (z - radius) >> CELL_BITS; cz <= (z + radius) >> CELL_BITS; cz++) {
            for (int cx = (x - radius) >> CELL_BITS; cx <= (x + radius) >> CELL_BITS; cx++) {
                int cell = find(cx, cz);
                if (cell < 0) continue;
                boolean wide = (widths[cell] & 255) >= width;
                int x0 = cx << CELL_BITS, z0 = cz << CELL_BITS;
                for (int j = Math.max(z - radius, z0); j <= Math.min(z + radius, z0 + CELL_MASK); j++) {
                    for (int i = Math.max(x - radius, x0); i <= Math.min(x + radius, x0 + CELL_MASK); i++) {
                        int kind = kind(columns[cell * COLUMNS + inCell(i, j)]);
                        if (kind == OPEN || wide && kind == ARM) return true;
                    }
                }
            }
        }
        return false;
    }

    /** Width in blocks of the widest arm between land in this rectangle of blocks, both ends included, 0 without one. */
    double armWidth(int minX, int minZ, int maxX, int maxZ) {
        int widest = 0;
        for (int cz = minZ >> CELL_BITS; cz <= maxZ >> CELL_BITS; cz++) {
            for (int cx = minX >> CELL_BITS; cx <= maxX >> CELL_BITS; cx++) {
                int cell = find(cx, cz);
                if (cell < 0 || (widths[cell] & 0xff) <= widest) continue;
                for (int i = 0; i < COLUMNS; i++) {
                    int x = (cx << CELL_BITS) + (i & CELL_MASK), z = (cz << CELL_BITS) + (i >> CELL_BITS);
                    if (kind(columns[cell * COLUMNS + i]) != ARM || x < minX || x > maxX || z < minZ || z > maxZ) continue;
                    widest = widths[cell] & 0xff;
                    break;
                }
            }
        }
        return widest;
    }

    /** Whether the delta has its own ground here, so that the material facts of the river below it do not hold. */
    boolean covers(int x, int z, BlockFacts.Column facts, double seaLevel) {
        return at(x, z) != 0 && !(facts.waterTopY() != Round6Contracts.NO_Y && facts.waterTopY() > seaTop(seaLevel));
    }

    /**
     * Lays the delta over a column that the landmass decides. Any thread, each with its own sample.
     *
     * @param base     raw height in blocks, as given to the reader
     * @param seaLevel in blocks, that of the landmass
     * @param out      the column without the delta, not null; it also keeps the cell that was read last
     */
    public void apply(int x, int z, double base, double seaLevel, BlockSample out) {
        int cellX = x >> CELL_BITS, cellZ = z >> CELL_BITS;
        if (out.deltaSource != identity || out.deltaCellX != cellX || out.deltaCellZ != cellZ) {
            int cell = find(cellX, cellZ);
            out.deltaCell = Math.max(-1, cell);
            out.deltaKnown = 0;
            if (cell < 0) {
                // A gap between stored rows can exclude the whole three-by-three neighbourhood.
                int next = ~cell;
                if ((next == 0 || cells[2 * next - 1] < cellZ - 1)
                        && (next == widths.length || cells[2 * next + 1] > cellZ + 1)) out.deltaKnown = -1;
            }
            out.deltaSource = identity;
            out.deltaCellX = cellX;
            out.deltaCellZ = cellZ;
        }
        if (out.deltaCell < 0) return;
        short column = columns[out.deltaCell * COLUMNS + inCell(x, z)];
        if (column != 0) apply(column, widths[out.deltaCell] & 0xff, base, seaLevel, out, riverTable);
    }

    // The header stores the float round trip of the integral Levels.waterY used
    // by placement. Keep the unsnapped value for offsets in the stored columns.
    static int seaTop(double seaLevel) {
        return (int) Math.round(seaLevel);
    }

    /**
     * Whether water stands above the sea, so that a mouth has to keep away from it. Within one block of water the game has one surface.
     * Land of the older rules kept a dry rim from a hundredth of a block on.
     */
    static boolean higher(double water, double seaLevel, ReadParameters rules) {
        return rules.softWaters ? higherWaterBlock(water, seaLevel) : water > seaLevel + RIVER_ABOVE_SEA;
    }

    static boolean higherWaterBlock(double water, double seaLevel) {
        return higherWaterBlock(water, seaTop(seaLevel));
    }

    static boolean higherWaterBlock(double water, int seaTop) {
        return Math.floor((float) water) > seaTop;
    }

    static void apply(short column, int cellWidth, double base, double seaLevel, BlockSample out) {
        apply(column, cellWidth, base, seaLevel, out, true);
    }

    private static void apply(short column, int cellWidth, double base, double seaLevel, BlockSample out, boolean table) {
        boolean wet = Double.isFinite(out.water);
        if (!out.owned || !Double.isFinite(out.height)) return;
        double height = seaLevel + aboveSea(column);
        int kind = kind(column);
        // A submerged apron can meet a sloping channel in the same block of water.
        // Keep its exact level and current even when the floor moves.
        if (table && (kind == LAND || kind == OPEN) && height < seaLevel && wet && out.landform == BlockSample.CHANNEL) {
            if (!higherWaterBlock(out.water, seaLevel) && (kind == OPEN || height > out.height)) {
                out.height = out.bed = height;
                out.correction = height - base;
                out.exactColumn = null;
            }
            return;
        }
        if (wet && out.water > seaLevel + RIVER_ABOVE_SEA) return;
        if (kind == LOWERED && (wet || height >= out.height)) return;
        boolean dry = flat(kind) || kind == LAND && height >= seaLevel;
        // New land lies at the water: nothing may roughen it afterwards. A probe with a base above everything asks for this alone.
        if (dry) out.distanceToWater = Math.min(out.distanceToWater, 1.0);
        if (kind == LAND || kind == RAISED) {
            if (!wet && !dry) return;
            if (!wet) height = Math.min(height, out.height + DRY_RISE);
            if (height <= out.height) return;
        }
        out.columnClass = 0;
        out.height = height;
        out.correction = height - base;
        out.absolute = true;
        out.exactColumn = null;
        out.water = dry ? Double.NaN : seaLevel;
        out.bed = dry ? Double.NaN : height;
        if (wet || kind != LAND) {
            out.landform = dry ? BlockSample.DELTA : kind == ARM ? BlockSample.DELTA_ARM : BlockSample.SEA;
            out.channelWidth = kind == ARM ? cellWidth : Double.NaN;
            out.stream = out.lake = out.relict = out.entrenched = -1;
            out.terraceLevel = 0;
            out.cliffBand = false;
            out.sideCut = 0.0;
            out.alluvium = 0.0;
        }
        if (!dry) out.distanceToWater = 0.0;
        out.relative = dry ? height : Double.NaN;
        out.floor = Double.NaN;
    }

    /** Columns in the making. Later deltas are laid over earlier ones. */
    static final class Builder {
        private static final class Cell {
            final short[] columns = new short[COLUMNS];
            int width, mouthX, mouthZ, window = -1;
            float apron;
            boolean traced, turned, named;

            void name(int x, int z) {
                mouthX = x;
                mouthZ = z;
                named = true;
            }
        }

        private final TreeMap<Long, Cell> cells = new TreeMap<>();
        private Cell last;
        private long lastKey;

        private static long key(int cellX, int cellZ) { return (long) cellZ << 32 | (cellX ^ Integer.MIN_VALUE) & 0xffffffffL; }

        short at(int x, int z) {
            var cell = cells.get(key(x >> CELL_BITS, z >> CELL_BITS));
            return cell == null ? 0 : cell.columns[inCell(x, z)];
        }

        /** The columns of the cell with this block, row by row, null without any. Not to be written. */
        short[] cell(int x, int z) {
            var cell = cells.get(key(x >> CELL_BITS, z >> CELL_BITS));
            return cell == null ? null : cell.columns;
        }

        int width(int x, int z) {
            var cell = cells.get(key(x >> CELL_BITS, z >> CELL_BITS));
            return cell == null ? 0 : cell.width;
        }

        /** @param armWidth width of the arm in blocks for {@link #ARM}, else not read */
        void put(int x, int z, short column, double armWidth) {
            put(x, z, column, armWidth, kind(column) == ARM);
        }

        void put(int x, int z, short column, double armWidth, boolean countWidth) {
            long key = key(x >> CELL_BITS, z >> CELL_BITS);
            // Columns come cell by cell.
            if (last == null || lastKey != key) {
                last = cells.computeIfAbsent(key, k -> new Cell());
                lastKey = key;
            }
            var cell = last;
            cell.columns[inCell(x, z)] = column;
            if (countWidth) cell.width = Math.max(cell.width, (int) Math.clamp(Math.round(armWidth), 1, 255));
        }

        /** Says for all cells where the river of this delta left its old coast, blocks. To be called once its columns are put. */
        Builder from(int mouthX, int mouthZ) {
            return from(mouthX, mouthZ, 0);
        }

        Builder from(int mouthX, int mouthZ, double apron) {
            return from(mouthX, mouthZ, apron, false);
        }

        Builder from(int mouthX, int mouthZ, double apron, boolean traced) {
            return from(mouthX, mouthZ, apron, traced, -1);
        }

        Builder from(int mouthX, int mouthZ, double apron, boolean traced, int stream) {
            for (var cell : cells.values()) {
                cell.name(mouthX, mouthZ);
                cell.window = stream;
                cell.apron = (float) apron;
                cell.traced = traced;
            }
            return this;
        }

        /**
         * Takes the cells of the later one as they are where it has none, so nothing may be put into either afterwards. A cell of both
         * belongs to the mouth of the later one.
         */
        void lay(Builder later) {
            last = null;
            later.cells.forEach((key, from) -> cells.merge(key, from, (below, above) -> {
                var both = new Cell();
                for (int i = 0; i < COLUMNS; i++) both.columns[i] = above.columns[i] != 0 ? above.columns[i] : below.columns[i];
                both.width = Math.max(below.width, above.width);
                both.mouthX = above.mouthX;
                both.mouthZ = above.mouthZ;
                both.named = above.named;
                both.window = above.window;
                both.apron = above.apron;
                both.traced = above.traced;
                both.turned = above.turned;
                return both;
            }));
        }

        boolean isEmpty() { return cells.isEmpty(); }

        // A fill can turn the last wet block at sea level into land beside a higher channel.
        // Seal it after the delta groups and tidal flats have agreed on which columns stay wet.
        int sealBanks(FluvialReader reader) {
            double sea = reader.h.seaLevel;
            int sealed = 0;
            var scratch = new BlockSample();
            for (var entry : cells.entrySet()) {
                long key = entry.getKey();
                int x0 = ((int) key ^ Integer.MIN_VALUE) << CELL_BITS, z0 = (int) (key >> 32) << CELL_BITS;
                if (!aboveSeaNearby(reader.v, x0, z0, sea)) continue;
                short[] codes = entry.getValue().columns;
                for (int i = 0; i < COLUMNS; i++) {
                    short code = codes[i];
                    int kind = kind(code);
                    if (kind != LAND && !flat(kind) || aboveSea(code) < 0) continue;
                    int x = x0 + i % CELL, z = z0 + i / CELL;
                    double height = sea + aboveSea(code);
                    double needed = Math.floor((float) GravelBar.seal(reader, x, z, height, scratch));
                    if (needed <= height) continue;
                    double rise = Math.ceil((needed - sea) / HEIGHT_QUANTUM) * HEIGHT_QUANTUM;
                    codes[i] = rise > HEIGHT_LIMIT ? 0 : encode(kind, rise);
                    sealed++;
                }
            }
            return sealed;
        }

        // A 16-block cell overlaps at most four index cells. The index includes the one-block seal.
        private static boolean aboveSeaNearby(ChannelVectors v, int x, int z, double sea) {
            for (int j = 0; j < CELL; j += CELL_MASK) for (int i = 0; i < CELL; i += CELL_MASK) {
                int cell = ColumnComposer.channelCell(v, x + i, z + j);
                if (cell < 0) continue;
                for (int q = v.cellStart[cell]; q < v.cellStart[cell + 1]; q++) {
                    if (v.water[v.cellSegment[q]] > sea + RIVER_ABOVE_SEA) return true;
                }
            }
            return false;
        }

        long bytes() { return cells.size() * (AdaptiveLeaves.arrayBytes(2L * COLUMNS) + 96L); }

        /** Tells every cell by its first block. */
        void forCells(java.util.function.BiConsumer<Integer, Integer> cell) {
            cells.keySet().forEach(key -> cell.accept(((int) (long) key ^ Integer.MIN_VALUE) << CELL_BITS, (int) (key >> 32) << CELL_BITS));
        }

        void mouths(MouthFloor plan) {
            cells.forEach((key, cell) -> plan.include(cell.mouthX, cell.mouthZ, cell.apron, cell.traced, cell.turned,
                ((int) (long) key ^ Integer.MIN_VALUE) << CELL_BITS, (int) (key >> 32) << CELL_BITS));
        }

        void extend(int x, int z, short code, int mouthX, int mouthZ) {
            boolean fresh = cell(x, z) == null;
            put(x, z, code, 1);
            if (fresh) last.name(mouthX, mouthZ);
        }

        void shoulder(int x, int z, short code, int mouthX, int mouthZ, double width, double span) {
            boolean fresh = cell(x, z) == null;
            put(x, z, code, span);
            if (fresh) {
                last.name(mouthX, mouthZ);
                if (width >= 12) last.apron = (float) width;
            }
        }

        boolean traced(int x, int z) {
            Cell cell = cells.get(key(x >> CELL_BITS, z >> CELL_BITS));
            return cell != null && cell.traced;
        }

        boolean belongs(int x, int z, int mouthX, int mouthZ) {
            Cell cell = cells.get(key(x >> CELL_BITS, z >> CELL_BITS));
            return cell != null && cell.mouthX == mouthX && cell.mouthZ == mouthZ;
        }

        boolean foreign(int x, int z, int mouthX, int mouthZ, int stream) {
            Cell cell = cells.get(key(x >> CELL_BITS, z >> CELL_BITS));
            if (cell == null || !cell.named) return false;
            // A window is named for its crossing of the raw coast, often upstream of the end.
            return cell.window >= 0 ? cell.window != stream : cell.mouthX != mouthX || cell.mouthZ != mouthZ;
        }

        void turn(int x, int z, short code, int mouthX, int mouthZ, double width, double span) {
            shoulder(x, z, code, mouthX, mouthZ, width, span);
            last.turned = true;
        }

        /** Null when no delta has changed anything. */
        DeltaColumns build() {
            return build(true);
        }

        DeltaColumns build(boolean riverTable) {
            cells.values().removeIf(cell -> {
                for (short column : cell.columns) if (column != 0) return false;
                return true;
            });
            if (cells.isEmpty()) return null;
            int[] at = new int[2 * cells.size()];
            short[] columns = new short[COLUMNS * cells.size()];
            byte[] widths = new byte[cells.size()];
            short[] cellMouths = new short[cells.size()];
            var mouths = new LinkedHashMap<Long, Short>();
            int k = 0;
            for (var entry : cells.entrySet()) {
                var cell = entry.getValue();
                at[2 * k] = (int) (long) entry.getKey() ^ Integer.MIN_VALUE;
                at[2 * k + 1] = (int) (entry.getKey() >> 32);
                System.arraycopy(cell.columns, 0, columns, k * COLUMNS, COLUMNS);
                widths[k] = (byte) cell.width;
                cellMouths[k++] = mouths.computeIfAbsent((long) cell.mouthZ << 32 | cell.mouthX & 0xffffffffL, mouth -> (short) mouths.size());
            }
            int[] of = new int[2 * mouths.size()];
            mouths.forEach((mouth, number) -> {
                of[2 * number] = (int) (long) mouth;
                of[2 * number + 1] = (int) (mouth >> 32);
            });
            return of(at, columns, widths, of, cellMouths, riverTable);
        }
    }

    @Override public boolean equals(Object other) {
        return other instanceof DeltaColumns that && Arrays.equals(cells, that.cells) && Arrays.equals(columns, that.columns)
            && Arrays.equals(widths, that.widths) && Arrays.equals(mouths, that.mouths) && Arrays.equals(cellMouths, that.cellMouths);
    }

    @Override public int hashCode() { return 31 * Arrays.hashCode(cells) + Arrays.hashCode(columns); }
}
