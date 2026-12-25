package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import java.util.stream.IntStream;

/**
 * What stands around a river mouth before its delta, column by column in cells of {@link DeltaColumns#CELL} blocks, as the reader
 * gives it on the raw ground between the nodes. Cells are read when they are first asked for.
 */
final class DeltaToday {
    /** Sea or a bed below it that may be raised. */
    static final byte SEA = 0;
    static final byte DRY = 1;
    /** The widened end of the delta's own river, on raw ground below the sea or above it. It is filled up again beside the arms. */
    static final byte MOUTH_SEA = 2, MOUTH_LAND = 3;
    /** Another river, a lake, or the own river where it still stands above the sea. The delta must neither change it nor cut it off. */
    static final byte WATER = 4;
    /** Not for this landmass to change, or dry ground at a lake head that has to stay as it is. */
    static final byte OTHER_DRY = 5, OTHER_SEA = 6;
    /** The dug mouth reaches this far beyond the river's own width, and begins this far down its line, blocks. */
    private static final double MOUTH_MARGIN = 6.0;

    /** Wavelengths of the shore's noise in blocks, and their weights. */
    private static final double[] ROUGH_WAVES = {90.0, 34.0, 12.0}, ROUGH_WEIGHTS = {0.75, 0.35, 0.12};
    /** The noise of the shore is never greater than this. */
    static final double ROUGHEST = DeltaNoise.GAIN * Arrays.stream(ROUGH_WEIGHTS).sum();
    /** Between a block and the nearest middle of a square of {@link DeltaSea#SQUARE} blocks, half as many along x and z each, it differs by less. */
    static final double ROUGH_BETWEEN = DeltaSea.SQUARE * IntStream.range(0, ROUGH_WAVES.length)
        .mapToDouble(wave -> DeltaNoise.steepest(ROUGH_WAVES[wave], ROUGH_WEIGHTS[wave])).sum();

    private static final int SIDE = DeltaColumns.CELL;

    static final class Cell {
        /** Ground or bed, blocks. */
        final float[] height = new float[DeltaColumns.COLUMNS];
        final byte[] kind = new byte[DeltaColumns.COLUMNS];
        /** Least height of a column of {@link #SEA}, infinite without one. */
        float lowest = Float.POSITIVE_INFINITY;
        /** Whether the delta may change any column, and whether there is any of the old mouth. */
        boolean open, mouth;
    }

    /** Bytes of a cell and of what is kept about it before it is read. */
    static long cellBytes() { return 40 + AdaptiveLeaves.arrayBytes(4L * DeltaColumns.COLUMNS) + AdaptiveLeaves.arrayBytes(DeltaColumns.COLUMNS); }

    static boolean wet(byte kind) { return kind != DRY && kind != OTHER_DRY; }

    /** Whether new land may lie here, and counts what it covers of the sea. */
    static boolean sea(byte kind) { return kind == SEA || kind == MOUTH_SEA; }

    static boolean mouth(byte kind) { return kind == MOUTH_SEA || kind == MOUTH_LAND; }

    private final DeltaSea sea;
    private final FluvialReader reader;
    private final double seaLevel;
    /** The lake heads of the solve with their lakes. No column that touches them may change. */
    private final Q4PlacementGate.RillIndex kept;
    private final DeltaColumns.Builder earlier;
    /** The delta's own river from above its widened end to its last vertex, and half its width there. */
    private final DeltaLines.Line mouth;
    private final double[] mouthHalf;
    private final double minX, minZ, maxX, maxZ;
    private final long seed;
    private final Cell[] cells;
    /** Per cell what {@link #openSea} has found, 0 before it is asked. */
    private final float[] openSea;
    private final int side;
    private final BlockSample sample = new BlockSample();
    private final double[] raw = new double[DeltaColumns.COLUMNS], ground = new double[DeltaColumns.COLUMNS];
    private final boolean[] mine = new boolean[DeltaColumns.COLUMNS];

    DeltaToday(DeltaSea sea, FluvialReader reader, double seaLevel, Q4PlacementGate.RillIndex kept, DeltaColumns.Builder earlier,
               DeltaLines.Line mouth, double[] mouthHalf, long seed) {
        this.sea = sea;
        this.reader = reader;
        this.seaLevel = seaLevel;
        this.kept = kept;
        this.earlier = earlier;
        this.mouth = mouth;
        this.mouthHalf = mouthHalf;
        this.seed = seed;
        double margin = Arrays.stream(mouthHalf).max().orElse(0.0) + MOUTH_MARGIN;
        minX = Arrays.stream(mouth.x).min().orElse(0.0) - margin;
        minZ = Arrays.stream(mouth.z).min().orElse(0.0) - margin;
        maxX = Arrays.stream(mouth.x).max().orElse(0.0) + margin;
        maxZ = Arrays.stream(mouth.z).max().orElse(0.0) + margin;
        this.side = sea.blocks / SIDE;
        this.cells = new Cell[side * side];
        this.openSea = new float[side * side];
    }

    /** The cell if it was asked for before, else null. */
    Cell known(int i, int j) { return cells[j * side + i]; }

    Cell cell(int i, int j) {
        var cell = cells[j * side + i];
        return cell != null ? cell : (cells[j * side + i] = read(sea.x0 + i * SIDE, sea.z0 + j * SIDE));
    }

    /**
     * How deep the sea of a cell is at most, by its nodes and without reading its columns.
     *
     * @return no more than the height of any column, blocks, or NaN when the cell may hold anything but {@link #SEA} of ours that also counts
     *         as water once its height is stored in steps of {@link DeltaColumns#HEIGHT_QUANTUM}
     */
    double openSea(int i, int j) {
        int at = j * side + i;
        if (openSea[at] == 0f) openSea[at] = deepest(sea.x0 + i * SIDE, sea.z0 + j * SIDE);
        return openSea[at];
    }

    private float deepest(int x0, int z0) {
        int x1 = x0 + SIDE - 1, z1 = z0 + SIDE - 1;
        boolean mouth = x1 >= minX && x0 <= maxX && z1 >= minZ && z0 <= maxZ;
        if (mouth || !kept.isEmpty() || earlier.cell(x0, z0) != null) return Float.NaN;
        double[] raw = new double[2], ground = new double[2], change = new double[2];
        if (!sea.ownNodes(x0, z0, SIDE, raw, ground) || !reader.changesOnly(x0, z0, x1, z1, change)) return Float.NaN;
        // A column that the landmass does not own keeps the ground between the nodes.
        double lowest = Math.min(ground[0], raw[0] + change[0]), highest = Math.max(ground[1], raw[1] + change[1]);
        return highest < seaLevel - 2 * DeltaColumns.HEIGHT_QUANTUM ? Math.nextDown((float) (lowest - DeltaShape.ROUNDING)) : Float.NaN;
    }

    /** Fills n x n points with the noise of the shore and of the plain. Other seeds than those of the arms. */
    void noise(double x, double z, double step, int n, float[] rough, float[] flat) {
        shoreNoise(x, z, step, n, rough);
        plainNoise(x, z, step, n, flat);
    }

    void shoreNoise(double x, double z, double step, int n, float[] rough) {
        Arrays.fill(rough, 0f);
        for (int wave = 0; wave < ROUGH_WAVES.length; wave++) {
            DeltaNoise.add(rough, x, z, step, n, seed + 1 + wave, ROUGH_WAVES[wave], ROUGH_WEIGHTS[wave]);
        }
    }

    void plainNoise(double x, double z, double step, int n, float[] flat) {
        Arrays.fill(flat, 0f);
        DeltaNoise.add(flat, x, z, step, n, seed + 4, 61.0, 0.5);
        DeltaNoise.add(flat, x, z, step, n, seed + 5, 23.0, 0.5);
    }

    private Cell read(int x0, int z0) {
        var cell = new Cell();
        sea.columns(x0, z0, SIDE, raw, ground, mine);
        short[] before = earlier.cell(x0, z0);
        for (int at = 0; at < DeltaColumns.COLUMNS; at++) {
            double height = read(cell, at, x0 + at % SIDE, z0 + at / SIDE);
            if (before != null && before[at] != 0 && mine[at]) lay(before[at], height, cell, at);
            byte kind = cell.kind[at];
            if (kind == SEA) cell.lowest = Math.min(cell.lowest, cell.height[at]);
            cell.open |= DeltaLand.changes(kind, cell.height[at] - seaLevel);
            cell.mouth |= mouth(kind);
        }
        return cell;
    }

    /** A column without the deltas before this one. Gives its height before it is rounded. */
    private double read(Cell cell, int at, int x, int z) {
        double height = ground[at];
        if (mine[at]) {
            reader.sampleGround(x, z, raw[at], sample);
            if (sample.owned) height = sample.height;
        }
        byte kind;
        if (!mine[at]) kind = height < seaLevel ? OTHER_SEA : OTHER_DRY;
        else if (!sample.owned) kind = height < seaLevel ? SEA : DRY;
        else if (kept.touches(x, z)) kind = Double.isFinite(sample.water) ? WATER : OTHER_DRY;
        else if (!Double.isFinite(sample.water)) kind = DRY;
        else if (sample.water > seaLevel + DeltaColumns.RIVER_ABOVE_SEA) kind = WATER;
        else if (atMouth(x, z)) kind = raw[at] < seaLevel ? MOUTH_SEA : MOUTH_LAND;
        else kind = sample.landform == BlockSample.SEA ? SEA : WATER;
        cell.height[at] = (float) height;
        cell.kind[at] = kind;
        return height;
    }

    /** Lays the column of an earlier delta over one that has just been read with this height. */
    private void lay(short column, double height, Cell cell, int at) {
        byte kind = cell.kind[at];
        if (kind == WATER) return;
        double now = seaLevel + DeltaColumns.aboveSea(column);
        if (DeltaColumns.kind(column) != DeltaColumns.LAND) kind = WATER;
        else if (kind != DRY && now > height) kind = now < seaLevel ? SEA : DRY;
        else return;
        cell.height[at] = (float) now;
        cell.kind[at] = kind;
    }

    /** Whether the river has dug its widened end here. */
    boolean atMouth(double x, double z) {
        if (x < minX || z < minZ || x > maxX || z > maxZ) return false;
        double best = Double.POSITIVE_INFINITY, half = 0.0, way = 0.0;
        for (int q = 0; q + 1 < mouth.x.length; q++) {
            double t = DeltaLines.nearest(mouth, q, x, z), d = DeltaLines.square(mouth, q, x, z, t);
            if (d < best) {
                best = d;
                half = mouthHalf[q] + t * (mouthHalf[q + 1] - mouthHalf[q]);
                way = mouth.along[q] + t * (mouth.along[q + 1] - mouth.along[q]);
            }
        }
        return way > MOUTH_MARGIN && best < (half + MOUTH_MARGIN) * (half + MOUTH_MARGIN);
    }
}
