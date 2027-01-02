package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/**
 * Whether the water in front of a river end can receive the river, on the blocks themselves. The lattice can name a sea that is dry
 * ground there, and a puddle is no outlet. Only the solve asks.
 */
final class MouthWater {
    /** Water that leads this many widths away from the end goes on beyond the survey, blocks of it do not have to be counted. */
    private static final int REACH_WIDTHS = 2;
    /** The river itself is followed this many widths round its end, so that water beside the last stretch counts. */
    private static final double RIVER_WIDTHS = 0.75;

    /** Columns that a plan would open and has not written yet. */
    @FunctionalInterface
    interface Opened { boolean at(int x, int z); }

    private final HydrologyInput in;
    private final FluvialReader reader;
    private final DeltaColumns.Builder columns;
    private final Opened opened;
    private final BlockSample sample = new BlockSample();
    private final int stream, endX, endZ, reach, side;
    private final double width, own;
    private final boolean[] seen;
    private final int[] queue;

    /** @param width of the river at its end, blocks */
    MouthWater(HydrologyInput in, FluvialReader reader, DeltaColumns.Builder columns, int stream, double width, Opened opened) {
        this.in = in;
        this.reader = reader;
        this.columns = columns;
        this.stream = stream;
        this.width = width;
        this.opened = opened;
        int end = reader.v.start[stream + 1] - 1;
        endX = Math.round(reader.v.x[end]);
        endZ = Math.round(reader.v.z[end]);
        own = Math.max(RIVER_WIDTHS * width, 0.5 * width + 4);
        reach = reach(width);
        side = 2 * reach + 1;
        seen = new boolean[side * side];
        queue = new int[seen.length];
    }

    private static int reach(double width) { return (int) Math.ceil(REACH_WIDTHS * width) + 8; }

    static long bytes(double width, HeapRegions regions) {
        long edge = 2L * reach(width) + 1;
        return 4096 + FluvialReader.PointDetail.SAMPLE_BYTES + regions.array(edge * edge) + regions.array(Integer.BYTES * edge * edge);
    }

    /** From the end of the river, through its own last stretch and its arms. */
    boolean receivesRiver() { return receives(endX, endZ, true); }

    /**
     * From one column of standing water. Asked again from the same water it says no, since that has been counted already.
     *
     * @param through whether the river and its arms carry the search on
     */
    boolean receives(int x, int z, boolean through) {
        int count = 0, tail = visit(x, z, 0);
        // As much water as a square of the river's width, or a way out of the survey.
        double enough = width * width;
        for (int head = 0; head < tail; head++) {
            int at = queue[head], bx = endX - reach + at % side, bz = endZ - reach + at / side;
            int kind = kind(bx, bz);
            if (kind == LAKE) return true;
            if (kind == DRY || kind == RIVER && !through) continue;
            // A brook leads as far away as a sea does. Of another river only the amount of water counts.
            if (kind != RIVER && ++count >= enough) return true;
            if (kind == STANDING) {
                double dx = bx - (double) endX, dz = bz - (double) endZ;
                if (dx * dx + dz * dz >= REACH_WIDTHS * REACH_WIDTHS * enough) return true;
            }
            tail = visit(bx - 1, bz, tail);
            tail = visit(bx + 1, bz, tail);
            tail = visit(bx, bz - 1, tail);
            tail = visit(bx, bz + 1, tail);
        }
        return false;
    }

    private int visit(int x, int z, int tail) {
        int i = x - endX + reach, j = z - endZ + reach;
        if (i < 0 || j < 0 || i >= side || j >= side || seen[j * side + i]) return tail;
        seen[j * side + i] = true;
        queue[tail] = j * side + i;
        return tail + 1;
    }

    private static final int DRY = 0, RIVER = 1, STANDING = 2, LAKE = 3, OTHER_RIVER = 4;

    private int kind(int x, int z) {
        short code = columns.at(x, z);
        int type = DeltaColumns.kind(code);
        if (type == DeltaColumns.ARM || type == DeltaColumns.OPEN) {
            // The arms of another mouth lie at the sea and lead to it.
            return columns.foreign(x, z, endX, endZ, stream) ? STANDING : RIVER;
        }
        if (type == DeltaColumns.LAND && DeltaColumns.aboveSea(code) >= 0) return DRY;
        if (opened != null && opened.at(x, z)) return RIVER;
        int i = (int) Math.floor((x - in.originX) / in.spacing + 0.5), j = (int) Math.floor((z - in.originZ) / in.spacing + 0.5);
        if (i < 0 || j < 0 || i >= in.width || j >= in.height) return DRY;
        double base;
        if (in.blockBase == null) base = MouthPlan.base(in, x, z);
        else if (in.owned[j * in.width + i] == 0 && in.blockBase.source() instanceof RiverDeltas.SeaFloor sea) base = sea.seaHeight(x, z);
        else base = in.blockBase.source().height(x, z);
        if (!Double.isFinite(base)) return DRY;
        reader.sampleForPlacement(x, z, base, sample);
        if (!sample.owned) return base < in.seaLevel ? STANDING : DRY;
        if (!Double.isFinite(sample.water) || DeltaColumns.higherWaterBlock(sample.water, in.seaLevel)) return DRY;
        if (sample.lake >= 0) return LAKE;
        if (sample.landform == BlockSample.SEA) return STANDING;
        if (sample.landform != BlockSample.CHANNEL || sample.stream < 0) return DRY;
        // A tributary brings water, it takes none away.
        if (sample.stream != stream) return reader.v.receiving[sample.stream] == stream ? DRY : OTHER_RIVER;
        double dx = x - (double) endX, dz = z - (double) endZ;
        return dx * dx + dz * dz <= own * own ? RIVER : DRY;
    }
}
