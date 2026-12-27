package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/** The submerged continuation of an outlet. Only the solve needs its local frame. */
final class MouthTongue {
    final int stream, seed;
    final double x, z, dx, dz, width, depth, turn, length, feather;
    final int left, top, right, bottom;

    static MouthTongue at(FluvialReader reader, int mx, int mz, int seed) {
        int q = RiverCoast.crossing(reader, mx, mz);
        if (q < 0) return null;
        int stream = reader.streamOf(q);
        ChannelVectors v = reader.v;
        int end = v.start[stream + 1] - 1;
        if (DeltaColumns.higherWaterBlock(v.water[end], reader.h.seaLevel) || v.width[end] <= 0) return null;
        return new MouthTongue(v, stream, end, MouthPlan.drift(mx, mz, seed), seed);
    }

    private MouthTongue(ChannelVectors v, int stream, int end, double drift, int seed) {
        this.stream = stream;
        this.seed = seed + 37 * (int) v.x[end] + 19 * (int) v.z[end];
        x = v.x[end];
        z = v.z[end];
        width = v.width[end];
        depth = v.depth[end];
        double heading = DeltaMouths.heading(v, stream, 0.4 * width);
        dx = StrictMath.cos(heading);
        dz = StrictMath.sin(heading);
        turn = Math.copySign(width * (0.38 + 0.42 * Math.abs(drift)), drift);
        length = (2.35 + 0.36 * Math.abs(drift)) * width;
        feather = Math.clamp(0.53 * width, 15, 30);
        double pad = width * 0.65 + 7 + Math.abs(turn);
        left = cell(x + Math.min(0, length * dx) - pad);
        top = cell(z + Math.min(0, length * dz) - pad);
        right = cell(x + Math.max(0, length * dx) + pad);
        bottom = cell(z + Math.max(0, length * dz) + pad);
    }

    private static int cell(double at) {
        return (int) Math.floor(at / DeltaColumns.CELL) * DeltaColumns.CELL;
    }

    boolean touches(int bx, int bz) {
        double u = bx + DeltaColumns.CELL * 0.5 - x, v = bz + DeltaColumns.CELL * 0.5 - z;
        double along = u * dx + v * dz;
        double pad = DeltaColumns.CELL * 0.71;
        if (along < -width * 0.2 - pad || along > length + pad) return false;
        double across = v * dx - u * dz;
        return Math.abs(across) <= width * 0.65 + 6 + Math.abs(turn) + pad;
    }

    short bed(int bx, int bz, double sea, double base, BlockSample sample) {
        boolean river = sample.landform == BlockSample.CHANNEL && sample.stream == stream;
        if (!river && sample.landform != BlockSample.SEA) return 0;
        double u = bx - x, v = bz - z, along = u * dx + v * dz;
        if (along < -0.2 * width || along >= length) return 0;
        double t = Math.max(0, along / length);
        double across = v * dx - u * dz - turn * t * t;
        double bend = Planform.smooth(t * 5);
        double side = Math.copySign(1, across);
        double reach = 3 + 3 * ValueNoise.at(seed, along / 29, side);
        double wave = ShoreCurve.noise(seed + 1, along, side * 24, 12);
        double half = width * (0.5 - 0.22 * t * t) + bend * reach * wave;
        half = Math.max(width * 0.15, half);
        double distance = Math.abs(across);
        if (distance >= half && !river) return 0;
        double sideFade = Planform.smooth(1 - Math.max(0, distance - 1) / Math.max(1, half - 1));
        double tail = ShoreCurve.fade(along - length, feather);
        // At the last pin keep the river section. Offshore, only cut where the
        // shelf is shallower than the continuing trough, then let the shelf take over.
        double shelf = river ? Math.min(base, sea - 1) : sample.height;
        double trough = sea - 1 - Math.max(0, depth - 1) * (1 - 0.42 * t);
        double bed = shelf - Math.max(0, shelf - trough) * sideFade * tail;
        if (along < 0) bed += (sample.height - bed) * Planform.smooth(-along / (width * 0.2));
        if (!river && bed >= sample.height - DeltaColumns.HEIGHT_QUANTUM * 0.5) return 0;
        return DeltaColumns.encode(DeltaColumns.OPEN, Math.min(-DeltaColumns.HEIGHT_QUANTUM, bed - sea));
    }
}
