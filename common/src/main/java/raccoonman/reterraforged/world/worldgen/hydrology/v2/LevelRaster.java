package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;

/**
 * The escape levels of a square panel, by raster passes and a queue. The rim and all columns without a height drain
 * freely. A level is always the height of a real way out, taken from the ground without arithmetic, and it only falls.
 * Once none can fall any more all are lowest, in whatever order that came about.
 *
 * <p>A raster may cover only some rows of the panel. Rasters of different rows may work on the same arrays at once. They
 * leave out what lies beyond their rows and learn it from {@link #share} and {@link #meet}, while all of them rest.
 */
final class LevelRaster {
    private final float[] ground, level;
    // In the passes the levels as integers, whose minimum is far cheaper than that of heights. After them the queue.
    private final int[] link;
    private final int edge, from, to;
    private final SolveControl control;
    private int first, last;

    /**
     * @param edge  cells on a side of the panel
     * @param top   the first row, and {@code bottom} the one behind the last
     * @param level gets the levels
     * @param link  any array of the same size
     */
    LevelRaster(int edge, int top, int bottom, float[] ground, float[] level, int[] link, SolveControl control) {
        this.edge = edge;
        this.ground = ground;
        this.level = level;
        this.link = link;
        this.control = control;
        from = top * edge;
        to = bottom * edge;
    }

    /** All levels of a raster that covers the panel. */
    void run() {
        begin();
        for (int pairs = pairs(); pairs > 0; pairs--) pass();
        finish();
    }

    /** The passes that pay. A cell in the queue costs as much as ten in a pass, and wide panels have more of them. */
    int pairs() { return edge < 256 ? 2 : 3; }

    void begin() {
        control.check();
        for (int row = from; row < to; row += edge) {
            boolean rim = row == 0 || row == level.length - edge;
            for (int k = row; k < row + edge; k++) {
                link[k] = rim || !Float.isFinite(ground[k]) ? ValleyFlood.order(ground[k]) : Integer.MAX_VALUE;
            }
            link[row] = ValleyFlood.order(ground[row]);
            link[row + edge - 1] = ValleyFlood.order(ground[row + edge - 1]);
        }
    }

    /** One pass down and one up. */
    void pass() {
        int[] label = link;
        int head = head(), tail = tail();
        for (int row = head; row <= tail; row += edge) {
            if (row % (16 * edge) == 0) control.check();
            int side = label[row], before = row == from ? 0 : edge;
            for (int k = row + 1; k < row + edge - 1; k++) {
                side = Math.max(ValleyFlood.order(ground[k]), Math.min(side, Math.min(label[k], label[k - before])));
                label[k] = side;
            }
        }
        for (int row = tail; row >= head; row -= edge) {
            if (row % (16 * edge) == 0) control.check();
            int side = label[row + edge - 1], after = row + edge == to ? 0 : edge;
            for (int k = row + edge - 2; k > row; k--) {
                side = Math.max(ValleyFlood.order(ground[k]), Math.min(side, Math.min(label[k], label[k + after])));
                label[k] = side;
            }
        }
    }

    // The rows between the rim.
    private int head() { return Math.max(from, edge); }
    private int tail() { return Math.min(to, level.length - edge) - edge; }

    /** After a pass that is not the last: the cells along the border to the next rows drain through each other. */
    void share(LevelRaster next) {
        int[] label = link;
        for (int k = next.from + 1; k < next.from + edge - 1; k++) {
            label[k] = Math.max(ValleyFlood.order(ground[k]), Math.min(label[k], label[k - edge]));
            label[k - edge] = Math.max(ValleyFlood.order(ground[k - edge]), Math.min(label[k], label[k - edge]));
        }
    }

    /** After the last pass. */
    void finish() {
        for (int k = from; k < to; k++) level[k] = ValleyFlood.height(link[k]);
        first = -1;
        Arrays.fill(link, from, to, -1);
        // The last pass has drained every cell to its later neighbours. Only they can still drain through it.
        for (int row = tail(), head = head(); row >= head; row -= edge) {
            if (row % (16 * edge) == 0) control.check();
            boolean end = row + edge == to;
            for (int k = row + edge - 2; k > row; k--) {
                if (canLower(k + 1, level[k]) || !end && canLower(k + edge, level[k])) enqueue(k);
            }
        }
        relax();
    }

    /** As {@link #share}, once both rasters have finished. */
    void meet(LevelRaster next) {
        for (int k = next.from + 1; k < next.from + edge - 1; k++) {
            next.lower(k, level[k - edge]);
            lower(k - edge, level[k]);
        }
    }

    /** Whether it has to {@link #relax} again. */
    boolean waits() { return first >= 0; }

    /** Relaxes every edge that can still lower a level. */
    void relax() {
        int relaxations = 0;
        while (first >= 0) {
            if ((relaxations++ & 4095) == 0) control.check();
            int k = first;
            first = link[k];
            link[k] = -1;
            float value = level[k];
            if (k - edge >= from) lower(k - edge, value);
            lower(k - 1, value);
            lower(k + 1, value);
            if (k + edge < to) lower(k + edge, value);
        }
    }

    /**
     * The levels of a part of the panel, instead of {@link #run}. The cells ascend, and the complement stands for a seed,
     * which keeps its own height. All others have their four neighbours in the part.
     */
    void part(int[] cells, int count) {
        first = -1;
        for (int j = 0; j < count; j++) {
            if ((j & 4095) == 0) control.check();
            int k = cells[j];
            if (k < 0) {
                k = ~k;
                level[k] = ground[k];
            } else level[k] = Math.max(ground[k], Math.min(level[k - 1], level[k - edge]));
            link[k] = -1;
        }
        for (int j = count - 1; j >= 0; j--) {
            if ((j & 4095) == 0) control.check();
            if (cells[j] >= 0) open(cells[j]);
        }
        relax();
    }

    // Lets a cell drain to its later neighbours. It waits in the queue when they in turn may drain through it.
    private void open(int k) {
        float g = ground[k];
        if (!(level[k] > g)) return;
        float back = Math.min(level[k + 1], level[k + edge]);
        if (back >= level[k]) return;
        float value = Math.max(g, back);
        level[k] = value;
        if (canLower(k + 1, value) || canLower(k + edge, value)) enqueue(k);
    }

    private boolean canLower(int k, float value) { return value < level[k] && ground[k] < level[k]; }

    private void lower(int k, float value) {
        if (!canLower(k, value)) return;
        level[k] = Math.max(ground[k], value);
        if (link[k] == -1) enqueue(k);
    }

    private void enqueue(int k) {
        if (first < 0) first = k;
        else link[last] = k;
        last = k;
        link[k] = -2;
    }
}
