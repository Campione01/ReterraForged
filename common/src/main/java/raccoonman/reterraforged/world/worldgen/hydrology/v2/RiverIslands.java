package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/** Each reach contributes its narrowest cross-section, including pinches between the stored rows. */
final class RiverIslands {
    static final double BAR_BLOCKS = 1.5;
    private static final double ARM_BLOCKS = 4, ISLAND_BLOCKS = 6, SINGLE_BLOCKS = 24;
    private static final double CENTER = RiverTable.ISLAND_AT_BLOCKS, STEP = RiverTable.ISLAND_HALF_BLOCKS;
    // Both edges can fall exactly on grid points. Leave four wet columns strictly between them.
    static final double BANK_GAP = ARM_BLOCKS + CENTER;
    private static final double PAIR_GAP = ARM_BLOCKS + 2 * CENTER;
    // A row without land has no height. Its six low bits can instead give the half width of a shoal.
    private static final int SHOAL = 0x40;

    private final RiverTable table;
    private final ChannelVectors lines;
    private final int seed, start;
    private final double singleWidth;
    private final MiddleBars bars;
    private int first = -1, last, vertex, kind, barFrom, barTo;
    private double narrow, wide, leftBar, rightBar, steep, shape, roll, phase;
    private boolean selected;

    RiverIslands(RiverTable table, ChannelVectors lines, int seed, boolean middleBars, double[] arc, int start) {
        this.table = table;
        this.lines = lines;
        this.seed = seed;
        this.start = start;
        this.singleWidth = middleBars ? 18 : SINGLE_BLOCKS;
        bars = middleBars ? new MiddleBars(seed, table, lines, arc, start) : null;
    }

    static boolean single(int kind) {
        return kind == RiverTypes.POOL_RIFFLE || kind == RiverTypes.MEANDERING
            || kind == RiverTypes.DESERT_GUEST || kind == RiverTypes.SNOW;
    }

    void include(int row, int chord, int type, double width, double slope, RiverRhythm rhythm,
                 boolean site, boolean sideBar, double bend) {
        if (first >= 0 && (row != last + 1 || type != kind || rhythm.deposit() < phase)) finish();
        if (first < 0) {
            first = row;
            vertex = chord;
            kind = type;
            narrow = wide = width;
            leftBar = rightBar = steep = 0;
            selected = false;
            barFrom = -1;
            roll = rhythm.roll;
            shape = rhythm.shape;
        }
        // Account for a constriction between rows even when neither four-block station falls on it.
        while (vertex < chord) measure(lines.width[++vertex]);
        measure(width);
        if (bars != null && type != RiverTypes.ANASTOMOSING) bars.measure(row, first, width, bend, chord);
        leftBar = Math.max(leftBar, (table.barLeft[row] & 255) * RiverTable.FINE_BLOCKS);
        rightBar = Math.max(rightBar, (table.barRight[row] & 255) * RiverTable.FINE_BLOCKS);
        steep = Math.max(steep, slope);
        selected |= site;
        if (sideBar) {
            if (barFrom < 0) barFrom = row;
            barTo = row;
        }
        phase = rhythm.deposit();
        last = row;
    }

    private void measure(double width) {
        narrow = Math.min(narrow, width);
        wide = Math.max(wide, width);
    }

    void finish() {
        if (first < 0) return;
        if (selected) deposit();
        first = -1;
    }

    private void deposit() {
        double left = leftBar - narrow * 0.5, right = narrow * 0.5 - rightBar;
        double middle = CENTER * Math.round((left + right) / (2 * CENTER));
        double room = Math.min(middle - left, right - middle);
        // Drift never exceeds the local radius. Even the wider arm at the tips fits this bound.
        double arm = wide * 0.5 + Math.abs(middle);
        double length = (last - first - 2) * (double) RiverTable.ROW_BLOCKS;
        boolean braided = kind == RiverTypes.BRAIDED;
        boolean swamp = kind == RiverTypes.ANASTOMOSING;
        boolean wooded = narrow >= 28 && steep < 0.008 && kind != RiverTypes.DESERT_GUEST
            && (swamp || roll > (braided ? 0.9 : 0.79));
        if (braided && !wooded) {
            if (bars == null || bars.keep(last, narrow, wide, true)) gravel(middle, room);
            return;
        }
        if (single(kind) && narrow < singleWidth || length < 3 * arm || room < BANK_GAP + ISLAND_BLOCKS * 0.5) {
            shoal(middle, room);
            return;
        }
        if (bars != null && !swamp) {
            if (!wooded && !bars.keep(last, narrow, wide, false)) return;
            if (bars.lay(last, wooded)) {
                sinkSideBar();
                return;
            }
            if (!wooded) return;
        }
        // A swamp keeps its divide. A wooded reach without room for the new core keeps its old island.
        double radius = Math.min(room - BANK_GAP, wooded ? 4 + 4 * shape : 3.5 + 2.5 * shape);
        spindle(middle, radius, room - BANK_GAP, wooded);
        sinkSideBar();
    }

    /** A cycle has its land beside a bank or in the middle. The bar stays a shoal beside the island. */
    private void sinkSideBar() {
        for (int row = barFrom; row >= 0 && row <= barTo; row++) {
            int causes = table.causes[row];
            if ((causes & 15) == RiverTable.CAUSE_BAR) causes &= ~15;
            if ((causes >> RiverTable.CAUSE_RIGHT_SHIFT & 15) == RiverTable.CAUSE_BAR) causes &= ~(15 << RiverTable.CAUSE_RIGHT_SHIFT);
            table.causes[row] = (byte) causes;
        }
    }

    /** Each new head lies beside the last third of the preceding tail. Leave a zero-radius row
     * for each tip so interpolation never joins two bars that reuse the same column. */
    private void gravel(double middle, double room) {
        double half = CENTER * Math.floor((room - BANK_GAP) / CENTER);
        boolean paired = table.island2Half != null && half - 0.5 * PAIR_GAP >= 8;
        int capacity = (int) Math.min(18, paired ? half - 0.5 * PAIR_GAP : 2 * half);
        int least = Math.min(8, capacity);
        if (bars != null) {
            double limit = CENTER * Math.floor(narrow * 0.25 / CENTER) - Math.abs(middle);
            if (paired) capacity = Math.min(capacity, (int) Math.floor(2 * limit - PAIR_GAP));
            capacity = Math.min(capacity, (int) Math.floor(0.40 * narrow));
            least = Math.max(least, (int) Math.ceil(0.12 * wide));
        }
        int step = RiverTable.ROW_BLOCKS;
        int head = first + 1, previous = first - 2;
        boolean right = shape < 0.5;
        // Thirty blocks rounded up to the row spacing need a bar at least seven blocks across.
        int minimum = Math.ceilDiv(30, step);
        while (capacity * 5 >= minimum * step) {
            int available = last - 1 - head;
            int maxWidth = Math.min(capacity, available * step / 3);
            if (maxWidth < least || available < minimum) break;
            int width = pick(head, 41, least, maxWidth);
            int shortest = Math.max(minimum, Math.ceilDiv(3 * width, step));
            int longest = Math.min(available, Math.max(shortest, Math.min(80, 5 * width) / step - 2));
            int run = pick(head, 43, shortest, longest);
            int tail = head + run;
            bar(head, tail, 0.5 * width, middle, half, right, paired);
            head = paired ? Math.max(previous + 3, tail - Math.min(4, run / 3)) : tail + 3;
            previous = tail;
            right = !right;
        }
        if (previous < first) shoal(middle, room);
    }

    private int pick(int row, int salt, int low, int high) {
        double draw = ValueNoise.at(seed + salt, lines.x[vertex] / 24, lines.z[vertex] / 24 + (row - first));
        return low + (int) Math.round(draw * (high - low));
    }

    private void bar(int head, int tail, double radius, double middle, double space, boolean right, boolean paired) {
        boolean second = right && table.island2Half != null;
        byte[] centers = second ? table.island2At : table.islandAt;
        byte[] widths = second ? table.island2Half : table.islandHalf;
        byte[] tops = second ? table.island2Top : table.islandTop;
        int peak = head + pick(head, 47, (tail - head) / 5, (tail - head) / 3);
        double lean = 0.55 + 0.35 * ValueNoise.at(seed + 53, head - first, roll);
        double[] bays = bars == null ? null : LeeShore.bays(seed, head - start, tail - head + 1, peak - head, 2 * radius,
            radius >= 5 && tail - head >= 10 ? LeeShore.MATURE : LeeShore.FRESH);
        for (int row = head - 1; row <= tail + 1; row++) {
            double t = (double) (row - peak) / (row < peak ? peak - head + 1 : tail + 1 - peak);
            double taper = t < 0 ? Math.sqrt(1 - t * t) : 1 - t * t * (2 - t);
            double half = row < head || row > tail ? 0 : Math.max(1, Math.floor(radius * taper / STEP) * STEP);
            if (bars != null && (row == head || row == tail)) half = 1;
            // Both inner and outer edges stay in their half of the section, even at zero width.
            double outer = CENTER * Math.floor((space - half) / CENTER);
            double inner = paired ? CENTER * Math.ceil((0.5 * PAIR_GAP + half) / CENTER) : -outer;
            if (bars != null) {
                outer = Math.min(outer, CENTER * Math.floor(narrow * 0.25 / CENTER) - Math.abs(middle));
                if (!paired) inner = -outer;
            }
            double along = (double) (row - head + 1) / (tail - head + 2);
            double side = inner + (outer - inner) * (lean + (1 - 2 * lean) * along);
            if (bays != null && half > 1 && bays[row - head] > 0) {
                // The open water of the band lies towards its middle. Only the edge at the bank gives way.
                double even = side - half, moved = CENTER * Math.floor((side - 0.5 * Math.min(bays[row - head], 2 * half - 2)) / CENTER);
                half = Math.max(1, Math.min(half, STEP * Math.floor((moved - even) / STEP)));
                side = moved;
            }
            centers[row] = (byte) Math.round((middle + (right ? side : -side)) / CENTER);
            widths[row] = (byte) Math.round(half / STEP);
            tops[row] = bars == null || half == 0 ? (byte) Math.round(8 * taper)
                : MiddleBars.top(radius >= 5 && tail - head >= 10, row - head, tail - head, row - peak);
        }
    }

    private void spindle(double middle, double radius, double room, boolean wooded) {
        byte[] centers = table.islandAt;
        byte[] widths = table.islandHalf;
        byte[] tops = table.islandTop;
        int peak = first + (last - first) / 2;
        double drift = ShoreCurve.noise(seed, lines.x[vertex] + middle, lines.z[vertex], 48) * radius * 0.35;
        for (int row = first; row <= last; row++) {
            double along = (double) (row - peak) / (row < peak ? peak - first : last - peak);
            double taper = 1 - along * along;
            double half = Math.floor(radius * taper / STEP) * STEP;
            if (row != first && row != last) half = Math.max(1, half);
            double limit = Math.floor(Math.min(half, room - half) / CENTER);
            double curve = Math.clamp(Math.rint(drift * taper / CENTER), -limit, limit);
            centers[row] = (byte) (middle / CENTER + curve);
            widths[row] = (byte) (half / STEP);
            tops[row] = half == 0 ? 0 : (byte) (wooded ? RiverTable.ISLAND_WOODED | 16 : Math.round(8 * taper));
            // Let the new bare tips meet the water seal. The channel on either side keeps its width.
            if (single(kind) && narrow < SINGLE_BLOCKS && taper < 0.25 + 0.35 * shape) tops[row] = 0;
        }
    }

    private void shoal(double middle, double room) {
        double radius = Math.min(room - 1, 2 + 2 * shape);
        if (radius < STEP) return;
        for (int row = first; row <= last; row++) {
            double along = (double) (2 * (row - first) - (last - first)) / (last - first + 2);
            int half = (int) Math.round(radius * (1 - along * along) / STEP);
            table.islandAt[row] = (byte) (middle / CENTER);
            table.islandTop[row] = (byte) (SHOAL | half);
        }
    }

    static int halfSteps(RiverTable table, int row) {
        int top = table.islandTop[row] & 255;
        if (table.islandHalf[row] == 0 && (top & (RiverTable.ISLAND_WOODED | SHOAL)) == SHOAL) return top & (SHOAL - 1);
        return table.islandHalf[row] & 255;
    }
}
