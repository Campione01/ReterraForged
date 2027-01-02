package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import java.util.List;

/**
 * What every place along a river has beside the width, depth and level of its vertices: grain, bars, the deepest line, both banks and an
 * island. The rows of a river begin at its first stored vertex and follow its stored line every {@link #ROW_BLOCKS} blocks; the last one
 * lies at the last vertex or just behind it. So the rows follow from the line, and only what stands in them is stored. Every river of
 * {@link ChannelVectors} has rows, relict and dry ones too.
 * <p>
 * Numbers run evenly between two rows, kinds hold for the nearer row. Left and right are seen downstream. A signed number counts from the
 * middle of the river, positive to the right: with downstream (dx, dz) in blocks the right side is (-dz, dx).
 * <p>
 * {@link #neutralColumns} reads like a landmass without a table. Immutable by convention.
 */
public final class RiverTable {
    /** Blocks between two rows, along the stored line. */
    public static final int ROW_BLOCKS = 4;
    /** Step of widths, depths and heights in a row, blocks. */
    public static final double FINE_BLOCKS = 1.0 / 8.0;
    /** Step of {@link #deepAt}, share of the half width. */
    public static final double DEEP_AT_SHARE = 1.0 / 127.0;
    /** Step of {@link #islandAt}, blocks. */
    public static final double ISLAND_AT_BLOCKS = 1.0 / 2.0;
    /** Step of {@link #islandHalf}, blocks. */
    public static final double ISLAND_HALF_BLOCKS = 1.0 / 4.0;
    /** Step of {@link #phase}, share of the length of a pool and its riffle. */
    public static final double PHASE_SHARE = 1.0 / 256.0;
    /** Value of a bank that leaves the ground as it is. */
    public static final int BANK_AS_GROUND = 255;
    /** Only with the shortRims header mark. An interrupted one-block bank retains its original side. */
    static final int SHORT_BANK = 254;
    static final double CREST_RISE = 1.95;

    /** Height in eighths to use in place of SHORT_BANK. Older tables use the full unsigned range. */
    static int rimHeight(boolean shortRims, double aboveWater) {
        return !shortRims ? SHORT_BANK : aboveWater >= CREST_RISE ? 8 : 0;
    }

    static int bank(byte[] side, int row, int rimHeight) {
        int value = side[row] & 255;
        return value == SHORT_BANK ? rimHeight : value;
    }
    /** Bit of {@link #islandTop}: trees stand on the island. */
    public static final int ISLAND_WOODED = 0x80;
    /** Bits of {@link #grain} and of {@link #causes} below their second value. */
    public static final int GRAIN_STRENGTH_SHIFT = ColumnClass.GRAIN_BITS, CAUSE_RIGHT_SHIFT = 4;

    /** What shaped a bank, see {@link #causes}. */
    public static final int CAUSE_NONE = 0;
    public static final int CAUSE_BAR = 1;
    public static final int CAUSE_SCAR = 2;
    public static final int CAUSE_ROOTS = 3;
    public static final int CAUSE_SPIT = 4;
    public static final int CAUSE_WATERING_PLACE = 5;
    public static final int CAUSE_ROCK = 6;
    public static final int CAUSE_SLUMP = 7;

    /** The columns of a table in the order they are stored and hashed in. Those of the second island are there or not there together. */
    public enum Column {
        GRAIN("riverGrain"),
        BAR_LEFT("riverBarLeft"),
        BAR_RIGHT("riverBarRight"),
        DEEP_AT("riverDeepAt"),
        DEEP_BY("riverDeepBy"),
        BANK_LEFT("riverBankLeft"),
        BANK_RIGHT("riverBankRight"),
        CAUSES("riverCauses"),
        ISLAND_AT("riverIslandAt"),
        ISLAND_HALF("riverIslandHalf"),
        ISLAND_TOP("riverIslandTop"),
        REACH("riverReach"),
        PHASE("riverPhase"),
        SCROLL("riverScroll"),
        ISLAND2_AT("riverIsland2At"),
        ISLAND2_HALF("riverIsland2Half"),
        ISLAND2_TOP("riverIsland2Top");

        private final String storedName;

        Column(String storedName) { this.storedName = storedName; }

        /** Name of the column in the vectors file. */
        public String storedName() { return storedName; }

        /** Whether it belongs to the second island. */
        public boolean second() { return this.compareTo(SCROLL) > 0; }

        /** Whether it can change a height. The others name what is there. */
        boolean shapes() { return this != GRAIN && this != REACH; }
    }

    /** First row of every river, then the number of all rows. */
    public final int[] start;
    /** Grain of the bed in the three low bits, its strength in the next three, both as in {@link ColumnClass}. */
    public final byte[] grain;
    /** Width of the shallow at each edge, {@link #FINE_BLOCKS}, unsigned. */
    public final byte[] barLeft, barRight;
    /** Where the deepest line runs, {@link #DEEP_AT_SHARE}, signed. */
    public final byte[] deepAt;
    /** How much deeper the bed lies than the depth of the vertices says, {@link #FINE_BLOCKS}, signed. */
    public final byte[] deepBy;
    /** Original banks for water, seal and features. Only the dry profile reads the graded tops. */
    public final byte[] bankLeft, bankRight;
    /** What shaped the left bank in the four low bits, the right bank in the others. */
    public final byte[] causes;
    /** Middle of the island, {@link #ISLAND_AT_BLOCKS}, signed. */
    public final byte[] islandAt;
    /** Half its width, {@link #ISLAND_HALF_BLOCKS}, unsigned, 0 without an island. */
    public final byte[] islandHalf;
    /** Its height over the water in the seven low bits, {@link #FINE_BLOCKS}, and {@link #ISLAND_WOODED}. */
    public final byte[] islandTop;
    /** Kind of the reach: a place of {@link ColumnClass} up to {@link ColumnClass#PLACE_DRY_BED}. */
    public final byte[] reach;
    /** Where the row lies between two pools, {@link #PHASE_SHARE}, unsigned. */
    public final byte[] phase;
    /** Strength of the scroll bars, signed by the side they lie on. */
    public final byte[] scroll;
    /** The same three of a second island beside the first, null in a landmass without one. */
    public final byte[] island2At, island2Half, island2Top;
    public final RiverTypes types;

    private final byte[][] columns;

    private RiverTable(int[] start, byte[][] columns, RiverTypes types) {
        this(start, columns, types, false);
    }

    private RiverTable(int[] start, byte[][] columns, RiverTypes types, boolean graded) {
        this.start = start;
        this.columns = columns;
        this.types = types;
        this.grain = columns[Column.GRAIN.ordinal()];
        this.barLeft = columns[Column.BAR_LEFT.ordinal()];
        this.barRight = columns[Column.BAR_RIGHT.ordinal()];
        this.deepAt = columns[Column.DEEP_AT.ordinal()];
        this.deepBy = columns[Column.DEEP_BY.ordinal()];
        this.bankLeft = graded ? BankHandover.rims(leftTop(), start) : leftTop();
        this.bankRight = graded ? BankHandover.rims(rightTop(), start) : rightTop();
        this.causes = columns[Column.CAUSES.ordinal()];
        this.islandAt = columns[Column.ISLAND_AT.ordinal()];
        this.islandHalf = columns[Column.ISLAND_HALF.ordinal()];
        this.islandTop = columns[Column.ISLAND_TOP.ordinal()];
        this.reach = columns[Column.REACH.ordinal()];
        this.phase = columns[Column.PHASE.ordinal()];
        this.scroll = columns[Column.SCROLL.ordinal()];
        boolean second = columns.length > Column.ISLAND2_AT.ordinal();
        this.island2At = second ? columns[Column.ISLAND2_AT.ordinal()] : null;
        this.island2Half = second ? columns[Column.ISLAND2_HALF.ordinal()] : null;
        this.island2Top = second ? columns[Column.ISLAND2_TOP.ordinal()] : null;
    }

    /**
     * First row of every river for the stored lines, then the number of all rows. A river without a segment has none.
     *
     * @param vertexStart as {@link ChannelVectors#start}
     * @param x           of the vertices, blocks
     * @param z           of the vertices, blocks
     * @throws IllegalArgumentException if a line has no finite length
     */
    public static int[] rowStarts(int[] vertexStart, float[] x, float[] z) {
        return starts(vertexStart, x, z, null);
    }

    // Foreign rows are checked in place, without allocating another directory.
    void requireLines(ChannelVectors lines) {
        if (start.length != lines.start.length || start[0] != 0) throw new IllegalArgumentException("river table starts");
        starts(lines.start, lines.x, lines.z, start);
        for (byte[] column : columns) {
            if (column.length != rows()) throw new IllegalArgumentException("river table row count");
        }
    }

    private static int[] starts(int[] vertexStart, float[] x, float[] z, int[] expected) {
        int[] rows = expected == null ? new int[vertexStart.length] : expected;
        for (int s = 0; s + 1 < vertexStart.length; s++) {
            int first = vertexStart[s], last = vertexStart[s + 1] - 1;
            double length = 0.0;
            for (int q = first + 1; q <= last; q++) {
                double dx = (double) x[q] - x[q - 1], dz = (double) z[q] - z[q - 1];
                length += Math.sqrt(dx * dx + dz * dz);
            }
            if (!Double.isFinite(length)) throw new IllegalArgumentException("length of river " + s);
            double next = rows[s] + (last > first ? Math.max(1.0, Math.ceil(length / ROW_BLOCKS)) + 1.0 : 0.0);
            if (next > Integer.MAX_VALUE - 8) throw new IllegalArgumentException("too many rows of rivers");
            if (expected == null) rows[s + 1] = (int) next;
            else if (expected[s + 1] != (int) next) throw new IllegalArgumentException("river table rows for stream " + s);
        }
        return rows;
    }

    /**
     * The table of these stored lines. The arrays are taken as they are, not copied. Refuses what no writer makes.
     *
     * @param columns in the order of {@link Column}, with or without those of the second island, one entry a row
     */
    public static RiverTable of(int[] vertexStart, float[] x, float[] z, byte[][] columns, int[] firstTypeRow, byte[] type, byte[] typeStrength) {
        return of(vertexStart, x, z, columns, firstTypeRow, type, typeStrength, false);
    }

    private static RiverTable of(int[] vertexStart, float[] x, float[] z, byte[][] columns, int[] firstTypeRow,
                                 byte[] type, byte[] typeStrength, boolean graded) {
        int[] start = rowStarts(vertexStart, x, z);
        int rows = start[start.length - 1];
        if (columns.length != Column.ISLAND2_AT.ordinal() && columns.length != Column.values().length) {
            throw new IllegalArgumentException("columns of the river table");
        }
        for (byte[] column : columns) {
            if (column.length != rows) throw new IllegalArgumentException("river table of " + column.length + " rows for lines of " + rows);
        }
        var table = new RiverTable(start, columns, RiverTypes.of(start, firstTypeRow, type, typeStrength), graded);
        for (int row = 0; row < rows; row++) {
            int grain = table.grain[row] & 0xff, causes = table.causes[row] & 0xff;
            if ((grain & (1 << GRAIN_STRENGTH_SHIFT) - 1) > ColumnClass.GRAIN_MUD || grain >> GRAIN_STRENGTH_SHIFT > ColumnClass.STRENGTH_MAX
                || (causes & (1 << CAUSE_RIGHT_SHIFT) - 1) > CAUSE_SLUMP || causes >> CAUSE_RIGHT_SHIFT > CAUSE_SLUMP
                || (table.reach[row] & 0xff) > ColumnClass.PLACE_DRY_BED || table.deepAt[row] == Byte.MIN_VALUE) {
                throw new IllegalArgumentException("row " + row + " of the river table");
            }
        }
        return table;
    }

    /** Decode and bind in one operation. The row starts are derived once from the very lines being returned. */
    public static ChannelVectors attach(ChannelVectors lines, byte[][] columns, int[] firstTypeRow, byte[] type, byte[] strength) {
        return attach(lines, columns, firstTypeRow, type, strength, false);
    }

    /** Restore the untouched rim once when opening a marked product. */
    public static ChannelVectors attach(ChannelVectors lines, byte[][] columns, int[] firstTypeRow, byte[] type, byte[] strength,
                                        boolean softWaters) {
        return lines.withBoundTable(of(lines.start, lines.x, lines.z, columns, firstTypeRow, type, strength, softWaters));
    }

    byte[] leftTop() { return columns[Column.BANK_LEFT.ordinal()]; }
    byte[] rightTop() { return columns[Column.BANK_RIGHT.ordinal()]; }

    /**
     * Columns without a second island that read like a landmass without a table, for a writer to fill.
     *
     * @param freeboard {@link ReadParameters#freeboard}, blocks
     */
    static byte[][] neutralColumns(int rows, double freeboard) {
        return neutralColumns(rows, freeboard, Column.ISLAND2_AT.ordinal());
    }

    private static byte[][] neutralColumns(int rows, double freeboard, int count) {
        byte[][] columns = new byte[count][rows];
        for (Column column : Column.values()) {
            byte neutral = neutral(column, freeboard);
            if (neutral != 0) Arrays.fill(columns[column.ordinal()], neutral);
        }
        return columns;
    }

    /** The value of a column that reads like a landmass without a table. */
    private static byte neutral(Column column, double freeboard) {
        if (column != Column.BANK_LEFT && column != Column.BANK_RIGHT) return 0;
        double bank = freeboard / FINE_BLOCKS;
        if (!(bank >= 0.0 && bank < BANK_AS_GROUND) || bank != Math.rint(bank)) {
            throw new IllegalArgumentException("a bank of " + freeboard + " blocks has no value in the river table");
        }
        return (byte) bank;
    }

    /**
     * Whether the rows give two rivers of the same line the same bed, banks and islands. Without a table a river counts as neutral.
     *
     * @param freeboard {@link ReadParameters#freeboard} of both landmasses, blocks
     */
    static boolean sameShape(ChannelVectors a, int streamA, ChannelVectors b, int streamB, double freeboard) {
        RiverTable tableA = a.table, tableB = b.table;
        if (tableA == tableB && (tableA == null || streamA == streamB)) return true;
        int fromA = tableA == null ? 0 : tableA.start[streamA], fromB = tableB == null ? 0 : tableB.start[streamB];
        int rows = tableA == null ? tableB.start[streamB + 1] - fromB : tableA.start[streamA + 1] - fromA;
        if (tableA != null && tableB != null && tableB.start[streamB + 1] - fromB != rows) return false;
        if (rows > 0) {
            int pa = tableA == null ? -1 : tableA.types.pieceAt(fromA);
            int pb = tableB == null ? -1 : tableB.types.pieceAt(fromB);
            for (int row = 0; row < rows; row++) {
                if (pa >= 0 && pa + 1 < tableA.types.firstRow().length && tableA.types.firstRow()[pa + 1] == fromA + row) pa++;
                if (pb >= 0 && pb + 1 < tableB.types.firstRow().length && tableB.types.firstRow()[pb + 1] == fromB + row) pb++;
                if ((pa < 0 ? 0 : tableA.types.type()[pa]) != (pb < 0 ? 0 : tableB.types.type()[pb])) return false;
            }
        }
        for (Column column : Column.values()) {
            if (!column.shapes()) continue;
            byte neutral = neutral(column, freeboard);
            byte[] valuesA = values(tableA, column), valuesB = values(tableB, column);
            for (int row = 0; row < rows; row++) {
                if ((valuesA == null ? neutral : valuesA[fromA + row]) != (valuesB == null ? neutral : valuesB[fromB + row])) return false;
            }
        }
        return true;
    }

    private static byte[] values(RiverTable table, Column column) {
        return table == null || column.ordinal() >= table.columns.length ? null : table.columns[column.ordinal()];
    }

    /** The table that changes nothing. */
    static RiverTable neutral(ChannelVectors vectors, double freeboard) {
        int[] start = rowStarts(vectors.start, vectors.x, vectors.z);
        return new RiverTable(start, neutralColumns(start[start.length - 1], freeboard), RiverTypes.neutral(start));
    }

    /**
     * The form as this JVM stores it: with a river table where one of the {@link RiverPieces} that are on needs it, else the form itself. To
     * be called on the coordinator when the lines are final.
     */
    public static StoredForm lay(StoredForm form) {
        return lay(form, List.of(), SolveControl.NONE);
    }

    public static StoredForm lay(StoredForm form, List<ChannelNetwork.Stream> rivers) {
        return lay(form, rivers, SolveControl.NONE);
    }

    public static StoredForm lay(StoredForm form, SolveControl control) {
        return lay(form, List.of(), control);
    }

    public static StoredForm lay(StoredForm form, ChannelNetwork network, HydrologyInput input) {
        return lay(form, network.streams, input.control, network, input.erosion.threads, input.threadFactory, input);
    }

    /** Both packs came from the same network. Incision can pin extra vertices between the two packs. */
    static StoredForm reference(StoredForm before, StoredForm formed, ChannelNetwork network, HydrologyInput input) {
        var a = before.vectors;
        var b = formed.vectors;
        if (b.table == null) return before;
        if (b.hasDryRivers() || !Arrays.equals(a.start, b.start) || !Arrays.equals(a.x, b.x) || !Arrays.equals(a.z, b.z)) {
            return lay(before, network, input);
        }
        // Only the rows are shared. The reference keeps its own shoulders, index, water and ground.
        var reference = before.withTableVectors(a.withBoundTable(b.table));
        reference.header.read.poolLips = formed.header.read.poolLips;
        reference.header.read.riffleFronts = formed.header.read.riffleFronts;
        return reference;
    }

    public static StoredForm lay(StoredForm form, List<ChannelNetwork.Stream> rivers, SolveControl control) {
        return lay(form, rivers, control, null, 1, null);
    }

    /** Coordinator only. The solve owns the rows until its frozen product takes them over. */
    static StoredForm lay(StoredForm form, List<ChannelNetwork.Stream> rivers, SolveControl control,
                          ChannelNetwork network, int threads, java.util.concurrent.ThreadFactory factory) {
        return lay(form, rivers, control, network, threads, factory, null);
    }

    private static StoredForm lay(StoredForm form, List<ChannelNetwork.Stream> rivers, SolveControl control,
                                  ChannelNetwork network, int threads, java.util.concurrent.ThreadFactory factory,
                                  HydrologyInput input) {
        if (!RiverPieces.table()) return form;
        var rock = input == null ? null : input.paleRock;
        var lease = control.riverLease();
        var v = form.vectors;
        long index = AdaptiveLeaves.arrayBytes(4L * v.start.length);
        lease.reserveRequired(PART, index);
        int[] start = rowStarts(v.start, v.x, v.z);
        lease.allocated(PART, index);
        int rows = start[start.length - 1];
        boolean typed = RiverPieces.TYPES.on() && !rivers.isEmpty();
        int pieces = typed ? RiverTypes.count(start, v, rivers) : RiverTypes.count(start);
        int count = typed && RiverRows.secondIsland(rivers) ? Column.values().length : Column.ISLAND2_AT.ordinal();
        long data = columnBytes(count, rows, pieces);
        lease.reserveRequired(PART, data);
        var types = typed ? RiverTypes.of(start, v, rivers, pieces) : RiverTypes.neutral(start, pieces);
        RiverTable table = new RiverTable(start, neutralColumns(rows, form.header.read.freeboard, count), types);
        lease.allocated(PART, data);
        var land = input == null ? BankMarks.Land.UNKNOWN : new BankMarks.Land(form, input.baseElevation, input.climateRunoff);
        if (typed) RiverRows.write(table, v, rivers, network, threads, factory, control, null, land);
        if (network != null && RiverPieces.LAKES.on()) LakeOutletSill.rows(table, v, network);
        var laid = form.withTableVectors(v.withBoundTable(table));
        // Check pale rock against the finished depth, including the lake sill. Only rejected rivers need new rows.
        if (typed && rock != null && rivers.stream().anyMatch(s -> s.kinds != null && s.kinds.needsBedContact())) {
            long scratch = bedContactBytes(pieces);
            lease.reserveRequired(PART, scratch);
            try {
                var confirmed = RiverTypes.finish(start, laid, rivers, pieces, rock, lease);
                if (!types.equals(confirmed)) {
                    var corrected = new RiverTable(start, table.columns, confirmed);
                    RiverRows.write(corrected, v, rivers, network, threads, factory, control, types, land);
                    if (network != null && RiverPieces.LAKES.on()) LakeOutletSill.rows(corrected, v, network);
                    laid = form.withTableVectors(v.withBoundTable(corrected));
                }
            } finally {
                lease.releaseReserved(PART, scratch);
            }
        }
        if (typed) {
            if (RiverPieces.MOUTHS.on()) laid = DryRivers.lay(laid, rivers, control);
            laid = RiverSteps.finish(laid);
            RiverRows.grade(laid.vectors);
            if (laid.header.read.softWaters) {
                BankHandover.write(laid, input == null ? null : input.baseElevation, network == null ? 0 : network.params.seed, lease);
            }
        }
        // Only finished grades have pool ends. A reader used to test bed contact
        // earlier in the solve must not supply the finished profile from its cache.
        laid.header.read.poolLips |= RiverPieces.POOL_LIPS.on();
        laid.header.read.riffleFronts |= typed && laid.header.read.poolLips && RiverPieces.riffleFronts();
        return laid;
    }

    // One contact probe serves every karst piece while the second type table is live.
    static long bedContactBytes(int pieces) {
        return RiverTypes.arrayBytes(pieces) + 512 + FluvialReader.PointDetail.SAMPLE_BYTES;
    }

    /** The columns as stored, in the order of {@link Column}, one entry a row. Not to be written. */
    public byte[][] columns() { return columns; }

    /** Number of rows of all rivers. */
    public int rows() { return start[start.length - 1]; }

    /** Retained bytes with the array headers, the types included. */
    public long bytes() {
        return AdaptiveLeaves.arrayBytes(4L * start.length) + columnBytes(columns.length, rows(), types.firstRow().length) + rimBytes();
    }

    /** Named part of the solve lease, shared with the owner of the frozen columns. */
    public static final String PART = "river-table";

    private static long columnBytes(int count, int rows, int pieces) {
        return directoryBytes(count) + count * AdaptiveLeaves.arrayBytes(rows) + RiverTypes.arrayBytes(pieces);
    }

    private static long directoryBytes(int count) { return 224 + AdaptiveLeaves.arrayBytes(8L * count); }

    /** The part of {@link #bytes} beside the stored arrays: both objects, the list of the columns and the first rows. */
    public long derivedBytes() { return directoryBytes(columns.length) + AdaptiveLeaves.arrayBytes(4L * start.length) + rimBytes(); }

    private long rimBytes() {
        return ((bankLeft == leftTop() ? 0 : 1) + (bankRight == rightTop() ? 0 : 1)) * AdaptiveLeaves.arrayBytes(rows());
    }

    @Override public boolean equals(Object other) {
        return other instanceof RiverTable that && Arrays.equals(start, that.start) && Arrays.deepEquals(columns, that.columns)
            && types.equals(that.types);
    }

    @Override public int hashCode() { return 31 * Arrays.deepHashCode(columns) + types.hashCode(); }
}
