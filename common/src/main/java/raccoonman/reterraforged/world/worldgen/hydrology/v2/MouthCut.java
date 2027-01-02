package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import java.util.BitSet;
import java.util.Comparator;
import java.util.PriorityQueue;

/** A low passage from a bare river end to the adjoining sea. The original river stays in place. */
final class MouthCut {
    private static final int PER_WIDTH = 6, RANGE = 3 * PER_WIDTH, RADIUS = RANGE + PER_WIDTH / 2;
    private static final int SIDE = 2 * RADIUS + 1, SIZE = SIDE * SIDE, CENTRE = SIZE / 2;
    /** At most one improvement per step length (axial or diagonal), each with a queue slot. */
    private static final long QUEUE_BYTES = 2L * SIZE * 40;
    private static final double SHORE = -3, SEA = -2, RIVER = -1, BLOCKED = Double.POSITIVE_INFINITY;
    /** Highest ground above the sea that a cut goes through, blocks. A deep river has worn down a higher beach ridge than a brook. */
    private static final double LOW_GROUND = 3, BREACH_PER_DEPTH = 0.6;
    /** Within so many widths of its end. */
    private static final double BREACH_WIDTHS = 2;
    /** The banks of a river without a flare close in from so many widths before its end to so many behind it. */
    private static final double HEAD_WIDTHS = 0.9, HEAD_REST = 0.15;
    /** How far the banks of a river's own cut wander beside their long waves: blocks per block of its width, and at most so many. */
    private static final double BANK_WAVE = 0.05, BANK_WAVE_LIMIT = 2;
    /** The same for the edge of that sand. */
    private static final double HEAD_WAVE = 0.08, HEAD_WAVE_LIMIT = 2;
    /** Blocks beside the new edge in which the bed can rise to it. */
    private static final double BED_RISE = 16;
    /** The sand in the corners of the old head lies at most this high above the sea, blocks. */
    private static final double HEAD_SAND = 1.4;
    /**
     * A water of at most so many columns that this sand cuts off is filled as well, to so many blocks above the sea. A crumb of the sand of
     * that size goes under.
     */
    private static final int REMNANT = 24;
    private static final double REMNANT_SAND = 0.25;
    /** A pool that begins within so many blocks of the river's end and lies so many blocks deeper than the riffle before it. */
    private static final double POOL_NEAR = 24, POOL_DROP = 1.5;
    /** Its front falls over so many blocks, and begins up to so many farther on. */
    private static final int POOL_RAMP = 14, POOL_BENDS = 7;
    /** Holes in its bed are shorter than this along the river, blocks. */
    private static final int POOL_HOLE = 4;
    /** How steeply the dug bed goes down from a shelf in the old basin, and from the banks farther on, blocks to a block, and how unevenly. */
    private static final double FLANK = 0.42, FLANK_UNEVEN = 0.085, BANK_FOOT = 0.8, BANK_UNEVEN = 0.1;
    /**
     * The bed of the river and of a puddle beside them keeps its form up to this steepness, which gives a step of two whole blocks at most.
     * A fill in the river also holds its banks still for some way upstream.
     */
    private static final double STEEPEST = 1.95;
    /** So many blocks beside the written columns belong to this, and so often the land is read for it. */
    private static final int BESIDE = 3;
    static final int LOOKS = 3;
    /** Blocks beside a cut in which a high bank comes down to it. */
    private static final int SLOPE = 8;
    /** A river's own way to the sea has at most so many points, one every sixth of its width. */
    private static final int WAY = 128;
    static final long WAY_BYTES = 64 + 2 * AdaptiveLeaves.arrayBytes((long) Float.BYTES * WAY);
    private final HydrologyInput in;
    private final FluvialReader reader;
    private final DeltaMouths mouths;
    private final BitSet ocean;
    private final Q4PlacementGate.RillIndex kept;
    private final DeltaColumns.Builder existing;
    private final BlockSample sample = new BlockSample();
    private final int stream, x, z;
    private final double width, pitch, highest;
    private final boolean ofRiver;
    private boolean grading;
    /** Of the column read last, its dry ground above the sea, blocks. NaN where it is no plain ground. */
    private double top;
    private final double[] ground = new double[SIZE], cost = new double[SIZE], distance = new double[SIZE];
    private final int[] previous = new int[SIZE];
    private final boolean[] settled = new boolean[SIZE];

    MouthCut(HydrologyInput in, FluvialReader reader, DeltaMouths mouths, Q4PlacementGate.RillIndex kept,
             DeltaColumns.Builder existing, int stream, double width, BitSet ocean) {
        this(in, reader, mouths, kept, existing, stream, width, ocean, LOW_GROUND, false);
    }

    /** The cut of a river that never got its flare: as wide as the river is drawn at its end, and as strong as it is deep. */
    static MouthCut ofRiver(HydrologyInput in, FluvialReader reader, DeltaMouths mouths, Q4PlacementGate.RillIndex kept,
                            DeltaColumns.Builder existing, int stream, BitSet ocean) {
        int end = reader.v.start[stream + 1] - 1;
        return new MouthCut(in, reader, mouths, kept, existing, stream, reader.v.width[end], ocean,
            Math.max(LOW_GROUND, BREACH_PER_DEPTH * reader.v.depth[end]), true);
    }

    private MouthCut(HydrologyInput in, FluvialReader reader, DeltaMouths mouths, Q4PlacementGate.RillIndex kept,
                     DeltaColumns.Builder existing, int stream, double width, BitSet ocean, double highest, boolean ofRiver) {
        this.ofRiver = ofRiver;
        this.highest = highest;
        this.in = in;
        this.reader = reader;
        this.mouths = mouths;
        this.ocean = ocean;
        this.kept = kept;
        this.existing = existing;
        this.stream = stream;
        this.width = width;
        this.pitch = width / PER_WIDTH;
        int end = reader.v.start[stream + 1] - 1;
        x = Math.round(reader.v.x[end]);
        z = Math.round(reader.v.z[end]);
    }

    static long bytes(double width) {
        long side = (long) Math.ceil(7 * width / DeltaColumns.CELL) + 2;
        return (128L << 10) + MouthBanks.BYTES + MouthBed.BYTES + 11 * AdaptiveLeaves.arrayBytes(8L * SIZE) + QUEUE_BYTES
            + side * side * (AdaptiveLeaves.arrayBytes(2L * DeltaColumns.COLUMNS) + 96);
    }

    private double goalX, goalZ;
    private float[][] way;

    /** The axis of the river's own cut that has been laid, x and z in blocks from the river's end. Null before that. */
    float[][] way() { return way; }

    void deposit(MouthSurvey survey, double sand) {
        // Start at the near side of the clear disk. Its diameter is the width
        // that discharges into open water, not that of the upstream channel.
        double lip = 1 - Math.min(.5, .5 * width / Math.hypot(goalX, goalZ));
        survey.add(stream, width, x + lip * goalX, z + lip * goalZ, StrictMath.atan2(goalZ, goalX), sand,
            reader.v.width[reader.v.start[stream + 1] - 1]);
    }

    boolean lay() { return lay(null); }

    boolean lay(RowParallel workers) {
        if (workers != null && workers.threads() > 1 && in.blockBase != null
                && in.blockBase.source() instanceof RiverDeltas.ParallelSeaFloor source) {
            survey(workers, source);
        } else {
            for (int i = 0; i < SIZE; i++) {
                int dx = i % SIDE - RADIUS, dz = i / SIDE - RADIUS;
                ground[i] = dx * dx + dz * dz > RADIUS * RADIUS ? BLOCKED
                    : read(x + (int) Math.round(dx * pitch), z + (int) Math.round(dz * pitch));
            }
        }
        if (ground[CENTRE] != RIVER || !openSea()) return false;
        int end = route();
        if (end < 0) return false;
        return layRoute(end);
    }

    private void survey(RowParallel workers, RiverDeltas.ParallelSeaFloor source) {
        // Only the coordinator can resolve ownership. Borrow the routing planes until the search starts.
        boolean sea = false;
        for (int i = 0; i < SIZE; i++) {
            int dx = i % SIDE - RADIUS, dz = i / SIDE - RADIUS;
            int bx = x + (int) Math.round(dx * pitch), bz = z + (int) Math.round(dz * pitch);
            int r2 = dx * dx + dz * dz;
            int node = r2 > RADIUS * RADIUS ? -1 : nodeToRead(bx, bz);
            previous[i] = node;
            ground[i] = BLOCKED;
            if (node < 0) continue;
            if (r2 > (RADIUS - 1) * (RADIUS - 1) && ocean.get(node)) sea = true;
            if (in.owned[node] == 0) cost[i] = source.seaHeight(bx, bz);
        }
        // openSea needs at least one sea sample on the outer ring.
        if (!sea || previous[CENTRE] < 0) return;
        // The queue and six route-coordinate arrays are absent during the survey.
        long spare = QUEUE_BYTES + 6 * AdaptiveLeaves.arrayBytes(8L * SIZE) - RiverWork.bytes(SIDE);
        int lanes = Math.min(workers.threads(), 1 + (int) (spare / (FluvialReader.PointDetail.SAMPLE_BYTES + 4096)));
        var samples = new BlockSample[lanes];
        var heights = new RiverDeltas.ShoreColumns[lanes];
        for (int i = 0; i < lanes; i++) {
            samples[i] = i == 0 ? sample : new BlockSample();
            heights[i] = source.pointSampler();
        }
        RiverWork.longest(workers, lanes, SIDE, row -> SIDE - Math.abs(row - RADIUS), (lane, row) -> {
            int bz = z + (int) Math.round((row - RADIUS) * pitch);
            for (int i = row * SIDE; i < (row + 1) * SIDE; i++) {
                int node = previous[i];
                if (node < 0) continue;
                int bx = x + (int) Math.round((i % SIDE - RADIUS) * pitch);
                double base = in.owned[node] == 0 ? cost[i] : heights[lane].height(bx, bz);
                if (!Double.isFinite(base)) continue;
                var point = samples[lane];
                ground[i] = classify(bx, bz, node, point, reader.sampleForPlacement(bx, bz, base, point));
            }
        });
    }

    private boolean layRoute(int end) {
        int length = 1;
        for (int at = end; at != CENTRE; at = previous[at]) {
            length++;
        }
        if (ofRiver && length > WAY) return false;
        double[] px = new double[length], pz = new double[length];
        for (int i = length - 1, at = end; i >= 0; i--, at = previous[at]) {
            px[i] = (at % SIDE - RADIUS) * pitch;
            pz[i] = (at / SIDE - RADIUS) * pitch;
        }
        double[] sx = px.clone(), sz = pz.clone();
        smooth(sx);
        smooth(sz);
        double[] bx = sx.clone(), bz = sz.clone();
        double lengthX = px[length - 1], lengthZ = pz[length - 1];
        goalX = lengthX;
        goalZ = lengthZ;
        double turn = Math.copySign(1, MouthPlan.drift(x, z, in.network.seed));
        for (int i = 1; i < length - 1; i++) {
            double bow = turn * 0.08 * Math.sin(Math.PI * i / (length - 1));
            bx[i] -= lengthZ * bow;
            bz[i] += lengthX * bow;
        }
        // Rounding can cross a protected column that the surveyed path skirted.
        return cut(bx, bz) || cut(sx, sz) || cut(px, pz);
    }

    private int nodeToRead(int bx, int bz) {
        int col = (int) Math.floor((bx - in.originX) / in.spacing + 0.5);
        int row = (int) Math.floor((bz - in.originZ) / in.spacing + 0.5);
        if (col < 0 || col >= in.width || row < 0 || row >= in.height
                || !graded(bx, bz) && existing.cell(bx, bz) != null || kept.touches(bx, bz)) return -1;
        int node = row * in.width + col;
        boolean offshore = in.owned[node] == 0;
        if (offshore && (in.nodeKind[node] != HydrologyInput.OCEAN && in.nodeKind[node] != HydrologyInput.UNOWNED_LAND
                || !mouths.owns(node))) return -1;
        return node;
    }

    private double read(int bx, int bz) {
        top = Double.NaN;
        int node = nodeToRead(bx, bz);
        if (node < 0) return BLOCKED;
        return classify(bx, bz, node, sample, placement(bx, bz, in.owned[node] == 0));
    }

    private double classify(int bx, int bz, int node, BlockSample sample, double base) {
        if (!Double.isFinite(base)) return BLOCKED;
        if (!sample.owned) {
            if (base < in.seaLevel) return water(node);
            if (in.nodeKind[node] != HydrologyInput.OCEAN) return BLOCKED;
            return low(bx, bz, base, sample);
        }
        if (sample.lake >= 0 || sample.relict >= 0 || sample.entrenched >= 0 || sample.cliffBand
                || sample.stream >= 0 && sample.stream != stream || DeltaColumns.higherWaterBlock(sample.water, in.seaLevel)) {
            return BLOCKED;
        }
        if (Double.isFinite(sample.water)) {
            if (sample.landform == BlockSample.SEA) return water(node);
            return sample.landform == BlockSample.CHANNEL && sample.stream == stream ? RIVER : BLOCKED;
        }
        return low(bx, bz, sample.height, sample);
    }

    private double placement(int bx, int bz, boolean offshore) { return placement(reader, bx, bz, offshore); }

    private double placement(FluvialReader reader, int bx, int bz, boolean offshore) {
        double base;
        if (in.blockBase == null) base = MouthPlan.base(in, bx, bz);
        else if (offshore && in.blockBase.source() instanceof RiverDeltas.SeaFloor sea) base = sea.seaHeight(bx, bz);
        else base = in.blockBase.source().height(bx, bz);
        return Double.isFinite(base) ? reader.sampleForPlacement(bx, bz, base, sample) : base;
    }

    // Tidal pools cost no excavation, but cannot establish an outlet.
    private double water(int node) {
        return ocean.get(node) ? SEA : SHORE;
    }

    private double low(int bx, int bz, double height, BlockSample point) {
        double above = height - in.seaLevel;
        if (point == sample) top = above;
        double limit = highest;
        // Farther out than the river can be expected to reach the sea it has worn down no more than a brook.
        if (limit > LOW_GROUND && Math.hypot(bx - (double) x, bz - (double) z) > BREACH_WIDTHS * width) limit = LOW_GROUND;
        return height <= in.seaLevel + limit ? Math.max(0, above) : BLOCKED;
    }

    /** Once the cut is laid, its own cells are open to the ground beside it. */
    private boolean graded(int bx, int bz) { return grading && existing.belongs(bx, bz, x, z); }

    static long finishBytes(double width) {
        // The cut and its receiving disk stay within four widths of the end.
        long side = (long) Math.ceil(8 * width) + 2 * (DeltaColumns.CELL + SLOPE);
        // Nine numbers for every station of the river's last stretch and of the way, one and a half blocks apart.
        return 4096 + FluvialReader.PointDetail.SAMPLE_BYTES + AdaptiveLeaves.arrayBytes(Float.BYTES * side * side) + bytes(width)
            + 9L * Double.BYTES * (long) Math.ceil((2 + 0.25 * WAY) * width)
            // The fills over the last pool, a square of its length and the river's width.
            + AdaptiveLeaves.arrayBytes((long) Short.BYTES * (long) Math.pow(2 * (POOL_RAMP + POOL_BENDS) + width + 20, 2))
            // The depths as they are read, before and after, their slopes, and four marks for every column.
            + 3 * AdaptiveLeaves.arrayBytes(Float.BYTES * side * side) + 4 * AdaptiveLeaves.arrayBytes(side * side / Byte.SIZE + Long.BYTES);
    }

    /**
     * Shapes the ground beside a river's own cut. After the floor pass, when the edge of the cut stands: that pass takes new sand at the
     * water for a spit and wears it away, and the bank of the river swings into the notches when it is read.
     */
    void finish(float[][] way) {
        grading = true;
        if (reader.rp.softWaters) {
            closeHead(way[0], way[1]);
            easePool();
        }
        gradeBanks();
        grading = false;
    }

    /**
     * The table turns from the last riffle to the last pool at one row, which lies square across the river. Under a round end that is the
     * foot of the basin. In a river that goes on it reads as a built tank. The bed of the riffle runs out over the pool's front, farther
     * here than there. It is only raised, so no water gets deeper.
     */
    private void easePool() {
        double front = poolFront();
        if (Double.isNaN(front)) return;
        ChannelVectors v = reader.v;
        double[] a = axis(front + 8), b = axis(Math.max(0, front - 8)), from = axis(front);
        double dx = b[0] - a[0], dz = b[1] - a[1], length = Math.hypot(dx, dz);
        if (length == 0) return;
        dx /= length;
        dz /= length;
        int end = v.start[stream + 1] - 1;
        double level = in.seaLevel + DeltaColumns.RIVER_ABOVE_SEA, half = 0.5 * v.width[end] + RiverEdges.amplitude(v.width[end]) + 1;
        int radius = (int) Math.ceil(Math.hypot(POOL_RAMP + POOL_BENDS, half)), side = 2 * radius + 1;
        // Survey first. Each column asks others whose bed is about to be filled.
        short[] fills = new short[side * side];
        for (int j = -radius; j <= radius; j++) {
            in.control.check();
            for (int i = -radius; i <= radius; i++) {
                double along = dx * i + dz * j;
                if (along < 0 || along >= POOL_RAMP + POOL_BENDS || Math.abs(dx * j - dz * i) > half) continue;
                int bx = (int) Math.round(from[0]) + i, bz = (int) Math.round(from[1]) + j;
                double bed = bed(bx, bz, level);
                short code = existing.at(bx, bz);
                // What the cut has dug out of dry ground beside the river.
                boolean dug = Double.isNaN(bed) && DeltaColumns.kind(code) == DeltaColumns.ARM && existing.belongs(bx, bz, x, z);
                if (dug) bed = -DeltaColumns.aboveSea(code);
                // A scour hole of a few blocks is not the depth of the pool.
                double ahead = bed(bx + (int) Math.round(POOL_HOLE * dx), bz + (int) Math.round(POOL_HOLE * dz), level);
                if (ahead < bed && !dug) bed = ahead;
                // The same thread of the river just before the front, where nothing is filled.
                double riffle = bed(bx - (int) Math.round((along + 1) * dx), bz - (int) Math.round((along + 1) * dz), level);
                if (!(riffle < bed)) continue;
                // The bends change across the river and hardly along it. Else they would press the front together.
                double u = bx - 0.75 * along * dx, w = bz - 0.75 * along * dz;
                double wave = 0.7 * ShoreCurve.noise(in.network.seed + 1861, u, w, 12) + 0.3 * ShoreCurve.noise(in.network.seed + 1901, u, w, 6);
                double bend = POOL_BENDS * (0.5 + 0.5 * stretch(wave));
                double depth = riffle + (bed - riffle) * MouthFans.smooth((along - bend) / POOL_RAMP);
                // Once the pool is reached the cut's own bed goes on.
                if (depth < bed - 0.05) fills[(j + radius) * side + i + radius] = DeltaColumns.encode(dug ? DeltaColumns.ARM : DeltaColumns.LAND, -depth);
            }
        }
        for (int at = 0; at < fills.length; at++) {
            if (fills[at] != 0) existing.extend((int) Math.round(from[0]) + at % side - radius, (int) Math.round(from[1]) + at / side - radius, fills[at], x, z);
        }
    }

    /** How far before the end the last riffle turns into a pool, blocks along the river. NaN without such a front close to the end. */
    private double poolFront() {
        var table = reader.v.table;
        if (table == null) return Double.NaN;
        int first = table.start[stream], last = table.start[stream + 1] - 1, low = last;
        double length = reader.arcAt[reader.v.start[stream + 1] - 1];
        for (int i = last; i >= first && length - (i - first) * RiverTable.ROW_BLOCKS <= POOL_NEAR; i--) {
            if (table.deepBy[i] < table.deepBy[low]) low = i;
        }
        int deepest = low;
        for (int i = low; i <= last; i++) if (table.deepBy[i] > table.deepBy[deepest]) deepest = i;
        if (low < first || (table.deepBy[deepest] - table.deepBy[low]) * RiverTable.FINE_BLOCKS < POOL_DROP) return Double.NaN;
        int riffle = table.deepBy[low], foot = low;
        while (table.deepBy[low + 1] <= riffle + 2) low++;
        while (table.deepBy[foot] - riffle < 0.9 * (table.deepBy[deepest] - riffle)) foot++;
        // A front that comes down slowly by itself stays as it is.
        if ((foot - low) * RiverTable.ROW_BLOCKS >= POOL_RAMP) return Double.NaN;
        // The bed begins to fall a little before the row.
        return Math.max(0, length - (low - first) * RiverTable.ROW_BLOCKS + 2);
    }

    /** The point of the river so many blocks before its end, x and z of a column. */
    private double[] axis(double back) {
        ChannelVectors v = reader.v;
        int end = v.start[stream + 1] - 1, q = end;
        while (q - 1 > v.start[stream] && reader.arcAt[end] - reader.arcAt[q - 1] < back) q--;
        double length = reader.arcAt[q] - reader.arcAt[q - 1];
        double t = length > 0 ? Math.clamp((back - (reader.arcAt[end] - reader.arcAt[q])) / length, 0, 1) : 0;
        return new double[]{v.x[q] + t * ((double) v.x[q - 1] - v.x[q]), v.z[q] + t * ((double) v.z[q - 1] - v.z[q])};
    }

    /** Depth of the river's own bed below the sea with the fills laid so far, blocks. NaN outside the river. */
    private double bed(int bx, int bz, double level) {
        short code = existing.at(bx, bz);
        int kind = DeltaColumns.kind(code);
        if (DeltaColumns.flat(kind) || kind == DeltaColumns.LAND && DeltaColumns.aboveSea(code) >= 0) return Double.NaN;
        if (read(bx, bz) != RIVER || !movable() || sample.water > level) return Double.NaN;
        double rest = in.seaLevel - sample.height;
        return kind == DeltaColumns.LAND ? Math.min(rest, -DeltaColumns.aboveSea(code)) : rest;
    }

    /**
     * When the land is read, the last section of the river runs out into every column that the cut has dug, and near the old end it counts
     * far more than the depth written here. The shelf beside it takes no part in that. Two columns of nearly the same written depth then
     * stand apart like the top and the foot of a wall. So the depths are taken as they are read: from every shallower neighbour the dug bed
     * goes down on a slope. Then those are written that give them. What is raised changes how the columns beside it are read, by less each
     * time.
     *
     * @param runout the deposit into which the river's last section runs out, null without one
     * @param land   as it is read with the columns laid so far
     * @param look   how often it was read for this before
     * @return whether another look can find more
     */
    boolean ease(int[] runout, FluvialReader land, int look) {
        grading = true;
        boolean raised = easeWalls(runout, land, look == 0 ? 0.05 : 0.5);
        grading = false;
        return raised;
    }

    /** @param least a column that would rise by less stays, blocks */
    private boolean easeWalls(int[] runout, FluvialReader land, double least) {
        int[] box = box();
        if (box[0] > box[2]) return false;
        int x0 = box[0] - BESIDE - 1, z0 = box[1] - BESIDE - 1, stride = box[2] + BESIDE + 1 - x0, rows = box[3] + BESIDE + 1 - z0;
        float[] depth = new float[stride * rows], slope = new float[depth.length];
        Arrays.fill(depth, Float.NaN);
        BitSet dug = new BitSet(depth.length), own = new BitSet(depth.length), near = new BitSet(depth.length), moving = new BitSet(depth.length);
        for (int j = BESIDE + 1; j < rows - BESIDE - 1; j++) {
            for (int i = BESIDE + 1; i < stride - BESIDE - 1; i++) {
                short code = existing.at(x0 + i, z0 + j);
                int kind = DeltaColumns.kind(code), at = j * stride + i;
                boolean open = kind == DeltaColumns.ARM || kind == DeltaColumns.OPEN;
                if (!open && !(kind == DeltaColumns.LAND && DeltaColumns.aboveSea(code) < 0) || !existing.belongs(x0 + i, z0 + j, x, z)) continue;
                if (open) dug.set(at);
                for (int b = -BESIDE; b <= BESIDE; b++) near.set(at + b * stride - BESIDE, at + b * stride + BESIDE + 1);
            }
        }
        in.control.check();
        for (int at = near.nextSetBit(0); at >= 0; at = near.nextSetBit(at + 1)) {
            int bx = x0 + at % stride, bz = z0 + at / stride;
            double now = depth(land, bx, bz);
            boolean river = !Double.isNaN(now) && sample.owned && sample.landform == BlockSample.CHANNEL && sample.stream == stream;
            // A puddle that the cut runs through is not dug either. The sea keeps its floor.
            boolean standing = !Double.isNaN(now) && sample.owned && sample.landform == BlockSample.SEA && !ocean.get(node(bx, bz));
            if (dug.get(at)) {
                short code = existing.at(bx, bz);
                if (river && DeltaColumns.kind(code) == DeltaColumns.OPEN) own.set(at);
                // Arms are read a little obliquely. What is written here can come out beside this column.
                double here = carried(land, runout, bx, bz, -DeltaColumns.aboveSea(code), own.get(at));
                now = Double.isNaN(now) ? here : Math.max(now, here);
                slope[at] = (float) slope(bx, bz);
            } else if ((river || standing) && existing.belongs(bx, bz, x, z)) {
                slope[at] = (float) STEEPEST;
            }
            depth[at] = (float) now;
            if (slope[at] > 0) moving.set(at);
        }
        float[] eased = depth.clone();
        boolean moved = true;
        while (moved) {
            in.control.check();
            moved = false;
            for (int at = moving.nextSetBit(0); at >= 0; at = moving.nextSetBit(at + 1)) moved |= rise(eased, slope, at, stride);
            for (int at = moving.previousSetBit(depth.length - 1); at >= 0; at = moving.previousSetBit(at - 1)) moved |= rise(eased, slope, at, stride);
        }
        boolean raised = false;
        for (int at = moving.nextSetBit(0); at >= 0; at = moving.nextSetBit(at + 1)) {
            double wanted = Math.max(1, eased[at]);
            if (!(wanted < depth[at] - least)) continue;
            int bx = x0 + at % stride, bz = z0 + at / stride;
            if (!dug.get(at)) {
                existing.extend(bx, bz, DeltaColumns.encode(DeltaColumns.LAND, -wanted), x, z);
                raised = true;
                continue;
            }
            double before = -DeltaColumns.aboveSea(existing.at(bx, bz)), after = written(land, runout, bx, bz, before, wanted);
            // An arm takes the section gradually, so any depth between the lip and the section can be had. Open river water does not.
            int kind = own.get(at) ? DeltaColumns.ARM : DeltaColumns.kind(existing.at(bx, bz));
            if (!own.get(at) && after >= before) continue;
            existing.put(bx, bz, DeltaColumns.encode(kind, -after), 2 * edge());
            raised = true;
        }
        return raised;
    }

    /** The lattice node of a block, -1 outside. */
    private int node(int bx, int bz) {
        int col = (int) Math.floor((bx - in.originX) / in.spacing + 0.5), row = (int) Math.floor((bz - in.originZ) / in.spacing + 0.5);
        return col < 0 || col >= in.width || row < 0 || row >= in.height ? -1 : row * in.width + col;
    }

    /** How deep the water of a column is as it is read, blocks below the sea. NaN on dry ground and in waters that stand higher. */
    private double depth(FluvialReader land, int bx, int bz) {
        int node = node(bx, bz);
        if (node < 0) return Double.NaN;
        double base = placement(land, bx, bz, in.owned[node] == 0);
        if (!Double.isFinite(base)) return Double.NaN;
        // The sea floor under the new columns joins the land only when all of them are stored.
        if (!sample.owned) return base < in.seaLevel ? in.seaLevel - base : Double.NaN;
        return Double.isFinite(sample.water) && !DeltaColumns.higherWaterBlock(sample.water, in.seaLevel) ? in.seaLevel - sample.height : Double.NaN;
    }

    /** Takes the shallowest depth that the slope from a neighbour allows. True when that was less than before. */
    private static boolean rise(float[] eased, float[] slope, int at, int stride) {
        float least = eased[at];
        for (int d = 0; d < 8; d++) {
            float near = eased[at + Lattice.DZ[d] * stride + Lattice.DX[d]] + slope[at] * ((d & 1) == 0 ? 1 : 1.4142f);
            if (near < least) least = near;
        }
        boolean less = least < eased[at] - 1 / 64f;
        if (less) eased[at] = least;
        return less;
    }

    /**
     * Blocks of depth to a block of way. In the old basin of a river's own cut, whose head has closed, like the flank of a bar, everywhere
     * else as steep as a bank under water can be.
     */
    private double slope(int bx, int bz) {
        int seed = in.network.seed;
        double wave = stretch(0.6 * ShoreCurve.noise(seed + 1973, bx, bz, 12) + 0.4 * ShoreCurve.noise(seed + 1997, bx, bz, 6));
        double out = !ofRiver ? 1 : MouthFans.smooth((Math.hypot(bx - (double) x, bz - (double) z) - 0.5 * width) / (0.4 * width));
        double flank = FLANK + FLANK_UNEVEN * wave, bank = BANK_FOOT + BANK_UNEVEN * wave;
        return flank + out * (bank - flank);
    }

    /** How deep a column with this written depth is read, blocks. */
    private double carried(FluvialReader land, int[] runout, int bx, int bz, double depth, boolean river) {
        if (runout == null) return depth;
        double read = MouthSeam.carried(land, stream, Float.intBitsToFloat(runout[MouthFans.RUNOUT]), runout[0], runout[1], bx, bz, depth, river, sample);
        return Double.isNaN(read) ? depth : read;
    }

    /** The depth to write for an arm that shall be read as deep as wanted, blocks. The written one so far is read deeper. */
    private double written(FluvialReader land, int[] runout, int bx, int bz, double now, double wanted) {
        double none = carried(land, runout, bx, bz, 0, true), one = carried(land, runout, bx, bz, 1, true);
        // Read at full weight the depth is a straight line: the section's part of it and what is left of the written one.
        double share = 1 - (one - none);
        if (share <= 0) return wanted;
        double low = MouthSeam.LIP, high = Math.max(now, MouthSeam.LIP + MouthSeam.LIP_RUN);
        for (int k = 0; k < 16; k++) {
            double middle = 0.5 * (low + high);
            if (middle + MouthSeam.hold(middle) * (none - share * middle) < wanted) low = middle;
            else high = middle;
        }
        return 0.5 * (low + high);
    }

    /** The cells of this cut: first x and z, then the ones behind the last. The first lies behind the last without any. */
    private int[] box() {
        int[] box = {Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE};
        existing.forCells((cx, cz) -> {
            if (!existing.belongs(cx, cz, x, z)) return;
            box[0] = Math.min(box[0], cx);
            box[1] = Math.min(box[1], cz);
            box[2] = Math.max(box[2], cx + DeltaColumns.CELL);
            box[3] = Math.max(box[3], cz + DeltaColumns.CELL);
        });
        return box;
    }

    /** Where a ridge would end in a wall over the new water, it comes down to it over a few blocks. */
    private void gradeBanks() {
        int[] box = box();
        if (box[0] > box[2]) return;
        int x0 = box[0] - SLOPE, z0 = box[1] - SLOPE, stride = box[2] + SLOPE - x0, rows = box[3] + SLOPE - z0;
        float[] far = new float[stride * rows];
        for (int i = 0; i < far.length; i++) {
            int bx = x0 + i % stride, bz = z0 + i / stride;
            boolean dug = DeltaColumns.kind(existing.at(bx, bz)) == DeltaColumns.ARM && existing.belongs(bx, bz, x, z);
            far[i] = dug ? 0 : SLOPE + 1;
        }
        for (int i = stride + 1; i < far.length - stride - 1; i++) spread(far, i, -1, stride);
        for (int i = far.length - stride - 2; i > stride; i--) spread(far, i, 1, stride);
        for (int j = 1; j < rows - 1; j++) {
            in.control.check();
            for (int i = 1; i < stride - 1; i++) {
                double distance = far[j * stride + i];
                int bx = x0 + i, bz = z0 + j;
                if (distance <= 0 || distance > SLOPE) continue;
                short code = existing.at(bx, bz);
                boolean sand = DeltaColumns.kind(code) == DeltaColumns.LAND && DeltaColumns.aboveSea(code) >= 0 && existing.belongs(bx, bz, x, z);
                if (code != 0 && !sand) continue;
                read(bx, bz);
                double foot = 0.9 + 0.85 * (distance - 1) + 0.4 * MouthFans.noise(in.network.seed, bx, bz);
                // The sand of the closed head waits for a bank that swings. Under high ground it does nothing.
                if (!(top > foot + 0.4) || sand && top < HEAD_SAND + 1 || besideHigherWater(bx, bz, new byte[3][3], 1)) continue;
                existing.extend(bx, bz, DeltaColumns.encode(DeltaColumns.LOWERED, foot), x, z);
            }
        }
    }

    private static void spread(float[] far, int i, int step, int stride) {
        float side = Math.min(far[i + step], far[i + step * stride]) + 1;
        float corner = Math.min(far[i + step * stride + 1], far[i + step * stride - 1]) + 1.4142f;
        far[i] = Math.min(far[i], Math.min(side, corner));
    }

    // Only sea connected to the outer ring on both grids counts toward the goal disk.
    private boolean openSea() {
        int tail = 0;
        for (int i = 0; i < SIZE; i++) {
            int dx = i % SIDE - RADIUS, dz = i / SIDE - RADIUS;
            if (ground[i] == SEA && dx * dx + dz * dz > (RADIUS - 1) * (RADIUS - 1)) {
                settled[i] = true;
                previous[tail++] = i;
            }
        }
        if (tail == 0) return false;
        for (int i = 0; i < tail; i++) {
            int at = previous[i];
            for (int d = 0; d < 8; d += 2) {
                int next = at + Lattice.DZ[d] * SIDE + Lattice.DX[d];
                if (next < 0 || next >= SIZE || Math.abs(next % SIDE - at % SIDE) > 1) continue;
                if (ground[next] == SEA && !settled[next]) {
                    settled[next] = true;
                    previous[tail++] = next;
                }
            }
        }
        for (int i = 0; i < SIZE; i++) if (ground[i] == SEA && !settled[i]) ground[i] = SHORE;
        Arrays.fill(settled, false);
        return true;
    }

    // A width of open sea must fit at the far end, beyond the sand rather than in a thin tidal slit.
    private boolean sea(int at) {
        int r = PER_WIDTH / 2;
        for (int j = -r; j <= r; j++) for (int i = -r; i <= r; i++) {
            if (i * i + j * j <= r * r && ground[at + j * SIDE + i] != SEA) return false;
        }
        return true;
    }

    private int route() {
        Arrays.fill(cost, BLOCKED);
        Arrays.fill(distance, BLOCKED);
        for (int at = 0; at < SIZE; at++) {
            int x = at % SIDE - RADIUS, z = at / SIDE - RADIUS;
            if (x * x + z * z > RANGE * RANGE) continue;
            double rise = 0;
            for (int j = -1; j <= 1; j++) for (int i = -1; i <= 1; i++) {
                double h = ground[at + j * SIDE + i];
                if (h >= 0) rise += 1 + h * h;
            }
            cost[at] = 1 + rise / 3;
        }
        distance[CENTRE] = 0;
        // Keep the scan's row-major tie order and double costs.
        record Step(int cell, double cost) {}
        var queue = new PriorityQueue<>(Comparator.comparingDouble(Step::cost).thenComparingInt(Step::cell));
        queue.add(new Step(CENTRE, 0));
        while (!queue.isEmpty()) {
            int at = queue.remove().cell();
            if (settled[at]) continue;
            if (sea(at)) return at;
            settled[at] = true;
            for (int d = 0; d < 8; d++) {
                int next = at + Lattice.DZ[d] * SIDE + Lattice.DX[d];
                double through = distance[at] + cost[next] * ((d & 1) == 0 ? 1 : Math.sqrt(2));
                if (through < distance[next]) {
                    previous[next] = at;
                    distance[next] = through;
                    queue.add(new Step(next, through));
                }
            }
        }
        return -1;
    }

    static void smooth(double[] line) {
        for (int pass = 0; pass < 3; pass++) {
            double last = line[0];
            for (int i = 1; i < line.length - 1; i++) {
                double here = line[i];
                line[i] = 0.25 * (last + 2 * here + line[i + 1]);
                last = here;
            }
        }
    }

    /** Half the width that is always free, and half the width that the banks swing about, blocks. */
    private double core() { return width / 6 + 1; }

    private double edge() { return core() + 0.09 * width; }

    private double bankWave() { return Math.min(BANK_WAVE * width, BANK_WAVE_LIMIT); }

    /** Short irregular bends of a new shore, -1 to 1. */
    private double wander(int bx, int bz) {
        int seed = in.network.seed;
        return stretch(0.6 * ShoreCurve.noise(seed + 1747, bx, bz, 10) + 0.4 * ShoreCurve.noise(seed + 1801, bx, bz, 5));
    }

    /** Interpolated noise seldom comes near its limits of -1 and 1. No clamp: its level stretches would be straight shores. */
    private static double stretch(double wave) { return 1.4 * wave / (0.4 + Math.abs(wave)); }

    private boolean cut(double[] px, double[] pz) {
        var made = new DeltaColumns.Builder();
        double core = core(), edge = edge();
        var shores = reader.rp.softWaters ? new MouthBanks(reader, stream, 2 * edge) : null;
        var bed = shores == null ? null : new MouthBed();
        int end = reader.v.start[stream + 1] - 1;
        double drawn = reader.v.width[end], inlet = reader.v.depth[end];
        double allowance = shores == null ? 0 : RiverEdges.amplitude(2 * edge);
        double bends = ofRiver ? bankWave() : 0;
        double extent = shores == null ? edge : core + 2 * (allowance + bends);
        double[] arc = new double[px.length];
        int last = px.length - 1;
        double radius = width / 2;
        int left = 0, right = 0, top = 0, bottom = 0;
        for (int k = 0; k < px.length; k++) {
            if (k > 0) arc[k] = arc[k - 1] + Math.hypot(px[k] - px[k - 1], pz[k] - pz[k - 1]);
            double reach = k == last ? Math.max(extent, radius) : extent;
            left = Math.min(left, (int) Math.floor(px[k] - reach));
            right = Math.max(right, (int) Math.ceil(px[k] + reach));
            top = Math.min(top, (int) Math.floor(pz[k] - reach));
            bottom = Math.max(bottom, (int) Math.ceil(pz[k] + reach));
        }
        // The same eight neighbours as MouthPlan.Window. Only three rows are live in this scan.
        byte[][] banks = new byte[3][right - left + 3];
        for (int j = top; j <= bottom; j++) {
            in.control.check();
            byte[] first = banks[0];
            banks[0] = banks[1];
            banks[1] = banks[2];
            banks[2] = first;
            Arrays.fill(first, (byte) 0);
            for (int i = left; i <= right; i++) {
                double d = Double.POSITIVE_INFINITY, along = 0, across = 0;
                for (int k = 1; k < px.length; k++) {
                    double near = ShoreCurve.distance(i, j, px[k - 1], pz[k - 1], px[k], pz[k]);
                    if (near >= d) continue;
                    d = near;
                    double u = px[k] - px[k - 1], v = pz[k] - pz[k - 1], len = arc[k] - arc[k - 1];
                    if (len > 0) {
                        double a = i - px[k - 1], b = j - pz[k - 1];
                        along = arc[k - 1] + Math.clamp((a * u + b * v) / len, 0, len);
                        across = u * b - v * a;
                    }
                }
                // Clear low spits between the survey samples across the whole receiving disk.
                double dx = i - px[last], dz = j - pz[last];
                double goal = dx * dx + dz * dz;
                boolean inside = goal <= radius * radius;
                if (d >= extent && !inside) continue;
                int bx = x + i, bz = z + j;
                // Centre the signed swing one amplitude outside the clear throat.
                // Clamping the inward excursion to the throat would draw a straight line.
                double half;
                if (shores == null) {
                    double wave = ShoreCurve.noise(in.network.seed, bx, bz, width * 0.55);
                    half = core + (edge - core) * (0.5 + 0.5 * wave);
                } else {
                    half = core + allowance + shores.swing(across > 0, along);
                    // The long waves of a bank this wide can stand still for thirty blocks, which reads as a wall along the grid.
                    if (bends > 0) half += bends * (1 + wander(bx, bz));
                }
                if (d > half && !inside) continue;
                double ground = read(bx, bz);
                if (ground == BLOCKED || ground >= 0 && besideHigherWater(bx, bz, banks, i - left + 1)) {
                    if (inside || d <= core) return false;
                    continue;
                }
                if (bed != null) {
                    // One continuous section through the wet cap, tidal pools and new cut.
                    // A second tongue on the old heading would leave a ridge between the two.
                    double deep = MouthBed.joined(inlet, Math.min(inlet, 2.4), along, drawn);
                    double depth = bed.depth(bx, bz, Math.copySign(d, across), half, deep, .85, shores.wall(across > 0, along));
                    if (ground >= 0) {
                        made.put(bx, bz, DeltaColumns.encode(DeltaColumns.ARM, -depth), 2 * half);
                    } else if (d < half && sample.owned && movable()) {
                        double old = in.seaLevel - sample.height;
                        if (ground == RIVER) depth = MouthBed.joined(old, depth, along, .26 * drawn);
                        if (depth > old + .6 * Planform.smooth(d / half)) {
                            made.put(bx, bz, DeltaColumns.encode(DeltaColumns.OPEN, -depth), 0);
                        }
                    }
                    continue;
                }
                if (ground < 0) continue;
                double fraction = d * d / (half * half);
                if (inside) fraction = Math.min(fraction, goal / (radius * radius));
                double depth = 0.7 + Math.min(5, width * 0.08) * (1 - fraction);
                made.put(bx, bz, DeltaColumns.encode(DeltaColumns.ARM, -depth), 2 * half);
            }
        }
        if (made.isEmpty()) return false;
        if (ofRiver) {
            way = new float[2][px.length];
            for (int k = 0; k < px.length; k++) {
                way[0][k] = (float) px[k];
                way[1][k] = (float) pz[k];
            }
        }
        existing.lay(made.from(x, z, drawn >= 12 ? drawn : 0, bed != null));
        return true;
    }

    /**
     * A river without its flare is wider than its cut. Half of the old round end would stand beside the channel as a basin. The banks
     * close in on the cut instead: sand fills the slack corners, and the bed rises to the new edge.
     */
    private void closeHead(float[] px, float[] pz) {
        ChannelVectors v = reader.v;
        int end = v.start[stream + 1] - 1, last = px.length - 1;
        double drawn = v.width[end], level = in.seaLevel + DeltaColumns.RIVER_ABOVE_SEA;
        double run = tide(HEAD_WIDTHS * drawn, level);
        if (run < 0.25 * drawn) return;
        double lane = core() + RiverEdges.amplitude(2 * edge()) + bankWave();
        var shores = new MouthBanks(reader, stream, 2 * edge());
        var others = joining(run + drawn);
        int before = 0;
        while (end - before > v.start[stream] && reader.arcAt[end] - reader.arcAt[end - before] < run + drawn) before++;
        double[] lx = new double[before + px.length], lz = new double[lx.length], at = new double[lx.length];
        for (int k = 0; k < before; k++) {
            int q = end - before + k;
            lx[k] = v.x[q] - (double) x;
            lz[k] = v.z[q] - (double) z;
            at[k] = reader.arcAt[q] - reader.arcAt[end];
        }
        for (int k = 0; k < px.length; k++) {
            lx[before + k] = px[k];
            lz[before + k] = pz[k];
            if (k > 0) at[before + k] = at[before + k - 1] + Math.hypot((double) px[k] - px[k - 1], (double) pz[k] - pz[k - 1]);
        }
        // The survey reads the banks at rest. Swinging and drawn apart they stand at most this far out.
        double bank = 0.5 * drawn + 2 * RiverEdges.amplitude(drawn) + 1;
        // Water is what lies within reach of any station. The nearest one alone jumps from the river to the cut on the inside of the turn.
        int count = 0;
        for (int k = 1; k < lx.length; k++) count += stations(at[k] - at[k - 1]);
        double[] sx = new double[count], sz = new double[count], back = new double[count], left = new double[count], right = new double[count];
        double[] ux = new double[count], uz = new double[count];
        int n = 0;
        for (int k = 1; k < lx.length; k++) {
            double length = at[k] - at[k - 1];
            int steps = stations(length);
            for (int i = 0; i < steps; i++, n++) {
                double t = (double) i / steps, along = at[k - 1] + t * length;
                ux[n] = lx[k] - lx[k - 1];
                uz[n] = lz[k] - lz[k - 1];
                sx[n] = lx[k - 1] + t * ux[n];
                sz[n] = lz[k - 1] + t * uz[n];
                back[n] = along;
                double closing = MouthFans.smooth((along + run) / (run + HEAD_REST * drawn));
                left[n] = bank + closing * (lane + shores.swing(false, along) - bank);
                right[n] = bank + closing * (lane + shores.swing(true, along) - bank);
            }
        }
        int radius = (int) Math.ceil(Math.max(run, 0.5 * drawn) + bank), side = 2 * radius + 1;
        BitSet sand = new BitSet(side * side), filled = new BitSet(side * side);
        for (int j = -radius; j <= radius; j++) {
            in.control.check();
            // A surviving column must be within bank of a river station in (-run, 0].
            // Bound that union outwards, then keep the original station order for both distances.
            int from = radius + 1, to = -radius - 1;
            for (int k = 0; k < count && back[k] <= 0; k++) {
                if (back[k] <= -run || Math.abs(j - sz[k]) > bank + 1) continue;
                from = Math.min(from, (int) Math.floor(sx[k] - bank));
                to = Math.max(to, (int) Math.ceil(sx[k] + bank));
            }
            for (int i = Math.max(-radius, from); i <= Math.min(radius, to); i++) {
                // Blocks beyond the new edge, negative inside it.
                double beyond = Double.POSITIVE_INFINITY, river = beyond, along = 0;
                for (int k = 0; k < count; k++) {
                    double a = i - sx[k], b = j - sz[k], d = Math.sqrt(a * a + b * b);
                    if (back[k] <= 0 && d < river) {
                        river = d;
                        along = back[k];
                    }
                    beyond = Math.min(beyond, d - (ux[k] * b - uz[k] * a > 0 ? right[k] : left[k]));
                    if (beyond < -BED_RISE) break;
                }
                if (along <= -run || river > bank || beyond < -BED_RISE) continue;
                int bx = x + i, bz = z + j;
                short code = existing.at(bx, bz);
                int kind = DeltaColumns.kind(code);
                boolean open = kind == DeltaColumns.ARM || kind == DeltaColumns.OPEN;
                // The cut and its goal at the sea stay. Farther out only the floor pass has let a puddle into the old end.
                if (DeltaColumns.flat(kind) || open && (beyond < bankWave() + 0.5 || Math.hypot(i - (double) px[last], j - (double) pz[last]) <= 0.5 * width)
                        || onTheWayOf(others, i, j)) continue;
                // On the outside of the turn the disks smooth the swing of the bank away.
                double ground = read(bx, bz), noise = MouthFans.noise(in.network.seed, bx, bz);
                beyond += Math.min(HEAD_WAVE * drawn, HEAD_WAVE_LIMIT) * wander(bx, bz);
                double above;
                if (top >= 0) {
                    // The bank can swing out over this dry strip when it is read. Sand lies there then, not a moat round the new corner.
                    // It never stands above the ground that is there now.
                    if (beyond < 0) continue;
                    above = Math.min(0.5 * top, HEAD_SAND);
                } else {
                    // A puddle beyond the new edge goes with the river's corner.
                    if (ground != RIVER && !(ground == SHORE && beyond >= 0) || !movable() || sample.water > level) continue;
                    // In patches like the beach around it. One height would show the outline of the old end.
                    above = beyond >= 0 ? Math.clamp(0.45 + 0.05 * beyond + 0.6 * noise, 0.1, HEAD_SAND)
                        : -1 + 0.7 * beyond * (1 + 0.25 * noise);
                    double now = kind == DeltaColumns.LAND ? DeltaColumns.aboveSea(code) : sample.height - in.seaLevel;
                    if (above <= now) continue;
                }
                existing.extend(bx, bz, DeltaColumns.encode(DeltaColumns.LAND, above), x, z);
                if (above < 0) continue;
                int spot = (j + radius) * side + i + radius;
                sand.set(spot);
                if (!(top >= 0)) filled.set(spot);
            }
        }
        closeRemnants(sand, filled, radius);
    }

    /**
     * Crumbs of the new sand that stand alone in the water go under again. Then waters of a few columns that it has cut off from the river
     * and the sea go under it.
     *
     * @param sand   the new sand
     * @param filled where water stood before
     */
    private void closeRemnants(BitSet sand, BitSet filled, int radius) {
        int side = 2 * radius + 1;
        int[] walk = new int[REMNANT];
        var seen = new BitSet(side * side);
        for (int p = filled.nextSetBit(0); p >= 0; p = filled.nextSetBit(p + 1)) {
            if (seen.get(p)) continue;
            int count = remnant(walk, seen, p, radius, DRY);
            boolean made = true;
            for (int k = 0; k < count && made; k++) made = filled.get(walk[k]);
            for (int k = 0; k < count && made; k++) lay(walk[k], radius, -1);
        }
        seen.clear();
        for (int p = sand.nextSetBit(0); p >= 0; p = sand.nextSetBit(p + 1)) {
            for (int d = 0; d < 4; d++) {
                int i = p % side + FluvialReader.OFFSET_X[d], j = p / side + FluvialReader.OFFSET_Z[d];
                if (i < 0 || j < 0 || i >= side || j >= side || seen.get(j * side + i) || standing(x + i - radius, z + j - radius) != WET) continue;
                int count = remnant(walk, seen, j * side + i, radius, WET);
                for (int k = 0; k < count; k++) lay(walk[k], radius, REMNANT_SAND);
            }
        }
    }

    private void lay(int at, int radius, double above) {
        int side = 2 * radius + 1;
        existing.extend(x + at % side - radius, z + at / side - radius, DeltaColumns.encode(DeltaColumns.LAND, above), x, z);
    }

    /** The columns of a small enclosed water, or of a crumb of land, 0 for one that goes on. */
    private int remnant(int[] walk, BitSet seen, int from, int radius, int kind) {
        int side = 2 * radius + 1, count = 1;
        boolean closed = true;
        walk[0] = from;
        seen.set(from);
        for (int k = 0; k < count && closed; k++) {
            for (int d = 0; d < 4 && closed; d++) {
                int i = walk[k] % side + FluvialReader.OFFSET_X[d], j = walk[k] / side + FluvialReader.OFFSET_Z[d], at = j * side + i;
                if (i < 0 || j < 0 || i >= side || j >= side) closed = false;
                else if (seen.get(at)) {
                    int known = 0;
                    while (known < count && walk[known] != at) known++;
                    // What has been seen before and is still there was too large.
                    if (known == count) closed = standing(x + i - radius, z + j - radius) == 1 - kind;
                } else {
                    int here = standing(x + i - radius, z + j - radius);
                    if (here == 1 - kind) continue;
                    if (here == FOREIGN || count == walk.length) closed = false;
                    else {
                        walk[count++] = at;
                        seen.set(at);
                    }
                }
            }
        }
        return closed ? count : 0;
    }

    private static final int DRY = 0, WET = 1, FOREIGN = 2;

    /** What stands here once the columns laid so far are read. The waters of others are not this river's to fill. */
    private int standing(int bx, int bz) {
        short code = existing.at(bx, bz);
        int kind = DeltaColumns.kind(code);
        if (code != 0 && existing.belongs(bx, bz, x, z)) {
            return kind == DeltaColumns.ARM || kind == DeltaColumns.OPEN || kind == DeltaColumns.LAND && DeltaColumns.aboveSea(code) < 0 ? WET : DRY;
        }
        double ground = read(bx, bz);
        if (ground < 0) return movable() ? WET : FOREIGN;
        return Double.isNaN(top) ? FOREIGN : DRY;
    }

    private static int stations(double length) { return Math.max(1, (int) Math.ceil(length / 1.5)); }

    /**
     * How far up from its end the river lies at the sea, on the blocks. Beyond that its banks hold it higher, and no sand can lie at its
     * level.
     */
    private double tide(double most, double level) {
        ChannelVectors v = reader.v;
        int end = v.start[stream + 1] - 1, q = end;
        for (double back = 0; back < most; back += 2) {
            while (q > v.start[stream] && reader.arcAt[end] - reader.arcAt[q - 1] < back) q--;
            if (q == v.start[stream]) return back - 4;
            double length = reader.arcAt[q] - reader.arcAt[q - 1];
            double t = length > 0 ? Math.clamp((back - (reader.arcAt[end] - reader.arcAt[q])) / length, 0, 1) : 0;
            double kind = read((int) Math.round(v.x[q] + t * ((double) v.x[q - 1] - v.x[q])), (int) Math.round(v.z[q] + t * ((double) v.z[q - 1] - v.z[q])));
            // A bar in midstream says nothing about the level.
            if (kind == BLOCKED || kind == RIVER && sample.water > level) return back - 4;
        }
        return most;
    }

    /** Whether the bed of the sampled column may be laid anew. A surveyed section describes its blocks without holding them. */
    private boolean movable() {
        return sample.exactColumn == null || ofRiver && !sample.exactColumn.overridesPlacement();
    }

    /** The rivers with water that end within so many blocks of this end. */
    private int[] joining(double blocks) {
        ChannelVectors v = reader.v;
        return java.util.stream.IntStream.range(0, v.streamCount).filter(s -> {
            int last = v.start[s + 1] - 1;
            return s != stream && last > v.start[s] && !v.isDry(s)
                && Math.hypot(v.x[last] - (double) x, v.z[last] - (double) z) < blocks + v.width[last];
        }).toArray();
    }

    /** A tributary runs on under the river to its middle. No sand may lie on that way. */
    private boolean onTheWayOf(int[] others, int i, int j) {
        ChannelVectors v = reader.v;
        for (int s : others) {
            int last = v.start[s + 1] - 1;
            double free = 0.5 * v.width[last] + RiverEdges.amplitude(v.width[last]) + 4;
            for (int q = last; q > v.start[s] && reader.arcAt[last] - reader.arcAt[q] < 2 * width; q--) {
                if (ShoreCurve.distance(i, j, v.x[q - 1] - (double) x, v.z[q - 1] - (double) z, v.x[q] - (double) x, v.z[q] - (double) z) < free) return true;
            }
        }
        return false;
    }

    boolean besideHigherWater(int bx, int bz, byte[][] banks, int at) {
        for (int dz = -1; dz <= 1; dz++) {
            byte[] row = banks[dz + 1];
            for (int dx = -1; dx <= 1; dx++) {
                if (dx == 0 && dz == 0) continue;
                if (row[at + dx] == 0) {
                    int col = (int) Math.floor((bx + dx - in.originX) / in.spacing + 0.5);
                    int line = (int) Math.floor((bz + dz - in.originZ) / in.spacing + 0.5);
                    if (col < 0 || col >= in.width || line < 0 || line >= in.height) continue;
                    if (!Double.isFinite(placement(bx + dx, bz + dz, in.owned[line * in.width + col] == 0))) continue;
                    row[at + dx] = (byte) (DeltaColumns.higher(sample.water, in.seaLevel, reader.rp) ? 2 : 1);
                }
                if (row[at + dx] == 2) return true;
            }
        }
        return false;
    }
}
