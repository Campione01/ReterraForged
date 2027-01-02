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
    /** What the main current takes from a bar at its deepest hollow or adds at the most, share of the beam. */
    private static final double MOST_SCOUR = 0.4;
    /** Share of its beam that a row of a bar keeps between the scour of the current and a bay at the lee. */
    private static final double BODY = 1.0 / 3;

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
        int head = center - half, tail = center + half;
        // The bar lies beside the middle, as far as its widest place has room there. Seen in the direction it leans to, the bank of
        // the narrower arm is on the right and that of the main current on the left.
        byte[] near = side > 0 ? table.barRight : table.barLeft, far = side > 0 ? table.barLeft : table.barRight;
        double aside = Math.max(0.5 * (beam - channel) + shore(far, center) + GAP,
            Math.min(river * (0.15 + 0.10 * draw(23)), Math.min(0.25 * channel, 0.5 * (channel - beam) - shore(near, center) - GAP)));
        double arm = 0.5 * channel - shore(far, center) + aside - 0.5 * beam;
        divide(head, tail, arm);
        double[] scour = scour(head, tail, far, aside - 0.5 * beam, arm, beam);
        double nose = beam * (0.5 + 0.5 * draw(37));
        int peak = center - (int) Math.round(half * (0.19 + 0.25 * draw(29)));
        boolean old = cover == Cover.WOODED || cover == Cover.MATURE && beam >= 8 && 2 * half * STEP >= 32;
        double[] bays = LeeShore.bays(seed, key + center - first, tail - head + 1, peak - head, beam,
            cover == Cover.WOODED ? LeeShore.WOODED : old ? LeeShore.MATURE : LeeShore.FRESH);
        for (int row = head - 1; row <= tail + 1; row++) {
            double t = Math.clamp((row - center) / (double) half, -1, 1);
            double w = width(row, true);
            // Coarse gravel stops the current at a blunt head. Behind it the bar widens slowly and runs out in sand.
            double front = 1 - Math.min(1, (row - head + 0.5) * STEP / nose);
            boolean land = row >= head && row <= tail;
            double taper = !land ? 0 : row < peak
                ? Math.sqrt(1 - front * front) * (0.75 + 0.25 * Planform.smooth((double) (row - head) / (peak - head)))
                : t <= 0 ? 1 : 1 - t * (0.45 + 0.55 * t);
            double limit = Math.min(w * 0.25, Byte.MAX_VALUE * UNIT);
            // The main current runs in the wider arm. It has rounded the head from both sides, and its edge gives way where the deep
            // water comes near. Everything else is the lee: the taper of the tail, the bays, and what is lost where the river narrows.
            // It stays where it is behind the body of the bar. Towards the tips the whole bar follows the current.
            double base = aside - 0.5 * beam * (row < peak ? taper : 1), give = scour[Math.clamp(row, head, tail) - head];
            double edge = base + give, radius = land ? 1 : 0, axis = side * edge;
            if (land) {
                // The sum of both edges is a whole number of blocks, so the lee also takes what is left over.
                double even = HALF * Math.round(Math.max(edge, shore(far, row) + GAP + HALF - 0.5 * w) / HALF);
                double span = Math.max(2, beam * taper), body = span - Math.max(0, give * taper);
                double lee = base + give * (1 - taper) + span - Math.clamp(bays[row - head], 0, Math.max(0, body - Math.max(2, BODY * span)));
                lee = Math.min(lee, Math.min(0.5 * w - shore(near, row) - GAP, 2 * limit - even));
                radius = Math.max(1, 0.5 * (Math.floor(lee + even) - 2 * even));
                axis = side * (even + radius);
            }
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
        // The next bar lies on the other side. Where a beach left no room, this one lies opposite to where it leaned.
        side = aside > 0 ? -side : side;
        return true;
    }

    /**
     * Gives the rows beside a bar the deep line of the main arm in place of that of the whole river. The current spreads over the head,
     * so a new cycle of shallow and pool begins there, as long as the arm is wide for. Its first pool lies on the side that the river
     * holds to beside the lower half of the bar. Over one width at both ends the lines pass into each other.
     *
     * @param arm width of the main arm in blocks
     */
    private void divide(int head, int tail, double arm) {
        double hand = 0, length = (tail - head) * (double) STEP, ease = Math.min(arm, 0.25 * length);
        for (int row = (head + tail) / 2; row <= tail; row++) hand += table.deepAt[row];
        double period = RiverRhythm.cycle(arm, draw(31));
        for (int row = head; row <= tail; row++) {
            double at = (row - head) * (double) STEP, phase = at / period;
            int cycle = (int) phase;
            double sign = hand < 0 == (cycle % 2 == 0) ? -1 : 1;
            double own = sign * RiverRhythm.offset(RiverRhythm.sideAt(phase - cycle), RiverRhythm.poolAt(phase - cycle)) / RiverTable.DEEP_AT_SHARE;
            double share = Planform.smooth(Math.min(at, length - at) / ease);
            table.deepAt[row] = (byte) Math.round(table.deepAt[row] + share * (own - table.deepAt[row]));
        }
    }

    /**
     * How far the main current has pushed the edge of a bar back at each row, in blocks, negative where the bar has grown out towards it.
     * The deep line of its arm swings between shallows and pools. Where it comes near it scours the bar hollow, where it leaves the bar
     * holds out: the edge keeps its distance from the line. Water that moves aside does so within about half the width of the arm, so a
     * row answers to that much of the line up and down.
     *
     * @param far  beach at the other bank of that arm
     * @param edge of a bar without scour, blocks from the middle of the river in the direction the bar leans to
     * @param arm  width of the main arm in blocks
     */
    private double[] scour(int head, int tail, byte[] far, double edge, double arm, double beam) {
        int rows = tail - head + 1;
        double[] line = new double[rows], scour = new double[rows];
        double mean = 0;
        for (int i = 0; i < rows; i++) {
            int row = head + i;
            double w = width(row, false), depth = RiverSection.depth(lines, chord, 0) + table.deepBy[row] * RiverTable.FINE_BLOCKS;
            line[i] = RiverSection.armLine(Math.min(shore(far, row) - 0.5 * w, edge - 2), edge, depth,
                side * table.deepAt[row] * RiverTable.DEEP_AT_SHARE, 0.5 * w);
            mean += line[i] / rows;
        }
        int reach = Math.max(1, (int) Math.round(0.5 * arm / STEP));
        for (int i = 0; i < rows; i++) {
            double sum = 0, weight = 0;
            for (int k = Math.max(0, i - reach); k <= Math.min(rows - 1, i + reach); k++) {
                double share = 1 - Math.abs(k - i) / (reach + 1.0);
                sum += share * line[k];
                weight += share;
            }
            double push = sum / weight - mean, most = MOST_SCOUR * beam;
            scour[i] = push / Math.sqrt(1 + push * push / (most * most));
        }
        return scour;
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
