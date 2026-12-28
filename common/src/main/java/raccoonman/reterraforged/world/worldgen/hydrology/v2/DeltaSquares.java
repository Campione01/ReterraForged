package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * What the sea takes of the sediment when the land lies along the arms with a given width, on squares of {@link DeltaSea#SQUARE} blocks.
 * Cells are filled when a width first needs them. The blocks are summed up in an order that does not depend on when that was, so the sum
 * is the same to the last bit as if all cells had been filled at once.
 */
final class DeltaSquares {
    /** The squares hold the volume that is sought within this share, after at most so many guesses. */
    private static final double TOLERANCE = 0.001;
    private static final int GUESSES = 24;
    /** Steps by which the first guesses close in on the volume from one side. */
    private static final double GUESS_STEP = 1.5;
    /** Cells farther out than the land of this scale are taken in only when they are needed. */
    private static final double FIRST_FIELDED = 3.0;
    /** The water of an arm that is led on matters for squares as near as this, blocks. */
    private static final double STAMPED = 60.0;

    private static final int CELL = DeltaColumns.CELL, SQUARE = DeltaSea.SQUARE;
    /** Squares per side of a cell, and in a cell. */
    static final int SIDE = CELL / SQUARE, SQUARES = SIDE * SIDE;
    /** Blocks from the middle of a cell, and of a quarter of it, to its farthest square, no less. */
    private static final double RADIUS = 8.6, QUARTER_RADIUS = SQUARE * 0.71;

    // The squares of a cell go quarter by quarter, row by row in each. The bits of a number say column, row, and those of the quarter.

    private static int across(int square) { return (square & 1) | (square >> 1 & 2); }

    private static int down(int square) { return (square >> 1 & 1) | (square >> 2 & 2); }

    private static int number(int across, int down) { return (across & 1) | (down & 1) << 1 | (across & 2) << 1 | (down & 2) << 2; }

    /** The window before any arm: the same for every course that the arms of one mouth can take. */
    static final class Floor {
        final DeltaSea sea;
        final double seaLevel;
        /** Cells and squares per side. */
        private final int cells, side;
        private final DeltaToday today;
        /** Per square, row by row, whether it is no sea. */
        private final boolean[] dry;
        /** Per cell the depth of its deepest square, blocks, one bit per square that can take land, and its greatest noise, -1 before it is asked. */
        private final double[] deepest;
        private final char[] fillable;
        private final float[] roughest;
        /** Per square, cell by cell, the noise of the shore and of the plain. */
        private final float[] rough, flat;
        private final float[] cellRough = new float[SQUARES], cellFlat = new float[SQUARES];
        private int fillableCells;

        Floor(DeltaSea sea, DeltaToday today, double seaLevel) {
            this.sea = sea;
            this.today = today;
            this.seaLevel = seaLevel;
            side = sea.side;
            cells = side / SIDE;
            dry = new boolean[side * side];
            for (int at = 0; at < dry.length; at++) dry[at] = sea.height[at] >= seaLevel;
            deepest = new double[cells * cells];
            fillable = new char[cells * cells];
            for (int cell = 0; cell < deepest.length; cell++) look(cell);
            roughest = new float[cells * cells];
            Arrays.fill(roughest, -1f);
            rough = new float[side * side];
            flat = new float[side * side];
        }

        private void look(int cell) {
            double lowest = seaLevel;
            int bits = 0;
            for (int square = 0; square < SQUARES; square++) {
                int at = at(cell, square);
                lowest = Math.min(lowest, sea.height[at]);
                if (sea.height[at] < seaLevel && sea.off[at] > 0) bits |= 1 << square;
            }
            deepest[cell] = seaLevel - lowest;
            fillable[cell] = (char) bits;
            if (bits != 0) fillableCells++;
        }

        private int at(int cell, int square) {
            return (cell / cells * SIDE + down(square)) * side + cell % cells * SIDE + across(square);
        }

        /** Greatest depth of the sea in a cell by its squares, blocks. */
        double deepest(int ci, int cj) { return deepest[cj * cells + ci]; }

        /** Greatest noise of the shore on the squares of a cell, 0 at least. */
        float roughest(int ci, int cj) {
            int cell = cj * cells + ci;
            if (roughest[cell] < 0) {
                today.noise(sea.x0 + ci * CELL + SQUARE / 2.0, sea.z0 + cj * CELL + SQUARE / 2.0, SQUARE, SIDE, cellRough, cellFlat);
                float most = 0f;
                for (int square = 0; square < SQUARES; square++) {
                    int from = down(square) * SIDE + across(square), to = cell * SQUARES + square;
                    rough[to] = cellRough[from];
                    flat[to] = cellFlat[from];
                    most = Math.max(most, rough[to]);
                }
                roughest[cell] = most;
            }
            return roughest[cell];
        }

        /** Bytes of a window with so many squares. */
        static long bytes(long squares) { return squares * (1 + 2 * 4) + squares / SQUARES * (8 + 2 + 4) + 512; }
    }

    /** The room for the squares of a plan. One plan after the other has the same. */
    static final class Planes {
        /** Whose squares these are. */
        private DeltaSquares owner;
        /** Per cell the number of the batch it was taken in with, 0 as long as no land has been sought there. */
        private byte[] batch = new byte[0];
        /** The cells taken in, in the order in which their blocks are summed up. */
        private int[] order;
        private int taken;
        /** Per cell its first place, -1 before it is filled, where its arms begin in {@link #land}, and how many matter in it. */
        private int[] first, firstLand;
        private byte[] arms;
        /** Below this scale the cell takes nothing. */
        private double[] least;
        /** Per square of the window, row by row, whether it is land at the present scale. */
        private boolean[] dry = new boolean[0];
        /** Per place, {@link #SQUARES} per cell, the line with the nearest water. */
        private byte[] nearest = new byte[0];
        /** The distance to that water, infinite where no land can lie, the crest beside it, and the scale below which the square takes nothing. */
        private float[] near, crest, leastHere;
        /** Per place and arm that matters how far inside its land the square lies, blocks: what the scale adds, and what there is at scale 0. */
        private float[] land = new float[0];
        private int places, lands;

        /** Only the reusable arrays follow a lane to another mouth. The owner reaches the entire sea and floor. */
        void release() { owner = null; }

        private void clear(DeltaSquares owner, int cells, int fillableCells, int arms) {
            this.owner = owner;
            if (batch.length < cells) {
                batch = this.arms = null;
                order = first = firstLand = null;
                least = null;
                dry = null;
                batch = new byte[cells];
                this.arms = new byte[cells];
                order = new int[cells];
                first = new int[cells];
                firstLand = new int[cells];
                least = new double[cells];
                dry = new boolean[cells * SQUARES];
            }
            int most = fillableCells * SQUARES;
            if (nearest.length < most) {
                nearest = null;
                near = crest = leastHere = null;
                nearest = new byte[most];
                near = new float[most];
                crest = new float[most];
                leastHere = new float[most];
            }
            if (land.length < 2 * arms * most) {
                land = null;
                land = new float[2 * arms * most];
            }
            Arrays.fill(batch, 0, cells, (byte) 0);
            taken = places = lands = 0;
        }

        /** Bytes for a window with so many squares and arms. */
        static long bytes(long squares, int arms) {
            return squares * (1 + 1 + 3 * 4 + 2L * 4 * arms) + squares / SQUARES * (2 + 3 * 4 + 8) + 512;
        }
    }

    private final Planes planes;
    private final Floor floor;
    private final DeltaSea sea;
    private final DeltaLines lines;
    private final int cells, side;
    /** Per line half the width of its land for scale 1, blocks, 0 without land. Lines that come later have none. */
    final double[] landHalf;
    private final double mostMerged, farthest;

    private final DeltaLines.Reach reach;
    private final int[] all, kept;

    /** The arms led on, in the order in which they came, with their numbers among the lines. */
    private final List<DeltaLines.Line> tails = new ArrayList<>();
    private final List<Integer> tailNumbers = new ArrayList<>();

    /** What there was of arms led on when a batch of cells was taken in, and how many had come until then. */
    private record Batch(List<DeltaLines.Line> tails, int come) {}

    private final List<Batch> batches = new ArrayList<>();
    /** The cells are taken in for scales up to this one. */
    private double fielded = -1.0;
    /** The scale asked last with its volume, and the one of the land marked last, NaN when the lines have changed since. */
    private double lastScale = Double.NaN, lastVolume, marked = Double.NaN;

    /**
     * @param planes   from now on they hold these squares alone
     * @param lines    those of the arms as they have grown
     * @param farthest blocks from the first arm's start to the ends of the arms
     */
    DeltaSquares(Planes planes, Floor floor, DeltaLines lines, List<DeltaArms.Arm> arms, double farthest) {
        this.farthest = farthest;
        this.planes = planes;
        this.floor = floor;
        this.sea = floor.sea;
        this.lines = lines;
        this.cells = floor.cells;
        this.side = floor.side;
        landHalf = new double[lines.lines.size()];
        for (int k = 0; k < landHalf.length; k++) {
            if (lines.lines.get(k).kind == DeltaLines.Kind.ARM) landHalf[k] = DeltaShape.landHalf(lines.lines.get(k).arm);
        }
        mostMerged = DeltaShape.mostMerged(arms.size());
        reach = lines.new Reach();
        all = new int[landHalf.length];
        Arrays.setAll(all, k -> k);
        kept = new int[landHalf.length];
        planes.clear(this, cells * cells, floor.fillableCells, arms.size());
    }

    /** Whether the planes still hold these squares. */
    boolean held() { return planes.owner == this; }

    private double middleX(int cell) { return sea.x0 + cell % cells * CELL + CELL / 2.0; }

    private double middleZ(int cell) { return sea.z0 + cell / cells * CELL + CELL / 2.0; }

    /** Takes in all cells that can take land up to this scale and have not been taken in before. */
    private void takeIn(double most) {
        // What was left out of a filled cell matters nowhere up to the old scale only.
        for (int c = 0; c < planes.taken; c++) {
            int cell = planes.order[c];
            if (planes.first[cell] >= 0) planes.least[cell] = 0.0;
            planes.first[cell] = -1;
        }
        planes.places = planes.lands = 0;
        batches.add(new Batch(List.copyOf(lines.lines.subList(landHalf.length, lines.lines.size())), tails.size()));
        for (int cell = 0; cell < cells * cells; cell++) {
            if (planes.batch[cell] != 0 || floor.fillable[cell] == 0 || firstScale(cell) > most) continue;
            planes.batch[cell] = (byte) batches.size();
            planes.order[planes.taken++] = cell;
            planes.first[cell] = -1;
            planes.least[cell] = 0.0;
        }
        fielded = most;
    }

    /** Below this scale a cell takes nothing for certain, by the boxes around the arms and the greatest noise that there can be. */
    private double firstScale(int cell) {
        double needed = DeltaShape.outside(-floor.deepest[cell]) - DeltaShape.MOST_ROUGH * DeltaToday.ROUGHEST - mostMerged;
        double x = sea.x0 + (cell % cells + 0.5) * CELL, z = sea.z0 + (cell / cells + 0.5) * CELL, least = Double.POSITIVE_INFINITY;
        for (int k = 0; k < landHalf.length; k++) {
            if (landHalf[k] == 0) continue;
            var line = lines.lines.get(k);
            double more = needed - line.half + line.atLeast(x, z) - CELL * 0.71;
            if (more <= 0) return 0.0;
            least = Math.min(least, more / landHalf[k]);
        }
        return least;
    }

    /** Fills a cell that can take land at this scale or has water of an arm. Gives its first place, or -1 for any other. */
    private int fill(int cell, double scale) {
        double outside = DeltaShape.outside(-floor.deepest[cell]) - DeltaShape.ROUNDING, uneven = DeltaShape.uneven(scale);
        reach.begin(middleX(cell), middleZ(cell), RADIUS);
        boolean tail = tailIn(cell);
        if (!tail && reach.leastWater(all, all.length, RADIUS) >= 0) {
            double most = reach.mostInside(all, all.length, RADIUS, landHalf, scale);
            if (most + uneven * DeltaToday.ROUGHEST <= outside
                    || most + uneven * floor.roughest(cell % cells, cell / cells) <= outside) return nothing(cell, scale);
        }
        int count = matter();
        float roughest = floor.roughest(cell % cells, cell / cells);
        if (!tail && reach.leastWater(kept, count, RADIUS) >= 0
                && reach.mostInside(kept, count, RADIUS, landHalf, scale) + uneven * roughest <= outside) return nothing(cell, scale);
        return fill(cell, count);
    }

    /** Picks the lines that matter in the cell gone to last, for all scales up to the one that cells are taken in for. */
    private int matter() { return reach.matter(all, all.length, RADIUS, landHalf, DeltaShape.LEAST_SCALE, fielded, kept); }

    private int nothing(int cell, double scale) {
        planes.least[cell] = Math.nextUp(scale);
        return -1;
    }

    /** @param count so many of the lines matter there, see {@link #kept} */
    private int fill(int cell, int count) {
        int from = planes.places, arms = 0;
        for (int u = 0; u < count; u++) if (landHalf[kept[u]] > 0) arms++;
        planes.places += SQUARES;
        planes.first[cell] = from;
        planes.firstLand[cell] = planes.lands;
        planes.arms[cell] = (byte) arms;
        planes.lands += 2 * arms * SQUARES;
        int x0 = sea.x0 + cell % cells * CELL, z0 = sea.z0 + cell / cells * CELL;
        double least = Double.POSITIVE_INFINITY;
        for (int square = 0; square < SQUARES; square++) {
            if (square % (SQUARES / 4) == 0) {
                reach.closer(kept, count, x0 + (across(square) + SIDE / 4.0) * SQUARE, z0 + (down(square) + SIDE / 4.0) * SQUARE, QUARTER_RADIUS);
            }
            int place = from + square;
            planes.near[place] = Float.POSITIVE_INFINITY;
            planes.crest[place] = 0f;
            planes.nearest[place] = 0;
            planes.leastHere[place] = Float.POSITIVE_INFINITY;
            if ((floor.fillable[cell] >> square & 1) == 0) continue;
            double x = x0 + (across(square) + 0.5) * SQUARE, z = z0 + (down(square) + 0.5) * SQUARE;
            field(place, landAt(cell, square), count, x, z);
            planes.leastHere[place] = (float) (0.999 * leastScale(cell, square));
            least = Math.min(least, planes.leastHere[place]);
        }
        planes.least[cell] = least;
        leadOver(cell);
        return from;
    }

    private void field(int place, int land, int count, double x, double z) {
        for (int u = 0, to = land; u < count; u++) {
            int k = kept[u];
            reach.at(k, x, z);
            var line = lines.lines.get(k);
            double distance = reach.distance[k], along = reach.along[k];
            water(place, k, line, distance, along);
            if (landHalf[k] == 0) continue;
            planes.land[to++] = (float) (landHalf[k] * DeltaShape.landShare(line.arm, along));
            planes.land[to++] = (float) DeltaShape.landStart(line.arm, distance, along);
        }
    }

    /** Where the entries of a square begin in {@link Planes#land}, two per arm. */
    private int landAt(int cell, int square) { return planes.firstLand[cell] + 2 * planes.arms[cell] * square; }

    private void water(int place, int k, DeltaLines.Line line, double distance, double along) {
        double edge = distance - line.half;
        if (edge >= planes.near[place] || line.kind == DeltaLines.Kind.RIVER && along <= 1) return;
        planes.near[place] = (float) edge;
        planes.crest[place] = (float) DeltaShape.crest(line, along, farthest);
        planes.nearest[place] = (byte) k;
    }

    /**
     * Below this scale a square takes nothing for certain: neither the noise of the shore nor the merging of several arms brings the front
     * of the land up to the floor of the sea.
     */
    private double leastScale(int cell, int square) {
        double needed = DeltaShape.outside(sea.height[floor.at(cell, square)] - floor.seaLevel);
        double rough = Math.max(0f, floor.rough[cell * SQUARES + square]), merged = DeltaShape.mostMerged(planes.arms[cell]);
        // The noise moves the shore by a share that grows with the scale and by no more than a greatest one: the later of both bounds holds.
        double most = Double.POSITIVE_INFINITY, growing = most;
        for (int at = landAt(cell, square), end = landAt(cell, square + 1); at < end; at += 2) {
            double land = planes.land[at], more = needed - merged - planes.land[at + 1];
            most = Math.min(most, reached(more - DeltaShape.MOST_ROUGH * rough, land));
            growing = Math.min(growing, reached(more - DeltaShape.LEAST_ROUGH * rough, land + DeltaShape.ROUGH_PER_SCALE * rough));
        }
        return Math.max(most, growing);
    }

    private static double reached(double blocks, double perScale) {
        return blocks <= 0 ? 0.0 : perScale > 0 ? blocks / perScale : Double.POSITIVE_INFINITY;
    }

    /** Whether the water of an arm led on can come to a cell. */
    private boolean tailIn(int cell) {
        var batch = batches.get(planes.batch[cell] - 1);
        for (var tail : batch.tails) if (nearWater(tail, cell)) return true;
        for (int t = batch.come; t < tails.size(); t++) if (nearWater(tails.get(t), cell)) return true;
        return false;
    }

    private boolean nearWater(DeltaLines.Line line, int cell) { return line.atLeast(middleX(cell), middleZ(cell)) - RADIUS < line.half; }

    /** Lays the arms led on over a cell as if it had been filled when it was taken in: those of that time, then the later ones as they came. */
    private void leadOver(int cell) {
        var batch = batches.get(planes.batch[cell] - 1);
        for (int k = 0; k < batch.tails.size(); k++) stamp(cell, landHalf.length + k, batch.tails.get(k));
        for (int t = batch.come; t < tails.size(); t++) stamp(cell, tailNumbers.get(t), tails.get(t));
    }

    /** Lays the water of an arm led on over the squares near it. It is one of the lines already. */
    void stamp(DeltaLines.Line line) {
        int number = lines.lines.indexOf(line);
        tails.add(line);
        tailNumbers.add(number);
        lastScale = marked = Double.NaN;
        for (int c = 0; c < planes.taken; c++) {
            int cell = planes.order[c];
            if (planes.first[cell] >= 0) stamp(cell, number, line);
            else if (nearWater(line, cell)) {
                reach.begin(middleX(cell), middleZ(cell), RADIUS);
                fill(cell, matter());
            }
        }
    }

    private void stamp(int cell, int k, DeltaLines.Line line) {
        double margin = line.half + STAMPED;
        if (line.atLeast(middleX(cell), middleZ(cell)) - RADIUS > margin) return;
        int x0 = sea.x0 + cell % cells * CELL, z0 = sea.z0 + cell / cells * CELL;
        for (int square = 0; square < SQUARES; square++) {
            if ((floor.fillable[cell] >> square & 1) == 0) continue;
            stamp(planes.first[cell] + square, k, line, margin, x0 + (across(square) + 0.5) * SQUARE, z0 + (down(square) + 0.5) * SQUARE);
        }
    }

    private void stamp(int place, int k, DeltaLines.Line line, double margin, double x, double z) {
        double best = margin * margin, along = -1;
        for (int q = 0; q + 1 < line.x.length; q++) {
            if (Math.abs(line.x[q] - x) > margin || Math.abs(line.z[q] - z) > margin) continue;
            double d = DeltaLines.square(line, q, x, z);
            if (d < best) {
                best = d;
                along = line.along[q];
            }
        }
        if (along >= 0) water(place, k, line, Math.sqrt(best), along);
    }

    /** @param uneven blocks by which the noise moves the shore at this scale */
    private double inside(int cell, int square, int at, int stride, int point, double scale, double uneven) {
        float[] land = planes.land;
        int end = at + stride;
        double merged = scale * land[at] + land[at + 1];
        for (at += 2; at < end; at += 2) merged = DeltaShape.merge(merged, scale * land[at] + land[at + 1]);
        return DeltaShape.inside(merged, floor.rough[cell * SQUARES + square], uneven, sea.room[point]);
    }

    /** Blocks that the squares take at this scale. */
    double volume(double scale) {
        if (scale == lastScale) return lastVolume;
        lastVolume = sum(scale);
        lastScale = scale;
        return lastVolume;
    }

    private double sum(double scale) {
        if (scale > fielded) takeIn(Math.max(scale, fielded < 0 ? FIRST_FIELDED : 2 * fielded));
        double uneven = DeltaShape.uneven(scale), sum = 0.0;
        for (int c = 0; c < planes.taken; c++) {
            int cell = planes.order[c];
            if (scale < planes.least[cell] || planes.first[cell] < 0 && fill(cell, scale) < 0) continue;
            sum = add(sum, cell, scale, uneven);
        }
        return sum * SQUARE * SQUARE;
    }

    /** The sum with the blocks of one cell. */
    private double add(double sum, int cell, double scale, double uneven) {
        int stride = 2 * planes.arms[cell], land = planes.firstLand[cell];
        for (int square = 0, place = planes.first[cell]; square < SQUARES; square++, place++, land += stride) {
            if (scale < planes.leastHere[place]) continue;
            int point = floor.at(cell, square);
            double depth = floor.seaLevel - sea.height[point];
            double inside = inside(cell, square, land, stride, point, scale, uneven);
            if (DeltaShape.FRONT_TOP + DeltaShape.FRONT_SLOPE * inside <= -depth) continue;
            var line = lines.lines.get(planes.nearest[place]);
            float near = planes.near[place];
            double ground;
            if (near < 0) {
                // Inside the shore the bed is always below the land. Outside, the front may lie lower.
                ground = DeltaShape.bed(line, near);
                if (inside <= 0) ground = Math.min(ground, DeltaShape.FRONT_TOP + DeltaShape.FRONT_SLOPE * inside);
            } else {
                ground = DeltaShape.ground(inside, floor.flat[cell * SQUARES + square], near, line.half, planes.crest[place]);
                if (near < DeltaShape.BANK_BLOCKS) ground = Math.min(ground, DeltaShape.bank(near));
            }
            sum += Math.max(0.0, ground + depth);
        }
        return sum;
    }

    /**
     * The scale at which the squares take this volume, or the end of the range that comes nearest.
     *
     * @param guess where the search begins
     */
    double scale(double volume, double guess) {
        double at = guess, over = volume(at) - volume, low = at, high = at, lowOver = over, highOver = over;
        int guesses = 1;
        if (Math.abs(over) <= TOLERANCE * volume) return at;
        while (lowOver > 0 && low > DeltaShape.LEAST_SCALE) {
            high = low;
            highOver = lowOver;
            low = Math.max(DeltaShape.LEAST_SCALE, low / GUESS_STEP);
            lowOver = volume(low) - volume;
            guesses++;
        }
        while (highOver < 0 && high < DeltaShape.MOST_SCALE) {
            low = high;
            lowOver = highOver;
            high = Math.min(DeltaShape.MOST_SCALE, high * GUESS_STEP);
            highOver = volume(high) - volume;
            guesses++;
        }
        if (lowOver >= 0) return low;
        if (highOver <= 0) return high;
        // False position; the end that stays put counts half (Illinois).
        for (int kept = 0; guesses < GUESSES; guesses++) {
            at = low - lowOver * (high - low) / (highOver - lowOver);
            over = volume(at) - volume;
            if (Math.abs(over) <= TOLERANCE * volume) return at;
            if (over < 0) {
                low = at;
                lowOver = over;
                if (kept < 0) highOver /= 2;
                kept = -1;
            } else {
                high = at;
                highOver = over;
                if (kept > 0) lowOver /= 2;
                kept = 1;
            }
        }
        return low;
    }

    /** Finds the land at a scale for which the volume has been asked. {@link #dry} and {@link #filled} tell of it. */
    void markDry(double scale) {
        if (scale == marked) return;
        marked = scale;
        double uneven = DeltaShape.uneven(scale);
        System.arraycopy(floor.dry, 0, planes.dry, 0, side * side);
        for (int c = 0; c < planes.taken; c++) {
            int cell = planes.order[c], first = planes.first[cell];
            if (first < 0 || scale < planes.least[cell]) continue;
            int stride = 2 * planes.arms[cell], land = planes.firstLand[cell];
            for (int square = 0; square < SQUARES; square++, land += stride) {
                if (scale < planes.leastHere[first + square] || planes.near[first + square] < 0) continue;
                int point = floor.at(cell, square);
                if (inside(cell, square, land, stride, point, scale, uneven) > 0) planes.dry[point] = true;
            }
        }
    }

    /** Whether a square of the window, counted row by row, is land. */
    boolean dry(int at) { return planes.dry[at]; }

    /** Whether it was land before the delta. */
    boolean old(int at) { return floor.dry[at]; }

    /** Whether it is land or the water of an arm. */
    boolean filled(int at) {
        if (planes.dry[at]) return true;
        int i = at % side, j = at / side, cell = j / SIDE * cells + i / SIDE;
        return planes.batch[cell] != 0 && planes.first[cell] >= 0 && planes.near[planes.first[cell] + number(i % SIDE, j % SIDE)] < 0;
    }
}
