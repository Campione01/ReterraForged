package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import java.util.BitSet;
import java.util.List;

/**
 * Lays the land of a delta along its arms: as wide as the sediment lasts. {@link DeltaSquares} find the width of the land, and it is
 * corrected on the columns themselves. Then ponds that the new land cuts off are filled, and what lies between land becomes river.
 */
final class DeltaLand {
    /** Why arms have no land. */
    enum Failure {
        NONE,
        /** The sediment does not find its place along the arms, or is less than fills the old mouth. */
        VOLUME,
        /** Too much of the arms would lie in open water without land beside it, or have only a strip. */
        BARE_ARMS,
        /** The land would cut off another river or a whole bay. */
        CUTS_OFF_WATER,
        /** An arm does not come through to the open sea, or not from its river. */
        ARM_CLOSED
    }

    /**
     * @param columns the delta, or null after a failure
     * @param laid    blocks laid down on the floor of the sea, also those of the last pass when {@link Failure#VOLUME} was not met
     * @param land    columns of new land
     * @param mouths  arms that come to the sea between land
     */
    record Laid(Failure failure, DeltaColumns.Builder columns, double laid, int land, int mouths) {
        private static Laid failed(Failure failure) { return new Laid(failure, null, 0.0, 0, 0); }
    }

    /** The laid volume is the sediment within this share. */
    static final double VOLUME_TOLERANCE = 0.01;
    private static final int PASSES = 5, LEADS = 4;
    /** From this factor on the land is a plain between the arms, below it a strip along each. */
    private static final double FULL_SCALE = 2.5;
    /** Towards its end the land of an arm narrows by itself: from this share of its length on that is no flaw. */
    private static final double BANKED_END = 0.85;
    /**
     * A delta is one body of land when it fills this share of the smallest shape without a hollow around it: the approved drawings fill
     * 0.80 to 0.88, and a delta with a wide bay between two halves lies below.
     */
    private static final double ONE_BODY = 0.7;
    /** The squares and the columns differ by less than this factor. */
    private static final double SURELY_TOO_MUCH = 1.5;
    /** Water that the new land cuts off becomes land up to this many columns. A greater bay is not closed. */
    private static final int LARGEST_POND = 3000;
    private static final double POND_FILL = 0.1;
    /** Land on the filled mouth keeps the height of its raw ground between these two, blocks above the sea. */
    private static final double LOW_FILL = 0.7, HIGH_FILL = 1.4;
    /** Old land up to this far above the sea is joined to the new. */
    static final double JOINED_LAND = 2.5;
    /** Where the ground between the nodes lies lower than this above the sea, the block itself can be under water. */
    private static final double OLD_SHORE = 1.25;
    /** Most turn of an arm that is led on, radians per step, and the most steps. */
    private static final double LEAD_TURN = 0.08;
    private static final int LEAD_STEPS = 90;

    private static final int CELL = DeltaColumns.CELL, SQUARE = DeltaSea.SQUARE;
    /** The nearest parts of the lines are looked up for pieces of a cell with this many blocks per side. */
    private static final int PIECE = 4;
    /** Blocks from the middle of a cell and of a piece to the middle of its farthest column, no less. */
    private static final double CELL_RADIUS = 10.7, PIECE_RADIUS = 2.2;

    private final DeltaSquares.Planes planes;
    private final DeltaSquares.Floor floor;
    private final DeltaSea sea;
    private final DeltaToday today;
    private final DeltaLines lines;
    /** So many lines there are before arms are led on. */
    private final int grown;
    private final List<DeltaArms.Arm> arms;
    private final double seaLevel, reach, volume;
    private final ChannelVectors vectors;
    private final int head;
    private final double riverArc, splitArc;
    /** Cells and squares per side of the window. */
    private final int cells, side;

    private DeltaSquares squares;
    /** Factor of the land's width, and the blocks that the squares take with it. */
    private double scale, planned;
    /** How often the columns were laid until the volume was met, and how often {@link #plan} has run. */
    int passes, plans;

    /**
     * @param lines    the arms as they have grown. They are this land's alone
     * @param vectors  the lines of the rivers, or null for land of the old rules, whose arms have one depth all along
     * @param head     first station of this river there
     * @param riverArc blocks from there to the river's line of the delta, and {@code splitArc} to the first arm
     */
    DeltaLand(DeltaSquares.Planes planes, DeltaSquares.Floor floor, DeltaToday today, DeltaLines lines, List<DeltaArms.Arm> arms,
              double reach, double volume, ChannelVectors vectors, int head, double riverArc, double splitArc) {
        this.planes = planes;
        this.floor = floor;
        this.sea = floor.sea;
        this.today = today;
        this.lines = lines;
        this.grown = lines.lines.size();
        this.arms = arms;
        this.seaLevel = floor.seaLevel;
        this.reach = reach;
        this.volume = volume;
        this.vectors = vectors;
        this.head = head;
        this.riverArc = riverArc;
        this.splitArc = splitArc;
        this.cells = sea.blocks / CELL;
        this.side = sea.side;
    }

    /** Bytes for one window with this many arms and the river, without the lines themselves. */
    static long bytes(double reach, int arms) {
        long blocks = 2L * DeltaSea.halfBlocks(reach), squares = blocks / SQUARE * (blocks / SQUARE);
        long cells = blocks / CELL * (blocks / CELL);
        // Beside the squares four planes of one bit per block, and the columns of the cells.
        return DeltaSquares.Planes.bytes(squares, arms) + DeltaSquares.Floor.bytes(squares)
            + DeltaRows.bytes(reach + LEADS * LEAD_STEPS * DeltaArms.STEP, arms)
            + cells * (DeltaToday.cellBytes() + 2L * DeltaColumns.COLUMNS + 128) + blocks * blocks / 2;
    }

    /**
     * Finds the width of the land on the squares. Comes first.
     *
     * @return how good the delta will look, 1 at best: the share of the arms with land on both sides, less where the land is narrow.
     *         0 when the volume does not fit
     */
    double plan() {
        plans++;
        lines.lines.subList(grown, lines.lines.size()).clear();
        squares = new DeltaSquares(planes, floor, lines, arms, reach);
        scale = squares.scale(volume, 1.0);
        for (int lead = 0; lead < LEADS && leadOn(); lead++) scale = squares.scale(volume, scale);
        // Either the arms run out into deep water and the narrowest land along them takes more than there is, or the sea has no room.
        planned = squares.volume(scale);
        if (planned > SURELY_TOO_MUCH * volume || planned * SURELY_TOO_MUCH < volume) return 0.0;
        return banked() * Math.min(1.0, scale / FULL_SCALE);
    }

    /** The volume on the squares after {@link #plan}, blocks. */
    double planned() { return planned; }

    double scale() { return scale; }

    /** Share of the arms between the old coast and the ends of the land that have land on both sides. */
    private double banked() {
        squares.markDry(scale);
        int points = 0, both = 0;
        for (var arm : arms) {
            double along = 0.0;
            for (int q = 1; q < arm.points; q++) {
                double dx = arm.x[q] - arm.x[q - 1], dz = arm.z[q] - arm.z[q - 1], length = Math.sqrt(dx * dx + dz * dz);
                along += length;
                if (length == 0 || arm.last && along > BANKED_END * arm.length) continue;
                double off = (arm.width / 2 + SQUARE) / length;
                points++;
                if (dryAt(arm.x[q] - off * dz, arm.z[q] + off * dx) && dryAt(arm.x[q] + off * dz, arm.z[q] - off * dx)) both++;
            }
        }
        return points == 0 ? 0.0 : (double) both / points;
    }

    /** Whether land or the water of another arm lies there. */
    private boolean dryAt(double x, double z) {
        return sea.contains(x, z) && squares.filled((int) ((z - sea.z0) / SQUARE) * side + (int) ((x - sea.x0) / SQUARE));
    }

    /** How near the delta comes to one body of land, 1 at best and less where a bay divides it. Only right after a {@link #plan} above 0. */
    double oneBody() {
        BitSet made = new BitSet(side * side), water = new BitSet(side * side), old = new BitSet(side * side);
        for (int at = 0; at < side * side; at++) {
            if (squares.filled(at)) (!squares.dry(at) ? water : squares.old(at) ? old : made).set(at);
        }
        return oneBody(side, made, water, old);
    }

    /**
     * What {@link #oneBody()} says about a square window.
     *
     * @param side  squares per row
     * @param made  the new land
     * @param water the arms
     * @param old   land that stood there before. It is neither a bay nor a part of the delta
     */
    static double oneBody(int side, BitSet made, BitSet water, BitSet old) {
        int land = made.cardinality();
        if (land == 0) return 0.0;
        var filled = (BitSet) made.clone();
        filled.or(water);
        int[] left = new int[side], right = new int[side];
        Arrays.fill(left, side);
        Arrays.fill(right, -1);
        for (int at = filled.nextSetBit(0); at >= 0; at = filled.nextSetBit(at + 1)) {
            int i = at % side, j = at / side;
            left[j] = Math.min(left[j], i);
            right[j] = Math.max(right[j], i);
        }
        filled.or(old);
        int first = 0, last = side - 1;
        while (right[first] < 0) first++;
        while (right[last] < 0) last--;
        double[] from = outline(left, right, 1, first, last), to = outline(right, right, -1, first, last);
        int bays = 0;
        for (int j = first; j <= last; j++) {
            for (int i = (int) Math.ceil(from[j]); i <= to[j]; i++) if (!filled.get(j * side + i)) bays++;
        }
        return Math.min(1.0, land / (ONE_BODY * (land + bays)));
    }

    /**
     * One side of the smallest shape without a hollow around the rows of squares.
     *
     * @param ends  one end of every row
     * @param right last square of every row, -1 in an empty one
     * @param hand  1 for the left side, -1 for the right one
     * @return per row between the first and the last where the shape ends, squares
     */
    private static double[] outline(int[] ends, int[] right, int hand, int first, int last) {
        int[] corner = new int[last - first + 1];
        int corners = 0;
        for (int j = first; j <= last; j++) {
            if (right[j] < 0) continue;
            while (corners > 1) {
                int a = corner[corners - 2], b = corner[corners - 1];
                // A corner that lies on the line between its neighbours or inside of it is none.
                if (hand * ((long) (ends[b] - ends[a]) * (j - a) - (long) (ends[j] - ends[a]) * (b - a)) < 0) break;
                corners--;
            }
            corner[corners++] = j;
        }
        double[] line = new double[ends.length];
        for (int c = 0; c < corners; c++) {
            int a = corner[c], b = corner[Math.min(c + 1, corners - 1)];
            line[a] = ends[a];
            for (int j = a + 1; j < b; j++) line[j] = ends[a] + (double) (ends[b] - ends[a]) * (j - a) / (b - a);
        }
        return line;
    }

    /** Leads every arm that ends on until a stretch of two widths lies in open water. False when none had to be led on. */
    private boolean leadOn() {
        squares.markDry(scale);
        boolean moved = false;
        for (int a = 0; a < arms.size(); a++) {
            var arm = arms.get(a);
            if (!arm.children.isEmpty()) continue;
            var tail = tail(arm);
            double[] x = tail == null ? arm.x : tail.x, z = tail == null ? arm.z : tail.z;
            int points = tail == null ? arm.points : tail.x.length;
            if (points < 2) continue;
            int box = (int) (arm.width / 2 + 5), need = Math.max(2, (int) (2 * arm.width / DeltaArms.STEP)), free = 0;
            // Only the uninterrupted stretch at the end counts towards the next step.
            for (int q = points - 1; q >= 0 && free < need && free(x[q], z[q], box); q--) free++;
            if (free >= need) continue;
            double heading = StrictMath.atan2(z[points - 1] - z[points - 2], x[points - 1] - x[points - 2]);
            x = Arrays.copyOf(x, points + LEAD_STEPS);
            z = Arrays.copyOf(z, points + LEAD_STEPS);
            int from = points;
            while (free < need && points < x.length && sea.contains(x[points - 1], z[points - 1])) {
                double px = x[points - 1], pz = z[points - 1];
                double turn = DeltaArms.turn(StrictMath.atan2(StrictMath.sin(heading) + 0.3 * sea.outZ(px, pz),
                    StrictMath.cos(heading) + 0.3 * sea.outX(px, pz)) - heading);
                heading += Math.clamp(turn, -LEAD_TURN, LEAD_TURN);
                x[points] = px + DeltaArms.STEP * StrictMath.cos(heading);
                z[points] = pz + DeltaArms.STEP * StrictMath.sin(heading);
                free = free(x[points], z[points], box) ? free + 1 : 0;
                points++;
            }
            if (points == from) continue;
            moved = true;
            int first = tail == null ? from - 1 : 0;
            var line = new DeltaLines.Line(DeltaLines.Kind.TAIL, arm, Arrays.copyOfRange(x, first, points), Arrays.copyOfRange(z, first, points),
                arm.width / 2, arm.depth);
            if (tail == null) lines.lines.add(line);
            else lines.lines.set(lines.lines.indexOf(tail), line);
            squares.stamp(line);
        }
        return moved;
    }

    private DeltaLines.Line tail(DeltaArms.Arm arm) {
        for (var line : lines.lines) if (line.kind == DeltaLines.Kind.TAIL && line.arm == arm) return line;
        return null;
    }

    /** Whether nearly everything around a point is water. */
    private boolean free(double x, double z, int box) {
        int i0 = (int) Math.floor((x - box - sea.x0) / SQUARE), i1 = (int) Math.floor((x + box - sea.x0) / SQUARE);
        int j0 = (int) Math.floor((z - box - sea.z0) / SQUARE), j1 = (int) Math.floor((z + box - sea.z0) / SQUARE);
        if (i0 < 0 || j0 < 0 || i1 >= side || j1 >= side) return true;
        double limit = 0.03 * (i1 - i0 + 1) * (j1 - j0 + 1);
        int land = 0;
        for (int j = j0; j <= j1; j++) {
            for (int i = i0; i <= i1; i++) if (squares.dry(j * side + i) && ++land >= limit) return false;
        }
        return true;
    }

    // ---- columns ----

    /** Lays the columns, and says so when their volume does not fit. Only after a {@link #plan}. */
    Laid lay() {
        double target = volume, lastTarget = 0.0, lastLaid = 0.0;
        for (int pass = 1; ; pass++) {
            passes = pass;
            var made = columns();
            if (made.failure != Failure.VOLUME || pass == PASSES) return made;
            // What the columns have more than the squares hardly depends on the scale: the bed of the old mouth, and ponds.
            double slope = pass == 1 ? 1.0 : (target - lastTarget) / (made.laid - lastLaid);
            lastTarget = target;
            lastLaid = made.laid;
            target += (slope > 0.2 && slope < 5.0 ? slope : 1.0) * (volume - made.laid);
            if (target <= 0) return made;
            // Another course may have had the squares since. The same plan again ends with the same lines and scale.
            if (!squares.held()) plan();
            double next = squares.scale(target, scale);
            if (next == scale || next >= 0.99 * DeltaShape.MOST_SCALE) return made;
            scale = next;
        }
    }

    /** Finished columns in the bed of an arm, until it is known where the river ends and the sea begins. */
    private static final class Beds {
        int[] x = new int[4096], z = new int[4096];
        short[] column = new short[4096];
        byte[] line = new byte[4096];
        float[] along = new float[4096];
        /** Whether the delta has changed the ground there. */
        boolean[] dug = new boolean[4096];
        int count;

        void add(int x, int z, short column, int line, double along, boolean dug) {
            if (count == this.x.length) {
                int more = 2 * count;
                this.x = Arrays.copyOf(this.x, more);
                this.z = Arrays.copyOf(this.z, more);
                this.column = Arrays.copyOf(this.column, more);
                this.line = Arrays.copyOf(this.line, more);
                this.along = Arrays.copyOf(this.along, more);
                this.dug = Arrays.copyOf(this.dug, more);
            }
            this.x[count] = x;
            this.z[count] = z;
            this.column[count] = column;
            this.line[count] = (byte) line;
            this.along[count] = (float) along;
            this.dug[count++] = dug;
        }
    }

    private Laid columns() {
        int blocks = sea.blocks;
        var pass = new Pass();
        for (int cj = 0; cj < cells; cj++) {
            for (int ci = 0; ci < cells; ci++) {
                if (pass.reaches(ci, cj)) pass.cell(ci, cj);
                else pass.plain(ci, cj);
            }
        }
        BitSet open = flood(pass.after, blocks);
        var failure = fillPonds(pass, flood(pass.before, blocks), open);
        if (failure != Failure.NONE) return Laid.failed(failure);
        for (var line : lines.lines) if (line.kind != DeltaLines.Kind.RIVER && !passable(line, open)) return Laid.failed(Failure.ARM_CLOSED);
        // Ponds count towards the volume. Naming the beds and counting the land do not.
        if (Math.abs(pass.laid - volume) > VOLUME_TOLERANCE * volume) return new Laid(Failure.VOLUME, null, pass.laid, 0, 0);
        int mouths = setBeds(pass);
        return new Laid(Failure.NONE, pass.made, pass.laid, pass.land(), mouths);
    }

    /**
     * Whether at least half of the width of an arm is open water all along. The river brings its own water to the edge of the window, so an
     * arm that is closed in the middle has open water at both ends.
     */
    private boolean passable(DeltaLines.Line line, BitSet open) {
        for (int q = 1; q < line.x.length; q++) {
            double dx = line.x[q] - line.x[q - 1], dz = line.z[q] - line.z[q - 1], length = Math.sqrt(dx * dx + dz * dz);
            if (length == 0) continue;
            int across = 0, wet = 0;
            for (double off = 0.5 - line.half; off < line.half; off++, across++) {
                if (wetAt(open, line.x[q] - off * dz / length, line.z[q] + off * dx / length)) wet++;
            }
            if (2 * wet < across) return false;
        }
        return true;
    }

    private int bit(int x, int z) { return (z - sea.z0) * sea.blocks + x - sea.x0; }

    private boolean wetAt(BitSet water, double x, double z) {
        int bx = (int) Math.floor(x), bz = (int) Math.floor(z);
        return !sea.contains(bx, bz) || water.get(bit(bx, bz));
    }

    /** Whether the old mouth has to be filled in this cell. */
    private boolean beside(int ci, int cj) {
        for (int j = 0; j <= CELL; j += SQUARE) {
            for (int i = 0; i <= CELL; i += SQUARE) {
                if (today.atMouth(sea.x0 + ci * CELL + i, sea.z0 + cj * CELL + j)) return true;
            }
        }
        return false;
    }

    /** Sets those bits of a row that the mask holds, the lowest one for the first. */
    private static void set(BitSet row, int first, int mask) {
        for (int left = mask, at = first; left != 0;) {
            int gap = Integer.numberOfTrailingZeros(left), run = Integer.numberOfTrailingZeros(~(left >>> gap));
            row.set(at + gap, at + gap + run);
            at += gap + run;
            left = left >>> gap >>> run;
        }
    }

    /** Whether a column of water stays water when the delta leaves it alone. */
    private boolean staysWater(byte kind, float height) {
        return kind == DeltaToday.SEA ? DeltaColumns.aboveSea(DeltaColumns.encode(DeltaColumns.LAND, height - seaLevel)) < 0 : DeltaToday.wet(kind);
    }

    /** The columns of the window at one scale. */
    private final class Pass {
        final DeltaColumns.Builder made = new DeltaColumns.Builder();
        final Beds beds = new Beds();
        /** Water without the delta and with it, one bit per column of the window. */
        final BitSet before = new BitSet(sea.blocks * sea.blocks), after = new BitSet(sea.blocks * sea.blocks);
        /** Blocks laid down on the floor of the sea. */
        double laid;

        private final DeltaLines.Reach reach = lines.new Reach();
        private final DeltaRows rows = vectors == null ? null : new DeltaRows(vectors, head, riverArc, splitArc, lines);
        /** Per line half the width of its land, blocks, 0 without land. */
        private final double[] halves = new double[lines.lines.size()];
        /** Blocks by which the noise moves the shore. */
        private final double uneven = DeltaShape.uneven(scale);
        /** The lines near the present cell, and those that matter in it and in the present piece of it. */
        private final int[] near = new int[halves.length], inCell = new int[halves.length], inPiece = new int[halves.length];
        private int nearCount;
        /** The noise of the shore and of the plain in the present cell. */
        private final float[] rough = new float[DeltaColumns.COLUMNS], flat = new float[DeltaColumns.COLUMNS];

        Pass() {
            // Lines after the first ones are where arms are led on.
            for (int k = 0; k < grown; k++) halves[k] = scale * squares.landHalf[k];
        }

        /** Whether the delta may change anything in a cell. Also picks the lines near it. */
        boolean reaches(int ci, int cj) {
            double x = sea.x0 + (ci + 0.5) * CELL, z = sea.z0 + (cj + 0.5) * CELL, radius = CELL * 0.71;
            // The front comes to the floor of the sea where the land is this far off. The shore moves by its noise and where arms merge.
            double front = Math.max(DeltaShape.BANK_BLOCKS,
                (floor.deepest(ci, cj) + 1 + DeltaShape.FRONT_TOP) / DeltaShape.FRONT_SLOPE + 20 + DeltaShape.MERGE / 2);
            nearCount = 0;
            reach.begin(x, z, radius);
            for (int k = 0; k < halves.length; k++) {
                double farthest = farthest(k, front);
                if (reach.away[k] - radius - DeltaShape.ROUNDING >= farthest) continue;
                reach.measure(k);
                if (reach.away[k] - radius < farthest) near[nearCount++] = k;
            }
            return nearCount > 0 || beside(ci, cj);
        }

        /** Blocks from the middle of a line to the last column that it can matter for. */
        private double farthest(int k, double front) {
            var line = lines.lines.get(k);
            return line.half + halves[k] + (line.kind == DeltaLines.Kind.ARM ? front : DeltaShape.BANK_BLOCKS);
        }

        /** A cell that the delta does not reach. */
        void plain(int ci, int cj) {
            var known = today.known(ci, cj);
            int first = (cj * sea.blocks + ci) * CELL;
            int wet = 0;
            for (int j = 0; j < CELL; j++) {
                if (known != null) {
                    wet = 0;
                    for (int i = 0; i < CELL; i++) if (DeltaToday.wet(known.kind[j * CELL + i])) wet |= 1 << i;
                } else if (j % SQUARE == 0) {
                    int row = (cj * DeltaSquares.SIDE + j / SQUARE) * side + ci * DeltaSquares.SIDE;
                    wet = 0;
                    for (int s = 0; s < DeltaSquares.SIDE; s++) {
                        if (sea.height[row + s] < seaLevel) wet |= ((1 << SQUARE) - 1) << (s * SQUARE);
                    }
                }
                set(before, first + j * sea.blocks, wet);
                set(after, first + j * sea.blocks, wet);
            }
        }

        void cell(int ci, int cj) {
            int first = (cj * sea.blocks + ci) * CELL;
            int count = nearCount == 0 ? 0 : reach.matter(near, nearCount, CELL_RADIUS, halves, 1.0, 1.0, inCell);
            double open = today.openSea(ci, cj);
            if (!Double.isNaN(open) && idle(ci, cj, count, DeltaShape.outside(open - seaLevel))) {
                for (int j = 0; j < CELL; j++) {
                    before.set(first + j * sea.blocks, first + j * sea.blocks + CELL);
                    after.set(first + j * sea.blocks, first + j * sea.blocks + CELL);
                }
                return;
            }
            var cell = today.cell(ci, cj);
            for (int j = 0; j < CELL; j++) {
                int wet = 0;
                for (int i = 0; i < CELL; i++) if (DeltaToday.wet(cell.kind[j * CELL + i])) wet |= 1 << i;
                set(before, first + j * sea.blocks, wet);
            }
            if (!cell.mouth && (!cell.open || idle(ci, cj, count, DeltaShape.outside(cell.lowest - seaLevel)))) {
                leave(cell, 0, first, CELL);
                return;
            }
            pieces(cell, first, count, sea.x0 + ci * CELL, sea.z0 + cj * CELL);
        }

        private void pieces(DeltaToday.Cell cell, int first, int count, int x, int z0) {
            today.shoreNoise(x, z0, 1.0, CELL, rough);
            boolean plain = false;
            for (int j = 0; j < CELL; j += PIECE) {
                for (int i = 0; i < CELL; i += PIECE) {
                    int at = j * CELL + i;
                    int here = piece(cell, at, x + i, z0 + j, count);
                    if (here < 0) {
                        leave(cell, at, first + j * sea.blocks + i, PIECE);
                        continue;
                    }
                    if (!plain) today.plainNoise(x, z0, 1.0, CELL, flat);
                    plain = true;
                    for (int z = 0; z < PIECE; z++) column(cell, at + z * CELL, x + i, z0 + j + z, here);
                }
            }
        }

        /** Whether the land comes nowhere so far inside a cell and no arm has its water there, by the first {@code count} lines that matter. */
        private boolean idle(int ci, int cj, int count, double needed) {
            if (reach.leastWater(inCell, count, CELL_RADIUS) < DeltaShape.ROUNDING) return false;
            double most = reach.mostInside(inCell, count, CELL_RADIUS, halves, 1.0) + DeltaShape.ROUNDING;
            if (most + uneven * DeltaToday.ROUGHEST <= needed) return true;
            // Without the noise it is too much already.
            return most <= needed && most + uneven * (floor.roughest(ci, cj) + DeltaToday.ROUGH_BETWEEN) <= needed;
        }

        /** Goes on to a piece of the cell. How many lines matter in it, see {@link #inPiece}, or -1 when the delta leaves all of it alone. */
        private int piece(DeltaToday.Cell cell, int first, int x0, int z0, int count) {
            double lowest = Double.POSITIVE_INFINITY, roughest = Double.NEGATIVE_INFINITY;
            boolean open = false, mouth = false;
            for (int j = 0; j < PIECE; j++) {
                for (int at = first + j * CELL, end = at + PIECE; at < end; at++) {
                    byte kind = cell.kind[at];
                    mouth |= DeltaToday.mouth(kind);
                    open |= changes(kind, cell.height[at] - seaLevel);
                    if (kind == DeltaToday.SEA) lowest = Math.min(lowest, cell.height[at]);
                    roughest = Math.max(roughest, rough[at]);
                }
            }
            if (!open) return -1;
            reach.closer(inCell, count, x0 + PIECE / 2.0, z0 + PIECE / 2.0, PIECE_RADIUS);
            int here = count == 0 ? 0 : reach.matter(inCell, count, PIECE_RADIUS, halves, 1.0, 1.0, inPiece);
            boolean idle = !mouth && reach.leastWater(inPiece, here, PIECE_RADIUS) >= DeltaShape.ROUNDING
                && reach.mostInside(inPiece, here, PIECE_RADIUS, halves, 1.0) + uneven * roughest + DeltaShape.ROUNDING
                    <= DeltaShape.outside(lowest - seaLevel);
            return idle ? -1 : here;
        }

        /** Leaves a square of columns as it is, but for sea so shallow that it counts as land. {@code bit} is that of its first column. */
        private void leave(DeltaToday.Cell cell, int first, int bit, int size) {
            for (int j = 0; j < size; j++) {
                int wet = 0;
                for (int i = 0, at = first + j * CELL; i < size; i++, at++) if (staysWater(cell.kind[at], cell.height[at])) wet |= 1 << i;
                set(after, bit + j * sea.blocks, wet);
            }
        }

        /** {@link #PIECE} columns in a row, by the first {@code count} lines that matter in the piece. */
        private void column(DeltaToday.Cell cell, int first, int x0, int z, int count) {
            for (int at = first; at < first + PIECE; at++) {
                int x = x0 + at - first, bit = bit(x, z);
                byte kind = cell.kind[at];
                double now = cell.height[at] - seaLevel;
                if (!changes(kind, now)) {
                    if (DeltaToday.wet(kind)) after.set(bit);
                    continue;
                }
                double merged = Double.NEGATIVE_INFINITY, near = Double.POSITIVE_INFINITY, along = 0.0;
                int water = -1;
                boolean right = false;
                for (int u = 0; u < count; u++) {
                    int k = inPiece[u];
                    var line = lines.lines.get(k);
                    reach.at(k, x + 0.5, z + 0.5);
                    double distance = reach.distance[k], way = reach.along[k];
                    double bank = distance - line.half;
                    if (bank < near && !(line.kind == DeltaLines.Kind.RIVER && way <= 1)) {
                        near = bank;
                        along = way;
                        water = k;
                        right = reach.right;
                    }
                    if (line.kind != DeltaLines.Kind.ARM) continue;
                    double inside = halves[k] * DeltaShape.landShare(line.arm, way) + DeltaShape.landStart(line.arm, distance, way);
                    merged = merged == Double.NEGATIVE_INFINITY ? inside : DeltaShape.merge(merged, inside);
                }
                var arm = water < 0 ? null : lines.lines.get(water);
                double floor = 0;
                if (near < 0) {
                    double d = reach.distance[water];
                    floor = rows == null ? DeltaShape.bed(arm, near)
                        : -rows.bed(water, along, right ? d : -d, arm.half, x, z);
                }
                if (kind == DeltaToday.DRY && near < 0) {
                    // The river keeps its banks. An arm cuts through a low spit before it.
                    if (arm.kind == DeltaLines.Kind.RIVER) continue;
                    beds.add(x, z, DeltaColumns.encode(DeltaColumns.ARM, floor), water, along, true);
                    after.set(bit);
                    continue;
                }
                // Room can only lower the front. Away from the old mouth and the banks it may already lie below the floor.
                if (near >= DeltaShape.BANK_BLOCKS && !DeltaToday.mouth(kind)) {
                    double front = merged + rough[at] * uneven;
                    if (front <= 0 && (kind == DeltaToday.DRY || DeltaShape.FRONT_TOP + DeltaShape.FRONT_SLOPE * front <= now)) {
                        if (staysWater(kind, cell.height[at])) after.set(bit);
                        continue;
                    }
                }
                double inside = DeltaShape.inside(merged, rough[at], uneven, sea.room(x + 0.5, z + 0.5));
                double crest = arm == null ? 0 : DeltaShape.crest(arm, along, DeltaLand.this.reach);
                double added = DeltaShape.ground(inside, flat[at], near, arm == null ? 1.0 : arm.half, crest);
                if (kind == DeltaToday.DRY) {
                    if (inside > 0 && now < Math.max(added, OLD_SHORE)) {
                        // The reader raises only what is lower than this.
                        double joined = near < DeltaShape.BANK_BLOCKS ? Math.min(added, DeltaShape.bank(near)) : added;
                        made.put(x, z, DeltaColumns.encode(DeltaColumns.LAND, joined), 0.0);
                    }
                    continue;
                }
                double ground = now;
                if (kind != DeltaToday.SEA) {
                    // The dug bed and the widened end of the old mouth are filled up again.
                    double raw = sea.raw(x, z) - seaLevel;
                    ground = raw < 0 ? Math.max(raw, now) : Math.clamp(raw, LOW_FILL, HIGH_FILL);
                }
                ground = Math.max(ground, added);
                if (near < 0) {
                    ground = Math.min(ground, floor);
                    // A shallower new section can coincide with the survey. Keep
                    // the old submerged exit explicit through the terrain filter.
                    boolean dug = Math.abs(ground - now) > DeltaColumns.HEIGHT_QUANTUM;
                    if (!dug && vectors != null && reach.distance[water] < arm.half) {
                        dug = DeltaShape.bed(arm, reach.distance[water] - arm.half) < now - DeltaColumns.HEIGHT_QUANTUM;
                    }
                    beds.add(x, z, DeltaColumns.encode(DeltaColumns.ARM, ground), water, along, dug);
                    after.set(bit);
                } else {
                    if (near < DeltaShape.BANK_BLOCKS) ground = Math.min(ground, DeltaShape.bank(near));
                    short column = DeltaColumns.encode(DeltaColumns.LAND, ground);
                    if (DeltaColumns.aboveSea(column) < 0) after.set(bit);
                    if (ground > now + DeltaColumns.HEIGHT_QUANTUM / 2) made.put(x, z, column, 0.0);
                }
                if (DeltaToday.sea(kind)) laid += Math.max(0.0, ground - now);
            }
        }

        /** Columns of water that have become land. */
        int land() {
            int[] land = {0};
            made.forCells((x0, z0) -> {
                short[] columns = made.cell(x0, z0);
                for (int i = 0; i < DeltaColumns.COLUMNS; i++) {
                    if (DeltaColumns.kind(columns[i]) == DeltaColumns.LAND && DeltaColumns.aboveSea(columns[i]) >= 0
                        && before.get(bit(x0 + i % CELL, z0 + i / CELL))) land[0]++;
                }
            });
            return land[0];
        }
    }

    /** Whether the delta may change a column of this kind that stands so far above the sea, blocks. */
    static boolean changes(byte kind, double aboveSea) {
        return kind == DeltaToday.DRY ? aboveSea <= JOINED_LAND : DeltaToday.sea(kind) || kind == DeltaToday.MOUTH_LAND;
    }

    /** Water that is joined to the edge of the window through the sides of its columns. */
    private static BitSet flood(BitSet water, int blocks) {
        var open = new BitSet(blocks * blocks);
        int[] stack = new int[4096];
        for (int side = 0; side < 4; side++) {
            for (int i = 0; i < blocks; i++) {
                int from = side == 0 ? i : side == 1 ? (blocks - 1) * blocks + i : side == 2 ? i * blocks : i * blocks + blocks - 1;
                if (!water.get(from) || open.get(from)) continue;
                stack[0] = from;
                for (int size = 1; size > 0;) {
                    int at = stack[--size];
                    if (open.get(at)) continue;
                    int row = at / blocks * blocks;
                    int a = Math.max(row, water.previousClearBit(at) + 1), b = Math.min(row + blocks, water.nextClearBit(at));
                    open.set(a, b);
                    for (int beside = row - blocks; beside <= row + blocks; beside += 2 * blocks) {
                        if (beside < 0 || beside >= blocks * blocks) continue;
                        int last = beside + b - row;
                        for (int n = water.nextSetBit(beside + a - row); n >= 0 && n < last; n = water.nextSetBit(water.nextClearBit(n))) {
                            if (open.get(n)) continue;
                            if (size == stack.length) stack = Arrays.copyOf(stack, 2 * size);
                            stack[size++] = n;
                        }
                    }
                }
            }
        }
        return open;
    }

    /** Fills what the delta has cut off from the sea. */
    private Failure fillPonds(Pass pass, BitSet reached, BitSet open) {
        var made = pass.made;
        var cut = (BitSet) pass.after.clone();
        cut.and(reached);
        cut.andNot(open);
        if (cut.cardinality() > LARGEST_POND) return Failure.CUTS_OFF_WATER;
        for (int at = cut.nextSetBit(0); at >= 0; at = cut.nextSetBit(at + 1)) {
            int i = at % sea.blocks, j = at / sea.blocks;
            var cell = today.cell(i / CELL, j / CELL);
            int in = j % CELL * CELL + i % CELL;
            byte kind = cell.kind[in];
            if (!DeltaToday.sea(kind) && kind != DeltaToday.MOUTH_LAND) return Failure.CUTS_OFF_WATER;
            int x = sea.x0 + i, z = sea.z0 + j;
            short column = made.at(x, z);
            double now = cell.height[in] - seaLevel;
            if (DeltaToday.sea(kind)) {
                double had = DeltaColumns.kind(column) == DeltaColumns.LAND ? Math.max(0.0, DeltaColumns.aboveSea(column) - now) : 0.0;
                pass.laid += Math.max(0.0, POND_FILL - now) - had;
            }
            made.put(x, z, DeltaColumns.encode(DeltaColumns.LAND, POND_FILL), 0.0);
            pass.after.clear(at);
        }
        return Failure.NONE;
    }

    /**
     * An arm is river as long as land lies on both sides of it or of an arm that goes on from it. Beyond, its bed is a channel in the floor
     * of the sea.
     *
     * @return the arms that come to the sea between land
     */
    private int setBeds(Pass pass) {
        var beds = pass.beds;
        var water = pass.after;
        double[] ends = new double[lines.lines.size()];
        int mouths = 0;
        // Whatever goes on from an arm comes after it.
        for (int k = ends.length - 1; k >= 0; k--) {
            var line = lines.lines.get(k);
            if (line.kind == DeltaLines.Kind.RIVER) ends[k] = Double.POSITIVE_INFINITY;
            if (ends[k] == 0) {
                ends[k] = riverEnd(line, water);
                if (ends[k] > 0) mouths++;
            }
            if (line.arm == null || !(ends[k] > 0)) continue;
            var before = line.kind == DeltaLines.Kind.TAIL ? line.arm : line.arm.parent;
            if (before == null) continue;
            for (int q = 0; q < k; q++) if (lines.lines.get(q).arm == before) ends[q] = Double.POSITIVE_INFINITY;
        }
        for (int c = 0; c < beds.count; c++) {
            int x = beds.x[c], z = beds.z[c], k = beds.line[c];
            if (!water.get(bit(x, z))) continue;
            boolean inSpan = beds.along[c] <= ends[k];
            if (!inSpan && !beds.dug[c]) continue;
            // An offshore tail with no banked length can win at station zero. Keep its bed and cell width in the sea.
            boolean river = inSpan && (vectors == null || k < grown || ends[k] > 0);
            double above = DeltaColumns.aboveSea(beds.column[c]);
            pass.made.put(x, z, DeltaColumns.encode(river ? DeltaColumns.ARM : DeltaColumns.OPEN, above), 2 * lines.lines.get(k).half, inSpan);
        }
        return mouths;
    }

    /** Blocks along the line to the last place with land on both sides, 0 without one. */
    private double riverEnd(DeltaLines.Line line, BitSet water) {
        double farthest = line.half + 5 + 0.24 * line.half;
        for (int q = line.x.length - 1; q > 0; q--) {
            double dx = line.x[q] - line.x[q - 1], dz = line.z[q] - line.z[q - 1], length = Math.sqrt(dx * dx + dz * dz);
            boolean both = true;
            for (int hand = -1; hand <= 1 && both; hand += 2) {
                both = false;
                for (double off = line.half + 1; off <= farthest && !both; off++) {
                    double x = line.x[q] - hand * off * dz / length, z = line.z[q] + hand * off * dx / length;
                    both = !wetAt(water, x, z);
                }
            }
            if (both) return line.along[q];
        }
        return 0.0;
    }
}
