package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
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

    private DeltaColumns(int[] cells, short[] columns, byte[] widths) {
        this.cells = cells;
        this.columns = columns;
        this.widths = widths;
    }

    /** The columns of a stored form. The arrays are taken as they are, not copied. Refuses what no writer makes. */
    public static DeltaColumns of(int[] cells, short[] columns, byte[] widths) {
        int count = cells.length / 2;
        if (count == 0 || cells.length % 2 != 0 || widths.length != count || columns.length != Math.multiplyExact(count, COLUMNS)) {
            throw new IllegalArgumentException("delta columns");
        }
        for (int k = 1; k < count; k++) {
            if (order(cells, k - 1, cells[2 * k], cells[2 * k + 1]) >= 0) throw new IllegalArgumentException("delta cells not ascending");
        }
        for (short column : columns) {
            if ((column & KIND_MASK) == NONE && column != 0) throw new IllegalArgumentException("delta column without a kind");
        }
        return new DeltaColumns(cells, columns, widths);
    }

    /** Cell coordinates as stored: x, z of every cell, ascending by z, then x. Not to be written. */
    public int[] cells() { return cells; }

    /** The columns as stored, {@link #CELL} x {@link #CELL} per cell. Not to be written. */
    public short[] columns() { return columns; }

    /** Widest arm per cell in blocks, unsigned, as stored. Not to be written. */
    public byte[] widths() { return widths; }

    public int cellCount() { return widths.length; }

    /** Retained bytes with the array headers. */
    public long bytes() { return bytes(widths.length); }

    static long bytes(int cells) {
        return 48 + AdaptiveLeaves.arrayBytes(8L * cells) + AdaptiveLeaves.arrayBytes(2L * COLUMNS * cells) + AdaptiveLeaves.arrayBytes(cells);
    }

    private static int order(int[] cells, int k, int x, int z) {
        int byZ = Integer.compare(cells[2 * k + 1], z);
        return byZ != 0 ? byZ : Integer.compare(cells[2 * k], x);
    }

    /** Number of a cell, or -1. */
    private int find(int cellX, int cellZ) {
        int from = 0, to = widths.length - 1;
        while (from <= to) {
            int middle = (from + to) >>> 1, order = order(cells, middle, cellX, cellZ);
            if (order == 0) return middle;
            if (order < 0) from = middle + 1;
            else to = middle - 1;
        }
        return -1;
    }

    private static int inCell(int x, int z) { return (z & CELL_MASK) * CELL + (x & CELL_MASK); }

    static short encode(int kind, double aboveSea) {
        double height = Math.clamp(aboveSea, -HEIGHT_LIMIT, HEIGHT_LIMIT);
        return (short) (Math.round(height / HEIGHT_QUANTUM) << KIND_BITS | kind);
    }

    static int kind(short column) { return column & KIND_MASK; }

    static double aboveSea(short column) { return (column >> KIND_BITS) * HEIGHT_QUANTUM; }

    /** The stored column of a block, 0 where there is none. */
    short at(int x, int z) {
        int cell = find(x >> CELL_BITS, z >> CELL_BITS);
        return cell < 0 ? 0 : columns[cell * COLUMNS + inCell(x, z)];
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
        return at(x, z) != 0 && !(facts.waterTopY() != Round6Contracts.NO_Y && facts.waterTopY() > Math.floor(seaLevel));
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
            out.deltaCell = find(cellX, cellZ);
            out.deltaSource = identity;
            out.deltaCellX = cellX;
            out.deltaCellZ = cellZ;
        }
        if (out.deltaCell < 0) return;
        short column = columns[out.deltaCell * COLUMNS + inCell(x, z)];
        if (column != 0) apply(column, widths[out.deltaCell] & 0xff, base, seaLevel, out);
    }

    static void apply(short column, int cellWidth, double base, double seaLevel, BlockSample out) {
        boolean wet = Double.isFinite(out.water);
        if (!out.owned || !Double.isFinite(out.height) || wet && out.water > seaLevel + RIVER_ABOVE_SEA) return;
        double height = seaLevel + aboveSea(column);
        int kind = kind(column);
        boolean dry = kind == LAND && height >= seaLevel;
        // New land lies at the water: nothing may roughen it afterwards. A probe with a base above everything asks for this alone.
        if (dry) out.distanceToWater = Math.min(out.distanceToWater, 1.0);
        if (kind == LAND) {
            if (!wet && !dry) return;
            if (!wet) height = Math.min(height, out.height + DRY_RISE);
            if (height <= out.height) return;
        }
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
            int width;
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
            long key = key(x >> CELL_BITS, z >> CELL_BITS);
            // Columns come cell by cell.
            if (last == null || lastKey != key) {
                last = cells.computeIfAbsent(key, k -> new Cell());
                lastKey = key;
            }
            var cell = last;
            cell.columns[inCell(x, z)] = column;
            if (kind(column) == ARM) cell.width = Math.max(cell.width, (int) Math.clamp(Math.round(armWidth), 1, 255));
        }

        /** Takes the cells of the later one as they are where it has none, so nothing may be put into either afterwards. */
        void lay(Builder later) {
            last = null;
            later.cells.forEach((key, from) -> cells.merge(key, from, (below, above) -> {
                var both = new Cell();
                for (int i = 0; i < COLUMNS; i++) both.columns[i] = above.columns[i] != 0 ? above.columns[i] : below.columns[i];
                both.width = Math.max(below.width, above.width);
                return both;
            }));
        }

        boolean isEmpty() { return cells.isEmpty(); }

        long bytes() { return cells.size() * (AdaptiveLeaves.arrayBytes(2L * COLUMNS) + 96L); }

        /** Tells every cell by its first block. */
        void forCells(java.util.function.BiConsumer<Integer, Integer> cell) {
            cells.keySet().forEach(key -> cell.accept(((int) (long) key ^ Integer.MIN_VALUE) << CELL_BITS, (int) (key >> 32) << CELL_BITS));
        }

        /** Null when no delta has changed anything. */
        DeltaColumns build() {
            cells.values().removeIf(cell -> {
                for (short column : cell.columns) if (column != 0) return false;
                return true;
            });
            if (cells.isEmpty()) return null;
            int[] at = new int[2 * cells.size()];
            short[] columns = new short[COLUMNS * cells.size()];
            byte[] widths = new byte[cells.size()];
            int k = 0;
            for (var entry : cells.entrySet()) {
                at[2 * k] = (int) (long) entry.getKey() ^ Integer.MIN_VALUE;
                at[2 * k + 1] = (int) (entry.getKey() >> 32);
                System.arraycopy(entry.getValue().columns, 0, columns, k * COLUMNS, COLUMNS);
                widths[k++] = (byte) entry.getValue().width;
            }
            return of(at, columns, widths);
        }
    }

    @Override public boolean equals(Object other) {
        return other instanceof DeltaColumns that && Arrays.equals(cells, that.cells) && Arrays.equals(columns, that.columns)
            && Arrays.equals(widths, that.widths);
    }

    @Override public int hashCode() { return 31 * Arrays.hashCode(cells) + Arrays.hashCode(columns); }
}
