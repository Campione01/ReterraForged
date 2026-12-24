package raccoonman.reterraforged.world.worldgen.noise.module;

import java.util.Arrays;

import raccoonman.reterraforged.world.worldgen.noise.NoiseUtil;

/**
 * Lanes grouped by the unit cell that NoiseUtil.floor gives them. A search over the sites around a cell can then prepare
 * those sites once and run over all lanes of the cell.
 */
public final class LaneCells {
    static final float REACH = 1 << 23;
    static final int CELLS = 64;

    /** The coordinates in group order. */
    public final float[] x, z;
    private final int[] lane, column, row, cell;
    private final int[] start = new int[CELLS + 1], cellX = new int[CELLS], cellZ = new int[CELLS], size = new int[CELLS];
    private int groups, n;

    public LaneCells(int capacity) {
        x = new float[capacity];
        z = new float[capacity];
        lane = new int[capacity];
        column = new int[capacity];
        row = new int[capacity];
        cell = new int[capacity];
    }

    /** False when a lane is not finite, too far out, or when the lanes spread over too many cells to group them. */
    public boolean group(float[] x, float[] z, int n) {
        return group(x, z, n, LaneMath.low(x, n), LaneMath.high(x, n), LaneMath.low(z, n), LaneMath.high(z, n));
    }

    boolean group(float[] x, float[] z, int n, float lowX, float highX, float lowZ, float highZ) {
        this.n = n;
        groups = 0;
        if (!(lowX > -REACH && highX < REACH && lowZ > -REACH && highZ < REACH)) return false;
        int west = NoiseUtil.floor(lowX), north = NoiseUtil.floor(lowZ);
        long columns = NoiseUtil.floor(highX) - west + 1L, rows = NoiseUtil.floor(highZ) - north + 1L;
        if (columns * rows > CELLS) return false;
        if (columns * rows == 1) {
            System.arraycopy(x, 0, this.x, 0, n);
            System.arraycopy(z, 0, this.z, 0, n);
            cellX[0] = west;
            cellZ[0] = north;
            start[1] = n;
            groups = 1;
            return true;
        }
        LaneMath.cells(x, n, lowX, highX, west, column);
        LaneMath.cells(z, n, lowZ, highZ, north, row);
        LaneMath.index(column, row, n, (int) columns, cell);
        Arrays.fill(size, 0, (int) (columns * rows), 0);
        for (int from = 0, to; from < n; from = to) {
            to = run(from);
            size[cell[from]] += to - from;
        }
        // From here on size holds the next free place of a cell.
        int used = 0;
        for (int c = 0; c < columns * rows; c++) {
            int lanes = size[c];
            size[c] = used;
            if (lanes == 0) continue;
            cellX[groups] = west + c % (int) columns;
            cellZ[groups] = north + c / (int) columns;
            used += lanes;
            start[++groups] = used;
        }
        for (int from = 0, to; from < n; from = to) {
            to = run(from);
            int place = size[cell[from]];
            size[cell[from]] = place + to - from;
            for (int i = from; i < to; i++, place++) {
                this.x[place] = x[i];
                this.z[place] = z[i];
                lane[place] = i;
            }
        }
        return true;
    }

    private int run(int from) {
        int to = from + 1, c = cell[from];
        while (to < n && cell[to] == c) to++;
        return to;
    }

    public int groups() { return groups; }
    public int from(int group) { return start[group]; }
    public int to(int group) { return start[group + 1]; }
    public int cellX(int group) { return cellX[group]; }
    public int cellZ(int group) { return cellZ[group]; }

    /** The number of the lane at a place in group order. */
    public int lane(int place) { return groups == 1 ? place : lane[place]; }

    /** Brings values of the lanes into group order. */
    void gather(float[] values, float[] out) {
        if (groups == 1) {
            System.arraycopy(values, 0, out, 0, n);
        } else {
            for (int i = 0; i < n; i++) out[i] = values[lane[i]];
        }
    }

    /** Hands values that lie in group order back to their lanes. */
    void scatter(float[] values, float[] out) {
        if (groups == 1) {
            System.arraycopy(values, 0, out, 0, n);
        } else {
            for (int i = 0; i < n; i++) out[lane[i]] = values[i];
        }
    }
}
