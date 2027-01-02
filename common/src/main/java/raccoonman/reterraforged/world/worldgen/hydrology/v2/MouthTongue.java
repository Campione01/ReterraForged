package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/** The submerged continuation of an outlet. Only the solve needs its local frame. */
final class MouthTongue {
    final int stream, seed;
    final double x, z, dx, dz, width, depth, turn, length, feather;
    private final double tide, upstream;
    /** Way along the rivers up to each vertex, and that at the end of this one, blocks. */
    private final double[] arcs;
    private final double finish;
    final int left, top, right, bottom;

    static MouthTongue at(FluvialReader reader, int mx, int mz, int seed) {
        int q = RiverCoast.crossing(reader, mx, mz);
        if (q < 0) return null;
        int stream = reader.streamOf(q);
        ChannelVectors v = reader.v;
        int end = v.start[stream + 1] - 1;
        if (DeltaColumns.higherWaterBlock(v.water[end], reader.h.seaLevel) || v.width[end] <= 0) return null;
        int start = end;
        while (start > v.start[stream] && v.water[start - 1] <= reader.h.seaLevel + DeltaColumns.RIVER_ABOVE_SEA) start--;
        return new MouthTongue(v, stream, end, MouthPlan.drift(mx, mz, seed), seed, reader.arcAt, start, reader.rp.softWaters);
    }

    private MouthTongue(ChannelVectors v, int stream, int end, double drift, int seed, double[] arcs, int start, boolean moving) {
        this.arcs = arcs;
        tide = arcs[start];
        finish = arcs[end];
        this.stream = stream;
        this.seed = seed + 37 * (int) v.x[end] + 19 * (int) v.z[end];
        x = v.x[end];
        z = v.z[end];
        width = v.width[end];
        upstream = (moving ? .60 : .20) * width;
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
        if (along < -upstream - pad || along > length + pad) return false;
        double across = v * dx - u * dz;
        return Math.abs(across) <= width * 0.65 + 6 + Math.abs(turn) + pad;
    }

    short entry(FluvialReader reader, BlockSample sample, short code) {
        int q = sample.waterSegment;
        double along = reader.arcAt[q] - tide + sample.waterParameter * (reader.arcAt[q + 1] - reader.arcAt[q]);
        if (along >= 1.35 * width) return code;
        double depth = MouthBed.joined(reader.h.seaLevel - sample.height, -DeltaColumns.aboveSea(code), along, width);
        return DeltaColumns.encode(DeltaColumns.ARM, -Math.max(DeltaColumns.HEIGHT_QUANTUM, depth));
    }

    short bed(int bx, int bz, double sea, double base, BlockSample sample, MouthBed section) {
        boolean river = sample.landform == BlockSample.CHANNEL && sample.stream == stream;
        if (!river && sample.landform != BlockSample.SEA) return 0;
        double u = bx - x, v = bz - z, along = u * dx + v * dz;
        if (along < -upstream || along >= length) return 0;
        double side = v * dx - u * dz;
        if (section == null) return original(sea, base, sample, river, along, side);
        double reach = 1;
        if (river && sample.waterSegment >= 0) {
            // The line of the mouth is straight and the river is not. A bend beside that line can lie far up the river.
            int q = sample.waterSegment;
            double back = finish - arcs[q] - sample.waterParameter * (arcs[q + 1] - arcs[q]);
            if (back >= 2 * upstream) return 0;
            reach = 1 - MouthFans.smooth(back / upstream - 1);
        }
        short code = runout(bx, bz, sea, base, sample, section, river, along, side, reach);
        if (river || along < 0 || sample.height <= sea - 2) return code;
        // The filtered shore can stand above the surveyed shelf. Keep the full
        // submerged footprint of the old passage even after the deep line dies.
        short prior = original(sea, base, sample, false, along, side);
        if (prior == 0) return code;
        double low = Math.min(-1.5, Math.min(sample.height - sea, Math.max(-2, DeltaColumns.aboveSea(prior))));
        return code != 0 && DeltaColumns.aboveSea(code) <= low ? code : DeltaColumns.encode(DeltaColumns.OPEN, low);
    }

    private short original(double sea, double base, BlockSample sample, boolean river, double along, double offset) {
        double t = Math.max(0, along / length);
        double across = offset - turn * t * t;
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

    // Start in the running trough, before the last station spreads into a cap.
    // The deep line narrows as it shoals. Already deeper sea keeps its own relief.
    private short runout(int bx, int bz, double sea, double base, BlockSample sample, MouthBed section,
                         boolean river, double along, double across, double reach) {
        double t = MouthFans.smooth((along / width + .45) / 1.4);
        if (!river && t == 1) return 0;
        double line = .28 * turn * t;
        double side = across - line;
        double wave = ShoreCurve.noise(seed + 1, along, Math.copySign(24, side), 12);
        double half = Math.max(1, width * (.47 - .31 * t) * (1 + .16 * wave));
        if (!river && Math.abs(side) >= half) return 0;
        double core = depth + (Math.min(1, depth) - depth) * t;
        double shaped = section.depth(bx, bz, side, half, core, 1, wave);
        double share = reach * MouthFans.smooth((along + upstream) / (.36 * width));
        double target = sea - shaped;
        if (target >= (river ? base : sample.height)) return 0;
        double floor = sample.height + share * (target - sample.height);
        if (!river && sample.height - floor < DeltaColumns.HEIGHT_QUANTUM * .5) return 0;
        return DeltaColumns.encode(DeltaColumns.OPEN, Math.min(-DeltaColumns.HEIGHT_QUANTUM, floor - sea));
    }
}
