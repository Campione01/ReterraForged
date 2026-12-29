package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/** One draw per eligible reach. Follow the wider, straighter part of the reach, leaving room for both arms. */
final class MiddleBars {
    private enum Cover { BARE, MATURE, WOODED }

    private static final int STEP = RiverTable.ROW_BLOCKS;
    private static final double UNIT = RiverTable.ISLAND_AT_BLOCKS;
    // The coarse head stands an eighth proud in the row. Placement grades both bare surfaces to one block.
    static final byte GRAVEL = 9, SAND = 8, OLD = 16;

    private static final double HALF = RiverTable.ISLAND_HALF_BLOCKS;
    private static final double GAP = RiverIslands.BANK_GAP;
    private static final int MAX_RUN = 200 / STEP;

    private final int seed, start;
    private final RiverTable table;
    private final ChannelVectors lines;
    private final double[] arc;
    private int station, first, key, side, origin = -1;
    private int chord, from, to;
    private double best, turn, opening;

    MiddleBars(int seed, RiverTable table, ChannelVectors lines, double[] arc, int start) {
        this.seed = seed;
        this.table = table;
        this.lines = lines;
        this.arc = arc;
        this.start = start;
        side = seed < 0 ? -1 : 1;
    }

    void measure(int row, int begin, double width, double bend, int segment) {
        if (row == begin) {
            best = turn = 0;
            first = begin;
            from = chord = segment;
            if (origin < 0) origin = row;
            key = Math.round(lines.x[segment]) * 31 + Math.round(lines.z[segment]) + (row - origin);
        }
        to = segment;
        turn += Math.abs(bend);
        double score = width * (1 - 0.35 * Math.abs(bend)) * (0.75 + 0.25 * ValueNoise.at(seed, key, (row - first) / 7.0));
        if (score > best) {
            best = score;
            station = row;
            opening = width;
        }
    }

    private double draw(int salt) {
        return ValueNoise.at(seed + salt, key, station - first);
    }

    boolean keep(int last, double narrow, double wide, boolean braid) {
        double widening = Math.min(1, (wide - narrow) / (0.7 * narrow));
        return draw(13) < (braid ? 0.68 : 0.51) + 0.32 * widening - 0.20 * turn / (last - first + 1);
    }

    // Room depends on the local section. At both ends of an interval count every narrower
    // vertex inside it. Linear interpolation of the two bank limits is then safe throughout.
    private double width(int row, boolean pinches) {
        double at = (row - start) * (double) STEP;
        while (chord > from && arc[chord] > at) chord--;
        while (chord < to && arc[chord + 1] < at) chord++;
        double span = arc[chord + 1] - arc[chord];
        double width = RiverSection.width(lines, chord, span > 0 ? (at - arc[chord]) / span : 0);
        if (!pinches) return width;
        for (int i = chord; i >= from && arc[i] > at - STEP; i--) width = Math.min(width, lines.width[i]);
        for (int i = chord + 1; i <= to + 1 && arc[i] < at + STEP; i++) width = Math.min(width, lines.width[i]);
        return width;
    }

    private double shore(byte[] bars, int row) {
        return (bars[row] & 255) * RiverTable.FINE_BLOCKS;
    }

    private static double middle(double width, double left, double right) {
        double limit = Math.min(Byte.MAX_VALUE * UNIT, UNIT * Math.floor(width * 0.25 / UNIT));
        return Math.clamp(UNIT * Math.round((left - right) * 0.5 / UNIT), -limit, limit);
    }

    // Leave a half-block for rounding the centre and round the full beam in half-blocks.
    private double room(int row, double width) {
        double left = shore(table.barLeft, row), right = shore(table.barRight, row);
        double axis = middle(width, left, right);
        double radius = 0.5 * width - GAP - Math.max(left - axis, right + axis);
        return UNIT * Math.floor(2 * radius / UNIT);
    }

    boolean lay(int last, boolean wooded) {
        int available = last - first - 2;
        double share = 0.29 + 0.11 * Math.sqrt(draw(17));
        double ratio = 4.8 + 5.1 * draw(19);
        int run = Math.min(available, Math.min(MAX_RUN, (int) Math.round(opening * share * ratio / STEP)));
        if (run < 4) return false;
        // A pair occupies one opening. Its two shorter deposits leave about half a length of open water.
        if (!wooded && run >= 20 && draw(53) < 0.18 && available >= run + run / 4) {
            int half = run / 4;
            int center = Math.clamp(station, first + 1 + 2 * half, last - 1 - 3 * half);
            boolean head = deposit(center - half, half, share, 0, Cover.BARE);
            boolean tail = deposit(center + 2 * half, half, share, 0, Cover.MATURE);
            return head || tail;
        }
        int half = run / 2;
        int center = Math.clamp(station, first + 1 + half, last - 1 - half);
        Cover cover = wooded ? Cover.WOODED : draw(59) > 0.2 ? Cover.MATURE : Cover.BARE;
        return deposit(center, half, share, ratio, cover);
    }

    private boolean deposit(int center, int half, double share, double ratio, Cover cover) {
        double river = width(center, false);
        double channel = width(center, true);
        double minimum = cover == Cover.WOODED ? 8 : 4;
        if (ratio == 0) minimum = Math.max(minimum, 2.0 * half * STEP / 10);
        double least = UNIT * Math.ceil(Math.max(minimum, 0.12 * river) / UNIT);
        double most = Math.min(0.40 * river, Math.min(510 * HALF, room(center, channel)));
        most = UNIT * Math.floor(Math.min(most, 2.0 * half * STEP / 3) / UNIT);
        if (most < least) return false;
        double beam = Math.clamp(UNIT * Math.round(river * share / UNIT), least, most);
        if (ratio > 0) {
            int min = (int) Math.ceil(3 * beam / (2 * STEP)), max = (int) Math.floor(10 * beam / (2 * STEP));
            half = Math.clamp(Math.round(beam * ratio / (2 * STEP)), min, Math.min(max, half));
        }
        double lean = 0.15 + 0.10 * draw(23);
        double arcSize = beam * (0.26 + 0.30 * draw(31));
        int peak = center - (int) Math.round(half * (0.19 + 0.25 * draw(29)));
        boolean old = cover == Cover.WOODED || cover == Cover.MATURE && beam >= 8 && 2 * half * STEP >= 32;
        int head = center - half, tail = center + half;
        for (int row = head - 1; row <= tail + 1; row++) {
            double t = Math.clamp((row - center) / (double) half, -1, 1);
            double w = width(row, true);
            double u = (double) (row - peak) / (peak - head);
            double taper = row < peak ? Math.sqrt(Math.max(0, 1 - u * u)) : t <= 0 ? 1 : 1 - t * (0.45 + 0.55 * t);
            double rim = 1 - 0.14 * Math.abs(t) * ValueNoise.at(seed + 37, key, (row - head) * 0.36);
            double radius = Math.min(beam * taper * rim, room(row, w)) * 0.5;
            radius = row < head || row > tail ? 0 : Math.max(1, HALF * Math.round(radius / HALF));
            // The head bows towards the bank. The longer tail hooks back into the main current.
            double bow = arcSize * t * t * (t < 0 ? 0.52 : 1.25);
            double drift = 0.07 * beam * ShoreCurve.noise(seed, row - head, key, 4);
            double axis = side * (w * lean - bow) + drift;
            double limit = Math.min(w * 0.25, Byte.MAX_VALUE * UNIT);
            double low = Math.ceil(Math.max(-limit, shore(table.barLeft, row) + GAP + radius - w * 0.5) / UNIT);
            double high = Math.floor(Math.min(limit, w * 0.5 - shore(table.barRight, row) - GAP - radius) / UNIT);
            // A pinch can leave no centre even for a zero-width tip. Interpolate to the middle of the remaining slot.
            if (low > high) {
                table.islandAt[row] = (byte) Math.round(middle(w, shore(table.barLeft, row), shore(table.barRight, row)) / UNIT);
                table.islandHalf[row] = table.islandTop[row] = 0;
                continue;
            }
            table.islandAt[row] = (byte) Math.round(Math.clamp(axis / UNIT, low, high));
            table.islandHalf[row] = (byte) Math.round(radius / HALF);
            if (radius > 0) {
                byte height = top(old, row - head, tail - head, row - peak);
                if (cover == Cover.WOODED && height == OLD) height |= RiverTable.ISLAND_WOODED;
                table.islandTop[row] = height;
            }
        }
        side = table.islandAt[center] > 0 ? -1 : 1;
        return true;
    }

    static byte top(boolean old, int position, int run, int pastPeak) {
        if (position * 5 < run || !old && pastPeak <= 0) return GRAVEL;
        return old && position * 3 <= 2 * run ? OLD : SAND;
    }

    // Only a new wooded core starts behind gravel. The old spindle is wooded all the way to its first wet row.
    static boolean graded(byte[] tops, int first, int row) {
        if ((tops[row] & RiverTable.ISLAND_WOODED) == 0) return true;
        while (row > first && (tops[row] & RiverTable.ISLAND_WOODED) != 0) row--;
        return (tops[row] & 127) == GRAVEL;
    }

    /** Keep the surveyed heights. Only the cover boundary leans downstream across the section. */
    static int surface(RiverTable table, int stream, int i, int j, double f, double across, int x, int z,
                       boolean second, BlockSample out, ChannelVectors lines, double[] arc) {
        byte[] tops = second ? table.island2Top : table.islandTop;
        byte[] centers = second ? table.island2At : table.islandAt;
        byte[] widths = second ? table.island2Half : table.islandHalf;
        double offset = across - (centers[i] + f * (centers[j] - centers[i])) * UNIT;
        int start = widths[i] & 255;
        double radius = (start + f * ((widths[j] & 255) - start)) * HALF;
        double noise = ShoreCurve.noise(73, x, z, 5);
        int top = tops[f + noise * 0.45 < 0.5 ? i : j] & 127;
        double distance = radius - Math.abs(offset);
        double core = distance - Math.max(1.85, 0.38 * radius + noise);
        int height = top != OLD ? 1 : distance <= 1 ? 0 : core >= 0 ? 2 : 1;
        int part = height == 0 ? ColumnClass.BAR_RIM
            : border(tops, table.start[stream], table.start[stream + 1], i, f, offset, radius, core, top);
        if (SideSteps.barFront(out) && (part == ColumnClass.BAR_HEAD || part == ColumnClass.BAR_TAIL
            || part == ColumnClass.BAR_GRAVEL_MIX || part == ColumnClass.BAR_SAND_MIX)) {
            part = BarFront.grain(table, lines, arc, stream, widths, centers, tops, i, f, offset, radius, noise, part);
        }
        out.columnClass = ColumnClass.deposit(part);
        return height;
    }

    // A station interval is four blocks of mixed sediment. The centre of the interval shifts by
    // up to three blocks on each side, with the bar's own offset already taken out.
    private static int border(byte[] tops, int first, int end, int i, double f, double offset,
                              double radius, double core, int top) {
        if (radius <= 1) return top == GRAVEL ? ColumnClass.BAR_HEAD : ColumnClass.BAR_TAIL;
        double shifted = f - Math.clamp(0.32 * offset, -3, 3) / STEP;
        int delta = (int) Math.floor(shifted);
        int a = Math.clamp(i + delta, first, end - 1), b = Math.min(a + 1, end - 1);
        int before = tops[a] & 127, after = tops[b] & 127;
        if (before == GRAVEL && (after == SAND || after == OLD)) {
            return shifted - delta < 0.5 ? ColumnClass.BAR_GRAVEL_MIX : ColumnClass.BAR_SAND_MIX;
        }
        if (before == GRAVEL || before == 0 && after == GRAVEL) return ColumnClass.BAR_HEAD;
        if (before != OLD || core < -1.5) return ColumnClass.BAR_TAIL;
        if (after == SAND || core < 1.5) return ColumnClass.BAR_TURF_MIX;
        return ColumnClass.BAR_CORE;
    }
}
